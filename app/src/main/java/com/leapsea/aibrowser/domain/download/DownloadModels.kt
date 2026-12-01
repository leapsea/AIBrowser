package com.leapsea.aibrowser.domain.download

import java.net.URI
import java.util.Locale

/**
 * 从 WebView 捕获的用户可见下载请求。Cookie 数据刻意只在内存中短暂存在：仅在应用内下载路径填充，绝不用于分享或剪贴板操作。
 */
class DownloadRequest private constructor(
    val url: URI,
    val mimeType: String?,
    val contentDisposition: String?,
    val userAgent: String?,
    val webViewCookie: String?,
) {
    companion object {
        fun fromWebView(
            url: String,
            mimeType: String?,
            contentDisposition: String?,
            userAgent: String?,
        ): DownloadRequest = DownloadRequest(
            url = DownloadUrlPolicy.requireHttpOrHttps(url),
            mimeType = mimeType?.trim()?.take(MAX_MIME_TYPE_LENGTH)?.takeIf(String::isNotEmpty),
            contentDisposition = contentDisposition?.take(MAX_CONTENT_DISPOSITION_LENGTH),
            userAgent = userAgent?.replace(CONTROL_CHARS, " ")?.trim()?.take(MAX_USER_AGENT_LENGTH),
            webViewCookie = null,
        )

        private const val MAX_CONTENT_DISPOSITION_LENGTH = 4_096
        private const val MAX_MIME_TYPE_LENGTH = 256
        private const val MAX_USER_AGENT_LENGTH = 1_024
        private const val MAX_COOKIE_LENGTH = 16 * 1024
        private val CONTROL_CHARS = Regex("[\\u0000-\\u001F\\u007F]")
    }

    /** 只有在用户选择基于 SAF 的应用内下载之后才接受 Cookie。 */
    fun withWebViewCookie(cookie: String?): DownloadRequest = DownloadRequest(
        url = url,
        mimeType = mimeType,
        contentDisposition = contentDisposition,
        userAgent = userAgent,
        webViewCookie = cookie
            ?.replace(CONTROL_CHARS, "")
            ?.trim()
            ?.take(MAX_COOKIE_LENGTH)
            ?.takeIf(String::isNotEmpty),
    )
}

/** 允许的传输方式因操作而异：应用内客户端保持默认的 HTTPS。 */
enum class DownloadUse {
    IN_APP,
    EXTERNAL_APP,
    CLIPBOARD,
}

object DownloadUrlPolicy {
    fun requireFor(use: DownloadUse, value: String): URI {
        val url = requireHttpOrHttps(value)
        if (use == DownloadUse.IN_APP && !url.scheme.equals("https", ignoreCase = true)) {
            throw IllegalArgumentException("应用内下载仅支持 HTTPS")
        }
        return url
    }

    fun requireHttpOrHttps(value: String): URI {
        val uri = runCatching { URI(value.trim()) }
            .getOrElse { throw IllegalArgumentException("下载链接无效") }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.rawUserInfo != null) {
            throw IllegalArgumentException("只允许有效的 HTTP(S) 下载链接")
        }
        return uri
    }
}

/** HTTP 适配器与 JVM 测试共用的纯重定向策略。 */
object DownloadRedirectPolicy {
    fun resolve(
        originalUrl: URI,
        currentUrl: URI,
        location: String,
        carriesWebSession: Boolean,
    ): URI {
        val candidate = runCatching { currentUrl.resolve(location) }
            .getOrElse { throw IllegalArgumentException("下载重定向地址无效") }
        val target = DownloadUrlPolicy.requireFor(DownloadUse.IN_APP, candidate.toString())
        if (carriesWebSession && !sameOrigin(originalUrl, target)) {
            throw IllegalArgumentException("已拒绝携带登录态的跨站下载重定向")
        }
        return target
    }

    fun sameOrigin(left: URI, right: URI): Boolean =
        left.scheme.equals(right.scheme, ignoreCase = true) &&
            left.host.equals(right.host, ignoreCase = true) &&
            effectivePort(left) == effectivePort(right)

    private fun effectivePort(uri: URI): Int = when {
        uri.port >= 0 -> uri.port
        uri.scheme.equals("https", ignoreCase = true) -> 443
        else -> 80
    }
}

data class DownloadResult(
    val finalUrl: URI,
    val responseMimeType: String?,
    val responseContentDisposition: String?,
    val bytesWritten: Long,
)

fun interface DownloadCancellation {
    fun isCancelled(): Boolean

    companion object {
        val None = DownloadCancellation { false }
    }
}

class DownloadCancellationSignal : DownloadCancellation {
    @Volatile
    private var cancelled = false

    override fun isCancelled(): Boolean = cancelled

    fun cancel() {
        cancelled = true
    }
}

class DownloadCancelledException : Exception("下载已取消")
