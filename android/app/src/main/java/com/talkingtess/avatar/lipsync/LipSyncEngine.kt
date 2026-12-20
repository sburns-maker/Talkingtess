package com.talkingtess.avatar.lipsync

import com.talkingtess.avatar.animation.BlendshapeIndex
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Standard articulatory viseme classes mapped to anatomical ARKit morph recipes.
 */
enum class Viseme {
    SIL, // Silence / rest
    PP,  // Bilabial closure: p, b, m
    FF,  // Labiodental: f, v
    TH,  // Dental fricative: th
    DD,  // Alveolar: t, d, n, l
    KK,  // Velar: k, g, ng
    CH,  // Postalveolar: ch, sh, j, zh
    SS,  // Sibilant: s, z
    RR,  // Approximant: r
    AA,  // Open vowel: a, ah, aw
    EE,  // Front spread vowel: e, ee, ay
    IH,  // High front vowel: ih, y
    OH,  // Rounded mid vowel: o, oh
    OU,  // Rounded tight vowel: oo, u, w
}

data class TimedViseme(
    val startSec: Float,
    val endSec: Float,
    val viseme: Viseme,
    val stress: Float = 1.0f,
)

data class AudioEnvelopeFrame(
    val rms: Float,          // 0..1 normalized loudness
    val lowEnergy: Float,    // 0..1 voiced vowel energy
    val highZcr: Float,      // 0..1 fricative/sibilant energy
)

/**
 * Real-time PCM 16-bit audio envelope & spectral-band analyzer for WAV playback
 * (works with both TalkingTess backend /speak WAVs and Android TTS synthesizeToFile WAVs).
 */
object AudioFormantAnalyzer {
    const val FRAME_MS = 20

    fun analyzeWavPcm16(wavBytes: ByteArray): List<AudioEnvelopeFrame> {
        if (wavBytes.size < 44) return emptyList()
        // Locate "fmt " and "data" chunks cleanly
        var sampleRate = 22050
        var channels = 1
        var dataOffset = 44
        var dataSize = wavBytes.size - 44

        var pos = 12
        while (pos + 8 <= wavBytes.size) {
            val chunkId = String(wavBytes, pos, 4, Charsets.US_ASCII)
            val chunkLen = readIntLE(wavBytes, pos + 4)
            if (chunkLen < 0 || pos + 8 + chunkLen > wavBytes.size) break
            if (chunkId == "fmt " && chunkLen >= 16) {
                channels = readShortLE(wavBytes, pos + 10).coerceAtLeast(1)
                sampleRate = readIntLE(wavBytes, pos + 12).coerceIn(8000, 96000)
            } else if (chunkId == "data") {
                dataOffset = pos + 8
                dataSize = chunkLen
                break
            }
            pos += 8 + chunkLen + (chunkLen and 1)
        }

        val bytesPerSampleFrame = 2 * channels
        val totalFrames = dataSize / bytesPerSampleFrame
        val samplesPerWin = ((sampleRate * FRAME_MS) / 1000).coerceAtLeast(64)
        val out = ArrayList<AudioEnvelopeFrame>(totalFrames / samplesPerWin + 1)

        var peakRms = 0.001f
        val rawRms = FloatArray(totalFrames / samplesPerWin + 1)
        val rawLow = FloatArray(rawRms.size)
        val rawZcr = FloatArray(rawRms.size)
        var winIdx = 0

        var i = 0
        while (i + samplesPerWin <= totalFrames && winIdx < rawRms.size) {
            var sumSq = 0.0
            var lowState = 0.0
            var lowSq = 0.0
            var zc = 0
            var prev = 0.0
            for (k in 0 until samplesPerWin) {
                val byteIdx = dataOffset + (i + k) * bytesPerSampleFrame
                if (byteIdx + 1 >= wavBytes.size) break
                val s = readSignedShortLE(wavBytes, byteIdx) / 32768.0
                sumSq += s * s
                // Simple 1-pole low-pass (~900 Hz) to isolate voiced vowel formants vs fricatives
                lowState += 0.22 * (s - lowState)
                lowSq += lowState * lowState
                if (k > 0 && ((s >= 0 && prev < 0) || (s < 0 && prev >= 0))) zc++
                prev = s
            }
            val rms = sqrt(sumSq / samplesPerWin).toFloat()
            val low = sqrt(lowSq / samplesPerWin).toFloat()
            val zcr = (zc.toFloat() / samplesPerWin) * 4.5f
            rawRms[winIdx] = rms
            rawLow[winIdx] = low
            rawZcr[winIdx] = zcr.coerceIn(0f, 1f)
            if (rms > peakRms) peakRms = rms
            winIdx++
            i += samplesPerWin
        }

        val norm = max(0.06f, peakRms * 0.85f)
        for (w in 0 until winIdx) {
            val r = (rawRms[w] / norm).coerceIn(0f, 1f)
            val l = (rawLow[w] / norm).coerceIn(0f, 1f)
            // Soft noise gate so silence settles lips cleanly to neutral
            val gatedR = if (r < 0.06f) 0f else ((r - 0.06f) / 0.94f).coerceIn(0f, 1f)
            val gatedL = if (gatedR == 0f) 0f else l
            out.add(AudioEnvelopeFrame(gatedR, gatedL, if (gatedR == 0f) 0f else rawZcr[w]))
        }
        return out
    }

