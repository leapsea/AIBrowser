package com.leapsea.aibrowser.data.network

import okhttp3.Dns
import java.net.InetAddress
import java.net.UnknownHostException

/**
 * 检查的地址列表直接交给 OkHttp 建立连接，禁止“预检查后再用系统 DNS 重解析”。
 * 调用方同时关闭代理和自动重定向；地址拒绝不能降级回普通解析器。
 */
class PublicAddressDns(
    private val delegate: Dns = Dns.SYSTEM,
    private val rejection: (Exception) -> Exception = { UnknownHostException("域名地址被安全策略拒绝").apply { initCause(it) } },
) : Dns {
    override fun lookup(hostname: String): List<InetAddress> = try {
        PublicAddressPolicy.requireAllPublic(delegate.lookup(hostname))
    } catch (error: Exception) {
        // 异常摘要不嵌入主机名，具体调用方决定其用户可见错误分类。
        throw rejection(error)
    }
}
