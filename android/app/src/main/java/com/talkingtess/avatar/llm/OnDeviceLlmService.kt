package com.talkingtess.avatar.llm

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.hardware.DeviceProfile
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
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Hardware-accelerated llama.cpp inference service (CPU ARM KleidiAI + optional Vulkan GPU offload).
 *  - Serializes all native model load/unload/generate/benchmark calls on one worker thread ("tess-llama-worker")
 *  - Automatically recovers on CPU if Vulkan GPU is unsupported, fails init, or hits memory pressure
 *  - Exposes lock-free cancelGeneration() safe from the UI thread
 *  - Reports verified backend status (never claims GPU unless ggml confirms offloaded GPU layers)
 */
class OnDeviceLlmService(
    context: Context,
    private val downloadManager: ModelDownloadManager,
    private val resourceMonitor: DeviceResourceMonitor,
    private val coordinator: CpuWorkloadCoordinator = CpuWorkloadCoordinator(),
) : LocalLlmEngine {
    companion object {
        private const val IDLE_UNLOAD_DELAY_MS = 120_000L
        private const val DEFAULT_BATCH_SIZE = 256
    }

    private val safetyPrefs = context.applicationContext.getSharedPreferences("tess_gpu_safety_v281", Context.MODE_PRIVATE)
    fun consumeInterruptedGpuWork(): String? {
        val stage = safetyPrefs.getString("pending_stage", null) ?: return null
        safetyPrefs.edit().remove("pending_stage").commit()
        forceCpuAfterMemoryPressure = true
        TessDiagnostics.record("GPU-SAFE", "Interrupted during $stage; CPU recovery selected", syncPersist = true)
        return stage
    }
    private fun markGpuWork(stage: String) {
        check(safetyPrefs.edit().putString("pending_stage", stage).commit()) { "Cannot save GPU checkpoint" }
        TessDiagnostics.record("GPU-SAFE", stage, syncPersist = true)
    }
    private fun clearGpuWork() { safetyPrefs.edit().remove("pending_stage").commit() }

    private val nativeLibDir: String = runCatching {
        context.applicationContext?.applicationInfo?.nativeLibraryDir ?: context.applicationInfo.nativeLibraryDir
    }.getOrDefault("")

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tess-llama-worker").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }
    private val workerDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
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

    @Volatile
    private var loadedBackendMode: ComputeBackendMode = ComputeBackendMode.AUTO

    @Volatile
    private var loadedEffectiveGpuLayers: Int = 0

    @Volatile
    private var configuredBackendMode: ComputeBackendMode = ComputeBackendMode.AUTO

    @Volatile
    private var configuredGpuLayers: Int = -1 // -1 = Auto, 0 = CPU, 1..99 = explicit

    @Volatile
    private var forceCpuAfterMemoryPressure = false

    private var idleUnloadRunnable: Runnable? = null

    private val _stats = MutableStateFlow(
        LlmPerformanceStats(
            status = if (LlamaNativeBridge.isAvailable) LocalLlmStatus.NO_MODEL else LocalLlmStatus.UNAVAILABLE,
            lastError = LlamaNativeBridge.loadError,
        )
    )
    override val stats: StateFlow<LlmPerformanceStats> = _stats.asStateFlow()

    private val _gpuProbe = MutableStateFlow(GpuDeviceProbe())
    val gpuProbe: StateFlow<GpuDeviceProbe> = _gpuProbe.asStateFlow()

    private val _benchmarkResults = MutableStateFlow<List<GpuBenchmarkRow>>(emptyList())
    val benchmarkResults: StateFlow<List<GpuBenchmarkRow>> = _benchmarkResults.asStateFlow()

    private val _benchmarkRunning = MutableStateFlow(false)
    val benchmarkRunning: StateFlow<Boolean> = _benchmarkRunning.asStateFlow()

    fun configureAcceleration(mode: ComputeBackendMode, gpuOffloadLayers: Int) {
        val changed = configuredBackendMode != mode || configuredGpuLayers != gpuOffloadLayers
        configuredBackendMode = mode
        configuredGpuLayers = gpuOffloadLayers
        if (mode != ComputeBackendMode.CPU_ONLY && gpuOffloadLayers != 0 && changed) {
            forceCpuAfterMemoryPressure = false
        }
    }

    fun probeHardwareAsync() {
        if (!LlamaNativeBridge.isAvailable) return
        executor.execute {
            runCatching {
                ensureBackendInitialized()
                refreshGpuProbe()
            }.onFailure { err ->
                TessDiagnostics.record("LLM-WARN", "GPU probe failed: ${err.message}")
            }
        }
    }

    override fun isModelReady(modelId: String): Boolean {
        return LlamaNativeBridge.isAvailable && downloadManager.getReadyModelFile(modelId) != null
    }

    override fun getActiveModelLabel(modelId: String): String {
        val spec = LocalModelCatalog.findById(modelId)
        val st = _stats.value
        val hw = if (st.usingGpu && st.offloadedLayers > 0) "Vulkan" else "CPU"
        return "On-Device (${spec.displayName} · $hw)"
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
        val snap = resourceMonitor.snapshot()
        val critical = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        val tightLow = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && snap.availableRamMb in 1L..850L
        if ((critical || tightLow) && loadedModelId != null) {
            if (coordinator.isLlmUsingGpu()) {
                forceCpuAfterMemoryPressure = true
                TessDiagnostics.record(
                    "LLM",
                    "onTrimMemory(level=$level, avail=${snap.availableRamMb}MB) — unloading GPU-offloaded model; next load recovers on CPU"
                )
            } else {
                TessDiagnostics.record("LLM", "onTrimMemory(level=$level) — unloading local model to free RAM")
            }
            unloadModel()
        }
    }

    private fun scheduleIdleUnload() {
        cancelIdleUnload()
        if (loadedModelId == null) return
        val snap = resourceMonitor.snapshot()
        if (snap.totalRamMb >= 9_500L && snap.availableRamMb >= 3_500L) {
            // Flagship devices (e.g. Z Fold 6 12 GB) keep warm weights across brief background hops.
            return
        }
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
                ensureBackendAndModelLoaded(spec, modelFile, safeCtx)
            }.onFailure { err ->
                TessDiagnostics.record("LLM-WARN", "Prewarm skipped: ${err.message}")
            }
        }
    }

    /**
     * Runs one selected benchmark at a time; full GPU offload is disabled.
     */
    suspend fun runGpuOffloadBenchmark(modelId: String, contextSize: Int, gpu: Boolean = false): List<GpuBenchmarkRow> {
        if (!LlamaNativeBridge.isAvailable) {
            return listOf(
                GpuBenchmarkRow(
                    label = "Unavailable",
                    requestedLayers = 0,
                    verifiedBackend = "Unavailable",
                    usingGpu = false,
                    offloadedLayers = 0,
                    totalLayers = 0,
                    loadTimeMs = 0L,
                    ttftMs = 0.0,
                    tokensPerSec = 0.0,
                    generatedTokens = 0,
                    ramAvailAfterMb = resourceMonitor.snapshot().availableRamMb,
                    error = LlamaNativeBridge.loadError ?: "Native library unavailable",
                )
            )
        }
        val spec = LocalModelCatalog.findById(modelId)
        val modelFile = downloadManager.getReadyModelFile(spec.id)
            ?: return listOf(
                GpuBenchmarkRow(
                    label = "No model",
                    requestedLayers = 0,
                    verifiedBackend = "None",
                    usingGpu = false,
                    offloadedLayers = 0,
                    totalLayers = 0,
                    loadTimeMs = 0L,
                    ttftMs = 0.0,
                    tokensPerSec = 0.0,
                    generatedTokens = 0,
                    ramAvailAfterMb = resourceMonitor.snapshot().availableRamMb,
                    error = "Download ${spec.displayName} first to run benchmark.",
                )
            )

        if (!_benchmarkRunning.compareAndSet(false, true)) return _benchmarkResults.value
        val caller = currentCoroutineContext()
        val benchPrompt = "<|im_start|>system\nYou are Tess. Reply concisely.<|im_end|>\n" +
            "<|im_start|>user\nGive me one witty sentence about desk robots.<|im_end|>\n" +
            "<|im_start|>assistant\n<think>\n\n</think>\n\n"
        val configs = listOf(if (gpu) Triple("GPU (4 layers)", ComputeBackendMode.VULKAN_GPU, 4)
            else Triple("CPU (0 layers)", ComputeBackendMode.CPU_ONLY, 0))
        return try {
            withContext(workerDispatcher) {
                val rows = mutableListOf<GpuBenchmarkRow>()
                markGpuWork("benchmark ${if (gpu) "GPU 4 layers" else "CPU"}")
                try {
                ensureBackendInitialized()
                val probe = refreshGpuProbe()
                val benchCtx = contextSize.coerceIn(512, 1024)
                val benchThreads = resourceMonitor.snapshot().recommendedThreads

                for ((label, mode, reqLayers) in configs) {
                    val snap = resourceMonitor.snapshot()
                    if (snap.lowMemory || snap.availableRamMb < 2500L || snap.thermalLevel >= 2 ||
                        spec.displayName.contains("4B", ignoreCase = true) || coordinator.isTtsSynthesizing()) {
                        rows += GpuBenchmarkRow(label = label, requestedLayers = reqLayers,
                            verifiedBackend = "Skipped", usingGpu = false, offloadedLayers = 0, totalLayers = 0,
                            loadTimeMs = 0L, ttftMs = 0.0, tokensPerSec = 0.0, generatedTokens = 0,
                            ramAvailAfterMb = snap.availableRamMb,
                            error = "Cool phone, free 2.5 GB RAM and use 0.6B or 1.7B")
                        continue
                    }
                    if (!caller.isActive) break
                    if (mode == ComputeBackendMode.VULKAN_GPU && !probe.gpuAvailable) {
                        rows += GpuBenchmarkRow(
                            label = label,
                            requestedLayers = reqLayers,
                            verifiedBackend = "No Vulkan GPU detected",
                            usingGpu = false,
                            offloadedLayers = 0,
                            totalLayers = 0,
                            loadTimeMs = 0L,
                            ttftMs = 0.0,
                            tokensPerSec = 0.0,
                            generatedTokens = 0,
                            ramAvailAfterMb = resourceMonitor.snapshot().availableRamMb,
                            fallbackReason = "Skipped: ggml reported zero GPU devices",
                        )
                        continue
                    }

                    unloadModelOnWorker()
                    val t0 = System.currentTimeMillis()
                    val ok = LlamaNativeBridge.nativeLoadModel(
                        modelPath = modelFile.absolutePath,
                        nCtx = benchCtx,
                        nThreads = benchThreads,
                        nBatch = 64,
                        backendMode = mode.nativeValue,
                        nGpuLayers = reqLayers,
                    )
                    val loadMs = System.currentTimeMillis() - t0
                    if (!ok) {
                        rows += GpuBenchmarkRow(
                            label = label,
                            requestedLayers = reqLayers,
                            verifiedBackend = "Load failed",
                            usingGpu = false,
                            offloadedLayers = 0,
                            totalLayers = 0,
                            loadTimeMs = loadMs,
                            ttftMs = 0.0,
                            tokensPerSec = 0.0,
                            generatedTokens = 0,
                            ramAvailAfterMb = resourceMonitor.snapshot().availableRamMb,
                            error = LlamaNativeBridge.nativeGetLastError(),
                        )
                        continue
                    }
                    val status = NativeBackendStatus.fromJson(
                        runCatching { LlamaNativeBridge.nativeGetBackendStatus() }.getOrDefault("{}")
                    )
                    val deadline = android.os.SystemClock.elapsedRealtime() + 20_000L
                    val genStats = LlamaNativeBridge.nativeGenerateStream(
                        prompt = benchPrompt,
                        maxTokens = 16,
                        temperature = 0.2f,
                        topP = 0.85f,
                        topK = 20,
                        repeatPenalty = 1.1f,
                        callback = object : TokenCallback {
                            override fun onToken(token: String): Boolean = caller.isActive && android.os.SystemClock.elapsedRealtime() < deadline
                        },
                    )
                    rows += GpuBenchmarkRow(
                        label = label,
                        requestedLayers = reqLayers,
                        verifiedBackend = status.verifiedSummary(),
                        usingGpu = status.usingGpu && status.offloadedLayers > 0,
                        offloadedLayers = status.offloadedLayers,
                        totalLayers = status.totalLayers,
                        loadTimeMs = loadMs,
                        ttftMs = genStats.ttftMs,
                        tokensPerSec = genStats.tokensPerSec,
                        generatedTokens = genStats.generatedTokens,
                        ramAvailAfterMb = resourceMonitor.snapshot().availableRamMb,
                        fallbackReason = status.fallbackReason,
                        error = genStats.error.ifBlank { if (genStats.cancelled) "Cancelled or deadline reached" else null },
                    )
                }

                // Force reload with saved user configuration on next turn.
                _benchmarkResults.update { old -> old.filterNot { it.requestedLayers == (if (gpu) 4 else 0) } + rows }
                TessDiagnostics.record(
                    "LLM-BENCH",
                    rows.joinToString(" | ") { r ->
                        String.format(
                            Locale.US,
                            "%s -> %s: %.1f tok/s, TTFT %.0fms, load %dms",
                            r.label, r.verifiedBackend, r.tokensPerSec, r.ttftMs, r.loadTimeMs
                        )
                    }
                )
                _benchmarkResults.value
                } finally {
                    unloadModelOnWorker()
                    clearGpuWork()
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            val row = GpuBenchmarkRow(label = "Benchmark", requestedLayers = if (gpu) 4 else 0,
                verifiedBackend = "Failed", usingGpu = false, offloadedLayers = 0, totalLayers = 0,
                loadTimeMs = 0L, ttftMs = 0.0, tokensPerSec = 0.0, generatedTokens = 0,
                ramAvailAfterMb = resourceMonitor.snapshot().availableRamMb, error = e.message ?: "Benchmark failed")
            _benchmarkResults.update { it.filterNot { r -> r.requestedLayers == row.requestedLayers } + row }
            TessDiagnostics.record("LLM-BENCH", row.error.orEmpty(), syncPersist = true)
            _benchmarkResults.value
        } finally {
            _benchmarkRunning.value = false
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

        return withContext(workerDispatcher) {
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

            val guardGeneration = _stats.value.usingGpu
            if (guardGeneration) markGpuWork("GPU generation: ${spec.displayName}")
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
                if (guardGeneration) clearGpuWork()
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
                    activeThreads = llmThreads,
                    cancelledLastTurn = nativeStats.cancelled,
                )
            }

            TessDiagnostics.record(
                "LLM",
                String.format(
                    Locale.US,
                    "%s [%s] prompt=%d (cached=%d) gen=%d ttft=%.0fms speed=%.1f tok/s ctx=%d/%d cancel=%s err=%s",
                    spec.displayName,
                    _stats.value.activeBackendLabel,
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

    private fun ensureBackendInitialized() {
        if (backendInitialized) return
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
        refreshGpuProbe()
    }

    private fun refreshGpuProbe(): GpuDeviceProbe {
        val raw = runCatching { LlamaNativeBridge.nativeProbeGpuDevices() }.getOrDefault("{}")
        val probe = GpuDeviceProbe.fromJson(raw)
        _gpuProbe.value = probe
        _stats.update {
            it.copy(
                gpuAvailable = probe.gpuAvailable,
                gpuDeviceDescription = probe.deviceDescription,
            )
        }
        TessDiagnostics.record(
            "LLM-GPU",
            if (probe.gpuAvailable) "Detected ${probe.deviceName} (${probe.deviceDescription}, ${probe.freeMb}/${probe.totalMb} MB)"
            else "No Vulkan GPU device detected by ggml — CPU (ARM KleidiAI) active"
        )
        return probe
    }

    private fun ensureBackendAndModelLoaded(spec: LocalModelSpec, modelFile: File, nCtx: Int) {
        ensureBackendInitialized()

        val snap = resourceMonitor.snapshot()
        val tier = DeviceProfile.detect(totalRamMb = snap.totalRamMb, cpuCores = snap.cpuCores)
        val effectiveMode = if (forceCpuAfterMemoryPressure) ComputeBackendMode.CPU_ONLY else configuredBackendMode
        val requestedGpuLayers = DeviceResourceMonitor.resolveGpuLayers(
            tier = tier,
            backendMode = effectiveMode,
            requestedLayers = configuredGpuLayers,
            modelId = spec.id,
            availableRamMb = snap.availableRamMb,
            thermalLevel = snap.thermalLevel,
        )
        val effectiveGpuLayers = GpuHotfixPolicy.limitLayers(requestedGpuLayers, snap.availableRamMb, snap.lowMemory, snap.thermalLevel)

        if (loadedModelId == spec.id &&
            loadedModelPath == modelFile.absolutePath &&
            loadedContextSize == nCtx &&
            loadedBackendMode == effectiveMode &&
            loadedEffectiveGpuLayers == effectiveGpuLayers &&
            LlamaNativeBridge.nativeIsModelLoaded()
        ) {
            return
        }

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
            "Loading ${spec.displayName} ctx=$nCtx threads=${snap.recommendedThreads} mode=${effectiveMode.name} " +
                "gpuLayers=$effectiveGpuLayers availRam=${snap.availableRamMb}MB thermal=${snap.thermalStatusLabel}"
        )
        val guardLoad = effectiveGpuLayers > 0 || _stats.value.usingGpu
        if (guardLoad) markGpuWork("model load: ${spec.displayName}, $effectiveGpuLayers GPU layers")
        val ok = try {
            LlamaNativeBridge.nativeLoadModel(
            modelPath = modelFile.absolutePath,
            nCtx = nCtx,
            nThreads = snap.recommendedThreads,
            nBatch = DEFAULT_BATCH_SIZE,
            backendMode = effectiveMode.nativeValue,
            nGpuLayers = effectiveGpuLayers,
            )
        } finally {
            if (guardLoad) clearGpuWork()
        }
        val loadMs = System.currentTimeMillis() - startMs
        if (!ok) {
            val err = LlamaNativeBridge.nativeGetLastError().ifEmpty { "Failed to load ${spec.displayName}" }
            loadedModelId = null
            loadedModelPath = null
            coordinator.setLlmUsingGpu(false)
            _stats.update {
                it.copy(
                    status = LocalLlmStatus.ERROR,
                    lastError = err,
                    usingGpu = false,
                    offloadedLayers = 0,
                )
            }
            throw IllegalStateException(err)
        }

        val status = NativeBackendStatus.fromJson(
            runCatching { LlamaNativeBridge.nativeGetBackendStatus() }.getOrDefault("{}")
        )
        val confirmedGpu = status.usingGpu && status.offloadedLayers > 0
        coordinator.setLlmUsingGpu(confirmedGpu)

        loadedModelId = spec.id
        loadedModelPath = modelFile.absolutePath
        loadedContextSize = nCtx
        loadedBackendMode = effectiveMode
        loadedEffectiveGpuLayers = effectiveGpuLayers

        _stats.update {
            it.copy(
                activeModelId = spec.id,
                activeModelName = spec.displayName,
                status = LocalLlmStatus.READY,
                loadTimeMs = loadMs,
                activeBackendLabel = status.verifiedSummary(),
                usingGpu = confirmedGpu,
                gpuDeviceDescription = status.gpuDeviceDesc.ifBlank { it.gpuDeviceDescription },
                offloadedLayers = status.offloadedLayers,
                totalLayers = status.totalLayers,
                fallbackReason = status.fallbackReason.ifBlank { null },
                contextUsed = 0,
                contextLimit = nCtx,
                lastError = null,
            )
        }
        TessDiagnostics.record(
            "LLM",
            "Loaded ${spec.displayName} in ${loadMs}ms on ${status.verifiedSummary()}" +
                if (status.fallbackReason.isNotBlank()) " (${status.fallbackReason})" else ""
        )
    }

    private fun unloadModelOnWorker() {
        if (LlamaNativeBridge.isAvailable && backendInitialized) {
            runCatching { LlamaNativeBridge.nativeUnloadModel() }
        }
        val prevId = loadedModelId
        loadedModelId = null
        loadedModelPath = null
        coordinator.setLlmUsingGpu(false)
        val ready = prevId != null && downloadManager.getReadyModelFile(prevId) != null
        _stats.update {
            it.copy(
                status = when {
                    !LlamaNativeBridge.isAvailable -> LocalLlmStatus.UNAVAILABLE
                    ready -> LocalLlmStatus.READY_TO_LOAD
                    else -> LocalLlmStatus.NO_MODEL
                },
                usingGpu = false,
                offloadedLayers = 0,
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
