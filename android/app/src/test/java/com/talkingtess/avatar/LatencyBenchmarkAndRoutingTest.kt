package com.talkingtess.avatar

import com.talkingtess.avatar.ai.ResponseTierCoordinator
import com.talkingtess.avatar.ai.TessBrain
import com.talkingtess.avatar.diagnostics.LatencyTracker
import com.talkingtess.avatar.diagnostics.ResponseTier
import com.talkingtess.avatar.lipsync.AudioEnvelopeFrame
import com.talkingtess.avatar.llm.Qwen3PromptBuilder
import com.talkingtess.avatar.llm.SentenceChunker
import com.talkingtess.avatar.memory.BackendMode
import com.talkingtess.avatar.memory.ChatMessage
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.InMemoryTessRepository
import com.talkingtess.avatar.robot.ReflexCatalog
import com.talkingtess.avatar.speech.ReflexAudioCache
import com.talkingtess.avatar.speech.SynthesizedSpeech
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files
import java.util.concurrent.TimeUnit

class LatencyBenchmarkAndRoutingTest {

    @Test
    fun latencyTrackerComputesAllPipelineStageMetricsAndP50() {
        var clock = 1_000L
        val logs = mutableListOf<String>()
        val tracker = LatencyTracker(clockMs = { clock }, logSink = { cat, msg -> logs += "$cat:$msg" })

        tracker.onVoiceActivityRms(nowMs = 1_000L)
        tracker.onSpeechEndDetected(nowMs = 1_680L) // 680 ms EOS detection
        val turnId = tracker.beginTurn(ResponseTier.CONVERSATION, "On-Device", nowMs = 1_820L) // 140 ms ASR
        tracker.markFacialReaction(turnId, nowMs = 1_825L) // 5 ms face reaction
        tracker.markLlmRequestStart(turnId, nowMs = 1_830L)
        tracker.markFirstVisibleToken(turnId, nowMs = 2_250L) // 420 ms TTFT
        tracker.recordLlmSpeed(turnId, 18.4, "On-Device (Qwen3 1.7B)")
        tracker.markFirstSentenceEnqueued(turnId, nowMs = 2_520L) // 700 ms from transcript
        tracker.markFirstAudioReady(turnId, cacheHit = false, nowMs = 2_980L) // 460 ms TTS synth
        val metrics = tracker.markAudioPlaybackStarted(turnId, nowMs = 3_010L)

        assertNotNull(metrics)
        metrics!!
        assertEquals(680L, metrics.eosDetectionMs)
        assertEquals(140L, metrics.asrCompletionMs)
        assertEquals(5L, metrics.facialReactionMs)
        assertEquals(420L, metrics.llmTtftMs)
        assertEquals(700L, metrics.firstPhraseReadyMs)
        assertEquals(460L, metrics.ttsSynthesisMs)
        assertEquals(2_010L, metrics.userSpeechEndToFirstAudioMs)
        assertEquals(1_190L, metrics.transcriptToFirstAudioMs)
        assertEquals(18.4, metrics.llmTokensPerSec, 0.01)
        assertTrue(logs.single().startsWith("LATENCY:"))

        // Add a cached Reflex turn and verify per-tier stats separation
        val t2 = tracker.beginTurn(ResponseTier.REFLEX, "Reflex Cache", nowMs = 4_000L)
        tracker.markFirstAudioReady(t2, cacheHit = true, nowMs = 4_004L)
        tracker.markAudioPlaybackStarted(t2, nowMs = 4_012L)
        val summary = tracker.snapshot()
        assertEquals(2, summary.byTier.size)
        assertEquals(12L, summary.byTier[ResponseTier.REFLEX]?.p50FirstAudioMs)
        assertEquals(2_010L, summary.byTier[ResponseTier.CONVERSATION]?.p50FirstAudioMs)
    }

    @Test
    fun benchmarkEagerFirstClauseVsFullSentenceChunking() {
        val tokens = listOf(
            "Honestly, ", "that is ", "one of ", "the wildest ", "plans I ",
            "have heard ", "all week, ", "and yet ", "I somehow ", "respect it.",
        )
        val baseline = SentenceChunker(eagerFirstClause = false)
        val eager = SentenceChunker(eagerFirstClause = true, firstClauseMinChars = 24, firstClauseMaxChars = 60)

        var baselineFirstIdx = -1
        var eagerFirstIdx = -1
        tokens.forEachIndexed { idx, tok ->
            if (baseline.consume(tok).isNotEmpty() && baselineFirstIdx == -1) baselineFirstIdx = idx
            if (eager.consume(tok).isNotEmpty() && eagerFirstIdx == -1) eagerFirstIdx = idx
        }
        assertEquals("Baseline waits until final token for period", -1, baselineFirstIdx)
        val baselineFlush = baseline.flushRemainder()
        assertNotNull(baselineFlush)
        assertTrue("Eager chunker should emit first phrase early (idx=$eagerFirstIdx)", eagerFirstIdx in 1..6)
        println("BENCH chunker: eagerFirstTokenIndex=$eagerFirstIdx vs baselineWait=end(${tokens.size - 1})")
    }

