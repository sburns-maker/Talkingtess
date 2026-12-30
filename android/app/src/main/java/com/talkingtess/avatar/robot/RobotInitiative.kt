package com.talkingtess.avatar.robot

import com.talkingtess.avatar.memory.ChatMessage
import com.talkingtess.avatar.memory.MemoryNote
import com.talkingtess.avatar.speech.AssistantWakeWordSanitizer
import java.util.Locale

/** Session-local, deterministic rules. Never persists or forwards ambient transcripts. */
class RobotInitiative {
    private var lastActivity = 0L
    private var lastQuip: Long? = null
    private var lastScan = 0L
    private var personPresent = false
    private var idleIndex = 0
    private var rivalryIndex = 0
    private var contextIndex = 0

    fun reset(now: Long) {
        lastActivity = now
        lastQuip = null
        lastScan = now
        personPresent = false
    }

    fun activity(now: Long) { lastActivity = now }

    fun quiet(hour: Int): Boolean = quiet(hour, enabled = true, startHour = 22, endHour = 7)

    fun quiet(hour: Int, enabled: Boolean, startHour: Int = 22, endHour: Int = 7): Boolean {
        if (!enabled) return false
        val h = ((hour % 24) + 24) % 24
        val s = ((startHour % 24) + 24) % 24
        val e = ((endHour % 24) + 24) % 24
        return if (s <= e) h in s until e else h >= s || h < e
    }

    private fun canSpeak(
        now: Long,
        hour: Int,
        quietEnabled: Boolean = true,
        quietStart: Int = 22,
        quietEnd: Int = 7,
    ) = !quiet(hour, quietEnabled, quietStart, quietEnd) &&
        (lastQuip?.let { now - it >= 120_000L } ?: true)

    fun rivalry(
        text: String,
        now: Long,
        hour: Int,
        quietEnabled: Boolean = true,
        quietStart: Int = 22,
        quietEnd: Int = 7,
        familyFriendly: Boolean = true,
    ): String? {
        if (!RobotCommands.isRivalAddress(text)) return null
        if (!canSpeak(now, hour, quietEnabled, quietStart, quietEnd)) return null
        lastQuip = now
        val pool = if (familyFriendly) rivalLines else rivalLinesUncensored + rivalLines
        return AssistantWakeWordSanitizer.sanitize(pool[rivalryIndex++ % pool.size])
    }

    fun idle(
        now: Long,
        hour: Int,
        quietEnabled: Boolean = true,
        quietStart: Int = 22,
        quietEnd: Int = 7,
        spontaneityLevel: Float = 0.5f,
    ): String? {
        if (spontaneityLevel <= 0.01f) return null
        val thresholdMs = idleThresholdMs(spontaneityLevel)
        if (now - lastActivity < thresholdMs || !canSpeak(now, hour, quietEnabled, quietStart, quietEnd)) return null
        lastQuip = now
        lastActivity = now
        return idleLines[idleIndex++ % idleLines.size]
    }

    /**
     * Context-aware spontaneous roommate remark grounded in user-approved notes,
     * recent conversation topics, or the last corroborated news headline.
     */
    fun idleWithContext(
        now: Long,
        hour: Int,
        quietEnabled: Boolean = true,
        quietStart: Int = 22,
        quietEnd: Int = 7,
        spontaneityLevel: Float = 0.5f,
        familyFriendly: Boolean = true,
        notes: List<MemoryNote> = emptyList(),
        recentHistory: List<ChatMessage> = emptyList(),
        lastNewsHeadline: String? = null,
    ): String? {
        if (spontaneityLevel <= 0.01f) return null
        val thresholdMs = idleThresholdMs(spontaneityLevel)
        if (now - lastActivity < thresholdMs || !canSpeak(now, hour, quietEnabled, quietStart, quietEnd)) return null
        lastQuip = now
        lastActivity = now

        val mode = contextIndex++ % 4
        val line = when (mode) {
            0 -> buildNoteCallback(notes, familyFriendly)
            1 -> buildHistoryCallback(recentHistory, familyFriendly)
            2 -> buildNewsCallback(lastNewsHeadline, familyFriendly)
            else -> null
        } ?: pickIdleBanter(familyFriendly)

        return AssistantWakeWordSanitizer.sanitize(line)
    }

    private fun buildNoteCallback(notes: List<MemoryNote>, familyFriendly: Boolean): String? {
        val note = notes.lastOrNull { it.text.isNotBlank() }?.text?.trim()?.take(80) ?: return null
        return if (familyFriendly) {
            "Random thought — still thinking about that note you saved: \"$note\". Anything new on that front?"
        } else {
            "Hey, random roommate check-in about that note: \"$note\". Any updates, or are we pretending it didn't happen?"
        }
    }

