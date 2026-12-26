package com.talkingtess.avatar.speech

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.talkingtess.avatar.animation.Emotion
import com.talkingtess.avatar.diagnostics.LatencyTracker
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.lipsync.AudioFormantAnalyzer
import com.talkingtess.avatar.lipsync.LipSyncEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.util.Locale
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class TtsState {
    INITIALIZING,
    READY,
    FAILED,
}

data class VoicePlaybackConfig(
    val engineMode: VoiceEngineMode = VoiceEngineMode.AUTO_NEURAL,
    val packId: String = KokoroVoiceCatalog.COMPACT_INT8.id,
    val voiceId: String = KokoroVoiceCatalog.DEFAULT_VOICE.id,
    val speed: Float = KokoroVoiceCatalog.DEFAULT_SPEED,
)

private sealed class NeuralQueueItem {
    data class Audio(val speech: SynthesizedSpeech, val genId: Long, val cacheHit: Boolean = false) : NeuralQueueItem()
    data class FallbackText(val text: String, val genId: Long, val reason: String) : NeuralQueueItem()
    data class End(val genId: Long) : NeuralQueueItem()
}

/**
 * Bidirectional native Android voice controller (100% independent of any 3D renderer):
 *  - Primary: offline Kokoro 82M neural TTS via sherpa-onnx with a single continuous turn-level
 *    AudioTrack stream, raised-cosine de-click fades, natural prosodic breath pauses, and
 *    frame-accurate cumulative lip sync
 *  - Reflex fast path: direct AudioTrack playback of pre-synthesized .rfx clips (0 ms TTS synth)
 *  - Fallback: multi-engine Android TTS with live speech-rate sync and explicit non-silent warnings
 *  - Hardened `SpeechRecognizer` microphone input with VAD early-endpointing & latency hooks
 */
