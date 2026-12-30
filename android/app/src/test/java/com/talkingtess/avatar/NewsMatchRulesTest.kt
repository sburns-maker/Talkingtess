package com.talkingtess.avatar

import com.talkingtess.avatar.news.NewsHeadline
import com.talkingtess.avatar.news.NewsMatch
import com.talkingtess.avatar.news.NewsMatchRules
import com.talkingtess.avatar.news.NewsRadar
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

class NewsMatchRulesTest {
    private val now = 1_800_000_000_000L

    private fun h(source: String, headline: String, time: Long = now, link: String = "https://www.bbc.co.uk/news/test") =
        NewsHeadline(source, headline, link, time)

    @Test fun matchesIndependentSimilarFreshHeadlines() {
        assertTrue(NewsMatchRules.matches(h("a", "Storm disrupts major rail services across northern Europe"), h("b", "Major storm disrupts rail services across northern Europe"), now))
    }

    @Test fun refusesSameSourceOrStale() {
        val a = h("a", "Storm disrupts major rail services across northern Europe")
        assertFalse(NewsMatchRules.matches(a, a, now))
        assertFalse(NewsMatchRules.matches(a, h("b", a.title, now - 25 * 3600000L), now))
    }

    @Test fun rejectsDifferentNumbersNegationAndUnrelatedNews() {
        val a = h("a", "Storm disrupts 20 major rail services across northern Europe")
        assertFalse(NewsMatchRules.matches(a, h("b", "Storm disrupts 30 major rail services across northern Europe"), now))
        assertFalse(NewsMatchRules.matches(a, h("b", "Storm does not disrupt 20 major rail services across northern Europe"), now))
        assertFalse(NewsMatchRules.matches(a, h("b", "Local council announces new park project"), now))
    }

    @Test fun dedupIgnoresWordOrderAndCase() {
        assertEquals(NewsMatchRules.fingerprint("Storm disrupts rail services"), NewsMatchRules.fingerprint("Rail services disrupts storm"))
    }

    @Test fun recognizesOnlyExplicitNewsRequests() {
        assertTrue(NewsRadar.isNewsRequest("What's the news?"))
        assertTrue(NewsRadar.isNewsRequest("check news"))
        assertTrue(NewsRadar.isNewsRequest("Hey Tess, breaking news"))
        assertFalse(NewsRadar.isNewsRequest("I heard some interesting news yesterday"))
    }

    @Test fun matchesRealisticCrossNewsroomHeadlinesAndClustersThreeSources() {
        val bbc = h("BBC News", "Organisers detained after 21 die at Tiakola concert crush in Cameroon", now - 30 * 60_000L, "https://www.bbc.co.uk/news/1")
        val guard = h("The Guardian", "At least 21 die in Cameroon stadium crush before show by French rapper Tiakola", now - 45 * 60_000L, "https://www.theguardian.com/world/1")
        val cnn = h("CNN", "21 die after concert stadium crush in Cameroon as organisers detained", now - 20 * 60_000L, "https://www.cnn.com/2026/12/29/world/1")
        val fluffA = h("BBC News", "New celebrity recipe trend sparks viral kitchen baking debate online", now - 10 * 60_000L)
        val fluffB = h("The Guardian", "New celebrity recipe trend sparks viral kitchen baking debate online", now - 10 * 60_000L)

        val clusters = NewsMatchRules.clusterMatches(listOf(bbc, guard, cnn, fluffA, fluffB), now)
        assertEquals(2, clusters.size)
        val top = clusters.first()
        assertEquals(3, top.sources.size)
        assertTrue("Breaking 3-source story should outrank fluff", top.significanceScore > clusters.last().significanceScore)
        assertTrue("Breaking story should meet proactive threshold", top.significanceScore >= NewsMatchRules.MIN_PROACTIVE_SIGNIFICANCE)
        assertTrue("Lifestyle fluff should stay below proactive threshold", clusters.last().significanceScore < NewsMatchRules.MIN_PROACTIVE_SIGNIFICANCE)
    }

    @Test fun spokenLineSeparatesFactsFromCommentaryAndRespectsFamilyMode() {
        val m = NewsMatch(
            h("BBC News", "Emergency UN meeting called after major Cuba strikes", now, "https://www.bbc.co.uk/news/cuba"),
            h("CNN", "Alexa tell me emergency UN meeting after major Cuba strikes", now, "https://www.cnn.com/world/cuba"),
        )
        val raw = m.spokenLine(familyFriendly = false, openerVariant = 0)
        val clean = m.spokenLine(familyFriendly = true, openerVariant = 0)

        assertTrue("Uncensored opener should match roommate persona", raw.startsWith("Holy shit, Sean."))
        assertTrue("Facts label required", raw.contains("Facts reported:"))
        assertTrue("Commentary label required", raw.contains("My take:"))
        assertFalse("External headline wake words must be sanitized", raw.contains("Alexa", ignoreCase = true))
        assertFalse("Family mode must avoid profanity", clean.contains("shit", ignoreCase = true))
    }