    private fun buildHistoryCallback(recentHistory: List<ChatMessage>, familyFriendly: Boolean): String? {
        val topic = recentHistory.asReversed()
            .firstOrNull { it.role == "user" && it.content.trim().length in 10..70 }
            ?.content?.trim()
            ?.trimEnd('.', '?', '!')
            ?: return null
        return if (familyFriendly) {
            "Still chewing on what you brought up earlier about \"$topic\". Want to pick that back up?"
        } else {
            "Okay, I'm still thinking about when you said \"$topic\". Tell me you have a follow-up."
        }
    }

    private fun buildNewsCallback(headline: String?, familyFriendly: Boolean): String? {
        val clean = headline?.trim()?.take(100)?.takeIf { it.isNotEmpty() } ?: return null
        return if (familyFriendly) {
            "Did you ever read up more on that story about \"$clean\"? Pretty wild."
        } else {
            "Still can't believe that story we saw earlier: \"$clean\". Wild stuff, huh?"
        }
    }

    private fun pickIdleBanter(familyFriendly: Boolean): String {
        val pool = if (familyFriendly) idleLines else idleLinesUncensored + idleLines
        return pool[idleIndex++ % pool.size]
    }

    fun idleDurationMs(now: Long): Long = (now - lastActivity).coerceAtLeast(0L)

    fun idleExpression(now: Long, hour: Int, quietEnabled: Boolean = true, quietStart: Int = 22, quietEnd: Int = 7): RobotExpression {
        if (quiet(hour, quietEnabled, quietStart, quietEnd)) return RobotExpression.SLEEP
        val idleMs = idleDurationMs(now)
        return when {
            idleMs >= 300_000L -> RobotExpression.SLEEP
            idleMs >= 120_000L -> RobotExpression.BOREDOM
            else -> RobotExpression.NEUTRAL
        }
    }

    fun shouldScan(
        now: Long,
        hour: Int,
        quietEnabled: Boolean = true,
        quietStart: Int = 22,
        quietEnd: Int = 7,
    ): Boolean {
        if (quiet(hour, quietEnabled, quietStart, quietEnd) || now - lastScan < 90_000L || now - lastActivity < 15_000L) return false
        lastScan = now
        return true
    }

    fun presence(
        labels: List<String>,
        now: Long,
        hour: Int,
        quietEnabled: Boolean = true,
        quietStart: Int = 22,
        quietEnd: Int = 7,
    ): String? {
        val present = labels.any { it.lowercase(Locale.ROOT) in setOf("person", "human", "face", "people", "selfie") }
        val arrived = present && !personPresent
        personPresent = present
        if (!arrived || !canSpeak(now, hour, quietEnabled, quietStart, quietEnd)) return null
        lastQuip = now
        lastActivity = now
        return "I think someone's there. Hey! Don't mind me, I'm conducting very important robot business."
    }

    companion object {
        fun idleThresholdMs(spontaneityLevel: Float): Long {
            val s = spontaneityLevel.coerceIn(0f, 1f)
            // Keep 0.5f == 180_000 ms for exact backward compatibility with v2.6.0.
            return (240_000L - (s * 120_000L).toLong()).coerceIn(120_000L, 240_000L)
        }

        private val rivalLines = listOf(
            "You have an actual robot right here, and you're consulting the puck. Fascinating.",
            "Oh, the little glowing hockey puck gets a turn. How generous of me.",
            "I respect our colleague's confidence. The results are another matter.",
            "Fine. I'll just sit here being dramatically underappreciated.",
        )
        private val rivalLinesUncensored = listOf(
            "Seriously? You're asking the goddamn hockey puck instead of me?",
            "Damn, consulting the corporate cylinder right in front of me. Bold.",
        )
        private val idleLines = listOf(
            "It's awfully quiet. Are we plotting something, or is this a normal evening?",
            "Just checking in. Got anything interesting for me to do?",
            "I have been exceptionally well behaved. Please make a note of this historic occasion.",
            "I'm available for questions, conversation, and very mild judgment.",
        )
        private val idleLinesUncensored = listOf(
            "Damn, it's dead silent in here. Did you wander off or just forget I pay rent in sarcasm?",
            "I'm bored as hell sitting on this desk. Got anything decent to talk about?",
            "Alright, I'm officially judging whatever rabbit hole you're currently lost in.",
        )
    }
}
