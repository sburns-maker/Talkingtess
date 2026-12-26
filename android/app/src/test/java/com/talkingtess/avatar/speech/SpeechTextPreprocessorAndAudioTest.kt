package com.talkingtess.avatar.speech

import com.talkingtess.avatar.lipsync.AudioFormantAnalyzer
import com.talkingtess.avatar.lipsync.LipSyncEngine
import com.talkingtess.avatar.llm.CpuWorkloadCoordinator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class SpeechTextPreprocessorAndAudioTest {

    @Test
    fun cleansDashesMarkdownUrlsAndEmojisForKokoro() {
        val raw = "**Hey** — I’m glad we’re chatting… check https://example.com e.g. at 3:30 😊"
        val cleaned = SpeechTextPreprocessor.prepareForKokoro(raw)
        assertFalse(cleaned.contains('—'))
        assertFalse(cleaned.contains("https://"))
        assertFalse(cleaned.contains("**"))
        assertFalse(cleaned.contains("😊"))
        assertTrue(cleaned.contains("for example"))
        assertTrue(cleaned.endsWith("."))
        assertTrue(cleaned.contains("Hey,"))
    }

    @Test
    fun normalizesQuietFloatPcmWithoutClippingAndRejectsNonFinite() {
        val samples = FloatArray(2400) { i ->
            when {
                i == 10 -> Float.NaN
                i == 20 -> Float.POSITIVE_INFINITY
                else -> (0.30 * sin(2.0 * PI * 440.0 * i / 24000.0)).toFloat()
            }
        }
        val pcm16 = SpeechTextPreprocessor.floatPcmToNormalizedPcm16(samples)
        assertEquals(samples.size, pcm16.size)
        assertEquals(0, pcm16[10].toInt())
        assertEquals(0, pcm16[20].toInt())
        val peak = pcm16.maxOf { abs(it.toInt()) }
        assertTrue("Expected boosted peak > 20000, got $peak", peak > 20000)
        assertTrue("Expected no clipping <= 32767, got $peak", peak <= 32767)
    }

    @Test
    fun floatPcmAnalyzerDrivesLipSyncEnvelope() {
        val sr = 24000
        val durSec = 1.0f
        val samples = FloatArray((sr * durSec).toInt()) { i ->
            val t = i.toFloat() / sr
            if (t < 0.25f) 0f else (0.35 * sin(2.0 * PI * 220.0 * t)).toFloat()
        }
        assertTrue(AudioFormantAnalyzer.hasAudibleFloatPcm(samples, sr))
        val frames = AudioFormantAnalyzer.analyzeFloatPcm(samples, sr)
        assertTrue(frames.size >= 45)
        assertEquals(0f, frames[2].rms, 0.001f) // silent intro
        assertTrue(frames[25].rms > 0.4f) // active speech

        val lipSync = LipSyncEngine()
        lipSync.prepareUtteranceFromAudio("Hello world!", frames, durSec)
        val silentMax = lipSync.sample(0.04f, 0.016f).first.max()
        val speechMax = lipSync.sample(0.55f, 0.016f).first.max()
        assertTrue("Expected speechMax=$speechMax > silentMax=$silentMax", speechMax > silentMax)

        // Silent array rejected
        assertFalse(AudioFormantAnalyzer.hasAudibleFloatPcm(FloatArray(sr), sr))
    }

    @Test
    fun cpuCoordinatorBalancesThreadsForSimultaneousLlmAndTts() {
        val llmSolo = CpuWorkloadCoordinator.recommendLlmThreads(cpuCores = 8, thermalLevel = 0, lowMemory = false, ttsActive = false)
        val llmBusy = CpuWorkloadCoordinator.recommendLlmThreads(cpuCores = 8, thermalLevel = 0, lowMemory = false, ttsActive = true)
        val ttsSolo = CpuWorkloadCoordinator.recommendTtsThreads(cpuCores = 8, thermalLevel = 0, lowMemory = false, llmActive = false)
        val ttsBusy = CpuWorkloadCoordinator.recommendTtsThreads(cpuCores = 8, thermalLevel = 0, lowMemory = false, llmActive = true)
        assertEquals(5, llmSolo)
        assertTrue(llmBusy <= 3)
        assertEquals(4, ttsSolo)
        assertEquals(2, ttsBusy)
        assertTrue(llmBusy + ttsBusy <= 5) // keeps >=3 cores free for UI/audio/system
        assertEquals(4, CpuWorkloadCoordinator.recommendTtsThreads(cpuCores = 8, thermalLevel = 0, lowMemory = false, llmActive = true, llmOnGpu = true))

        // Severe thermal pressure throttles TTS to 1 thread
        assertEquals(1, CpuWorkloadCoordinator.recommendTtsThreads(cpuCores = 8, thermalLevel = 3, lowMemory = false, llmActive = true))
        assertEquals(1, CpuWorkloadCoordinator.recommendLlmThreads(cpuCores = 8, thermalLevel = 4, lowMemory = false, ttsActive = true))
    }
}
