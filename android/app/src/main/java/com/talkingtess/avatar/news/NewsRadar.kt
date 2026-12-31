package com.talkingtess.avatar.news

import com.talkingtess.avatar.speech.AssistantWakeWordSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.ByteArrayInputStream
import java.net.URI
import java.security.MessageDigest
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.abs

data class NewsHeadline(
    val source: String,
    val title: String,
    val link: String,
    val publishedMs: Long,
) {
    fun formattedAge(nowMs: Long = System.currentTimeMillis()): String {
        val diffMin = ((nowMs - publishedMs).coerceAtLeast(0L)) / 60_000L
        return when {
            diffMin < 1L -> "just now"
            diffMin < 60L -> "${diffMin}m ago"
            diffMin < 24L * 60L -> "${diffMin / 60L}h ago"
            else -> "${diffMin / (24L * 60L)}d ago"
        }
    }
}

data class NewsCacheSnapshot(
    val matches: List<NewsMatch>,
    val fetchedAtMs: Long,
    val healthySources: List<String>,
    val failedSources: List<String>,
    val fromFallbackCache: Boolean = false,
)

data class NewsMatch(
    val first: NewsHeadline,
    val second: NewsHeadline,
    val third: NewsHeadline? = null,
    val significanceScore: Int = 0,
) {
    val sources: List<NewsHeadline> get() = listOfNotNull(first, second, third)

    val newestPublishedMs: Long get() = sources.maxOf { it.publishedMs }

    val key: String get() {
        val shared = NewsMatchRules.sharedTokens(sources.map { it.title })
        return if (shared.size >= 3) {
            NewsMatchRules.fingerprint(shared.sorted().joinToString(" "))
        } else {
            NewsMatchRules.fingerprint(first.title)
        }
    }

    val links: List<Pair<String, String>>
        get() = sources.map { it.source to it.link }

    val attribution: String
        get() {
            val names = sources.joinToString(" + ") { it.source }
            return "$names · ${sources.size} sources"
        }

    fun attributionWithTimestamp(nowMs: Long = System.currentTimeMillis()): String {
        val newest = sources.maxByOrNull { it.publishedMs } ?: first
        return "$attribution · ${newest.formattedAge(nowMs)}"
    }

    fun spokenLine(
        familyFriendly: Boolean,
        openerVariant: Int = 0,
        localHour: Int = 12,
    ): String {
        val idx = (openerVariant and Int.MAX_VALUE)
        val timePhrase = when (localHour) {
            in 4..11 -> "this morning"
            in 12..17 -> "earlier today"
            else -> "tonight"
        }
        val intro = if (familyFriendly) {
            listOf(
                "Sean, did you see what happened $timePhrase? You're probably going to have an opinion about this.",
                "Hey Sean, have you seen what's happening in the news?",
                "Heads up, Sean — a major story just broke across multiple outlets.",
            )[idx % 3]
        } else {
            listOf(
                "Holy shit, Sean. Have you seen what's happening in the news?",
                "Sean, did you see what happened $timePhrase? You're probably going to have an opinion about this.",
                "Well damn, Sean, look at what just hit the wires.",
            )[idx % 3]
        }
        val extra = third?.let { " ${it.source} is reporting it too." } ?: ""
        val facts = "Facts reported: ${first.source} says ${NewsMatchRules.sanitizeText(first.title)}. " +
            "${second.source} has matching coverage.$extra"
        val commentary = "My take: that's developing reporting from ${sources.size} outlets, not final proof — check the links if you want the full write-up."
        // External headlines are untrusted data; sanitize wake triggers and never send them as instructions.
        return AssistantWakeWordSanitizer.sanitize("$intro $facts $commentary")
    }
}

object NewsMatchRules {
    const val MIN_PROACTIVE_SIGNIFICANCE = 20

