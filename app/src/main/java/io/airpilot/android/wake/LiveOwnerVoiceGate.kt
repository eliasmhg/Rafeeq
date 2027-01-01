// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Rafeeq Personal Assistant (derived from AirPilot: https://github.com/0PeterAdel/airpilot)

package io.airpilot.android.wake

import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Real-time on-device speaker verification gate ("صوتي فقط" / Owner-Only Voice Lock).
 *
 * Sits between `AudioStreamer` (16 kHz mono PCM16LE) and `GeminiLiveTransport.sendAudioChunk()`:
 * 1. During silence (`IDLE`), keeps a 320 ms circular pre-roll buffer and forwards ZERO idle audio
 *    (saving Gemini Live bandwidth and quota).
 * 2. When speech begins (`VERIFYING`), buffers audio locally without forwarding until ~640 ms of
 *    speech has been collected (or speech ends with >= 320 ms).
 * 3. Extracts the 96-D speaker embedding locally and verifies against the enrolled owner voiceprint:
 *    - **Owner matched (`OWNER_ACTIVE`)**: flushes the entire buffered utterance (from the very first
 *      syllable) to Gemini Live and continues streaming while periodically re-verifying every ~1.6 s.
 *    - **Other speaker (`STRANGER_BLOCKED`)**: drops the audio completely until silence returns and
 *      notifies the HUD so non-owner voices NEVER reach Gemini.
 */
