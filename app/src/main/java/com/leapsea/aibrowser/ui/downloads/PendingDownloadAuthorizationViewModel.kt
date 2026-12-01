package com.leapsea.aibrowser.ui.downloads

import androidx.lifecycle.ViewModel
import java.net.URI
import java.util.Locale

/**
 * 外部入口（网页链接、网络日志）随草稿带来的请求头快照，可能含 Cookie、Referer 等认证参数。
 *
 * 快照只属于带来它的那一个下载链接：按完整 URL（忽略片段）绑定，而不是按站点绑定，
 * 用户改了链接或另起一个同站任务时都拿不到这份授权；对话被取消后立即丢弃。
 * 只跨 Activity 配置变更保留，不写 SavedState、Intent 或全局设置。
 */
class PendingDownloadAuthorizationViewModel : ViewModel() {
    private var sourceUrl: String? = null
    private var headers: Map<String, String> = emptyMap()

    fun set(url: String, requestHeaders: Map<String, String>) {
        // 防御性复制确保调用方后续修改 WebView Header map 不会污染草稿。
        sourceUrl = canonical(url)
        headers = requestHeaders.toMap()
    }

    /** 只有提交的链接与草稿来源完全一致时才携带原请求头。 */
    fun headersFor(url: String): Map<String, String> =
        headers.takeIf { sourceUrl != null && sourceUrl == canonical(url) }?.toMap().orEmpty()

    fun clear() {
        sourceUrl = null
        headers = emptyMap()
    }

    // 协议与主机不区分大小写、默认端口可省略、片段不发往服务器，其余部分必须逐字一致。
    private fun canonical(rawUrl: String): String? = runCatching {
        val uri = URI(rawUrl.trim())
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val port = uri.port.takeIf { it >= 0 && it != defaultPort(scheme) }?.let { ":$it" }.orEmpty()
        val path = uri.rawPath.orEmpty().ifEmpty { "/" }
        val query = uri.rawQuery?.let { "?$it" }.orEmpty()
        "$scheme://$host$port$path$query"
    }.getOrNull()

    private fun defaultPort(scheme: String): Int = if (scheme == "http") 80 else 443
}
