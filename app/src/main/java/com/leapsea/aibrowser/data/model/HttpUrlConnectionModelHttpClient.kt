package com.leapsea.aibrowser.data.model

import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI

/** 小型可注入 HTTP 边界：单元测试可提供确定性的内存响应。 */
internal interface ModelHttpClient {
    @Throws(IOException::class)
    fun open(url: URI, connectTimeoutMs: Int, readTimeoutMs: Int): ModelHttpResponse
}

internal interface ModelHttpResponse : AutoCloseable {
    val statusCode: Int
    val contentLength: Long
    fun header(name: String): String?
    @Throws(IOException::class)
    fun body(): InputStream
}

internal class HttpUrlConnectionModelHttpClient : ModelHttpClient {
    override fun open(url: URI, connectTimeoutMs: Int, readTimeoutMs: Int): ModelHttpResponse {
        val connection = (url.toURL().openConnection() as? HttpURLConnection)
            ?: throw IOException("模型源不是 HTTP 连接")
        connection.instanceFollowRedirects = false
        connection.connectTimeout = connectTimeoutMs
        connection.readTimeout = readTimeoutMs
        connection.requestMethod = "GET"
        connection.setRequestProperty("Accept-Encoding", "identity")
        return HttpUrlConnectionModelHttpResponse(connection)
    }
}

private class HttpUrlConnectionModelHttpResponse(
    private val connection: HttpURLConnection,
) : ModelHttpResponse {
    override val statusCode: Int get() = connection.responseCode
    override val contentLength: Long get() = connection.contentLengthLong
    override fun header(name: String): String? = connection.getHeaderField(name)
    override fun body(): InputStream = connection.inputStream
    override fun close() = connection.disconnect()
}
