package com.talkingtess.avatar.speech

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okio.Buffer
import org.apache.commons.compress.archivers.tar.TarArchiveEntry
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.File
import java.security.MessageDigest

class VoiceModelDownloadManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun buildTarBz2(entries: Map<String, ByteArray>): ByteArray {
        val baos = ByteArrayOutputStream()
        BZip2CompressorOutputStream(baos).use { bz ->
            TarArchiveOutputStream(bz).use { tar ->
                tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX)
                for ((name, data) in entries) {
                    val entry = TarArchiveEntry(name)
                    entry.size = data.size.toLong()
                    tar.putArchiveEntry(entry)
                    tar.write(data)
                    tar.closeArchiveEntry()
                }
                tar.finish()
            }
        }
        return baos.toByteArray()
    }

    private fun fakePackSpec(url: String, archiveBytes: ByteArray): KokoroModelPackSpec = KokoroModelPackSpec(
        id = "test-kokoro",
        tier = KokoroModelTier.COMPACT_INT8,
        displayName = "Test Kokoro",
        subtitle = "Test",
        archiveFileName = "test-kokoro.tar.bz2",
        archiveRootDir = "test-kokoro",
        modelFileName = "model.int8.onnx",
        downloadUrl = url,
        expectedArchiveBytes = archiveBytes.size.toLong(),
        extractOverheadBytes = 1024L,
        sha256 = sha256(archiveBytes),
        estimatedRuntimeRamMb = 100,
    )

    private fun fakeTnSpec(url: String, archiveBytes: ByteArray): CompanionArchiveSpec = CompanionArchiveSpec(
        id = "test-tn",
        archiveFileName = "english-tn.tar.bz2",
        downloadUrl = url,
        expectedArchiveBytes = archiveBytes.size.toLong(),
        sha256 = sha256(archiveBytes),
        targetFileName = "english_tn.fst",
    )

    @Test
    fun downloadsVerifiesAndSelectivelyExtractsTarBz2PlusTn() = runBlocking {
        val server = MockWebServer()
        val packArchive = buildTarBz2(
            mapOf(
                "test-kokoro/model.int8.onnx" to "ONNX-WEIGHTS".repeat(10).toByteArray(),
                "test-kokoro/voices.bin" to "VOICES".repeat(10).toByteArray(),
                "test-kokoro/tokens.txt" to "a 1\nb 2\n".toByteArray(),
                "test-kokoro/lexicon-us-en.txt" to "hello h ə l oʊ\n".toByteArray(),
                "test-kokoro/lexicon-gb-en.txt" to "hello h ə l əʊ\n".toByteArray(),
                "test-kokoro/espeak-ng-data/skip_me" to "SHOULD-NOT-EXTRACT".toByteArray(),
                "test-kokoro/lexicon-zh.txt" to "SKIP-ZH".toByteArray(),
            )
        )
        val tnArchive = buildTarBz2(mapOf("english-tn/english_tn.fst" to ByteArray(2048) { 7 }))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(packArchive)))
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(tnArchive)))
        server.start()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dir = tempFolder.newFolder("voices")
            val spec = fakePackSpec(server.url("/pack.tar.bz2").toString(), packArchive)
            val tn = fakeTnSpec(server.url("/tn.tar.bz2").toString(), tnArchive)
            val mgr = VoiceModelDownloadManager(dir, packs = listOf(spec), tnSpec = tn, ioScope = scope)
            mgr.startOrResumeDownload(spec.id)
            val ready = withTimeout(5000) {
                mgr.states.first { it[spec.id]?.status == VoiceDownloadStatus.READY }
            }
            assertTrue(ready[spec.id]!!.verifiedSha256)
            assertTrue(ready[spec.id]!!.hasEnglishTn)
            val installedDir = mgr.getInstalledPackDir(spec.id)
            assertNotNull(installedDir)
            assertTrue(File(installedDir, "model.int8.onnx").isFile)
            assertTrue(File(installedDir, "voices.bin").isFile)
            assertFalse(File(installedDir, "skip_me").exists())
            assertFalse(File(installedDir, "lexicon-zh.txt").exists())
            assertNotNull(mgr.getEnglishTnPathOrNull())
        } finally {
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun resumesPartialVoiceArchiveWithRange206() = runBlocking {
        val server = MockWebServer()
        val packArchive = buildTarBz2(
            mapOf(
                "test-kokoro/model.int8.onnx" to ByteArray(64) { 1 },
                "test-kokoro/voices.bin" to ByteArray(64) { 2 },
                "test-kokoro/tokens.txt" to "a 1\n".toByteArray(),
                "test-kokoro/lexicon-us-en.txt" to "hi h aɪ\n".toByteArray(),
            )
        )
        val split = packArchive.size / 2
        val first = packArchive.copyOfRange(0, split)
        val second = packArchive.copyOfRange(split, packArchive.size)
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes $split-${packArchive.size - 1}/${packArchive.size}")
                .setBody(Buffer().write(second))
        )
        server.enqueue(MockResponse().setResponseCode(404)) // tn optional failure still succeeds
        server.start()

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dir = tempFolder.newFolder("voices_resume")
            val spec = fakePackSpec(server.url("/pack.tar.bz2").toString(), packArchive)
            File(dir, "${spec.archiveFileName}.part").writeBytes(first)
            val mgr = VoiceModelDownloadManager(dir, packs = listOf(spec), tnSpec = fakeTnSpec(server.url("/tn").toString(), ByteArray(16)), ioScope = scope)
            assertEquals(VoiceDownloadStatus.PAUSED, mgr.states.value[spec.id]?.status)

            mgr.startOrResumeDownload(spec.id)
            withTimeout(5000) {
                mgr.states.first { it[spec.id]?.status == VoiceDownloadStatus.READY }
            }
            val req = server.takeRequest()
            assertEquals("bytes=$split-", req.getHeader("Range"))
            assertNotNull(mgr.getInstalledPackDir(spec.id))
        } finally {
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun rejectsCorruptSha256AndPathTraversal() = runBlocking {
        // 1. Corrupt SHA-256
        val server = MockWebServer()
        val expected = ByteArray(256) { 5 }
        val corrupt = ByteArray(256) { 9 }
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(corrupt)))
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dir = tempFolder.newFolder("voices_bad")
            val spec = fakePackSpec(server.url("/bad.tar.bz2").toString(), expected)
            val mgr = VoiceModelDownloadManager(dir, packs = listOf(spec), ioScope = scope)
            mgr.startOrResumeDownload(spec.id)
            val failed = withTimeout(5000) {
                mgr.states.first { it[spec.id]?.status == VoiceDownloadStatus.FAILED }
            }
            assertTrue(failed[spec.id]!!.error!!.contains("SHA-256"))
            assertNull(mgr.getInstalledPackDir(spec.id))
            assertFalse(mgr.archivePartFile(spec).exists())
        } finally {
            scope.cancel()
            server.shutdown()
        }

        // 2. Path traversal entry rejected
        val evilArchive = buildTarBz2(mapOf("../evil.txt" to "bad".toByteArray()))
        val evilFile = tempFolder.newFile("evil.tar.bz2").apply { writeBytes(evilArchive) }
        var blocked = false
        try {
            VoiceModelDownloadManager.extractSelectiveTarBz2(evilFile, tempFolder.newFolder("dest"), setOf("evil.txt"))
        } catch (_: SecurityException) {
            blocked = true
        }
        assertTrue("Expected SecurityException for ../ path traversal", blocked)
    }
}
