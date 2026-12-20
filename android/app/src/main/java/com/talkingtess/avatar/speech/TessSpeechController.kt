package com.talkingtess.avatar.speech

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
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
import com.talkingtess.avatar.lipsync.LipSyncEngine
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Bidirectional native Android voice controller:
 *  - Live SpeechRecognizer microphone input with real-time RMS dB streaming (drives Tess's listening behavior)
 *  - Synchronized WAV playback (TalkingTess gateway /speak OR Android on-device TTS synthesizeToFile)
 *    coupled directly to LipSyncEngine for frame-accurate lip synchronization.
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
) {
    companion object {
        private const val TAG = "TessSpeechController"
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var speechRecognizer: SpeechRecognizer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var mediaPlayer: MediaPlayer? = null
    private var activeTempFile: File? = null
    private var speakingStartMs = 0L
    private var usingMediaPlayer = false
    private var isListening = false
    private var isSpeaking = false
    private var pendingWavCallback: ((File) -> Unit)? = null
    private var pendingUtteranceId: String? = null

    init {
        // Device-specific TTS engine failures must not prevent the chat UI opening.
        try {
            initTts()
        } catch (e: RuntimeException) {
            ttsReady = false
            Log.w(TAG, "Local text-to-speech initialization unavailable", e)
        } catch (e: LinkageError) {
            ttsReady = false
            Log.w(TAG, "Local text-to-speech library unavailable", e)
        }
    }

    private fun initTts() {
        tts = TextToSpeech(context.applicationContext) { status ->
            mainHandler.post {
                if (status != TextToSpeech.SUCCESS) return@post
                val engine = tts ?: return@post
                try {
                    engine.language = Locale.US
                    selectNaturalFemaleVoice(engine)
                    engine.setPitch(1.04f)
                    engine.setSpeechRate(0.98f)
                    engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) {
                            if (utteranceId == pendingUtteranceId && pendingWavCallback == null) {
                                mainHandler.post {
                                    isSpeaking = true
                                    speakingStartMs = System.currentTimeMillis()
                                    usingMediaPlayer = false
                                    onSpeakingStarted()
                                }
                            }
                        }

                        override fun onDone(utteranceId: String?) {
                            val cb = pendingWavCallback
                            val f = activeTempFile
                            if (utteranceId == pendingUtteranceId && cb != null && f != null) {
                                pendingWavCallback = null
                                mainHandler.post { cb(f) }
                            } else if (utteranceId == pendingUtteranceId) {
                                mainHandler.post { finishSpeaking() }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onError(utteranceId: String?) {
                            mainHandler.post { finishSpeaking() }
                        }
                    })
                    ttsReady = true
                } catch (e: RuntimeException) {
                    ttsReady = false
                    Log.w(TAG, "Local voice setup unavailable", e)
                } catch (e: LinkageError) {
                    ttsReady = false
                    Log.w(TAG, "Local voice library unavailable", e)
                }
            }
        }
    }

    private fun selectNaturalFemaleVoice(engine: TextToSpeech) {
        runCatching {
            val voices = engine.voices ?: return
            val enUs = voices.filter { it.locale.language == "en" && !it.isNetworkConnectionRequired }
            val preferred = enUs.firstOrNull {
                val n = it.name.lowercase()
                n.contains("en-us") && (n.contains("sfg") || n.contains("iob") || n.contains("tpf") || n.contains("female"))
            } ?: enUs.firstOrNull { it.locale == Locale.US && it.quality >= android.speech.tts.Voice.QUALITY_HIGH }
                ?: enUs.firstOrNull { it.locale == Locale.US }
            if (preferred != null) {
                engine.voice = preferred
            }
        }
    }

    fun startListening() {
        mainHandler.post {
            stopSpeaking()
            if (!SpeechRecognizer.isRecognitionAvailable(context)) {
                onListeningStopped("On-device speech recognition is unavailable on this device")
                return@post
            }
            destroyRecognizer()
            val sr = SpeechRecognizer.createSpeechRecognizer(context.applicationContext)
            speechRecognizer = sr
            sr.setRecognitionListener(object : RecognitionListener {
                override fun onReadyForSpeech(params: Bundle?) {
                    isListening = true
                }

                override fun onBeginningOfSpeech() = Unit

                override fun onRmsChanged(rmsdB: Float) {
                    // Android SpeechRecognizer rmsdB typically spans -2..10 dB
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
                    val msg = when (error) {
                        SpeechRecognizer.ERROR_NO_MATCH,
                        SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> null
                        SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> "Microphone permission required"
                        else -> "Microphone listening paused ($error)"
                    }
                    onListeningStopped(msg)
                }

                override fun onResults(results: Bundle?) {
                    isListening = false
                    onListeningRms(0f)
                    val matches = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)
                    val text = matches?.firstOrNull()?.trim().orEmpty()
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
     * If [preRenderedWav] is provided (e.g. from TalkingTess desktop /speak), plays it directly;
     * otherwise synthesizes local Android TTS to WAV for exact PCM audio-envelope analysis.
     */
    fun speak(text: String, preRenderedWav: ByteArray? = null) {
        val clean = text.trim()
        if (clean.isEmpty()) return
        mainHandler.post {
            stopSpeaking()
            if (preRenderedWav != null && preRenderedWav.size > 44) {
                playWavBytes(clean, preRenderedWav)
                return@post
            }
            val engine = tts
            if (!ttsReady || engine == null) {
                // Silent lip-sync visual fallback if TTS engine is still warming up
                lipSync.prepareUtterance(clean)
                isSpeaking = true
                usingMediaPlayer = false
                speakingStartMs = System.currentTimeMillis()
                onSpeakingStarted()
                val approxMs = (clean.length * 65L).coerceIn(1200L, 12000L)
                mainHandler.postDelayed({ finishSpeaking() }, approxMs)
                return@post
            }

            val outFile = File(context.cacheDir, "tess_tts_${System.currentTimeMillis()}.wav")
            activeTempFile = outFile
            val uid = UUID.randomUUID().toString()
            pendingUtteranceId = uid
            pendingWavCallback = { wavFile ->
                if (wavFile.isFile && wavFile.length() > 44) {
                    val bytes = runCatching { wavFile.readBytes() }.getOrNull()
                    if (bytes != null) {
                        playWavBytes(clean, bytes)
                    } else {
                        speakDirectTts(clean)
                    }
                } else {
                    speakDirectTts(clean)
                }
            }

            val result = engine.synthesizeToFile(clean, Bundle(), outFile, uid)
            if (result != TextToSpeech.SUCCESS) {
                pendingWavCallback = null
                speakDirectTts(clean)
            }
        }
    }

    private fun speakDirectTts(clean: String) {
        val engine = tts ?: return
        val uid = UUID.randomUUID().toString()
        pendingUtteranceId = uid
        pendingWavCallback = null
        lipSync.prepareUtterance(clean)
        engine.speak(clean, TextToSpeech.QUEUE_FLUSH, null, uid)
    }

    private fun playWavBytes(text: String, wavBytes: ByteArray) {
        try {
            val file = File(context.cacheDir, "tess_play_${System.currentTimeMillis()}.wav")
            file.writeBytes(wavBytes)
            activeTempFile?.delete()
            activeTempFile = file

            lipSync.prepareUtterance(text, wavBytes = wavBytes)

            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(file.absolutePath)
                setOnCompletionListener {
                    mainHandler.post { finishSpeaking() }
                }
                setOnErrorListener { _, _, _ ->
                    mainHandler.post { finishSpeaking() }
                    true
                }
                prepare()
                start()
            }
            mediaPlayer = mp
            usingMediaPlayer = true
            isSpeaking = true
            speakingStartMs = System.currentTimeMillis()
            onSpeakingStarted()
        } catch (t: Throwable) {
            Log.e(TAG, "WAV playback failed; falling back to direct TTS", t)
            speakDirectTts(text)
        }
    }

    /**
     * Exact current audio playback position in seconds (read on the 60 FPS Choreographer thread).
     */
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
        mainHandler.post {
            pendingWavCallback = null
            pendingUtteranceId = null
            isSpeaking = false
            usingMediaPlayer = false
            lipSync.stop()
            runCatching { tts?.stop() }
            releaseMediaPlayer()
        }
    }

    private fun finishSpeaking() {
        if (!isSpeaking && !usingMediaPlayer) return
        isSpeaking = false
        usingMediaPlayer = false
        lipSync.stop()
        releaseMediaPlayer()
        onSpeakingFinished()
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
