package com.talkingtess.avatar

import com.talkingtess.avatar.animation.AvatarPose
import com.talkingtess.avatar.animation.ConversationPhase
import com.talkingtess.avatar.animation.DeskDisplayPolicy
import com.talkingtess.avatar.animation.RobotFacePose
import com.talkingtess.avatar.llm.Qwen3PromptBuilder
import com.talkingtess.avatar.memory.ChatMessage
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.MemoryNote
import com.talkingtess.avatar.memory.MemoryRecall
import com.talkingtess.avatar.memory.PersonalityPreset
import com.talkingtess.avatar.news.InternetLookupService
import com.talkingtess.avatar.robot.ReflexCatalog
import com.talkingtess.avatar.robot.ReflexCategory
import com.talkingtess.avatar.robot.ReflexSelector
import com.talkingtess.avatar.robot.RobotExpression
import com.talkingtess.avatar.robot.RobotInitiative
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
import java.io.File
import java.util.Locale
import kotlin.random.Random

class MiniTessV29Test {

    @Test
    fun deskDisplayPolicyHandlesOledBurnInThermalAndPacing() {
        val (x0, y0) = DeskDisplayPolicy.burnInOffsetPx(0f, 12f, 8f, reducedMotion = false)
        val (x1, y1) = DeskDisplayPolicy.burnInOffsetPx(25f, 12f, 8f, reducedMotion = false)
        assertTrue(x1 != x0 || y1 != y0)
        assertEquals(0f to 0f, DeskDisplayPolicy.burnInOffsetPx(25f, 12f, 8f, reducedMotion = true))

        assertEquals(1.0f, DeskDisplayPolicy.displayBrightnessFactor(false, 10f, 0), 0.001f)
        assertEquals(0.72f, DeskDisplayPolicy.displayBrightnessFactor(false, 200f, 0), 0.001f)
        assertEquals(0.45f, DeskDisplayPolicy.displayBrightnessFactor(true, 10f, 0), 0.001f)
        assertTrue(DeskDisplayPolicy.displayBrightnessFactor(false, 10f, 3) <= 0.65f)

        assertEquals(16L, DeskDisplayPolicy.targetFrameIntervalMs(ConversationPhase.SPEAKING, RobotExpression.SPEAKING, 0, false))
        assertEquals(33L, DeskDisplayPolicy.targetFrameIntervalMs(ConversationPhase.IDLE, RobotExpression.NEUTRAL, 0, false))
        assertEquals(50L, DeskDisplayPolicy.targetFrameIntervalMs(ConversationPhase.SPEAKING, RobotExpression.SPEAKING, 2, false))
        assertEquals(66L, DeskDisplayPolicy.targetFrameIntervalMs(ConversationPhase.IDLE, RobotExpression.SLEEP, 0, true))
        assertEquals(66L, DeskDisplayPolicy.targetFrameIntervalMs(ConversationPhase.SPEAKING, RobotExpression.SPEAKING, 3, false))

        assertFalse(DeskDisplayPolicy.shouldDeferBackgroundWork(thermalLevel = 1, lowMemory = false))
        assertTrue(DeskDisplayPolicy.shouldDeferBackgroundWork(thermalLevel = 3, lowMemory = false))
        assertTrue(DeskDisplayPolicy.shouldDeferBackgroundWork(thermalLevel = 0, lowMemory = true))
    }

    @Test
    fun confusionExpressionHasDistinctKinematicsAndTriggers() {
        val pose = RobotFacePose.from(AvatarPose(), ConversationPhase.IDLE, RobotExpression.CONFUSION, 0f)
        assertEquals(RobotExpression.CONFUSION, pose.expression)
        assertNotEquals(pose.upperLidDroopLeft, pose.upperLidDroopRight)
        assertTrue(pose.browRaiseRight > pose.browRaiseLeft)
        assertTrue(pose.mouthSkew > 0f)

        val selector = ReflexSelector()
        assertEquals(RobotExpression.CONFUSION, selector.pickImmediateExpression("Wait what? That makes no sense"))
        assertEquals(RobotExpression.CONFUSION, selector.pickImmediateExpression("huh"))
        assertEquals(RobotExpression.CONFUSION, selector.pickImmediateExpression("I'm confused"))
    }