    @Test fun parsesCnnNewsSitemapIgnoringImageLocAndValidatesHosts() {
        val xml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9"
                    xmlns:news="http://www.google.com/schemas/sitemap-news/0.9"
                    xmlns:image="http://www.google.com/schemas/sitemap-image/1.1">
              <url>
                <loc>https://www.cnn.com/2026/12/29/world/test-story</loc>
                <lastmod>2026-12-29T12:00:00Z</lastmod>
                <news:news>
                  <news:publication><news:name>CNN</news:name><news:language>en</news:language></news:publication>
                  <news:publication_date>2026-12-29T11:55:00Z</news:publication_date>
                  <news:title>Major storm disrupts rail services across northern Europe</news:title>
                </news:news>
                <image:image><image:loc>https://media.cnn.com/should-be-ignored.jpg</image:loc></image:image>
              </url>
              <url>
                <loc>https://evil.example.com/spoof</loc>
                <news:news>
                  <news:publication_date>2026-12-29T11:55:00Z</news:publication_date>
                  <news:title>Spoofed domain should be dropped</news:title>
                </news:news>
              </url>
            </urlset>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val items = NewsRadar.parseNewsSitemap("CNN", xml, enforceHostAllowlist = true)
        assertEquals(1, items.size)
        assertEquals("https://www.cnn.com/2026/12/29/world/test-story", items[0].link)
        assertEquals("Major storm disrupts rail services across northern Europe", items[0].title)
    }

    @Test fun endToEndThreeFeedNewsRadarViaMockWebServer() = runBlocking {
        val server = MockWebServer()
        server.start()
        try {
            val nowInstant = Instant.ofEpochMilli(now)
            val rfcDate = DateTimeFormatter.RFC_1123_DATE_TIME.withZone(ZoneOffset.UTC).format(nowInstant)
            val isoDate = nowInstant.toString()

            val bbcXml = """
                <rss version="2.0"><channel>
                  <item><title>Major earthquake strikes coastal region forcing emergency evacuation</title>
                    <link>https://www.bbc.co.uk/news/quake</link><pubDate>$rfcDate</pubDate></item>
                </channel></rss>
            """.trimIndent()
            val guardXml = """
                <rss version="2.0"><channel>
                  <item><title>Emergency evacuation after major earthquake strikes coastal region</title>
                    <link>https://www.theguardian.com/world/quake</link><pubDate>$rfcDate</pubDate></item>
                </channel></rss>
            """.trimIndent()
            val cnnXml = """
                <urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9"
                        xmlns:news="http://www.google.com/schemas/sitemap-news/0.9">
                  <url><loc>https://www.cnn.com/world/quake</loc>
                    <news:news><news:publication_date>$isoDate</news:publication_date>
                      <news:title>Major earthquake strikes coastal region triggering emergency evacuation</news:title>
                    </news:news></url>
                </urlset>
            """.trimIndent()

            val radar = NewsRadar(
                feeds = listOf(
                    NewsRadar.Feed("BBC News", server.url("/bbc.xml").toString(), NewsRadar.FeedFormat.RSS),
                    NewsRadar.Feed("The Guardian", server.url("/guard.xml").toString(), NewsRadar.FeedFormat.RSS),
                    NewsRadar.Feed("CNN", server.url("/cnn.xml").toString(), NewsRadar.FeedFormat.NEWS_SITEMAP),
                ),
                client = OkHttpClient(),
                enforceHostAllowlist = true,
            )
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse =
                    when (request.path) {
                        "/bbc.xml" -> MockResponse().setBody(bbcXml)
                        "/guard.xml" -> MockResponse().setBody(guardXml)
                        "/cnn.xml" -> MockResponse().setBody(cnnXml)
                        else -> MockResponse().setResponseCode(404)
                    }
            }
            val found = radar.find(nowMs = now)
            assertEquals(1, found.size)
            assertEquals(3, found[0].sources.size)
            assertTrue(found[0].attribution.contains("3 sources"))
        } finally {
            server.shutdown()
        }
    }
}
