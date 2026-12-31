package com.talkingtess.avatar

import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.animation.BlendshapeIndex
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.DeskDisplayPolicy
import com.talkingtess.avatar.animation.RobotFacePose
import com.talkingtess.avatar.hardware.ActuatorConnectionState
import com.talkingtess.avatar.hardware.Esp32ServoProtocol
import com.talkingtess.avatar.hardware.HeadGesture
import com.talkingtess.avatar.hardware.HeadMotionController
import com.talkingtess.avatar.hardware.HeadPoseCommand
import com.talkingtess.avatar.hardware.ServoCalibrationConfig
import com.talkingtess.avatar.memory.ChatMessage
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.MemoryNote
import com.talkingtess.avatar.memory.MemoryRecall
import com.talkingtess.avatar.news.NewsHeadline
import com.talkingtess.avatar.news.NewsMatch
import com.talkingtess.avatar.news.NewsRadar
import com.talkingtess.avatar.robot.AutonomyAction
import com.talkingtess.avatar.robot.AutonomyScheduler
import com.talkingtess.avatar.robot.ReflexSelector
import com.talkingtess.avatar.robot.RobotExpression
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicBoolean

class MiniTessV291Test {

    @Test
    fun allTwelvePlusExpressionsHaveDistinctKinematicsAndTriggers() {
        val base = AvatarPose()
        val happy = RobotFacePose.from(base, ConversationPhase.IDLE, RobotExpression.HAPPINESS, 0f)
        val excited = RobotFacePose.from(base, ConversationPhase.IDLE, RobotExpression.EXCITEMENT, 0.2f)
        val concern = RobotFacePose.from(base, ConversationPhase.IDLE, RobotExpression.CONCERN, 0f)
        val annoyed = RobotFacePose.from(base, ConversationPhase.IDLE, RobotExpression.ANNOYANCE, 0f)
        val sleepy = RobotFacePose.from(base, ConversationPhase.IDLE, RobotExpression.SLEEPINESS, 0f)
        val sarcasm = RobotFacePose.from(base, ConversationPhase.IDLE, RobotExpression.SARCASM, 0f)
        val confused = RobotFacePose.from(base, ConversationPhase.IDLE, RobotExpression.CONFUSION, 0f)

        assertTrue(happy.smile >= 0.8f)
        assertTrue(excited.browRaiseLeft >= 0.7f && excited.smile >= 0.85f)
        assertTrue(concern.browTiltLeft < 0f && concern.browTiltRight > 0f)
        assertTrue(annoyed.browTiltLeft > 0f && annoyed.browTiltRight < 0f && annoyed.upperLidDroopLeft >= 0.4f)
        assertTrue(!sleepy.sleeping && sleepy.upperLidDroopLeft >= 0.65f)
        assertTrue(sarcasm.browRaiseRight > sarcasm.browRaiseLeft && sarcasm.mouthSkew < 0f)
        assertNotEquals(confused.upperLidDroopLeft, confused.upperLidDroopRight)

        assertEquals(16L, DeskDisplayPolicy.targetFrameIntervalMs(ConversationPhase.IDLE, RobotExpression.EXCITEMENT, 0, false))
        assertEquals(50L, DeskDisplayPolicy.targetFrameIntervalMs(ConversationPhase.IDLE, RobotExpression.SLEEPINESS, 0, false))

        val sel = ReflexSelector()
        assertEquals(RobotExpression.EXCITEMENT, sel.pickImmediateExpression("hell yeah let's go!"))
        assertEquals(RobotExpression.CONCERN, sel.pickImmediateExpression("I had a really rough day"))
        assertEquals(RobotExpression.ANNOYANCE, sel.pickImmediateExpression("ugh this stupid bug is annoying"))
        assertEquals(RobotExpression.SARCASM, sel.pickImmediateExpression("oh genius"))
        assertEquals(RobotExpression.HAPPINESS, sel.pickImmediateExpression("I'm so happy today"))
    }

