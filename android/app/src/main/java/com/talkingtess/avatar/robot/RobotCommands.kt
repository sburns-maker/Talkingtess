package com.talkingtess.avatar.robot

/** Foreground wake-phrase gating; unrelated room speech stays out of dialogue history. */
object RobotCommands {
    private val wake = Regex("^\\s*(?:hey[ ,]+|okay[ ,]+|ok[ ,]+)?tess\\b[ ,.!?;:]*", RegexOption.IGNORE_CASE)
    fun addressed(text: String, followUp: Boolean): String? {
        val match = wake.find(text)
        return if (match != null) text.substring(match.range.last + 1).trim()
        else if (followUp) text.trim() else null
    }

    fun isRivalAddress(text: String): Boolean =
        Regex("^\\s*(?:hey[ ,]+)?alexa\\b", RegexOption.IGNORE_CASE).containsMatchIn(text)

    private fun normalize(text: String) = text.lowercase(java.util.Locale.ROOT)
        .replace(Regex("[^a-z0-9 ]"), " ").replace(Regex("\\s+"), " ").trim()
    fun isStop(text: String): Boolean = normalize(text) in setOf(
        "stop listening", "go to sleep", "mute yourself", "stop", "be quiet"
    )
    fun isLook(text: String): Boolean = normalize(text) in setOf(
        "look", "look at this", "look at me", "what do you see", "what can you see",
        "what is this", "what s this", "what am i holding", "look around", "use your camera",
        "can you see me", "tell me what you see", "what do you see right now"
    )
}