    private fun readIntLE(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or
            ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or
            ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun readShortLE(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8)

    private fun readSignedShortLE(b: ByteArray, o: Int): Short =
        readShortLE(b, o).toShort()

    /**
     * Returns true when [wavBytes] holds valid 16-bit PCM audio with audible non-silent energy.
     * Guards against OEM TTS engines that succeed in `synthesizeToFile` while writing a silent WAV.
     */
    fun hasAudiblePcm16(wavBytes: ByteArray): Boolean {
        val frames = analyzeWavPcm16(wavBytes)
        if (frames.isEmpty()) return false
        var peak = 0f
        for (f in frames) {
            if (f.rms > peak) peak = f.rms
        }
        return peak >= 0.08f
    }

    /**
     * Analyzes normalized float32 mono PCM directly in memory (used by Kokoro 82M 24 kHz output).
     * Avoids WAV encode/decode overhead while preserving exact 20 ms lip-sync timing.
     */
    fun analyzeFloatPcm(samples: FloatArray, sampleRate: Int): List<AudioEnvelopeFrame> {
        if (samples.isEmpty()) return emptyList()
        val safeRate = sampleRate.coerceIn(8000, 96000)
        val samplesPerWin = ((safeRate * FRAME_MS) / 1000).coerceAtLeast(64)
        val numWins = samples.size / samplesPerWin
        if (numWins <= 0) return emptyList()

        val rawRms = FloatArray(numWins)
        val rawLow = FloatArray(numWins)
        val rawZcr = FloatArray(numWins)
        var peakRms = 0.001f

        for (w in 0 until numWins) {
            val base = w * samplesPerWin
            var sumSq = 0.0
            var lowState = 0.0
            var lowSq = 0.0
            var zc = 0
            var prev = 0.0
            for (k in 0 until samplesPerWin) {
                val raw = samples[base + k]
                val s = if (raw.isFinite()) raw.toDouble() else 0.0
                sumSq += s * s
                lowState += 0.22 * (s - lowState)
                lowSq += lowState * lowState
                if (k > 0 && ((s >= 0 && prev < 0) || (s < 0 && prev >= 0))) zc++
                prev = s
            }
            val rms = sqrt(sumSq / samplesPerWin).toFloat()
            val low = sqrt(lowSq / samplesPerWin).toFloat()
            val zcr = (zc.toFloat() / samplesPerWin) * 4.5f
            rawRms[w] = rms
            rawLow[w] = low
            rawZcr[w] = zcr.coerceIn(0f, 1f)
            if (rms > peakRms) peakRms = rms
        }

        val out = ArrayList<AudioEnvelopeFrame>(numWins)
        val norm = max(0.05f, peakRms * 0.85f)
        for (w in 0 until numWins) {
            val r = (rawRms[w] / norm).coerceIn(0f, 1f)
            val l = (rawLow[w] / norm).coerceIn(0f, 1f)
            val gatedR = if (r < 0.06f) 0f else ((r - 0.06f) / 0.94f).coerceIn(0f, 1f)
            val gatedL = if (gatedR == 0f) 0f else l
            out.add(AudioEnvelopeFrame(gatedR, gatedL, if (gatedR == 0f) 0f else rawZcr[w]))
        }
        return out
    }

    fun hasAudibleFloatPcm(samples: FloatArray, sampleRate: Int): Boolean {
        if (samples.size < (sampleRate / 25).coerceAtLeast(128)) return false
        var sumSq = 0.0
        var count = 0
        for (s in samples) {
            if (!s.isFinite()) continue
            sumSq += s * s
            count++
        }
        if (count == 0) return false
        return sqrt(sumSq / count) >= 0.008
    }
}

/**
 * Hybrid Phoneme-to-Viseme + Real-Time Audio Formant Lip-Sync Engine.
 * Produces smooth, anatomically accurate co-articulated ARKit blendshape weights
 * synchronized to live speech audio playback.
 */
class LipSyncEngine {
    private var timeline: List<TimedViseme> = emptyList()
    private var audioFrames: List<AudioEnvelopeFrame> = emptyList()
    private var totalDurationSec: Float = 0f
    private var active: Boolean = false
    private var liveAmplitude: Float = 0f

