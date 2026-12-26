package com.talkingtess.avatar.speech

import java.util.Locale

/**
 * Pure JVM Voice Activity Detection (VAD) end-of-speech tracker.
 * Combines adaptive RMS noise-floor gating with partial-transcript stability so Tess stops
 * listening ~680-850 ms after the user finishes speaking instead of waiting 1.5-2.0 s.
 */
class VadEndpointTracker(
    private val shortPhraseSilenceMs: Long = 680L,
    private val longClauseSilenceMs: Long = 850L,
    private val longClauseWordThreshold: Int = 5,
    private val minSpeechActiveMs: Long = 220L,
    private val rmsMarginAboveFloor: Float = 0.14f,
) {
    private var noiseFloor = 0.08f
    private var speechStarted = false
    private var speechStartMs = 0L
    private var lastVoiceMs = 0L
    private var lastPartialText = ""
    private var lastPartialChangeMs = 0L
    private var triggered = false

    fun reset() {
        noiseFloor = 0.08f
        speechStarted = false
        speechStartMs = 0L
        lastVoiceMs = 0L
        lastPartialText = ""
        lastPartialChangeMs = 0L
        triggered = false
    }

    /** Returns true if this RMS frame represents active speech above the adaptive noise floor. */
    fun onRms(normRms: Float, nowMs: Long): Boolean {
        val level = normRms.coerceIn(0f, 1f)
        val threshold = (noiseFloor + rmsMarginAboveFloor).coerceIn(0.20f, 0.58f)
        val active = level >= threshold
        if (active) {
            if (!speechStarted) {
                speechStarted = true
                speechStartMs = nowMs
            }
            lastVoiceMs = nowMs
            // Slow upward drift only when already speaking
            noiseFloor = noiseFloor * 0.99f + level * 0.01f
        } else {
            // Track quiet ambient floor smoothly
            noiseFloor = noiseFloor * 0.92f + level * 0.08f
        }
        return active
    }

    fun onPartial(text: String, nowMs: Long) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        if (clean != lastPartialText) {
            lastPartialText = clean
            lastPartialChangeMs = nowMs
            if (!speechStarted) {
                speechStarted = true
                speechStartMs = nowMs
            }
            lastVoiceMs = nowMs
        }
    }

    fun lastVoiceActivityMs(): Long = lastVoiceMs

    fun shouldTriggerEarlyEndpoint(nowMs: Long): Boolean {
        if (triggered || !speechStarted) return false
        if (lastPartialText.length < 2) return false
        val spokenMs = (nowMs - speechStartMs).coerceAtLeast(0L)
        if (spokenMs < minSpeechActiveMs) return false
        val words = lastPartialText.split(Regex("\\s+")).count { it.isNotBlank() }
        val neededSilence = if (words >= longClauseWordThreshold) longClauseSilenceMs else shortPhraseSilenceMs
        val rmsSilentMs = nowMs - lastVoiceMs
        val partialStableMs = nowMs - lastPartialChangeMs
        if (rmsSilentMs >= neededSilence && partialStableMs >= neededSilence) {
            triggered = true
            return true
        }
        return false
    }
}

/**
 * Prevents Tess from hearing her own voice (echo rejection + post-speech mic tail guard)
 * and prevents feedback loops with Alexa / Google / Siri / Bixby.
 */
