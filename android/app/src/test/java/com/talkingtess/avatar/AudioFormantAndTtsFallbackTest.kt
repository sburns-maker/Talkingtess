package com.talkingtess.avatar

import com.talkingtess.avatar.animation.BlendshapeIndex
import com.talkingtess.avatar.lipsync.AudioFormantAnalyzer
import com.talkingtess.avatar.lipsync.LipSyncEngine
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.sin

class AudioFormantAndTtsFallbackTest {

    private fun makePcm16Wav(sampleRate: Int, durationSec: Float, amplitude: Double): ByteArray {
        val numSamples = (sampleRate * durationSec).toInt()
        val dataBytes = numSamples * 2
        val buf = ByteBuffer.allocate(44 + dataBytes).order(ByteOrder.LITTLE_ENDIAN)
        buf.put("RIFF".toByteArray(Charsets.US_ASCII))
        buf.putInt(36 + dataBytes)
        buf.put("WAVE".toByteArray(Charsets.US_ASCII))
        buf.put("fmt ".toByteArray(Charsets.US_ASCII))
        buf.putInt(16) // PCM chunk size
        buf.putShort(1) // PCM format
        buf.putShort(1) // mono
        buf.putInt(sampleRate)
        buf.putInt(sampleRate * 2) // byte rate
        buf.putShort(2) // block align
        buf.putShort(16) // bits per sample
        buf.put("data".toByteArray(Charsets.US_ASCII))
        buf.putInt(dataBytes)
        for (i in 0 until numSamples) {
            val s = (sin(2.0 * PI * 320.0 * i / sampleRate) * amplitude * 32767.0).toInt()
            buf.putShort(s.coerceIn(-32768, 32767).toShort())
        }
        return buf.array()
    }

    @Test
    fun detectsSilentVersusAudiblePcm16Wavs() {
        val silent = makePcm16Wav(sampleRate = 16000, durationSec = 0.5f, amplitude = 0.0)
        val quietNoise = makePcm16Wav(sampleRate = 16000, durationSec = 0.5f, amplitude = 0.0005)
        val audible = makePcm16Wav(sampleRate = 16000, durationSec = 0.5f, amplitude = 0.45)

        assertFalse("Zero-amplitude WAV must be treated as silent", AudioFormantAnalyzer.hasAudiblePcm16(silent))
        assertFalse("Near-zero noise WAV must be treated as silent", AudioFormantAnalyzer.hasAudiblePcm16(quietNoise))
        assertTrue("Speech-level WAV must be detected as audible", AudioFormantAnalyzer.hasAudiblePcm16(audible))
        assertFalse("Truncated bytes must fail safely", AudioFormantAnalyzer.hasAudiblePcm16(ByteArray(12)))
    }

    @Test
    fun lipSyncProducesJawAndMouthMotionDuringDirectTtsFallback() {
        val engine = LipSyncEngine()
        engine.prepareUtterance("Hello, nice to meet you today!")
        assertTrue(engine.isActive())

        var maxJaw = 0f
        var t = 0f
        while (t < 2.0f) {
            val (weights, _) = engine.sample(t, 1f / 60f)
            maxJaw = maxOf(maxJaw, weights[BlendshapeIndex.JAW_OPEN])
            t += 1f / 60f
        }
        assertTrue("Expected direct-TTS fallback lip sync to move jaw, maxJaw=$maxJaw", maxJaw > 0.15f)
        engine.stop()
        assertFalse(engine.isActive())
    }
}