    @Test
    fun recurringTopicDetectionEnrichesPromptContext() {
        val history = listOf(
            ChatMessage(1, "user", "Working on my espresso grinder calibration again", 1000L),
            ChatMessage(2, "assistant", "Sounds oily.", 1001L),
            ChatMessage(3, "user", "The espresso grinder jammed twice this morning", 2000L),
            ChatMessage(4, "assistant", "Try cleaning the burrs.", 2001L),
            ChatMessage(5, "user", "Also ordered parts for the ESP32 enclosure", 3000L),
        )
        val topics = MemoryRecall.detectRecurringTopics(history, minOccurrences = 2)
        assertTrue(topics.contains("espresso"))
        assertTrue(topics.contains("grinder"))
        assertFalse(topics.contains("enclosure"))

        val enriched = MemoryRecall.buildEnrichedMemoryContext(
            notes = listOf(MemoryNote(1, "Prefers dry humor")),
            recalledTurns = emptyList(),
            recurringTopics = topics,
        )
        assertTrue(enriched.contains("Recurring user topics"))
        assertTrue(enriched.contains("espresso"))
    }

    @Test
    fun newsRadarCachesResultsAndFallsBackDuringTransientOutage() = runBlocking {
        val server = MockWebServer()
        server.start()
        val failAll = AtomicBoolean(false)
        val now = 1_800_000_000_000L
        val rfcDate = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC).format(Instant.ofEpochMilli(now))
        val isoDate = Instant.ofEpochMilli(now).toString()

        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (failAll.get()) return MockResponse().setResponseCode(503)
                return when (request.path) {
                    "/bbc.xml" -> MockResponse().setBody(
                        """<rss version="2.0"><channel><item><title>Major storm disrupts rail services across northern Europe</title><link>https://www.bbc.co.uk/news/1</link><pubDate>$rfcDate</pubDate></item></channel></rss>"""
                    )
                    "/cnn.xml" -> MockResponse().setBody(
                        """<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9" xmlns:news="http://www.google.com/schemas/sitemap-news/0.9"><url><loc>https://www.cnn.com/world/1</loc><news:news><news:publication_date>$isoDate</news:publication_date><news:title>Major storm disrupts rail services across northern Europe</news:title></news:news></url></urlset>"""
                    )
                    else -> MockResponse().setResponseCode(404)
                }
            }
        }
        try {
            val radar = NewsRadar(
                feeds = listOf(
                    NewsRadar.Feed("BBC News", server.url("/bbc.xml").toString(), NewsRadar.FeedFormat.RSS),
                    NewsRadar.Feed("CNN", server.url("/cnn.xml").toString(), NewsRadar.FeedFormat.NEWS_SITEMAP),
                ),
                client = OkHttpClient(),
                enforceHostAllowlist = true,
            )

            val first = radar.findWithCache(nowMs = now, cacheTtlMs = 5 * 60_000L)
            assertEquals(1, first.matches.size)
            assertFalse(first.fromFallbackCache)
            assertEquals(2, first.healthySources.size)
            val reqCountAfterFirst = server.requestCount

            // Within TTL -> cache reused, zero extra HTTP calls
            val cached = radar.findWithCache(nowMs = now + 60_000L, cacheTtlMs = 5 * 60_000L)
            assertEquals(reqCountAfterFirst, server.requestCount)
            assertEquals(1, cached.matches.size)

            // Past TTL and outage -> falls back gracefully to prior cached snapshot
            failAll.set(true)
            val fallback = radar.findWithCache(nowMs = now + 10 * 60_000L, cacheTtlMs = 5 * 60_000L, maxFallbackAgeMs = 60 * 60_000L)
            assertTrue(fallback.fromFallbackCache)
            assertEquals(1, fallback.matches.size)

            val morningLine = fallback.matches.first().spokenLine(familyFriendly = false, openerVariant = 1, localHour = 8)
            assertTrue(morningLine.contains("this morning"))
            assertTrue(morningLine.contains("Facts reported:"))
            assertTrue(morningLine.contains("My take:"))
            assertTrue(fallback.matches.first().attributionWithTimestamp(now + 120_000L).contains("2m ago"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun simulatedEsp32SafetyLockCalibrationGesturesAndEstopWorkEndToEnd() {
        var fakeNow = 1_000L
        val ctrl = HeadMotionController(clockMs = { fakeNow })
        ctrl.enabled = true
        assertTrue(ctrl.connect("SIMULATED"))
        assertEquals(ActuatorConnectionState.CONNECTED, ctrl.connectionState)

        // Safe startup invariant: automatic motion blocked until calibrated & armed
        assertFalse(ctrl.isLiveMovementPermitted)
        assertNull(ctrl.stepAndMaybeSend(AvatarPose(), RobotExpression.EXCITEMENT, ConversationPhase.IDLE, 0.03f, nowMs = fakeNow))

        // Calibration jog, inversion, offset, and soft limit clamping
        ctrl.calibration = ServoCalibrationConfig(
            panMinDeg = -30f,
            panMaxDeg = 30f,
            tiltMinDeg = -10f,
            tiltMaxDeg = 15f,
            panCenterOffsetDeg = 5f,
            invertPan = true,
            maxSpeedDegPerSec = 80f,
            isCalibrated = true,
            liveMovementArmed = true,
        )
        assertTrue(ctrl.isLiveMovementPermitted)
        val clamped = ctrl.calibration.apply(HeadPoseCommand(yawDeg = 50f, pitchDeg = 40f, speedDegPerSec = 150f))
        assertEquals(-25f, clamped.yawDeg, 0.01f) // inverted -> -30 clamped + 5 offset
        assertEquals(15f, clamped.pitchDeg, 0.01f)
        assertEquals(80f, clamped.speedDegPerSec, 0.01f)

        // Trigger gesture + speech-sync motion
        assertTrue(ctrl.triggerGesture(HeadGesture.NOD))
        val weights = FloatArray(BlendshapeIndex.COUNT).apply { this[BlendshapeIndex.JAW_OPEN] = 0.8f }
        fakeNow += 100L
        val sent = ctrl.stepAndMaybeSend(AvatarPose(morphWeights = weights), RobotExpression.SPEAKING, ConversationPhase.SPEAKING, 0.1f, nowMs = fakeNow)
        assertNotNull(sent)
        assertTrue(ctrl.simulator.sentFrames.isNotEmpty())

        // Emergency stop immediately latches halt & sends ESTOP CRC frame
        assertTrue(ctrl.emergencyStop())
        assertTrue(ctrl.estopLatched)
        assertTrue(ctrl.simulator.simulatedEstopLatched)
        assertFalse(ctrl.isLiveMovementPermitted)
        assertEquals("OK ESTOP", ctrl.simulator.lastAck.raw)
        fakeNow += 200L
        assertNull(ctrl.stepAndMaybeSend(AvatarPose(), RobotExpression.SURPRISE, ConversationPhase.IDLE, 0.1f, nowMs = fakeNow))

        // Clear E-STOP leaves live movement disarmed until explicitly re-armed
        assertTrue(ctrl.clearEmergencyStop(rearmLive = false))
        assertFalse(ctrl.estopLatched)
        assertFalse(ctrl.simulator.simulatedEstopLatched)
        assertFalse(ctrl.isLiveMovementPermitted)

        // Verify protocol framing + ACK parsing
        val estopFrame = Esp32ServoProtocol.encodeEmergencyStop()
        assertTrue(estopFrame.startsWith("TESS1 ESTOP C:"))
        assertTrue(Esp32ServoProtocol.parseAck("OK ESTOP").ok)
        assertTrue(Esp32ServoProtocol.parseAck("OK RESUME").ok)

        // Unexpected disconnect recovery
        ctrl.simulator.simulateUnexpectedDisconnect()
        assertEquals(ActuatorConnectionState.ERROR, ctrl.connectionState)
        assertTrue(ctrl.connect("SIMULATED"))
        assertEquals(ActuatorConnectionState.CONNECTED, ctrl.connectionState)
    }

    @Test
    fun autonomySchedulerProgressionCooldownAndLongRunningStability() {
        val sched = AutonomyScheduler()
        sched.reset(0L)
        val settings = CompanionSettings(
            autonomyEnabled = true,
            autonomyCooldownMinutes = 3,
            spontaneityLevel = 0.8f,
            quietHoursEnabled = true,
            quietHoursStart = 22,
            quietHoursEnd = 7,
            speakReplies = true,
            proactiveNewsEnabled = true,
        )

        // Idle -> Boredom -> Sleepiness -> Sleep progression
        assertEquals(RobotExpression.NEUTRAL, sched.resolveIdleExpression(60_000L, 12, true, 22, 7))
        assertEquals(RobotExpression.BOREDOM, sched.resolveIdleExpression(150_000L, 12, true, 22, 7))
        assertEquals(RobotExpression.SLEEPINESS, sched.resolveIdleExpression(260_000L, 12, true, 22, 7))
        assertEquals(RobotExpression.SLEEP, sched.resolveIdleExpression(400_000L, 12, true, 22, 7))
        assertEquals(RobotExpression.SLEEP, sched.resolveIdleExpression(10_000L, 23, true, 22, 7))

        // Thermal deferral pauses unsolicited speech
        val newsMatch = NewsMatch(
            NewsHeadline("BBC News", "Major event", "https://www.bbc.co.uk/news/x", 1_000L),
            NewsHeadline("CNN", "Major event", "https://www.cnn.com/world/x", 1_000L),
        )
        val hotAction = sched.evaluateTick(
            nowMs = 300_000L, localHour = 12, phase = ConversationPhase.IDLE,
            isSpeakingNow = false, isCameraBusy = false, thermalLevel = 3, lowMemory = false,
            settings = settings, pendingNews = newsMatch,
        )
        assertTrue(hotAction is AutonomyAction.UpdateExpression)

        // Normal thermal triggers news alert first
        val newsAction = sched.evaluateTick(
            nowMs = 300_000L, localHour = 12, phase = ConversationPhase.IDLE,
            isSpeakingNow = false, isCameraBusy = false, thermalLevel = 0, lowMemory = false,
            settings = settings, pendingNews = newsMatch,
        )
        assertTrue(newsAction is AutonomyAction.SpeakNews)

        // Immediate follow-up respects cooldown
        val blocked = sched.evaluateTick(
            nowMs = 310_000L, localHour = 12, phase = ConversationPhase.IDLE,
            isSpeakingNow = false, isCameraBusy = false, thermalLevel = 0, lowMemory = false,
            settings = settings, pendingNews = null,
        )
        assertTrue(blocked is AutonomyAction.UpdateExpression)

        // Long-running stability check: 10,000 simulated ticks with bounded outputs
        var simTime = 400_000L
        var spontaneousCount = 0
        repeat(10_000) {
            simTime += 15_000L
            val act = sched.evaluateTick(
                nowMs = simTime, localHour = 14, phase = ConversationPhase.IDLE,
                isSpeakingNow = false, isCameraBusy = false, thermalLevel = 0, lowMemory = false,
                settings = settings.copy(proactiveNewsEnabled = false),
                notes = listOf(MemoryNote(1, "Building a robot enclosure")),
                recentHistory = listOf(
                    ChatMessage(1, "user", "ESP32 wiring test", 1L),
                    ChatMessage(2, "user", "ESP32 servo calibration", 2L),
                ),
            )
            if (act is AutonomyAction.SpeakSpontaneous) {
                assertTrue(act.line.isNotBlank())
                assertFalse(act.line.contains("Alexa", ignoreCase = true))
                spontaneousCount++
            }
        }
        assertTrue("Expected bounded spontaneous chatter across 10k ticks, got $spontaneousCount", spontaneousCount > 50)
    }
}
