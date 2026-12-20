package com.talkingtess.avatar.llm

import com.talkingtess.avatar.ai.TessBrain
import com.talkingtess.avatar.memory.BackendMode
import com.talkingtess.avatar.memory.ChatMessage
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.InMemoryTessRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

private class FakeLocalLlmEngine(
    var ready: Boolean = true,
    var chunks: List<String> = listOf("Hey! ", "Your dog Barnaby sounds awesome. ", "Want to go for a walk?"),
    var throwOnGenerate: Throwable? = null,
) : LocalLlmEngine {
    override val stats: StateFlow<LlmPerformanceStats> = MutableStateFlow(LlmPerformanceStats())
    var lastMemoryContext: String = ""
    var lastHistory: List<ChatMessage> = emptyList()
    var generateCalls: Int = 0
    var cancelled: Boolean = false
    var unloaded: Boolean = false

    override fun isModelReady(modelId: String): Boolean = ready
    override fun getActiveModelLabel(modelId: String): String = "On-Device (Qwen3 1.7B)"
    override fun cancelGeneration() { cancelled = true }
    override fun unloadModel() { unloaded = true }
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
        generateCalls++
        lastMemoryContext = memoryContext
        lastHistory = history
        throwOnGenerate?.let { throw it }
        val sb = StringBuilder()
        for (c in chunks) {
            sb.append(c)
            onVisibleToken(c)
        }
        return sb.toString().trim()
    }
}

class LocalAiRoutingAndLifecycleTest {

    @Test
    fun streamsSentencesAndInjectsSavedMemoryInOnDeviceMode() = runBlocking {
        val repo = InMemoryTessRepository()
        repo.addNote("User's dog is named Barnaby")
        val fake = FakeLocalLlmEngine()
        val brain = TessBrain(memory = repo, localLlm = fake)

        val sentences = mutableListOf<String>()
        val captionSnapshots = mutableListOf<String>()
        val reply = brain.generateReplyStream(
            userText = "Remember that I love matcha lattes",
            settings = CompanionSettings(backendMode = BackendMode.ON_DEVICE_LOCAL),
            onVisibleTextUpdate = { captionSnapshots += it },
            onSentenceReady = { sentences += it },
        )

        assertEquals("On-Device (Qwen3 1.7B)", reply.sourceLabel)
        assertTrue(fake.lastMemoryContext.contains("Barnaby"))
        assertTrue(fake.lastMemoryContext.contains("matcha lattes"))
        assertEquals(
            listOf("Hey! Your dog Barnaby sounds awesome.", "Want to go for a walk?"),
            sentences,
        )
        assertTrue(captionSnapshots.size >= 2)
        assertEquals(2, repo.recentHistory(10).size)
    }

    @Test
    fun autoModePrefersReadyLocalModelWithoutHittingNetwork() = runBlocking {
        val repo = InMemoryTessRepository()
        val fake = FakeLocalLlmEngine(ready = true)
        val brain = TessBrain(memory = repo, localLlm = fake)

        val reply = brain.generateReply(
            userText = "Hi Tess!",
            settings = CompanionSettings(
                backendMode = BackendMode.AUTO_SMART,
                serverUrl = "http://10.255.255.1:11434", // unreachable
            ),
        )
        assertEquals(1, fake.generateCalls)
        assertEquals("On-Device (Qwen3 1.7B)", reply.sourceLabel)
    }

    @Test
    fun cancellationPropagatesCleanlyWithoutSavingPartialTurn() = runBlocking {
        val repo = InMemoryTessRepository()
        val fake = FakeLocalLlmEngine(throwOnGenerate = CancellationException("stopped"))
        val brain = TessBrain(memory = repo, localLlm = fake)
        var gotCancel = false
        try {
            brain.generateReply("Tell me a story", CompanionSettings(backendMode = BackendMode.ON_DEVICE_LOCAL))
        } catch (_: CancellationException) {
            gotCancel = true
        }
        assertTrue(gotCancel)
        assertTrue(repo.recentHistory(10).isEmpty())
    }

    @Test
    fun offlineFallbackVariesResponsesAcrossRepeatedPrompts() = runBlocking {
        val repo = InMemoryTessRepository()
        val brain = TessBrain(memory = repo)
        val s = CompanionSettings(backendMode = BackendMode.OFFLINE_ONLY)
        val r1 = brain.generateReply("Hello", s).text
        val r2 = brain.generateReply("Hello", s).text
        assertNotEquals(r1, r2)
    }
}
