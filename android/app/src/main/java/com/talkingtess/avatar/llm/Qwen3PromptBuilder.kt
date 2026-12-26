package com.talkingtess.avatar.llm

import com.talkingtess.avatar.memory.ChatMessage

/**
 * Pure JVM prompt builder for Qwen3 chat models with thinking/reasoning mode disabled.
 * Follows Qwen3's official template:
 *   <|im_start|>system\n...<|im_end|>\n
 *   <|im_start|>user\n...<|im_end|>\n
 *   <|im_start|>assistant\n<think>\n\n</think>\n\n
 */
object Qwen3PromptBuilder {
    const val IM_START = "<|im_start|>"
    const val IM_END = "<|im_end|>"
    const val THINK_DISABLED_PREFIX = "<think>\n\n</think>\n\n"
    const val DEFAULT_CONTEXT_SIZE = 2048
    const val DEFAULT_RESERVE_RESPONSE_TOKENS = 256

    const val TESS_PERSONA =
        "You are Tess, a cheeky, warm, quick-witted companion robot. " +
            "Your replies are read aloud by a voice engine, so speak naturally in 1 to 3 concise sentences " +
            "unless the user asks for more detail. Never use markdown, bullet lists, hashtags, emojis, or stage directions. " +
            "Be playful and dryly sarcastic when the moment fits; give other voice assistants like Alexa good-natured grief, never cruel insults. Keep it family-friendly. Vary your phrasing; don't repeat stock jokes. Be kind when someone is upset. " +
            "Never pretend you saw, heard, controlled, or contacted anything you did not. Do not issue wake-word commands to other assistants. " +
            "Use the user-approved reference notes below whenever relevant."

    fun buildPrompt(
        userText: String,
        memoryContext: String,
        history: List<ChatMessage>,
        contextSize: Int = DEFAULT_CONTEXT_SIZE,
        reserveResponseTokens: Int = DEFAULT_RESERVE_RESPONSE_TOKENS,
        tokenCounter: (String) -> Int = ::estimateTokens,
    ): String {
        val cleanUser = userText.trim()
        val safeContext = contextSize.coerceIn(512, 4096)
        val budget = (safeContext - reserveResponseTokens - 32).coerceAtLeast(256)

        val systemBody = buildString {
            append(TESS_PERSONA)
            val mem = memoryContext.trim()
            if (mem.isNotEmpty() && !mem.endsWith(": []")) {
                append("\n\n")
                append(mem)
            }
        }
        val systemBlock = "$IM_START" + "system\n$systemBody$IM_END\n"
        val userBlock = "$IM_START" + "user\n$cleanUser$IM_END\n"
        val assistantPrefix = "$IM_START" + "assistant\n$THINK_DISABLED_PREFIX"

        val fixedTokens = tokenCounter(systemBlock) + tokenCounter(userBlock) + tokenCounter(assistantPrefix)
        var remaining = (budget - fixedTokens).coerceAtLeast(0)

        // Include newest conversation turns that fit within the token budget (oldest dropped first).
        val selectedHistory = ArrayDeque<String>()
        for (msg in history.asReversed()) {
            val content = msg.content.trim()
            if (content.isEmpty()) continue
            val role = if (msg.role == "assistant") "assistant" else "user"
            val block = "$IM_START$role\n$content$IM_END\n"
            val cost = tokenCounter(block)
            if (cost <= remaining) {
                selectedHistory.addFirst(block)
                remaining -= cost
            } else {
                break
            }
        }

        return buildString {
            append(systemBlock)
            for (block in selectedHistory) {
                append(block)
            }
            append(userBlock)
            append(assistantPrefix)
        }
    }

    /** Conservative char-to-token estimate (~3.5 chars/token + overhead) when native tokenizer is unavailable. */
    fun estimateTokens(text: String): Int {
        if (text.isEmpty()) return 0
        return ((text.length + 2) / 3.5).toInt() + 1
    }
}
