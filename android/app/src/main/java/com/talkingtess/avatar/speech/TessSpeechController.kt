package com.talkingtess.avatar.speech

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import com.talkingtess.avatar.lipsync.AudioFormantAnalyzer
import com.talkingtess.avatar.lipsync.LipSyncEngine
import java.io.File
import java.util.Locale
import java.util.UUID

enum class TtsState {
    INITIALIZING,
    READY,
    FAILED,
}

/**
 * Bidirectional native Android voice controller (100% independent of the 3D renderer):
 *  - Multi-engine Android TTS discovery with automatic Google Speech Services fallback
 *    (avoids Samsung silent-TTS issues caused by missing language packs or uninstalled voices)
 *  - AudioFocus + STREAM_MUSIC volume checks with actionable diagnostics/warning banner
 *  - Hybrid WAV synthesis (1500 ms watchdog + audible PCM check) with automatic fallback
 *    to direct `TextToSpeech.speak()` on `STREAM_MUSIC`
 *  - Hardened `SpeechRecognizer` microphone input with live RMS streaming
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
) {
    companion object {
        private const val TAG = "TessSpeechController"
        private const val GOOGLE_TTS_PKG = "com.google.android.tts"
        private const val SYNTH_WATCHDOG_MS = 1500L
        private const val INIT_QUEUE_TIMEOUT_MS = 3200L
    }

    private val appContext = context.applicationContext ?: context
    private val mainHandler = Handler(Looper.getMainLooper())
    private val audioManager = runCatching {
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    }.getOrNull()

    private var audioFocusRequest: AudioFocusRequest? = null
    private var speechRecognizer: SpeechRecognizer? = null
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

    init {
        safeInitTts(null)
    }

    fun getTtsStatusSummary(): String = when (ttsState) {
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

    fun startListening() {
        mainHandler.post {
            try {
                startListeningInternal()
            } catch (t: Throwable) {
                isListening = false
                onListeningRms(0f)
                TessDiagnostics.record("MIC-ERR", "SpeechRecognizer threw: ${t.javaClass.simpleName}: ${t.message}")
                onListeningStopped("Microphone recognition unavailable — you can still type messages.")
            }
        }
    }

    private fun startListeningInternal() {
        stopSpeakingNow()
        val available = runCatching { SpeechRecognizer.isRecognitionAvailable(appContext) }.getOrDefault(false)
        if (!available) {
            TessDiagnostics.record("MIC-WARN", "isRecognitionAvailable=false")
            onListeningStopped("On-device speech recognition is unavailable on this device")
            return
        }
        destroyRecognizer()
        val sr = SpeechRecognizer.createSpeechRecognizer(appContext)
        speechRecognizer = sr
        sr.setRecognitionListener(object : RecognitionListener {
            override fun onReadyForSpeech(params: Bundle?) {
                isListening = true
                TessDiagnostics.record("MIC", "Ready for speech")
            }

            override fun onBeginningOfSpeech() = Unit

            override fun onRmsChanged(rmsdB: Float) {
                val norm = ((rmsdB + 2f) / 11f).coerceIn(0f, 1f)
                onListeningRms(norm)
            }

            override fun onBufferReceived(buffer: ByteArray?) = Unit

            override fun onEndOfSpeech() {
                onListeningRms(0f)
            }

            override fun onError(error: Int) {
                isListening = false
                onListeningRms(0f)
                TessDiagnostics.record("MIC", "onError code=$error")
                if (error == SpeechRecognizer.ERROR_RECOGNIZER_BUSY) {
                    destroyRecognizer()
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
                isListening = false
                onListeningRms(0f)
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
                val partial = partialResults
                    ?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    ?.firstOrNull()
                    ?.trim()
                    .orEmpty()
                if (partial.isNotEmpty()) {
                    onPartialTranscript(partial)
                }
            }

            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })

        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.US.toLanguageTag())
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }
        sr.startListening(intent)
    }

    fun stopListening() {
        mainHandler.post {
            isListening = false
            onListeningRms(0f)
            runCatching { speechRecognizer?.stopListening() }
            destroyRecognizer()
        }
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
        mainHandler.post {
            stopSpeakingNow()
            checkMediaVolumeAndRequestFocus()

            if (preRenderedWav != null && preRenderedWav.size > 44) {
                playWavBytes(clean, preRenderedWav)
                return@post
            }

            if (ttsState == TtsState.INITIALIZING) {
                TessDiagnostics.record("TTS", "Queuing utterance until TTS ready (len=${clean.length})")
                queuedUtterance = clean to null
                scheduleInitTimeout(clean)
                return@post
            }

            val engine = tts
            if (ttsState == TtsState.FAILED || engine == null) {
                val fallback = nextFallbackEngine()
                if (fallback != null) {
                    queuedUtterance = clean to null
                    safeInitTts(fallback)
                    scheduleInitTimeout(clean)
                    return@post
                }
                startSilentLipSyncFallback(clean)
                return@post
            }

            synthesizeThenPlayOrDirect(engine, clean)
        }
    }

    /**
     * Begins a streamed multi-sentence reply. Interrupts any previous speech and keeps
     * SPEAKING continuous until [endStreamSpeech] is called AND the queue drains.
     */
    fun beginStreamSpeech() {
        mainHandler.post {
            stopSpeakingNow()
            streamOpen = true
            streamCallbackFiredStart = false
            checkMediaVolumeAndRequestFocus()
        }
    }

    /**
     * Enqueues a completed spoken sentence. Starts speaking immediately if idle;
     * otherwise appends to the queue so the next sentence plays seamlessly on completion.
     */
    fun enqueueSpeechSentence(sentence: String) {
        val clean = sentence.trim()
        if (clean.isEmpty()) return
        mainHandler.post {
            if (!streamOpen) {
                streamOpen = true
                streamCallbackFiredStart = false
                checkMediaVolumeAndRequestFocus()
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
            if (!isSpeaking && pendingUtteranceId == null && pendingWavCallback == null && queuedUtterance == null && sentenceQueue.isEmpty()) {
                streamCallbackFiredStart = false
                abandonAudioFocus()
                onSpeakingFinished()
            }
        }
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
            TessDiagnostics.record("AUDIO", "MediaPlayer started (${wavBytes.size} bytes)")
            onSpeakingStarted()
        } catch (t: Throwable) {
            TessDiagnostics.record("AUDIO-WARN", "WAV playback failed: ${t.message}; falling back to direct TTS")
            Log.e(TAG, "WAV playback failed; falling back to direct TTS", t)
            speakDirectTts(text)
        }
    }

    /** Exact current audio playback position in seconds (read on the Choreographer loop). */
    fun currentPlaybackTimeSec(): Float {
        if (!isSpeaking) return 0f
        if (usingMediaPlayer) {
            val mp = mediaPlayer
            if (mp != null) {
                return runCatching { mp.currentPosition / 1000f }.getOrDefault(0f)
            }
        }
        return ((System.currentTimeMillis() - speakingStartMs) / 1000f).coerceAtLeast(0f)
    }

    fun stopSpeaking() {
        if (Looper.myLooper() == Looper.getMainLooper()) stopSpeakingNow()
        else mainHandler.post { stopSpeakingNow() }
    }

    private fun stopSpeakingNow() {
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
        runCatching {
            speechRecognizer?.cancel()
            speechRecognizer?.destroy()
        }
        speechRecognizer = null
    }

    fun release() {
        stopListening()
        stopSpeaking()
        runCatching { tts?.shutdown() }
        tts = null
    }
}
