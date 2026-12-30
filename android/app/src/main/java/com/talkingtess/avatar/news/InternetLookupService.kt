package com.talkingtess.avatar.news

import com.talkingtess.avatar.speech.AssistantWakeWordSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

data class WeatherQuery(val city: String?)

data class LookupResult(
    val spokenLine: String,
    val attribution: String,
    val sourceUrl: String,
    val summary: String,
)

/**
 * Explicit user-requested weather (Open-Meteo) and web search (DuckDuckGo Instant Answer
 * with Wikipedia REST summary fallback). Free HTTPS providers, no API keys required.
 * All external text is treated strictly as untrusted data and sanitized before speech.
 */
class InternetLookupService(
    private val openMeteoGeoBase: String = "https://geocoding-api.open-meteo.com",
    private val openMeteoForecastBase: String = "https://api.open-meteo.com",
    private val duckDuckGoBase: String = "https://api.duckduckgo.com",
    private val wikipediaBase: String = "https://en.wikipedia.org",
    private val client: OkHttpClient = DEFAULT_CLIENT,
    private val allowHttpForTests: Boolean = false,
) {
    suspend fun lookupWeather(
        rawCity: String?,
        familyFriendly: Boolean,
    ): LookupResult = withContext(Dispatchers.IO) {
        val city = rawCity?.trim().orEmpty()
        if (city.isEmpty()) {
            val line = if (familyFriendly) {
                "Which city should I check? Tell me a city or set a default weather city in Companion settings."
            } else {
                "I'm not psychic, Sean — give me a city name, or set a default weather city in Companion settings."
            }
            return@withContext LookupResult(
                spokenLine = line,
                attribution = "Weather · city required",
                sourceUrl = "",
                summary = "No default weather city configured.",
            )
        }
        try {
            val encodedCity = URLEncoder.encode(city, "UTF-8")
            val geoJson = getJson("$openMeteoGeoBase/v1/search?name=$encodedCity&count=1&language=en&format=json", MAX_WEATHER_BYTES)
                ?: error("Geocoding unavailable")
            val results = geoJson.optJSONArray("results")
            val place = if (results != null && results.length() > 0) results.getJSONObject(0) else null
                ?: return@withContext LookupResult(
                    spokenLine = "I couldn't find a city matching $city on Open-Meteo. Not going to guess.",
                    attribution = "Open-Meteo · no match",
                    sourceUrl = "",
                    summary = "No geocoding result for $city.",
                )
            val lat = place.getDouble("latitude")
            val lon = place.getDouble("longitude")
            val name = NewsMatchRules.sanitizeText(place.optString("name", city), 60)
            val region = NewsMatchRules.sanitizeText(place.optString("admin1", ""), 40)
            val displayPlace = if (region.isNotBlank() && !region.equals(name, ignoreCase = true)) "$name, $region" else name

            val forecastUrl = "$openMeteoForecastBase/v1/forecast?latitude=$lat&longitude=$lon" +
                "&current=temperature_2m,apparent_temperature,weather_code,wind_speed_10m,relative_humidity_2m" +
                "&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max" +
                "&temperature_unit=fahrenheit&wind_speed_unit=mph&timezone=auto&forecast_days=1"
            val forecast = getJson(forecastUrl, MAX_WEATHER_BYTES) ?: error("Forecast unavailable")
            val current = forecast.getJSONObject("current")
            val tempF = current.getDouble("temperature_2m").roundToInt()
            val feelsF = current.optDouble("apparent_temperature", tempF.toDouble()).roundToInt()
            val windMph = current.optDouble("wind_speed_10m", 0.0).roundToInt()
            val code = current.optInt("weather_code", -1)
            val condition = describeWmoCode(code)

            val daily = forecast.optJSONObject("daily")
            val highF = daily?.optJSONArray("temperature_2m_max")?.optDouble(0)?.takeIf { it.isFinite() }?.roundToInt()
            val lowF = daily?.optJSONArray("temperature_2m_min")?.optDouble(0)?.takeIf { it.isFinite() }?.roundToInt()
            val rainPct = daily?.optJSONArray("precipitation_probability_max")?.optInt(0, -1) ?: -1

            val factParts = buildString {
                append("Reported from Open-Meteo for $displayPlace: $tempF degrees Fahrenheit and ${condition.lowercase(Locale.ROOT)}")
                if (feelsF != tempF) append(", feels like $feelsF")
                append(", wind $windMph miles per hour.")
                if (highF != null && lowF != null) append(" Today's high is $highF, low $lowF.")
                if (rainPct in 0..100) append(" Rain chance up to $rainPct percent.")
            }
            val comment = weatherQuip(tempF, code, rainPct, familyFriendly)
            val spoken = AssistantWakeWordSanitizer.sanitize("$factParts $comment")
            val sourcePage = "https://open-meteo.com/"
            LookupResult(
                spokenLine = spoken,
                attribution = "Open-Meteo · $displayPlace",
                sourceUrl = sourcePage,
                summary = "$displayPlace: ${tempF}°F · $condition · wind ${windMph} mph",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            LookupResult(
                spokenLine = "I couldn't reach the weather service just now. Not going to make up a forecast.",
                attribution = "Open-Meteo · unreachable",
                sourceUrl = "",
                summary = "Weather lookup failed.",
            )
        }
    }

    suspend fun searchWeb(
        rawQuery: String,
        familyFriendly: Boolean,
    ): LookupResult = withContext(Dispatchers.IO) {
        val query = NewsMatchRules.sanitizeText(rawQuery, 160)
        if (query.isEmpty()) {
            return@withContext LookupResult(
                spokenLine = "Give me something specific to look up.",
                attribution = "Search · query required",
                sourceUrl = "",
                summary = "Empty search query.",
            )
        }
        val encoded = URLEncoder.encode(query, "UTF-8")
        try {
            // 1. DuckDuckGo Instant Answer API
            val ddg = getJson("$duckDuckGoBase/?q=$encoded&format=json&no_html=1&skip_disambig=1", MAX_SEARCH_BYTES)
            if (ddg != null) {
                val absText = sanitizeSummary(ddg.optString("AbstractText", ""))
                val absSource = NewsMatchRules.sanitizeText(ddg.optString("AbstractSource", "DuckDuckGo"), 40)
                val absUrl = safeUrl(ddg.optString("AbstractURL", ""))
                if (absText.isNotBlank()) {
                    val intro = if (familyFriendly) "Here's what I found from $absSource:" else "Alright, checking $absSource:"
                    val comment = if (familyFriendly) {
                        "That's the summary from the linked source."
                    } else {
                        "My take: short version only — open the link if you want the whole rabbit hole."
                    }
                    return@withContext LookupResult(
                        spokenLine = AssistantWakeWordSanitizer.sanitize("$intro $absText $comment"),
                        attribution = "Search · $absSource",
                        sourceUrl = absUrl,
                        summary = absText,
                    )
                }
            }

            // 2. Wikipedia OpenSearch + REST Summary fallback
            val openSearchArr = getJsonArray(
                "$wikipediaBase/w/api.php?action=opensearch&search=$encoded&limit=1&namespace=0&format=json",
                MAX_SEARCH_BYTES,
            )
            val title = openSearchArr?.optJSONArray(1)?.optString(0).orEmpty().trim()
            if (title.isNotBlank()) {
                val encodedTitle = URLEncoder.encode(title.replace(' ', '_'), "UTF-8").replace("+", "%20")
                val wiki = getJson("$wikipediaBase/api/rest_v1/page/summary/$encodedTitle", MAX_SEARCH_BYTES)
                if (wiki != null) {
                    val extract = sanitizeSummary(wiki.optString("extract", ""))
                    val pageUrl = safeUrl(
                        wiki.optJSONObject("content_urls")
                            ?.optJSONObject("desktop")
                            ?.optString("page", "")
                            .orEmpty(),
                    )
                    if (extract.isNotBlank()) {
                        val intro = if (familyFriendly) "According to Wikipedia:" else "Found it on Wikipedia:"
                        val comment = if (familyFriendly) {
                            "Check the link for full details."
                        } else {
                            "Verify anything important from the link — I don't trust the whole internet blindly."
                        }
                        return@withContext LookupResult(
                            spokenLine = AssistantWakeWordSanitizer.sanitize("$intro $extract $comment"),
                            attribution = "Wikipedia · ${NewsMatchRules.sanitizeText(title, 60)}",
                            sourceUrl = pageUrl,
                            summary = extract,
                        )
                    }
                }
            }

            LookupResult(
                spokenLine = "I checked online and didn't get a reliable summary for $query — not going to make one up.",
                attribution = "Search · no reliable summary",
                sourceUrl = "",
                summary = "No instant summary found for \"$query\".",
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            LookupResult(
                spokenLine = "I couldn't reach the search providers right now. No guessing.",
                attribution = "Search · unreachable",
                sourceUrl = "",
                summary = "Web search failed.",
            )
        }
    }

    private fun getJson(url: String, maxBytes: Long): JSONObject? {
        val text = getBoundedText(url, maxBytes) ?: return null
        return runCatching { JSONObject(text) }.getOrNull()
    }

    private fun getJsonArray(url: String, maxBytes: Long): JSONArray? {
        val text = getBoundedText(url, maxBytes) ?: return null
        return runCatching { JSONArray(text) }.getOrNull()
    }

    private fun getBoundedText(url: String, maxBytes: Long): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "MiniTess/2.9 Lookup (https://github.com/sburns-maker/Talkingtess)")
            .build()
        return client.newCall(req).execute().use { resp ->
            val body = resp.body ?: return null
            if (!resp.isSuccessful || body.contentLength() > maxBytes) return null
            val source = body.source()
            val buffer = okio.Buffer()
            while (true) {
                val n = source.read(buffer, 8192L)
                if (n == -1L) break
                if (buffer.size > maxBytes) return null
            }
            buffer.readUtf8()
        }
    }

    private fun safeUrl(raw: String): String = runCatching {
        val uri = URI(raw.trim())
        val okScheme = uri.scheme == "https" || (allowHttpForTests && uri.scheme == "http")
        if (okScheme && uri.host.orEmpty().isNotBlank() && uri.userInfo == null) uri.toString() else ""
    }.getOrDefault("")

    private fun sanitizeSummary(raw: String): String {
        val noHtml = raw.replace(Regex("<[^>]+>"), " ")
        val cleaned = NewsMatchRules.sanitizeText(noHtml, 320)
        if (cleaned.length < 300) return cleaned
        val cut = cleaned.lastIndexOf(". ")
        return if (cut >= 80) cleaned.substring(0, cut + 1) else cleaned.substringBeforeLast(' ').ifBlank { cleaned }
    }

    private fun weatherQuip(tempF: Int, code: Int, rainPct: Int, familyFriendly: Boolean): String = when {
        code in 95..99 -> if (familyFriendly) "Maybe stay indoors for a bit." else "Hell of a time to go for a walk."
        code in 51..67 || code in 80..82 || rainPct >= 65 ->
            if (familyFriendly) "Grab an umbrella if you're heading out." else "Bring an umbrella unless you enjoy looking like a soaked cat."
        tempF <= 34 -> if (familyFriendly) "Bundle up out there." else "Damn cold out there. Good excuse to stay inside."
        tempF >= 92 -> if (familyFriendly) "Drink some water if you go outside." else "Hot as hell outside. Hard pass."
        else -> if (familyFriendly) "Not bad at all." else "Honestly pretty tolerable."
    }

    companion object {
        private const val MAX_WEATHER_BYTES = 128 * 1024L
        private const val MAX_SEARCH_BYTES = 256 * 1024L

        private val DEFAULT_CLIENT: OkHttpClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(8, TimeUnit.SECONDS)
                .readTimeout(8, TimeUnit.SECONDS)
                .callTimeout(15, TimeUnit.SECONDS)
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        }

        private val weatherRegex = Regex(
            "^(?:hey tess[, ]+)?(?:what(?:'s| is) the weather|check the weather|weather|forecast|is it (?:raining|snowing|cold|hot))(?: (?:like )?(?:in|for|at) ([a-zA-Z][a-zA-Z .'-]{1,50}))?(?: today| right now| outside)?[?.! ]*$",
            RegexOption.IGNORE_CASE,
        )

        private val searchRegex = Regex(
            "^(?:hey tess[, ]+)?(?:search online for|search the web for|web search for|web search|search for|look up|check online for|google) (.{2,140}?)[?.! ]*$",
            RegexOption.IGNORE_CASE,
        )

        fun parseWeatherQuery(text: String, defaultCity: String = ""): WeatherQuery? {
            val clean = text.trim().replace('’', '\'')
            val match = weatherRegex.matchEntire(clean) ?: return null
            val explicitCity = match.groupValues.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }
            val resolved = explicitCity ?: defaultCity.trim().takeIf { it.isNotBlank() }
            return WeatherQuery(resolved)
        }

        fun parseWebSearchQuery(text: String): String? {
            val clean = text.trim().replace('’', '\'')
            val match = searchRegex.matchEntire(clean) ?: return null
            return match.groupValues.getOrNull(1)?.trim()?.trimEnd('?', '.', '!')?.takeIf { it.length >= 2 }
        }

        fun describeWmoCode(code: Int): String = when (code) {
            0 -> "Clear sky"
            1 -> "Mainly clear"
            2 -> "Partly cloudy"
            3 -> "Overcast"
            45, 48 -> "Foggy"
            51, 53, 55 -> "Drizzle"
            56, 57 -> "Freezing drizzle"
            61, 63, 65 -> "Rain"
            66, 67 -> "Freezing rain"
            71, 73, 75 -> "Snow"
            77 -> "Snow grains"
            80, 81, 82 -> "Rain showers"
            85, 86 -> "Snow showers"
            95 -> "Thunderstorm"
            96, 99 -> "Thunderstorm with hail"
            else -> "Mixed conditions"
        }
    }
}
