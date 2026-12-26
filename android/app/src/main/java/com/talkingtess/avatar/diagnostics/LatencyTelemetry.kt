package com.talkingtess.avatar.diagnostics

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

enum class ResponseTier(val label: String) {
    REFLEX("Reflex"),
    CONVERSATION("Conversation"),
    DEEP_THINKING("Deep Thinking"),
}

/**
 * Per-turn measured latency breakdown (in milliseconds) covering the full voice pipeline:
 *  - eosDetectionMs: last voice RMS -> end-of-speech detected (early VAD or onEndOfSpeech)
 *  - asrCompletionMs: end-of-speech detected -> final transcript delivered
 *  - facialReactionMs: final transcript -> immediate facial expression updated
 *  - llmTtftMs: LLM request start -> first visible token (0 for cached Reflex)
 *  - firstPhraseReadyMs: final transcript -> first phrase pushed to speech queue
 *  - ttsSynthesisMs: first phrase pushed -> first playable PCM ready (0-5 ms for cached .rfx)
 *  - userSpeechEndToFirstAudioMs: last voice RMS (or EOS if no RMS) -> AudioTrack playback started
 *  - transcriptToFirstAudioMs: final transcript -> AudioTrack playback started (covers typed turns)
 */
data class TurnLatencyMetrics(
    val turnId: Long,
    val tier: ResponseTier,
    val sourceLabel: String,
    val cacheHit: Boolean = false,
    val eosDetectionMs: Long = 0L,
    val asrCompletionMs: Long = 0L,
    val facialReactionMs: Long = 0L,
    val llmTtftMs: Long = 0L,
    val llmTokensPerSec: Double = 0.0,
    val firstPhraseReadyMs: Long = 0L,
    val ttsSynthesisMs: Long = 0L,
    val userSpeechEndToFirstAudioMs: Long = 0L,
    val transcriptToFirstAudioMs: Long = 0L,
    val timestampMs: Long = 0L,
) {
    fun shortBadge(): String {
        val ms = if (userSpeechEndToFirstAudioMs > 0L) userSpeechEndToFirstAudioMs else transcriptToFirstAudioMs
        val tag = if (cacheHit) "${tier.label} (cached)" else tier.label
        return if (ms >= 1000L) {
            String.format(Locale.US, "%s · %.2fs", tag, ms / 1000.0)
        } else {
            "$tag · ${ms}ms"
        }
    }
}

data class TierLatencyStats(
    val tier: ResponseTier,
    val count: Int,
    val meanFirstAudioMs: Long,
    val p50FirstAudioMs: Long,
    val meanTtftMs: Long,
    val meanTtsSynthMs: Long,
)

data class LatencySummary(
    val latest: TurnLatencyMetrics? = null,
    val recentTurns: List<TurnLatencyMetrics> = emptyList(),
    val byTier: Map<ResponseTier, TierLatencyStats> = emptyMap(),
)

/**
 * Thread-safe, JVM-testable latency tracker with monotonic clock injection.
 * Never invents synthetic numbers — records only timestamps explicitly reported by pipeline stages.
 */