    // Reusable output array to avoid per-frame allocations
    private val currentWeights = FloatArray(BlendshapeIndex.COUNT)
    private val smoothedWeights = FloatArray(BlendshapeIndex.COUNT)

    /**
     * Prepare a synchronized lip-sync schedule directly from pre-analyzed neural audio frames.
     */
    fun prepareUtteranceFromAudio(text: String, frames: List<AudioEnvelopeFrame>, durationSec: Float) {
        audioFrames = frames
        val frameDur = if (frames.isNotEmpty()) {
            frames.size * (AudioFormantAnalyzer.FRAME_MS / 1000f)
        } else 0f
        val rawVisemes = textToVisemeSequence(text)
        val estDur = max(0.35f, rawVisemes.sumOf { it.second.toDouble() }.toFloat())
        totalDurationSec = when {
            durationSec > 0.1f -> durationSec
            frameDur > 0.1f -> frameDur
            else -> estDur
        }
        val scale = totalDurationSec / estDur
        val built = ArrayList<TimedViseme>(rawVisemes.size)
        var cursor = 0f
        for ((v, d, stress) in rawVisemes) {
            val dur = d * scale
            built.add(TimedViseme(cursor, cursor + dur, v, stress))
            cursor += dur
        }
        timeline = built
        active = true
        liveAmplitude = 0.85f
    }

    /**
     * Prepare a synchronized lip-sync schedule for an utterance.
     * If [wavBytes] is provided, real PCM formant/RMS envelopes drive opening & timing accuracy;
     * otherwise a natural speaking cadence is synthesized and modulated by [setLiveAmplitude].
     */
    fun prepareUtterance(text: String, durationHintSec: Float = 0f, wavBytes: ByteArray? = null) {
        audioFrames = wavBytes?.let { AudioFormantAnalyzer.analyzeWavPcm16(it) } ?: emptyList()
        val audioDur = if (audioFrames.isNotEmpty()) {
            audioFrames.size * (AudioFormantAnalyzer.FRAME_MS / 1000f)
        } else 0f

        val rawVisemes = textToVisemeSequence(text)
        val estDur = max(0.35f, rawVisemes.sumOf { it.second.toDouble() }.toFloat())
        totalDurationSec = when {
            audioDur > 0.1f -> audioDur
            durationHintSec > 0.1f -> durationHintSec
            else -> estDur
        }
        val scale = totalDurationSec / estDur
        val built = ArrayList<TimedViseme>(rawVisemes.size)
        var cursor = 0f
        for ((v, d, stress) in rawVisemes) {
            val dur = d * scale
            built.add(TimedViseme(cursor, cursor + dur, v, stress))
            cursor += dur
        }
        timeline = built
        active = true
        liveAmplitude = 0.85f
    }

    fun setLiveAmplitude(amp: Float) {
        liveAmplitude = amp.coerceIn(0f, 1f)
    }

    fun stop() {
        active = false
        timeline = emptyList()
        audioFrames = emptyList()
        totalDurationSec = 0f
        liveAmplitude = 0f
    }

