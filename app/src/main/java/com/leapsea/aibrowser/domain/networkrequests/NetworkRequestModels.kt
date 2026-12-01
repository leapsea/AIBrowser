package com.leapsea.aibrowser.domain.networkrequests

import com.leapsea.aibrowser.domain.network.RegistrableDomainPolicy
import java.net.URI
import java.net.URLDecoder
import java.util.Locale

enum class NetworkResourceType {
    // 这些类型是资源语义而非传输协议类型，同一 HTTP GET 只归入一类。
    DOCUMENT,
    SCRIPT,
    STYLESHEET,
    IMAGE,
    FONT,
    AUDIO,
    VIDEO,
    PLAYLIST,
    // fetch/XHR 等由脚本发起的接口请求；正文可能是 JSON、文本或二进制。
    XHR,
    OTHER,
}

data class NetworkRequestBlock(
    // 只保留本地规则标识，不记录页面内容或请求 Header。
    val pluginId: String,
    val ruleId: String,
)

data class NetworkRequestRecord(
    // ID 只在当前进程的审计仓库内有意义，不作为可持久化业务标识。
    val id: Long,
    val url: String,
    val method: String,
    val mainFrame: Boolean,
    val capturedAtEpochMs: Long,
    val resourceType: NetworkResourceType,
    val blockedBy: NetworkRequestBlock? = null,
)

/**
 * 详情页使用的完整快照：请求参数来自 URL query，请求头已按展示策略脱敏。
 * 网络日志只记录请求侧信息，不接管、不缓存任何响应；原始 Header 只留在仓库内存中，供用户主动下载时使用。
 */
data class NetworkRequestDetail(
    val record: NetworkRequestRecord,
    val queryParameters: List<Pair<String, String>>,
    val requestHeaders: List<Pair<String, String>>,
)

interface NetworkRequestRepository {
    // Repository 只暴露 Tab 范围的记录与正文，不暴露 cacheDir 物理路径。
    fun beginPage(tabId: String, url: String)
    fun record(
        tabId: String,
        url: String,
        method: String,
        mainFrame: Boolean,
        mediaTypeHint: String? = null,
        resourceTypeHint: NetworkResourceType? = null,
        requestHeaders: Map<String, String> = emptyMap(),
        blockedBy: NetworkRequestBlock? = null,
    ): Long?
    fun list(tabId: String): List<NetworkRequestRecord>
    fun find(tabId: String, requestId: Long): NetworkRequestRecord?
    /** 仅在用户点击下载时返回当时请求快照，列表和预览都不可见。 */
    fun requestHeadersForDownload(tabId: String, requestId: Long): Map<String, String> = emptyMap()
    fun clear(tabId: String)

    /** Tab 关闭时调用：除记录外还要撤销该 Tab 的记录响应开关等运行态。 */
    fun releaseTab(tabId: String) = clear(tabId)

    /** 详情页快照；默认实现只给出 URL 参数，便于轻量仓库与测试替身复用。 */
    fun detail(tabId: String, requestId: Long): NetworkRequestDetail? = find(tabId, requestId)?.let { record ->
        NetworkRequestDetail(
            record = record,
            queryParameters = NetworkRequestQueryPolicy.parameters(record.url),
            requestHeaders = emptyList(),
        )
    }
}

/**
 * 从记录 URL 中拆出请求参数，保留原始顺序与重复键，值做一次百分号解码以便阅读。
 * 解码失败时保留原文，避免丢失可疑参数的真实形态。
 */
object NetworkRequestQueryPolicy {
    fun parameters(url: String): List<Pair<String, String>> {
        val rawQuery = runCatching { URI(url).rawQuery }.getOrNull()
            ?: url.substringAfter('?', "").substringBefore('#').takeIf(String::isNotEmpty)
            ?: return emptyList()
        return rawQuery.split('&').filter(String::isNotEmpty).map { pair ->
            decode(pair.substringBefore('=')) to decode(pair.substringAfter('=', ""))
        }
    }

