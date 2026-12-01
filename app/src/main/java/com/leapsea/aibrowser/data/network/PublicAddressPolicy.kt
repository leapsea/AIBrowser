package com.leapsea.aibrowser.data.network

import java.net.InetAddress
import java.net.Inet4Address
import java.net.Inet6Address

/** 匿名后台抓取共用的公网地址策略；不挂到正常 WebView 导航，保留用户访问局域网的能力。 */
object PublicAddressPolicy {
    /** DNS 的一个候选落入保留地址就拒绝整次解析，避免混合答案被用于重绑定。 */
    fun requireAllPublic(addresses: List<InetAddress>): List<InetAddress> {
        // 空答案与任一拒绝地址都整体失败，调用方不能在异常后回退系统默认 DNS。
        require(addresses.isNotEmpty()) { "域名没有可用地址" }
        // 返回前验证全部候选，不能允许连接层从未审查的备用地址重试。
        addresses.forEach(::requirePublicAddress)
        return addresses
    }

    /**
     * Java 的 local/siteLocal 快速属性之后，仍执行 IANA 特殊网段显式判断。
     * 未识别地址族失败关闭，不能因未来平台类型而默认放行。
     */
    fun requirePublicAddress(address: InetAddress) {
        require(!address.isAnyLocalAddress && !address.isLoopbackAddress) { "禁止本机地址" }
        require(!address.isLinkLocalAddress && !address.isSiteLocalAddress) { "禁止私有地址" }
        require(!address.isMulticastAddress) { "禁止组播地址" }
        when (address) {
            is Inet4Address -> requirePublicIpv4(address.address)
            is Inet6Address -> requirePublicIpv6(address.address)
            else -> throw IllegalArgumentException("不支持的网络地址")
        }
    }

    private fun requirePublicIpv4(bytes: ByteArray) {
        // CGNAT、基准测试、文档与协议保留网段和 RFC1918 一并拒绝。
        val a = bytes[0].toInt() and 0xff
        val b = bytes[1].toInt() and 0xff
        val c = bytes[2].toInt() and 0xff
        val forbidden = a == 0 || a == 10 || a == 127 || a >= 224 ||
            (a == 100 && b in 64..127) || (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) || (a == 192 && b == 168) ||
            (a == 192 && b == 0) || (a == 192 && b == 88 && c == 99) ||
            (a == 198 && b in setOf(18, 19)) || (a == 198 && b == 51 && c == 100) ||
            (a == 203 && b == 0 && c == 113)
        require(!forbidden) { "禁止私有或保留 IPv4 地址" }
    }

    private fun requirePublicIpv6(bytes: ByteArray) {
        // 映射地址先还原 IPv4 检查；普通地址只接受排除特殊块后的 2000::/3。
        val first = bytes[0].toInt() and 0xff
        val second = bytes[1].toInt() and 0xff
        val documentation = first == 0x20 && second == 0x01 &&
            (bytes[2].toInt() and 0xff) == 0x0d && (bytes[3].toInt() and 0xff) == 0xb8
        val uniqueLocal = first and 0xfe == 0xfc
        val discardOnly = first == 0x01 && bytes.sliceArray(1..7).all { it == 0.toByte() }
        val localTranslation = first == 0x00 && second == 0x64 &&
            (bytes[2].toInt() and 0xff) == 0xff && (bytes[3].toInt() and 0xff) == 0x9b &&
            (bytes[4].toInt() and 0xff) == 0x00 && (bytes[5].toInt() and 0xff) == 0x01
        val mapped = bytes.take(10).all { it == 0.toByte() } &&
            bytes[10] == 0xff.toByte() && bytes[11] == 0xff.toByte()
        if (mapped) {
            // IPv4-mapped IPv6 复用完整 IPv4 保留网段表，不能仅按 IPv6 前缀判断。
            requirePublicIpv4(bytes.copyOfRange(12, 16))
            return
        }
        // 普通下载端点只接受 2000::/3 全球单播；协议保留块与 6to4 一律保守拒绝。
        val globalUnicast = first and 0xe0 == 0x20
        val ietfProtocolBlock = first == 0x20 && second == 0x01 && (bytes[2].toInt() and 0xff) <= 0x01
        val sixToFour = first == 0x20 && second == 0x02
        // 转换协议块可能把嵌入的私网 IPv4 交给中继，因此本产品选择全部拒绝。
        require(globalUnicast && !documentation && !uniqueLocal && !discardOnly && !localTranslation &&
            !ietfProtocolBlock && !sixToFour
        ) { "禁止私有或保留 IPv6 地址" }
    }

    /** OkHttp 对 IP 字面量可绕过 Dns，因此入口还必须验证规范化后的 host。 */
    fun requireLiteralIfPresent(host: String) {
        if (host.contains(':') || host.all { it.isDigit() || it == '.' }) {
            requirePublicAddress(InetAddress.getByName(host))
        }
    }
}
