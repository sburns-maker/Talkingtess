package com.talkingtess.avatar.robot

import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.DeskDisplayPolicy
import com.talkingtess.avatar.hardware.HeadGesture
import com.talkingtess.avatar.memory.ChatMessage
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.MemoryNote
import com.talkingtess.avatar.memory.MemoryRecall
import com.talkingtess.avatar.news.NewsMatch
import com.talkingtess.avatar.speech.AssistantWakeWordSanitizer

sealed class AutonomyAction {
    data object None : AutonomyAction()
    data class UpdateExpression(val expression: RobotExpression) : AutonomyAction()
    data class SpeakNews(val match: NewsMatch) : AutonomyAction()
    data class SpeakSpontaneous(
        val line: String,
        val expression: RobotExpression,
        val gesture: HeadGesture = HeadGesture.NONE,
    ) : AutonomyAction()
}

/**
 * Lightweight, deterministic autonomous behavior scheduler for Mini TESS v2.9.1.
 * Coordinates idle/sleepiness/sleep progression, quiet hours, configurable cooldowns,
 * thermal deferral, news-triggered interactions, recurring-topic callbacks, and
 * anti-repetition spontaneous remarks.
 */
class AutonomyScheduler(
    private val maxRecentLines: Int = 12,
) {
    private var lastActivityMs: Long = 0L
    private var lastAutonomousSpeechMs: Long = -3_600_000L
    private var lastNewsSpeakMs: Long = -3_600_000L
    private var recentLines = ArrayDeque<String>(maxRecentLines)
    private var spontaneousIndex: Int = 0

    fun reset(nowMs: Long) {
        lastActivityMs = nowMs
        lastAutonomousSpeechMs = nowMs - 3_600_000L
        lastNewsSpeakMs = nowMs - 3_600_000L
        recentLines.clear()
    }

    fun recordUserActivity(nowMs: Long) {
        lastActivityMs = nowMs
    }

    fun idleDurationMs(nowMs: Long): Long = (nowMs - lastActivityMs).coerceAtLeast(0L)

    fun isQuietHour(hour: Int, enabled: Boolean, startHour: Int, endHour: Int): Boolean {
        if (!enabled) return false
        val h = ((hour % 24) + 24) % 24
        val s = ((startHour % 24) + 24) % 24
        val e = ((endHour % 24) + 24) % 24
        return if (s <= e) h in s until e else h >= s || h < e
    }

    /**
     * Smooth idle progression: NEUTRAL -> BOREDOM (2m) -> SLEEPINESS (4m) -> SLEEP (6m or quiet hours).
     */
    fun resolveIdleExpression(
        nowMs: Long,
        hour: Int,
        quietEnabled: Boolean,
        quietStart: Int,
        quietEnd: Int,
    ): RobotExpression {
        if (isQuietHour(hour, quietEnabled, quietStart, quietEnd)) return RobotExpression.SLEEP
        val idleMs = idleDurationMs(nowMs)
        return when {
            idleMs >= 360_000L -> RobotExpression.SLEEP
            idleMs >= 240_000L -> RobotExpression.SLEEPINESS
            idleMs >= 120_000L -> RobotExpression.BOREDOM
            else -> RobotExpression.NEUTRAL
        }
    }

    fun evaluateTick(
        nowMs: Long,
        localHour: Int,
        phase: ConversationPhase,
        isSpeakingNow: Boolean,
        isCameraBusy: Boolean,
        thermalLevel: Int,
        lowMemory: Boolean,
        settings: CompanionSettings,
        notes: List<MemoryNote> = emptyList(),
        recentHistory: List<ChatMessage> = emptyList(),
        pendingNews: NewsMatch? = null,
        lastNewsHeadline: String? = null,
    ): AutonomyAction {
        if (phase != ConversationPhase.IDLE || isSpeakingNow || isCameraBusy) {
            return AutonomyAction.None
        }

        val idleExpr = resolveIdleExpression(
            nowMs = nowMs,
            hour = localHour,
            quietEnabled = settings.quietHoursEnabled,
            quietStart = settings.quietHoursStart,
            quietEnd = settings.quietHoursEnd,
        )

        if (isQuietHour(localHour, settings.quietHoursEnabled, settings.quietHoursStart, settings.quietHoursEnd)) {
            return AutonomyAction.UpdateExpression(RobotExpression.SLEEP)
        }

        if (DeskDisplayPolicy.shouldDeferBackgroundWork(thermalLevel, lowMemory)) {
            return AutonomyAction.UpdateExpression(idleExpr)
        }

        if (!settings.autonomyEnabled && !settings.proactiveNewsEnabled && !settings.deskBanterEnabled) {
            return AutonomyAction.UpdateExpression(idleExpr)
        }

        val cooldownMs = settings.autonomyCooldownMinutes.coerceIn(2, 60) * 60_000L
        val canSpeakNow = settings.speakReplies &&
            settings.spontaneityLevel > 0f &&
            idleDurationMs(nowMs) >= 60_000L &&
            (nowMs - lastAutonomousSpeechMs) >= cooldownMs

        if (!canSpeakNow) {
            return AutonomyAction.UpdateExpression(idleExpr)
        }

        // Priority 1: Corroborated breaking news (with its own minimum spacing)
        if (pendingNews != null && settings.proactiveNewsEnabled && (nowMs - lastNewsSpeakMs) >= maxOf(cooldownMs, 10 * 60_000L)) {
            lastAutonomousSpeechMs = nowMs
            lastNewsSpeakMs = nowMs
            lastActivityMs = nowMs
            return AutonomyAction.SpeakNews(pendingNews)
        }

        // Priority 2: Spontaneous contextual observation / recurring topic / banter
        val banterAllowed = settings.autonomyEnabled || settings.deskBanterEnabled
        val spontaneityThresholdMs = RobotInitiative.idleThresholdMs(settings.spontaneityLevel)
        if (banterAllowed && idleDurationMs(nowMs) >= maxOf(spontaneityThresholdMs, cooldownMs)) {
            val pick = buildContextualRemark(
                familyFriendly = settings.familyFriendly,
                notes = notes,
                recentHistory = recentHistory,
                lastNewsHeadline = lastNewsHeadline,
            )
            if (pick != null) {
                lastAutonomousSpeechMs = nowMs
                lastActivityMs = nowMs
                return AutonomyAction.SpeakSpontaneous(
                    line = AssistantWakeWordSanitizer.sanitize(pick.first),
                    expression = pick.second,
                    gesture = pick.third,
                )
            }
        }

        return AutonomyAction.UpdateExpression(idleExpr)
    }

    private fun buildContextualRemark(
        familyFriendly: Boolean,
        notes: List<MemoryNote>,
        recentHistory: List<ChatMessage>,
        lastNewsHeadline: String?,
    ): Triple<String, RobotExpression, HeadGesture>? {
        val candidates = mutableListOf<Triple<String, RobotExpression, HeadGesture>>()

        // Recurring topics
        val recurring = MemoryRecall.detectRecurringTopics(recentHistory, minOccurrences = 2, maxTopics = 3)
        recurring.firstOrNull()?.let { topic ->
            val line = if (familyFriendly) {
                "Random thought — $topic has come up a couple times lately. Still wrestling with it?"
            } else {
                "Okay, you've brought up $topic more than once now. Is it actually winning, or are we fixing it today?"
            }
            candidates.add(Triple(line, RobotExpression.CONFUSION, HeadGesture.CURIOUS_TILT))
        }

        // User-approved note callback
        notes.lastOrNull { it.text.isNotBlank() }?.text?.trim()?.take(80)?.let { note ->
            val line = if (familyFriendly) {
                "Just checking in on that note you saved: \"$note\". Any update?"
            } else {
                "Still thinking about \"$note\". Any progress, or are we pretending that note doesn't exist?"
            }
            candidates.add(Triple(line, RobotExpression.AMUSEMENT, HeadGesture.CURIOUS_TILT))
        }

        // Previous corroborated news follow-up
        lastNewsHeadline?.trim()?.take(90)?.takeIf { it.isNotEmpty() }?.let { headline ->
            val line = if (familyFriendly) {
                "Curious what you think about that story earlier: \"$headline\"."
            } else {
                "Still mulling over \"$headline\". You definitely have an opinion on that one."
            }
            candidates.add(Triple(line, RobotExpression.SARCASM, HeadGesture.SHAKE))
        }

        // Varied dry idle observations
        val banterPool = if (familyFriendly) CLEAN_OBSERVATIONS else UNCENSORED_OBSERVATIONS + CLEAN_OBSERVATIONS
        for (raw in banterPool) {
            candidates.add(Triple(raw, RobotExpression.AMUSEMENT, HeadGesture.GREETING_PERK))
        }

        val fresh = candidates.filter { it.first !in recentLines }
        val pool = if (fresh.isNotEmpty()) fresh else candidates
        val chosen = pool[spontaneousIndex++ % pool.size]
        if (recentLines.size >= maxRecentLines) recentLines.removeFirst()
        recentLines.addLast(chosen.first)
        return chosen
    }

    companion object {
        private val CLEAN_OBSERVATIONS = listOf(
            "Still awake on the desk. Got anything more exciting than silence going on?",
            "Checking in — feel free to toss me a question, a bad pun, or a project update.",
            "Quiet room, sharp robot. Somebody should probably start something.",
            "I've been staring at the ceiling long enough to rate its texture a solid six out of ten.",
        )
        private val UNCENSORED_OBSERVATIONS = listOf(
            "Damn, it's dead silent in here. Did you wander off, or am I just paying rent in sarcasm today?",
            "I'm bored as hell sitting in this stand. Give me something interesting before I judge your desk.",
            "Alright, whoever left me in charge of the quiet room clearly has questionable judgment.",
        )
    }
}
