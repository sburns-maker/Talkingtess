package com.talkingtess.avatar

import com.talkingtess.avatar.ai.BudgetDecision
import com.talkingtess.avatar.ai.CloudUsageTracker
import com.talkingtess.avatar.ai.InMemoryUsageStore
import com.talkingtess.avatar.ai.TessBrain
import com.talkingtess.avatar.memory.BackendMode
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.InMemoryTessRepository
import com.talkingtess.avatar.security.CredentialStore
import com.talkingtess.avatar.security.InMemoryCredentialStore
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudAccelerationAndBudgetTest {

    @Test
    fun cloudSseStreamsTokensTracksUsageAndFallsBackWhenLimitExceeded() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val sseBody = listOf(
                """data: {"choices":[{"delta":{"content":"Oh, sure — "}}]}""",
                """data: {"choices":[{"delta":{"content":"cloud brain online and feeling mildly smug."}}],"usage":{"prompt_tokens":120,"completion_tokens":40}}""",
                "data: [DONE]",
                "",
            ).joinToString("\n\n")
            server.enqueue(
                MockResponse()
                    .setHeader("Content-Type", "text/event-stream")
                    .setBody(sseBody)
            )

            val creds = InMemoryCredentialStore("sk-test-secret-123456")
            assertEquals("sk-t••••3456", creds.maskedSummary())
            assertFalse(CredentialStore.maskKey("sk-test-secret-123456").contains("secret"))

            val usage = CloudUsageTracker(InMemoryUsageStore(), monthKeyProvider = { "2026-12" })
            val brain = TessBrain(
                memory = InMemoryTessRepository(),
                credentialStore = creds,
                usageTracker = usage,
            )
            val settings = CompanionSettings(
                backendMode = BackendMode.CLOUD_ACCELERATED,
                cloudBaseUrl = server.url("").toString().trimEnd('/') + "/v1",
                cloudModelName = "gpt-4o-mini",
                cloudMonthlyLimitUsd = 0.001f,
                cloudInputCostPer1MUsd = 10f,  // high rate so 120 prompt tokens triggers cap
                cloudOutputCostPer1MUsd = 10f,
                allowCloudCameraLabels = false,
            )

            val sentences = mutableListOf<String>()
            val reply1 = brain.generateReplyStream(
                userText = "Hello cloud Tess",
                settings = settings,
                onVisibleTextUpdate = {},
                onSentenceReady = { sentences += it },
                eagerFirstClause = true,
            )
            assertTrue(reply1.sourceLabel.contains("Cloud"))
            assertTrue(reply1.text.contains("mildly smug"))
            assertEquals(1, server.requestCount)
            assertEquals("Bearer sk-test-secret-123456", server.takeRequest().getHeader("Authorization"))
            assertTrue(usage.checkBudget(0.001f) is BudgetDecision.LimitReached)

            // Next request hits spending cap and falls back offline without hitting server again
            val reply2 = brain.generateReply("Hello again", settings)
            assertEquals("Budget Cap", reply2.sourceLabel)
            assertEquals(1, server.requestCount)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun monthlyRolloverAndManualResetClearUsage() {
        var month = "2026-12"
        val tracker = CloudUsageTracker(InMemoryUsageStore(), monthKeyProvider = { month })
        tracker.recordUsage(1000, 500, 1f, 2f)
        assertEquals(1, tracker.snapshot().totalRequests)
        assertTrue(tracker.snapshot().estimatedSpendUsd > 0.0)

        month = "2027-01"
        assertEquals(0, tracker.snapshot().totalRequests)
        assertEquals(0.0, tracker.snapshot().estimatedSpendUsd, 0.0)

        tracker.recordUsage(500, 250, 1f, 2f)
        tracker.resetUsage()
        assertEquals(0, tracker.snapshot().totalRequests)
    }
}
