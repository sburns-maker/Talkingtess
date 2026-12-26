package com.talkingtess.avatar.llm

import com.talkingtess.avatar.memory.ChatMessage
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONObject

/**
 * Hardware compute backend mode matching `tess::ComputeBackendMode` in `tess_llama_engine.h`.
 */
enum class ComputeBackendMode(val nativeValue: Int, val label: String, val detail: String) {
    AUTO(0, "Auto", "Uses Vulkan GPU when verified and RAM permits, with CPU recovery"),
    CPU_ONLY(1, "CPU (ARM KleidiAI)", "Pure ARM64 CPU inference using KleidiAI quantized kernels"),
    VULKAN_GPU(2, "Vulkan GPU", "Force Vulkan GPU layer offloading with automatic CPU recovery on error"),
}

data class GpuDeviceProbe(
    val gpuAvailable: Boolean = false,
    val deviceName: String = "",
    val deviceDescription: String = "",
    val freeMb: Long = 0L,
    val totalMb: Long = 0L,
    val backends: String = "",
) {
    companion object {
        fun fromJson(json: String): GpuDeviceProbe = runCatching {
            val o = JSONObject(json)
            GpuDeviceProbe(
                gpuAvailable = o.optBoolean("gpuAvailable", false),
                deviceName = o.optString("deviceName", ""),
                deviceDescription = o.optString("deviceDescription", ""),
                freeMb = o.optLong("freeMb", 0L),
                totalMb = o.optLong("totalMb", 0L),
                backends = o.optString("backends", ""),
            )
        }.getOrDefault(GpuDeviceProbe())
    }
}

data class NativeBackendStatus(
    val modelLoaded: Boolean = false,
    val usingGpu: Boolean = false,
    val activeBackend: String = "Unloaded",
    val gpuDeviceName: String = "",
    val gpuDeviceDesc: String = "",
    val offloadedLayers: Int = 0,
    val totalLayers: Int = 0,
    val requestedBackendMode: Int = ComputeBackendMode.AUTO.nativeValue,
    val requestedGpuLayers: Int = 0,
    val fallbackReason: String = "",
) {
    /** Honest display string: only claims GPU when runtime actually reports offloaded layers on a GPU device. */
    fun verifiedSummary(): String = when {
        !modelLoaded -> activeBackend
        usingGpu && offloadedLayers > 0 ->
            "${activeBackend.ifBlank { "Vulkan GPU" }} · $offloadedLayers/$totalLayers layers"
        fallbackReason.isNotBlank() ->
            "${activeBackend.ifBlank { "CPU" }} (fallback)"
        else -> activeBackend.ifBlank { "CPU" }
    }

    companion object {
        fun fromJson(json: String): NativeBackendStatus = runCatching {
            val o = JSONObject(json)
            NativeBackendStatus(
                modelLoaded = o.optBoolean("modelLoaded", false),
                usingGpu = o.optBoolean("usingGpu", false),
                activeBackend = o.optString("activeBackend", "Unloaded"),
                gpuDeviceName = o.optString("gpuDeviceName", ""),
                gpuDeviceDesc = o.optString("gpuDeviceDesc", ""),
                offloadedLayers = o.optInt("offloadedLayers", 0),
                totalLayers = o.optInt("totalLayers", 0),
                requestedBackendMode = o.optInt("requestedBackendMode", 0),
                requestedGpuLayers = o.optInt("requestedGpuLayers", 0),
                fallbackReason = o.optString("fallbackReason", ""),
            )
        }.getOrDefault(NativeBackendStatus())
    }
}

data class GpuBenchmarkRow(
    val label: String,
    val requestedLayers: Int,
    val verifiedBackend: String,
    val usingGpu: Boolean,
    val offloadedLayers: Int,
    val totalLayers: Int,
    val loadTimeMs: Long,
    val ttftMs: Double,
    val tokensPerSec: Double,
    val generatedTokens: Int,
    val ramAvailAfterMb: Long,
    val fallbackReason: String = "",
    val error: String? = null,
)

/**
 * Returned directly by native llama.cpp JNI bridge (`tess_llama_jni.cpp`).
 * Constructor signature MUST stay in sync with JNI descriptor "(IIIIIDDDDZLjava/lang/String;)V".
 */
data class NativeGenerationStats(
    val promptTokens: Int = 0,
    val cachedPrefixTokens: Int = 0,
    val generatedTokens: Int = 0,
    val contextUsed: Int = 0,
    val contextLimit: Int = 0,
    val promptEvalMs: Double = 0.0,
    val ttftMs: Double = 0.0,
    val generationMs: Double = 0.0,
    val tokensPerSec: Double = 0.0,
    val cancelled: Boolean = false,
    val error: String = "",
)