class EchoAndLoopGuard(
    private val echoWindowMs: Long = 2600L,
    private val echoSimilarityThreshold: Float = 0.62f,
    private val postSpeechMicGuardMs: Long = 420L,
    private val baseRivalCooldownMs: Long = 120_000L,
    private val escalatedRivalCooldownMs: Long = 300_000L,
    private val rivalBurstWindowMs: Long = 90_000L,
    private val maxStoredUtterances: Int = 6,
) {
    private data class SpokenRecord(val tokens: Set<String>, val normalized: String, val endedAtMs: Long)

    private val recentSpoken = ArrayDeque<SpokenRecord>(maxStoredUtterances)
    private var lastSpeechEndedMs = -10_000L
    private val rivalTriggerTimes = ArrayDeque<Long>(6)
    private var rivalCooldownUntilMs = 0L

    fun recordTessSpeech(text: String, endedAtMs: Long) {
        val norm = normalize(text)
        if (norm.isEmpty()) return
        val tokens = norm.split(" ").filter { it.length >= 2 }.toSet()
        if (recentSpoken.size >= maxStoredUtterances) recentSpoken.removeFirst()
        recentSpoken.addLast(SpokenRecord(tokens, norm, endedAtMs))
        lastSpeechEndedMs = maxOf(lastSpeechEndedMs, endedAtMs)
    }

    /** Minimum delay before reopening microphone after audio playback stops (acoustic tail protection). */
    fun recommendedMicReopenDelayMs(nowMs: Long, baseDelayMs: Long = 0L): Long {
        val sinceSpeech = (nowMs - lastSpeechEndedMs).coerceAtLeast(0L)
        val guardRemaining = (postSpeechMicGuardMs - sinceSpeech).coerceAtLeast(0L)
        return maxOf(baseDelayMs, guardRemaining)
    }

    /** Returns true if [transcript] is likely Tess's own speaker output leaking into the mic. */
    fun isSelfEcho(transcript: String, nowMs: Long): Boolean {
        val norm = normalize(transcript)
        if (norm.isEmpty()) return false
        val heardTokens = norm.split(" ").filter { it.length >= 2 }.toSet()
        for (rec in recentSpoken.asReversed()) {
            if (nowMs - rec.endedAtMs > echoWindowMs) continue
            if (norm.length >= 6 && rec.normalized.contains(norm)) return true
            if (rec.normalized.length >= 6 && norm.contains(rec.normalized)) return true
            if (heardTokens.isNotEmpty() && rec.tokens.isNotEmpty()) {
                val overlap = heardTokens.intersect(rec.tokens).size.toFloat()
                val ratio = overlap / heardTokens.size.toFloat()
                val jaccard = overlap / (heardTokens.size + rec.tokens.size - overlap)
                if (ratio >= echoSimilarityThreshold || jaccard >= 0.50f) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Checks whether a rival-assistant reaction is allowed or blocked by the escalating anti-loop breaker.
     * Calling this when allowed records the trigger timestamp and advances the cooldown.
     */
    fun allowRivalReaction(nowMs: Long): Boolean {
        if (nowMs < rivalCooldownUntilMs) return false
        while (rivalTriggerTimes.isNotEmpty() && nowMs - rivalTriggerTimes.first() > rivalBurstWindowMs) {
            rivalTriggerTimes.removeFirst()
        }
        val recentCount = rivalTriggerTimes.size
        rivalTriggerTimes.addLast(nowMs)
        val cooldown = if (recentCount >= 1) escalatedRivalCooldownMs else baseRivalCooldownMs
        rivalCooldownUntilMs = nowMs + cooldown
        return true
    }

    fun isRivalCooldownActive(nowMs: Long): Boolean = nowMs < rivalCooldownUntilMs

    fun reset() {
        recentSpoken.clear()
        lastSpeechEndedMs = -10_000L
        rivalTriggerTimes.clear()
        rivalCooldownUntilMs = 0L
    }

    private fun normalize(raw: String): String = raw.lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9 ]"), " ")
        .replace(Regex("\\s+"), " ")
        .trim()
}

/**
 * Strips or neutralizes rival-assistant wake triggers from outgoing spoken responses
 * so Tess can never accidentally activate Alexa, Google Assistant, Siri, or Bixby in the room.
 */
object AssistantWakeWordSanitizer {
    private val LEADING_WAKE = Regex(
        "^\\s*(?:hey[ ,]+|ok[ ,]+|okay[ ,]+)?(?:alexa|echo|google|siri|bixby)\\b[,!.:;?\\s]*",
        RegexOption.IGNORE_CASE,
    )
    private val INLINE_WAKE_CMD = Regex(
        "\\b(?:hey[ ,]+google|ok[ ,]+google|okay[ ,]+google|hey[ ,]+siri|hey[ ,]+alexa|alexa)\\b[,!:]?",
        RegexOption.IGNORE_CASE,
    )

    fun sanitize(text: String): String {
        if (text.isBlank()) return text
        var out = LEADING_WAKE.replace(text, "that other assistant, ")
        out = INLINE_WAKE_CMD.replace(out) { m ->
            val matched = m.value.lowercase(Locale.ROOT)
            when {
                matched.contains("google") -> "the search speaker"
                matched.contains("siri") -> "the phone assistant"
                else -> "the glowing puck"
            }
        }
        return out.replace(Regex("\\s+"), " ").trim()
    }
}