    @Test
    fun benchmarkReflexCacheLoadVsColdGenerationTarget() {
        val dir = Files.createTempDirectory("tess_rfx_bench").toFile()
        try {
            val cache = ReflexAudioCache(dir)
            val entry = ReflexCatalog.ALL.first()
            val pcm = ShortArray(24_000) { i -> ((i * 37) % 10000 - 5000).toShort() }
            val env = listOf(AudioEnvelopeFrame(rms = 0.5f, lowEnergy = 0.4f, highZcr = 0.2f))
            val synth = SynthesizedSpeech(entry.text, FloatArray(0), pcm, 24_000, env, 1.0f, 450L, 0.45f)
            assertTrue(cache.save("kokoro-int8-v1_0", "af_heart", 1.0f, entry, synth))

            // Warm read benchmark (20 iterations)
            val t0 = System.nanoTime()
            repeat(20) {
                val loaded = cache.load("kokoro-int8-v1_0", "af_heart", 1.0f, entry)
                assertNotNull(loaded)
                assertEquals(24_000, loaded!!.pcm16.size)
            }
            val avgLoadMs = (System.nanoTime() - t0) / 1_000_000.0 / 20.0
            println("BENCH reflex_rfx_load: avg=${"%.2f".format(avgLoadMs)}ms (target <50ms)")
            assertTrue("Expected fast .rfx decode < 50ms, got ${avgLoadMs}ms", avgLoadMs < 50.0)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun benchmarkStreamingOllamaEmitsFirstPhraseBeforeStreamCompletes() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val ndjson = listOf(
                """{"message":{"content":"Honestly, I think "},"done":false}""",
                """{"message":{"content":"that works really well, "},"done":false}""",
                """{"message":{"content":"especially for quick desk chats."},"done":true}""",
            ).joinToString("\n")
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "application/x-ndjson")
                    .setBody(ndjson)
                    .throttleBody(65, 80, TimeUnit.MILLISECONDS)
            )
            val tracker = LatencyTracker()
            val brain = TessBrain(InMemoryTessRepository(), latencyTracker = tracker)
            val settings = CompanionSettings(
                backendMode = BackendMode.OLLAMA_DIRECT,
                serverUrl = server.url("").toString().trimEnd('/'),
                modelName = "qwen2.5:7b",
            )
            val turnId = tracker.beginTurn(ResponseTier.CONVERSATION)
            var firstSentenceMs = -1L
            val t0 = System.nanoTime() / 1_000_000L
            val sentences = mutableListOf<String>()
            val reply = brain.generateReplyStream(
                userText = "Does streaming help?",
                settings = settings,
                onVisibleTextUpdate = {},
                onSentenceReady = {
                    if (firstSentenceMs == -1L) firstSentenceMs = (System.nanoTime() / 1_000_000L) - t0
                    sentences += it
                },
                eagerFirstClause = true,
                turnId = turnId,
            )
            val totalMs = (System.nanoTime() / 1_000_000L) - t0
            assertTrue(sentences.isNotEmpty())
            assertTrue("Expected reply to contain final clause", reply.text.contains("desk chats"))
            println("BENCH ollama_stream: firstPhrase=${firstSentenceMs}ms total=${totalMs}ms chunks=${sentences.size}")
            assertTrue("First phrase should arrive before stream finishes", firstSentenceMs < totalMs)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun threeTierCoordinatorRoutesReflexConversationAndDeepThinking() {
        var now = 0L
        val coordinator = ResponseTierCoordinator(clockMs = { now })
        val settings = CompanionSettings(reflexModeEnabled = true)

        val d1 = coordinator.route("Hey!", settings)
        assertEquals(ResponseTier.REFLEX, d1.tier)
        assertNotNull(d1.reflexEntry)

        val d2 = coordinator.route("Tell me about coffee", settings)
        assertEquals(ResponseTier.CONVERSATION, d2.tier)
        assertTrue(d2.eagerFirstClause)
        assertEquals(110, d2.maxTokens)

        val d3 = coordinator.route("Explain how quantum tunneling works in modern flash memory chips", settings)
        assertEquals(ResponseTier.DEEP_THINKING, d3.tier)
        assertNotNull("First deep thinking turn should offer verbal filler", d3.thinkingFiller)
        assertEquals(260, d3.maxTokens)

        // Immediate second deep query respects filler cooldown
        now = 10_000L
        val d4 = coordinator.route("Compare pros and cons of lithium iron phosphate versus NMC batteries", settings)
        assertEquals(ResponseTier.DEEP_THINKING, d4.tier)
        assertEquals(null, d4.thinkingFiller)

        // KV block quantization preserves shared prefix cleanly
        val history = (1..10).map { ChatMessage(role = if (it % 2 == 1) "user" else "assistant", content = "Turn $it") }
        val prompt = Qwen3PromptBuilder.buildPrompt("Hello", "", history, contextSize = 2048, historyBlockStep = 4)
        assertTrue(prompt.contains("Turn 10"))
    }
}