class TessSpeechController(
    private val context: Context,
    private val lipSync: LipSyncEngine,
    private val onListeningRms: (Float) -> Unit,
    private val onPartialTranscript: (String) -> Unit,
    private val onFinalTranscript: (String) -> Unit,
    private val onListeningStopped: (String?) -> Unit,
    private val onSpeakingStarted: () -> Unit,
    private val onSpeakingFinished: () -> Unit,
    private val onAudioWarning: (String) -> Unit = {},
    private val neuralTts: NeuralTtsEngine? = null,
    private val voiceConfigProvider: () -> VoicePlaybackConfig = { VoicePlaybackConfig() },
    private val latencyTracker: LatencyTracker? = null,
    private val emotionProvider: () -> Emotion = { Emotion.NEUTRAL },
) {
    companion object {
        private const val TAG = "TessSpeechController"
        private const val GOOGLE_TTS_PKG = "com.google.android.tts"
        private const val SYNTH_WATCHDOG_MS = 1500L
        private const val INIT_QUEUE_TIMEOUT_MS = 3200L
        private const val VAD_POLL_MS = 120L
        private const val COMPLETE_SILENCE_MS = 750L
        private const val POSSIBLY_COMPLETE_SILENCE_MS = 550L
        private const val MIN_SPEECH_MS = 400L
    }

    private val appContext = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = runCatching {
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }.getOrNull()

    private var audioFocusRequest: AudioFocusRequest? = null
    val offlineListening = OfflineListeningModel(appContext)
    private val offlineListener = OfflineStreamingListener(offlineListening)
    private var offlineFailed = false
    private var speechRecognizer: SpeechRecognizer? = null
    private var recognizerRetry: Runnable? = null
    private var recognizerRetryCount = 0
    private var tts: TextToSpeech? = null
    private var ttsState: TtsState = TtsState.INITIALIZING
    private var activeEnginePackage: String? = null
    private val triedEngines = mutableSetOf<String>()
    private var availableEnginePackages: List<String> = emptyList()

    private var mediaPlayer: MediaPlayer? = null
    private var activeTempFile: File? = null
    private var speakingStartMs = 0L
    private var usingMediaPlayer = false
    private var isListening = false
    private var isSpeaking = false
    private var pendingWavCallback: ((File) -> Unit)? = null
    private var pendingUtteranceId: String? = null
    private var pendingFallbackText: String? = null
    private var queuedUtterance: Pair<String, ByteArray?>? = null
    private val sentenceQueue = ArrayDeque<String>()
    private var streamOpen = false
    private var streamCallbackFiredStart = false
    private var synthWatchdog: Runnable? = null
    private var initQueueTimeout: Runnable? = null
    private var silentEndRunnable: Runnable? = null

    // VAD early end-of-speech state
    private val vadTracker = VadEndpointTracker()
    private var vadCheckRunnable: Runnable? = null
    private val activeTurnId = AtomicLong(0L)
    @Volatile
    private var playbackLatencyReportedForGen: Long = -1L

    // Producer-consumer neural TTS (Kokoro 82M) + continuous AudioTrack stream state
    private val neuralScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val speechGenId = AtomicLong(0L)
    private val neuralPlaybackActive = AtomicBoolean(false)
    private val neuralSynthQueue = LinkedBlockingQueue<Triple<String, Long, VoicePlaybackConfig>>()
    private val neuralPlayQueue = LinkedBlockingQueue<NeuralQueueItem>()
    private val neuralEndSentinelText = "__TESS_STREAM_END__"
    private var neuralProducerJob: Job? = null
    private val audioTrackLock = Any()
    private val lipSyncTimeline = ContinuousLipSyncTimeline()
    @Volatile
    private var activeAudioTrack: AudioTrack? = null
    @Volatile
    private var activeNeuralSampleRate: Int = 24_000
    @Volatile
    private var activeNeuralStartMs: Long = 0L
    @Volatile
    private var activeNeuralFramesWritten: Long = 0L
    @Volatile
    private var activeNeuralUsingTrack: Boolean = false
    @Volatile
    private var activeNeuralTrackGenId: Long = -1L
    @Volatile
    private var lastPreparedSegmentText: String = ""
    @Volatile
    private var playbackThread: Thread? = null
    @Volatile
    private var released = false

    private val _activeVoiceState = MutableStateFlow(ActiveVoicePlaybackState())
    val activeVoiceState: StateFlow<ActiveVoicePlaybackState> = _activeVoiceState.asStateFlow()

    init {
        safeInitTts(null)
    }

    fun isSpeakingNow(): Boolean = isSpeaking || neuralPlaybackActive.get() || activeNeuralUsingTrack

    fun refreshVoiceState() {
        val cfg = voiceConfigProvider()
        val bestPackId = neuralTts?.findBestReadyPackId(cfg.packId)
        val voice = KokoroVoiceCatalog.findVoiceById(cfg.voiceId)
        if (cfg.engineMode == VoiceEngineMode.ANDROID_TTS) {
            _activeVoiceState.value = ActiveVoicePlaybackState(
                engineLabel = "Android System TTS",
                packId = null,
                voiceId = "android-system",
                voiceName = activeEnginePackage ?: "System Default",
                speakerSid = -1,
                appliedSpeed = cfg.speed,
                onnxProvider = "android",
                isNeuralActive = false,
                isFallbackToAndroid = false,
                fallbackWarning = null,
            )
        } else if (bestPackId != null) {
            val pack = KokoroVoiceCatalog.findPackById(bestPackId)
            val ns = neuralTts?.stats?.value
            _activeVoiceState.value = ActiveVoicePlaybackState(
                engineLabel = pack.displayName,
                packId = pack.id,
                voiceId = voice.id,
                voiceName = voice.displayName,
                speakerSid = voice.sid,
                appliedSpeed = cfg.speed,
                onnxProvider = ns?.onnxProvider ?: "cpu",
                isNeuralActive = true,
                isFallbackToAndroid = false,
                fallbackWarning = null,
            )
        } else {
            val warn = "No Kokoro voice pack installed — using Android System TTS fallback. Tap Voice to download Studio FP32."
            _activeVoiceState.value = ActiveVoicePlaybackState(
                engineLabel = "Android System TTS (Fallback)",
                packId = null,
                voiceId = "android-system",
                voiceName = activeEnginePackage ?: "System Default",
                speakerSid = -1,
                appliedSpeed = cfg.speed,
                onnxProvider = "android",
                isNeuralActive = false,
                isFallbackToAndroid = true,
                fallbackWarning = warn,
            )
        }
    }

    fun getTtsStatusSummary(): String {
        val cfg = voiceConfigProvider()
        val bestPackId = neuralTts?.findBestReadyPackId(cfg.packId)
        return when {
            cfg.engineMode == VoiceEngineMode.ANDROID_TTS ->
                "Android TTS · ${androidTtsSummary()}"
            bestPackId != null -> {
                val pack = KokoroVoiceCatalog.findPackById(bestPackId)
                val voice = KokoroVoiceCatalog.findVoiceById(cfg.voiceId)
                val tier = if (pack.tier == KokoroModelTier.STUDIO_FP32) "FP32" else "INT8"
                "Kokoro $tier · ${voice.displayName} (${String.format(Locale.US, "%.2fx", cfg.speed)})"
            }
            else ->
                "Android TTS fallback · ${androidTtsSummary()}"
        }
    }

    private fun androidTtsSummary(): String = when (ttsState) {
        TtsState.INITIALIZING -> "Initializing (${activeEnginePackage ?: "default"})…"
        TtsState.READY -> "Ready (${activeEnginePackage ?: "default"})"
        TtsState.FAILED -> "Unavailable (silent visual lip-sync fallback)"
    }

    private fun safeInitTts(preferredPackage: String?) {
        try {
            initTts(preferredPackage)
        } catch (e: RuntimeException) {
            handleEngineInitFailure(preferredPackage, e.message ?: "runtime error")
        } catch (e: LinkageError) {
            handleEngineInitFailure(preferredPackage, e.message ?: "linkage error")
        }
    }

    private fun initTts(preferredPackage: String?) {
        ttsState = TtsState.INITIALIZING
        val engineKey = preferredPackage ?: "__default__"
        triedEngines.add(engineKey)
        activeEnginePackage = preferredPackage
        TessDiagnostics.record("TTS", "Initializing engine=${preferredPackage ?: "system-default"}")

        val listener = TextToSpeech.OnInitListener { status ->
            mainHandler.post {
                onTtsInitResult(preferredPackage, status)
            }
        }
        tts = if (preferredPackage.isNullOrBlank()) {
            TextToSpeech(appContext, listener)
        } else {
            TextToSpeech(appContext, listener, preferredPackage)
        }
    }

    private fun onTtsInitResult(requestedPkg: String?, status: Int) {
        val engine = tts ?: return
        runCatching {
            val pkgs = engine.engines.mapNotNull { it.name?.takeIf(String::isNotBlank) }
            if (pkgs.isNotEmpty()) availableEnginePackages = pkgs
        }
        val actualPkg = runCatching { engine.defaultEngine }.getOrNull()
        val label = requestedPkg ?: actualPkg ?: "system-default"
        if (!actualPkg.isNullOrBlank() && requestedPkg == null) {
            triedEngines.add(actualPkg)
            activeEnginePackage = actualPkg
        }

        if (status != TextToSpeech.SUCCESS) {
            handleEngineInitFailure(requestedPkg, "status=$status ($label)")
            return
        }

        try {
            val chosenLocale = selectSupportedLocale(engine)
            if (chosenLocale == null) {
                handleEngineInitFailure(requestedPkg, "no installed English/default locale data on $label")
                return
            }
            engine.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            val chosenVoice = selectInstalledNaturalFemaleVoice(engine, chosenLocale)
            engine.setPitch(1.03f)
            engine.setSpeechRate(0.98f)
            engine.setOnUtteranceProgressListener(buildUtteranceListener())
            ttsState = TtsState.READY
            cancelInitTimeout()
            TessDiagnostics.record(
                "TTS",
                "READY engine=${activeEnginePackage ?: actualPkg ?: "default"} locale=$chosenLocale voice=${chosenVoice ?: "engine-default"}"
            )
            flushQueuedUtterance()
        } catch (e: RuntimeException) {
            handleEngineInitFailure(requestedPkg, e.message ?: "setup error")
        } catch (e: LinkageError) {
            handleEngineInitFailure(requestedPkg, e.message ?: "linkage error")
        }
    }

    private fun selectSupportedLocale(engine: TextToSpeech): Locale? {
        for (candidate in listOf(Locale.US, Locale.ENGLISH, Locale.getDefault())) {
            val res = runCatching { engine.setLanguage(candidate) }.getOrDefault(TextToSpeech.LANG_NOT_SUPPORTED)
            if (res >= TextToSpeech.LANG_AVAILABLE) return candidate
        }
        return null
    }

    private fun selectInstalledNaturalFemaleVoice(engine: TextToSpeech, targetLocale: Locale): String? {
        return runCatching {
            val voices = engine.voices ?: return null
            val installed = voices.filter { v ->
                val missing = v.features?.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) == true
                !missing && !v.isNetworkConnectionRequired && v.locale.language == targetLocale.language
            }
            if (installed.isEmpty()) return null
            val preferred = installed.firstOrNull { v ->
                val n = v.name.lowercase(Locale.US)
                n.contains("en-us") && (n.contains("sfg") || n.contains("iob") || n.contains("tpf") || n.contains("female") || n.contains("x-sfg") || n.contains("x-tpc"))
            } ?: installed.firstOrNull { v ->
                v.locale == Locale.US && v.quality >= android.speech.tts.Voice.QUALITY_HIGH
            } ?: installed.firstOrNull { it.locale == Locale.US }
                ?: installed.firstOrNull()
            if (preferred != null && engine.setVoice(preferred) == TextToSpeech.SUCCESS) {
                preferred.name
            } else {
                null
            }
        }.getOrNull()
    }

    private fun handleEngineInitFailure(failedPkg: String?, reason: String) {
        TessDiagnostics.record("TTS-WARN", "Engine ${failedPkg ?: "default"} failed: $reason")
        runCatching { tts?.shutdown() }
        tts = null

        val fallback = nextFallbackEngine()
        if (fallback != null) {
            TessDiagnostics.record("TTS", "Trying fallback engine: $fallback")
            safeInitTts(fallback)
            return
        }

        ttsState = TtsState.FAILED
        cancelInitTimeout()
        onAudioWarning("Android speech engine unavailable. Check Settings → Android voice settings.")
        flushQueuedUtterance()
    }

    private fun nextFallbackEngine(): String? {
        val candidates = buildList {
            if (GOOGLE_TTS_PKG in availableEnginePackages || triedEngines.none { it == GOOGLE_TTS_PKG }) {
                add(GOOGLE_TTS_PKG)
            }
            addAll(availableEnginePackages)
        }.distinct()
        return candidates.firstOrNull { it !in triedEngines }
    }

    private fun buildUtteranceListener(): UtteranceProgressListener = object : UtteranceProgressListener() {
        override fun onStart(utteranceId: String?) {
            if (utteranceId == pendingUtteranceId && pendingWavCallback == null) {
                mainHandler.post {
                    if (utteranceId != pendingUtteranceId) return@post
                    isSpeaking = true
                    speakingStartMs = System.currentTimeMillis()
                    usingMediaPlayer = false
                    val tid = activeTurnId.get()
                    if (tid > 0L) {
                        latencyTracker?.markFirstAudioReady(tid, cacheHit = false)
                        latencyTracker?.markAudioPlaybackStarted(tid)
                    }
                    TessDiagnostics.record("TTS", "Direct utterance started id=${utteranceId?.take(6)}")
                    onSpeakingStarted()
                }
            }
        }

        override fun onDone(utteranceId: String?) {
            mainHandler.post {
                if (utteranceId != pendingUtteranceId) return@post
                val cb = pendingWavCallback
                val f = activeTempFile
                if (cb != null && f != null) {
                    cancelSynthWatchdog()
                    pendingWavCallback = null
                    cb(f)
                } else {
                    finishSpeaking()
                }
            }
        }

        @Deprecated("Deprecated in Java")
        override fun onError(utteranceId: String?) {
            handleUtteranceError(utteranceId, -1)
        }

        override fun onError(utteranceId: String?, errorCode: Int) {
            handleUtteranceError(utteranceId, errorCode)
        }

        private fun handleUtteranceError(utteranceId: String?, errorCode: Int) {
            mainHandler.post {
                if (utteranceId != pendingUtteranceId) return@post
                cancelSynthWatchdog()
                val fallbackText = pendingFallbackText
                if (pendingWavCallback != null && !fallbackText.isNullOrBlank()) {
                    TessDiagnostics.record("TTS-WARN", "WAV synthesis error=$errorCode; falling back to direct TTS")
                    pendingWavCallback = null
                    pendingFallbackText = null
                    speakDirectTts(fallbackText)
                } else {
                    TessDiagnostics.record("TTS-WARN", "Direct TTS error=$errorCode")
                    finishSpeaking()
                }
            }
        }
    }

    private fun flushQueuedUtterance() {
        val pending = queuedUtterance ?: return
        queuedUtterance = null
        if (streamOpen || sentenceQueue.isNotEmpty()) {
            playSingleQueuedSentence(pending.first)
        } else {
            speak(pending.first, pending.second)
        }
    }

    private fun checkMediaVolumeAndRequestFocus() {
        val am = audioManager ?: return
        runCatching {
            val vol = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            TessDiagnostics.record("AUDIO", "STREAM_MUSIC volume=$vol/$maxVol")
            if (vol == 0) {
                onAudioWarning("Device media volume is muted — turn up media volume to hear Tess.")
            }
            val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                .build()
                .also { audioFocusRequest = it }
            am.requestAudioFocus(req)
        }.onFailure {
            TessDiagnostics.record("AUDIO-WARN", "AudioFocus check failed: ${it.message}")
        }
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        val req = audioFocusRequest ?: return
        runCatching { am.abandonAudioFocusRequest(req) }
    }

    fun setOfflineListeningEnabled(enabled: Boolean) {
        offlineFailed = false
        offlineListening.setEnabled(enabled)
    }

    fun startListening(localOnly: Boolean = false) {
        val action = Runnable {
            if (released) return@Runnable
            recognizerRetry?.let { mainHandler.removeCallbacks(it) }
            recognizerRetry = null
            offlineListener.stop()
            if (offlineListening.state.value.enabled && !offlineFailed) {
                stopSpeakingNow()
                destroyRecognizer()
                cancelVadPolling()
                vadTracker.reset()
                latencyTracker?.resetPendingSpeech()
                offlineListener.start(
                    continuousIdle = localOnly,
                    onReady = {
                        isListening = true
                        TessDiagnostics.record("MIC-OFFLINE", "Zipformer ready (16kHz, CPU)")
                    },
                    onRms = { norm ->
                        val now = System.nanoTime() / 1_000_000L
                        if (vadTracker.onRms(norm, now)) latencyTracker?.onVoiceActivityRms(now)
                        onListeningRms(norm)
                    },
                    onPartial = { partial ->
                        vadTracker.onPartial(partial, System.nanoTime() / 1_000_000L)
                        onPartialTranscript(partial)
                    },
                    onFinal = { transcript ->
                        isListening = false
                        onListeningRms(0f)
                        latencyTracker?.onSpeechEndDetected(System.nanoTime() / 1_000_000L)
                        TessDiagnostics.record("MIC-OFFLINE", "Endpoint len=${transcript.length}")
                        if (transcript.isBlank()) onListeningStopped(null)
                        else onFinalTranscript(transcript)
                    },
                    onError = { reason ->
                        isListening = false
                        onListeningRms(0f)
                        offlineFailed = true
                        TessDiagnostics.record("MIC-OFFLINE", "Fallback: $reason")
                        onAudioWarning("Offline listener failed; using Android on-device recognition. Toggle the listener off/on to retry.")
                        // Never silently switch opted-in offline capture to a network recognizer.
                        startAndroidSafely(true)
                    },
                )
            } else {
                val requireLocal = localOnly || offlineListening.state.value.enabled
                offlineListener.afterStopped { startAndroidSafely(requireLocal) }
            }
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action.run() else mainHandler.post(action)
    }

    private fun startAndroidSafely(localOnly: Boolean) {
        if (released) return
        try {
            startListeningInternal(localOnly)
        } catch (t: Throwable) {
            destroyRecognizer()
            isListening = false
            onListeningRms(0f)
            TessDiagnostics.record("MIC-ERR", "SpeechRecognizer threw: ${t.javaClass.simpleName}: ${t.message}")
            onListeningStopped("Microphone recognition unavailable — you can still type messages.")
        }
    }

    private fun startListeningInternal(localOnly: Boolean) {
        stopSpeakingNow()
        val available = runCatching {
            if (localOnly) Build.VERSION.SDK_INT >= 31 && SpeechRecognizer.isOnDeviceRecognitionAvailable(appContext)
            else SpeechRecognizer.isRecognitionAvailable(appContext)
        }.getOrDefault(false)
        if (!available) {
            TessDiagnostics.record("MIC-WARN", "isRecognitionAvailable=false")
            onListeningStopped(if (localOnly) "Offline recognition unavailable. Install an offline speech pack or use Talk." else "Speech recognition unavailable.")
            return
        }
        destroyRecognizer()
        vadTracker.reset()
        latencyTracker?.resetPendingSpeech()
        cancelVadPolling()
        val sr = if (localOnly && Build.VERSION.SDK_INT >= 31)
            SpeechRecognizer.createOnDeviceSpeechRecognizer(appContext)
        else SpeechRecognizer.createSpeechRecognizer(appContext)
        speechRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                if (speechRecognizer !== sr) return
                isListening = true
                TessDiagnostics.record("MIC", "Ready for speech (localOnly=$localOnly)")
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) {
                if (speechRecognizer !== sr) return
                val norm = ((rmsdB + 2f) / 11f).coerceIn(0f, 1f)
                val nowMs = System.nanoTime() / 1_000_000L
                if (vadTracker.onRms(norm, nowMs)) {
                    latencyTracker?.onVoiceActivityRms(nowMs)
                }
                onListeningRms(norm)
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                if (speechRecognizer !== sr) return
                cancelVadPolling()
                latencyTracker?.onSpeechEndDetected(System.nanoTime() / 1_000_000L)
                onListeningRms(0f)
            }

            override fun onError(error: Int) {
                if (speechRecognizer !== sr) return
                cancelVadPolling()
                isListening = false
                onListeningRms(0f)
                TessDiagnostics.record("MIC", "onError code=$error")
                destroyRecognizer()
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY || error == SpeechRecognizer.ERROR_SERVER_DISCONNECTED) {
                    if (recognizerRetryCount < 2 && !released) {
                        recognizerRetryCount++
                        val retry = Runnable {
                            recognizerRetry = null
                            if (!released) startAndroidSafely(localOnly)
                        }
                        recognizerRetry = retry
                        mainHandler.postDelayed(retry, 900L * recognizerRetryCount)
                        TessDiagnostics.record("MIC-RECOVERY", "Retry $recognizerRetryCount/2, localOnly=$localOnly")
                        return
                    }
                }
                val msg = when (error) {
                    SpeechRecognizer.ERROR_NO_MATCH,
                    SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
                    SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
                    SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "Microphone was busy — please tap again"
                    SpeechRecognizer.ERROR_AUDIO -> "Audio recording error — check microphone access"
                    SpeechRecognizer.ERROR_NETWORK,
                    SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "Speech recognition needs network or an offline pack"
                    else -> "Microphone listening paused ($error)"
                }
                onListeningStopped(msg)
            }

            override fun onResults(results: Bundle?) {
                if (speechRecognizer !== sr) return
                cancelVadPolling()
                isListening = false
                onListeningRms(0f)
                recognizerRetryCount = 0
                val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                val text = matches?.firstOrNull()?.trim().orEmpty()
                TessDiagnostics.record("MIC", "Results len=${text.length}")
                if (text.isNotEmpty()) {
                    onFinalTranscript(text)
                } else {
                    onListeningStopped(null)
                }
            }

            override fun onPartialResults(partialResults: Bundle?) {
                if (speechRecognizer !== sr) return
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) {
                    val nowMs = System.nanoTime() / 1_000_000L
                    vadTracker.onPartial(partial, nowMs)
                    scheduleVadPolling(sr)
                    onPartialTranscript(partial)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            // Enable partial results even in localOnly robot mode for faster VAD end-of-speech detection.
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_COMPLETE_SILENCE_LENGTH_MILLIS, COMPLETE_SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_POSSIBLY_COMPLETE_SILENCE_LENGTH_MILLIS, POSSIBLY_COMPLETE_SILENCE_MS)
            putExtra(RecognizerIntent.EXTRA_SPEECH_INPUT_MINIMUM_LENGTH_MILLIS, MIN_SPEECH_MS)
            if (localOnly) putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        sr.startListening(intent)
    }

    private fun scheduleVadPolling(sr: SpeechRecognizer) {
        if (vadCheckRunnable != null) return
        val r = object : Runnable {
            override fun run() {
                if (speechRecognizer !== sr || !isListening) {
                    vadCheckRunnable = null
                    return
                }
                val nowMs = System.nanoTime() / 1_000_000L
                if (vadTracker.shouldTriggerEarlyEndpoint(nowMs)) {
                    vadCheckRunnable = null
                    latencyTracker?.onSpeechEndDetected(nowMs)
                    TessDiagnostics.record("VAD", "Early end-of-speech triggered")
                    runCatching { sr.stopListening() }
                    return
                }
                mainHandler.postDelayed(this, VAD_POLL_MS)
            }
        }
        vadCheckRunnable = r
        mainHandler.postDelayed(r, VAD_POLL_MS)
    }

    private fun cancelVadPolling() {
        vadCheckRunnable?.let { mainHandler.removeCallbacks(it) }
        vadCheckRunnable = null
    }

    fun stopListening() {
        val action = Runnable {
            recognizerRetry?.let { mainHandler.removeCallbacks(it) }
            recognizerRetry = null
            recognizerRetryCount = 0
            offlineListener.stop()
            cancelVadPolling()
            isListening = false
            onListeningRms(0f)
            destroyRecognizer()
        }
        if (Looper.myLooper() == Looper.getMainLooper()) action.run() else mainHandler.post(action)
    }

    /**
     * Speaks [text] with synchronized viseme + PCM formant lip sync.
     * Works independently of the 3D renderer:
     *  - plays [preRenderedWav] directly if supplied;
     *  - otherwise synthesizes local Android TTS to WAV with a 1500 ms watchdog and audible PCM check;
     *  - falls back seamlessly to direct `TextToSpeech.speak()` on `STREAM_MUSIC`.
     */
    fun speak(text: String, preRenderedWav: ByteArray? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        val requestedGeneration = speechGenId.get()
        mainHandler.post {
            if (speechGenId.get() != requestedGeneration) return@post
            stopSpeakingNow()
            checkMediaVolumeAndRequestFocus()

            if (preRenderedWav != null && preRenderedWav.size > 44) {
                playWavBytes(clean, preRenderedWav)
                return@post
            }

            val cfg = voiceConfigProvider()
            if (shouldUseNeural(cfg)) {
                val genId = speechGenId.incrementAndGet()
                neuralPlaybackActive.set(true)
                streamOpen = false
                streamCallbackFiredStart = false
                ensureNeuralWorkersRunning()
                neuralSynthQueue.offer(Triple(clean, genId, cfg))
                neuralSynthQueue.offer(Triple(neuralEndSentinelText, genId, cfg))
                return@post
            }

            speakViaAndroidTts(clean)
        }
    }

    /** Previews a specific Kokoro voice pack, preset, and speed from Settings / Voice Manager. */
    fun previewVoice(
        packId: String,
        voiceId: String,
        speed: Float,
        phrase: String = KokoroVoiceCatalog.PREVIEW_PHRASE,
    ) {
        mainHandler.post {
            stopSpeakingNow()
            checkMediaVolumeAndRequestFocus()
            val bestPackId = neuralTts?.findBestReadyPackId(packId)
            val safeSpeed = KokoroVoiceCatalog.clampSpeed(speed)
            val cfg = VoicePlaybackConfig(
                engineMode = VoiceEngineMode.KOKORO_NEURAL,
                packId = bestPackId ?: packId,
                voiceId = voiceId,
                speed = safeSpeed,
            )
            if (bestPackId != null) {
                val genId = speechGenId.incrementAndGet()
                neuralPlaybackActive.set(true)
                ensureNeuralWorkersRunning()
                neuralSynthQueue.offer(Triple(phrase, genId, cfg))
                neuralSynthQueue.offer(Triple(neuralEndSentinelText, genId, cfg))
            } else {
                val warn = "Selected Kokoro voice pack is not downloaded — previewing with Android System TTS fallback."
                reportAndroidFallback(safeSpeed, warn)
                speakViaAndroidTts(phrase, safeSpeed)
            }
        }
    }

    private fun shouldUseNeural(cfg: VoicePlaybackConfig): Boolean {
        val engine = neuralTts ?: return false
        if (cfg.engineMode == VoiceEngineMode.ANDROID_TTS) return false
        return engine.findBestReadyPackId(cfg.packId) != null
    }

    private fun reportAndroidFallback(speed: Float, reason: String) {
        TessDiagnostics.record("TTS-FALLBACK", reason)
        _activeVoiceState.value = ActiveVoicePlaybackState(
            engineLabel = "Android System TTS (Fallback)",
            packId = null,
            voiceId = "android-system",
            voiceName = activeEnginePackage ?: "System Default",
            speakerSid = -1,
            appliedSpeed = speed,
            onnxProvider = "android",
            isNeuralActive = false,
            isFallbackToAndroid = true,
            fallbackWarning = reason,
        )
        onAudioWarning(reason)
    }

    private fun applyAndroidTtsRate(engine: TextToSpeech, speed: Float) {
        val rate = speed.coerceIn(0.5f, 2.0f)
        runCatching { engine.setSpeechRate(rate) }
    }

    private fun speakViaAndroidTts(clean: String, requestedSpeed: Float? = null) {
        val cfg = voiceConfigProvider()
        val effectiveSpeed = KokoroVoiceCatalog.clampSpeed(requestedSpeed ?: cfg.speed)
        if (cfg.engineMode != VoiceEngineMode.ANDROID_TTS && !_activeVoiceState.value.isFallbackToAndroid) {
            reportAndroidFallback(
                effectiveSpeed,
                "Kokoro neural voice unavailable — using Android System TTS fallback.",
            )
        } else if (cfg.engineMode == VoiceEngineMode.ANDROID_TTS) {
            _activeVoiceState.value = ActiveVoicePlaybackState(
                engineLabel = "Android System TTS",
                packId = null,
                voiceId = "android-system",
                voiceName = activeEnginePackage ?: "System Default",
                speakerSid = -1,
                appliedSpeed = effectiveSpeed,
                onnxProvider = "android",
                isNeuralActive = false,
                isFallbackToAndroid = false,
                fallbackWarning = null,
            )
        }

        if (ttsState == TtsState.INITIALIZING) {
            TessDiagnostics.record("TTS", "Queuing utterance until TTS ready (len=${clean.length})")
            queuedUtterance = clean to null
            scheduleInitTimeout(clean)
            return
        }

        val engine = tts
        if (ttsState == TtsState.FAILED || engine == null) {
            val fallback = nextFallbackEngine()
            if (fallback != null) {
                queuedUtterance = clean to null
                safeInitTts(fallback)
                scheduleInitTimeout(clean)
                return
            }
            startSilentLipSyncFallback(clean)
            return
        }

        applyAndroidTtsRate(engine, effectiveSpeed)
        synthesizeThenPlayOrDirect(engine, clean)
    }

    /** Plays a pre-synthesized Reflex `.rfx` clip directly on AudioTrack, bypassing TTS synthesis. */
    fun playSynthesizedDirect(speech: SynthesizedSpeech, turnId: Long = 0L) {
        val requestedGen = speechGenId.get()
        mainHandler.post {
            if (speechGenId.get() != requestedGen) return@post
            stopSpeakingNow()
            activeTurnId.set(turnId)
            checkMediaVolumeAndRequestFocus()
            val genId = speechGenId.incrementAndGet()
            playbackLatencyReportedForGen = -1L
            neuralPlaybackActive.set(true)
            streamOpen = false
            streamCallbackFiredStart = false
            ensureNeuralWorkersRunning()
            if (turnId > 0L) {
                latencyTracker?.markFirstSentenceEnqueued(turnId)
                latencyTracker?.markFirstAudioReady(turnId, cacheHit = true)
            }
            neuralPlayQueue.offer(NeuralQueueItem.Audio(speech, genId, cacheHit = true))
            neuralPlayQueue.offer(NeuralQueueItem.End(genId))
        }
    }

    /** Enqueues a pre-synthesized clip (e.g., Deep Thinking filler) into an active streaming turn. */
    fun enqueuePreSynthesizedSpeech(speech: SynthesizedSpeech, turnId: Long = 0L) {
        mainHandler.post {
            if (turnId > 0L) activeTurnId.set(turnId)
            if (!streamOpen) {
                streamOpen = true
                streamCallbackFiredStart = false
                checkMediaVolumeAndRequestFocus()
            }
            neuralPlaybackActive.set(true)
            ensureNeuralWorkersRunning()
            val genId = speechGenId.get()
            if (turnId > 0L) {
                latencyTracker?.markFirstSentenceEnqueued(turnId)
                latencyTracker?.markFirstAudioReady(turnId, cacheHit = true)
            }
            neuralPlayQueue.offer(NeuralQueueItem.Audio(speech, genId, cacheHit = true))
        }
    }

    /**
     * Begins a streamed multi-sentence reply. Interrupts any previous speech and keeps
     * SPEAKING continuous until [endStreamSpeech] is called AND the queue drains.
     */
    fun beginStreamSpeech(turnId: Long = 0L) {
        mainHandler.post {
            stopSpeakingNow()
            activeTurnId.set(turnId)
            playbackLatencyReportedForGen = -1L
            streamOpen = true
            streamCallbackFiredStart = false
            checkMediaVolumeAndRequestFocus()
            val cfg = voiceConfigProvider()
            if (shouldUseNeural(cfg)) {
                neuralPlaybackActive.set(true)
                ensureNeuralWorkersRunning()
            } else {
                neuralPlaybackActive.set(false)
            }
        }
    }

    /**
     * Enqueues a completed spoken sentence. Starts speaking/synthesizing immediately if idle;
     * otherwise appends to the queue so sentence N+1 synthesizes while sentence N plays.
     */
    fun enqueueSpeechSentence(sentence: String) {
        val clean = sentence.trim()
        if (clean.isEmpty()) return
        mainHandler.post {
            val tid = activeTurnId.get()
            if (tid > 0L) latencyTracker?.markFirstSentenceEnqueued(tid)
            if (!streamOpen) {
                streamOpen = true
                streamCallbackFiredStart = false
                checkMediaVolumeAndRequestFocus()
                val cfg = voiceConfigProvider()
                neuralPlaybackActive.set(shouldUseNeural(cfg))
                if (neuralPlaybackActive.get()) {
                    ensureNeuralWorkersRunning()
                }
            }
            if (neuralPlaybackActive.get()) {
                val genId = speechGenId.get()
                neuralSynthQueue.offer(Triple(clean, genId, voiceConfigProvider()))
                return@post
            }
            if (isSpeaking || pendingUtteranceId != null || pendingWavCallback != null || queuedUtterance != null) {
                sentenceQueue.addLast(clean)
                return@post
            }
            playSingleQueuedSentence(clean)
        }
    }

    /** Marks the end of a streamed reply so onSpeakingFinished fires once the final sentence finishes. */
    fun endStreamSpeech() {
        mainHandler.post {
            streamOpen = false
            if (neuralPlaybackActive.get()) {
                val genId = speechGenId.get()
                neuralSynthQueue.offer(Triple(neuralEndSentinelText, genId, voiceConfigProvider()))
                return@post
            }
            if (!isSpeaking && pendingUtteranceId == null && pendingWavCallback == null && queuedUtterance == null && sentenceQueue.isEmpty()) {
                streamCallbackFiredStart = false
                abandonAudioFocus()
                onSpeakingFinished()
            }
        }
    }

    private fun ensureNeuralWorkersRunning() {
        if (released) return
        if (neuralProducerJob?.isActive != true) {
            neuralProducerJob = neuralScope.launch {
                while (!released) {
                    val item = try {
                        neuralSynthQueue.poll(500, TimeUnit.MILLISECONDS)
                    } catch (_: InterruptedException) {
                        break
                    } ?: continue

                    val (text, genId, cfg) = item
                    if (genId != speechGenId.get()) continue
                    if (text == neuralEndSentinelText) {
                        neuralPlayQueue.offer(NeuralQueueItem.End(genId))
                        continue
                    }

                    val engine = neuralTts
                    val bestPackId = engine?.findBestReadyPackId(cfg.packId)
                    if (engine == null || bestPackId == null) {
                        val reason = "No Kokoro voice pack installed on device — using Android System TTS fallback."
                        neuralPlayQueue.offer(NeuralQueueItem.FallbackText(text, genId, reason))
                        continue
                    }

                    val emotion = emotionProvider()
                    val pacedSpeed = ContinuousPcmPacing.effectiveSpeedForEmotion(cfg.speed, emotion)
                    var synthErr: String? = null
                    val synthesized = try {
                        engine.synthesizeSentence(bestPackId, cfg.voiceId, pacedSpeed, text)
                    } catch (_: CancellationException) {
                        null
                    } catch (t: Throwable) {
                        synthErr = t.message ?: t.javaClass.simpleName
                        TessDiagnostics.record("KOKORO-WARN", "Falling back to Android TTS: $synthErr")
                        null
                    }
                    if (genId != speechGenId.get()) continue
                    if (synthesized != null) {
                        val tid = activeTurnId.get()
                        if (tid > 0L) latencyTracker?.markFirstAudioReady(tid, cacheHit = false)
                        val pack = KokoroVoiceCatalog.findPackById(synthesized.packId ?: bestPackId)
                        val voice = KokoroVoiceCatalog.findVoiceById(synthesized.voiceId ?: cfg.voiceId)
                        _activeVoiceState.value = ActiveVoicePlaybackState(
                            engineLabel = pack.displayName,
                            packId = pack.id,
                            voiceId = voice.id,
                            voiceName = voice.displayName,
                            speakerSid = if (synthesized.speakerSid >= 0) synthesized.speakerSid else voice.sid,
                            appliedSpeed = synthesized.appliedSpeed,
                            onnxProvider = engine.stats.value.onnxProvider,
                            isNeuralActive = true,
                            isFallbackToAndroid = false,
                            fallbackWarning = null,
                        )
                        neuralPlayQueue.offer(NeuralQueueItem.Audio(synthesized, genId, cacheHit = false))
                    } else {
                        val errDetail = synthErr ?: engine.stats.value.lastError ?: "empty neural audio"
                        neuralPlayQueue.offer(
                            NeuralQueueItem.FallbackText(
                                text = text,
                                genId = genId,
                                reason = "Kokoro synthesis failed ($errDetail) — fell back to Android System TTS.",
                            )
                        )
                    }
                }
            }
        }

        if (playbackThread?.isAlive != true) {
            playbackThread = Thread({ runNeuralPlaybackLoop() }, "tess-audio-play").apply {
                isDaemon = true
                priority = Thread.NORM_PRIORITY + 1
                start()
            }
        }
    }

    private fun runNeuralPlaybackLoop() {
        while (!released) {
            val item = try {
                neuralPlayQueue.poll(500, TimeUnit.MILLISECONDS)
            } catch (_: InterruptedException) {
                break
            } ?: continue

            when (item) {
                is NeuralQueueItem.End -> {
                    if (item.genId == speechGenId.get()) {
                        waitForContinuousTailDrain(item.genId)
                        pauseAndResetContinuousTrack(item.genId)
                        mainHandler.post {
                            if (item.genId != speechGenId.get()) return@post
                            neuralPlaybackActive.set(false)
                            activeNeuralUsingTrack = false
                            isSpeaking = false
                            lastPreparedSegmentText = ""
                            lipSync.stop()
                            abandonAudioFocus()
                            if (!streamOpen) {
                                streamCallbackFiredStart = false
                                onSpeakingFinished()
                            }
                        }
                    }
                }
                is NeuralQueueItem.FallbackText -> {
                    if (item.genId == speechGenId.get()) {
                        pauseAndResetContinuousTrack(item.genId)
                        val done = java.util.concurrent.CountDownLatch(1)
                        mainHandler.post {
                            if (item.genId != speechGenId.get()) {
                                done.countDown()
                                return@post
                            }
                            reportAndroidFallback(voiceConfigProvider().speed, item.reason)
                            speakViaAndroidTts(item.text)
                            done.countDown()
                        }
                        done.await(2, TimeUnit.SECONDS)
                    }
                }
                is NeuralQueueItem.Audio -> {
                    if (item.genId != speechGenId.get()) continue
                    writeNeuralSegmentContinuous(item.speech, item.genId)
                }
            }
        }
        releaseActiveAudioTrack()
    }

    private fun ensureContinuousAudioTrack(sampleRate: Int, genId: Long): AudioTrack? {
        synchronized(audioTrackLock) {
            val existing = activeAudioTrack
            if (existing != null && activeNeuralSampleRate == sampleRate) {
                if (activeNeuralTrackGenId != genId) {
                    runCatching {
                        existing.pause()
                        existing.flush()
                    }
                    activeNeuralFramesWritten = 0L
                    activeNeuralTrackGenId = genId
                    activeNeuralStartMs = System.currentTimeMillis()
                    lastPreparedSegmentText = ""
                    lipSyncTimeline.clear()
                }
                return existing
            }
            if (existing != null) {
                activeAudioTrack = null
                activeNeuralUsingTrack = false
                runCatching {
                    existing.pause()
                    existing.flush()
                    existing.stop()
                }
                runCatching { existing.release() }
            }

            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(sampleRate / 10 * 2)

            val track = try {
                AudioTrack.Builder()
                    .setAudioAttributes(
                        AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_MEDIA)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                            .build()
                    )
                    .setAudioFormat(
                        AudioFormat.Builder()
                            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                            .setSampleRate(sampleRate)
                            .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                            .build()
                    )
                    .setBufferSizeInBytes(maxOf(minBuf * 2, sampleRate / 2 * 2))
                    .setTransferMode(AudioTrack.MODE_STREAM)
                    .build()
            } catch (t: Throwable) {
                TessDiagnostics.record("AUDIO-ERR", "AudioTrack init failed: ${t.message}")
                return null
            }

            activeAudioTrack = track
            activeNeuralSampleRate = sampleRate
            activeNeuralFramesWritten = 0L
            activeNeuralTrackGenId = genId
            activeNeuralStartMs = System.currentTimeMillis()
            lastPreparedSegmentText = ""
            lipSyncTimeline.clear()
            return track
        }
    }

    private fun writeNeuralSegmentContinuous(speech: SynthesizedSpeech, genId: Long) {
        val sr = speech.sampleRate.coerceIn(8000, 48000)
        val track = ensureContinuousAudioTrack(sr, genId)
        if (track == null) {
            mainHandler.post {
                if (genId == speechGenId.get()) speakViaAndroidTts(speech.text)
            }
            return
        }
        if (genId != speechGenId.get()) return

        // Smooth clause boundaries with 4 ms raised-cosine de-click fade + prosodic breath silence.
        val smoothedPcm = ContinuousPcmPacing.applyDeclickFade(speech.pcm16, sr, fadeMs = 4f)
        val pauseMs = ContinuousPcmPacing.prosodicPauseMs(speech.text, emotionProvider())
        val pauseSamples = ContinuousPcmPacing.pauseFrames(sr, pauseMs)
        val startFrame = activeNeuralFramesWritten

        lipSyncTimeline.append(
            startFrame = startFrame,
            speechFrames = smoothedPcm.size,
            pauseFrames = pauseSamples,
            text = speech.text,
            frames = speech.envelopeFrames,
            durationSec = speech.durationSec,
        )

        activeNeuralUsingTrack = true

        val isFirstSegment = (startFrame == 0L)
        if (isFirstSegment) {
            mainHandler.post {
                if (genId != speechGenId.get()) return@post
                lastPreparedSegmentText = speech.text
                lipSync.prepareUtteranceFromAudio(speech.text, speech.envelopeFrames, speech.durationSec)
                isSpeaking = true
                speakingStartMs = System.currentTimeMillis()
                if (!streamCallbackFiredStart) {
                    streamCallbackFiredStart = true
                    onSpeakingStarted()
                }
            }
        }

        try {
            if (track.playState != AudioTrack.PLAYSTATE_PLAYING) {
                track.play()
                val tid = activeTurnId.get()
                if (tid > 0L && playbackLatencyReportedForGen != genId) {
                    playbackLatencyReportedForGen = genId
                    latencyTracker?.markAudioPlaybackStarted(tid)
                }
            }
            val chunkSamples = (sr / 40).coerceAtLeast(256) // 25 ms chunks for responsive barge-in
            var offset = 0
            while (offset < smoothedPcm.size && genId == speechGenId.get() && !released) {
                val toWrite = minOf(chunkSamples, smoothedPcm.size - offset)
                val written = track.write(smoothedPcm, offset, toWrite, AudioTrack.WRITE_BLOCKING)
                if (written <= 0) break
                offset += written
                activeNeuralFramesWritten += written
            }
            // Write natural prosodic breath pause directly into the same continuous AudioTrack stream.
            if (pauseSamples > 0 && genId == speechGenId.get() && !released) {
                val silenceBuf = ShortArray(minOf(chunkSamples, pauseSamples))
                var remaining = pauseSamples
                while (remaining > 0 && genId == speechGenId.get() && !released) {
                    val toWrite = minOf(silenceBuf.size, remaining)
                    val written = track.write(silenceBuf, 0, toWrite, AudioTrack.WRITE_BLOCKING)
                    if (written <= 0) break
                    remaining -= written
                    activeNeuralFramesWritten += written
                }
            }
        } catch (_: InterruptedException) {
            // Immediate interrupt
        } catch (t: Throwable) {
            TessDiagnostics.record("AUDIO-WARN", "Continuous AudioTrack write warning: ${t.message}")
            releaseActiveAudioTrack()
        }
    }

    private fun waitForContinuousTailDrain(genId: Long) {
        val track = synchronized(audioTrackLock) { activeAudioTrack } ?: return
        val targetFrames = activeNeuralFramesWritten
        val sr = activeNeuralSampleRate.coerceAtLeast(8000)
        val maxWaitMs = (((targetFrames * 1000L) / sr) + 800L).coerceIn(500L, 60_000L)
        val deadlineMs = System.currentTimeMillis() + maxWaitMs
        while (genId == speechGenId.get() && !released && System.currentTimeMillis() < deadlineMs) {
            val head = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(targetFrames)
            if (head >= targetFrames - 128L) break
            try {
                Thread.sleep(15)
            } catch (_: InterruptedException) {
                break
            }
        }
    }

    private fun pauseAndResetContinuousTrack(genId: Long) {
        synchronized(audioTrackLock) {
            val track = activeAudioTrack ?: return
            if (activeNeuralTrackGenId == genId || genId < 0L) {
                runCatching {
                    track.pause()
                    track.flush()
                }
                activeNeuralFramesWritten = 0L
                activeNeuralTrackGenId = -1L
                activeNeuralUsingTrack = false
                lipSyncTimeline.clear()
            }
        }
    }

    private fun releaseActiveAudioTrack() {
        val track = synchronized(audioTrackLock) {
            val t = activeAudioTrack
            activeAudioTrack = null
            activeNeuralUsingTrack = false
            activeNeuralFramesWritten = 0L
            activeNeuralTrackGenId = -1L
            lastPreparedSegmentText = ""
            lipSyncTimeline.clear()
            t
        } ?: return
        runCatching {
            track.pause()
            track.flush()
            track.stop()
        }
        runCatching { track.release() }
    }

    private fun playSingleQueuedSentence(clean: String) {
        if (ttsState == TtsState.INITIALIZING) {
            queuedUtterance = clean to null
            scheduleInitTimeout(clean)
            return
        }
        val engine = tts
        if (ttsState == TtsState.FAILED || engine == null) {
            val fallback = nextFallbackEngine()
            if (fallback != null) {
                queuedUtterance = clean to null
                safeInitTts(fallback)
                scheduleInitTimeout(clean)
                return
            }
            startSilentLipSyncFallback(clean)
            return
        }
        synthesizeThenPlayOrDirect(engine, clean)
    }

    private fun scheduleInitTimeout(text: String) {
        cancelInitTimeout()
        val r = Runnable {
            initQueueTimeout = null
            if (ttsState != TtsState.READY && queuedUtterance != null) {
                val q = queuedUtterance
                queuedUtterance = null
                TessDiagnostics.record("TTS-WARN", "TTS init timed out; running silent visual lip-sync")
                onAudioWarning("Voice engine is still starting — tap Test Voice in Settings if silent.")
                startSilentLipSyncFallback(q?.first ?: text)
            }
        }
        initQueueTimeout = r
        mainHandler.postDelayed(r, INIT_QUEUE_TIMEOUT_MS)
    }

    private fun cancelInitTimeout() {
        initQueueTimeout?.let { mainHandler.removeCallbacks(it) }
        initQueueTimeout = null
    }

    private fun synthesizeThenPlayOrDirect(engine: TextToSpeech, clean: String) {
        val outFile = runCatching {
            File(appContext.cacheDir, "tess_tts_${System.currentTimeMillis()}.wav")
        }.getOrNull()
        if (outFile == null) {
            speakDirectTts(clean)
            return
        }
        activeTempFile = outFile
        val uid = UUID.randomUUID().toString()
        pendingUtteranceId = uid
        pendingFallbackText = clean
        pendingWavCallback = { wavFile ->
            pendingFallbackText = null
            val bytes = runCatching {
                if (wavFile.isFile && wavFile.length() > 100L) wavFile.readBytes() else null
            }.getOrNull()
            if (bytes != null && AudioFormantAnalyzer.hasAudiblePcm16(bytes)) {
                TessDiagnostics.record("TTS", "Synthesized audible WAV (${bytes.size} bytes)")
                playWavBytes(clean, bytes)
            } else {
                TessDiagnostics.record("TTS-WARN", "Synthesized WAV empty/silent (${bytes?.size ?: 0} bytes); falling back to direct TTS")
                speakDirectTts(clean)
            }
        }

        val watchdog = Runnable {
            synthWatchdog = null
            if (pendingUtteranceId == uid && pendingWavCallback != null) {
                TessDiagnostics.record("TTS-WARN", "WAV synthesis timed out (${SYNTH_WATCHDOG_MS}ms); falling back to direct TTS")
                pendingWavCallback = null
                pendingFallbackText = null
                speakDirectTts(clean)
            }
        }
        synthWatchdog = watchdog
        mainHandler.postDelayed(watchdog, SYNTH_WATCHDOG_MS)

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f)
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
        }
        val result = runCatching {
            engine.synthesizeToFile(clean, params, outFile, uid)
        }.getOrDefault(TextToSpeech.ERROR)
        if (result != TextToSpeech.SUCCESS) {
            cancelSynthWatchdog()
            pendingWavCallback = null
            pendingFallbackText = null
            TessDiagnostics.record("TTS-WARN", "synthesizeToFile rejected ($result); using direct TTS")
            speakDirectTts(clean)
        }
    }

    private fun speakDirectTts(clean: String) {
        val engine = tts
        if (engine == null) {
            startSilentLipSyncFallback(clean)
            return
        }
        applyAndroidTtsRate(engine, voiceConfigProvider().speed)
        val uid = UUID.randomUUID().toString()
        pendingUtteranceId = uid
        pendingWavCallback = null
        pendingFallbackText = null
        lipSync.prepareUtterance(clean)
        // Start lip-sync immediately in case an OEM engine omits onStart(); onStart re-zeroes speakingStartMs.
        isSpeaking = true
        usingMediaPlayer = false
        speakingStartMs = System.currentTimeMillis()
        onSpeakingStarted()

        val params = Bundle().apply {
            putFloat(TextToSpeech.Engine.KEY_PARAM_VOLUME, 1f)
            putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_MUSIC)
        }
        val res = runCatching {
            engine.speak(clean, TextToSpeech.QUEUE_FLUSH, params, uid)
        }.getOrDefault(TextToSpeech.ERROR)
        if (res != TextToSpeech.SUCCESS) {
            TessDiagnostics.record("TTS-ERR", "Direct TTS speak rejected ($res)")
            val fallback = nextFallbackEngine()
            if (fallback != null) {
                queuedUtterance = clean to null
                safeInitTts(fallback)
                scheduleInitTimeout(clean)
            } else {
                startSilentLipSyncFallback(clean)
            }
        } else {
            // Safety cap if an engine drops onDone()
            val maxMs = (clean.length * 110L).coerceIn(3000L, 20000L)
            silentEndRunnable = Runnable {
                silentEndRunnable = null
                if (pendingUtteranceId == uid) {
                    TessDiagnostics.record("TTS-WARN", "Direct TTS completion watchdog fired")
                    finishSpeaking()
                }
            }.also { mainHandler.postDelayed(it, maxMs) }
        }
    }

    private fun startSilentLipSyncFallback(clean: String) {
        TessDiagnostics.record("TTS", "Silent lip-sync visual fallback (len=${clean.length})")
        lipSync.prepareUtterance(clean)
        isSpeaking = true
        usingMediaPlayer = false
        speakingStartMs = System.currentTimeMillis()
        onSpeakingStarted()
        val approxMs = (clean.length * 65L).coerceIn(1200L, 12000L)
        silentEndRunnable = Runnable {
            silentEndRunnable = null
            finishSpeaking()
        }.also { mainHandler.postDelayed(it, approxMs) }
    }

    private fun playWavBytes(text: String, wavBytes: ByteArray) {
        try {
            val file = File(appContext.cacheDir, "tess_play_${System.currentTimeMillis()}.wav")
            file.writeBytes(wavBytes)
            activeTempFile?.delete()
            activeTempFile = file

            lipSync.prepareUtterance(text, wavBytes = wavBytes)

            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    mainHandler.post { finishSpeaking() }
                }
                setOnErrorListener { _, what, extra ->
                    mainHandler.post {
                        TessDiagnostics.record("AUDIO-ERR", "MediaPlayer error what=$what extra=$extra")
                        speakDirectTts(text)
                    }
                    true
                }
                prepare()
                start()
            }
            mediaPlayer = mp
            usingMediaPlayer = true
            isSpeaking = true
            speakingStartMs = System.currentTimeMillis()
            val tid = activeTurnId.get()
            if (tid > 0L) {
                latencyTracker?.markFirstAudioReady(tid, cacheHit = false)
                latencyTracker?.markAudioPlaybackStarted(tid)
            }
            TessDiagnostics.record("AUDIO", "MediaPlayer started (${wavBytes.size} bytes)")
            onSpeakingStarted()
        } catch (t: Throwable) {
            TessDiagnostics.record("AUDIO-WARN", "WAV playback failed: ${t.message}; falling back to direct TTS")
            Log.e(TAG, "WAV playback failed; falling back to direct TTS", t)
            speakDirectTts(text)
        }
    }

    /** Exact current audio playback position in seconds (read on the animation frame loop). */
    fun currentPlaybackTimeSec(): Float {
        if (!isSpeaking) return 0f
        if (activeNeuralUsingTrack) {
            val track = synchronized(audioTrackLock) { activeAudioTrack }
            val sr = activeNeuralSampleRate
            if (track != null && sr > 0) {
                val headFrames = runCatching { track.playbackHeadPosition.toLong() and 0xFFFFFFFFL }.getOrDefault(-1L)
                if (headFrames >= 0L) {
                    val sample = lipSyncTimeline.sampleAtFrame(headFrames, sr)
                    if (sample != null) {
                        val (seg, isNew, localSec) = sample
                        if (isNew || lastPreparedSegmentText != seg.text) {
                            lastPreparedSegmentText = seg.text
                            lipSync.prepareUtteranceFromAudio(seg.text, seg.frames, seg.durationSec)
                        }
                        return localSec
                    }
                    return (headFrames.toFloat() / sr.toFloat()).coerceAtLeast(0f)
                }
            }
            return ((System.currentTimeMillis() - activeNeuralStartMs) / 1000f).coerceAtLeast(0f)
        }
        if (usingMediaPlayer) {
            val mp = mediaPlayer
            if (mp != null) {
                return runCatching { mp.currentPosition / 1000f }.getOrDefault(0f)
            }
        }
        return ((System.currentTimeMillis() - speakingStartMs) / 1000f).coerceAtLeast(0f)
    }

    fun stopSpeaking() {
        // Bump generation immediately on calling thread so playback & producer abort without waiting for mainHandler.
        speechGenId.incrementAndGet()
        neuralTts?.cancelSynthesis()
        if (Looper.myLooper() == Looper.getMainLooper()) stopSpeakingNow()
        else mainHandler.post { stopSpeakingNow() }
    }

    private fun stopSpeakingNow() {
        speechGenId.incrementAndGet()
        neuralTts?.cancelSynthesis()
        neuralSynthQueue.clear()
        neuralPlayQueue.clear()
        neuralPlaybackActive.set(false)
        // Pause & flush reusable AudioTrack immediately for zero-lag barge-in without HAL teardown churn.
        pauseAndResetContinuousTrack(-1L)

        cancelSynthWatchdog()
        cancelInitTimeout()
        silentEndRunnable?.let { mainHandler.removeCallbacks(it) }
        silentEndRunnable = null
        pendingWavCallback = null
        pendingFallbackText = null
        pendingUtteranceId = null
        queuedUtterance = null
        sentenceQueue.clear()
        streamOpen = false
        streamCallbackFiredStart = false
        isSpeaking = false
        usingMediaPlayer = false
        lipSync.stop()
        runCatching { tts?.stop() }
        releaseMediaPlayer()
        abandonAudioFocus()
    }

    private fun finishSpeaking() {
        if (!isSpeaking && !usingMediaPlayer && pendingUtteranceId == null) return
        cancelSynthWatchdog()
        silentEndRunnable?.let { mainHandler.removeCallbacks(it) }
        silentEndRunnable = null
        pendingUtteranceId = null
        pendingWavCallback = null
        pendingFallbackText = null
        isSpeaking = false
        usingMediaPlayer = false
        lipSync.stop()
        releaseMediaPlayer()

        val nextSentence = sentenceQueue.removeFirstOrNull()
        if (nextSentence != null) {
            playSingleQueuedSentence(nextSentence)
            return
        }
        if (streamOpen) {
            // Wait for remaining streamed sentences before ending SPEAKING phase.
            streamCallbackFiredStart = true
            return
        }
        streamCallbackFiredStart = false
        abandonAudioFocus()
        onSpeakingFinished()
    }

    private fun cancelSynthWatchdog() {
        synthWatchdog?.let { mainHandler.removeCallbacks(it) }
        synthWatchdog = null
    }

    private fun releaseMediaPlayer() {
        runCatching {
            mediaPlayer?.stop()
            mediaPlayer?.release()
        }
        mediaPlayer = null
        activeTempFile?.delete()
        activeTempFile = null
    }

    private fun destroyRecognizer() {
        val previous = speechRecognizer
        speechRecognizer = null
        runCatching { previous?.cancel() }
        runCatching { previous?.destroy() }
    }

    fun release() {
        released = true
        cancelVadPolling()
        stopListening()
        offlineListener.release()
        offlineListening.release()
        stopSpeaking()
        neuralProducerJob?.cancel()
        neuralScope.cancel()
        runCatching { playbackThread?.interrupt() }
        releaseActiveAudioTrack()
        runCatching { tts?.shutdown() }
        tts = null
    }
}