    fun isActive(): Boolean = active

    /**
     * Evaluates co-articulated ARKit mouth/jaw/cheek blendshape weights at [playbackTimeSec].
     * Returns a pair of (weights[53], currentSyllableStress 0..1 for head-emphasis coupling).
     */
    fun sample(playbackTimeSec: Float, dtSec: Float): Pair<FloatArray, Float> {
        currentWeights.fill(0f)
        var syllableStress = 0f

        if (active && playbackTimeSec >= 0f && playbackTimeSec <= totalDurationSec + 0.12f) {
            // 1. Sample audio envelope if available
            val env: AudioEnvelopeFrame? = if (audioFrames.isNotEmpty()) {
                val idx = ((playbackTimeSec * 1000f) / AudioFormantAnalyzer.FRAME_MS).toInt()
                    .coerceIn(0, audioFrames.lastIndex)
                audioFrames[idx]
            } else null

            val energyGain = env?.rms ?: liveAmplitude

            // 2. Co-articulated viseme blending across a 95ms lookahead/lookbehind window
            val window = 0.055f
            var weightSum = 0f
            for (tv in timeline) {
                if (tv.endSec + window < playbackTimeSec) continue
                if (tv.startSec - window > playbackTimeSec) break
                val mid = 0.5f * (tv.startSec + tv.endSec)
                val half = max(0.03f, 0.5f * (tv.endSec - tv.startSec) + window * 0.6f)
                val dist = abs(playbackTimeSec - mid) / half
                if (dist < 1f) {
                    // Raised-cosine Hann kernel for silky co-articulation
                    val w = 0.5f * (1f + cos(dist * PI.toFloat()))
                    val gain = w * tv.stress * (0.30f + 0.70f * energyGain)
                    accumulateVisemeRecipe(tv.viseme, gain, currentWeights)
                    weightSum += w
                    if (tv.viseme != Viseme.SIL) {
                        syllableStress = max(syllableStress, w * tv.stress * energyGain)
                    }
                }
            }

            // 3. Direct acoustic formant reinforcement when PCM audio is available
            if (env != null && env.rms > 0.04f) {
                val vowelBoost = env.lowEnergy * 0.28f
                val fricBoost = env.highZcr * env.rms * 0.24f
                currentWeights[BlendshapeIndex.JAW_OPEN] =
                    (currentWeights[BlendshapeIndex.JAW_OPEN] * 0.72f + vowelBoost + env.rms * 0.22f)
                        .coerceIn(0f, 0.78f)
                currentWeights[BlendshapeIndex.MOUTH_STRETCH_L] =
                    max(currentWeights[BlendshapeIndex.MOUTH_STRETCH_L], fricBoost)
                currentWeights[BlendshapeIndex.MOUTH_STRETCH_R] =
                    max(currentWeights[BlendshapeIndex.MOUTH_STRETCH_R], fricBoost)
            } else if (env != null && env.rms <= 0.04f) {
                // Hard silence between words -> relax mouth smoothly
                for (i in currentWeights.indices) currentWeights[i] *= 0.12f
                syllableStress = 0f
            }

            // Clamp all morph targets to physiological safe bounds
            for (i in currentWeights.indices) {
                currentWeights[i] = currentWeights[i].coerceIn(0f, 0.92f)
            }
        }

        // Fast biological smoothing (attack ~35ms, release ~65ms) for fluid lip motion
        val dt = dtSec.coerceIn(0.001f, 0.05f)
        for (i in smoothedWeights.indices) {
            val target = currentWeights[i]
            val rate = if (target > smoothedWeights[i]) 26f else 17f
            val alpha = 1f - kotlin.math.exp(-rate * dt)
            smoothedWeights[i] += (target - smoothedWeights[i]) * alpha
        }
        return smoothedWeights to syllableStress
    }

