package com.talkingtess.avatar.llm

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.memory.ChatMessage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Single-threaded CPU llama.cpp service designed to coexist cleanly with Filament 1.70.0 GPU rendering.
 *  - Serializes all native model load/unload/generate calls on one dedicated thread ("tess-llama-cpu")
 *  - Exposes lock-free cancelGeneration() safe from the UI thread
 *  - Dynamically caps threads based on PowerManager thermal state
 *  - Unloads model weights after 90 s in background or immediately on critical memory pressure
 */
class OnDeviceLlmService(
    context: Context,
    private val downloadManager: ModelDownloadManager,
    private val resourceMonitor: DeviceResourceMonitor,
    private val coordinator: CpuWorkloadCoordinator = CpuWorkloadCoordinator(),
) : LocalLlmEngine {
    companion object {
        private const val IDLE_UNLOAD_DELAY_MS = 90_000L
        private const val DEFAULT_BATCH_SIZE = 256
    }

    private val nativeLibDir: String = runCatching {
        context.applicationContext?.applicationInfo?.nativeLibraryDir ?: context.applicationInfo.nativeLibraryDir
    }.getOrDefault("")

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tess-llama-cpu").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }
    }
    private val cpuDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cancelRequested = AtomicBoolean(false)

    @Volatile
    private var backendInitialized = false

    @Volatile
    private var loadedModelId: String? = null

    @Volatile
    private var loadedModelPath: String? = null

    @Volatile
    private var loadedContextSize: Int = Qwen3PromptBuilder.DEFAULT_CONTEXT_SIZE

    private var idleUnloadRunnable: Runnable? = null

    private val _stats = MutableStateFlow(
        LlmPerformanceStats(
            status = if (LlamaNativeBridge.isAvailable) LocalLlmStatus.NO_MODEL else LocalLlmStatus.UNAVAILABLE,
            lastError = LlamaNativeBridge.loadError,
        )
    )
    override val stats: StateFlow<LlmPerformanceStats> = _stats.asStateFlow()

    override fun isModelReady(modelId: String): Boolean {
        return LlamaNativeBridge.isAvailable && downloadManager.getReadyModelFile(modelId) != null
    }

    override fun getActiveModelLabel(modelId: String): String {
        val spec = LocalModelCatalog.findById(modelId)
        return "On-Device (${spec.displayName})"
    }

    fun syncCatalogStatus(selectedModelId: String) {
        if (!LlamaNativeBridge.isAvailable) return
        if (loadedModelId == selectedModelId && LlamaNativeBridge.nativeIsModelLoaded()) return
        val ready = downloadManager.getReadyModelFile(selectedModelId) != null
        _stats.update { prev ->
            if (prev.status == LocalLlmStatus.LOADING || prev.status == LocalLlmStatus.GENERATING) {
                prev
            } else {
                prev.copy(
                    activeModelName = LocalModelCatalog.findById(selectedModelId).displayName,
                    status = if (ready) LocalLlmStatus.READY_TO_LOAD else LocalLlmStatus.NO_MODEL,
                )
            }
        }
    }

    override fun cancelGeneration() {
        cancelRequested.set(true)
        if (LlamaNativeBridge.isAvailable) {
            runCatching { LlamaNativeBridge.nativeCancelGeneration() }
        }
    }

    override fun unloadModel() {
        cancelIdleUnload()
        cancelGeneration()
        executor.execute {
            unloadModelOnWorker()
        }
    }

    fun unloadModelIfMatches(modelId: String) {
        if (loadedModelId == modelId) {
            unloadModel()
        }
    }

    fun onAppForegrounded() {
        cancelIdleUnload()
    }

    override fun onAppBackgrounded() {
        cancelGeneration()
        scheduleIdleUnload()
    }

    override fun onTrimMemory(level: Int) {
        val shouldUnload = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (shouldUnload && loadedModelId != null) {
            TessDiagnostics.record("LLM", "onTrimMemory(level=$level) — unloading local model to free RAM")
            unloadModel()
        }
    }

    private fun scheduleIdleUnload() {
        cancelIdleUnload()
        if (loadedModelId == null) return
        val r = Runnable {
            idleUnloadRunnable = null
            TessDiagnostics.record("LLM", "Idle background timeout (${IDLE_UNLOAD_DELAY_MS / 1000}s) — unloading model")
            unloadModel()
        }
        idleUnloadRunnable = r
        mainHandler.postDelayed(r, IDLE_UNLOAD_DELAY_MS)
    }

    private fun cancelIdleUnload() {
        idleUnloadRunnable?.let { mainHandler.removeCallbacks(it) }
        idleUnloadRunnable = null
    }

    fun prewarmModel(modelId: String, contextSize: Int) {
        if (!LlamaNativeBridge.isAvailable) return
        val spec = LocalModelCatalog.findById(modelId)
        val modelFile = downloadManager.getReadyModelFile(spec.id) ?: return
        val safeCtx = contextSize.coerceIn(512, 4096)
        cancelIdleUnload()
        executor.execute {
            runCatching {
                Thread.currentThread().priority =
                    if (coordinator.isRobotHeadlessMode()) Thread.NORM_PRIORITY else Thread.NORM_PRIORITY - 1
                ensureBackendAndModelLoaded(spec, modelFile, safeCtx)
            }.onFailure { err ->
                TessDiagnostics.record("LLM-WARN", "Prewarm skipped: ${err.message}")
            }
        }
    }

    override suspend fun generateStream(
        modelId: String,
        contextSize: Int,
        userText: String,
        memoryContext: String,
        history: List<ChatMessage>,
        maxTokens: Int,
        onVisibleToken: (String) -> Unit,
    ): String = generateStreamWithOptions(
        modelId = modelId,
        contextSize = contextSize,
        userText = userText,
        memoryContext = memoryContext,
        history = history,
        maxTokens = maxTokens,
        personaOverride = null,
        historyBlockStep = 1,
        onVisibleToken = onVisibleToken,
    )

    override suspend fun generateStreamWithOptions(
        modelId: String,
        contextSize: Int,
        userText: String,
        memoryContext: String,
        history: List<ChatMessage>,
        maxTokens: Int,
        personaOverride: String?,
        historyBlockStep: Int,
        onVisibleToken: (String) -> Unit,
    ): String {
        cancelIdleUnload()
        if (!LlamaNativeBridge.isAvailable) {
            val err = LlamaNativeBridge.loadError ?: "Native llama.cpp library unavailable on this ABI"
            _stats.update { it.copy(status = LocalLlmStatus.UNAVAILABLE, lastError = err) }
            throw IllegalStateException(err)
        }

        val spec = LocalModelCatalog.findById(modelId)
        val modelFile: File = downloadManager.getReadyModelFile(spec.id)
            ?: throw IllegalStateException("${spec.displayName} is not downloaded yet. Open Model Manager in Settings.")

        val safeCtx = contextSize.coerceIn(512, 4096)
        cancelRequested.set(false)
        val callerContext = currentCoroutineContext()

        return withContext(cpuDispatcher) {
            Thread.currentThread().priority =
                if (coordinator.isRobotHeadlessMode()) Thread.NORM_PRIORITY else Thread.NORM_PRIORITY - 1
            ensureBackendAndModelLoaded(spec, modelFile, safeCtx)

            val snap = resourceMonitor.snapshot()
            val llmThreads = coordinator.recommendLlmThreads(snap)
            LlamaNativeBridge.nativeSetThreads(llmThreads)
            _stats.update {
                it.copy(
                    status = LocalLlmStatus.GENERATING,
                    activeThreads = llmThreads,
                    lastError = null,
                    cancelledLastTurn = false,
                )
            }

            val prompt = Qwen3PromptBuilder.buildPrompt(
                userText = userText,
                memoryContext = memoryContext,
                history = history,
                contextSize = safeCtx,
                reserveResponseTokens = maxTokens.coerceIn(128, 384),
                tokenCounter = { chunk ->
                    val n = runCatching { LlamaNativeBridge.nativeCountTokens(chunk) }.getOrDefault(0)
                    if (n > 0) n else Qwen3PromptBuilder.estimateTokens(chunk)
                },
                personaOverride = personaOverride,
                historyBlockStep = historyBlockStep,
            )

            val thinkFilter = ThinkTagFilter()
            val visibleBuilder = StringBuilder()

            coordinator.setLlmGenerating(true)
            val nativeStats = try {
                LlamaNativeBridge.nativeGenerateStream(
                    prompt = prompt,
                    maxTokens = maxTokens,
                    temperature = 0.7f,
                    topP = 0.85f,
                    topK = 20,
                    repeatPenalty = 1.1f,
                    callback = object : TokenCallback {
                        override fun onToken(token: String): Boolean {
                            if (cancelRequested.get() || !callerContext.isActive) {
                                return false
                            }
                            val visible = thinkFilter.consume(token)
                            if (visible.isNotEmpty()) {
                                visibleBuilder.append(visible)
                                onVisibleToken(visible)
                            }
                            return !cancelRequested.get() && callerContext.isActive
                        }
                    },
                )
            } finally {
                coordinator.setLlmGenerating(false)
            }

            val tail = thinkFilter.flush()
            if (tail.isNotEmpty() && !nativeStats.cancelled) {
                visibleBuilder.append(tail)
                onVisibleToken(tail)
            }

            _stats.update { prev ->
                prev.copy(
                    status = if (nativeStats.error.isNotEmpty()) LocalLlmStatus.ERROR else LocalLlmStatus.READY,
                    lastError = nativeStats.error.ifEmpty { null },
                    promptTokens = nativeStats.promptTokens,
                    cachedPrefixTokens = nativeStats.cachedPrefixTokens,
                    generatedTokens = nativeStats.generatedTokens,
                    contextUsed = nativeStats.contextUsed,
                    contextLimit = nativeStats.contextLimit.takeIf { it > 0 } ?: safeCtx,
                    promptEvalMs = nativeStats.promptEvalMs,
                    ttftMs = nativeStats.ttftMs,
                    generationMs = nativeStats.generationMs,
                    tokensPerSec = nativeStats.tokensPerSec,
                    activeThreads = snap.recommendedThreads,
                    cancelledLastTurn = nativeStats.cancelled,
                )
            }

            TessDiagnostics.record(
                "LLM",
                String.format(
                    java.util.Locale.US,
                    "%s prompt=%d (cached=%d) gen=%d ttft=%.0fms speed=%.1f tok/s ctx=%d/%d cancel=%s err=%s",
                    spec.displayName,
                    nativeStats.promptTokens,
                    nativeStats.cachedPrefixTokens,
                    nativeStats.generatedTokens,
                    nativeStats.ttftMs,
                    nativeStats.tokensPerSec,
                    nativeStats.contextUsed,
                    nativeStats.contextLimit,
                    nativeStats.cancelled,
                    nativeStats.error.ifEmpty { "none" },
                )
            )

            if (nativeStats.cancelled || cancelRequested.get()) {
                throw CancellationException("On-device generation cancelled")
            }
            if (nativeStats.error.isNotEmpty()) {
                throw IllegalStateException(nativeStats.error)
            }
            visibleBuilder.toString().trim()
        }
    }

    private fun ensureBackendAndModelLoaded(spec: LocalModelSpec, modelFile: File, nCtx: Int) {
        if (!backendInitialized) {
            val ok = LlamaNativeBridge.nativeInit(nativeLibDir)
            if (!ok) {
                val err = LlamaNativeBridge.nativeGetLastError().ifEmpty { "Failed to initialize llama.cpp backend" }
                throw IllegalStateException(err)
            }
            backendInitialized = true
            val backend = runCatching { LlamaNativeBridge.nativeGetLoadedBackends() }.getOrDefault("")
            val sys = runCatching { LlamaNativeBridge.nativeGetSystemInfo() }.getOrDefault("")
            TessDiagnostics.record("LLM", "Backend initialized: $backend")
            _stats.update { it.copy(backendInfo = backend, systemInfo = sys) }
        }

        if (loadedModelId == spec.id &&
            loadedModelPath == modelFile.absolutePath &&
            loadedContextSize == nCtx &&
            LlamaNativeBridge.nativeIsModelLoaded()
        ) {
            return
        }

        val snap = resourceMonitor.snapshot()
        _stats.update {
            it.copy(
                activeModelId = spec.id,
                activeModelName = spec.displayName,
                status = LocalLlmStatus.LOADING,
                activeThreads = snap.recommendedThreads,
                contextLimit = nCtx,
                lastError = null,
            )
        }

        val startMs = System.currentTimeMillis()
        TessDiagnostics.record(
            "LLM",
            "Loading ${spec.displayName} ctx=$nCtx threads=${snap.recommendedThreads} availRam=${snap.availableRamMb}MB thermal=${snap.thermalStatusLabel}"
        )
        val ok = LlamaNativeBridge.nativeLoadModel(
            modelPath = modelFile.absolutePath,
            nCtx = nCtx,
            nThreads = snap.recommendedThreads,
            nBatch = DEFAULT_BATCH_SIZE,
        )
        val loadMs = System.currentTimeMillis() - startMs
        if (!ok) {
            val err = LlamaNativeBridge.nativeGetLastError().ifEmpty { "Failed to load ${spec.displayName}" }
            loadedModelId = null
            loadedModelPath = null
            _stats.update {
                it.copy(
                    status = LocalLlmStatus.ERROR,
                    lastError = err,
                )
            }
            throw IllegalStateException(err)
        }

        loadedModelId = spec.id
        loadedModelPath = modelFile.absolutePath
        loadedContextSize = nCtx
        _stats.update {
            it.copy(
                activeModelId = spec.id,
                activeModelName = spec.displayName,
                status = LocalLlmStatus.READY,
                loadTimeMs = loadMs,
                contextUsed = 0,
                contextLimit = nCtx,
                lastError = null,
            )
        }
        TessDiagnostics.record("LLM", "Loaded ${spec.displayName} in ${loadMs}ms")
    }

    private fun unloadModelOnWorker() {
        if (LlamaNativeBridge.isAvailable && backendInitialized) {
            runCatching { LlamaNativeBridge.nativeUnloadModel() }
        }
        val prevId = loadedModelId
        loadedModelId = null
        loadedModelPath = null
        val ready = prevId != null && downloadManager.getReadyModelFile(prevId) != null
        _stats.update {
            it.copy(
                status = when {
                    !LlamaNativeBridge.isAvailable -> LocalLlmStatus.UNAVAILABLE
                    ready -> LocalLlmStatus.READY_TO_LOAD
                    else -> LocalLlmStatus.NO_MODEL
                },
                contextUsed = 0,
            )
        }
        if (prevId != null) {
            TessDiagnostics.record("LLM", "Unloaded model $prevId")
        }
    }

    fun release() {
        cancelIdleUnload()
        cancelGeneration()
        runCatching {
            executor.execute {
                unloadModelOnWorker()
            }
            executor.shutdown()
        }
    }
}
