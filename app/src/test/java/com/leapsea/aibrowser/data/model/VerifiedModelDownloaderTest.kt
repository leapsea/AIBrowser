package com.leapsea.aibrowser.data.model

import com.leapsea.aibrowser.domain.model.DownloadableModel
import com.leapsea.aibrowser.domain.model.ModelCatalog
import com.leapsea.aibrowser.domain.model.ModelDownloadCancellation
import com.leapsea.aibrowser.domain.model.ModelDownloadError
import com.leapsea.aibrowser.domain.model.ModelDownloadRequest
import com.leapsea.aibrowser.domain.model.ModelDownloadResult
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.security.MessageDigest
import java.util.ArrayDeque
import java.util.concurrent.atomic.AtomicBoolean
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class VerifiedModelDownloaderTest {
    private lateinit var filesDir: File

    @Before
    fun setUp() {
        filesDir = Files.createTempDirectory("model-downloader-test").toFile()
    }

    @After
    fun tearDown() {
        filesDir.deleteRecursively()
    }

    @Test
    fun `downloads into private models directory only after hash and atomic move`() {
        val bytes = "verified model".encodeToByteArray()
        val model = model(bytes)
        val client = FakeClient(Response(200, bytes.size.toLong(), bytes))

        val result = downloader(client).download(request(model))

        val downloaded = result as ModelDownloadResult.Downloaded
        assertEquals(bytes.size.toLong(), downloaded.bytes)
        val installed = File(File(filesDir, "models"), downloaded.fileName)
        assertArrayEquals(bytes, installed.readBytes())
        assertFalse(File(filesDir, "models").listFiles().orEmpty().any { it.name.endsWith(".part") })
    }

    @Test
    fun `rejects incorrect content length before opening model body`() {
        val bytes = "catalog bytes".encodeToByteArray()
        val model = model(bytes)
        val result = downloader(FakeClient(Response(200, 1, bytes))).download(request(model))

        assertEquals(
            ModelDownloadError.ContentLengthMismatch(bytes.size.toLong(), 1),
            (result as ModelDownloadResult.Failed).error,
        )
        assertFalse(File(filesDir, "models").listFiles().orEmpty().any { it.name.endsWith(".gguf") || it.name.endsWith(".part") })
    }

    @Test
    fun `checksum mismatch removes temporary data and never installs`() {
        val expected = "expected".encodeToByteArray()
        val model = model(expected)
        val result = downloader(FakeClient(Response(200, expected.size.toLong(), "tampered".encodeToByteArray()))).download(request(model))

        assertTrue((result as ModelDownloadResult.Failed).error is ModelDownloadError.ChecksumMismatch)
        assertFalse(File(filesDir, "models").listFiles().orEmpty().any { it.name.endsWith(".gguf") || it.name.endsWith(".part") })
    }

    @Test
    fun `cancellation while streaming removes temporary data`() {
        val bytes = "cancel me".encodeToByteArray()
        val cancelled = AtomicBoolean(false)
        val cancellingBody = object : ByteArrayInputStream(bytes) {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                val count = super.read(b, off, len)
                if (count > 0) cancelled.set(true)
                return count
            }
        }
        val result = downloader(FakeClient(Response(200, bytes.size.toLong(), body = cancellingBody))).download(
            request(model(bytes)),
            ModelDownloadCancellation { cancelled.get() },
        )

        assertEquals(ModelDownloadError.Cancelled, (result as ModelDownloadResult.Failed).error)
        assertFalse(File(filesDir, "models").listFiles().orEmpty().any { it.name.endsWith(".part") })
    }

    @Test
    fun `rejects non allow-listed redirect host without following it`() {
        val bytes = "redirect".encodeToByteArray()
        val client = FakeClient(Response(302, -1, headers = mapOf("Location" to "https://evil.example/model.gguf")))
        val result = downloader(client).download(request(model(bytes)))

        assertTrue((result as ModelDownloadResult.Failed).error is ModelDownloadError.RedirectRejected)
        assertEquals(1, client.opened.size)
    }

    @Test
    fun `follows an explicitly allowed Hugging Face delivery redirect`() {
        val bytes = "allowed redirect".encodeToByteArray()
        val deliveryUrl = "https://cas-bridge.xethub.hf.co/model.gguf?X-Amz-Signature=test"
        val client = FakeClient(
            Response(302, -1, headers = mapOf("Location" to deliveryUrl)),
            Response(200, bytes.size.toLong(), bytes),
        )

        val result = downloader(client).download(request(model(bytes)))

        assertTrue(result is ModelDownloadResult.Downloaded)
        assertEquals(listOf(request(model(bytes)).sourceUrl, URI(deliveryUrl)), client.opened)
    }

    @Test
    fun `space shortfall happens before opening a connection`() {
        val bytes = "space".encodeToByteArray()
        val client = FakeClient(Response(200, bytes.size.toLong(), bytes))
        val result = downloader(client, availableSpace = { 0L }).download(request(model(bytes)))

        assertEquals(
            ModelDownloadError.InsufficientStorage(bytes.size.toLong(), 0L),
            (result as ModelDownloadResult.Failed).error,
        )
        assertTrue(client.opened.isEmpty())
    }

    @Test
    fun `existing verified file is reused without overwrite or network`() {
        val bytes = "existing".encodeToByteArray()
        val model = model(bytes)
        val target = File(File(filesDir, "models"), fileName(model))
        target.parentFile!!.mkdirs()
        target.writeBytes(bytes)
        val client = FakeClient(Response(500, -1))

        val result = downloader(client).download(request(model))

        assertTrue(result is ModelDownloadResult.AlreadyVerified)
        assertTrue(client.opened.isEmpty())
        assertArrayEquals(bytes, target.readBytes())
    }

    @Test
    fun `cancellation during existing verification returns cancelled`() {
        val bytes = "existing cancellation".encodeToByteArray()
        val model = model(bytes)
        val target = File(File(filesDir, "models"), fileName(model))
        target.parentFile!!.mkdirs()
        target.writeBytes(bytes)
        var checks = 0

        val result = downloader(FakeClient()).download(request(model), ModelDownloadCancellation { checks++ > 0 })

        assertEquals(ModelDownloadError.Cancelled, (result as ModelDownloadResult.Failed).error)
    }

    @Test
    fun `old part files for this exact model are bounded cleanup before storage failure`() {
        val bytes = "stale part".encodeToByteArray()
        val model = model(bytes)
        val stale = File(File(filesDir, "models"), ".${fileName(model)}-abandoned.part")
        stale.parentFile!!.mkdirs()
        stale.writeBytes(bytes)
        stale.setLastModified(System.currentTimeMillis() - 25L * 60L * 60L * 1_000L)

        downloader(FakeClient(), availableSpace = { 0L }).download(request(model))

        assertFalse(stale.exists())
    }

    @Test
    fun `refuses non atomic installation instead of falling back to overwrite`() {
        val bytes = "atomic only".encodeToByteArray()
        val result = VerifiedModelDownloader(
            appFilesDirectory = filesDir,
            httpClient = FakeClient(Response(200, bytes.size.toLong(), bytes)),
            availableSpace = { 1_000_000L },
            fileMover = ModelFileMover { source, target ->
                throw AtomicMoveNotSupportedException(source.path, target.path, "test filesystem")
            },
            config = ModelDownloadConfig(maxAttempts = 1),
        ).download(request(model(bytes)))

        assertTrue((result as ModelDownloadResult.Failed).error is ModelDownloadError.Storage)
        assertFalse(File(filesDir, "models").listFiles().orEmpty().any { it.name.endsWith(".gguf") || it.name.endsWith(".part") })
    }

    @Test
    fun `retry waits once and observes cancellation rather than hammering`() {
        val bytes = "retry".encodeToByteArray()
        val cancelled = AtomicBoolean(false)
        val client = FakeClient(IOException("https://signed.example/secret"), Response(200, bytes.size.toLong(), bytes))
        val result = downloader(
            client,
            sleeper = { cancelled.set(true) },
        ).download(request(model(bytes)), ModelDownloadCancellation { cancelled.get() })

        assertEquals(ModelDownloadError.Cancelled, (result as ModelDownloadResult.Failed).error)
        assertEquals(1, client.opened.size)
    }

    @Test
    fun `constructed catalog cannot redirect downloader to arbitrary hugging face path`() {
        val bytes = "untrusted metadata".encodeToByteArray()
        val trusted = model(bytes)
        val forged = trusted.copy(defaultUrl = URI("https://huggingface.co/attacker/resolve/aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa/evil.gguf"))
        val result = downloader(FakeClient()).download(request(forged))

        assertTrue((result as ModelDownloadResult.Failed).error is ModelDownloadError.InvalidRequest)
    }

    private fun downloader(
        client: ModelHttpClient,
        availableSpace: (File) -> Long = { 1_000_000L },
        sleeper: (Long) -> Unit = {},
    ) = VerifiedModelDownloader(
        appFilesDirectory = filesDir,
        httpClient = client,
        availableSpace = availableSpace,
        config = ModelDownloadConfig(maxAttempts = 2, retryBackoffMs = 1),
        sleeper = sleeper,
    )

    private fun request(model: DownloadableModel): ModelDownloadRequest = ModelDownloadRequest(
        catalog = ModelCatalog(1, URI("https://api.country.is/"), listOf(model)),
        modelId = model.id,
        sourceUrl = model.defaultUrl,
    )

    private fun model(bytes: ByteArray): DownloadableModel = DownloadableModel(
        id = "qwen2.5-0.5b-instruct-q4-k-m",
        version = "9217f5db79a29953eb74d5343926648285ec7e67",
        runtime = "llama.cpp",
        contextLengthTokens = 32_768,
        size = bytes.size.toLong(),
        sha256 = MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) },
        license = "apache-2.0",
        defaultUrl = URI(
            "https://huggingface.co/Qwen/Qwen2.5-0.5B-Instruct-GGUF/resolve/" +
                "9217f5db79a29953eb74d5343926648285ec7e67/qwen2.5-0.5b-instruct-q4_k_m.gguf?download=true",
        ),
        cnFallbackUrl = null,
    )

    private fun fileName(model: DownloadableModel): String = "${model.id}-${model.version}.gguf"

    private class FakeClient(vararg responses: Any) : ModelHttpClient {
        private val responses = ArrayDeque(responses.toList())
        val opened = mutableListOf<URI>()

        override fun open(url: URI, connectTimeoutMs: Int, readTimeoutMs: Int): ModelHttpResponse {
            opened += url
            val next = if (responses.isEmpty()) error("missing fake response") else responses.removeFirst()
            return when (next) {
                is IOException -> throw next
                is Response -> next
                else -> error("unexpected fake response")
            }
        }
    }

    private class Response(
        override val statusCode: Int,
        override val contentLength: Long,
        private val bytes: ByteArray = byteArrayOf(),
        private val headers: Map<String, String> = emptyMap(),
        private val body: InputStream? = null,
    ) : ModelHttpResponse {
        override fun header(name: String): String? = headers[name]
        override fun body(): InputStream = body ?: ByteArrayInputStream(bytes)
        override fun close() = Unit
    }
}