class LatencyTracker(
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val historyLimit: Int = 30,
    private val logSink: (String, String) -> Unit = { cat, msg -> TessDiagnostics.record(cat, msg) },
) {
    private class ActiveTurn(
        val id: Long,
        var tier: ResponseTier = ResponseTier.CONVERSATION,
        var sourceLabel: String = "",
        var cacheHit: Boolean = false,
        var lastVoiceRmsMs: Long = 0L,
        var speechEndDetectedMs: Long = 0L,
        var finalTranscriptMs: Long = 0L,
        var expressionAppliedMs: Long = 0L,
        var llmRequestStartMs: Long = 0L,
        var firstVisibleTokenMs: Long = 0L,
        var llmTokensPerSec: Double = 0.0,
        var firstSentenceEnqueuedMs: Long = 0L,
        var firstAudioReadyMs: Long = 0L,
        var audioPlaybackStartMs: Long = 0L,
        var finalized: Boolean = false,
    )

    private val lock = Any()
    private var nextTurnId = 1L
    private val history = ArrayDeque<TurnLatencyMetrics>(historyLimit)
    private var activeTurn: ActiveTurn? = null

    // Pending ASR timestamps captured while listening before the turn itself is created.
    private var pendingLastVoiceRmsMs: Long = 0L
    private var pendingSpeechEndMs: Long = 0L

    private val _summary = MutableStateFlow(LatencySummary())
    val summary: StateFlow<LatencySummary> = _summary.asStateFlow()

    fun onVoiceActivityRms(nowMs: Long = clockMs()) {
        synchronized(lock) {
            pendingLastVoiceRmsMs = nowMs
        }
    }

    fun onSpeechEndDetected(nowMs: Long = clockMs()) {
        synchronized(lock) {
            if (pendingSpeechEndMs == 0L) {
                pendingSpeechEndMs = nowMs
            }
        }
    }

    fun resetPendingSpeech() {
        synchronized(lock) {
            pendingLastVoiceRmsMs = 0L
            pendingSpeechEndMs = 0L
        }
    }

    fun beginTurn(
        tier: ResponseTier = ResponseTier.CONVERSATION,
        sourceLabel: String = "",
        nowMs: Long = clockMs(),
    ): Long = synchronized(lock) {
        val turn = ActiveTurn(
            id = nextTurnId++,
            tier = tier,
            sourceLabel = sourceLabel,
            lastVoiceRmsMs = pendingLastVoiceRmsMs,
            speechEndDetectedMs = pendingSpeechEndMs,
            finalTranscriptMs = nowMs,
        )
        pendingLastVoiceRmsMs = 0L
        pendingSpeechEndMs = 0L
        activeTurn = turn
        turn.id
    }

    fun updateTurnRouting(
        turnId: Long,
        tier: ResponseTier,
        sourceLabel: String = "",
        cacheHit: Boolean = false,
    ) = synchronized(lock) {
        val turn = activeTurn ?: return
        if (turn.id != turnId) return
        turn.tier = tier
        if (sourceLabel.isNotBlank()) turn.sourceLabel = sourceLabel
        turn.cacheHit = cacheHit
    }

    fun markFacialReaction(turnId: Long, nowMs: Long = clockMs()) = synchronized(lock) {
        val turn = activeTurn ?: return
        if (turn.id == turnId && turn.expressionAppliedMs == 0L) {
            turn.expressionAppliedMs = nowMs
        }
    }

    fun markLlmRequestStart(turnId: Long, nowMs: Long = clockMs()) = synchronized(lock) {
        val turn = activeTurn ?: return
        if (turn.id == turnId && turn.llmRequestStartMs == 0L) {
            turn.llmRequestStartMs = nowMs
        }
    }

    fun markFirstVisibleToken(turnId: Long, nowMs: Long = clockMs()) = synchronized(lock) {
        val turn = activeTurn ?: return
        if (turn.id == turnId && turn.firstVisibleTokenMs == 0L) {
            turn.firstVisibleTokenMs = nowMs
        }
    }

    fun recordLlmSpeed(turnId: Long, tokensPerSec: Double, sourceLabel: String = "") = synchronized(lock) {
        val turn = activeTurn ?: return
        if (turn.id != turnId) return
        if (tokensPerSec > 0.0 && tokensPerSec.isFinite()) {
            turn.llmTokensPerSec = tokensPerSec
        }
        if (sourceLabel.isNotBlank()) {
            turn.sourceLabel = sourceLabel
        }
    }

    fun markFirstSentenceEnqueued(turnId: Long = currentTurnId(), nowMs: Long = clockMs()) = synchronized(lock) {
        val turn = activeTurn ?: return
        if (turn.id == turnId && turn.firstSentenceEnqueuedMs == 0L) {
            turn.firstSentenceEnqueuedMs = nowMs
        }
    }

    fun markFirstAudioReady(turnId: Long = currentTurnId(), cacheHit: Boolean = false, nowMs: Long = clockMs()) =
        synchronized(lock) {
            val turn = activeTurn ?: return
            if (turn.id != turnId) return
            if (turn.firstAudioReadyMs == 0L) {
                turn.firstAudioReadyMs = nowMs
            }
            if (cacheHit) turn.cacheHit = true
        }

    fun markAudioPlaybackStarted(turnId: Long = currentTurnId(), nowMs: Long = clockMs()): TurnLatencyMetrics? =
        synchronized(lock) {
            val turn = activeTurn ?: return null
            if (turn.id != turnId || turn.finalized) return null
            turn.audioPlaybackStartMs = nowMs
            turn.finalized = true
            val metrics = buildMetrics(turn)
            recordMetricsLocked(metrics)
            metrics
        }

    fun currentTurnId(): Long = synchronized(lock) { activeTurn?.id ?: 0L }

    fun snapshot(): LatencySummary = _summary.value

    fun clear() = synchronized(lock) {
        activeTurn = null
        pendingLastVoiceRmsMs = 0L
        pendingSpeechEndMs = 0L
        history.clear()
        _summary.value = LatencySummary()
    }

    private fun buildMetrics(t: ActiveTurn): TurnLatencyMetrics {
        fun delta(start: Long, end: Long): Long = if (start > 0L && end >= start) end - start else 0L
        val eosMs = delta(t.lastVoiceRmsMs, t.speechEndDetectedMs)
        val asrMs = delta(t.speechEndDetectedMs, t.finalTranscriptMs)
        val facialMs = delta(t.finalTranscriptMs, t.expressionAppliedMs)
        val ttftMs = delta(t.llmRequestStartMs, t.firstVisibleTokenMs)
        val firstPhraseMs = delta(t.finalTranscriptMs, t.firstSentenceEnqueuedMs)
        val ttsStart = if (t.firstSentenceEnqueuedMs > 0L) t.firstSentenceEnqueuedMs else t.finalTranscriptMs
        val ttsEnd = if (t.firstAudioReadyMs > 0L) t.firstAudioReadyMs else t.audioPlaybackStartMs
        val ttsSynthMs = delta(ttsStart, ttsEnd)
        val transcriptToAudio = delta(t.finalTranscriptMs, t.audioPlaybackStartMs)
        val speechEndAnchor = when {
            t.lastVoiceRmsMs > 0L -> t.lastVoiceRmsMs
            t.speechEndDetectedMs > 0L -> t.speechEndDetectedMs
            else -> t.finalTranscriptMs
        }
        val userToAudio = delta(speechEndAnchor, t.audioPlaybackStartMs)

        return TurnLatencyMetrics(
            turnId = t.id,
            tier = t.tier,
            sourceLabel = t.sourceLabel,
            cacheHit = t.cacheHit,
            eosDetectionMs = eosMs,
            asrCompletionMs = asrMs,
            facialReactionMs = facialMs,
            llmTtftMs = ttftMs,
            llmTokensPerSec = t.llmTokensPerSec,
            firstPhraseReadyMs = firstPhraseMs,
            ttsSynthesisMs = ttsSynthMs,
            userSpeechEndToFirstAudioMs = userToAudio,
            transcriptToFirstAudioMs = transcriptToAudio,
            timestampMs = t.audioPlaybackStartMs,
        )
    }

    private fun recordMetricsLocked(m: TurnLatencyMetrics) {
        if (history.size >= historyLimit) history.removeFirst()
        history.addLast(m)
        val list = history.toList()
        val byTier = list.groupBy { it.tier }.mapValues { (tier, items) ->
            val firstAudios = items.map {
                if (it.userSpeechEndToFirstAudioMs > 0L) it.userSpeechEndToFirstAudioMs else it.transcriptToFirstAudioMs
            }.sorted()
            val p50 = firstAudios[firstAudios.size / 2]
            TierLatencyStats(
                tier = tier,
                count = items.size,
                meanFirstAudioMs = firstAudios.average().toLong(),
                p50FirstAudioMs = p50,
                meanTtftMs = items.map { it.llmTtftMs }.average().toLong(),
                meanTtsSynthMs = items.map { it.ttsSynthesisMs }.average().toLong(),
            )
        }
        _summary.value = LatencySummary(
            latest = m,
            recentTurns = list,
            byTier = byTier,
        )
        logSink(
            "LATENCY",
            String.format(
                Locale.US,
                "tier=%s cache=%s eos=%dms asr=%dms face=%dms ttft=%dms phrase=%dms tts=%dms e2e=%dms tok/s=%.1f src=%s",
                m.tier.name,
                m.cacheHit,
                m.eosDetectionMs,
                m.asrCompletionMs,
                m.facialReactionMs,
                m.llmTtftMs,
                m.firstPhraseReadyMs,
                m.ttsSynthesisMs,
                m.userSpeechEndToFirstAudioMs,
                m.llmTokensPerSec,
                m.sourceLabel.ifBlank { "local" },
            ),
        )
    }
}