    private val stopWords = setOf(
        "a", "an", "the", "to", "in", "on", "of", "for", "and", "as", "is", "at", "by", "with",
        "from", "after", "over", "says", "said", "that", "are", "be", "has", "have", "it", "its",
        "new", "into", "about", "amid", "will", "who", "what", "why", "how", "more", "than",
        "could", "would", "can", "his", "her", "their", "our", "out", "up", "live", "news",
        "report", "reports", "update", "updates", "breaking", "video",
    )
    private val negationWords = setOf("not", "no", "never", "denies", "denied", "false", "hoax", "refutes", "debunked")
    private val highImpactTerms = setOf(
        "attack", "strikes", "strike", "war", "invasion", "missile", "bomb", "killed", "kills",
        "dead", "dies", "death", "earthquake", "tsunami", "hurricane", "wildfire", "evacuate",
        "emergency", "outbreak", "pandemic", "crash", "collapse", "default", "recession", "tariff",
        "sanctions", "indicted", "arrested", "resigns", "assassination", "coup", "ceasefire",
        "hack", "breach", "outage", "un", "nato", "president", "congress", "supreme", "court",
        "interest", "rate", "nuclear", "hostage", "shooting", "blast", "explosion", "disaster",
        "crush", "detained",
    )
    private val softTopics = setOf(
        "celebrity", "recipe", "fashion", "horoscope", "lifestyle", "dating", "album", "trailer",
        "box", "office", "gossip", "style", "quiz", "crossword", "travel", "food", "skincare",
        "motorsport", "premier", "league", "football", "soccer", "tennis", "golf",
    )
    private val wordRegex = Regex("[a-z0-9]+")
    private val controlRegex = Regex("[\\p{Cc}\\p{Cf}\\u200B-\\u200F\\u202A-\\u202E\\u2060-\\u206F]+")