    /**
     * Converts English text into a realistic sequence of (Viseme, baseDurationSec, stress).
     */
    fun textToVisemeSequence(text: String): List<Triple<Viseme, Float, Float>> {
        val clean = text.lowercase()
        val out = ArrayList<Triple<Viseme, Float, Float>>()
        var i = 0
        while (i < clean.length) {
            val c = clean[i]
            val next = if (i + 1 < clean.length) clean[i + 1] else ' '
            val pair = "$c$next"
            when {
                c in ".!?" -> { out.add(Triple(Viseme.SIL, 0.28f, 0f)); i++ }
                c in ",;:" -> { out.add(Triple(Viseme.SIL, 0.16f, 0f)); i++ }
                c.isWhitespace() -> { out.add(Triple(Viseme.SIL, 0.045f, 0f)); i++ }
                pair == "th" -> { out.add(Triple(Viseme.TH, 0.075f, 0.85f)); i += 2 }
                pair == "ch" || pair == "sh" -> { out.add(Triple(Viseme.CH, 0.085f, 0.95f)); i += 2 }
                pair == "oo" || pair == "ou" || pair == "ow" -> { out.add(Triple(Viseme.OU, 0.105f, 1.0f)); i += 2 }
                pair == "ee" || pair == "ea" || pair == "ay" -> { out.add(Triple(Viseme.EE, 0.10f, 1.0f)); i += 2 }
                pair == "ai" || pair == "ei" -> { out.add(Triple(Viseme.EE, 0.095f, 0.95f)); i += 2 }
                pair == "ph" -> { out.add(Triple(Viseme.FF, 0.075f, 0.9f)); i += 2 }
                pair == "wh" -> { out.add(Triple(Viseme.OU, 0.08f, 0.9f)); i += 2 }
                pair == "ng" -> { out.add(Triple(Viseme.KK, 0.075f, 0.7f)); i += 2 }
                c in "pbm" -> { out.add(Triple(Viseme.PP, 0.075f, 1.0f)); i++ }
                c in "fv" -> { out.add(Triple(Viseme.FF, 0.075f, 0.95f)); i++ }
                c in "tdnl" -> { out.add(Triple(Viseme.DD, 0.062f, 0.80f)); i++ }
                c in "kgcqx" -> { out.add(Triple(Viseme.KK, 0.068f, 0.80f)); i++ }
                c in "sz" -> { out.add(Triple(Viseme.SS, 0.075f, 0.90f)); i++ }
                c == 'j' -> { out.add(Triple(Viseme.CH, 0.08f, 0.90f)); i++ }
                c == 'r' -> { out.add(Triple(Viseme.RR, 0.072f, 0.85f)); i++ }
                c == 'w' -> { out.add(Triple(Viseme.OU, 0.082f, 0.95f)); i++ }
                c == 'a' -> { out.add(Triple(Viseme.AA, 0.10f, 1.0f)); i++ }
                c == 'e' -> { out.add(Triple(Viseme.EE, 0.088f, 0.90f)); i++ }
                c in "iy" -> { out.add(Triple(Viseme.IH, 0.085f, 0.90f)); i++ }
                c == 'o' -> { out.add(Triple(Viseme.OH, 0.105f, 1.0f)); i++ }
                c == 'u' -> { out.add(Triple(Viseme.OU, 0.095f, 0.95f)); i++ }
                c == 'h' -> { out.add(Triple(Viseme.AA, 0.055f, 0.55f)); i++ }
                else -> i++
            }
        }
        if (out.isEmpty()) out.add(Triple(Viseme.SIL, 0.1f, 0f))
        return out
    }

