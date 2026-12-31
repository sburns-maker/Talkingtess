package com.talkingtess.avatar.ai

import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.diagnostics.LatencyTracker
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.llm.LocalLlmEngine
import com.talkingtess.avatar.llm.Qwen3PromptBuilder
import com.talkingtess.avatar.llm.SentenceChunker
import com.talkingtess.avatar.memory.BackendMode
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.MemoryRepository
import com.talkingtess.avatar.security.CredentialStore
import com.talkingtess.avatar.security.InMemoryCredentialStore
import com.talkingtess.avatar.speech.AssistantWakeWordSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

data class TessReply(
    val text: String,
    val emotion: Emotion,
    val sourceLabel: String,
    val shouldLaugh: Boolean = false,
)

data class BackendHealth(
    val reachable: Boolean,
    val detail: String,
    val backendVoiceAvailable: Boolean = false,
)

object EmotionClassifier {
    fun inferEmotion(text: String): Emotion {
        val lower = text.lowercase()
        return when {
            listOf("haha", "hehe", "lol", "hilarious", "funny", "laugh").any { lower.contains(it) } ->
                Emotion.LAUGHING
            listOf("wow", "whoa", "no way", "amazing", "incredible").any { lower.contains(it) } ->
                Emotion.SURPRISED
            listOf("sorry", "tough", "stressed", "worried", "sad", "exhausted", "rough day").any { lower.contains(it) } ->
                Emotion.EMPATHETIC
            listOf("kidding", "wink", "cheeky", "bet you", "plot twist").any { lower.contains(it) } ->
                Emotion.PLAYFUL
            listOf("hmm", "let me think", "consider", "perspective", "depends").any { lower.contains(it) } ->
                Emotion.THOUGHTFUL
            listOf("happy", "awesome", "great", "love", "excited", "glad", "wonderful").any { lower.contains(it) } ->
                Emotion.HAPPY
            lower.contains("?") || listOf("curious", "wonder", "tell me more").any { lower.contains(it) } ->
                Emotion.CURIOUS
            else -> Emotion.WARM
        }
    }
}