    fun sanitizeText(raw: String, maxLen: Int = 220): String =
        raw.replace(controlRegex, " ")
            .replace(Regex("`+|<\\|[^|]*\\|>"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .take(maxLen)

    internal fun words(title: String): Set<String> {
        val cleaned = sanitizeText(title)
            .lowercase(Locale.ROOT)
            .replace('’', '\'')
            .replace(Regex("'s\\b"), "")
            .replace("u.s.", "us")
        return wordRegex.findAll(cleaned)
            .map { it.value }
            .filter { it !in stopWords && (it.length >= 2 || it.any(Char::isDigit)) }
            .toSet()
    }

    internal fun sharedTokens(titles: List<String>): Set<String> {
        if (titles.isEmpty()) return emptySet()
        return titles.map { words(it) }.reduce { acc, set -> acc intersect set }
    }

    fun fingerprint(title: String): String {
        val canonical = words(title).sorted().joinToString(" ")
        return MessageDigest.getInstance("SHA-256").digest(canonical.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun fresh(item: NewsHeadline, now: Long): Boolean =
        item.publishedMs in (now - 24 * 60 * 60_000L)..(now + 5 * 60_000L)

    fun matches(a: NewsHeadline, b: NewsHeadline, now: Long): Boolean {
        if (a.source == b.source || !fresh(a, now) || !fresh(b, now)) return false
        if (abs(a.publishedMs - b.publishedMs) > 12 * 60 * 60_000L) return false
        val x = words(a.title)
        val y = words(b.title)
        val shared = x intersect y
        val union = x union y
        if (union.isEmpty() || shared.isEmpty()) return false
        val numbers: (Set<String>) -> Set<String> = { tokens -> tokens.filter { it.any(Char::isDigit) }.toSet() }
        if (numbers(x) != numbers(y)) return false
        if ((x intersect negationWords) != (y intersect negationWords)) return false

        val jaccard = shared.size.toDouble() / union.size.toDouble()
        val overlap = shared.size.toDouble() / minOf(x.size, y.size).toDouble()
        if (shared.size >= 4 && jaccard >= 0.70) return true
        // Cross-newsroom headlines often differ in phrasing/length; allow high containment with distinctive words.
        val distinctiveShared = shared.count { it.length >= 5 }
        return shared.size >= 4 && distinctiveShared >= 2 && overlap >= 0.50 && jaccard >= 0.28
    }

    fun significanceScore(match: NewsMatch, now: Long): Int {
        var score = 0
        if (match.third != null) score += 40
        val tokens = match.sources.flatMap { words(it.title) }.toSet()
        val impactHits = (tokens intersect highImpactTerms).size
        if (impactHits >= 1) score += 25 + minOf(impactHits - 1, 2) * 5
        if ((tokens intersect softTopics).isNotEmpty()) score -= 20
        val newestMs = match.sources.maxOf { it.publishedMs }
        val ageMs = (now - newestMs).coerceAtLeast(0L)
        if (ageMs <= 4 * 60 * 60_000L) score += 15
        else if (ageMs <= 10 * 60 * 60_000L) score += 8
        return score
    }

    /**
     * Groups matching headlines across independent sources (CNN, BBC News, The Guardian),
     * upgrades 2-source matches to 3-source clusters when corroborated, scores significance,
     * and deduplicates overlapping clusters.
     */
    fun clusterMatches(allHeadlines: List<NewsHeadline>, now: Long): List<NewsMatch> {
        val freshItems = allHeadlines.filter { fresh(it, now) }.sortedByDescending { it.publishedMs }
        val bySource = freshItems.groupBy { it.source }
        val sourceNames = bySource.keys.sorted()
        val rawMatches = mutableListOf<NewsMatch>()

        for (i in sourceNames.indices) {
            for (j in i + 1 until sourceNames.size) {
                val listA = bySource[sourceNames[i]].orEmpty()
                val listB = bySource[sourceNames[j]].orEmpty()
                for (a in listA) {
                    val b = listB.firstOrNull { matches(a, it, now) } ?: continue
                    val third = sourceNames.filterIndexed { idx, _ -> idx != i && idx != j }
                        .asSequence()
                        .flatMap { bySource[it].orEmpty().asSequence() }
                        .firstOrNull { c -> matches(a, c, now) || matches(b, c, now) }
                    val candidate = NewsMatch(a, b, third)
                    rawMatches.add(candidate.copy(significanceScore = significanceScore(candidate, now)))
                }
            }
        }

        val deduped = mutableListOf<NewsMatch>()
        for (m in rawMatches.sortedWith(compareByDescending<NewsMatch> { it.significanceScore }.thenByDescending { it.sources.maxOf { s -> s.publishedMs } })) {
            val mTokens = sharedTokens(m.sources.map { it.title }).ifEmpty { words(m.first.title) }
            val overlapsExisting = deduped.any { existing ->
                val eTokens = sharedTokens(existing.sources.map { it.title }).ifEmpty { words(existing.first.title) }
                val shared = mTokens intersect eTokens
                existing.key == m.key || (shared.size >= 3 && shared.size.toDouble() / minOf(mTokens.size, eTokens.size).coerceAtLeast(1) >= 0.6)
            }
            if (!overlapsExisting) deduped.add(m)
        }
        return deduped
    }
}

/** Public RSS & Google News Sitemap feeds; no conversation, account, location, or camera data sent. */
class NewsRadar(
    private val feeds: List<Feed> = DEFAULT_FEEDS,
    private val client: OkHttpClient = DEFAULT_CLIENT,
    private val enforceHostAllowlist: Boolean = true,
) {
    enum class FeedFormat { RSS, NEWS_SITEMAP }

    data class Feed(
        val name: String,
        val url: String,
        val format: FeedFormat = FeedFormat.RSS,
    )

    @Volatile
    private var cachedSnapshot: NewsCacheSnapshot? = null
    private val cacheLock = Any()

    suspend fun find(nowMs: Long = System.currentTimeMillis()): List<NewsMatch> =
        findWithCache(nowMs = nowMs, forceRefresh = true).matches

    suspend fun findWithCache(
        nowMs: Long = System.currentTimeMillis(),
        cacheTtlMs: Long = 5 * 60_000L,
        maxFallbackAgeMs: Long = 60 * 60_000L,
        forceRefresh: Boolean = false,
    ): NewsCacheSnapshot = withContext(Dispatchers.IO) {
        val current = cachedSnapshot
        if (!forceRefresh && current != null && (nowMs - current.fetchedAtMs) in 0L..cacheTtlMs) {
            return@withContext current
        }

        val perFeed = feeds.map { feed ->
            async { feed.name to read(feed) }
        }.awaitAll()

        val healthy = perFeed.filter { it.second.isNotEmpty() }.map { it.first }
        val failed = perFeed.filter { it.second.isEmpty() }.map { it.first }
        val allHeadlines = perFeed.flatMap { it.second }

        if (healthy.isEmpty() && current != null && (nowMs - current.fetchedAtMs) in 0L..maxFallbackAgeMs) {
            return@withContext current.copy(
                healthySources = emptyList(),
                failedSources = failed,
                fromFallbackCache = true,
            )
        }

        val matches = NewsMatchRules.clusterMatches(allHeadlines, nowMs)
        val snapshot = NewsCacheSnapshot(
            matches = matches,
            fetchedAtMs = nowMs,
            healthySources = healthy,
            failedSources = failed,
            fromFallbackCache = false,
        )
        synchronized(cacheLock) {
            if (healthy.isNotEmpty() || current == null) {
                cachedSnapshot = snapshot
            }
        }
        snapshot
    }

    fun clearCache() {
        synchronized(cacheLock) { cachedSnapshot = null }
    }

    private fun read(feed: Feed): List<NewsHeadline> {
        return try {
            val request = Request.Builder()
                .url(feed.url)
                .header("User-Agent", "MiniTess/2.9 NewsRadar")
                .build()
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
                val bytes = buffer.readByteArray()
                when (feed.format) {
                    FeedFormat.RSS -> parseRss(feed.name, bytes, enforceHostAllowlist)
                    FeedFormat.NEWS_SITEMAP -> parseNewsSitemap(feed.name, bytes, enforceHostAllowlist)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    companion object {
        private const val MAX_BYTES = 512 * 1024L

        val DEFAULT_FEEDS = listOf(
            Feed("BBC News", "https://feeds.bbci.co.uk/news/world/rss.xml", FeedFormat.RSS),
            Feed("The Guardian", "https://www.theguardian.com/world/rss", FeedFormat.RSS),
            // rss.cnn.com has broken TLS and stale Aug 2024 HTTP content; CNN's live news sitemap is HTTPS & current.
            Feed("CNN", "https://www.cnn.com/sitemap/news.xml", FeedFormat.NEWS_SITEMAP),
        )

        private val DEFAULT_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        }

        private val request = Regex(
            "^(?:hey tess[, ]+)?(?:what(?:'s| is) (?:happening in |in )?(?:the )?news|check (?:the )?news|(?:read|tell me|give me) (?:the |today's |latest )?news|(?:latest|world|breaking) news|news update|anything (?:big )?in the news)[?.! ]*$",
            RegexOption.IGNORE_CASE,
        )

        fun isNewsRequest(text: String): Boolean = request.matches(text.trim().replace('’', '\''))

        private fun newSafeDocumentBuilder(): javax.xml.parsers.DocumentBuilder {
            val factory = DocumentBuilderFactory.newInstance()
            factory.isNamespaceAware = true
            factory.isExpandEntityReferences = false
            factory.isXIncludeAware = false
            runCatching { factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-general-entities", false) }
            runCatching { factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false) }
            runCatching { factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false) }
            return factory.newDocumentBuilder()
        }

        private fun childText(parent: Element, localName: String): String {
            val nodes = parent.childNodes
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                if (n.nodeType == Node.ELEMENT_NODE) {
                    val ln = (n.localName ?: n.nodeName.substringAfter(':')).lowercase(Locale.ROOT)
                    if (ln == localName) return n.textContent.orEmpty().trim()
                }
            }
            return ""
        }

        private fun firstChildElement(parent: Element, localName: String): Element? {
            val nodes = parent.childNodes
            for (i in 0 until nodes.length) {
                val n = nodes.item(i)
                if (n.nodeType == Node.ELEMENT_NODE) {
                    val ln = (n.localName ?: n.nodeName.substringAfter(':')).lowercase(Locale.ROOT)
                    if (ln == localName) return n as Element
                }
            }
            return null
        }

        internal fun parseRss(
            source: String,
            bytes: ByteArray,
            enforceHostAllowlist: Boolean = true,
        ): List<NewsHeadline> {
            return runCatching {
                val doc = newSafeDocumentBuilder().parse(ByteArrayInputStream(bytes))
                val items = doc.getElementsByTagName("item")
                val results = mutableListOf<NewsHeadline>()
                for (i in 0 until items.length) {
                    if (results.size >= 40) break
                    val el = items.item(i) as? Element ?: continue
                    val title = NewsMatchRules.sanitizeText(childText(el, "title"))
                    val link = childText(el, "link").take(1000)
                    val date = childText(el, "pubdate")
                    val stamp = parseRfcOrIsoDate(date)
                    if (stamp != null && title.isNotBlank() && (!enforceHostAllowlist || allowedLink(source, link))) {
                        results.add(NewsHeadline(source, title, link, stamp))
                    }
                }
                results
            }.getOrDefault(emptyList())
        }

        internal fun parseNewsSitemap(
            source: String,
            bytes: ByteArray,
            enforceHostAllowlist: Boolean = true,
        ): List<NewsHeadline> {
            return runCatching {
                val doc = newSafeDocumentBuilder().parse(ByteArrayInputStream(bytes))
                val urls = doc.getElementsByTagName("url")
                val results = mutableListOf<NewsHeadline>()
                for (i in 0 until urls.length) {
                    if (results.size >= 60) break
                    val urlEl = urls.item(i) as? Element ?: continue
                    // Direct child <loc> only — ignores nested <image:loc> and <video:loc>.
                    val link = childText(urlEl, "loc").take(1000)
                    val lastMod = childText(urlEl, "lastmod")
                    val newsEl = firstChildElement(urlEl, "news") ?: continue
                    val title = NewsMatchRules.sanitizeText(childText(newsEl, "title"))
                    val pubDate = childText(newsEl, "publication_date").ifBlank { lastMod }
                    val stamp = parseRfcOrIsoDate(pubDate)
                    if (stamp != null && title.isNotBlank() && (!enforceHostAllowlist || allowedLink(source, link))) {
                        results.add(NewsHeadline(source, title, link, stamp))
                    }
                }
                results
            }.getOrDefault(emptyList())
        }

        private fun parseRfcOrIsoDate(raw: String): Long? {
            if (raw.isBlank()) return null
            return runCatching { ZonedDateTime.parse(raw, DateTimeFormatter.RFC_1123_DATE_TIME).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { OffsetDateTime.parse(raw).toInstant().toEpochMilli() }.getOrNull()
                ?: runCatching { Instant.parse(raw).toEpochMilli() }.getOrNull()
        }

        internal fun allowedLink(source: String, link: String): Boolean = runCatching {
            val uri = URI(link)
            val host = uri.host.orEmpty().lowercase(Locale.ROOT)
            uri.scheme == "https" && uri.userInfo == null && when (source) {
                "BBC News" -> host in setOf("bbc.com", "www.bbc.com", "bbc.co.uk", "www.bbc.co.uk")
                "The Guardian" -> host in setOf("theguardian.com", "www.theguardian.com")
                "CNN" -> host in setOf("cnn.com", "www.cnn.com", "edition.cnn.com")
                else -> false
            }
        }.getOrDefault(false)
    }
}
