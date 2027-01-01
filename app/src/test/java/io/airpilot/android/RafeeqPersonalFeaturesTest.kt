// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Rafeeq Personal Assistant (derived from AirPilot: https://github.com/0PeterAdel/airpilot)

package io.airpilot.android

import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import io.airpilot.android.agent.AgentAction
import io.airpilot.android.agent.CustomCommandKind
import io.airpilot.android.agent.CustomControlProfile
import io.airpilot.android.agent.CustomControlStore
import io.airpilot.android.agent.CustomVoiceCommand
import io.airpilot.android.agent.DialectStyle
import io.airpilot.android.agent.InstantCommands
import io.airpilot.android.agent.MatchedCustomCommand
import io.airpilot.android.capture.AudioStreamer
import io.airpilot.android.providers.ProviderConfig
import io.airpilot.android.providers.ProviderType
import io.airpilot.android.wake.LiveOwnerVoiceGate
import io.airpilot.android.wake.VoiceprintMatcher
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RafeeqPersonalFeaturesTest {

    private fun makeVec(seed: Int, dim: Int = 96): FloatArray {
        val rng = java.util.Random(seed.toLong() * 1_000_003L + 31L)
        return VoiceprintMatcher.l2Normalize(FloatArray(dim) { rng.nextGaussian().toFloat() })
    }

    private fun blend(a: FloatArray, b: FloatArray, alpha: Float): FloatArray =
        VoiceprintMatcher.l2Normalize(FloatArray(a.size) { i -> a[i] * (1f - alpha) + b[i] * alpha })

    private fun makeTemplate(phraseSeed: Int, speakerVec: FloatArray, frameCount: Int = 8): VoiceprintMatcher.EnrolledTemplate {
        val frames = List(frameCount) { idx -> blend(makeVec(phraseSeed * 100 + idx), speakerVec, 0.55f) }
        return VoiceprintMatcher.EnrolledTemplate(
            frames = frames,
            speakerCentroid = speakerVec,
            durationMs = frameCount * 80,
        )
    }

    @Test
    fun `calibrateOwnerVoice and verifySpeaker accept owner on unseen sentences and block strangers`() {
        val owner = makeVec(10)
        val stranger = makeVec(99)
        val similarStranger = blend(owner, makeVec(77), 0.42f)

        val sentenceSamples = listOf(
            makeTemplate(1, blend(owner, makeVec(11), 0.08f)),
            makeTemplate(2, blend(owner, makeVec(12), 0.09f)),
            makeTemplate(3, blend(owner, makeVec(13), 0.07f)),
        )
        val cal = VoiceprintMatcher.calibrateOwnerVoice(sentenceSamples)
        assertTrue("Expected owner calibration success: ${cal.exceptionOrNull()}", cal.isSuccess)
        val profile = cal.getOrThrow()
        assertEquals(3, profile.ownerVoiceSamples)

        // Owner speaking a completely new 4th sentence -> accepted
        val unseenOwnerCmd = makeTemplate(55, blend(owner, makeVec(14), 0.10f))
        val ownerResult = VoiceprintMatcher.verifySpeaker(unseenOwnerCmd, profile)
        assertTrue("Expected owner accepted: $ownerResult", ownerResult.accepted)

        // Completely different speaker -> rejected
        val strangerResult = VoiceprintMatcher.verifySpeaker(makeTemplate(55, stranger), profile)
        assertFalse("Expected stranger rejected: $strangerResult", strangerResult.accepted)

        // Registering an impostor centroid strengthens rejection against a closer-sounding speaker
        val hardened = profile.copy(impostorCentroids = listOf(similarStranger))
        val impostorResult = VoiceprintMatcher.verifySpeaker(
            makeTemplate(60, blend(similarStranger, makeVec(78), 0.05f)),
            hardened,
            VoiceprintMatcher.WakeSensitivity.STRICT,
        )
        assertFalse("Expected enrolled impostor rejected: $impostorResult", impostorResult.accepted)
    }

    @Test
    fun `LiveOwnerVoiceGate drops silence and stranger voices while forwarding owner utterances from syllable one`() {
        val owner = makeVec(201)
        val stranger = makeVec(808)
        val profile = VoiceprintMatcher.calibrateOwnerVoice(
            listOf(
                makeTemplate(1, blend(owner, makeVec(202), 0.06f)),
                makeTemplate(2, blend(owner, makeVec(203), 0.06f)),
                makeTemplate(3, blend(owner, makeVec(204), 0.06f)),
            ),
        ).getOrThrow()

        var simulatedVad = 0f
        var simulatedSpeaker = owner
        val forwarded = mutableListOf<ByteArray>()
        val events = mutableListOf<LiveOwnerVoiceGate.GateEvent>()

        val gate = LiveOwnerVoiceGate(
            profile = profile,
            sensitivity = VoiceprintMatcher.WakeSensitivity.BALANCED,
            vad = object : LiveOwnerVoiceGate.VadScorer {
                override fun speechProbability(pcm512: ShortArray): Float = simulatedVad
                override fun resetState() = Unit
                override fun close() = Unit
            },
            embedder = object : LiveOwnerVoiceGate.SpeakerEmbedder {
                override fun extract(pcm16k: ShortArray): VoiceprintMatcher.EnrolledTemplate =
                    makeTemplate(7, simulatedSpeaker)
                override fun close() = Unit
            },
            onForwardAudio = { forwarded += it },
            onGateEvent = { events += it },
        )

        val silenceFrame = ShortArray(LiveOwnerVoiceGate.CHUNK_SAMPLES) { 0 }
        val speechFrame = ShortArray(LiveOwnerVoiceGate.CHUNK_SAMPLES) { 3000 }

        // 1. Pure silence forwards ZERO audio
        simulatedVad = 0.05f
        repeat(15) { gate.processSamples(silenceFrame) }
        assertTrue("Silence must not be forwarded", forwarded.isEmpty())

        // 2. Stranger speaks for ~1 second then stops -> ZERO audio forwarded + STRANGER_BLOCKED event
        simulatedSpeaker = stranger
        simulatedVad = 0.90f
        repeat(35) { gate.processSamples(speechFrame) }
        assertTrue("Stranger audio must NEVER be forwarded", forwarded.isEmpty())
        assertTrue(events.any { it.state == LiveOwnerVoiceGate.GateState.STRANGER_BLOCKED })

        // Return to silence to clear stranger block
        simulatedVad = 0.05f
        repeat(15) { gate.processSamples(silenceFrame) }
        assertEquals(LiveOwnerVoiceGate.GateState.IDLE, gate.currentState())

        // 3. Owner speaks for ~1 second -> buffered pre-roll + speech flushed to Gemini!
        simulatedSpeaker = blend(owner, makeVec(205), 0.05f)
        simulatedVad = 0.92f
        repeat(35) { gate.processSamples(speechFrame) }
        assertTrue("Owner audio must be forwarded", forwarded.isNotEmpty())
        assertTrue(events.any { it.state == LiveOwnerVoiceGate.GateState.OWNER_ACTIVE })

        gate.close()
    }

    @Test
    fun `CustomControlStore matches Arabic shortcuts with normalization and builds Libyan rules prompt`() {
        val commands = listOf(
            CustomVoiceCommand(triggerPhrase = "افتح شغلي", kind = CustomCommandKind.OPEN_APP, target = "واتساب بزنس"),
            CustomVoiceCommand(triggerPhrase = "نت البيت", kind = CustomCommandKind.OPEN_SETTINGS, target = "wifi"),
            CustomVoiceCommand(triggerPhrase = "ملخص الصبح", kind = CustomCommandKind.AI_PROMPT, target = "اقرأ آخر رسائل واتساب والطقس"),
        )

        val appHit = CustomControlStore.matchCommand("يا رفيق افتح شغلي!", commands)
        assertTrue(appHit is MatchedCustomCommand.Instant)
        assertEquals(AgentAction.OpenApp("واتساب بزنس"), (appHit as MatchedCustomCommand.Instant).action)

        val settingsHit = CustomControlStore.matchCommand("نت البيت", commands)
        assertEquals(AgentAction.OpenSettings("wifi"), (settingsHit as MatchedCustomCommand.Instant).action)

        val promptHit = CustomControlStore.matchCommand("ملخص الصبح", commands)
        assertTrue(promptHit is MatchedCustomCommand.ExpandedPrompt)
        assertEquals("اقرأ آخر رسائل واتساب والطقس", (promptHit as MatchedCustomCommand.ExpandedPrompt).prompt)

        val profile = CustomControlProfile(
            ownerName = "إلياس",
            assistantName = "رفيق",
            dialect = DialectStyle.LIBYAN,
            customRules = "لا ترسل أي رسالة قبل ما تسألني\nاستخدم واتساب بزنس دائماً",
            commands = commands,
        )
        val block = CustomControlStore.buildPromptBlock(profile)
        assertTrue(block.contains("إلياس"))
        assertTrue(block.contains("اللهجة الليبية"))
        assertTrue(block.contains("لا ترسل أي رسالة قبل ما تسألني"))
        assertTrue(block.contains("ملخص الصبح"))
    }

    @Test
    fun `InstantCommands supports Libyan Arabic dialect commands at zero tokens`() {
        assertEquals(listOf(AgentAction.OpenApp("واتساب")), InstantCommands.match("افتحلي واتساب"))
        assertEquals(listOf(AgentAction.PressKey("back")), InstantCommands.match("ولّي للخلف"))
        assertNotNull(InstantCommands.match("نزّل لتحت"))
        val up3 = InstantCommands.match("ارفع لفوق 3 مرات")?.single() as? AgentAction.Swipe
        assertNotNull(up3)
        assertEquals(3, up3!!.count)
        assertTrue(up3.toY > up3.fromY)

        assertEquals(listOf(AgentAction.DeviceShortcut("set_alarm", "07:30")), InstantCommands.match("ديرلي منبه 7:30"))
        assertEquals(listOf(AgentAction.DeviceShortcut("set_timer", "300")), InstantCommands.match("ديرلي مؤقت 5 دقائق"))
        assertEquals(listOf(AgentAction.WebSearch("طقس طرابلس")), InstantCommands.match("دورلي على طقس طرابلس"))
        assertEquals(listOf(AgentAction.DeviceShortcut("media_control", "volume_down")), InstantCommands.match("نقّص الصوت"))
        assertEquals(listOf(AgentAction.DeviceShortcut("media_control", "mute")), InstantCommands.match("سكّر الصوت"))
    }

    @Test
    fun `ProviderConfig exposes distinct backup Gemini key for zero-cost failover`() {
        val cfg = ProviderConfig(
            providerType = ProviderType.GEMINI,
            apiKey = "AIzaPrimaryKey123456789",
            geminiApiKey = "AIzaPrimaryKey123456789",
            geminiBackupApiKey = "AIzaBackupKey987654321",
        )
        assertEquals("AIzaBackupKey987654321", cfg.effectiveGeminiBackupKey())

        val duplicate = cfg.copy(geminiBackupApiKey = "AIzaPrimaryKey123456789")
        assertEquals("", duplicate.effectiveGeminiBackupKey())
    }

    @Test
    fun `AudioStreamer uses loudspeaker media usage instead of call earpiece`() {
        assertEquals(AudioAttributes.USAGE_MEDIA, AudioStreamer.PLAYBACK_USAGE)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, AudioStreamer.PLAYBACK_CONTENT_TYPE)
        assertTrue(AudioStreamer.PLAYBACK_USAGE != AudioAttributes.USAGE_VOICE_COMMUNICATION)
    }

    @Test
    fun `AudioStreamer pins builtin loudspeaker only when no external headset or Bluetooth is connected`() {
        val phoneOnly = listOf(
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
        )
        assertTrue(AudioStreamer.shouldPreferBuiltinSpeaker(phoneOnly, sdkInt = 34))

        val withBluetooth = phoneOnly + AudioDeviceInfo.TYPE_BLUETOOTH_A2DP
        assertFalse(AudioStreamer.shouldPreferBuiltinSpeaker(withBluetooth, sdkInt = 34))

        val withWiredHeadset = phoneOnly + AudioDeviceInfo.TYPE_WIRED_HEADSET
        assertFalse(AudioStreamer.shouldPreferBuiltinSpeaker(withWiredHeadset, sdkInt = 34))

        val withUsbHeadset = phoneOnly + AudioDeviceInfo.TYPE_USB_HEADSET
        assertFalse(AudioStreamer.shouldPreferBuiltinSpeaker(withUsbHeadset, sdkInt = 34))

        val withBleHeadset = phoneOnly + AudioDeviceInfo.TYPE_BLE_HEADSET
        assertFalse(AudioStreamer.shouldPreferBuiltinSpeaker(withBleHeadset, sdkInt = 34))
        // On API 30 (< S), BLE_HEADSET constant check is guarded off
        assertTrue(AudioStreamer.shouldPreferBuiltinSpeaker(withBleHeadset, sdkInt = 30))
    }

    @Test
    fun `LiveOwnerVoiceGate emits enough trailing silence for Gemini Live VAD and suppresses loudspeaker echo without blocking owner`() {
        // Must exceed Gemini Live's 450 ms silenceDurationMs so turns always finalize on first attempt.
        val trailingMs = LiveOwnerVoiceGate.TRAILING_SILENCE_FORWARD_CHUNKS * 32
        assertTrue("Trailing silence ($trailingMs ms) must exceed 450 ms Gemini VAD", trailingMs >= 600)

        val owner = makeVec(401)
        val assistantVoice = makeVec(909)
        val profile = VoiceprintMatcher.calibrateOwnerVoice(
            listOf(
                makeTemplate(1, blend(owner, makeVec(402), 0.05f)),
                makeTemplate(2, blend(owner, makeVec(403), 0.05f)),
                makeTemplate(3, blend(owner, makeVec(404), 0.05f)),
            ),
        ).getOrThrow()

        var nowMs = 10_000L
        var simulatedVad = 0f
        var simulatedSpeaker = assistantVoice
        val forwarded = mutableListOf<ByteArray>()
        val events = mutableListOf<LiveOwnerVoiceGate.GateEvent>()

        val gate = LiveOwnerVoiceGate(
            profile = profile,
            sensitivity = VoiceprintMatcher.WakeSensitivity.BALANCED,
            vad = object : LiveOwnerVoiceGate.VadScorer {
                override fun speechProbability(pcm512: ShortArray): Float = simulatedVad
                override fun resetState() = Unit
                override fun close() = Unit
            },
            embedder = object : LiveOwnerVoiceGate.SpeakerEmbedder {
                override fun extract(pcm16k: ShortArray): VoiceprintMatcher.EnrolledTemplate =
                    makeTemplate(9, simulatedSpeaker)
                override fun close() = Unit
            },
            onForwardAudio = { forwarded += it },
            onGateEvent = { events += it },
            clockMs = { nowMs },
        )

        val speechFrame = ShortArray(LiveOwnerVoiceGate.CHUNK_SAMPLES) { 2500 }
        val silenceFrame = ShortArray(LiveOwnerVoiceGate.CHUNK_SAMPLES) { 0 }

        // 1. Assistant plays audio on external loudspeaker -> mic picks up assistant echo.
        // Gate must discard echo WITHOUT locking into STRANGER_BLOCKED!
        gate.notifyAssistantAudioPlayback(1_000L)
        simulatedSpeaker = assistantVoice
        simulatedVad = 0.90f
        repeat(28) {
            nowMs += 32L
            gate.processSamples(speechFrame)
        }
        assertTrue("Assistant loudspeaker echo must not be forwarded", forwarded.isEmpty())
        assertFalse(
            "Assistant loudspeaker echo must NOT trip STRANGER_BLOCKED",
            events.any { it.state == LiveOwnerVoiceGate.GateState.STRANGER_BLOCKED },
        )
        assertTrue(
            "Gate must remain open for owner barge-in (IDLE or VERIFYING), got ${gate.currentState()}",
            gate.currentState() == LiveOwnerVoiceGate.GateState.IDLE ||
                gate.currentState() == LiveOwnerVoiceGate.GateState.VERIFYING,
        )

        // 2. Owner immediately speaks right after (or barges in) -> accepted on first try!
        simulatedSpeaker = blend(owner, makeVec(405), 0.12f)
        simulatedVad = 0.88f
        repeat(28) {
            nowMs += 32L
            gate.processSamples(speechFrame)
        }
        assertEquals(LiveOwnerVoiceGate.GateState.OWNER_ACTIVE, gate.currentState())
        assertTrue("Owner speech must be forwarded immediately", forwarded.isNotEmpty())

        // 3. Natural ~500 ms pause mid-command (16 chunks * 32 ms = 512 ms) must keep OWNER_ACTIVE!
        simulatedVad = 0.05f
        repeat(16) {
            nowMs += 32L
            gate.processSamples(silenceFrame)
        }
        assertEquals(
            "512 ms natural pause should not prematurely cut off owner",
            LiveOwnerVoiceGate.GateState.OWNER_ACTIVE,
            gate.currentState(),
        )

        // 4. Full silence (> 768 ms) ends utterance cleanly and returns to IDLE.
        repeat(12) {
            nowMs += 32L
            gate.processSamples(silenceFrame)
        }
        assertEquals(LiveOwnerVoiceGate.GateState.IDLE, gate.currentState())

        gate.close()
    }
}
