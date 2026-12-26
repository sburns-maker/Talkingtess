package com.talkingtess.avatar.speech

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt
import kotlin.math.tanh

/**
 * Pure JVM text preprocessor and PCM normalizer for Kokoro-82M via sherpa-onnx.
 *
 * Addresses real OOV tokens observed in sherpa-onnx's lexicon tokenizer (e.g. em-dash '—'),
 * adds natural conversational pauses, and brings Kokoro's conservative ~0.35 peak float audio
 * up to crisp phone-speaker loudness without digital clipping.
 */
object SpeechTextPreprocessor {
    private val URL_REGEX = Regex("https?://\\S+")
    private val CODE_FENCE_REGEX = Regex("```[\\s\\S]*?```")
    private val MARKDOWN_CHARS_REGEX = Regex("[*_`#~<>|\\[\\]{}]+")
    private val MULTI_SPACE_REGEX = Regex("\\s+")
    private val MULTI_COMMA_REGEX = Regex("(,\\s*){2,}")
    private val SPACE_BEFORE_PUNCT_REGEX = Regex("\\s+([,.!?;:])")

    private val ABBREVIATIONS = listOf(
        Regex("\\be\\.g\\.(?=\\s|,|;|$)", RegexOption.IGNORE_CASE) to "for example",
        Regex("\\bi\\.e\\.(?=\\s|,|;|$)", RegexOption.IGNORE_CASE) to "that is",
        Regex("\\bvs\\.(?=\\s|,|;|$)", RegexOption.IGNORE_CASE) to "versus",
        Regex("\\betc\\.(?=\\s|,|;|$)", RegexOption.IGNORE_CASE) to "et cetera",
        Regex("\\bapprox\\.(?=\\s|,|;|$)", RegexOption.IGNORE_CASE) to "approximately",
        Regex("\\bmins\\.(?=\\s|,|;|$)", RegexOption.IGNORE_CASE) to "minutes",
        Regex("\\bhrs\\.(?=\\s|,|;|$)", RegexOption.IGNORE_CASE) to "hours",
        Regex("\\b(\\d+)\\s*ms\\b", RegexOption.IGNORE_CASE) to "$1 milliseconds",
        Regex("\\b(\\d+(?:\\.\\d+)?)\\s*fps\\b", RegexOption.IGNORE_CASE) to "$1 frames per second",
        Regex("\\b(\\d+(?:\\.\\d+)?)\\s*%", RegexOption.IGNORE_CASE) to "$1 percent",
        Regex("\\bESP32\\b") to "E S P 32",
        Regex("\\bMG90S\\b") to "M G 90 S",
        Regex("\\bBLE\\b") to "Bluetooth L E",
        Regex("\\bTTS\\b") to "T T S",
        Regex("\\bGPU\\b") to "G P U",
        Regex("\\bCPU\\b") to "C P U",
        Regex("\\bNPU\\b") to "N P U",
    )

    /** Normalizes chat text into clean, natural-sounding spoken English for Kokoro. */
    fun prepareForKokoro(raw: String): String {
        if (raw.isBlank()) return ""
        var text = raw
            .replace(CODE_FENCE_REGEX, " ")
            .replace(URL_REGEX, " ")
            // Replace dashes & ellipses with comma pauses so Kokoro pauses naturally instead of skipping OOV glyphs.
            .replace('—', ',')
            .replace('–', ',')
            .replace(" -- ", ", ")
            .replace("…", ", ")
            .replace("...", ", ")
            // Normalize smart quotes to ASCII
            .replace('’', '\'')
            .replace('‘', '\'')
            .replace('“', '"')
            .replace('”', '"')
            .replace(MARKDOWN_CHARS_REGEX, "")

        for ((pattern, replacement) in ABBREVIATIONS) {
            text = pattern.replace(text, replacement)
        }

        // Strip emojis and stray non-Latin symbols outside printable ASCII + common accented letters.
        val cleaned = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val cp = text.codePointAt(i)
            val charCount = Character.charCount(cp)
            val keep = (cp in 0x20..0x7E) || (cp in 0x00C0..0x024F)
            if (keep) {
                cleaned.appendCodePoint(cp)
            } else if (cp == '\n'.code || cp == '\r'.code || cp == '\t'.code) {
                cleaned.append(' ')
            }
            i += charCount
        }

        var normalized = cleaned.toString()
            .replace(MULTI_COMMA_REGEX, ", ")
            .replace(SPACE_BEFORE_PUNCT_REGEX, "$1")
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .trimStart(',', ';', ':')
            .trim()

        if (normalized.isEmpty()) return ""
        val last = normalized.last()
        if (last !in ".!?;:") {
            normalized += "."
        }
        return normalized
    }

    /**
     * Converts Kokoro float32 samples (-1..1) into normalized 16-bit PCM with a soft tanh limiter.
     * Boosts quiet ~0.35 peak neural speech cleanly to [targetPeak] without harsh clipping.
     */
    fun floatPcmToNormalizedPcm16(
        samples: FloatArray,
        targetPeak: Float = 0.86f,
        maxGain: Float = 2.6f,
    ): ShortArray {
        if (samples.isEmpty()) return ShortArray(0)
        var peak = 0f
        for (s in samples) {
            if (!s.isFinite()) continue
            val a = abs(s)
            if (a > peak) peak = a
        }
        val gain = if (peak > 0.005f) {
            minOf(maxGain, max(1.0f, targetPeak / peak))
        } else {
            1.0f
        }
        val out = ShortArray(samples.size)
        for (i in samples.indices) {
            val raw = samples[i]
            if (!raw.isFinite()) {
                out[i] = 0
                continue
            }
            val boosted = raw * gain
            // Soft knee above ±0.92 avoids hard digital clipping on transient plosives
            val limited = if (abs(boosted) > 0.92f) {
                tanh(boosted.toDouble()).toFloat() * 0.98f
            } else {
                boosted
            }
            out[i] = (limited.coerceIn(-1f, 1f) * 32767f).roundToInt().toShort()
        }
        return out
    }
}
