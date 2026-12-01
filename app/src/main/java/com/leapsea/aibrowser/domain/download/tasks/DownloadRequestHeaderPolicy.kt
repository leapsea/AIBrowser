package com.leapsea.aibrowser.domain.download.tasks

import java.util.Locale

/**
 * 下载任务请求头的公开输入边界。除了限制大小和换行注入，还会拒绝必须由
 * HTTP 引擎生成的逐跳头，避免调用方破坏 Range、长度或连接语义。
 */
object DownloadRequestHeaderPolicy {
    private const val MAX_HEADER_COUNT = 24
    private const val MAX_NAME_LENGTH = 64
    private const val MAX_VALUE_LENGTH = 8 * 1024
    private const val MAX_TOTAL_VALUE_LENGTH = 24 * 1024
    private val headerName = Regex("^[!#-'*+\\-.0-9A-Z^-z|~]+$")
    private val reservedNames = setOf(
        "host", "connection", "content-length", "transfer-encoding", "range", "if-range",
        "accept-encoding", "proxy-authorization", "proxy-connection", "te", "trailer", "upgrade",
    )
    private val crossOriginAllowed = setOf("user-agent", "accept", "accept-language")

    fun normalize(cookie: String?, headers: Map<String, String>): Map<String, String> {
        require(headers.size <= MAX_HEADER_COUNT) { "请求头数量过多" }
        val result = linkedMapOf<String, String>()
        headers.forEach { (rawName, rawValue) ->
            val name = rawName.trim()
            val value = rawValue.trim()
            require(name.length in 1..MAX_NAME_LENGTH && headerName.matches(name)) { "请求头名无效" }
            require(name.lowercase(Locale.ROOT) !in reservedNames) { "请求头 $name 由下载引擎管理" }
            require(value.length <= MAX_VALUE_LENGTH && value.none(::isForbiddenValueCharacter)) { "请求头值无效" }
            val previous = result.keys.firstOrNull { it.equals(name, ignoreCase = true) }
            if (previous != null) result.remove(previous)
            result[name] = value
        }
        cookie?.trim()?.takeIf(String::isNotBlank)?.let { value ->
            require(value.length <= MAX_VALUE_LENGTH && value.none(::isForbiddenValueCharacter)) { "Cookie 无效" }
            val previous = result.keys.firstOrNull { it.equals("Cookie", ignoreCase = true) }
            if (previous != null) result.remove(previous)
            result["Cookie"] = value
        }
        require(result.size <= MAX_HEADER_COUNT) { "请求头数量过多" }
        require(result.values.sumOf(String::length) <= MAX_TOTAL_VALUE_LENGTH) { "请求头内容过大" }
        return result.toMap()
    }

    /**
     * WebView/OkHttp 的实际请求头包含 Accept-Encoding、Range 等传输层字段。
     * 网络日志转下载时只快照调用方可公开填写的部分，遇到不合法字段直接丢弃，
     * 不能因为一个由引擎自动生成的 Header 让整个下载任务创建失败。
     */
    fun normalizeObserved(headers: Map<String, String>): Map<String, String> {
        val result = linkedMapOf<String, String>()
        headers.entries.forEach { (name, value) ->
            if (result.size >= MAX_HEADER_COUNT) return@forEach
            runCatching { normalize(cookie = null, headers = mapOf(name to value)) }
                .getOrNull()
                ?.forEach { (normalizedName, normalizedValue) ->
                    val previous = result.keys.firstOrNull { it.equals(normalizedName, ignoreCase = true) }
                    if (previous != null) result.remove(previous)
                    if (result.values.sumOf(String::length) + normalizedValue.length <= MAX_TOTAL_VALUE_LENGTH) {
                        result[normalizedName] = normalizedValue
                    }
                }
        }
        return result.toMap()
    }

    /**
     * 页面请求头快照转下载任务：先丢弃引擎管理的字段，再合入点击下载时读取的 Cookie。
     * Cookie 不合法时退回不带 Cookie 的快照，而不是让整个下载失败。
     */
    fun forDownload(observed: Map<String, String>, cookie: String?): Map<String, String> {
        val normalized = normalizeObserved(observed)
        return runCatching { normalize(cookie, normalized) }.getOrDefault(normalized)
    }

    /** 跨域跳转不携带 Cookie、Authorization 或自定义授权头。 */
    fun forRedirect(headers: Map<String, String>, sameOrigin: Boolean): Map<String, String> =
        if (sameOrigin) headers else headers.filterKeys { it.lowercase(Locale.ROOT) in crossOriginAllowed }

    private fun isForbiddenValueCharacter(value: Char): Boolean = value == '\r' || value == '\n' || value == '\u0000'
}
