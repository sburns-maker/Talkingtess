package com.talkingtess.avatar.speech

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
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

enum class VoiceDownloadStatus {
    NOT_DOWNLOADED,
    DOWNLOADING,
    PAUSED,
    VERIFYING,
    EXTRACTING,
    READY,
    FAILED,
}

data class VoiceDownloadState(
    val packId: String,
    val status: VoiceDownloadStatus = VoiceDownloadStatus.NOT_DOWNLOADED,
    val bytesDownloaded: Long = 0L,
    val totalBytes: Long = 0L,
    val bytesPerSecond: Long = 0L,
    val etaSeconds: Long? = null,
    val verifiedSha256: Boolean = false,
    val hasEnglishTn: Boolean = false,
    val error: String? = null,
) {
    val progress: Float
        get() = if (totalBytes > 0L) (bytesDownloaded.toFloat() / totalBytes.toFloat()).coerceIn(0f, 1f) else 0f
}

/**
 * Resumable HTTPS downloader & selective .tar.bz2 extractor for Kokoro-82M voice packs.
 *  - Private app storage only (filesDir/voices/)
 *  - HTTP Range (206) pause/resume with .part cleanup on SHA-256 mismatch
 *  - Path-traversal guard and selective extraction (skips espeak-ng-data/ and zh files)
 *  - Companion english-tn.tar.bz2 auto-download (best-effort) for natural number/time/currency speech
 */
