package com.leapsea.aibrowser.domain.search

import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

/**
 * 将搜索引擎的点击统计跳转地址还原为目标网站地址。
 * 只处理目标地址明文或可逆编码在跳转 URL 内的格式；百度、搜狗、360 的加密跳转无法本地解码，
 * 由结果页注入脚本从 DOM 属性中取真实地址。
 */
object SearchRedirectUnwrapPolicy {
    private val googleHost = Regex("""^(www\.)?google\.(com|[a-z]{2}|com\.[a-z]{2}|co\.[a-z]{2})$""")

    /** 返回可直达的 http(s) 目标地址；不是已知跳转格式或解码结果不可信时返回 null。 */
    fun unwrap(url: String): String? {
        val uri = runCatching { URI(url) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val path = uri.rawPath.orEmpty()
        val params = queryParameters(uri.rawQuery)
        val target = when {
            googleHost.matches(host) && path == "/url" -> params["q"] ?: params["url"]
            isHost(host, "bing.com") && path == "/ck/a" -> params["u"]?.let(::decodeBingTarget)
            isHost(host, "duckduckgo.com") && path == "/l/" -> params["uddg"]
            else -> null
        }
        return target?.takeIf(::isHttpUrl)
    }

    private fun isHost(host: String, domain: String): Boolean =
        host == domain || host.endsWith(".$domain")

    /** Bing 的 u 参数为 "a1" 前缀加 base64url 编码的目标地址。 */
    private fun decodeBingTarget(value: String): String? {
        if (!value.startsWith("a1")) return null
        return runCatching {
            String(Base64.getUrlDecoder().decode(value.substring(2).trimEnd('=')), StandardCharsets.UTF_8)
        }.getOrNull()
    }

    private fun queryParameters(rawQuery: String?): Map<String, String> {
        if (rawQuery.isNullOrEmpty()) return emptyMap()
        val result = mutableMapOf<String, String>()
        rawQuery.split('&').forEach { pair ->
            val key = pair.substringBefore('=')
            if (key.isEmpty() || key in result) return@forEach
            val value = pair.substringAfter('=', "")
            result[key] = runCatching { URLDecoder.decode(value, StandardCharsets.UTF_8.name()) }.getOrDefault(value)
        }
        return result
    }

    private fun isHttpUrl(value: String): Boolean {
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        return (scheme == "http" || scheme == "https") && !uri.host.isNullOrBlank()
    }
}
