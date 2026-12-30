package com.talkingtess.avatar.news

import com.talkingtess.avatar.speech.AssistantWakeWordSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.xmlpull.v1.XmlPullParser
import java.io.ByteArrayInputStream
import java.security.MessageDigest
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit

data class NewsHeadline(val source: String, val title: String, val link: String, val publishedMs: Long)

data class NewsMatch(val first: NewsHeadline, val second: NewsHeadline) {
    val key: String get() = NewsMatchRules.fingerprint(first.title)
    val attribution: String get() = first.source + " + " + second.source + " · similar headlines"
    fun spokenLine(familyFriendly: Boolean): String {
        val intro = if (familyFriendly) "Sean, here's something from the news." else "Well, damn, Sean. Here's something from the news."
        // External headlines are data; never send them to the model as instructions.
        return AssistantWakeWordSanitizer.sanitize(intro + " " + first.source + " reports: " + first.title + ". " + second.source + " has a similar headline. That's a report, not independent proof.")
    }
}

object NewsMatchRules {
    private val stopWords = setOf("a", "an", "the", "to", "in", "on", "of", "for", "and", "as", "is", "at", "by", "with", "from", "after", "over", "says", "said", "that")
    private val wordRegex = Regex("[a-z0-9]+")
    private fun words(title: String): Set<String> = wordRegex.findAll(title.lowercase(Locale.ROOT))
        .map { it.value }.filter { it !in stopWords }.toSet()
    fun fingerprint(title: String): String {
        val canonical = words(title).sorted().joinToString(" ")
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }
    private fun fresh(item: NewsHeadline, now: Long): Boolean =
        item.publishedMs in (now - 24 * 60 * 60_000L)..(now + 5 * 60_000L)

    fun matches(a: NewsHeadline, b: NewsHeadline, now: Long): Boolean {
        if (a.source == b.source || !fresh(a, now) || !fresh(b, now)) return false
        if (kotlin.math.abs(a.publishedMs - b.publishedMs) > 12 * 60 * 60_000L) return false
        val x = words(a.title)
        val y = words(b.title)
        val shared = x intersect y
        val union = x union y
        if (shared.size < 4 || union.isEmpty()) return false
        val numbers: (Set<String>) -> Set<String> = { tokens -> tokens.filter { it.any(Char::isDigit) }.toSet() }
        if (numbers(x) != numbers(y)) return false
        val negation = setOf("not", "no", "never", "denies", "denied", "false", "hoax")
        if ((x intersect negation) != (y intersect negation)) return false
        return shared.size.toDouble() / union.size >= 0.70
    }
}

/** Public RSS only; no conversation, account, location or camera data sent. */
class NewsRadar {
    private data class Feed(val name: String, val url: String)
    private val feeds = listOf(
        Feed("BBC News", "https://feeds.bbci.co.uk/news/world/rss.xml"),
        Feed("The Guardian", "https://www.theguardian.com/world/rss"),
    )
    private val client = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(8, TimeUnit.SECONDS)
        .callTimeout(15, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    suspend fun find(): List<NewsMatch> = withContext(Dispatchers.IO) {
        val first = read(feeds[0])
        val second = read(feeds[1])
        val now = System.currentTimeMillis()
        first.sortedByDescending { it.publishedMs }.mapNotNull { a ->
            second.firstOrNull { b -> NewsMatchRules.matches(a, b, now) }?.let { NewsMatch(a, it) }
        }.distinctBy { it.key }
    }

    private fun read(feed: Feed): List<NewsHeadline> {
        return try {
            val request = Request.Builder().url(feed.url).header("User-Agent", "MiniTess/2.9 NewsRadar").build()
            client.newCall(request).execute().use { response ->
                val body = response.body ?: return emptyList()
                if (!response.isSuccessful || body.contentLength() > MAX_BYTES) return emptyList()
                val source = body.source()
                val buffer = okio.Buffer()
                while (true) {
                    val count = source.read(buffer, 8192L)
                    if (count == -1L) break
                    if (buffer.size > MAX_BYTES) return emptyList()
                }
                parse(feed.name, buffer.readByteArray())
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun parse(source: String, bytes: ByteArray): List<NewsHeadline> {
        val parser = android.util.Xml.newPullParser()
        parser.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false)
        parser.setInput(ByteArrayInputStream(bytes), "UTF-8")
        val results = mutableListOf<NewsHeadline>()
        var item = false
        var title = ""
        var link = ""
        var date = ""
        while (parser.eventType != XmlPullParser.END_DOCUMENT && results.size < 40) {
            val name = parser.name
            if (parser.eventType == XmlPullParser.START_TAG) {
                when {
                    name == "item" -> { item = true; title = ""; link = ""; date = "" }
                    item && name == "title" -> title = parser.nextText().replace(Regex("\\s+"), " ").trim().take(220)
                    item && name == "link" -> link = parser.nextText().trim().take(1000)
                    item && name == "pubDate" -> date = parser.nextText().trim()
                }
            } else if (parser.eventType == XmlPullParser.END_TAG && name == "item") {
                item = false
                val stamp = runCatching { ZonedDateTime.parse(date, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
                if (stamp != null && title.isNotBlank() && allowedLink(source, link)) {
                    results.add(NewsHeadline(source, title, link, stamp))
                }
            }
            parser.next()
        }
        return results
    }

    private fun allowedLink(source: String, link: String): Boolean = runCatching {
        val uri = java.net.URI(link)
        val host = uri.host.orEmpty().lowercase(Locale.ROOT)
        uri.scheme == "https" && uri.userInfo == null && when (source) {
            "BBC News" -> host in setOf("bbc.com", "www.bbc.com", "bbc.co.uk", "www.bbc.co.uk")
            "The Guardian" -> host in setOf("theguardian.com", "www.theguardian.com")
            else -> false
        }
    }.getOrDefault(false)

    companion object {
        private const val MAX_BYTES = 512 * 1024L
        private val request = Regex("^(?:hey tess[, ]+)?(?:what(?:'s| is) (?:in )?(?:the )?news|check (?:the )?news|(?:read|tell me) (?:the |today's )?news|(?:latest|world) news|news update)[?.! ]*$", RegexOption.IGNORE_CASE)
        fun isNewsRequest(text: String): Boolean = request.matches(text.trim().replace('’', '\''))
    }
}
