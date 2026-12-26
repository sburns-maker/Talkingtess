package com.talkingtess.avatar

import com.talkingtess.avatar.ai.TessBrain
import com.talkingtess.avatar.llm.LocalLlmEngine
import com.talkingtess.avatar.llm.LlmPerformanceStats
import com.talkingtess.avatar.memory.BackendMode
import com.talkingtess.avatar.memory.ChatMessage
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.InMemoryTessRepository
import com.talkingtess.avatar.speech.AssistantWakeWordSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

private class SlowStreamingLocalEngine : LocalLlmEngine {
    override val stats: StateFlow<LlmPerformanceStats> = MutableStateFlow(LlmPerformanceStats())
    var cancelled = false
    override fun isModelReady(modelId: String): Boolean = true
    override fun getActiveModelLabel(modelId: String): String = "On-Device (Qwen3 1.7B)"
    override fun cancelGeneration() { cancelled = true }
    override fun unloadModel() = Unit
    override fun onAppBackgrounded() = Unit
    override fun onTrimMemory(level: Int) = Unit

    override suspend fun generateStream(
        modelId: String,
        contextSize: Int,
        userText: String,
        memoryContext: String,
        history: List<ChatMessage>,
        maxTokens: Int,
        onVisibleToken: (String) -> Unit,
    ): String {
        val parts = listOf("First clause, ", "second sentence goes here. ", "Third stale sentence.")
        for (p in parts) {
            delay(60L)
            onVisibleToken(p)
        }
        return parts.joinToString("")
    }
}

class InterruptionAndAudioQueueV27Test {

    @Test
    fun midStreamCancellationStopsFurtherSentencesAndSkipsSavingPartialTurn() = runBlocking {
        val repo = InMemoryTessRepository()
        val engine = SlowStreamingLocalEngine()
        val brain = TessBrain(memory = repo, localLlm = engine)
        val emitted = mutableListOf<String>()
        var gotCancel = false

        val job = launch {
            try {
                brain.generateReplyStream(
                    userText = "Tell me three things",
                    settings = CompanionSettings(backendMode = BackendMode.ON_DEVICE_LOCAL),
                    onVisibleTextUpdate = {},
                    onSentenceReady = { emitted += it },
                    eagerFirstClause = true,
                )
            } catch (_: CancellationException) {
                gotCancel = true
            }
        }
        delay(100L)
        job.cancel()
        job.join()

        assertTrue("Expected coroutine cancellation to propagate cleanly", gotCancel)
        assertTrue("Partial interrupted reply must not be saved to memory", repo.recentHistory(10).isEmpty())
        assertFalse("Stale third sentence must not leak after barge-in", emitted.any { it.contains("stale") })
    }

    @Test
    fun wakeWordsAreStrippedFromStreamedSentences() = runBlocking {
        val repo = InMemoryTessRepository()
        val engine = object : LocalLlmEngine {
            override val stats: StateFlow<LlmPerformanceStats> = MutableStateFlow(LlmPerformanceStats())
            override fun isModelReady(modelId: String): Boolean = true
            override fun getActiveModelLabel(modelId: String): String = "On-Device"
            override fun cancelGeneration() = Unit
            override fun unloadModel() = Unit
            override fun onAppBackgrounded() = Unit
            override fun onTrimMemory(level: Int) = Unit
            override suspend fun generateStream(
                modelId: String,
                contextSize: Int,
                userText: String,
                memoryContext: String,
                history: List<ChatMessage>,
                maxTokens: Int,
                onVisibleToken: (String) -> Unit,
            ): String {
                val text = "Alexa, stop playing music. "
                onVisibleToken(text)
                return text
            }
        }
        val brain = TessBrain(memory = repo, localLlm = engine)
        val spoken = mutableListOf<String>()
        val reply = brain.generateReplyStream(
            userText = "What should I tell the speaker?",
            settings = CompanionSettings(backendMode = BackendMode.ON_DEVICE_LOCAL),
            onVisibleTextUpdate = {},
            onSentenceReady = { spoken += it },
        )
        assertTrue(spoken.isNotEmpty())
        assertTrue(spoken.none { it.lowercase().contains("alexa") })
        assertFalse(reply.text.lowercase().contains("alexa"))
        assertEquals(AssistantWakeWordSanitizer.sanitize(reply.text), reply.text)
    }
}
