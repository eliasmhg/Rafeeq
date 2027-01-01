// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Peter Adel / AirPilot Contributors
// https://github.com/0PeterAdel/airpilot

package io.airpilot.android.capture

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Full-duplex PCM16LE audio streamer for Gemini Live Mode:
 * - Captures 16 kHz mono microphone PCM chunks (with hardware AEC when available)
 * - Plays back 24 kHz mono assistant PCM audio over the external loudspeaker by default
 *   (or connected Bluetooth / wired headphones) — never trapped in the call earpiece.
 */
class AudioStreamer(
    private val scope: CoroutineScope,
    private val context: Context? = null,
    private val onMicChunk: (ByteArray) -> Unit,
) : AutoCloseable {
    companion object {
        const val IN_SAMPLE_RATE = 16_000
        const val OUT_SAMPLE_RATE = 24_000
        internal const val CHUNK_BYTES = 1280 // 40 ms of 16 kHz 16-bit mono PCM

        /**
         * Media + Speech routes to the external loudspeaker when no headset/Bluetooth is connected
         * and uses normal Media volume, while seamlessly using A2DP/wired headsets when connected.
         */
        internal const val PLAYBACK_USAGE = AudioAttributes.USAGE_MEDIA
        internal const val PLAYBACK_CONTENT_TYPE = AudioAttributes.CONTENT_TYPE_SPEECH

        internal fun isExternalOutputType(
            deviceType: Int,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): Boolean {
            if (deviceType == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                deviceType == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
                deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                deviceType == AudioDeviceInfo.TYPE_USB_DEVICE ||
                deviceType == AudioDeviceInfo.TYPE_USB_HEADSET ||
                deviceType == AudioDeviceInfo.TYPE_HEARING_AID
            ) {
                return true
            }
            if (sdkInt >= Build.VERSION_CODES.S &&
                (deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
                    deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER)
            ) {
                return true
            }
            return false
        }

        /**
         * Returns true when we should explicitly pin [AudioTrack] to [AudioDeviceInfo.TYPE_BUILTIN_SPEAKER]
         * so OEM audio HALs never route assistant playback to the call earpiece while the mic is active.
         */
        internal fun shouldPreferBuiltinSpeaker(
            outputDeviceTypes: Collection<Int>,
            sdkInt: Int = Build.VERSION.SDK_INT,
        ): Boolean {
            val hasSpeaker = outputDeviceTypes.any { it == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
            if (!hasSpeaker) return false
            return outputDeviceTypes.none { isExternalOutputType(it, sdkInt) }
        }
    }

    private var recorder: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var player: AudioTrack? = null
    private var audioManager: AudioManager? = null
    private var deviceCallback: AudioDeviceCallback? = null
    private var captureJob: Job? = null
    @Volatile private var closed = false
    @Volatile var muted = false

    @SuppressLint("MissingPermission")
    fun start() {
        if (closed) return
        startPlayback()
        val minBuf = AudioRecord.getMinBufferSize(
            IN_SAMPLE_RATE,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(CHUNK_BYTES * 4)

        val rec = openRecorderWithFallback(minBuf) ?: error("AudioRecord failed to initialize")
        recorder = rec
        if (AcousticEchoCanceler.isAvailable()) {
            aec = runCatching { AcousticEchoCanceler.create(rec.audioSessionId)?.apply { enabled = true } }.getOrNull()
        }
        rec.startRecording()

        captureJob = scope.launch(Dispatchers.IO) {
            val buf = ByteArray(CHUNK_BYTES)
            while (isActive && !closed) {
                val read = rec.read(buf, 0, buf.size)
                if (read > 0 && !muted) {
                    onMicChunk(buf.copyOf(read))
                }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun openRecorderWithFallback(bufSize: Int): AudioRecord? {
        // Prefer VOICE_RECOGNITION so live mic audio matches WakeWordSetupActivity enrollment
        // (clean wideband 16 kHz without narrowband telephone EQ distorting speaker embeddings).
        val sources = intArrayOf(
            MediaRecorder.AudioSource.VOICE_RECOGNITION,
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            MediaRecorder.AudioSource.MIC,
        )
        for (source in sources) {
            val candidate = runCatching {
                AudioRecord(
                    source,
                    IN_SAMPLE_RATE,
                    AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT,
                    bufSize,
                )
            }.getOrNull()
            if (candidate != null && candidate.state == AudioRecord.STATE_INITIALIZED) {
                return candidate
            }
            runCatching { candidate?.release() }
        }
        return null
    }

    private fun startPlayback() {
        val minOut = AudioTrack.getMinBufferSize(
            OUT_SAMPLE_RATE,
            AudioFormat.CHANNEL_OUT_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
        ).coerceAtLeast(9600)

        val track = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(PLAYBACK_USAGE)
                    .setContentType(PLAYBACK_CONTENT_TYPE)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setSampleRate(OUT_SAMPLE_RATE)
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build(),
            )
            .setBufferSizeInBytes(minOut * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()

        player = track
        registerAudioRouting(track)
        track.play()
    }

    private fun registerAudioRouting(track: AudioTrack) {
        val am = context?.getSystemService(AudioManager::class.java) ?: return
        audioManager = am
        applyPreferredOutputRoute(am, track)
        val callback = object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
                player?.let { applyPreferredOutputRoute(am, it) }
            }

            override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
                player?.let { applyPreferredOutputRoute(am, it) }
            }
        }
        deviceCallback = callback
        runCatching {
            am.registerAudioDeviceCallback(callback, Handler(Looper.getMainLooper()))
        }
    }

    private fun applyPreferredOutputRoute(am: AudioManager, track: AudioTrack) {
        runCatching {
            val outputs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            val types = outputs.map { it.type }
            if (shouldPreferBuiltinSpeaker(types)) {
                val speaker = outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                track.setPreferredDevice(speaker)
            } else {
                // External headset / Bluetooth connected: let Android route to it naturally.
                track.setPreferredDevice(null)
            }
        }.onFailure { Log.w("AirPilot", "Audio output routing update failed", it) }
    }

    fun playPcm24k(pcm: ByteArray) {
        if (closed || pcm.isEmpty()) return
        runCatching {
            player?.write(pcm, 0, pcm.size, AudioTrack.WRITE_BLOCKING)
        }.onFailure { Log.w("AirPilot", "Audio playback write failed", it) }
    }

    /** Immediately drops queued assistant audio when the user interrupts (barge-in). */
    fun flushPlayback() {
        runCatching {
            player?.pause()
            player?.flush()
            player?.play()
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        captureJob?.cancel()
        deviceCallback?.let { cb ->
            runCatching { audioManager?.unregisterAudioDeviceCallback(cb) }
        }
        deviceCallback = null
        audioManager = null
        runCatching { aec?.release() }
        runCatching {
            recorder?.stop()
            recorder?.release()
        }
        runCatching {
            player?.pause()
            player?.flush()
            player?.stop()
            player?.release()
        }
        aec = null
        recorder = null
        player = null
    }
}
