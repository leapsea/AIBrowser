package com.leapsea.aibrowser.data.download.tasks

import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.net.Proxy
import java.nio.file.Files
import java.util.concurrent.ConcurrentLinkedQueue

class PersistentDownloadEngineTest {
    @Test
    fun `client disables automatic redirects and system proxy`() {
        // 使用无自定义配置的 baseClient，断言结果确实来自引擎强制覆盖而非测试预设。
        val client = PersistentDownloadEngine(baseClient = OkHttpClient()).client

        // 这两项保证每个 Location 由引擎复验，且目标 DNS 不会交给系统代理解析。
        assertFalse(client.followRedirects)
        assertFalse(client.followSslRedirects)
        assertEquals(Proxy.NO_PROXY, client.proxy)
        // Proxy.NO_PROXY 是对象身份明确的直连配置，不依赖设备当前代理设置。
    }

    @Test
    fun `task headers reach same origin requests`() {
        val seen = ConcurrentLinkedQueue<Request>()
        val engine = engineWith { request ->
            seen += request
            if (request.method == "HEAD") response(request, 405) else response(request, 200, "ok")
        }

        engine.download(
            rawUrl = "https://example.com/file",
            destination = tempFile(),
            isCancelled = { false },
            requestHeaders = mapOf(
                "Cookie" to "session=secret",
                "Authorization" to "Bearer secret",
                "User-Agent" to "webview",
            ),
        ) { _, _ -> }

        assertTrue(seen.isNotEmpty())
        seen.forEach { request ->
            assertEquals("session=secret", request.header("Cookie"))
            assertEquals("Bearer secret", request.header("Authorization"))
            assertEquals("webview", request.header("User-Agent"))
        }
    }

    @Test
    fun `cross origin redirect strips task authorization`() {
        val seen = ConcurrentLinkedQueue<Request>()
        val engine = engineWith { request ->
            seen += request
            when (request.url.host) {
                "example.com" -> response(request, 302, headers = mapOf("Location" to "https://cdn.example.net/file"))
                else -> if (request.method == "HEAD") response(request, 405) else response(request, 200, "ok")
            }
        }

        engine.download(
            rawUrl = "https://example.com/file",
            destination = tempFile(),
            isCancelled = { false },
            requestHeaders = mapOf(
                "Cookie" to "session=secret",
                "Authorization" to "Bearer secret",
                "User-Agent" to "webview",
            ),
        ) { _, _ -> }

        val redirected = seen.filter { it.url.host == "cdn.example.net" }
        assertTrue(redirected.isNotEmpty())
        redirected.forEach { request ->
            assertEquals(null, request.header("Cookie"))
            assertEquals(null, request.header("Authorization"))
            // UA 不是授权秘密，跨域保留以兼容会校验客户端类型的 CDN。
            assertEquals("webview", request.header("User-Agent"))
        }
    }

    @Test
    fun `private redirect rejects before next request`() {
        // 受控拦截器不会联网，seen 精确记录引擎实际构造过的 Request 数量。
        val seen = ConcurrentLinkedQueue<String>()
        val engine = engineWith { request ->
            seen += request.url.toString()
            response(request, 302, headers = mapOf("Location" to "https://127.0.0.1/admin"))
        }

        val error = assertThrows(PersistentDownloadException::class.java) {
            engine.download("https://example.com/file", tempFile(), { false }) { _, _ -> }
        }
        // 只有初始 HEAD 被构造，私网 Location 不会形成第二条 Request。
        assertEquals(com.leapsea.aibrowser.domain.download.tasks.DownloadFailureCode.NETWORK_POLICY, error.failureCode)
        assertEquals(1, seen.size)
        // 错误码必须是永久 NETWORK_POLICY，Worker 不应对私网目标进行三次重试。
    }