    private fun accumulateVisemeRecipe(v: Viseme, g: Float, out: FloatArray) {
        if (g <= 0.001f || v == Viseme.SIL) return
        fun add(idx: Int, amt: Float) { out[idx] += amt * g }
        when (v) {
            Viseme.SIL -> Unit
            Viseme.PP -> { // Bilabial lip press (M/B/P)
                add(BlendshapeIndex.MOUTH_CLOSE, 0.72f)
                add(BlendshapeIndex.MOUTH_PRESS_L, 0.65f)
                add(BlendshapeIndex.MOUTH_PRESS_R, 0.65f)
                add(BlendshapeIndex.MOUTH_ROLL_UPPER, 0.28f)
                add(BlendshapeIndex.MOUTH_ROLL_LOWER, 0.30f)
            }
            Viseme.FF -> { // Lower lip tucked gently against upper teeth (F/V)
                add(BlendshapeIndex.JAW_OPEN, 0.12f)
                add(BlendshapeIndex.MOUTH_ROLL_LOWER, 0.55f)
                add(BlendshapeIndex.MOUTH_UPPER_UP_L, 0.26f)
                add(BlendshapeIndex.MOUTH_UPPER_UP_R, 0.26f)
                add(BlendshapeIndex.MOUTH_FUNNEL, 0.14f)
            }
            Viseme.TH -> {
                add(BlendshapeIndex.JAW_OPEN, 0.20f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_L, 0.24f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_R, 0.24f)
                add(BlendshapeIndex.MOUTH_UPPER_UP_L, 0.18f)
                add(BlendshapeIndex.MOUTH_UPPER_UP_R, 0.18f)
            }
            Viseme.DD -> {
                add(BlendshapeIndex.JAW_OPEN, 0.22f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_L, 0.20f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_R, 0.20f)
                add(BlendshapeIndex.MOUTH_STRETCH_L, 0.12f)
                add(BlendshapeIndex.MOUTH_STRETCH_R, 0.12f)
            }
            Viseme.KK -> {
                add(BlendshapeIndex.JAW_OPEN, 0.28f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_L, 0.16f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_R, 0.16f)
            }
            Viseme.CH -> {
                add(BlendshapeIndex.JAW_OPEN, 0.22f)
                add(BlendshapeIndex.MOUTH_FUNNEL, 0.58f)
                add(BlendshapeIndex.MOUTH_PUCKER, 0.24f)
                add(BlendshapeIndex.MOUTH_SHRUG_UPPER, 0.22f)
            }
            Viseme.SS -> {
                add(BlendshapeIndex.JAW_OPEN, 0.14f)
                add(BlendshapeIndex.MOUTH_STRETCH_L, 0.42f)
                add(BlendshapeIndex.MOUTH_STRETCH_R, 0.42f)
                add(BlendshapeIndex.MOUTH_UPPER_UP_L, 0.18f)
                add(BlendshapeIndex.MOUTH_UPPER_UP_R, 0.18f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_L, 0.22f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_R, 0.22f)
            }
            Viseme.RR -> {
                add(BlendshapeIndex.JAW_OPEN, 0.22f)
                add(BlendshapeIndex.MOUTH_FUNNEL, 0.36f)
                add(BlendshapeIndex.MOUTH_PUCKER, 0.28f)
            }
            Viseme.AA -> {
                add(BlendshapeIndex.JAW_OPEN, 0.62f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_L, 0.34f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_R, 0.34f)
                add(BlendshapeIndex.MOUTH_UPPER_UP_L, 0.16f)
                add(BlendshapeIndex.MOUTH_UPPER_UP_R, 0.16f)
            }
            Viseme.EE -> {
                add(BlendshapeIndex.JAW_OPEN, 0.28f)
                add(BlendshapeIndex.MOUTH_STRETCH_L, 0.45f)
                add(BlendshapeIndex.MOUTH_STRETCH_R, 0.45f)
                add(BlendshapeIndex.MOUTH_SMILE_L, 0.26f)
                add(BlendshapeIndex.MOUTH_SMILE_R, 0.26f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_L, 0.22f)
                add(BlendshapeIndex.MOUTH_LOWER_DOWN_R, 0.22f)
            }
            Viseme.IH -> {
                add(BlendshapeIndex.JAW_OPEN, 0.24f)
                add(BlendshapeIndex.MOUTH_STRETCH_L, 0.30f)
                add(BlendshapeIndex.MOUTH_STRETCH_R, 0.30f)
                add(BlendshapeIndex.MOUTH_SMILE_L, 0.18f)
                add(BlendshapeIndex.MOUTH_SMILE_R, 0.18f)
            }
            Viseme.OH -> {
                add(BlendshapeIndex.JAW_OPEN, 0.48f)
                add(BlendshapeIndex.MOUTH_FUNNEL, 0.62f)
                add(BlendshapeIndex.MOUTH_PUCKER, 0.24f)
            }
            Viseme.OU -> {
                add(BlendshapeIndex.JAW_OPEN, 0.22f)
                add(BlendshapeIndex.MOUTH_PUCKER, 0.72f)
                add(BlendshapeIndex.MOUTH_FUNNEL, 0.42f)
            }
        }
    }
}
