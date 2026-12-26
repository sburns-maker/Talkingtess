package com.talkingtess.avatar

import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.lipsync.AudioEnvelopeFrame
import com.talkingtess.avatar.speech.ActiveVoicePlaybackState
import com.talkingtess.avatar.speech.ContinuousLipSyncTimeline
import com.talkingtess.avatar.speech.ContinuousPcmPacing
import com.talkingtess.avatar.speech.KokoroTtsService
import com.talkingtess.avatar.speech.KokoroVoiceCatalog
import com.talkingtess.avatar.speech.SpeechTextPreprocessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class VoiceSettingsAndContinuousAudioV28Test {

    @Test
    fun autoHealPrefersInstalledStudioFp32WhenDefaultInt8Missing() {
        val resolved = KokoroTtsService.resolveBestReadyPackId(
            requestedPackId = KokoroVoiceCatalog.COMPACT_INT8.id,
            installedPackIds = setOf(KokoroVoiceCatalog.STUDIO_FP32.id),
        )
        assertEquals(KokoroVoiceCatalog.STUDIO_FP32.id, resolved)

        assertNull(
            KokoroTtsService.resolveBestReadyPackId(
                requestedPackId = KokoroVoiceCatalog.COMPACT_INT8.id,
                installedPackIds = emptySet(),
            )
        )
    }

    @Test
    fun declickFadeSmoothsClauseBoundariesAndPacingAdaptsToEmotion() {
        val pcm = ShortArray(2400) { 12000 }
        val faded = ContinuousPcmPacing.applyDeclickFade(pcm, sampleRate = 24000, fadeMs = 4f)
        assertEquals(0, faded.first().toInt())
        assertEquals(0, faded.last().toInt())
        assertTrue(abs(faded[1200].toInt() - 12000) < 10)

        val qPause = ContinuousPcmPacing.prosodicPauseMs("Really?", Emotion.NEUTRAL)
        val cPause = ContinuousPcmPacing.prosodicPauseMs("Wait,", Emotion.NEUTRAL)
        assertTrue("Question pause ($qPause) should exceed comma pause ($cPause)", qPause > cPause)

        val fastHappy = ContinuousPcmPacing.effectiveSpeedForEmotion(1.0f, Emotion.HAPPY)
        val gentleEmp = ContinuousPcmPacing.effectiveSpeedForEmotion(1.0f, Emotion.EMPATHETIC)
        assertTrue(fastHappy > gentleEmp)
    }

    @Test
    fun continuousTimelineMapsCumulativePlaybackHeadAcrossMultipleSentences() {
        val timeline = ContinuousLipSyncTimeline()
        val env = listOf(AudioEnvelopeFrame(rms = 0.5f, lowEnergy = 0.4f, highZcr = 0.1f))
        timeline.append(startFrame = 0L, speechFrames = 24000, pauseFrames = 2400, text = "First sentence.", frames = env, durationSec = 1.0f)
        timeline.append(startFrame = 26400L, speechFrames = 24000, pauseFrames = 2400, text = "Second sentence.", frames = env, durationSec = 1.0f)

        val first = timeline.sampleAtFrame(12000L, 24000)
        assertNotNull(first)
        assertEquals("First sentence.", first!!.first.text)
        assertTrue(first.second)
        assertEquals(0.5f, first.third, 0.01f)

        val second = timeline.sampleAtFrame(38400L, 24000)
        assertNotNull(second)
        assertEquals("Second sentence.", second!!.first.text)
        assertTrue(second.second)
        assertEquals(0.5f, second.third, 0.01f)

        val secondRepeat = timeline.sampleAtFrame(40000L, 24000)
        assertNotNull(secondRepeat)
        assertEquals("Second sentence.", secondRepeat!!.first.text)
        assertTrue(!secondRepeat.second)
    }

    @Test
    fun speechPreprocessorExpandsHardwareAcronymsAndActivePillFlagsFallback() {
        val out = SpeechTextPreprocessor.prepareForKokoro("ESP32 MG90S at 60 FPS with 12 ms latency")
        assertTrue(out.contains("E S P 32"))
        assertTrue(out.contains("M G 90 S"))
        assertTrue(out.contains("60 frames per second"))
        assertTrue(out.contains("12 milliseconds"))

        val pill = ActiveVoicePlaybackState(isFallbackToAndroid = true, fallbackWarning = "Missing pack").shortPillLabel()
        assertTrue(pill.contains("fallback", ignoreCase = true))
    }
}
