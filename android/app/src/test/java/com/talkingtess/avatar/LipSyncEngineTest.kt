package com.talkingtess.avatar

import com.talkingtess.avatar.animation.BlendshapeIndex
import com.talkingtess.avatar.lipsync.AudioFormantAnalyzer
import com.talkingtess.avatar.lipsync.LipSyncEngine
import com.talkingtess.avatar.lipsync.Viseme
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.sin

class LipSyncEngineTest {

    @Test
    fun textToVisemeMapsBilabialsRoundedAndOpenVowelsAccurately() {
        val engine = LipSyncEngine()
        val visemes = engine.textToVisemeSequence("Mom, how are you?").map { it.first }
        assertTrue("Expected bilabial PP for 'm'", visemes.contains(Viseme.PP))
        assertTrue("Expected open AA for 'a'", visemes.contains(Viseme.AA))
        assertTrue("Expected rounded OH/OU for 'o'/'ou'", visemes.contains(Viseme.OH) || visemes.contains(Viseme.OU))
        assertTrue("Expected silence SIL at punctuation", visemes.contains(Viseme.SIL))
    }

    @Test
    fun pcmWavFormantAnalyzerDetectsSpeechVsSilenceAndDrivesLipSync() {
        // Synthesize a 1.0s 16-bit mono 16kHz WAV: 0.0-0.5s loud 220Hz vowel tone, 0.5-1.0s silence
        val wav = buildSyntheticTestWav(sampleRate = 16000, voicedMs = 500, silenceMs = 500)
        val frames = AudioFormantAnalyzer.analyzeWavPcm16(wav)
        assertTrue("Should produce ~50 frames of 20ms", frames.size in 45..55)
        val voicedRms = frames.take(20).map { it.rms }.average()
        val silentRms = frames.takeLast(20).map { it.rms }.average()
        assertTrue("Voiced section RMS ($voicedRms) should be high", voicedRms > 0.65)
        assertTrue("Silent section RMS ($silentRms) should drop to 0", silentRms < 0.05)

        val engine = LipSyncEngine()
        engine.prepareUtterance("Hello, how are you?", wavBytes = wav)

        // Sample during voiced speech (0.05s..0.45s)
        var peakJawSpeech = 0f
        for (i in 0 until 28) {
            val (w, _) = engine.sample(i * (1f / 60f), 1f / 60f)
            peakJawSpeech = maxOf(peakJawSpeech, w[BlendshapeIndex.JAW_OPEN])
        }
        assertTrue("Speech should open jaw visibly ($peakJawSpeech)", peakJawSpeech > 0.25f)

        // Sample through silent half (0.55s..0.98s) -> mouth should relax cleanly
        var finalJaw = 1f
        for (i in 33 until 60) {
            val (w, _) = engine.sample(i * (1f / 60f), 1f / 60f)
            finalJaw = w[BlendshapeIndex.JAW_OPEN]
        }
        assertTrue("Silence should relax jaw near closed ($finalJaw)", finalJaw < 0.08f)
    }

    private fun buildSyntheticTestWav(sampleRate: Int, voicedMs: Int, silenceMs: Int): ByteArray {
        val voicedSamples = (sampleRate * voicedMs) / 1000
        val silentSamples = (sampleRate * silenceMs) / 1000
        val totalSamples = voicedSamples + silentSamples
        val dataSize = totalSamples * 2

        val out = ByteArrayOutputStream(44 + dataSize)
        fun writeStr(s: String) = out.write(s.toByteArray(Charsets.US_ASCII))
        fun writeIntLE(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
            out.write((v shr 16) and 0xFF); out.write((v shr 24) and 0xFF)
        }
        fun writeShortLE(v: Int) {
            out.write(v and 0xFF); out.write((v shr 8) and 0xFF)
        }

        writeStr("RIFF"); writeIntLE(36 + dataSize); writeStr("WAVE")
        writeStr("fmt "); writeIntLE(16); writeShortLE(1); writeShortLE(1)
        writeIntLE(sampleRate); writeIntLE(sampleRate * 2); writeShortLE(2); writeShortLE(16)
        writeStr("data"); writeIntLE(dataSize)

        for (i in 0 until voicedSamples) {
            val v = (sin(2.0 * PI * 220.0 * i / sampleRate) * 22000.0).toInt().toShort()
            writeShortLE(v.toInt())
        }
        for (i in 0 until silentSamples) {
            writeShortLE(0)
        }
        return out.toByteArray()
    }
}