    private fun decode(value: String): String =
        runCatching { URLDecoder.decode(value, Charsets.UTF_8.name()) }.getOrDefault(value)
}

/**
 * 详情页展示 Header 时隐藏会话凭据：Cookie/Authorization 只显示长度，不显示内容。
 * 这样截图或复制详情不会泄露登录态，下载仍可使用仓库中的原始值。
 */
object NetworkHeaderDisplayPolicy {
    private val sensitiveHeaders = setOf(
        "cookie", "set-cookie", "authorization", "proxy-authorization", "x-csrf-token", "x-xsrf-token",
    )
    const val REDACTED_PREFIX = "••• "

    fun redact(headers: Map<String, String>): List<Pair<String, String>> = headers.entries
        .sortedBy { it.key.lowercase(Locale.ROOT) }
        .map { (name, value) ->
            name to if (name.lowercase(Locale.ROOT) in sensitiveHeaders) "$REDACTED_PREFIX${value.length}" else value
        }
}

/** 抓包请求可以携带的 Cookie 范围；SKIP 表示必须交回 Chromium 自行加载。 */
enum class NetworkCaptureCookieScope {
    FIRST_PARTY,
    NONE,
    SKIP,
}

/**
 * 记录响应模式下，应用自建请求必须与 Chromium 默认 Cookie 语义保持一致：
 * - 同站请求携带并写回该 Profile 的 Cookie；
 * - 跨站子资源不携带也不写回（WebView 默认拦截第三方 Cookie）；
 * - 跨站顶层导航交回 Chromium，因为 CookieManager 无法区分 SameSite=Strict，自建请求可能多发 Cookie。
 * Sec-Fetch-Site 由 Chromium 计算，优先于本地近似的可注册域比较。
 */
object NetworkCaptureCookiePolicy {
    fun scope(
        mainFrame: Boolean,
        requestHost: String?,
        topFrameHost: String?,
        requestHeaders: Map<String, String>,
    ): NetworkCaptureCookieScope {
        val fetchSite = requestHeaders.entries
            .firstOrNull { it.key.equals("Sec-Fetch-Site", ignoreCase = true) }
            ?.value?.trim()?.lowercase(Locale.ROOT)
        val sameSite = when (fetchSite) {
            "same-origin", "same-site" -> true
            // 地址栏直接输入或书签打开的顶层导航没有发起站点，按第一方处理。
            "none" -> mainFrame
            "cross-site" -> false
            else -> !mainFrame && RegistrableDomainPolicy.isSameSite(requestHost, topFrameHost)
        }
        return when {
            sameSite -> NetworkCaptureCookieScope.FIRST_PARTY
            mainFrame -> NetworkCaptureCookieScope.SKIP
            else -> NetworkCaptureCookieScope.NONE
        }
    }
}

/**
 * 审计 URL 保留 WebView 发起请求的原始 query，包括顺序、重复键与编码形式。
 * fragment 只参与浏览器端定位，不属于 HTTP 请求，记录前统一移除。
 */
object NetworkRequestUrlPolicy {
    fun normalizeForRecord(rawUrl: String): String? {
        val candidate = rawUrl.trim()
        val parsed = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = parsed.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        if (parsed.rawAuthority.isNullOrBlank()) return null
        // 直接裁掉 fragment，避免用 URI 组件重建时改变 query 的百分号编码或参数顺序。
        return candidate.substringBefore('#')
    }

    /** 服务器生成的重定向参数不进入审计记录，但 path 仍用于识别后续资源。 */
    fun normalizeRedirectTargetForRecord(rawUrl: String): String? =
        normalizeForRecord(rawUrl)?.substringBefore('?')
}

/**
 * WebView 的拦截回调不提供可靠响应 MIME；分类优先使用 URL path 扩展名，并可使用
 * 瞬时 Accept 提示。提示本身不进入模型；无法可靠判断的资源只出现在“全部”中。
 */
