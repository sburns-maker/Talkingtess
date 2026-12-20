package com.talkingtess.avatar.llm

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class ModelDownloadStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    PAUSED,
    VERIFYING,
    READY,
    FAILED,
}

data class ModelDownloadState(
    val modelId: String,
    val status: ModelDownloadStatus = ModelDownloadStatus.NOT_DOWNLOADED,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
    val etaSeconds: Long? = null,
    val verifiedSha256: Boolean = false,
    val error: String? = null,
) {
    val progress: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Manages resumable HTTPS GGUF downloads into private app storage (filesDir/models/),
 * with HTTP Range pause/resume, free-space checks, streaming SHA-256 verification, and deletion.
 */
class ModelDownloadManager(
    val modelsDir: File,
    private val httpClient: OkHttpClient = defaultClient(),
    private val catalog: List<LocalModelSpec> = LocalModelCatalog.ALL,
    private val freeSpaceProvider: (File) -> Long = { dir -> dir.usableSpace },
    private val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    constructor(context: Context) : this(
        modelsDir = File(context.filesDir, "models"),
    )

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()

    private val _states = MutableStateFlow<Map<String, ModelDownloadState>>(emptyMap())
    val states: StateFlow<Map<String, ModelDownloadState>> = _states.asStateFlow()

    init {
        modelsDir.mkdirs()
        refreshAllStates()
    }

    fun modelFile(spec: LocalModelSpec): File = File(modelsDir, spec.fileName)
    fun partFile(spec: LocalModelSpec): File = File(modelsDir, "${spec.fileName}.part")
    fun verifiedFile(spec: LocalModelSpec): File = File(modelsDir, "${spec.fileName}.verified")

    fun getReadyModelFile(modelId: String): File? {
        val spec = catalog.firstOrNull { it.id == modelId } ?: return null
        val file = modelFile(spec)
        val state = _states.value[modelId]
        return if (file.isFile && state?.status == ModelDownloadStatus.READY) file else null
    }

    fun totalStorageUsedBytes(): Long {
        val files = modelsDir.listFiles() ?: return 0L
        return files.filter { it.isFile }.sumOf { it.length() }
    }

    fun refreshAllStates() {
        val updated = LinkedHashMap<String, ModelDownloadState>()
        for (spec in catalog) {
            val active = activeJobs[spec.id]
            if (active != null && active.isActive) {
                val existing = _states.value[spec.id]
                if (existing != null) {
                    updated[spec.id] = existing
                    continue
                }
            }
            updated[spec.id] = inspectDiskState(spec)
        }
        _states.value = updated
    }

    private fun inspectDiskState(spec: LocalModelSpec): ModelDownloadState {
        val finalFile = modelFile(spec)
        val part = partFile(spec)
        val verified = verifiedFile(spec)

        if (finalFile.isFile && finalFile.length() == spec.expectedSizeBytes && verified.isFile) {
            val recorded = runCatching { verified.readText().trim() }.getOrNull()
            if (recorded.equals(spec.sha256, ignoreCase = true)) {
                return ModelDownloadState(
                    modelId = spec.id,
                    status = ModelDownloadStatus.READY,
                    bytesDownloaded = spec.expectedSizeBytes,
                    totalBytes = spec.expectedSizeBytes,
                    verifiedSha256 = true,
                )
            }
        }
        if (part.isFile && part.length() > 0L) {
            return ModelDownloadState(
                modelId = spec.id,
                status = ModelDownloadStatus.PAUSED,
                bytesDownloaded = part.length().coerceAtMost(spec.expectedSizeBytes),
                totalBytes = spec.expectedSizeBytes,
            )
        }
        return ModelDownloadState(
            modelId = spec.id,
            status = ModelDownloadStatus.NOT_DOWNLOADED,
            bytesDownloaded = 0L,
            totalBytes = spec.expectedSizeBytes,
        )
    }

    fun startOrResumeDownload(modelId: String) {
        val spec = catalog.firstOrNull { it.id == modelId } ?: return
        val existing = activeJobs[modelId]
        if (existing != null && existing.isActive) return

        val current = inspectDiskState(spec)
        if (current.status == ModelDownloadStatus.READY) {
            updateState(current)
            return
        }

        val job = ioScope.launch {
            runDownload(spec)
        }
        activeJobs[modelId] = job
    }

    fun pauseDownload(modelId: String) {
        activeCalls.remove(modelId)?.cancel()
        activeJobs.remove(modelId)?.cancel()
        val spec = catalog.firstOrNull { it.id == modelId } ?: return
        val downloaded = partFile(spec).takeIf { it.isFile }?.length() ?: 0L
        updateState(
            ModelDownloadState(
                modelId = spec.id,
                status = if (downloaded > 0L) ModelDownloadStatus.PAUSED else ModelDownloadStatus.NOT_DOWNLOADED,
                bytesDownloaded = downloaded,
                totalBytes = spec.expectedSizeBytes,
            )
        )
    }

    fun deleteModel(modelId: String, onBeforeDelete: (() -> Unit)? = null) {
        activeCalls.remove(modelId)?.cancel()
        activeJobs.remove(modelId)?.cancel()
        onBeforeDelete?.invoke()
        val spec = catalog.firstOrNull { it.id == modelId } ?: return
        runCatching { modelFile(spec).delete() }
        runCatching { partFile(spec).delete() }
        runCatching { verifiedFile(spec).delete() }
        updateState(
            ModelDownloadState(
                modelId = spec.id,
                status = ModelDownloadStatus.NOT_DOWNLOADED,
                bytesDownloaded = 0L,
                totalBytes = spec.expectedSizeBytes,
            )
        )
    }

    fun shutdown() {
        for ((_, call) in activeCalls) call.cancel()
        activeCalls.clear()
        for ((_, job) in activeJobs) job.cancel()
        activeJobs.clear()
    }

    private fun runDownload(spec: LocalModelSpec) {
        modelsDir.mkdirs()
        val part = partFile(spec)
        val finalFile = modelFile(spec)
        val verified = verifiedFile(spec)

        try {
            var existingBytes = if (part.isFile) part.length() else 0L
            if (existingBytes > spec.expectedSizeBytes) {
                part.delete()
                existingBytes = 0L
            }

            // Free space check: remaining bytes + 64 MiB safety margin.
            val remaining = (spec.expectedSizeBytes - existingBytes).coerceAtLeast(0L)
            val neededBytes = remaining + FREE_SPACE_MARGIN_BYTES
            val availableBytes = freeSpaceProvider(modelsDir)
            if (availableBytes in 1 until neededBytes) {
                updateState(
                    ModelDownloadState(
                        modelId = spec.id,
                        status = ModelDownloadStatus.FAILED,
                        bytesDownloaded = existingBytes,
                        totalBytes = spec.expectedSizeBytes,
                        error = "Not enough storage. Need ${LocalModelCatalog.formatBytes(neededBytes)}, " +
                            "${LocalModelCatalog.formatBytes(availableBytes)} free.",
                    )
                )
                return
            }

            updateState(
                ModelDownloadState(
                    modelId = spec.id,
                    status = ModelDownloadStatus.DOWNLOADING,
                    bytesDownloaded = existingBytes,
                    totalBytes = spec.expectedSizeBytes,
                )
            )

            // If .part already equals expected size, jump straight to SHA-256 verification.
            if (existingBytes < spec.expectedSizeBytes) {
                val reqBuilder = Request.Builder()
                    .url(spec.downloadUrl)
                    .header("User-Agent", "TalkingTess-Android/2.1.0")
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }
                val call = httpClient.newCall(reqBuilder.build())
                activeCalls[spec.id] = call

                call.execute().use { response ->
                    val code = response.code
                    val appendMode = when (code) {
                        206 -> true
                        200 -> {
                            existingBytes = 0L
                            false
                        }
                        416 -> {
                            if (part.isFile && part.length() == spec.expectedSizeBytes) {
                                // Already downloaded fully; fall through to verify
                                null
                            } else {
                                part.delete()
                                throw IllegalStateException("Server returned HTTP 416; partial file cleared. Tap Resume to restart.")
                            }
                        }
                        else -> throw IllegalStateException("Download failed with HTTP $code")
                    }

                    if (appendMode != null) {
                        val body = response.body ?: throw IllegalStateException("Empty response body")
                        body.byteStream().use { input ->
                            FileOutputStream(part, appendMode).use { output ->
                                val buffer = ByteArray(IO_BUFFER_SIZE)
                                var totalWritten = existingBytes
                                val startNs = System.nanoTime()
                                var bytesSinceStart = 0L
                                var lastEmitNs = 0L

                                while (true) {
                                    val read = input.read(buffer)
                                    if (read == -1) break
                                    output.write(buffer, 0, read)
                                    totalWritten += read
                                    bytesSinceStart += read

                                    val nowNs = System.nanoTime()
                                    if (nowNs - lastEmitNs >= PROGRESS_EMIT_INTERVAL_NS) {
                                        lastEmitNs = nowNs
                                        val elapsedSec = ((nowNs - startNs) / 1_000_000_000.0).coerceAtLeast(0.05)
                                        val speed = (bytesSinceStart / elapsedSec).toLong()
                                        val eta = if (speed > 0L && spec.expectedSizeBytes > totalWritten) {
                                            (spec.expectedSizeBytes - totalWritten) / speed
                                        } else {
                                            null
                                        }
                                        updateState(
                                            ModelDownloadState(
                                                modelId = spec.id,
                                                status = ModelDownloadStatus.DOWNLOADING,
                                                bytesDownloaded = totalWritten.coerceAtMost(spec.expectedSizeBytes),
                                                totalBytes = spec.expectedSizeBytes,
                                                bytesPerSecond = speed,
                                                etaSeconds = eta,
                                            )
                                        )
                                    }
                                }
                                output.flush()
                            }
                        }
                    }
                }
                activeCalls.remove(spec.id)
            }

            // Streaming SHA-256 verification before promoting .part -> .gguf
            updateState(
                ModelDownloadState(
                    modelId = spec.id,
                    status = ModelDownloadStatus.VERIFYING,
                    bytesDownloaded = part.length().coerceAtMost(spec.expectedSizeBytes),
                    totalBytes = spec.expectedSizeBytes,
                )
            )

            val actualSize = part.length()
            if (actualSize != spec.expectedSizeBytes) {
                part.delete()
                updateState(
                    ModelDownloadState(
                        modelId = spec.id,
                        status = ModelDownloadStatus.FAILED,
                        bytesDownloaded = 0L,
                        totalBytes = spec.expectedSizeBytes,
                        error = "Size mismatch (got $actualSize bytes, expected ${spec.expectedSizeBytes}).",
                    )
                )
                return
            }

            val actualSha = computeSha256(part)
            if (!actualSha.equals(spec.sha256, ignoreCase = true)) {
                part.delete()
                verified.delete()
                updateState(
                    ModelDownloadState(
                        modelId = spec.id,
                        status = ModelDownloadStatus.FAILED,
                        bytesDownloaded = 0L,
                        totalBytes = spec.expectedSizeBytes,
                        error = "SHA-256 verification failed. Corrupt download was removed.",
                    )
                )
                return
            }

            if (finalFile.exists()) finalFile.delete()
            if (!part.renameTo(finalFile)) {
                part.copyTo(finalFile, overwrite = true)
                part.delete()
            }
            verified.writeText(actualSha.lowercase())

            updateState(
                ModelDownloadState(
                    modelId = spec.id,
                    status = ModelDownloadStatus.READY,
                    bytesDownloaded = spec.expectedSizeBytes,
                    totalBytes = spec.expectedSizeBytes,
                    verifiedSha256 = true,
                )
            )
        } catch (ce: CancellationException) {
            val saved = part.takeIf { it.isFile }?.length() ?: 0L
            updateState(
                ModelDownloadState(
                    modelId = spec.id,
                    status = if (saved > 0L) ModelDownloadStatus.PAUSED else ModelDownloadStatus.NOT_DOWNLOADED,
                    bytesDownloaded = saved,
                    totalBytes = spec.expectedSizeBytes,
                )
            )
            throw ce
        } catch (t: Throwable) {
            val saved = part.takeIf { it.isFile }?.length() ?: 0L
            // When OkHttp call was cancelled by pauseDownload(), keep paused state rather than FAILED.
            if (activeJobs[spec.id]?.isCancelled == true) {
                updateState(
                    ModelDownloadState(
                        modelId = spec.id,
                        status = if (saved > 0L) ModelDownloadStatus.PAUSED else ModelDownloadStatus.NOT_DOWNLOADED,
                        bytesDownloaded = saved,
                        totalBytes = spec.expectedSizeBytes,
                    )
                )
                return
            }
            updateState(
                ModelDownloadState(
                    modelId = spec.id,
                    status = ModelDownloadStatus.FAILED,
                    bytesDownloaded = saved,
                    totalBytes = spec.expectedSizeBytes,
                    error = t.message ?: "Download failed",
                )
            )
        } finally {
            activeCalls.remove(spec.id)
            activeJobs.remove(spec.id)
        }
    }

    private fun updateState(state: ModelDownloadState) {
        _states.update { prev ->
            prev + (state.modelId to state)
        }
    }

    companion object {
        const val IO_BUFFER_SIZE = 64 * 1024
        const val FREE_SPACE_MARGIN_BYTES = 64L * 1024L * 1024L
        private const val PROGRESS_EMIT_INTERVAL_NS = 200_000_000L

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()

        fun computeSha256(file: File): String {
            val digest = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(IO_BUFFER_SIZE)
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    digest.update(buf, 0, n)
                }
            }
            return digest.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
