package com.leapsea.aibrowser.data.bookmarks

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.leapsea.aibrowser.domain.bookmarks.BookmarkFaviconClient
import com.leapsea.aibrowser.domain.bookmarks.BookmarkUrlPolicy
import java.io.ByteArrayOutputStream
import java.io.InputStream
import com.leapsea.aibrowser.data.network.PublicAddressDns
import com.leapsea.aibrowser.data.network.PublicAddressPolicy
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request
import java.net.Proxy
import java.util.concurrent.TimeUnit
import java.net.URI

/**
 * 仅请求站点根目录 /favicon.ico，不加载 HTML、Cookie 或页面脚本。
 * 导入文件是不可信输入，因此每次跳转都重新验证协议、主机与内网边界。
 * 请求不复用 WebView 会话，不携带登录态，避免导入文件借图标请求读取用户 Cookie。
 * 响应体先限制字节数和图像边长，再缩放为与现有 WebView favicon 一致的 64px PNG。
 * 所有失败都映射为 null，上层可在不牺牲收藏数据的情况下展示文字占位。
 */
class OkHttpBookmarkFaviconClient(
    baseClient: OkHttpClient,
    private val connectTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
    private val readTimeoutMs: Int = DEFAULT_TIMEOUT_MS,
) : BookmarkFaviconClient {
    // 一个图标抓取器共用无 Cookie 的连接池，避免为每个书签重新分配客户端。
    // 明确直连，确保代理不会绕过本地公网 DNS 校验。
    private val client = baseClient.newBuilder()
        .dns(PublicAddressDns())
        .proxy(Proxy.NO_PROXY)
        .followRedirects(false)
        .followSslRedirects(false)
        .connectTimeout(connectTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        .readTimeout(readTimeoutMs.toLong(), TimeUnit.MILLISECONDS)
        // 总时限覆盖慢速响应流，单次图标抓取不能无限占用导入线程。
        .callTimeout((connectTimeoutMs + readTimeoutMs).toLong(), TimeUnit.MILLISECONDS)
        .build()

    override fun fetch(pageUrl: String): ByteArray? {
        var current = faviconUri(pageUrl) ?: return null
        repeat(MAX_REDIRECTS + 1) { redirectIndex ->
            if (BookmarkUrlPolicy.normalize(current.toString()) == null) return null
            // 使用 OkHttp 规范化后的 host 校验字面量，与实际建连解析一致。
            val url = current.toString().toHttpUrlOrNull() ?: return null
            try {
                // 字面量在建连前检查；普通域名由实际建连所用的过滤 Dns 检查一次。
                PublicAddressPolicy.requireLiteralIfPresent(url.host)
                val request = Request.Builder().url(url)
                    .header("Accept", "image/avif,image/webp,image/png,image/*;q=0.8,*/*;q=0.2")
                    .header("Accept-Encoding", "identity").build()
                // 独立客户端不配置 CookieJar 或认证器，匿名请求不借用浏览器登录状态。
                client.newCall(request).execute().use { response ->
                    when (response.code) {
                        200 -> {
                            // 长度头仅用于早拒绝，实际字节数仍由有界读取器限制。
                            val body = response.body ?: return null
                            if (body.contentLength() > MAX_SOURCE_BYTES) return null
                            return body.byteStream().use(::decodeBoundedPng)
                        }
                        301, 302, 303, 307, 308 -> {
                            if (redirectIndex >= MAX_REDIRECTS) return null
                            val location = response.header("Location") ?: return null
                            // 相对跳转解析后回到循环入口，重新校验协议、主机及地址。
                            current = current.resolve(location)
                        }
                        else -> return null
                    }
                }
            // 图标是可选装饰，网络或图像错误不能中止收藏数据导入。
            } catch (_: Exception) { return null }
        }
        return null
    }

    internal fun faviconUri(pageUrl: String): URI? {
        // 绝对根路径会丢弃页面 path/query，但保留协议、主机和非默认端口。
        val normalized = BookmarkUrlPolicy.normalize(pageUrl) ?: return null
        // 不把页面查询参数发送给 favicon 端点，避免附带令牌等非图标信息。
        return runCatching { URI(normalized).resolve("/favicon.ico") }.getOrNull()
    }

    /** 先限制压缩体大小与解码尺寸，再转为统一 PNG，避免把 ICO/WebP 伪装成 .png 文件。 */
    private fun decodeBoundedPng(input: InputStream): ByteArray? {
        val source = readBounded(input, MAX_SOURCE_BYTES) ?: return null
        // bounds-only 解码不分配像素缓冲，先拒绝异常大的图像声明。
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(source, 0, source.size, bounds)
        if (bounds.outWidth !in 1..MAX_SOURCE_EDGE || bounds.outHeight !in 1..MAX_SOURCE_EDGE) return null

        var sample = 1
        // 采样阶段就压位图解码尺寸，避免先分配整张大图再缩放的峰值。
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > OUTPUT_EDGE_PX * 2) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            source,
            0,
            source.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: return null
        // 解码与缩放各自持有位图，两个分支都必须释放原生像素内存。
        // 已经足够小的图像复用同一 Bitmap，避免 finally 重复回收。
        return try {
            val scaled = if (maxOf(decoded.width, decoded.height) > OUTPUT_EDGE_PX) {
                val ratio = OUTPUT_EDGE_PX.toFloat() / maxOf(decoded.width, decoded.height)
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * ratio).toInt().coerceAtLeast(1),
                    (decoded.height * ratio).toInt().coerceAtLeast(1),
                    true,
                )
            } else {
                decoded
            }
            try {
                ByteArrayOutputStream().use { output ->
                    if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, output)) return null
                    output.toByteArray().takeIf { it.size in 1..MAX_OUTPUT_BYTES }
                }
            } finally {
                if (scaled !== decoded) scaled.recycle()
            }
        } finally {
            decoded.recycle()
        }
    }

    private fun readBounded(input: InputStream, limit: Int): ByteArray? {
        // Content-Length 可缺失或伪造，流式读取仍以 limit 作硬上限。
        val output = ByteArrayOutputStream(minOf(limit, 16 * 1024))
        val buffer = ByteArray(8 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read < 0) return output.toByteArray()
            if (read == 0 || output.size() + read > limit) return null
            output.write(buffer, 0, read)
        }
    }

    companion object {
        private const val DEFAULT_TIMEOUT_MS = 3_000
        private const val MAX_REDIRECTS = 3
        private const val MAX_SOURCE_BYTES = 512 * 1024
        private const val MAX_OUTPUT_BYTES = 128 * 1024
        private const val MAX_SOURCE_EDGE = 2_048
        private const val OUTPUT_EDGE_PX = 64
    }
}