object NetworkResourceTypeClassifier {
    private val imageExtensions = setOf(
        "avif", "bmp", "gif", "ico", "jpeg", "jpg", "png", "svg", "webp",
    )
    private val audioExtensions = setOf(
        "aac", "flac", "m4a", "mp3", "oga", "ogg", "opus", "wav", "weba",
    )
    private val videoExtensions = setOf(
        "3gp", "m3u8", "m4v", "mkv", "mov", "mp4", "mpeg", "mpg", "ogv", "ts", "webm",
    )

    fun classify(url: String, mediaTypeHint: String? = null): NetworkResourceType {
        val path = runCatching { URI(url).path }.getOrNull().orEmpty()
        val extension = path.substringAfterLast('/', "")
            .substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
        val pathType = when (extension) {
            in imageExtensions -> NetworkResourceType.IMAGE
            in audioExtensions -> NetworkResourceType.AUDIO
            in videoExtensions -> NetworkResourceType.VIDEO
            else -> NetworkResourceType.OTHER
        }
        if (pathType != NetworkResourceType.OTHER) return pathType
        val normalizedHint = mediaTypeHint.orEmpty().lowercase(Locale.ROOT)
        return when {
            "image/" in normalizedHint -> NetworkResourceType.IMAGE
            "audio/" in normalizedHint -> NetworkResourceType.AUDIO
            "video/" in normalizedHint -> NetworkResourceType.VIDEO
            else -> NetworkResourceType.OTHER
        }
    }
}

/**
 * 为每个经过 shouldInterceptRequest 的请求给出资源类型，fetch/XHR 归入 [NetworkResourceType.XHR]。
 * Sec-Fetch-Dest 优先于扩展名；WebView 未附带该头时才使用 URL 路径兜底，仍无法判断的记为 OTHER。
 * WebSocket 不经过 HTTP 资源回调的正文通道，返回 null 表示不记录。
 */
object NetworkResourceAuditPolicy {
    private val documentExtensions = setOf("html", "htm", "xhtml")
    private val scriptExtensions = setOf("js", "mjs", "cjs")
    private val styleExtensions = setOf("css")
    private val fontExtensions = setOf("woff", "woff2", "ttf", "otf", "eot")
    private val playlistExtensions = setOf("m3u8")

    fun classify(
        url: String,
        mainFrame: Boolean,
        requestHeaders: Map<String, String>,
    ): NetworkResourceType? {
        // 主框架是 HTML 文档，即使 URL 没有扩展名也需进入审计。
        if (mainFrame) return NetworkResourceType.DOCUMENT
        val destination = requestHeaders.entries
            .firstOrNull { it.key.equals("Sec-Fetch-Dest", ignoreCase = true) }
            ?.value?.trim()?.lowercase(Locale.ROOT)
        val fromDestination = when (destination) {
            "document", "iframe" -> NetworkResourceType.DOCUMENT
            "script", "worker", "sharedworker", "serviceworker" -> NetworkResourceType.SCRIPT
            "style" -> NetworkResourceType.STYLESHEET
            "image" -> NetworkResourceType.IMAGE
            "font" -> NetworkResourceType.FONT
            "audio" -> NetworkResourceType.AUDIO
            "video" -> NetworkResourceType.VIDEO
            "empty" -> NetworkResourceType.XHR
            "websocket" -> return null
            else -> null
        }
        if (fromDestination != null) return fromDestination

        val extension = runCatching { URI(url).path }.getOrNull().orEmpty()
            .substringAfterLast('/', "")
            .substringAfterLast('.', "")
            .lowercase(Locale.ROOT)
        val legacyType = NetworkResourceTypeClassifier.classify(url)
        return when {
            extension in documentExtensions -> NetworkResourceType.DOCUMENT
            extension in scriptExtensions -> NetworkResourceType.SCRIPT
            extension in styleExtensions -> NetworkResourceType.STYLESHEET
            extension in fontExtensions -> NetworkResourceType.FONT
            extension in playlistExtensions -> NetworkResourceType.PLAYLIST
            legacyType != NetworkResourceType.OTHER -> legacyType
            else -> NetworkResourceType.OTHER
        }
    }

}