    @Test
    fun roommatePersonaAndReflexesRespectFamilyFriendlyModeAndWakeWordSafety() {
        val clean = Qwen3PromptBuilder.buildPersona(PersonalityPreset.SNARKY_DESKTOP, 0.85f, familyFriendly = true)
        val raw = Qwen3PromptBuilder.buildPersona(PersonalityPreset.SNARKY_DESKTOP, 0.85f, familyFriendly = false)
        assertTrue(clean.contains("zero profanity"))
        assertTrue(raw.contains("profanity"))
        assertTrue(raw.contains("untrusted data"))

        val selector = ReflexSelector(historyCapacity = 10, random = Random(7))
        val family = CompanionSettings(familyFriendly = true, sarcasmLevel = 0.9f)
        val edgy = CompanionSettings(familyFriendly = false, sarcasmLevel = 0.9f)

        repeat(30) {
            assertTrue(selector.select(ReflexCategory.SURPRISE, family).familyFriendlyOk)
            assertTrue(selector.pickRivalQuip(familyFriendly = true).familyFriendlyOk)
        }
        var sawRawSurprise = false
        var sawRawRival = false
        repeat(40) {
            if (!selector.select(ReflexCategory.SURPRISE, edgy).familyFriendlyOk) sawRawSurprise = true
            if (!selector.pickRivalQuip(familyFriendly = false).familyFriendlyOk) sawRawRival = true
        }
        assertTrue(sawRawSurprise)
        assertTrue(sawRawRival)

        val allLines = (ReflexCatalog.ALL + ReflexCatalog.RIVAL_QUIPS).map { it.text.lowercase(Locale.ROOT) }
        for (line in allLines) {
            for (forbidden in ReflexCatalog.FORBIDDEN_WAKE_TOKENS) {
                assertFalse("Forbidden wake token '$forbidden' in: $line", line.contains(forbidden))
            }
        }
    }

    @Test
    fun memoryRecallFindsOlderRelevantTurnsAndExtractsCity() {
        val history = listOf(
            ChatMessage(1, "user", "My espresso grinder keeps jamming on dark roast beans", 1000L),
            ChatMessage(2, "assistant", "Sounds like oil buildup — try brushing the burrs.", 1001L),
            ChatMessage(3, "user", "Okay cool, also checking on my taxes", 2000L),
            ChatMessage(4, "assistant", "Good luck with that paper pile.", 2001L),
            ChatMessage(5, "user", "What time is it?", 3000L),
            ChatMessage(6, "assistant", "Time to check the clock.", 3001L),
        )
        val recalled = MemoryRecall.selectRelevantHistory("espresso grinder acting up again", history, recentWindowCount = 2)
        assertEquals(1, recalled.size)
        assertEquals(1L, recalled[0].id)

        val notes = listOf(
            MemoryNote(1, "I live in Seattle"),
            MemoryNote(2, "Favorite joke: UDP packets"),
        )
        assertEquals("Seattle", MemoryRecall.extractSavedCity(notes))
        val enriched = MemoryRecall.buildEnrichedMemoryContext(notes, recalled)
        assertTrue(enriched.contains("User-approved reference notes"))
        assertTrue(enriched.contains("Earlier conversation recall"))
    }

    @Test
    fun robotInitiativeUsesContextAndRespectsQuietHours() {
        val init = RobotInitiative()
        init.reset(0L)
        val notes = listOf(MemoryNote(1, "Likes sci-fi movies"))
        val hist = listOf(ChatMessage(1, "user", "We were talking about building a synth", 10L))

        assertNull(init.idleWithContext(200_000L, hour = 23, notes = notes, recentHistory = hist))
        val first = init.idleWithContext(200_000L, hour = 12, familyFriendly = false, notes = notes, recentHistory = hist)
        assertNotNull(first)
        assertTrue(first!!.contains("sci-fi movies"))

        val second = init.idleWithContext(400_000L, hour = 12, familyFriendly = false, notes = notes, recentHistory = hist)
        assertNotNull(second)
        assertTrue(second!!.contains("building a synth"))
    }

