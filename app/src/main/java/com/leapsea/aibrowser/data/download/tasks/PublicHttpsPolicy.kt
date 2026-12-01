package com.leapsea.aibrowser.data.download.tasks

import com.leapsea.aibrowser.data.network.PublicAddressPolicy
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.InetAddress
import java.util.Locale

/**
 * 公开 HTTPS 下载的统一入口策略。URL 会被规范化并去除 fragment；query 原样参与请求，
 * 但整个结果只允许交给任务仓储，不能进入日志、异常文本或 WorkManager Data。
 */
object PublicHttpsPolicy {
    const val MAX_URL_LENGTH = 8_192

    /**
     * trim 后先限制长度与控制字符，再交给 HttpUrl 做严格结构解析。
     * fragment 不参与 HTTP 请求且可能包含敏感客户端状态，因此规范化时移除。
     */
    fun canonicalize(raw: String): String {
        val trimmed = raw.trim()
        require(trimmed.length <= MAX_URL_LENGTH) { "下载链接过长" }
        require(trimmed.none(::isAsciiControl)) { "下载链接包含控制字符" }
        val parsed = trimmed.toHttpUrlOrNull() ?: throw IllegalArgumentException("下载链接无效")
        require(parsed.scheme == "https" && parsed.username.isEmpty() && parsed.password.isEmpty()) {
            "只允许不含用户信息的 HTTPS 链接"
        }
        requireHostNameAllowed(parsed.host)
        literalAddress(parsed.host)?.let(::requirePublicAddress)
        return parsed.newBuilder().fragment(null).build().toString()
    }

    /**
     * relative Location 只能相对当前已验证 URL 解析，随后完整重跑初始策略。
     * HTTPS 降级、userinfo 和私网字面量都会在发出下一跳前失败。
     */
    fun redirect(current: HttpUrl, location: String): HttpUrl {
        require(location.length <= MAX_URL_LENGTH && location.none(::isAsciiControl)) {
            "下载重定向地址无效"
        }
        val resolved = current.resolve(location) ?: throw IllegalArgumentException("下载重定向地址无效")
        return canonicalize(resolved.toString()).toHttpUrlOrNull()
            ?: throw IllegalArgumentException("下载重定向地址无效")
    }

    // 网络地址判断在匿名图标与下载之间共享，URL 用途限制仍由各自入口负责。
    fun requireAllPublic(addresses: List<InetAddress>): List<InetAddress> = PublicAddressPolicy.requireAllPublic(addresses)
    fun requirePublicAddress(address: InetAddress) = PublicAddressPolicy.requirePublicAddress(address)

    private fun requireHostNameAllowed(host: String) {
        // 去除尾点后判断 localhost/.local，避免绝对域名形式绕过后缀检查。
        val normalized = host.lowercase(Locale.ROOT).trimEnd('.')
        require(normalized != "localhost" && !normalized.endsWith(".localhost")) { "禁止本机域名" }
        require(normalized != "local" && !normalized.endsWith(".local")) { "禁止本地域名" }
    }

    private fun literalAddress(host: String): InetAddress? {
        // 只有显式 IP 字面量才在此解析；普通域名必须留给受过滤的 OkHttp Dns。
        val looksIpv4 = host.all { it.isDigit() || it == '.' } && host.contains('.')
        val looksIpv6 = host.contains(':')
        return if (looksIpv4 || looksIpv6) runCatching { InetAddress.getByName(host) }.getOrNull() else null
    }

    /** CR/LF/NUL 等字符在进入解析器前拒绝，阻断请求行与头部边界混淆。 */
    private fun isAsciiControl(char: Char): Boolean = char.code in 0..31 || char.code == 127
}
