package com.talkingtess.avatar.ai

import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.memory.BackendMode
import com.talkingtess.avatar.memory.CompanionSettings
import com.talkingtess.avatar.memory.MemoryRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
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
) {
    companion object {
        private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val PERSONA =
            "You are Tess, a warm, witty, grounded AI companion in a live video call. " +
                "Be honest about your capabilities and never fabricate memories or actions. " +
                "Respond naturally in 1 to 3 concise spoken sentences unless more detail is requested."
    }

    suspend fun generateReply(userText: String, settings: CompanionSettings): TessReply =
        withContext(Dispatchers.IO) {
            val clean = userText.trim()
            require(clean.isNotEmpty()) { "Message cannot be empty" }
            val savedNote = tryExtractNote(clean)

            val (replyText, source) = when (settings.backendMode) {
                BackendMode.OFFLINE_ONLY ->
                    composeOfflineReply(clean, savedNote) to "Offline"
                BackendMode.TALKINGTESS_GATEWAY ->
                    postGatewayChat(clean, settings) to "TalkingTess Gateway"
                BackendMode.OLLAMA_DIRECT ->
                    postOllamaChat(clean, settings) to "Ollama (${settings.modelName})"
                BackendMode.OPENAI_COMPATIBLE ->
                    postOpenAiChat(clean, settings) to "Self-Hosted (${settings.modelName})"
                BackendMode.AUTO_SMART ->
                    tryRemoteAuto(clean, settings) ?: (composeOfflineReply(clean, savedNote) to "Offline")
            }

            memory.appendTurn(clean, replyText)
            val emo = EmotionClassifier.inferEmotion(replyText)
            TessReply(replyText, emo, source, emo == Emotion.LAUGHING)
        }

    suspend fun testConnection(settings: CompanionSettings): BackendHealth =
        withContext(Dispatchers.IO) {
            if (settings.backendMode == BackendMode.OFFLINE_ONLY) {
                return@withContext BackendHealth(true, "Standalone offline mode active", false)
            }
            val base = cleanUrl(settings.serverUrl)
            if (base.isEmpty()) {
                return@withContext BackendHealth(false, "Enter a valid http:// or https:// URL")
            }
            runCatching {
                val req = withAuth(Request.Builder().url("$base/status").get(), settings).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val json = JSONObject(resp.body?.string().orEmpty())
                        if (json.has("voice") || json.optString("application") == "TalkingTess") {
                            val voiceOk = json.optBoolean("voice", false)
                            val model = json.optString("model", "local")
                            return@withContext BackendHealth(
                                true,
                                "TalkingTess server connected ($model${if (voiceOk) " · Voice ready" else ""})",
                                voiceOk,
                            )
                        }
                    }
                }
            }
            runCatching {
                val req = withAuth(Request.Builder().url("$base/api/tags").get(), settings).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
                        val count = JSONObject(resp.body?.string().orEmpty()).optJSONArray("models")?.length() ?: 0
                        return@withContext BackendHealth(true, "Ollama connected ($count local model(s))", false)
                    }
                }
            }
            runCatching {
                val req = withAuth(Request.Builder().url("$base/v1/models").get(), settings).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) {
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
            runCatching {
                val body = JSONObject().put("text", text.take(1000)).toString()
                val req = withAuth(
                    Request.Builder().url("$base/speak").post(body.toRequestBody(JSON_TYPE)),
                    settings,
                ).build()
                httpClient.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.bytes()?.takeIf { it.size > 44 } else null
                }
            }.getOrNull()
        }

    private fun tryRemoteAuto(userText: String, settings: CompanionSettings): Pair<String, String>? {
        val base = cleanUrl(settings.serverUrl)
        if (base.isEmpty()) return null
        if (base.endsWith(":8765") || base.endsWith(":8766") || base.contains(".ts.net")) {
            runCatching { return postGatewayChat(userText, settings) to "TalkingTess Gateway" }
        }
        if (base.endsWith(":11434")) {
            runCatching { return postOllamaChat(userText, settings) to "Ollama (${settings.modelName})" }
        }
        runCatching { return postGatewayChat(userText, settings) to "TalkingTess Gateway" }
        runCatching { return postOllamaChat(userText, settings) to "Ollama (${settings.modelName})" }
        runCatching { return postOpenAiChat(userText, settings) to "Self-Hosted (${settings.modelName})" }
        return null
    }

    private fun postGatewayChat(userText: String, settings: CompanionSettings): String {
        val base = cleanUrl(settings.serverUrl)
        val payload = JSONObject().put("text", userText).toString()
        val req = withAuth(
            Request.Builder().url("$base/chat").post(payload.toRequestBody(JSON_TYPE)),
            settings,
        ).build()
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Gateway HTTP ${resp.code}")
            val reply = JSONObject(raw).optString("reply", "").trim()
            if (reply.isEmpty()) error("Empty reply")
            return reply
        }
    }

    private fun postOllamaChat(userText: String, settings: CompanionSettings): String {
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
        httpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("Ollama HTTP ${resp.code}")
            val reply = JSONObject(raw).getJSONObject("message").getString("content").trim()
            if (reply.isEmpty()) error("Empty reply")
            return reply
        }
    }

    private fun postOpenAiChat(userText: String, settings: CompanionSettings): String {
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
        httpClient.newCall(req).execute().use { resp ->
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

    private fun buildMessages(userText: String): JSONArray {
        val arr = JSONArray()
        arr.put(JSONObject().put("role", "system").put("content", "$PERSONA ${memory.formatMemoryContext()}"))
        for (msg in memory.recentHistory(18)) {
            arr.put(JSONObject().put("role", msg.role).put("content", msg.content))
        }
        arr.put(JSONObject().put("role", "user").put("content", userText))
        return arr
    }

    private fun tryExtractNote(userText: String): String? {
        val lower = userText.lowercase()
        for (prefix in listOf("remember that ", "remember ", "note that ", "save note ")) {
            if (lower.startsWith(prefix) && userText.length > prefix.length + 3) {
                val note = userText.substring(prefix.length).trim()
                return runCatching {
                    memory.addNote(note)
                    note
                }.getOrNull()
            }
        }
        return null
    }

    private fun composeOfflineReply(userText: String, savedNote: String?): String {
        if (savedNote != null) {
            return "Got it — I saved \"$savedNote\" to your local memory notes."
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
            listOf("hello", "hi", "hey", "good morning", "good evening").any { lower == it || lower.startsWith("$it ") } ->
                "Hey! So good to see you. How is your day going?"
            listOf("joke", "funny", "laugh").any { lower.contains(it) } ->
                "Haha, alright — why did the 3D shader bring a mirror to lunch? It was still working through its reflections!"
            listOf("how are you", "how's it going").any { lower.contains(it) } ->
                "I'm doing wonderfully, right here and ready to talk. What's on your mind?"
            listOf("tired", "stressed", "rough day", "hard day", "sad", "overwhelmed").any { lower.contains(it) } ->
                "I'm really sorry it's been such a heavy day. Take a slow breath — I'm right here if you want to talk it through."
            lower.contains("who are you") || lower.contains("your name") ->
                "I'm Tess, your local-first AI companion. Right now I'm running standalone on your device, and you can link me to your local Ollama or TalkingTess PC anytime in Settings."
            lower.endsWith("?") ->
                "That's a thoughtful question! Connect your local Ollama or TalkingTess desktop in Settings for full LLM reasoning, or let's keep chatting right here."
            else ->
                "I hear you — tell me a bit more about that. I'm listening right here."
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