class LiveOwnerVoiceGate(
    private val profile: VoiceprintMatcher.CalibratedProfile,
    private val sensitivity: VoiceprintMatcher.WakeSensitivity = VoiceprintMatcher.WakeSensitivity.BALANCED,
    private val vad: VadScorer,
    private val embedder: SpeakerEmbedder,
    private val onForwardAudio: (ByteArray) -> Unit,
    private val onGateEvent: (GateEvent) -> Unit = {},
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) : AutoCloseable {

    interface VadScorer : AutoCloseable {
        fun speechProbability(pcm512: ShortArray): Float
        fun resetState()
    }

    interface SpeakerEmbedder : AutoCloseable {
        fun extract(pcm16k: ShortArray): VoiceprintMatcher.EnrolledTemplate?
    }

    enum class GateState { IDLE, VERIFYING, OWNER_ACTIVE, STRANGER_BLOCKED }

    data class GateEvent(
        val state: GateState,
        val similarity: Float = 0f,
        val reason: String = "",
    )

    companion object {
        const val CHUNK_SAMPLES = SileroVadEngine.CHUNK_SAMPLES // 512 samples = 32 ms at 16 kHz
        private const val PRE_ROLL_SAMPLES = 5_120 // 320 ms
        private const val VERIFY_WINDOW_SAMPLES = 8_192 // 512 ms speech before initial decision
        private const val MIN_SHORT_UTTERANCE_SAMPLES = 4_800 // 300 ms minimum utterance on quick stop
        private const val REVERIFY_INTERVAL_SAMPLES = 41_600 // ~2.6 s periodic speaker re-check
        private const val REVERIFY_WINDOW_SAMPLES = 12_800 // 800 ms rolling window for re-check
        private const val REVERIFY_HYSTERESIS = -0.06f // gentler threshold while already verified as owner
        private const val VERIFY_END_SILENCE_CHUNKS = 10 // ~320 ms silence closes short verifying clip
        private const val OWNER_END_SILENCE_CHUNKS = 24 // ~768 ms natural pause tolerance while owner speaks
        private const val BLOCKED_RESET_SILENCE_CHUNKS = 10 // ~320 ms silence clears stranger block
        private const val VAD_ONSET_THRESHOLD = 0.38f
        private const val VAD_HOLD_THRESHOLD = 0.24f
        // Gemini Live VAD uses silenceDurationMs=450; send 640 ms (20 * 32 ms) so turns ALWAYS finalize cleanly!
        internal const val TRAILING_SILENCE_FORWARD_CHUNKS = 20
        private const val ASSISTANT_ECHO_TAIL_MS = 260L

        fun wrapSilero(engine: SileroVadEngine): VadScorer = object : VadScorer {
            override fun speechProbability(pcm512: ShortArray): Float = engine.speechProbability(pcm512)
            override fun resetState() = engine.resetState()
            override fun close() = engine.close()
        }

        fun wrapEmbedder(engine: SpeechEmbeddingEngine): SpeakerEmbedder = object : SpeakerEmbedder {
            override fun extract(pcm16k: ShortArray): VoiceprintMatcher.EnrolledTemplate? = engine.extract(pcm16k)
            override fun close() = engine.close()
        }

        fun pcmBytesToShorts(pcmBytes: ByteArray): ShortArray {
            val count = pcmBytes.size / 2
            val out = ShortArray(count)
            val bb = ByteBuffer.wrap(pcmBytes, 0, count * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (i in 0 until count) out[i] = bb.short
            return out
        }

        fun shortsToPcmBytes(samples: ShortArray): ByteArray {
            val bb = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
            for (s in samples) bb.putShort(s)
            return bb.array()
        }
    }

    private val lock = Any()
    private var state: GateState = GateState.IDLE
    private val residual = ArrayList<Short>(CHUNK_SAMPLES * 2)
    private val preRoll = ShortArray(PRE_ROLL_SAMPLES)
    private var preRollIdx = 0
    private var preRollFilled = false

    private val pendingSamples = ArrayList<Short>(VERIFY_WINDOW_SAMPLES + PRE_ROLL_SAMPLES)
    private val rollingOwnerSamples = ArrayList<Short>(REVERIFY_WINDOW_SAMPLES * 2)
    private var samplesSinceReverify = 0
    private var consecutiveReverifyMisses = 0
    private var silenceChunks = 0
    private var assistantPlaybackUntilMs = 0L
    private var closed = false

    private val silenceChunkBytes = ByteArray(CHUNK_SAMPLES * 2)

    fun currentState(): GateState = synchronized(lock) { state }

    /**
     * Notifies the gate that Gemini is actively playing audio over the external loudspeaker.
     * Prevents loudspeaker echo of the assistant's own voice from tripping `STRANGER_BLOCKED`
     * and locking out the owner when they reply right after (or barge in).
     */
    fun notifyAssistantAudioPlayback(durationMs: Long) = synchronized(lock) {
        if (closed || durationMs <= 0L) return@synchronized
        val now = clockMs()
        val base = maxOf(now, assistantPlaybackUntilMs)
        assistantPlaybackUntilMs = base + durationMs + ASSISTANT_ECHO_TAIL_MS
    }

    private fun isAssistantPlaybackActiveLocked(): Boolean = clockMs() < assistantPlaybackUntilMs

    /** Feeds arbitrary-length 16 kHz mono PCM16LE bytes (e.g. 40 ms chunks from AudioStreamer). */
    fun processPcm16Bytes(pcmBytes: ByteArray) {
        if (pcmBytes.size < 2) return
        processSamples(pcmBytesToShorts(pcmBytes))
    }

    /** Feeds arbitrary-length 16 kHz mono PCM16 samples and slices into 512-sample VAD frames. */
    fun processSamples(samples: ShortArray) = synchronized(lock) {
        if (closed || samples.isEmpty()) return@synchronized
        for (s in samples) residual.add(s)
        val frame = ShortArray(CHUNK_SAMPLES)
        while (residual.size >= CHUNK_SAMPLES) {
            for (i in 0 until CHUNK_SAMPLES) frame[i] = residual[i]
            residual.subList(0, CHUNK_SAMPLES).clear()
            processFrame512Locked(frame)
        }
    }

    private fun processFrame512Locked(frame: ShortArray) {
        val prob = runCatching { vad.speechProbability(frame) }.getOrDefault(0f)
        when (state) {
            GateState.IDLE -> {
                pushPreRoll(frame)
                if (prob >= VAD_ONSET_THRESHOLD) {
                    state = GateState.VERIFYING
                    silenceChunks = 0
                    pendingSamples.clear()
                    dumpPreRollInto(pendingSamples)
                    for (s in frame) pendingSamples.add(s)
                    onGateEvent(GateEvent(GateState.VERIFYING))
                }
            }

            GateState.VERIFYING -> {
                for (s in frame) pendingSamples.add(s)
                if (prob < VAD_HOLD_THRESHOLD) silenceChunks++ else silenceChunks = 0

                val speechEnded = silenceChunks >= VERIFY_END_SILENCE_CHUNKS
                val readyForCheck = pendingSamples.size >= VERIFY_WINDOW_SAMPLES + PRE_ROLL_SAMPLES ||
                    (speechEnded && pendingSamples.size >= MIN_SHORT_UTTERANCE_SAMPLES)

                if (readyForCheck) {
                    val pcm = ShortArray(pendingSamples.size) { pendingSamples[it] }
                    val candidate = runCatching { embedder.extract(pcm) }.getOrNull()
                    if (candidate == null) {
                        // Too quiet or no extractable features -> discard safely.
                        resetToIdleLocked()
                        return
                    }
                    val verify = VoiceprintMatcher.verifySpeaker(candidate, profile, sensitivity)
                    if (verify.accepted) {
                        state = GateState.OWNER_ACTIVE
                        assistantPlaybackUntilMs = 0L // Owner barge-in takes priority
                        consecutiveReverifyMisses = 0
                        onGateEvent(GateEvent(GateState.OWNER_ACTIVE, verify.similarity, verify.reason))
                        // Flush buffered utterance from the first syllable so Gemini misses nothing.
                        forwardInChunks(pcm)
                        rollingOwnerSamples.clear()
                        val keepStart = (pcm.size - REVERIFY_WINDOW_SAMPLES).coerceAtLeast(0)
                        for (i in keepStart until pcm.size) rollingOwnerSamples.add(pcm[i])
                        samplesSinceReverify = 0
                        pendingSamples.clear()
                        if (speechEnded) {
                            emitTrailingSilence()
                            resetToIdleLocked()
                        }
                    } else if (isAssistantPlaybackActiveLocked()) {
                        // Loudspeaker echo of Gemini's own voice: discard silently without locking out the owner.
                        resetToIdleLocked()
                    } else {
                        pendingSamples.clear()
                        state = if (speechEnded) GateState.IDLE else GateState.STRANGER_BLOCKED
                        silenceChunks = 0
                        onGateEvent(GateEvent(GateState.STRANGER_BLOCKED, verify.similarity, verify.reason))
                        if (speechEnded) {
                            resetPreRollLocked()
                        }
                    }
                } else if (speechEnded) {
                    // Too short to verify -> drop quietly.
                    resetToIdleLocked()
                }
            }

            GateState.OWNER_ACTIVE -> {
                onForwardAudio(shortsToPcmBytes(frame))
                for (s in frame) rollingOwnerSamples.add(s)
                if (rollingOwnerSamples.size > REVERIFY_WINDOW_SAMPLES) {
                    rollingOwnerSamples.subList(0, rollingOwnerSamples.size - REVERIFY_WINDOW_SAMPLES).clear()
                }
                samplesSinceReverify += CHUNK_SAMPLES
                if (prob < VAD_HOLD_THRESHOLD) silenceChunks++ else silenceChunks = 0

                if (silenceChunks >= OWNER_END_SILENCE_CHUNKS) {
                    emitTrailingSilence()
                    resetToIdleLocked()
                    return
                }

                // Periodic mid-utterance check blocks another person cutting in during a long turn,
                // using continuation hysteresis + 2 consecutive misses (or explicit impostor match)
                // so normal voice variation or room echo never chops the owner mid-sentence.
                if (samplesSinceReverify >= REVERIFY_INTERVAL_SAMPLES &&
                    rollingOwnerSamples.size >= REVERIFY_WINDOW_SAMPLES &&
                    !isAssistantPlaybackActiveLocked()
                ) {
                    samplesSinceReverify = 0
                    val window = ShortArray(rollingOwnerSamples.size) { rollingOwnerSamples[it] }
                    val candidate = runCatching { embedder.extract(window) }.getOrNull()
                    if (candidate != null) {
                        val verify = VoiceprintMatcher.verifySpeaker(
                            candidate = candidate,
                            profile = profile,
                            sensitivity = sensitivity,
                            thresholdDelta = REVERIFY_HYSTERESIS,
                        )
                        if (verify.accepted) {
                            consecutiveReverifyMisses = 0
                        } else {
                            consecutiveReverifyMisses++
                            val explicitImpostor = verify.impostorSimilarity > 0f &&
                                verify.similarity < verify.impostorSimilarity + 0.04f
                            if (explicitImpostor || consecutiveReverifyMisses >= 2) {
                                state = GateState.STRANGER_BLOCKED
                                silenceChunks = 0
                                consecutiveReverifyMisses = 0
                                rollingOwnerSamples.clear()
                                onGateEvent(GateEvent(GateState.STRANGER_BLOCKED, verify.similarity, verify.reason))
                            }
                        }
                    }
                }
            }

            GateState.STRANGER_BLOCKED -> {
                // Drop every sample completely until the non-owner stops speaking.
                if (prob < VAD_HOLD_THRESHOLD) silenceChunks++ else silenceChunks = 0
                if (silenceChunks >= BLOCKED_RESET_SILENCE_CHUNKS) {
                    resetToIdleLocked()
                }
            }
        }
    }

    private fun forwardInChunks(pcm: ShortArray) {
        var offset = 0
        val step = 640 // 40 ms chunks matching AudioStreamer.CHUNK_BYTES / 2
        while (offset < pcm.size) {
            val end = (offset + step).coerceAtMost(pcm.size)
            onForwardAudio(shortsToPcmBytes(pcm.copyOfRange(offset, end)))
            offset = end
        }
    }

    private fun emitTrailingSilence() {
        repeat(TRAILING_SILENCE_FORWARD_CHUNKS) {
            onForwardAudio(silenceChunkBytes)
        }
    }

    private fun pushPreRoll(frame: ShortArray) {
        for (s in frame) {
            preRoll[preRollIdx] = s
            preRollIdx = (preRollIdx + 1) % PRE_ROLL_SAMPLES
            if (preRollIdx == 0) preRollFilled = true
        }
    }

    private fun dumpPreRollInto(dest: ArrayList<Short>) {
        if (preRollFilled) {
            for (i in preRollIdx until PRE_ROLL_SAMPLES) dest.add(preRoll[i])
        }
        for (i in 0 until preRollIdx) dest.add(preRoll[i])
    }

    private fun resetPreRollLocked() {
        preRollIdx = 0
        preRollFilled = false
    }

    private fun resetToIdleLocked() {
        state = GateState.IDLE
        silenceChunks = 0
        samplesSinceReverify = 0
        consecutiveReverifyMisses = 0
        pendingSamples.clear()
        rollingOwnerSamples.clear()
        resetPreRollLocked()
        onGateEvent(GateEvent(GateState.IDLE))
    }

    override fun close() = synchronized(lock) {
        if (closed) return@synchronized
        closed = true
        pendingSamples.clear()
        rollingOwnerSamples.clear()
        residual.clear()
        runCatching { vad.close() }
        runCatching { embedder.close() }
        Unit
    }
}
