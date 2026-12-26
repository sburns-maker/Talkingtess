package com.talkingtess.avatar.speech

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.*
import com.talkingtess.avatar.diagnostics.TessDiagnostics
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.File
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import javax.net.ssl.HttpsURLConnection
import kotlin.math.sqrt

data class OfflineListeningState(
    val ready: Boolean = false,
    val enabled: Boolean = false,
    val downloading: Boolean = false,
    val detail: String = "English streaming model not installed",
)

/** Explicit installation; no microphone data ever reaches this downloader. */
class OfflineListeningModel(context: Context) {
    private val prefs = context.getSharedPreferences("tess_offline_listening", Context.MODE_PRIVATE)
    private val dir = File(context.filesDir, "asr/zipformer-en-20230626")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var downloadJob: Job? = null
    private val _state = MutableStateFlow(OfflineListeningState())
    val state = _state.asStateFlow()

    companion object {
        private const val BASE = "https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26/resolve/6037ea07e3abfe599ad00d418968bcf9656e7472/"
        private data class Part(val name: String, val sha256: String?, val maxBytes: Long)
        private val parts = listOf(
            Part("encoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx", "563fde436d16cf7607cf408cd6b30909819d03162652ef389c2450ced3f45ac1", 80_000_000),
            Part("decoder-epoch-99-avg-1-chunk-16-left-128.int8.onnx", "98da299f471e38bb4e1a8df579b8cc9122d6039576a77e357b3c60f17dd83b02", 3_000_000),
            Part("joiner-epoch-99-avg-1-chunk-16-left-128.int8.onnx", "d944208d660d67c8d72cd2acaeac971fa5ceb8c80e76c1968148846fedd6e297", 2_000_000),
            Part("tokens.txt", null, 65_536),
        )
        internal fun validTokens(lines: List<String>): Boolean {
            if (lines.size != 502 || lines.take(3) != listOf("<blk> 0", "<sos/eos> 1", "<unk> 2")) return false
            val symbols = HashSet<String>()
            return lines.withIndex().all { (id, line) ->
                val symbol = line.substringBeforeLast(' ', "")
                symbol.isNotEmpty() && symbols.add(symbol) && line.substringAfterLast(' ').toIntOrNull() == id
            }
        }
    }

    init {
        // The ready marker is written only after all four files pass validation.
        val ready = File(dir, ".verified").isFile && parts.all { File(dir, it.name).length() in 1..it.maxBytes }
        _state.value = OfflineListeningState(ready, ready && prefs.getBoolean("enabled", false),
            detail = if (ready) "English model installed (~73 MB)" else "English streaming model not installed")
    }

    fun setEnabled(value: Boolean) {
        val actual = value && state.value.ready
        prefs.edit().putBoolean("enabled", actual).apply()
        _state.value = state.value.copy(enabled = actual)
    }

    @Synchronized
    fun download() {
        if (state.value.ready || downloadJob?.isActive == true) return
        _state.value = state.value.copy(downloading = true, detail = "Preparing download…")
        downloadJob = scope.launch {
            try {
                check(dir.mkdirs() || dir.isDirectory)
                File(dir, ".verified").delete()
                for ((index, part) in parts.withIndex()) {
                    ensureActive()
                    val target = File(dir, part.name)
                    val temp = File(dir, part.name + ".part")
                    _state.value = state.value.copy(detail = "Downloading file ${index + 1}/4…")
                    val conn = URL(BASE + part.name).openConnection() as HttpsURLConnection
                    conn.connectTimeout = 20_000
                    conn.readTimeout = 30_000
                    try {
                        check(conn.responseCode in 200..299) { "HTTP ${conn.responseCode}" }
                        val hash = MessageDigest.getInstance("SHA-256")
                        var count = 0L
                        conn.inputStream.use { input ->
                            temp.outputStream().use { output ->
                                val buf = ByteArray(65536)
                                while (true) {
                                    ensureActive()
                                    val n = input.read(buf)
                                    if (n < 0) break
                                    count += n
                                    check(count <= part.maxBytes) { "Model file exceeds size limit" }
                                    hash.update(buf, 0, n)
                                    output.write(buf, 0, n)
                                }
                            }
                        }
                        check(count > 0)
                        if (part.sha256 != null) {
                            val actual = hash.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
                            check(actual == part.sha256) { "Model checksum mismatch" }
                        } else {
                            check(validTokens(temp.readLines())) { "Invalid token table" }
                        }
                        check(temp.renameTo(target)) { "Could not install model file" }
                    } finally {
                        conn.disconnect()
                        temp.delete()
                    }
                }
                File(dir, ".verified").writeText("verified-v1")
                _state.value = OfflineListeningState(ready = true, detail = "English model installed (~73 MB)")
            } catch (e: CancellationException) {
                _state.value = OfflineListeningState(detail = "Download cancelled")
                throw e
            } catch (e: Exception) {
                File(dir, ".verified").delete()
                _state.value = OfflineListeningState(detail = "Download failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    fun newRecognizer(): OnlineRecognizer {
        check(state.value.ready)
        return OnlineRecognizer(
            config = OnlineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = 16000, featureDim = 80),
                modelConfig = OnlineModelConfig(
                    transducer = OnlineTransducerModelConfig(
                        encoder = File(dir, parts[0].name).absolutePath,
                        decoder = File(dir, parts[1].name).absolutePath,
                        joiner = File(dir, parts[2].name).absolutePath,
                    ),
                    tokens = File(dir, parts[3].name).absolutePath,
                    numThreads = 2,
                    provider = "cpu",
                    modelType = "zipformer2",
                ),
                endpointConfig = EndpointConfig(
                    rule1 = EndpointRule(false, 8.0f, 0.0f),
                    rule2 = EndpointRule(true, 0.8f, 0.0f),
                    rule3 = EndpointRule(false, 0.0f, 20.0f),
                ),
                enableEndpoint = true,
                decodingMethod = "greedy_search",
            ),
        )
    }

    fun release() = scope.cancel()
}

/**
 * Single worker owns native decoder/stream and microphone. Session IDs discard late callbacks.
 * PCM exists only in RAM. No audio files or network requests. Not full duplex.
 */
class OfflineStreamingListener(private val model: OfflineListeningModel) {
    private val executor = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val generation = AtomicLong()
    @Volatile private var closed = false
    private var recognizer: OnlineRecognizer? = null // worker confined

