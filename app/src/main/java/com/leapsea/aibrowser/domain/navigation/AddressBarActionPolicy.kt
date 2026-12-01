package com.leapsea.aibrowser.domain.navigation

import java.net.IDN
import java.net.URI
import java.util.Locale

/** 地址栏动作保持真实 URL 与临时搜索 query 分离，避免刷新和导航语义漂移。 */
object AddressBarActionPolicy {
    enum class Action { DISABLED, GO, SEARCH, RELOAD }

    /**
     * query 是短生命周期的展示上下文，不是 Tab URL。地址判断只做本地语法校验，
     * 不查询 DNS 或 TLD 列表，因此未知但结构合法的多标签域名仍按直达处理。
     */
    fun action(
        input: String,
        currentUrl: String?,
        searchQuery: String? = null,
        currentPageInternal: Boolean = false,
    ): Action {
        // 空地址既不能刷新也不能构造搜索请求，UI 应明确禁用操作。
        val trimmed = input.trim()
        if (trimmed.isBlank()) return Action.DISABLED
        val typed = normalizedUrl(trimmed)
        if (typed != null) {
            val current = normalizedUrl(currentUrl)
            return if (!currentPageInternal && typed == current) Action.RELOAD else Action.GO
        }
        // 普通页面也能搜索；搜索页仅在查询词未变化时保留刷新语义。
        return if (searchQuery != null && trimmed == searchQuery.trim()) Action.RELOAD else Action.SEARCH
    }

    /**
     * 返回已补全 scheme 且经主机、端口校验的直达 URL。调用者必须使用该结果导航，
     * 不能再自行补 https，以免动作分类与最终加载目标出现两套规则。
     */
    fun directUrl(raw: String?): String? = normalizedUrl(raw)?.displayUrl

    private fun normalizedUrl(raw: String?): NormalizedUrl? {
        val input = raw?.trim().orEmpty()
        if (input.isBlank() || input.any { it.isWhitespace() || it.code < 0x20 || it.code == 0x7f }) return null
        // 仅 scheme:// 视为显式协议；localhost:3000 仍是无 scheme 的主机端口。
        val candidate = if (SCHEME_PREFIX.find(input)?.value?.let { input.startsWith("$it//") } == true) input else "https://$input"
        val uri = runCatching { URI(candidate) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme !in HTTP_SCHEMES || uri.rawUserInfo != null || uri.rawAuthority.isNullOrBlank()) return null
        val (host, port) = hostAndPort(uri.rawAuthority) ?: return null
        if (!validHost(host)) return null
        if (port !in -1..65535) return null
        val canonicalHost = canonicalHost(host) ?: return null
        val canonicalPort = when {
            scheme == "http" && port == 80 -> -1
            scheme == "https" && port == 443 -> -1
            else -> port
        }
        // 该规范化结果同时是 RELOAD 比较键和 WebView 加载目标；尾点、默认端口与根路径
        // 必须在此阶段一次归一，不能另建仅用于比较的 key 而让实际导航产生语义分叉。
        val displayUrl = buildString {
            append(scheme).append("://").append(canonicalHost)
            if (canonicalPort >= 0) append(':').append(canonicalPort)
            // HTTP 根资源的空 path 统一为 /，使地址栏输入与 WebView 返回 URL 的语义可比较。
            append(uri.rawPath?.ifEmpty { "/" } ?: "/")
            uri.rawQuery?.let { append('?').append(it) }
            uri.rawFragment?.let { append('#').append(it) }
        }
        return NormalizedUrl(displayUrl)
    }

    /**
     * URI 对 Unicode 域名会保留 authority 但不给 host；因此必须优先解析 rawAuthority，
     * 否则 URI 对空端口的宽松 host 结果会让 "example.com:" 被错误规范化。
     * 方括号 IPv6 的端口只能出现在闭括号之后；非方括号 authority 则最多只有一个冒号。
     * 显式端口要求 1..65535 的十进制整数，避免端口 0、空端口与非数字端口进入直达流程。
     */
    private fun hostAndPort(authority: String): HostAndPort? {
        if (authority.contains('@')) return null
        if (authority.startsWith('[')) {
            val closingBracket = authority.indexOf(']')
            if (closingBracket <= 1) return null
            val host = authority.substring(0, closingBracket + 1)
            val suffix = authority.substring(closingBracket + 1)
            return when {
                suffix.isEmpty() -> HostAndPort(host, -1)
                suffix.startsWith(':') -> HostAndPort(host, explicitPort(suffix.drop(1)) ?: return null)
                else -> null
            }
        }
        if (authority.count { it == ':' } > 1) return null
        val separator = authority.indexOf(':')
        if (separator < 0) return HostAndPort(authority, -1)
        val host = authority.substring(0, separator)
        return HostAndPort(host, explicitPort(authority.substring(separator + 1)) ?: return null)
    }

    private fun explicitPort(rawPort: String): Int? {
        // toIntOrNull 单独不足以表达端口语义：0 和前导符号都不能作为网页直达端口。
        if (rawPort.isEmpty() || rawPort.any { !it.isDigit() }) return null
        return rawPort.toIntOrNull()?.takeIf { it in 1..65535 }
    }

    private fun validHost(host: String): Boolean = when {
        host.startsWith('[') && host.endsWith(']') -> true // URI 已验证方括号 IPv6 语法。
        host.equals("localhost", ignoreCase = true) -> true
        host.all { it.isDigit() || it == '.' } -> strictIpv4(host)
        else -> validDomain(host)
    }

    private fun canonicalHost(host: String): String? = when {
        host.startsWith('[') && host.endsWith(']') -> host.lowercase(Locale.ROOT)
        host.equals("localhost", ignoreCase = true) -> "localhost"
        host.all { it.isDigit() || it == '.' } -> host
        else -> runCatching {
            IDN.toASCII(trimSingleFqdnRootDot(host), IDN.USE_STD3_ASCII_RULES).lowercase(Locale.ROOT)
        }.getOrNull()
    }

    private fun strictIpv4(host: String): Boolean {
        // 不接受 URI 宽松解析的短 IPv4 形式，避免“1.2.3”被误当作可直达地址。
        val sections = host.split('.')
        return sections.size == 4 && sections.all { section ->
            section.isNotEmpty() && section.all(Char::isDigit) &&
                section.length <= 3 && section.toIntOrNull() in 0..255
        }
    }

    private fun validDomain(host: String): Boolean {
        // STD3 规则统一 ASCII 与 IDN 域名；不维护易过期的 TLD 白名单。
        // DNS 语义里的单个 FQDN 根点可省略，但连续点仍会保留空 label 并在下方拒绝。
        val ascii = runCatching { IDN.toASCII(trimSingleFqdnRootDot(host), IDN.USE_STD3_ASCII_RULES) }.getOrNull() ?: return false
        if (ascii.length !in 1..253) return false
        val labels = ascii.split('.')
        return labels.size >= 2 && labels.all { label ->
            label.length in 1..63 && DOMAIN_LABEL.matches(label)
        }
    }

    private fun trimSingleFqdnRootDot(host: String): String = host.removeSuffix(".")

    private data class NormalizedUrl(val displayUrl: String)
    private data class HostAndPort(val host: String, val port: Int)

    // 该模式只识别候选协议前缀，实际是否直达仍要求其后紧接 //。
    private val SCHEME_PREFIX = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
    private val DOMAIN_LABEL = Regex("^[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?$")
    private val HTTP_SCHEMES = setOf("http", "https")
}