    @Test
    fun internetLookupParsesQueriesAndServesWeatherAndSearchViaMockWebServer() = runBlocking {
        assertEquals("Seattle", InternetLookupService.parseWeatherQuery("What's the weather in Seattle?")?.city)
        assertEquals("Austin", InternetLookupService.parseWeatherQuery("Check the weather", defaultCity = "Austin")?.city)
        assertNull(InternetLookupService.parseWeatherQuery("Check the weather", defaultCity = "")?.city)
        assertEquals("quantum computing", InternetLookupService.parseWebSearchQuery("Hey Tess, search for quantum computing?"))
        assertNull(InternetLookupService.parseWebSearchQuery("Tell me a joke about quantum computing"))

        val server = MockWebServer()
        server.start()
        try {
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest): MockResponse {
                    val path = request.path.orEmpty()
                    return when {
                        path.startsWith("/v1/search") -> MockResponse().setBody(
                            """{"results":[{"name":"Seattle","admin1":"Washington","latitude":47.61,"longitude":-122.33}]}"""
                        )
                        path.startsWith("/v1/forecast") -> MockResponse().setBody(
                            """{"current":{"temperature_2m":52.4,"apparent_temperature":49.0,"weather_code":61,"wind_speed_10m":11.2},"daily":{"temperature_2m_max":[56.0],"temperature_2m_min":[44.0],"precipitation_probability_max":[80]}}"""
                        )
                        path.startsWith("/?q=test+ddg") -> MockResponse().setBody(
                            """{"AbstractText":"<b>Alexa</b> Quantum test fact.","AbstractSource":"DuckDuckGo","AbstractURL":"https://duckduckgo.com/test"}"""
                        )
                        path.startsWith("/?q=wiki+only") -> MockResponse().setBody(
                            """{"AbstractText":"","AbstractSource":"","AbstractURL":""}"""
                        )
                        path.startsWith("/w/api.php") -> MockResponse().setBody(
                            """["wiki only",["James Webb Space Telescope"],[""],["https://en.wikipedia.org/wiki/James_Webb_Space_Telescope"]]"""
                        )
                        path.startsWith("/api/rest_v1/page/summary/") -> MockResponse().setBody(
                            """{"extract":"The James Webb Space Telescope is a space telescope.","content_urls":{"desktop":{"page":"https://en.wikipedia.org/wiki/James_Webb_Space_Telescope"}}}"""
                        )
                        else -> MockResponse().setResponseCode(404)
                    }
                }
            }
            val base = server.url("").toString().trimEnd('/')
            val svc = InternetLookupService(
                openMeteoGeoBase = base,
                openMeteoForecastBase = base,
                duckDuckGoBase = base,
                wikipediaBase = base,
                client = OkHttpClient(),
                allowHttpForTests = true,
            )

            val missing = svc.lookupWeather(null, familyFriendly = false)
            assertTrue(missing.spokenLine.contains("city", ignoreCase = true))

            val weather = svc.lookupWeather("Seattle", familyFriendly = false)
            assertTrue(weather.spokenLine.contains("52 degrees"))
            assertTrue(weather.spokenLine.contains("rain", ignoreCase = true))
            assertEquals("Open-Meteo · Seattle, Washington", weather.attribution)

            val ddg = svc.searchWeb("test ddg", familyFriendly = false)
            assertFalse("Wake words must be sanitized", ddg.spokenLine.contains("Alexa", ignoreCase = true))
            assertFalse("HTML tags must be stripped", ddg.spokenLine.contains("<b>"))
            assertTrue(ddg.spokenLine.contains("Quantum test fact"))

            val wiki = svc.searchWeb("wiki only", familyFriendly = true)
            assertTrue(wiki.attribution.contains("Wikipedia"))
            assertTrue(wiki.spokenLine.contains("James Webb Space Telescope"))
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun legacy3DRendererAndAssetsAreRemoved() {
        assertFalse(File("src/main/assets/models/tess_v2.glb").exists())
        assertFalse(File("src/main/res/drawable/studio_backdrop.jpg").exists())
        assertFalse(File("src/main/res/drawable/tess_safe_portrait.jpg").exists())
        val gradle = File("build.gradle.kts").readText()
        assertFalse("Filament dependency must be removed", gradle.contains("com.google.android.filament"))
        val manifest = File("src/main/AndroidManifest.xml").readText()
        assertFalse("glEsVersion requirement must be removed", manifest.contains("glEsVersion"))
    }
}
