package com.talkingtess.avatar.robot

/** Session-local, deterministic rules. Never persists or forwards ambient transcripts. */
class RobotInitiative {
    private var lastActivity = 0L
    private var lastQuip: Long? = null
    private var lastScan = 0L
    private var personPresent = false
    private var idleIndex = 0
    private var rivalryIndex = 0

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
    ): String? {
        if (!Regex("^\\s*(?:hey[ ,]+)?alexa\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)) return null
        if (!canSpeak(now, hour, quietEnabled, quietStart, quietEnd)) return null
        lastQuip = now
        return rivalLines[rivalryIndex++ % rivalLines.size]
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
        val present = labels.any { it.lowercase(java.util.Locale.ROOT) in setOf("person", "human", "face", "people", "selfie") }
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
            "Fine. I'll just sit here being dramatically underappreciated."
        )
        private val idleLines = listOf(
            "It's awfully quiet. Are we plotting something, or is this a normal evening?",
            "Just checking in. Got anything interesting for me to do?",
            "I have been exceptionally well behaved. Please make a note of this historic occasion.",
            "I'm available for questions, conversation, and very mild judgment."
        )
    }
}