/**
 * JNI callback interface invoked from C++ for each valid UTF-8 chunk.
 * Returning false cancels generation immediately.
 */
interface TokenCallback {
    fun onToken(token: String): Boolean
}

enum class LocalLlmStatus {
    NO_MODEL,
    READY_TO_LOAD,
    LOADING,
    READY,
    GENERATING,
    UNAVAILABLE,
    ERROR,
}

data class LlmPerformanceStats(
    val activeModelId: String? = null,
    val activeModelName: String = "None",
    val status: LocalLlmStatus = LocalLlmStatus.NO_MODEL,
    val lastError: String? = null,
    val backendInfo: String = "",
    val systemInfo: String = "",
    val activeBackendLabel: String = "CPU",
    val usingGpu: Boolean = false,
    val gpuAvailable: Boolean = false,
    val gpuDeviceDescription: String = "",
    val offloadedLayers: Int = 0,
    val totalLayers: Int = 0,
    val fallbackReason: String? = null,
    val loadTimeMs: Long = 0L,
    val promptTokens: Int = 0,
    val cachedPrefixTokens: Int = 0,
    val generatedTokens: Int = 0,
    val contextUsed: Int = 0,
    val contextLimit: Int = Qwen3PromptBuilder.DEFAULT_CONTEXT_SIZE,
    val promptEvalMs: Double = 0.0,
    val ttftMs: Double = 0.0,
    val generationMs: Double = 0.0,
    val tokensPerSec: Double = 0.0,
    val activeThreads: Int = 0,
    val cancelledLastTurn: Boolean = false,
)

/**
 * Pure interface used by TessBrain so routing, streaming, cancellation, and fallback
 * are fully unit-testable on the JVM without loading libtess_llama.so.
 */
interface LocalLlmEngine {
    val stats: StateFlow<LlmPerformanceStats>

    fun isModelReady(modelId: String): Boolean
    fun getActiveModelLabel(modelId: String): String
    fun cancelGeneration()
    fun unloadModel()
    fun onAppBackgrounded()
    fun onTrimMemory(level: Int)

    suspend fun generateStream(
        modelId: String,
        contextSize: Int,
        userText: String,
        memoryContext: String,
        history: List<ChatMessage>,
        maxTokens: Int = 220,
        onVisibleToken: (String) -> Unit,
    ): String

    suspend fun generateStreamWithOptions(
        modelId: String,
        contextSize: Int,
        userText: String,
        memoryContext: String,
        history: List<ChatMessage>,
        maxTokens: Int = 220,
        personaOverride: String? = null,
        historyBlockStep: Int = 1,
        onVisibleToken: (String) -> Unit,
    ): String = generateStream(
        modelId = modelId,
        contextSize = contextSize,
        userText = userText,
        memoryContext = memoryContext,
        history = history,
        maxTokens = maxTokens,
        onVisibleToken = onVisibleToken,
    )
}

/**
 * Safe JNI wrapper around `libtess_llama.so`.
 * Failure to load native libraries never crashes the application; `isAvailable` reports false instead.
 */
object LlamaNativeBridge {
    val loadError: String?
    val isAvailable: Boolean

    init {
        var err: String? = null
        val ok = try {
            System.loadLibrary("tess_llama")
            true
        } catch (t: UnsatisfiedLinkError) {
            err = t.message ?: "UnsatisfiedLinkError"
            false
        } catch (t: Throwable) {
            err = "${t.javaClass.simpleName}: ${t.message}"
            false
        }
        isAvailable = ok
        loadError = err
    }

    external fun nativeInit(nativeLibDir: String): Boolean
    external fun nativeProbeGpuDevices(): String
    external fun nativeGetBackendStatus(): String
    external fun nativeLoadModel(
        modelPath: String,
        nCtx: Int,
        nThreads: Int,
        nBatch: Int,
        backendMode: Int,
        nGpuLayers: Int,
    ): Boolean
    external fun nativeUnloadModel()
    external fun nativeIsModelLoaded(): Boolean
    external fun nativeSetThreads(nThreads: Int)
    external fun nativeCancelGeneration()
    external fun nativeCountTokens(text: String): Int
    external fun nativeGetSystemInfo(): String
    external fun nativeGetLoadedBackends(): String
    external fun nativeGetLastError(): String
    external fun nativeGenerateStream(
        prompt: String,
        maxTokens: Int,
        temperature: Float,
        topP: Float,
        topK: Int,
        repeatPenalty: Float,
        callback: TokenCallback,
    ): NativeGenerationStats
}
