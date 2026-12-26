package com.talkingtess.avatar.speech

import android.content.ComponentCallbacks2
import android.content.Context
import android.os.Handler
import android.os.Looper
import com.k2fsa.sherpa.onnx.GenerationConfig
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsKokoroModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.lipsync.AudioFormantAnalyzer
import com.talkingtess.avatar.llm.CpuWorkloadCoordinator
import com.talkingtess.avatar.llm.DeviceResourceMonitor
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
 * Offline Kokoro 82M neural TTS service backed by sherpa-onnx v2.0.4 (static ONNX Runtime).
 * v2.8.0 improvements:
 *  - Auto-heals missing pack selection (prefers installed Studio FP32 over missing INT8)
 *  - Keeps Studio FP32 warm across brief screen locks (no unload on UI_HIDDEN when RAM permits)
 *  - Reloads automatically when CPU thread budget expands by >=2 threads (never stuck at 1-2 threads)
 *  - Supports optional ONNX XNNPACK provider with automatic fallback to CPU multi-thread
 *  - Records verified active pack, voice ID, speaker sid, speed, provider, and RTF
 */
class KokoroTtsService(
    context: Context,
    private val downloadManager: VoiceModelDownloadManager,
    private val resourceMonitor: DeviceResourceMonitor,
    private val coordinator: CpuWorkloadCoordinator,
) : NeuralTtsEngine {
    companion object {
        private const val IDLE_UNLOAD_DELAY_MS = 180_000L

        private val nativeAvailable: Boolean
        private val nativeLoadError: String?

        init {
            var err: String? = null
            val ok = try {
                System.loadLibrary("sherpa-onnx-jni")
                true
            } catch (t: UnsatisfiedLinkError) {
                err = t.message ?: "UnsatisfiedLinkError"
                false
            } catch (t: Throwable) {
                err = "${t.javaClass.simpleName}: ${t.message}"
                false
            }
            nativeAvailable = ok
            nativeLoadError = err
        }

        /** Pure helper: resolves requested pack if ready, else best installed pack (preferring Studio FP32). */
        fun resolveBestReadyPackId(
            requestedPackId: String,
            installedPackIds: Set<String>,
        ): String? {
            if (requestedPackId in installedPackIds) return requestedPackId
            if (KokoroVoiceCatalog.STUDIO_FP32.id in installedPackIds) return KokoroVoiceCatalog.STUDIO_FP32.id
            if (KokoroVoiceCatalog.COMPACT_INT8.id in installedPackIds) return KokoroVoiceCatalog.COMPACT_INT8.id
            return installedPackIds.firstOrNull()
        }
    }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tess-kokoro-tts").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY
        }
    }
    private val ttsDispatcher: CoroutineDispatcher = executor.asCoroutineDispatcher()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cancelRequested = AtomicBoolean(false)

    @Volatile
    private var offlineTts: OfflineTts? = null

    @Volatile
    private var loadedPackId: String? = null

    @Volatile
    private var loadedAccent: VoiceAccent? = null

    @Volatile
    private var loadedTnPath: String = ""

    @Volatile
    private var loadedThreads: Int = 0

    @Volatile
    private var loadedProvider: String = KokoroOnnxProvider.CPU.onnxName

    @Volatile
    private var configuredProvider: KokoroOnnxProvider = KokoroOnnxProvider.CPU

    private var idleUnloadRunnable: Runnable? = null

    private val _stats = MutableStateFlow(
        NeuralTtsStats(
            status = if (nativeAvailable) NeuralTtsStatus.NO_MODEL else NeuralTtsStatus.UNAVAILABLE,
            lastError = nativeLoadError,
        )
    )
    override val stats: StateFlow<NeuralTtsStats> = _stats.asStateFlow()

    fun configureProvider(provider: KokoroOnnxProvider) {
        configuredProvider = provider
    }

    override fun isPackReady(packId: String): Boolean {
        return nativeAvailable && downloadManager.getInstalledPackDir(packId) != null
    }

    override fun findBestReadyPackId(preferredPackId: String): String? {
        if (!nativeAvailable) return null
        val installed = KokoroVoiceCatalog.PACKS
            .filter { downloadManager.getInstalledPackDir(it.id) != null }
            .map { it.id }
            .toSet()
        return resolveBestReadyPackId(preferredPackId, installed)
    }

    fun syncCatalogStatus(selectedPackId: String, selectedVoiceId: String) {
        if (!nativeAvailable) return
        val effectivePackId = findBestReadyPackId(selectedPackId) ?: selectedPackId
        val voice = KokoroVoiceCatalog.findVoiceById(selectedVoiceId)
        val pack = KokoroVoiceCatalog.findPackById(effectivePackId)
        val ready = downloadManager.getInstalledPackDir(effectivePackId) != null
        _stats.update { prev ->
            if (prev.status == NeuralTtsStatus.LOADING || prev.status == NeuralTtsStatus.SYNTHESIZING) {
                prev
            } else {
                val isLoadedHere = offlineTts != null && loadedPackId == effectivePackId
                prev.copy(
                    activePackId = if (isLoadedHere) loadedPackId else prev.activePackId,
                    activePackName = pack.displayName,
                    activeVoiceId = voice.id,
                    activeVoiceName = "${voice.displayName} (${voice.accent.label})",
                    activeSpeakerSid = voice.sid,
                    hasEnglishTn = downloadManager.getEnglishTnPathOrNull() != null,
                    status = when {
                        isLoadedHere -> NeuralTtsStatus.READY
                        ready -> NeuralTtsStatus.READY_TO_LOAD
                        else -> NeuralTtsStatus.NO_MODEL
                    },
                )
            }
        }
    }

    override fun cancelSynthesis() {
        cancelRequested.set(true)
    }

    override fun unloadModel() {
        cancelIdleUnload()
        cancelSynthesis()
        executor.execute {
            unloadOnWorker()
        }
    }

    fun unloadModelIfMatches(packId: String) {
        if (loadedPackId == packId) {
            unloadModel()
        }
    }

    override fun onAppForegrounded() {
        cancelIdleUnload()
    }

    override fun onAppBackgrounded() {
        cancelSynthesis()
        scheduleIdleUnload()
    }

    override fun onTrimMemory(level: Int) {
        val snap = resourceMonitor.snapshot()
        // v2.8.0: Keep Kokoro Studio FP32 warm across UI_HIDDEN when memory is healthy;
        // unload only on genuine RAM pressure.
        val critical = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        val lowAndTight = level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW && snap.availableRamMb in 1L..700L
        if ((critical || lowAndTight) && offlineTts != null) {
            TessDiagnostics.record(
                "KOKORO",
                "onTrimMemory(level=$level, avail=${snap.availableRamMb}MB) — unloading voice model to free RAM"
            )
            unloadModel()
        }
    }

    private fun scheduleIdleUnload() {
        cancelIdleUnload()
        if (offlineTts == null) return
        val snap = resourceMonitor.snapshot()
        if (snap.totalRamMb >= 9_500L && snap.availableRamMb >= 2_500L) {
            return
        }
        val r = Runnable {
            idleUnloadRunnable = null
            TessDiagnostics.record("KOKORO", "Idle background timeout (${IDLE_UNLOAD_DELAY_MS / 1000}s) — unloading voice model")
            unloadModel()
        }
        idleUnloadRunnable = r
        mainHandler.postDelayed(r, IDLE_UNLOAD_DELAY_MS)
    }

    private fun cancelIdleUnload() {
        idleUnloadRunnable?.let { mainHandler.removeCallbacks(it) }
        idleUnloadRunnable = null
    }

    fun prewarmPack(packId: String, voiceId: String) {
        if (!nativeAvailable) return
        val resolvedId = findBestReadyPackId(packId) ?: return
        val spec = KokoroVoiceCatalog.findPackById(resolvedId)
        val voice = KokoroVoiceCatalog.findVoiceById(voiceId)
        val packDir = downloadManager.getInstalledPackDir(spec.id) ?: return
        cancelIdleUnload()
        executor.execute {
            runCatching {
                val snap = resourceMonitor.snapshot()
                val targetThreads = coordinator.recommendTtsThreads(snap)
                val tnPath = downloadManager.getEnglishTnPathOrNull().orEmpty()
                ensureLoadedOnWorker(spec, packDir, voice, tnPath, targetThreads, configuredProvider.onnxName)
            }.onFailure { err ->
                TessDiagnostics.record("KOKORO-WARN", "Prewarm skipped: ${err.message}")
            }
        }
    }

    override suspend fun synthesizeSentence(
        packId: String,
        voiceId: String,
        speed: Float,
        text: String,
    ): SynthesizedSpeech? {
        cancelIdleUnload()
        val preparedText = SpeechTextPreprocessor.prepareForKokoro(text)
        if (preparedText.isEmpty()) return null
        if (!nativeAvailable) {
            _stats.update { it.copy(status = NeuralTtsStatus.UNAVAILABLE, lastError = nativeLoadError) }
            return null
        }

        val resolvedPackId = findBestReadyPackId(packId) ?: run {
            _stats.update { it.copy(status = NeuralTtsStatus.NO_MODEL, lastError = "No Kokoro voice pack installed") }
            return null
        }
        val spec = KokoroVoiceCatalog.findPackById(resolvedPackId)
        val voice = KokoroVoiceCatalog.findVoiceById(voiceId)
        val packDir = downloadManager.getInstalledPackDir(spec.id) ?: return null
        val safeSpeed = KokoroVoiceCatalog.clampSpeed(speed)
        cancelRequested.set(false)
        val callerContext = currentCoroutineContext()

        return withContext(ttsDispatcher) {
            if (cancelRequested.get() || !callerContext.isActive) {
                throw CancellationException("Kokoro synthesis cancelled before start")
            }

            coordinator.setTtsSynthesizing(true)
            try {
                val snap = resourceMonitor.snapshot()
                val targetThreads = coordinator.recommendTtsThreads(snap)
                val tnPath = downloadManager.getEnglishTnPathOrNull().orEmpty()
                val tts = ensureLoadedOnWorker(spec, packDir, voice, tnPath, targetThreads, configuredProvider.onnxName)

                _stats.update {
                    it.copy(
                        activePackId = spec.id,
                        activePackName = spec.displayName,
                        activeVoiceId = voice.id,
                        activeVoiceName = "${voice.displayName} (${voice.accent.label})",
                        activeSpeakerSid = voice.sid,
                        appliedSpeed = safeSpeed,
                        onnxProvider = loadedProvider,
                        status = NeuralTtsStatus.SYNTHESIZING,
                        activeThreads = loadedThreads,
                        hasEnglishTn = tnPath.isNotEmpty(),
                        lastError = null,
                    )
                }

                val genConfig = GenerationConfig(
                    silenceScale = 0.16f,
                    speed = safeSpeed,
                    sid = voice.sid,
                )

                val startNs = System.nanoTime()
                val audio = tts.generateWithConfigAndCallback(
                    text = preparedText,
                    config = genConfig,
                ) { _ ->
                    if (cancelRequested.get() || !callerContext.isActive) 0 else 1
                }
                val synthMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(1L)

                if (cancelRequested.get() || !callerContext.isActive) {
                    _stats.update { it.copy(status = NeuralTtsStatus.READY) }
                    throw CancellationException("Kokoro synthesis cancelled")
                }

                val samples = audio.samples
                val sampleRate = audio.sampleRate.takeIf { it > 0 } ?: 24_000
                if (samples.isEmpty() || !AudioFormantAnalyzer.hasAudibleFloatPcm(samples, sampleRate)) {
                    TessDiagnostics.record("KOKORO-WARN", "Generated empty/inaudible audio for len=${preparedText.length}")
                    _stats.update { it.copy(status = NeuralTtsStatus.READY, lastError = "Generated empty audio") }
                    return@withContext null
                }

                val durationSec = samples.size.toFloat() / sampleRate.toFloat()
                val rtf = if (durationSec > 0f) (synthMs / 1000f) / durationSec else 0f
                val pcm16 = SpeechTextPreprocessor.floatPcmToNormalizedPcm16(samples)
                val envelope = AudioFormantAnalyzer.analyzeFloatPcm(samples, sampleRate)

                _stats.update {
                    it.copy(
                        status = NeuralTtsStatus.READY,
                        sampleRate = sampleRate,
                        lastSynthMs = synthMs,
                        lastAudioSec = durationSec,
                        lastRtf = rtf,
                        activeThreads = loadedThreads,
                        onnxProvider = loadedProvider,
                        activeSpeakerSid = voice.sid,
                        appliedSpeed = safeSpeed,
                        lastError = null,
                    )
                }

                TessDiagnostics.record(
                    "KOKORO",
                    String.format(
                        Locale.US,
                        "pack=%s voice=%s(sid=%d) speed=%.2f prov=%s dur=%.2fs synth=%dms RTF=%.2f threads=%d llmGpu=%s",
                        spec.id,
                        voice.id,
                        voice.sid,
                        safeSpeed,
                        loadedProvider,
                        durationSec,
                        synthMs,
                        rtf,
                        loadedThreads,
                        coordinator.isLlmUsingGpu(),
                    )
                )

                SynthesizedSpeech(
                    text = preparedText,
                    samples = samples,
                    pcm16 = pcm16,
                    sampleRate = sampleRate,
                    envelopeFrames = envelope,
                    durationSec = durationSec,
                    synthMs = synthMs,
                    rtf = rtf,
                    packId = spec.id,
                    voiceId = voice.id,
                    speakerSid = voice.sid,
                    appliedSpeed = safeSpeed,
                )
            } catch (ce: CancellationException) {
                _stats.update { prev ->
                    prev.copy(status = if (offlineTts != null) NeuralTtsStatus.READY else NeuralTtsStatus.READY_TO_LOAD)
                }
                throw ce
            } catch (t: Throwable) {
                val msg = "${t.javaClass.simpleName}: ${t.message}"
                TessDiagnostics.record("KOKORO-ERR", msg)
                _stats.update { it.copy(status = NeuralTtsStatus.ERROR, lastError = msg) }
                null
            } finally {
                coordinator.setTtsSynthesizing(false)
            }
        }
    }

    private fun buildOfflineTts(
        spec: KokoroModelPackSpec,
        packDir: File,
        voice: KokoroVoicePreset,
        tnPath: String,
        targetThreads: Int,
        provider: String,
    ): OfflineTts {
        val lexFile = File(packDir, voice.accent.lexiconFile).let { f ->
            if (f.isFile) f else File(packDir, "lexicon-us-en.txt")
        }
        val modelFile = File(packDir, spec.modelFileName)
        val voicesFile = File(packDir, "voices.bin")
        val tokensFile = File(packDir, "tokens.txt")

        val config = OfflineTtsConfig(
            model = OfflineTtsModelConfig(
                kokoro = OfflineTtsKokoroModelConfig(
                    model = modelFile.absolutePath,
                    voices = voicesFile.absolutePath,
                    tokens = tokensFile.absolutePath,
                    lexicon = lexFile.absolutePath,
                    lengthScale = 1.0f,
                ),
                numThreads = targetThreads,
                debug = false,
                provider = provider,
            ),
            ruleFsts = tnPath,
            maxNumSentences = 1,
            silenceScale = 0.16f,
        )
        return OfflineTts(assetManager = null, config = config)
    }

    private fun ensureLoadedOnWorker(
        spec: KokoroModelPackSpec,
        packDir: File,
        voice: KokoroVoicePreset,
        tnPath: String,
        targetThreads: Int,
        requestedProvider: String,
    ): OfflineTts {
        val current = offlineTts
        val threadBudgetExpanded = targetThreads >= loadedThreads + 2
        if (current != null &&
            loadedPackId == spec.id &&
            loadedAccent == voice.accent &&
            loadedTnPath == tnPath &&
            loadedProvider == requestedProvider &&
            !threadBudgetExpanded
        ) {
            return current
        }

        unloadOnWorker()

        _stats.update {
            it.copy(
                activePackId = spec.id,
                activePackName = spec.displayName,
                activeVoiceId = voice.id,
                activeVoiceName = "${voice.displayName} (${voice.accent.label})",
                activeSpeakerSid = voice.sid,
                status = NeuralTtsStatus.LOADING,
                activeThreads = targetThreads,
                onnxProvider = requestedProvider,
                hasEnglishTn = tnPath.isNotEmpty(),
                lastError = null,
            )
        }

        val startMs = System.currentTimeMillis()
        var actualProvider = requestedProvider
        TessDiagnostics.record(
            "KOKORO",
            "Loading ${spec.displayName} accent=${voice.accent.name} threads=$targetThreads provider=$requestedProvider tn=${tnPath.isNotEmpty()}"
        )
        val created = try {
            buildOfflineTts(spec, packDir, voice, tnPath, targetThreads, requestedProvider)
        } catch (t: Throwable) {
            if (requestedProvider != KokoroOnnxProvider.CPU.onnxName) {
                TessDiagnostics.record("KOKORO-WARN", "Provider '$requestedProvider' failed (${t.message}); falling back to cpu")
                actualProvider = KokoroOnnxProvider.CPU.onnxName
                buildOfflineTts(spec, packDir, voice, tnPath, targetThreads, actualProvider)
            } else {
                throw t
            }
        }
        val loadMs = System.currentTimeMillis() - startMs

        offlineTts = created
        loadedPackId = spec.id
        loadedAccent = voice.accent
        loadedTnPath = tnPath
        loadedThreads = targetThreads
        loadedProvider = actualProvider

        _stats.update {
            it.copy(
                status = NeuralTtsStatus.READY,
                sampleRate = runCatching { created.sampleRate() }.getOrDefault(24_000),
                loadTimeMs = loadMs,
                activeThreads = targetThreads,
                onnxProvider = actualProvider,
                lastError = null,
            )
        }
        TessDiagnostics.record("KOKORO", "Loaded ${spec.displayName} in ${loadMs}ms (sr=${created.sampleRate()}, prov=$actualProvider, threads=$targetThreads)")
        return created
    }

    private fun unloadOnWorker() {
        val current = offlineTts
        offlineTts = null
        if (current != null) {
            runCatching { current.release() }
        }
        val prevPack = loadedPackId
        loadedPackId = null
        loadedAccent = null
        loadedTnPath = ""
        loadedThreads = 0
        val ready = prevPack != null && downloadManager.getInstalledPackDir(prevPack) != null
        _stats.update {
            it.copy(
                status = when {
                    !nativeAvailable -> NeuralTtsStatus.UNAVAILABLE
                    ready -> NeuralTtsStatus.READY_TO_LOAD
                    else -> NeuralTtsStatus.NO_MODEL
                }
            )
        }
        if (prevPack != null) {
            TessDiagnostics.record("KOKORO", "Unloaded voice pack $prevPack")
        }
    }

    fun release() {
        cancelIdleUnload()
        cancelSynthesis()
        runCatching {
            executor.execute { unloadOnWorker() }
            executor.shutdown()
        }
    }
}