    @Test
    fun `unstable range response discards part and falls back to single GET`() {
        // HEAD 宣告稳定能力，Range 故意返回 changed ETag 触发安全回退分支。
        val methods = ConcurrentLinkedQueue<String>()
        val engine = engineWith(connections = 2) { request ->
            methods += request.method + ":" + (request.header("Range") ?: "full")
            when {
                request.method == "HEAD" -> response(
                    request, 200, headers = mapOf(
                        "Content-Length" to "4", "ETag" to "\"v1\"", "Accept-Ranges" to "bytes",
                    ),
                )
                request.header("Range") != null -> response(
                    request, 206, "xx", mapOf(
                        "Content-Range" to "bytes 0-1/4", "Content-Length" to "2", "ETag" to "\"changed\"",
                    ),
                )
                else -> response(request, 200, "data", mapOf("Content-Length" to "4"))
            }
        }
        val file = tempFile()

        val result = engine.download("https://example.com/file", file, { false }) { _, _ -> }
        // Range 版本不一致后必须从零单连接得到 data，不能暴露预分配或分片残留。
        assertEquals(4L, result.bytes)
        assertEquals("data", file.readText())
        assertTrue(methods.any { it == "GET:full" })
        // 最终文件内容比仅检查 result.bytes 更能证明预分配零字节和分片 xx 已被清除。
    }

    @Test
    fun `non identity response is permanent failure`() {
        // HEAD 405 强制走单连接，GET 的 gzip 头验证 identity 门而非 Range 探测门。
        val engine = engineWith { request ->
            if (request.method == "HEAD") response(request, 405) else {
                response(request, 200, "compressed", mapOf("Content-Encoding" to "gzip"))
            }
        }

        val error = assertThrows(PersistentDownloadException::class.java) {
            engine.download("https://example.com/file", tempFile(), { false }) { _, _ -> }
        }
        // 编码不确定会破坏大小与 Range 语义，因此不能进入有限网络重试。
        assertFalse(error.retryable)
        assertEquals(com.leapsea.aibrowser.domain.download.tasks.DownloadFailureCode.HTTP, error.failureCode)
        // 测试不提供真实 gzip 数据，因为拒绝发生在读取 body 之前。
    }

    @Test
    fun `cancellation during transfer stops before completing the private part`() {
        val body = "x".repeat(512 * 1024)
        lateinit var engine: PersistentDownloadEngine
        engine = engineWith { request ->
            if (request.method == "HEAD") response(request, 405)
            else response(request, 200, body, mapOf("Content-Length" to body.length.toString()))
        }
        val file = tempFile()
        var reported = false

        assertThrows(DownloadStoppedException::class.java) {
            engine.download("https://example.com/file", file, { false }) { _, _ ->
                // 达到进度阈值后模拟 Provider 取消，下一读块必须停止而非写完整份 part。
                reported = true
                engine.cancel()
            }
        }
        assertTrue(reported)
        assertFalse(file.exists())
    }

    private fun engineWith(
        connections: Int = 2,
        responder: (Request) -> Response,
    ): PersistentDownloadEngine {
        // 应用拦截器返回受控响应，不建立真实网络连接；生产安全 Client 配置仍由引擎构造。
        // responder 接收最终 method/协议头，便于按 HEAD、Range 与完整 GET 分支返回结果。
        val base = OkHttpClient.Builder().addInterceptor(Interceptor { chain -> responder(chain.request()) }).build()
        return PersistentDownloadEngine(connections, base)
    }

    private fun response(
        request: Request,
        code: Int,
        body: String = "",
        headers: Map<String, String> = emptyMap(),
    ): Response = Response.Builder()
        // 每个合成响应绑定原 Request，符合 OkHttp 对 Response 完整性的校验。
        .request(request)
        .protocol(Protocol.HTTP_1_1)
        .code(code)
        .message("test")
        .apply { headers.forEach { (name, value) -> header(name, value) } }
        .body(body.toResponseBody())
        // body 即使为空也显式提供，保证 use/close 路径与真实响应一致。
        .build()

    private fun tempFile(): File {
        // 每个测试使用独立临时目录，失败清理行为不会互相掩盖。
        val directory = Files.createTempDirectory("persistent-download-engine-test").toFile()
        directory.deleteOnExit()
        // deleteOnExit 仅是 JVM 测试兜底；引擎自身仍应在失败时立即删除 part。
        return File(directory, "part.bin").apply { deleteOnExit() }
    }
}