class VoiceModelDownloadManager(
    val voicesDir: File,
    private val httpClient: OkHttpClient = defaultClient(),
    private val packs: List<KokoroModelPackSpec> = KokoroVoiceCatalog.PACKS,
    private val tnSpec: CompanionArchiveSpec = KokoroVoiceCatalog.ENGLISH_TN,
    private val freeSpaceProvider: (File) -> Long = { dir -> dir.usableSpace },
    private val ioScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {
    constructor(context: Context) : this(
        voicesDir = File(context.filesDir, "voices"),
    )

    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeCalls = ConcurrentHashMap<String, Call>()

    private val _states = MutableStateFlow<Map<String, VoiceDownloadState>>(emptyMap())
    val states: StateFlow<Map<String, VoiceDownloadState>> = _states.asStateFlow()

    init {
        voicesDir.mkdirs()
        refreshAllStates()
    }

    fun archivePartFile(spec: KokoroModelPackSpec): File = File(voicesDir, "${spec.archiveFileName}.part")
    fun packDir(spec: KokoroModelPackSpec): File = File(voicesDir, spec.id)
    fun verifiedMarker(spec: KokoroModelPackSpec): File = File(packDir(spec), ".verified")
    fun englishTnFile(): File = File(voicesDir, tnSpec.targetFileName)

    fun getInstalledPackDir(packId: String): File? {
        val spec = packs.firstOrNull { it.id == packId } ?: return null
        val dir = packDir(spec)
        val state = _states.value[packId]
        val model = File(dir, spec.modelFileName)
        return if (state?.status == VoiceDownloadStatus.READY && model.isFile && dir.isDirectory) dir else null
    }

    fun getEnglishTnPathOrNull(): String? {
        val f = englishTnFile()
        return if (f.isFile && f.length() > 1000L) f.absolutePath else null
    }

    fun totalStorageUsedBytes(): Long = directorySizeBytes(voicesDir)

    fun refreshAllStates() {
        val updated = LinkedHashMap<String, VoiceDownloadState>()
        for (spec in packs) {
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

    private fun inspectDiskState(spec: KokoroModelPackSpec): VoiceDownloadState {
        val dir = packDir(spec)
        val marker = verifiedMarker(spec)
        val modelFile = File(dir, spec.modelFileName)
        val voicesFile = File(dir, "voices.bin")
        val tokensFile = File(dir, "tokens.txt")
        val usLex = File(dir, "lexicon-us-en.txt")

        if (dir.isDirectory && marker.isFile && modelFile.isFile && voicesFile.isFile && tokensFile.isFile && usLex.isFile) {
            val recorded = runCatching { marker.readText().trim() }.getOrNull()
            if (recorded.equals(spec.sha256, ignoreCase = true)) {
                return VoiceDownloadState(
                    packId = spec.id,
                    status = VoiceDownloadStatus.READY,
                    bytesDownloaded = spec.expectedArchiveBytes,
                    totalBytes = spec.expectedArchiveBytes,
                    verifiedSha256 = true,
                    hasEnglishTn = englishTnFile().isFile,
                )
            }
        }

        val part = archivePartFile(spec)
        if (part.isFile && part.length() > 0L) {
            return VoiceDownloadState(
                packId = spec.id,
                status = VoiceDownloadStatus.PAUSED,
                bytesDownloaded = part.length().coerceAtMost(spec.expectedArchiveBytes),
                totalBytes = spec.expectedArchiveBytes,
            )
        }

        return VoiceDownloadState(
            packId = spec.id,
            status = VoiceDownloadStatus.NOT_DOWNLOADED,
            bytesDownloaded = 0L,
            totalBytes = spec.expectedArchiveBytes,
        )
    }

    fun startOrResumeDownload(packId: String) {
        val spec = packs.firstOrNull { it.id == packId } ?: return
        val existing = activeJobs[packId]
        if (existing != null && existing.isActive) return

        val current = inspectDiskState(spec)
        if (current.status == VoiceDownloadStatus.READY) {
            updateState(current)
            return
        }

        val job = ioScope.launch {
            runDownloadAndExtract(spec)
        }
        activeJobs[packId] = job
    }

    fun pauseDownload(packId: String) {
        activeCalls.remove(packId)?.cancel()
        activeJobs.remove(packId)?.cancel()
        val spec = packs.firstOrNull { it.id == packId } ?: return
        val saved = archivePartFile(spec).takeIf { it.isFile }?.length() ?: 0L
        updateState(
            VoiceDownloadState(
                packId = spec.id,
                status = if (saved > 0L) VoiceDownloadStatus.PAUSED else VoiceDownloadStatus.NOT_DOWNLOADED,
                bytesDownloaded = saved,
                totalBytes = spec.expectedArchiveBytes,
            )
        )
    }

    fun deletePack(packId: String, onBeforeDelete: (() -> Unit)? = null) {
        activeCalls.remove(packId)?.cancel()
        activeJobs.remove(packId)?.cancel()
        onBeforeDelete?.invoke()
        val spec = packs.firstOrNull { it.id == packId } ?: return
        runCatching { archivePartFile(spec).delete() }
        runCatching { packDir(spec).deleteRecursively() }
        runCatching { File(voicesDir, "${spec.id}.tmp").deleteRecursively() }
        updateState(
            VoiceDownloadState(
                packId = spec.id,
                status = VoiceDownloadStatus.NOT_DOWNLOADED,
                bytesDownloaded = 0L,
                totalBytes = spec.expectedArchiveBytes,
            )
        )
    }

    fun shutdown() {
        for ((_, call) in activeCalls) call.cancel()
        activeCalls.clear()
        for ((_, job) in activeJobs) job.cancel()
        activeJobs.clear()
    }

    private fun runDownloadAndExtract(spec: KokoroModelPackSpec) {
        voicesDir.mkdirs()
        val part = archivePartFile(spec)
        val tmpDir = File(voicesDir, "${spec.id}.tmp")
        val finalDir = packDir(spec)

        try {
            var existingBytes = if (part.isFile) part.length() else 0L
            if (existingBytes > spec.expectedArchiveBytes) {
                part.delete()
                existingBytes = 0L
            }

            val remaining = (spec.expectedArchiveBytes - existingBytes).coerceAtLeast(0L)
            val neededBytes = remaining + spec.extractOverheadBytes + FREE_SPACE_MARGIN_BYTES
            val available = freeSpaceProvider(voicesDir)
            if (available in 1 until neededBytes) {
                updateState(
                    VoiceDownloadState(
                        packId = spec.id,
                        status = VoiceDownloadStatus.FAILED,
                        bytesDownloaded = existingBytes,
                        totalBytes = spec.expectedArchiveBytes,
                        error = "Not enough storage. Need ${KokoroVoiceCatalog.formatBytes(neededBytes)}, " +
                            "${KokoroVoiceCatalog.formatBytes(available)} free.",
                    )
                )
                return
            }

            updateState(
                VoiceDownloadState(
                    packId = spec.id,
                    status = VoiceDownloadStatus.DOWNLOADING,
                    bytesDownloaded = existingBytes,
                    totalBytes = spec.expectedArchiveBytes,
                )
            )

            if (existingBytes < spec.expectedArchiveBytes) {
                downloadWithRange(
                    key = spec.id,
                    url = spec.downloadUrl,
                    targetPart = part,
                    expectedBytes = spec.expectedArchiveBytes,
                    initialOffset = existingBytes,
                ) { written, speed, eta ->
                    updateState(
                        VoiceDownloadState(
                            packId = spec.id,
                            status = VoiceDownloadStatus.DOWNLOADING,
                            bytesDownloaded = written.coerceAtMost(spec.expectedArchiveBytes),
                            totalBytes = spec.expectedArchiveBytes,
                            bytesPerSecond = speed,
                            etaSeconds = eta,
                        )
                    )
                }
            }

            updateState(
                VoiceDownloadState(
                    packId = spec.id,
                    status = VoiceDownloadStatus.VERIFYING,
                    bytesDownloaded = part.length().coerceAtMost(spec.expectedArchiveBytes),
                    totalBytes = spec.expectedArchiveBytes,
                )
            )

            if (part.length() != spec.expectedArchiveBytes) {
                part.delete()
                updateState(
                    VoiceDownloadState(
                        packId = spec.id,
                        status = VoiceDownloadStatus.FAILED,
                        totalBytes = spec.expectedArchiveBytes,
                        error = "Size mismatch (got ${part.length()} bytes, expected ${spec.expectedArchiveBytes}).",
                    )
                )
                return
            }

            val actualSha = computeSha256(part)
            if (!actualSha.equals(spec.sha256, ignoreCase = true)) {
                part.delete()
                updateState(
                    VoiceDownloadState(
                        packId = spec.id,
                        status = VoiceDownloadStatus.FAILED,
                        totalBytes = spec.expectedArchiveBytes,
                        error = "SHA-256 verification failed. Corrupt archive was deleted.",
                    )
                )
                return
            }

            updateState(
                VoiceDownloadState(
                    packId = spec.id,
                    status = VoiceDownloadStatus.EXTRACTING,
                    bytesDownloaded = spec.expectedArchiveBytes,
                    totalBytes = spec.expectedArchiveBytes,
                    verifiedSha256 = true,
                )
            )

            if (tmpDir.exists()) tmpDir.deleteRecursively()
            tmpDir.mkdirs()

            val extractedFiles = extractSelectiveTarBz2(
                archiveFile = part,
                destDir = tmpDir,
                allowedNames = allowedPackFiles(spec),
            )
            if (spec.modelFileName !in extractedFiles || "voices.bin" !in extractedFiles || "tokens.txt" !in extractedFiles) {
                tmpDir.deleteRecursively()
                part.delete()
                throw IllegalStateException("Archive missing required Kokoro files: $extractedFiles")
            }

            // Write verified marker inside temp dir before atomic rename
            File(tmpDir, ".verified").writeText(actualSha.lowercase())

            if (finalDir.exists()) finalDir.deleteRecursively()
            if (!tmpDir.renameTo(finalDir)) {
                tmpDir.copyRecursively(finalDir, overwrite = true)
                tmpDir.deleteRecursively()
            }
            part.delete()

            // Companion English text normalization FST (best-effort)
            val tnOk = ensureEnglishTnInstalled()

            updateState(
                VoiceDownloadState(
                    packId = spec.id,
                    status = VoiceDownloadStatus.READY,
                    bytesDownloaded = spec.expectedArchiveBytes,
                    totalBytes = spec.expectedArchiveBytes,
                    verifiedSha256 = true,
                    hasEnglishTn = tnOk,
                )
            )
        } catch (ce: CancellationException) {
            runCatching { tmpDir.deleteRecursively() }
            val saved = part.takeIf { it.isFile }?.length() ?: 0L
            updateState(
                VoiceDownloadState(
                    packId = spec.id,
                    status = if (saved > 0L) VoiceDownloadStatus.PAUSED else VoiceDownloadStatus.NOT_DOWNLOADED,
                    bytesDownloaded = saved,
                    totalBytes = spec.expectedArchiveBytes,
                )
            )
            throw ce
        } catch (t: Throwable) {
            runCatching { tmpDir.deleteRecursively() }
            val saved = part.takeIf { it.isFile }?.length() ?: 0L
            if (activeJobs[spec.id]?.isCancelled == true) {
                updateState(
                    VoiceDownloadState(
                        packId = spec.id,
                        status = if (saved > 0L) VoiceDownloadStatus.PAUSED else VoiceDownloadStatus.NOT_DOWNLOADED,
                        bytesDownloaded = saved,
                        totalBytes = spec.expectedArchiveBytes,
                    )
                )
                return
            }
            updateState(
                VoiceDownloadState(
                    packId = spec.id,
                    status = VoiceDownloadStatus.FAILED,
                    bytesDownloaded = saved,
                    totalBytes = spec.expectedArchiveBytes,
                    error = t.message ?: "Voice download failed",
                )
            )
        } finally {
            activeCalls.remove(spec.id)
            activeJobs.remove(spec.id)
        }
    }

    private fun ensureEnglishTnInstalled(): Boolean {
        val target = englishTnFile()
        if (target.isFile && target.length() > 1000L) return true
        val part = File(voicesDir, "${tnSpec.archiveFileName}.part")
        val tmpExtract = File(voicesDir, "${tnSpec.id}.tmp")
        return runCatching {
            part.delete()
            downloadWithRange(
                key = tnSpec.id,
                url = tnSpec.downloadUrl,
                targetPart = part,
                expectedBytes = tnSpec.expectedArchiveBytes,
                initialOffset = 0L,
                onProgress = { _, _, _ -> },
            )
            if (part.length() != tnSpec.expectedArchiveBytes) {
                part.delete()
                return@runCatching false
            }
            val sha = computeSha256(part)
            if (!sha.equals(tnSpec.sha256, ignoreCase = true)) {
                part.delete()
                return@runCatching false
            }
            if (tmpExtract.exists()) tmpExtract.deleteRecursively()
            tmpExtract.mkdirs()
            val files = extractSelectiveTarBz2(
                archiveFile = part,
                destDir = tmpExtract,
                allowedNames = setOf(tnSpec.targetFileName),
            )
            val extracted = File(tmpExtract, tnSpec.targetFileName)
            val ok = tnSpec.targetFileName in files && extracted.isFile
            if (ok) {
                if (target.exists()) target.delete()
                if (!extracted.renameTo(target)) {
                    extracted.copyTo(target, overwrite = true)
                }
            }
            tmpExtract.deleteRecursively()
            part.delete()
            ok
        }.getOrDefault(false)
    }

    private fun downloadWithRange(
        key: String,
        url: String,
        targetPart: File,
        expectedBytes: Long,
        initialOffset: Long,
        onProgress: (written: Long, speedBps: Long, etaSec: Long?) -> Unit,
    ) {
        var offset = initialOffset
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", "TalkingTess-Android/2.2.0")
        if (offset > 0L) {
            reqBuilder.header("Range", "bytes=$offset-")
        }
        val call = httpClient.newCall(reqBuilder.build())
        activeCalls[key] = call
        try {
            call.execute().use { response ->
                val appendMode = when (response.code) {
                    206 -> true
                    200 -> {
                        offset = 0L
                        false
                    }
                    416 -> {
                        if (targetPart.isFile && targetPart.length() == expectedBytes) return
                        targetPart.delete()
                        throw IllegalStateException("Server returned HTTP 416; partial file cleared. Tap Resume to restart.")
                    }
                    else -> throw IllegalStateException("Download failed with HTTP ${response.code}")
                }
                val body = response.body ?: throw IllegalStateException("Empty response body")
                body.byteStream().use { input ->
                    FileOutputStream(targetPart, appendMode).use { output ->
                        val buffer = ByteArray(IO_BUFFER_SIZE)
                        var totalWritten = offset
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
                                val eta = if (speed > 0L && expectedBytes > totalWritten) {
                                    (expectedBytes - totalWritten) / speed
                                } else null
                                onProgress(totalWritten, speed, eta)
                            }
                        }
                        output.flush()
                    }
                }
            }
        } finally {
            activeCalls.remove(key)
        }
    }

    private fun updateState(state: VoiceDownloadState) {
        _states.update { prev -> prev + (state.packId to state) }
    }

    companion object {
        const val IO_BUFFER_SIZE = 64 * 1024
        const val FREE_SPACE_MARGIN_BYTES = 64L * 1024L * 1024L
        private const val PROGRESS_EMIT_INTERVAL_NS = 200_000_000L

        fun allowedPackFiles(spec: KokoroModelPackSpec): Set<String> = setOf(
            spec.modelFileName,
            "voices.bin",
            "tokens.txt",
            "lexicon-us-en.txt",
            "lexicon-gb-en.txt",
            "LICENSE",
        )

        /**
         * Safely extracts only [allowedNames] by basename from a `.tar.bz2` archive directly into [destDir],
         * guarding against path traversal (`..` / absolute paths) and skipping unused assets (e.g. espeak-ng-data/).
         */
        fun extractSelectiveTarBz2(
            archiveFile: File,
            destDir: File,
            allowedNames: Set<String>,
        ): Set<String> {
            destDir.mkdirs()
            val canonicalDest = destDir.canonicalPath
            val extracted = linkedSetOf<String>()
            BufferedInputStream(FileInputStream(archiveFile), IO_BUFFER_SIZE).use { bis ->
                BZip2CompressorInputStream(bis, true).use { bz ->
                    TarArchiveInputStream(bz).use { tar ->
                        val buf = ByteArray(IO_BUFFER_SIZE)
                        while (true) {
                            val entry = tar.nextEntry ?: break
                            if (entry.isDirectory) continue
                            val entryName = entry.name.replace('\\', '/')
                            // Reject path traversal entries strictly
                            if (entryName.startsWith("/") || entryName.split("/").any { it == ".." }) {
                                throw SecurityException("Unsafe tar entry path rejected: $entryName")
                            }
                            val baseName = entryName.substringAfterLast('/')
                            if (baseName !in allowedNames) continue
                            val outFile = File(destDir, baseName)
                            if (!outFile.canonicalPath.startsWith(canonicalDest + File.separator)) {
                                throw SecurityException("Resolved tar entry escaped destination: $entryName")
                            }
                            FileOutputStream(outFile).use { fos ->
                                while (true) {
                                    val n = tar.read(buf)
                                    if (n <= 0) break
                                    fos.write(buf, 0, n)
                                }
                                fos.flush()
                            }
                            extracted.add(baseName)
                        }
                    }
                }
            }
            return extracted
        }

        fun computeSha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            FileInputStream(file).use { fis ->
                val buf = ByteArray(IO_BUFFER_SIZE)
                while (true) {
                    val n = fis.read(buf)
                    if (n <= 0) break
                    md.update(buf, 0, n)
                }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }

        private fun directorySizeBytes(dir: File): Long {
            if (!dir.exists()) return 0L
            return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }
}
