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
 *  - Serializes load/unload/synthesis on a single daemon thread ("tess-kokoro-tts")
 *  - Keeps weights warm across turns; only reloads when pack, accent (US<->UK lexicon), or TN FST changes
 *  - Coordinates thread budget with OnDeviceLlmService via CpuWorkloadCoordinator
 *  - Cancels active synthesis cleanly via sherpa-onnx progress callback returning 0
 *  - Unloads weights after 120 s in background or immediately on critical memory pressure
 */
class KokoroTtsService(
    context: Context,
    private val downloadManager: VoiceModelDownloadManager,
    private val resourceMonitor: DeviceResourceMonitor,
    private val coordinator: CpuWorkloadCoordinator,
) : NeuralTtsEngine {
    companion object {
        private const val IDLE_UNLOAD_DELAY_MS = 120_000L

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
    }

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "tess-kokoro-tts").apply {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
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

    private var idleUnloadRunnable: Runnable? = null

    private val _stats = MutableStateFlow(
        NeuralTtsStats(
            status = if (nativeAvailable) NeuralTtsStatus.NO_MODEL else NeuralTtsStatus.UNAVAILABLE,
            lastError = nativeLoadError,
        )
    )
    override val stats: StateFlow<NeuralTtsStats> = _stats.asStateFlow()

    override fun isPackReady(packId: String): Boolean {
        return nativeAvailable && downloadManager.getInstalledPackDir(packId) != null
    }

    fun syncCatalogStatus(selectedPackId: String, selectedVoiceId: String) {
        if (!nativeAvailable) return
        val voice = KokoroVoiceCatalog.findVoiceById(selectedVoiceId)
        val pack = KokoroVoiceCatalog.findPackById(selectedPackId)
        val ready = downloadManager.getInstalledPackDir(selectedPackId) != null
        _stats.update { prev ->
            if (prev.status == NeuralTtsStatus.LOADING || prev.status == NeuralTtsStatus.SYNTHESIZING) {
                prev
            } else {
                val isLoadedHere = offlineTts != null && loadedPackId == selectedPackId
                prev.copy(
                    activePackId = if (isLoadedHere) loadedPackId else prev.activePackId,
                    activePackName = pack.displayName,
                    activeVoiceId = voice.id,
                    activeVoiceName = "${voice.displayName} (${voice.accent.label})",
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
        @Suppress("DEPRECATION")
        val critical = level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL ||
            level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN ||
            level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND
        if (critical && offlineTts != null) {
            TessDiagnostics.record("KOKORO", "onTrimMemory(level=$level) — unloading voice model to free RAM")
            unloadModel()
        }
    }

    private fun scheduleIdleUnload() {
        cancelIdleUnload()
        if (offlineTts == null) return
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
        val spec = KokoroVoiceCatalog.findPackById(packId)
        val voice = KokoroVoiceCatalog.findVoiceById(voiceId)
        val packDir = downloadManager.getInstalledPackDir(spec.id) ?: return
        cancelIdleUnload()
        executor.execute {
            runCatching {
                Thread.currentThread().priority =
                    if (coordinator.isRobotHeadlessMode()) Thread.NORM_PRIORITY else Thread.NORM_PRIORITY - 1
                val snap = resourceMonitor.snapshot()
                val targetThreads = coordinator.recommendTtsThreads(snap)
                val tnPath = downloadManager.getEnglishTnPathOrNull().orEmpty()
                ensureLoadedOnWorker(spec, packDir, voice, tnPath, targetThreads)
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

        val spec = KokoroVoiceCatalog.findPackById(packId)
        val voice = KokoroVoiceCatalog.findVoiceById(voiceId)
        val packDir = downloadManager.getInstalledPackDir(spec.id) ?: return null
        val safeSpeed = KokoroVoiceCatalog.clampSpeed(speed)
        cancelRequested.set(false)
        val callerContext = currentCoroutineContext()

        return withContext(ttsDispatcher) {
            if (cancelRequested.get() || !callerContext.isActive) {
                throw CancellationException("Kokoro synthesis cancelled before start")
            }

            Thread.currentThread().priority =
                if (coordinator.isRobotHeadlessMode()) Thread.NORM_PRIORITY else Thread.NORM_PRIORITY - 1
            coordinator.setTtsSynthesizing(true)
            try {
                val snap = resourceMonitor.snapshot()
                val targetThreads = coordinator.recommendTtsThreads(snap)
                val tnPath = downloadManager.getEnglishTnPathOrNull().orEmpty()
                val tts = ensureLoadedOnWorker(spec, packDir, voice, tnPath, targetThreads)

                _stats.update {
                    it.copy(
                        activePackId = spec.id,
                        activePackName = spec.displayName,
                        activeVoiceId = voice.id,
                        activeVoiceName = "${voice.displayName} (${voice.accent.label})",
                        status = NeuralTtsStatus.SYNTHESIZING,
                        activeThreads = loadedThreads,
                        hasEnglishTn = tnPath.isNotEmpty(),
                        lastError = null,
                    )
                }

                val genConfig = GenerationConfig(
                    silenceScale = 0.2f,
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
                        lastError = null,
                    )
                }

                TessDiagnostics.record(
                    "KOKORO",
                    String.format(
                        Locale.US,
                        "voice=%s speed=%.2f dur=%.2fs synth=%dms RTF=%.2f threads=%d llmBusy=%s",
                        voice.id,
                        safeSpeed,
                        durationSec,
                        synthMs,
                        rtf,
                        loadedThreads,
                        coordinator.isLlmGenerating(),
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

    private fun ensureLoadedOnWorker(
        spec: KokoroModelPackSpec,
        packDir: File,
        voice: KokoroVoicePreset,
        tnPath: String,
        targetThreads: Int,
    ): OfflineTts {
        val current = offlineTts
        if (current != null &&
            loadedPackId == spec.id &&
            loadedAccent == voice.accent &&
            loadedTnPath == tnPath
        ) {
            return current
        }

        unloadOnWorker()

        val lexFile = File(packDir, voice.accent.lexiconFile).let { f ->
            if (f.isFile) f else File(packDir, "lexicon-us-en.txt")
        }
        val modelFile = File(packDir, spec.modelFileName)
        val voicesFile = File(packDir, "voices.bin")
        val tokensFile = File(packDir, "tokens.txt")

        _stats.update {
            it.copy(
                activePackId = spec.id,
                activePackName = spec.displayName,
                activeVoiceId = voice.id,
                activeVoiceName = "${voice.displayName} (${voice.accent.label})",
                status = NeuralTtsStatus.LOADING,
                activeThreads = targetThreads,
                hasEnglishTn = tnPath.isNotEmpty(),
                lastError = null,
            )
        }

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
                provider = "cpu",
            ),
            ruleFsts = tnPath,
            maxNumSentences = 1,
            silenceScale = 0.2f,
        )

        val startMs = System.currentTimeMillis()
        TessDiagnostics.record(
            "KOKORO",
            "Loading ${spec.displayName} accent=${voice.accent.name} threads=$targetThreads tn=${tnPath.isNotEmpty()}"
        )
        val created = OfflineTts(assetManager = null, config = config)
        val loadMs = System.currentTimeMillis() - startMs

        offlineTts = created
        loadedPackId = spec.id
        loadedAccent = voice.accent
        loadedTnPath = tnPath
        loadedThreads = targetThreads

        _stats.update {
            it.copy(
                status = NeuralTtsStatus.READY,
                sampleRate = runCatching { created.sampleRate() }.getOrDefault(24_000),
                loadTimeMs = loadMs,
                activeThreads = targetThreads,
                lastError = null,
            )
        }
        TessDiagnostics.record("KOKORO", "Loaded ${spec.displayName} in ${loadMs}ms (sr=${created.sampleRate()})")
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
