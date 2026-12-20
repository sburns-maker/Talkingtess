package com.talkingtess.avatar.llm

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
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class ModelDownloadManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun specFor(url: String, bytes: ByteArray, id: String = "test-model"): LocalModelSpec = LocalModelSpec(
        id = id,
        tier = ModelTier.LITE,
        displayName = "Test Model",
        subtitle = "Test",
        quantization = "Q4_K_M",
        fileName = "test.gguf",
        downloadUrl = url,
        sourceRepo = "test/repo",
        expectedSizeBytes = bytes.size.toLong(),
        sha256 = sha256(bytes),
        minRecommendedRamGb = 1,
        estimatedRuntimeRamMb = 100,
    )

    @Test
    fun downloadsAndVerifiesSha256() = runBlocking {
        val server = MockWebServer()
        val payload = "TalkingTess-GGUF-Test-Payload-".repeat(200).toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(payload)))
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dir = tempFolder.newFolder("models")
            val spec = specFor(server.url("/model.gguf").toString(), payload)
            val manager = ModelDownloadManager(dir, catalog = listOf(spec), ioScope = scope)
            manager.startOrResumeDownload(spec.id)
            val ready = withTimeout(5000) {
                manager.states.first { it[spec.id]?.status == ModelDownloadStatus.READY }
            }
            assertTrue(ready[spec.id]!!.verifiedSha256)
            assertNotNull(manager.getReadyModelFile(spec.id))
            assertTrue(File(dir, "test.gguf").isFile)
            assertFalse(File(dir, "test.gguf.part").exists())
        } finally {
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun resumesPartialDownloadWithHttpRange206() = runBlocking {
        val server = MockWebServer()
        val payload = ByteArray(1024) { (it % 251).toByte() }
        val firstHalf = payload.copyOfRange(0, 400)
        val secondHalf = payload.copyOfRange(400, payload.size)
        server.enqueue(
            MockResponse()
                .setResponseCode(206)
                .setHeader("Content-Range", "bytes 400-${payload.size - 1}/${payload.size}")
                .setBody(Buffer().write(secondHalf))
        )
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dir = tempFolder.newFolder("models_resume")
            File(dir, "test.gguf.part").writeBytes(firstHalf)
            val spec = specFor(server.url("/model.gguf").toString(), payload)
            val manager = ModelDownloadManager(dir, catalog = listOf(spec), ioScope = scope)
            assertEquals(ModelDownloadStatus.PAUSED, manager.states.value[spec.id]?.status)

            manager.startOrResumeDownload(spec.id)
            withTimeout(5000) {
                manager.states.first { it[spec.id]?.status == ModelDownloadStatus.READY }
            }
            val req = server.takeRequest()
            assertEquals("bytes=400-", req.getHeader("Range"))
            assertEquals(payload.toList(), manager.getReadyModelFile(spec.id)!!.readBytes().toList())
        } finally {
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun rejectsCorruptSha256AndDeletesPartialFile() = runBlocking {
        val server = MockWebServer()
        val expected = "expected-bytes-12345".repeat(50).toByteArray()
        val corrupt = "corrupt!-bytes-12345".repeat(50).toByteArray()
        server.enqueue(MockResponse().setResponseCode(200).setBody(Buffer().write(corrupt)))
        server.start()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dir = tempFolder.newFolder("models_corrupt")
            val spec = specFor(server.url("/model.gguf").toString(), expected)
            val manager = ModelDownloadManager(dir, catalog = listOf(spec), ioScope = scope)
            manager.startOrResumeDownload(spec.id)
            val failed = withTimeout(5000) {
                manager.states.first { it[spec.id]?.status == ModelDownloadStatus.FAILED }
            }
            assertTrue(failed[spec.id]!!.error!!.contains("SHA-256"))
            assertNull(manager.getReadyModelFile(spec.id))
            assertFalse(File(dir, "test.gguf.part").exists())
            assertFalse(File(dir, "test.gguf").exists())
        } finally {
            scope.cancel()
            server.shutdown()
        }
    }

    @Test
    fun failsCleanlyWhenInsufficientStorageAndDeletesModel() = runBlocking {
        val payload = ByteArray(512) { 42 }
        val dir = tempFolder.newFolder("models_space")
        val spec = specFor("http://127.0.0.1:1/unused.gguf", payload)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val manager = ModelDownloadManager(
                modelsDir = dir,
                catalog = listOf(spec),
                freeSpaceProvider = { 1024L }, // Less than 64 MiB safety margin
                ioScope = scope,
            )
            manager.startOrResumeDownload(spec.id)
            val failed = withTimeout(5000) {
                manager.states.first { it[spec.id]?.status == ModelDownloadStatus.FAILED }
            }
            assertTrue(failed[spec.id]!!.error!!.contains("Not enough storage"))

            // Delete removes all sidecars
            File(dir, "test.gguf").writeBytes(payload)
            File(dir, "test.gguf.verified").writeText(spec.sha256)
            var hookCalled = false
            manager.deleteModel(spec.id) { hookCalled = true }
            assertTrue(hookCalled)
            assertFalse(File(dir, "test.gguf").exists())
            assertFalse(File(dir, "test.gguf.verified").exists())
            assertEquals(ModelDownloadStatus.NOT_DOWNLOADED, manager.states.value[spec.id]?.status)
        } finally {
            scope.cancel()
        }
    }
}