    fun stop() { generation.incrementAndGet() }

    // Serialize switching away from AudioRecord after it has released the mic.
    fun afterStopped(action: () -> Unit) {
        val id = generation.get()
        if (!closed) executor.execute { main.post { if (!closed && generation.get() == id) action() } }
    }

    @SuppressLint("MissingPermission")
    fun start(
        continuousIdle: Boolean,
        onReady: () -> Unit,
        onRms: (Float) -> Unit,
        onPartial: (String) -> Unit,
        onFinal: (String) -> Unit,
        onError: (String) -> Unit,
    ) {
        if (closed) return
        val id = generation.incrementAndGet()
        fun active() = !closed && generation.get() == id
        fun post(action: () -> Unit) { main.post { if (active()) action() } }
        executor.execute {
            if (!active()) return@execute
            var record: AudioRecord? = null
            var stream: OnlineStream? = null
            var result = ""
            var error: String? = null
            try {
                val decoder = recognizer ?: model.newRecognizer().also { recognizer = it }
                if (!active()) return@execute
                val currentStream = decoder.createStream()
                stream = currentStream
                val minimum = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
                check(minimum > 0) { "16 kHz recording unavailable" }
                val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(minimum, 6400))
                record = mic
                check(mic.state == AudioRecord.STATE_INITIALIZED) { "Microphone initialization failed" }
                if (!active()) return@execute
                mic.startRecording()
                check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Microphone unavailable" }
                post(onReady)
                val buf = ShortArray(800)
                var start = SystemClock.elapsedRealtime()
                var partial = ""
                var lastUi = 0L
                while (active()) {
                    val n = mic.read(buf, 0, buf.size, AudioRecord.READ_NON_BLOCKING)
                    check(n >= 0) { "AudioRecord read error $n" }
                    if (n == 0) { Thread.sleep(10); continue }
                    val samples = FloatArray(n) { buf[it] / 32768f }
                    currentStream.acceptWaveform(samples, 16000)
                    while (active() && decoder.isReady(currentStream)) decoder.decode(currentStream)
                    if (!active()) break
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastUi >= 100) {
                        lastUi = now
                        val rms = sqrt(samples.fold(0.0) { acc, x -> acc + x * x } / n).toFloat()
                        post { onRms((rms * 8f).coerceIn(0f, 1f)) }
                        val next = decoder.getResult(currentStream).text.trim()
                        if (next.isNotEmpty() && next != partial) {
                            partial = next
                            post { onPartial(next) }
                        }
                    }
                    if (decoder.isEndpoint(currentStream) || now - start >= 22000) {
                        val text = decoder.getResult(currentStream).text.trim()
                        if (continuousIdle && text.isBlank()) {
                            // Stay armed through silence instead of cycling Android recognition sessions.
                            decoder.reset(currentStream)
                            partial = ""
                            start = now
                        } else break
                    }
                }
                if (active()) {
                    // Flush trailing frames so the last word is not lost.
                    currentStream.acceptWaveform(FloatArray(4800), 16000)
                    currentStream.inputFinished()
                    while (active() && decoder.isReady(currentStream)) decoder.decode(currentStream)
                    if (active()) result = decoder.getResult(currentStream).text.trim()
                }
            } catch (e: Exception) {
                error = e.message ?: e.javaClass.simpleName
            } catch (e: LinkageError) {
                error = "Offline decoder unavailable: ${e.javaClass.simpleName}"
            } finally {
                runCatching { record?.stop() }
                runCatching { record?.release() }
                runCatching { stream?.release() }
                if (error != null) {
                    runCatching { recognizer?.release() }
                    recognizer = null
                }
            }
            if (active()) {
                val failure = error
                if (failure != null) post { onError(failure) }
                else post { onFinal(result) }
            }
        }
    }

    fun release() {
        if (closed) return
        closed = true
        stop()
        executor.execute { runCatching { recognizer?.release() }; recognizer = null }
        executor.shutdown()
    }
}
