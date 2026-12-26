package com.talkingtess.avatar.ai

import com.talkingtess.avatar.diagnostics.ResponseTier
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.robot.ReflexEntry
import com.talkingtess.avatar.robot.ReflexSelector
import com.talkingtess.avatar.robot.RobotExpression
import java.util.Locale

data class TierDecision(
    val tier: ResponseTier,
    val immediateExpression: RobotExpression,
    val reflexEntry: ReflexEntry? = null,
    val thinkingFiller: ReflexEntry? = null,
    val maxTokens: Int = 110,
    val historyLimit: Int = 10,
    val eagerFirstClause: Boolean = true,
)

/**
 * Three-tier conversational router:
 *  - REFLEX: Instant cached reactions (target 200-500 ms end-to-end)
 *  - CONVERSATION: Low-latency warm streaming with eager first-clause TTS (target 1-2 s)
 *  - DEEP_THINKING: Longer answers with rate-limited verbal acknowledgment filler
 */
class ResponseTierCoordinator(
    private val selector: ReflexSelector = ReflexSelector(),
    private val clockMs: () -> Long = { System.nanoTime() / 1_000_000L },
    private val fillerCooldownMs: Long = 90_000L,
    private val fillerMinTurnGap: Int = 3,
) {
    private var lastFillerMs = -fillerCooldownMs
    private var turnsSinceFiller = fillerMinTurnGap

    fun route(userText: String, settings: CompanionSettings): TierDecision {
        val clean = userText.trim()
        val immediateExpr = selector.pickImmediateExpression(clean)

        // Tier 1: Reflex mode (only for short reactive/phatic utterances)
        if (settings.reflexModeEnabled) {
            val category = selector.matchCategory(clean)
            if (category != null) {
                val entry = selector.select(category, settings)
                turnsSinceFiller++
                return TierDecision(
                    tier = ResponseTier.REFLEX,
                    immediateExpression = entry.expression,
                    reflexEntry = entry,
                    maxTokens = 0,
                    historyLimit = 0,
                    eagerFirstClause = false,
                )
            }
        }

        // Tier 3: Deep Thinking (analytical / multi-step / long requests only)
        if (isDeepThinkingQuery(clean)) {
            val now = clockMs()
            val shouldEmitFiller = (now - lastFillerMs >= fillerCooldownMs) && (turnsSinceFiller >= fillerMinTurnGap)
            val filler = if (shouldEmitFiller) {
                lastFillerMs = now
                turnsSinceFiller = 0
                selector.pickThinkingFiller(settings)
            } else {
                turnsSinceFiller++
                null
            }
            return TierDecision(
                tier = ResponseTier.DEEP_THINKING,
                immediateExpression = RobotExpression.THINKING,
                thinkingFiller = filler,
                maxTokens = 260,
                historyLimit = 20,
                eagerFirstClause = true,
            )
        }

        // Tier 2: Conversation mode (fast, warm streaming with eager first phrase)
        turnsSinceFiller++
        return TierDecision(
            tier = ResponseTier.CONVERSATION,
            immediateExpression = immediateExpr,
            maxTokens = 110,
            historyLimit = 10,
            eagerFirstClause = true,
        )
    }

    fun isDeepThinkingQuery(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT).trim()
        val wordCount = lower.split(Regex("\\s+")).count { it.isNotBlank() }
        if (wordCount >= 14) return true
        return DEEP_TRIGGERS.any { lower.contains(it) }
    }

    fun resetCooldowns() {
        lastFillerMs = -fillerCooldownMs
        turnsSinceFiller = fillerMinTurnGap
        selector.clearHistory()
    }

    companion object {
        private val DEEP_TRIGGERS = listOf(
            "explain ",
            "how does ",
            "how do ",
            "why does ",
            "why did ",
            "why is ",
            "compare ",
            "difference between",
            "step by step",
            "walk me through",
            "tell me a story",
            "analyze ",
            "in detail",
            "pros and cons",
            "tradeoff",
            "trade-off",
        )
    }
}