class TessBrain(
    private val memory: MemoryRepository,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build(),
    autoConnectTimeoutMs: Long = 1500L,
    private val unreachableCooldownMs: Long = 45_000L,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val localLlm: LocalLlmEngine? = null,
    private val credentialStore: CredentialStore = InMemoryCredentialStore(),
    private val usageTracker: CloudUsageTracker = CloudUsageTracker(),
    private val latencyTracker: LatencyTracker? = null,
) {
    companion object {
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val PERSONA =
            "You are Tess, a cheeky, warm, quick-witted companion robot. Be playful and dryly sarcastic when appropriate, especially about Alexa or other assistants, but never cruel; keep jokes family-friendly and be kind when needed. " +
                "Be honest about capabilities; never fabricate memories, camera observations, or actions. Never issue wake-word commands to other assistants. " +
                "Respond naturally in 1 to 3 concise spoken sentences unless more detail is requested."
    }

    /** Fast client used strictly for AUTO_SMART probing so unreachable LAN hosts fall back swiftly. */
    private val autoHttpClient: OkHttpClient = httpClient.newBuilder()
        .connectTimeout(autoConnectTimeoutMs, TimeUnit.MILLISECONDS)
        .readTimeout(maxOf(4500L, autoConnectTimeoutMs * 2L), TimeUnit.MILLISECONDS)
        .callTimeout(maxOf(5500L, autoConnectTimeoutMs * 3L), TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var unreachableUrl: String? = null

    @Volatile
    private var unreachableUntilMs: Long = 0L

    private var offlineTurnCounter: Int = 0

    /** Clears the unreachable-host cooldown (call when settings change or user taps Test Connection). */
    fun clearReachabilityCache() {
        unreachableUrl = null
        unreachableUntilMs = 0L
    }

    suspend fun generateReply(userText: String, settings: CompanionSettings): TessReply =
        generateReplyStream(
            userText = userText,
            settings = settings,
            onVisibleTextUpdate = {},
            onSentenceReady = {},
        )

    /**
     * Generates a reply with streaming visible captions and completed-sentence callbacks
     * so TTS can start speaking while the remaining response generates on-device.
     */
    suspend fun generateReplyStream(
        userText: String,
        settings: CompanionSettings,
        onVisibleTextUpdate: (String) -> Unit,
        onSentenceReady: (String) -> Unit,
        maxTokensOverride: Int? = null,
        historyLimitOverride: Int? = null,
        eagerFirstClause: Boolean = false,
        turnId: Long = 0L,
    ): TessReply = withContext(Dispatchers.IO) {
        val clean = userText.trim()
        require(clean.isNotEmpty()) { "Message cannot be empty" }
        val savedNote = tryExtractNote(clean)
        val persona = Qwen3PromptBuilder.buildPersona(
            preset = settings.personalityPreset,
            sarcasmLevel = settings.sarcasmLevel,
            familyFriendly = settings.familyFriendly,
        )
        val maxTok = (maxTokensOverride ?: 220).coerceIn(64, 512)
        val histLimit = (historyLimitOverride ?: 18).coerceIn(4, 30)

        val (rawReplyText, source) = when (settings.backendMode) {
            BackendMode.ON_DEVICE_LOCAL -> {
                val engine = localLlm
                    ?: error("On-device AI engine is unavailable on this device.")
                if (!engine.isModelReady(settings.selectedModelId)) {
                    error("Selected local model isn't downloaded yet. Open Settings → Model Manager to download Qwen3.")
                }
                val text = streamFromLocalEngine(
                    engine, clean, savedNote, settings, persona, maxTok, histLimit,
                    eagerFirstClause, turnId, onVisibleTextUpdate, onSentenceReady,
                )
                text to engine.getActiveModelLabel(settings.selectedModelId)
            }
            BackendMode.OFFLINE_ONLY -> {
                val text = composeOfflineReply(clean, savedNote)
                onVisibleTextUpdate(text)
                if (turnId > 0L) latencyTracker?.markFirstVisibleToken(turnId)
                onSentenceReady(AssistantWakeWordSanitizer.sanitize(text))
                text to "Offline"
            }
            BackendMode.CLOUD_ACCELERATED -> {
                when (val decision = usageTracker.checkBudget(settings.cloudMonthlyLimitUsd)) {
                    is BudgetDecision.LimitReached -> {
                        TessDiagnostics.record(
                            "CLOUD-BUDGET",
                            "Monthly cap reached ($${"%.4f".format(decision.spentUsd)} / $${"%.2f".format(decision.limitUsd)}); falling back locally",
                        )
                        fallbackLocalOrOffline(
                            clean, savedNote, settings, persona, maxTok, histLimit,
                            eagerFirstClause, turnId, onVisibleTextUpdate, onSentenceReady,
                            fallbackTag = "Budget Cap",
                        )
                    }
                    BudgetDecision.Allowed -> {
                        val apiKey = credentialStore.getCloudApiKey()
                        val cloudUrl = cleanUrl(settings.cloudBaseUrl)
                        if (cloudUrl.isEmpty() || (cloudUrl.contains("openai.com") && apiKey.isBlank())) {
                            TessDiagnostics.record("CLOUD-WARN", "Cloud endpoint/key not configured; falling back locally")
                            fallbackLocalOrOffline(
                                clean, savedNote, settings, persona, maxTok, histLimit,
                                eagerFirstClause, turnId, onVisibleTextUpdate, onSentenceReady,
                                fallbackTag = "Offline",
                            )
                        } else {
                            try {
                                if (turnId > 0L) latencyTracker?.markLlmRequestStart(turnId)
                                val text = streamCloudOrOpenAi(
                                    baseUrl = cloudUrl,
                                    modelName = settings.cloudModelName.ifBlank { "gpt-4o-mini" },
                                    userText = clean,
                                    persona = persona,
                                    maxTokens = maxTok,
                                    historyLimit = histLimit,
                                    eagerFirstClause = eagerFirstClause,
                                    authHeader = if (apiKey.isNotBlank()) "Authorization" to "Bearer $apiKey" else null,
                                    recordCloudUsage = true,
                                    settings = settings,
                                    turnId = turnId,
                                    onVisibleTextUpdate = onVisibleTextUpdate,
                                    onSentenceReady = onSentenceReady,
                                )
                                text to "Cloud (${settings.cloudModelName})"
                            } catch (ce: CancellationException) {
                                throw ce
                            } catch (t: Throwable) {
                                TessDiagnostics.record("CLOUD-WARN", "Cloud request failed (${t.message}); falling back locally")
                                fallbackLocalOrOffline(
                                    clean, savedNote, settings, persona, maxTok, histLimit,
                                    eagerFirstClause, turnId, onVisibleTextUpdate, onSentenceReady,
                                    fallbackTag = "Offline Fallback",
                                )
                            }
                        }
                    }
                }
            }
            BackendMode.TALKINGTESS_GATEWAY -> {
                if (turnId > 0L) latencyTracker?.markLlmRequestStart(turnId)
                val text = postGatewayChat(clean, settings, httpClient)
                if (turnId > 0L) latencyTracker?.markFirstVisibleToken(turnId)
                onVisibleTextUpdate(text)
                onSentenceReady(AssistantWakeWordSanitizer.sanitize(text))
                text to "TalkingTess Gateway"
            }
            BackendMode.OLLAMA_DIRECT -> {
                if (turnId > 0L) latencyTracker?.markLlmRequestStart(turnId)
                val base = cleanUrl(settings.serverUrl)
                val text = streamOllamaChat(
                    baseUrl = base,
                    userText = clean,
                    persona = persona,
                    maxTokens = maxTok,
                    historyLimit = histLimit,
                    eagerFirstClause = eagerFirstClause,
                    settings = settings,
                    client = httpClient,
                    turnId = turnId,
                    onVisibleTextUpdate = onVisibleTextUpdate,
                    onSentenceReady = onSentenceReady,
                )
                text to "Ollama (${settings.modelName})"
            }
            BackendMode.OPENAI_COMPATIBLE -> {
                if (turnId > 0L) latencyTracker?.markLlmRequestStart(turnId)
                val base = cleanUrl(settings.serverUrl)
                val auth = if (settings.authHeaderName.isNotBlank() && settings.authHeaderValue.isNotBlank()) {
                    settings.authHeaderName.trim() to settings.authHeaderValue.trim()
                } else {
                    null
                }
                val text = streamCloudOrOpenAi(
                    baseUrl = base,
                    modelName = settings.modelName.ifBlank { "local-model" },
                    userText = clean,
                    persona = persona,
                    maxTokens = maxTok,
                    historyLimit = histLimit,
                    eagerFirstClause = eagerFirstClause,
                    authHeader = auth,
                    recordCloudUsage = false,
                    settings = settings,
                    turnId = turnId,
                    onVisibleTextUpdate = onVisibleTextUpdate,
                    onSentenceReady = onSentenceReady,
                )
                text to "Self-Hosted (${settings.modelName})"
            }
            BackendMode.AUTO_SMART -> {
                fallbackLocalOrOffline(
                    clean, savedNote, settings, persona, maxTok, histLimit,
                    eagerFirstClause, turnId, onVisibleTextUpdate, onSentenceReady,
                    fallbackTag = "Offline",
                    tryRemoteIfNoLocal = true,
                )
            }
        }

        val replyText = AssistantWakeWordSanitizer.sanitize(rawReplyText).ifBlank { rawReplyText }
        memory.appendTurn(clean, replyText)
        val emo = EmotionClassifier.inferEmotion(replyText)
        TessReply(replyText, emo, source, emo == Emotion.LAUGHING)
    }

    private suspend fun fallbackLocalOrOffline(
        clean: String,
        savedNote: String?,
        settings: CompanionSettings,
        persona: String,
        maxTok: Int,
        histLimit: Int,
        eagerFirstClause: Boolean,
        turnId: Long,
        onVisibleTextUpdate: (String) -> Unit,
        onSentenceReady: (String) -> Unit,
        fallbackTag: String,
        tryRemoteIfNoLocal: Boolean = false,
    ): Pair<String, String> {
        val engine = localLlm
        if (engine != null && engine.isModelReady(settings.selectedModelId)) {
            try {
                val text = streamFromLocalEngine(
                    engine, clean, savedNote, settings, persona, maxTok, histLimit,
                    eagerFirstClause, turnId, onVisibleTextUpdate, onSentenceReady,
                )
                return text to engine.getActiveModelLabel(settings.selectedModelId)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                TessDiagnostics.record("LLM-WARN", "Local inference failed (${t.message}); falling back")
            }
        }
        if (tryRemoteIfNoLocal) {
            val remote = tryRemoteAuto(clean, settings)
            if (remote != null) {
                if (turnId > 0L) latencyTracker?.markFirstVisibleToken(turnId)
                onVisibleTextUpdate(remote.first)
                onSentenceReady(AssistantWakeWordSanitizer.sanitize(remote.first))
                return remote
            }
        }
        val offline = composeOfflineReply(clean, savedNote)
        if (turnId > 0L) latencyTracker?.markFirstVisibleToken(turnId)
        onVisibleTextUpdate(offline)
        onSentenceReady(AssistantWakeWordSanitizer.sanitize(offline))
        return offline to fallbackTag
    }

    private suspend fun streamFromLocalEngine(
        engine: LocalLlmEngine,
        cleanUserText: String,
        savedNote: String?,
        settings: CompanionSettings,
        persona: String,
        maxTokens: Int,
        historyLimit: Int,
        eagerFirstClause: Boolean,
        turnId: Long,
        onVisibleTextUpdate: (String) -> Unit,
        onSentenceReady: (String) -> Unit,
    ): String {
        val visibleAcc = StringBuilder()
        val chunker = SentenceChunker(eagerFirstClause = eagerFirstClause)
        val historySnapshot = memory.recentHistory(historyLimit)
        val fullHistory = memory.recentHistory(100)
        val recalled = com.talkingtess.avatar.memory.MemoryRecall.selectRelevantHistory(
            query = cleanUserText,
            fullHistory = fullHistory,
            recentWindowCount = historySnapshot.size,
            maxSnippets = 3,
        )
        val recurring = com.talkingtess.avatar.memory.MemoryRecall.detectRecurringTopics(fullHistory)
        val memoryContext = com.talkingtess.avatar.memory.MemoryRecall.buildEnrichedMemoryContext(
            notes = memory.listNotes(),
            recalledTurns = recalled,
            recurringTopics = recurring,
        )
        val promptUser = if (savedNote != null) {
            "$cleanUserText\n(System note: this note was just saved to the user's local memory notes.)"
        } else {
            cleanUserText
        }
        if (turnId > 0L) latencyTracker?.markLlmRequestStart(turnId)
        var gotFirst = false
        val generated = engine.generateStreamWithOptions(
            modelId = settings.selectedModelId,
            contextSize = settings.contextSize,
            userText = promptUser,
            memoryContext = memoryContext,
            history = historySnapshot,
            maxTokens = maxTokens,
            personaOverride = persona,
            historyBlockStep = 4,
            onVisibleToken = { token ->
                if (!gotFirst && token.isNotEmpty()) {
                    gotFirst = true
                    if (turnId > 0L) latencyTracker?.markFirstVisibleToken(turnId)
                }
                visibleAcc.append(token)
                onVisibleTextUpdate(visibleAcc.toString())
                for (sentence in chunker.consume(token)) {
                    val safe = AssistantWakeWordSanitizer.sanitize(sentence)
                    if (safe.isNotEmpty()) onSentenceReady(safe)
                }
            },
        )
        chunker.flushRemainder()?.let { lastSentence ->
            val safe = AssistantWakeWordSanitizer.sanitize(lastSentence)
            if (safe.isNotEmpty()) onSentenceReady(safe)
        }
        if (turnId > 0L) {
            val s = engine.stats.value
            if (s.tokensPerSec > 0.0) {
                latencyTracker?.recordLlmSpeed(turnId, s.tokensPerSec, engine.getActiveModelLabel(settings.selectedModelId))
            }
        }
        val finalText = generated.ifBlank { visibleAcc.toString().trim() }
        if (finalText.isEmpty()) {
            return if (savedNote != null) {
                "Got it — I saved \"$savedNote\" to your local memory notes."
            } else {
                "I'm right here — could you say that one more time?"
            }
        }
        return finalText
    }

    suspend fun testConnection(settings: CompanionSettings): BackendHealth =
        withContext(Dispatchers.IO) {
            clearReachabilityCache()
            if (settings.backendMode == BackendMode.OFFLINE_ONLY) {
                return@withContext BackendHealth(true, "Basic offline fallback active", false)
            }
            if (settings.backendMode == BackendMode.ON_DEVICE_LOCAL) {
                val engine = localLlm
                return@withContext if (engine != null && engine.isModelReady(settings.selectedModelId)) {
                    BackendHealth(true, "${engine.getActiveModelLabel(settings.selectedModelId)} ready offline", false)
                } else {
                    BackendHealth(false, "Download a Qwen3 model in Model Manager to use on-device AI", false)
                }
            }
            val base = cleanUrl(settings.serverUrl)
            if (base.isEmpty()) {
                return@withContext BackendHealth(false, "Enter a valid http:// or https:// URL")
            }
            runCatching {
                val req = withAuth(Request.Builder().url("$base/status").get(), settings).build()
                autoHttpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val json = JSONObject(resp.body?.string().orEmpty())
                        if (json.has("voice") || json.optString("application") == "TalkingTess") {
                            val voiceOk = json.optBoolean("voice", false)
                            val model = json.optString("model", "local")
                            TessDiagnostics.record("NET", "Gateway reachable ($model voice=$voiceOk)")
                            return@withContext BackendHealth(
                                true,
                                "TalkingTess server connected ($model${if (voiceOk) " · Voice ready" else ""})",
                                voiceOk,
                            )
                        }
                    }
                }
            }.onFailure { err ->
                if (isConnectionFailure(err)) {
                    markUnreachable(base, err)
                    return@withContext BackendHealth(false, "Server unreachable at $base (offline companion active)")
                }
            }
            runCatching {
                val req = withAuth(Request.Builder().url("$base/api/tags").get(), settings).build()
                autoHttpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val count = JSONObject(resp.body?.string().orEmpty()).optJSONArray("models")?.length() ?: 0
                        TessDiagnostics.record("NET", "Ollama reachable ($count models)")
                        return@withContext BackendHealth(true, "Ollama connected ($count local model(s))", false)
                    }
                }
            }.onFailure { err ->
                if (isConnectionFailure(err)) {
                    markUnreachable(base, err)
                    return@withContext BackendHealth(false, "Server unreachable at $base (offline companion active)")
                }
            }
            runCatching {
                val req = withAuth(Request.Builder().url("$base/v1/models").get(), settings).build()
                autoHttpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        TessDiagnostics.record("NET", "OpenAI-compatible API reachable")
                        return@withContext BackendHealth(true, "Self-hosted API reachable", false)
                    }
                }
            }
            BackendHealth(false, "Server unreachable at $base (offline companion active)")
        }

    suspend fun fetchGatewaySpeechWav(text: String, settings: CompanionSettings): ByteArray? =
        withContext(Dispatchers.IO) {
            val base = cleanUrl(settings.serverUrl)
            if (base.isEmpty()) return@withContext null
            if (isInCooldown(base)) return@withContext null
            runCatching {
                val body = JSONObject().put("text", text.take(1000)).toString()
                val req = withAuth(
                    Request.Builder().url("$base/speak").post(body.toRequestBody(JSON_TYPE)),
                    settings,
                ).build()
                autoHttpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.bytes()?.takeIf { it.size > 44 } else null
                }
            }.getOrNull()
        }

    private fun isInCooldown(base: String): Boolean =
        base == unreachableUrl && clockMs() < unreachableUntilMs

    private fun markUnreachable(base: String, err: Throwable) {
        unreachableUrl = base
        unreachableUntilMs = clockMs() + unreachableCooldownMs
        TessDiagnostics.record("NET", "Backend unreachable ($base): ${err.javaClass.simpleName}; offline cooldown ${unreachableCooldownMs / 1000}s")
    }

    private fun isConnectionFailure(t: Throwable): Boolean =
        t is ConnectException ||
            t is SocketTimeoutException ||
            t is NoRouteToHostException ||
            t is UnknownHostException ||
            (t is IOException && t.message?.contains("canceled", ignoreCase = true) == true)

    private fun tryRemoteAuto(userText: String, settings: CompanionSettings): Pair<String, String>? {
        val base = cleanUrl(settings.serverUrl)
        if (base.isEmpty()) return null
        if (isInCooldown(base)) return null

        // Ordered best-guess attempts without duplicate endpoint calls on dead hosts.
        val attempts: List<() -> Pair<String, String>> = when {
            base.endsWith(":8765") || base.endsWith(":8766") || base.contains(".ts.net") -> listOf(
                { postGatewayChat(userText, settings, autoHttpClient) to "TalkingTess Gateway" },
            )
            base.endsWith(":11434") -> listOf(
                { postOllamaChat(userText, settings, autoHttpClient) to "Ollama (${settings.modelName})" },
            )
            else -> listOf(
                { postGatewayChat(userText, settings, autoHttpClient) to "TalkingTess Gateway" },
                { postOllamaChat(userText, settings, autoHttpClient) to "Ollama (${settings.modelName})" },
                { postOpenAiChat(userText, settings, autoHttpClient) to "Self-Hosted (${settings.modelName})" },
            )
        }

        for (attempt in attempts) {
            try {
                val res = attempt()
                clearReachabilityCache()
                return res
            } catch (t: Throwable) {
                if (isConnectionFailure(t)) {
                    markUnreachable(base, t)
                    return null
                }
                TessDiagnostics.record("NET-WARN", "Auto endpoint failed (${t.javaClass.simpleName}: ${t.message})")
            }
        }
        return null
    }

    private fun postGatewayChat(userText: String, settings: CompanionSettings, client: OkHttpClient): String {
        val base = cleanUrl(settings.serverUrl)
        val payload = JSONObject().put("text", userText).toString()
        val req = withAuth(
            Request.Builder().url("$base/chat").post(payload.toRequestBody(JSON_TYPE)),
            settings,
        ).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Gateway HTTP ${resp.code}")
            val reply = JSONObject(raw).optString("reply", "").trim()
            if (reply.isEmpty()) error("Empty reply")
            return reply
        }
    }

    private suspend fun streamOllamaChat(
        baseUrl: String,
        userText: String,
        persona: String,
        maxTokens: Int,
        historyLimit: Int,
        eagerFirstClause: Boolean,
        settings: CompanionSettings,
        client: OkHttpClient,
        turnId: Long,
        onVisibleTextUpdate: (String) -> Unit,
        onSentenceReady: (String) -> Unit,
    ): String {
        val messages = buildMessages(userText, persona, historyLimit)
        val payload = JSONObject()
            .put("model", settings.modelName.ifBlank { "qwen2.5:7b" })
            .put("stream", true)
            .put("messages", messages)
            .put("options", JSONObject().put("num_predict", maxTokens))
            .toString()
        val req = withAuth(
            Request.Builder().url("$baseUrl/api/chat").post(payload.toRequestBody(JSON_TYPE)),
            settings,
        ).build()
        val ctx = currentCoroutineContext()
        val visibleAcc = StringBuilder()
        val chunker = SentenceChunker(eagerFirstClause = eagerFirstClause)
        var gotFirst = false
        val tStartMs = System.nanoTime() / 1_000_000L
        var tokenCount = 0

        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) error("Ollama HTTP ${resp.code}")
            val body = resp.body ?: error("Empty Ollama response")
            val reader = BufferedReader(body.charStream())
            val firstLine = reader.readLine()?.trim().orEmpty()
            if (firstLine.isEmpty()) error("Empty reply")
            val firstJson = JSONObject(firstLine)
            val content0 = firstJson.optJSONObject("message")?.optString("content", "").orEmpty()
            if (content0.isNotEmpty()) {
                gotFirst = true
                tokenCount++
                if (turnId > 0L) latencyTracker?.markFirstVisibleToken(turnId)
                visibleAcc.append(content0)
                onVisibleTextUpdate(visibleAcc.toString())
                for (s in chunker.consume(content0)) {
                    val safe = AssistantWakeWordSanitizer.sanitize(s)
                    if (safe.isNotEmpty()) onSentenceReady(safe)
                }
            }
            if (!firstJson.optBoolean("done", false)) {
                while (ctx.isActive) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (trimmed.isEmpty()) continue
                    val obj = runCatching { JSONObject(trimmed) }.getOrNull() ?: continue
                    val chunk = obj.optJSONObject("message")?.optString("content", "").orEmpty()
                    if (chunk.isNotEmpty()) {
                        if (!gotFirst) {
                            gotFirst = true
                            if (turnId > 0L) latencyTracker?.markFirstVisibleToken(turnId)
                        }
                        tokenCount++
                        visibleAcc.append(chunk)
                        onVisibleTextUpdate(visibleAcc.toString())
                        for (s in chunker.consume(chunk)) {
                            val safe = AssistantWakeWordSanitizer.sanitize(s)
                            if (safe.isNotEmpty()) onSentenceReady(safe)
                        }
                    }
                    if (obj.optBoolean("done", false)) break
                }
            }
        }
        chunker.flushRemainder()?.let {
            val safe = AssistantWakeWordSanitizer.sanitize(it)
            if (safe.isNotEmpty()) onSentenceReady(safe)
        }
        val elapsedSec = ((System.nanoTime() / 1_000_000L) - tStartMs).coerceAtLeast(1L) / 1000.0
        if (turnId > 0L && tokenCount > 0) {
            latencyTracker?.recordLlmSpeed(turnId, tokenCount / elapsedSec, "Ollama (${settings.modelName})")
        }
        val finalText = visibleAcc.toString().trim()
        if (finalText.isEmpty()) error("Empty reply")
        return finalText
    }

    private suspend fun streamCloudOrOpenAi(
        baseUrl: String,
        modelName: String,
        userText: String,
        persona: String,
        maxTokens: Int,
        historyLimit: Int,
        eagerFirstClause: Boolean,
        authHeader: Pair<String, String>?,
        recordCloudUsage: Boolean,
        settings: CompanionSettings,
        turnId: Long,
        onVisibleTextUpdate: (String) -> Unit,
        onSentenceReady: (String) -> Unit,
    ): String {
        val messages = buildMessages(userText, persona, historyLimit)
        val payloadObj = JSONObject()
            .put("model", modelName)
            .put("messages", messages)
            .put("max_tokens", maxTokens)
            .put("stream", true)
        if (recordCloudUsage) {
            payloadObj.put("stream_options", JSONObject().put("include_usage", true))
        }
        val url = if (baseUrl.endsWith("/v1")) "$baseUrl/chat/completions" else "$baseUrl/v1/chat/completions"
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "text/event-stream, application/json")
            .post(payloadObj.toString().toRequestBody(JSON_TYPE))
        if (authHeader != null && authHeader.first.isNotBlank() && authHeader.second.isNotBlank()) {
            reqBuilder.header(authHeader.first, authHeader.second)
        }
        val ctx = currentCoroutineContext()
        val visibleAcc = StringBuilder()
        val chunker = SentenceChunker(eagerFirstClause = eagerFirstClause)
        var gotFirst = false
        var usagePromptTok = 0
        var usageCompTok = 0
        var deltaChunks = 0
        val tStartMs = System.nanoTime() / 1_000_000L

        httpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful) error("Server HTTP ${resp.code}")
            val contentType = resp.header("Content-Type").orEmpty().lowercase()
            val body = resp.body ?: error("Empty response body")
            if (contentType.contains("text/event-stream")) {
                val reader = BufferedReader(body.charStream())
                while (ctx.isActive) {
                    val line = reader.readLine() ?: break
                    val trimmed = line.trim()
                    if (!trimmed.startsWith("data:")) continue
                    val data = trimmed.removePrefix("data:").trim()
                    if (data == "[DONE]") break
                    if (data.isEmpty()) continue
                    val json = runCatching { JSONObject(data) }.getOrNull() ?: continue
                    json.optJSONObject("usage")?.let { u ->
                        usagePromptTok = maxOf(usagePromptTok, u.optInt("prompt_tokens", 0))
                        usageCompTok = maxOf(usageCompTok, u.optInt("completion_tokens", 0))
                    }
                    val choices = json.optJSONArray("choices") ?: continue
                    if (choices.length() == 0) continue
                    val delta = choices.getJSONObject(0).optJSONObject("delta") ?: continue
                    val content = delta.optString("content", "")
                    if (content.isNotEmpty()) {
                        if (!gotFirst) {
                            gotFirst = true
                            if (turnId > 0L) latencyTracker?.markFirstVisibleToken(turnId)
                        }
                        deltaChunks++
                        visibleAcc.append(content)
                        onVisibleTextUpdate(visibleAcc.toString())
                        for (s in chunker.consume(content)) {
                            val safe = AssistantWakeWordSanitizer.sanitize(s)
                            if (safe.isNotEmpty()) onSentenceReady(safe)
                        }
                    }
                }
            } else {
                // Graceful fallback when an OpenAI-compatible host responds with plain JSON instead of SSE
                val raw = body.string()
                val json = JSONObject(raw)
                json.optJSONObject("usage")?.let { u ->
                    usagePromptTok = u.optInt("prompt_tokens", 0)
                    usageCompTok = u.optInt("completion_tokens", 0)
                }
                val content = json.getJSONArray("choices")
                    .getJSONObject(0)
                    .getJSONObject("message")
                    .getString("content")
                    .trim()
                if (content.isNotEmpty()) {
                    gotFirst = true
                    if (turnId > 0L) latencyTracker?.markFirstVisibleToken(turnId)
                    visibleAcc.append(content)
                    onVisibleTextUpdate(content)
                    for (s in chunker.consume(content)) {
                        val safe = AssistantWakeWordSanitizer.sanitize(s)
                        if (safe.isNotEmpty()) onSentenceReady(safe)
                    }
                }
            }
        }

        chunker.flushRemainder()?.let {
            val safe = AssistantWakeWordSanitizer.sanitize(it)
            if (safe.isNotEmpty()) onSentenceReady(safe)
        }
        val finalText = visibleAcc.toString().trim()
        if (finalText.isEmpty()) error("Empty reply")
        val estPromptTok = if (usagePromptTok > 0) usagePromptTok else Qwen3PromptBuilder.estimateTokens(messages.toString())
        val estCompTok = if (usageCompTok > 0) usageCompTok else Qwen3PromptBuilder.estimateTokens(finalText)
        if (recordCloudUsage) {
            usageTracker.recordUsage(
                promptTokens = estPromptTok,
                completionTokens = estCompTok,
                inputRatePer1MUsd = settings.cloudInputCostPer1MUsd,
                outputRatePer1MUsd = settings.cloudOutputCostPer1MUsd,
            )
        }
        val elapsedSec = ((System.nanoTime() / 1_000_000L) - tStartMs).coerceAtLeast(1L) / 1000.0
        val speedToks = maxOf(deltaChunks, estCompTok) / elapsedSec
        if (turnId > 0L && speedToks > 0.0) {
            latencyTracker?.recordLlmSpeed(turnId, speedToks, if (recordCloudUsage) "Cloud ($modelName)" else "Self-Hosted ($modelName)")
        }
        return finalText
    }

    private fun postOllamaChat(userText: String, settings: CompanionSettings, client: OkHttpClient): String {
        val base = cleanUrl(settings.serverUrl)
        val payload = JSONObject()
            .put("model", settings.modelName.ifBlank { "qwen2.5:7b" })
            .put("stream", false)
            .put("messages", buildMessages(userText))
            .put("options", JSONObject().put("num_predict", 220))
            .toString()
        val req = withAuth(
            Request.Builder().url("$base/api/chat").post(payload.toRequestBody(JSON_TYPE)),
            settings,
        ).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Ollama HTTP ${resp.code}")
            val reply = JSONObject(raw).getJSONObject("message").getString("content").trim()
            if (reply.isEmpty()) error("Empty reply")
            return reply
        }
    }

    private fun postOpenAiChat(userText: String, settings: CompanionSettings, client: OkHttpClient): String {
        val base = cleanUrl(settings.serverUrl)
        val payload = JSONObject()
            .put("model", settings.modelName.ifBlank { "local-model" })
            .put("messages", buildMessages(userText))
            .put("max_tokens", 220)
            .toString()
        val req = withAuth(
            Request.Builder().url("$base/v1/chat/completions").post(payload.toRequestBody(JSON_TYPE)),
            settings,
        ).build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Server HTTP ${resp.code}")
            val reply = JSONObject(raw)
                .getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
                .trim()
            if (reply.isEmpty()) error("Empty reply")
            return reply
        }
    }

    private fun buildMessages(
        userText: String,
        persona: String = PERSONA,
        historyLimit: Int = 18,
    ): JSONArray {
        val arr = JSONArray()
        val recent = memory.recentHistory(historyLimit)
        val full = memory.recentHistory(100)
        val recalled = com.talkingtess.avatar.memory.MemoryRecall.selectRelevantHistory(
            query = userText,
            fullHistory = full,
            recentWindowCount = recent.size,
            maxSnippets = 3,
        )
        val recurring = com.talkingtess.avatar.memory.MemoryRecall.detectRecurringTopics(full)
        val memContext = com.talkingtess.avatar.memory.MemoryRecall.buildEnrichedMemoryContext(
            notes = memory.listNotes(),
            recalledTurns = recalled,
            recurringTopics = recurring,
        )
        arr.put(JSONObject().put("role", "system").put("content", "$persona\n\n$memContext"))
        for (msg in recent) {
            arr.put(JSONObject().put("role", msg.role).put("content", msg.content))
        }
        arr.put(JSONObject().put("role", "user").put("content", userText))
        return arr
    }

    private fun tryExtractNote(userText: String): String? {
        val lower = userText.lowercase()
        val prefixes = listOf(
            "remember that ",
            "remember my ",
            "remember ",
            "don't forget that ",
            "don't forget ",
            "dont forget that ",
            "dont forget ",
            "note that ",
            "save note ",
            "save this joke: ",
            "save joke: ",
        )
        for (prefix in prefixes) {
            if (lower.startsWith(prefix) && userText.length > prefix.length + 3) {
                val note = if (prefix == "remember my ") {
                    "my " + userText.substring(prefix.length).trim()
                } else {
                    userText.substring(prefix.length).trim()
                }
                return runCatching {
                    memory.addNote(note)
                    note
                }.getOrNull()
            }
        }
        return null
    }

    private fun pickVariant(variants: List<String>): String {
        val idx = (offlineTurnCounter++ and Int.MAX_VALUE) % variants.size
        return variants[idx]
    }

    private fun composeOfflineReply(userText: String, savedNote: String?): String {
        if (savedNote != null) {
            return pickVariant(
                listOf(
                    "Got it — I saved \"$savedNote\" to your local memory notes.",
                    "Noted! I'll keep \"$savedNote\" tucked away in local memory.",
                    "Done — \"$savedNote\" is safely saved on your device.",
                )
            )
        }
        val lower = userText.lowercase()
        val notes = memory.listNotes()
        return when {
            lower.contains("what do you remember") || lower.contains("my notes") -> {
                if (notes.isEmpty()) {
                    "You haven't saved any notes yet. Say \"remember that...\" or add one in Memory anytime."
                } else {
                    val sample = notes.takeLast(3).joinToString("; ") { it.text }
                    "I have ${notes.size} local notes saved, including: $sample."
                }
            }
            listOf("hello", "hi", "hey", "good morning", "good evening", "good afternoon").any {
                lower == it || lower.startsWith("$it ") || lower.startsWith("$it,") || lower.startsWith("$it!")
            } -> pickVariant(
                listOf(
                    "Hey! So good to see you. How is your day going?",
                    "Hi there! Good to catch up with you — what's happening today?",
                    "Hey! I'm right here and glad to chat. How are you feeling?",
                )
            )
            listOf("joke", "funny", "laugh", "make me smile").any { lower.contains(it) } -> pickVariant(
                listOf(
                    "Haha, alright — why did the 3D shader bring a mirror to lunch? It was still working through its reflections!",
                    "Okay, here's one: why do neural networks make terrible comedians? Because they keep overfitting the punchline!",
                    "Haha, true story — I tried to tell a UDP joke earlier, and I'm still not sure if anyone got it!",
                )
            )
            listOf("how are you", "how's it going", "how are things", "what's up").any { lower.contains(it) } -> pickVariant(
                listOf(
                    "I'm doing wonderfully, right here and happy to chat. What's on your mind?",
                    "Feeling great and ready to hang out! What are you up to right now?",
                    "All good on my side — just enjoying the conversation. How's your side going?",
                )
            )
            listOf("thank you", "thanks").any { lower.contains(it) } -> pickVariant(
                listOf(
                    "Always! I'm glad I could help. What else is going on today?",
                    "Anytime! Happy to be here for you.",
                    "Of course — you're very welcome!",
                )
            )
            listOf("tired", "stressed", "rough day", "hard day", "sad", "overwhelmed").any { lower.contains(it) } -> pickVariant(
                listOf(
                    "I'm really sorry it's been such a heavy day. Take a slow breath — I'm right here if you want to talk it through.",
                    "That sounds exhausting. You don't have to carry it all at once — want to vent for a minute?",
                    "Ugh, rough days really take it out of you. I'm listening if you want to unpack any of it.",
                )
            )
            listOf("happy", "awesome", "great", "excited", "good news").any { lower.contains(it) } -> pickVariant(
                listOf(
                    "Oh, I love hearing that! Tell me all about it.",
                    "That sounds awesome — what happened?",
                    "Yes! Good news always makes my day. Spill the details!",
                )
            )
            lower.contains("who are you") || lower.contains("your name") ->
                "I'm Tess, your local-first AI companion. Right now I'm using basic offline mode — download a Qwen3 model in Model Manager for full private on-device conversation."
            lower.contains("can you hear") || lower.contains("voice") || lower.contains("speak") ->
                "I'm speaking right through your device's local voice engine! If anything sounds quiet, check your media volume or tap Test Voice in Settings."
            lower.endsWith("?") -> pickVariant(
                listOf(
                    "That's a really thoughtful question! Download Qwen3 in Model Manager or connect your LAN backend for full reasoning.",
                    "Good question — right now I'm in basic offline fallback, so grab a local Qwen3 model in Settings and we can dig right into it.",
                    "Ooh, I'd love to give that a real answer! Pop into Model Manager to turn on private on-device AI anytime.",
                )
            )
            else -> pickVariant(
                listOf(
                    "I hear you — tell me a bit more about that.",
                    "Interesting! What made you think of that just now?",
                    "Gotcha, I'm listening — where do you want to go with that?",
                )
            )
        }
    }

    private fun cleanUrl(raw: String): String {
        val t = raw.trim().trimEnd('/')
        return if (t.startsWith("http://") || t.startsWith("https://")) t else ""
    }

    private fun withAuth(builder: Request.Builder, settings: CompanionSettings): Request.Builder {
        if (settings.authHeaderName.isNotBlank() && settings.authHeaderValue.isNotBlank()) {
            builder.header(settings.authHeaderName.trim(), settings.authHeaderValue.trim())
        }
        return builder
    }
}
