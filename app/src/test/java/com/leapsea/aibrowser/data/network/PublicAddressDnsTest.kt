package com.leapsea.aibrowser.data.network

import okhttp3.Dns
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.UnknownHostException

/** 解析器输入由测试注入，不访问网络；验证检查后交付的就是同一次解析的地址。 */
class PublicAddressDnsTest {
    @Test fun returnsTheCheckedAnswerWithoutASecondResolution() {
        // 使用固定字节构造公网地址，测试不进行真实 DNS 查询。
        var lookups = 0
        val address = InetAddress.getByAddress(byteArrayOf(8, 8, 8, 8))
        val dns = PublicAddressDns(object : Dns {
            override fun lookup(hostname: String): List<InetAddress> { lookups++; return listOf(address) }
        })
        // 对象身份也相同，证明校验结果没有被第二次解析答案替换。
        assertSame(address, dns.lookup("example.test").single())
        // 若恢复成预检查加建连两次解析，此处会暴露多余解析调用。
        assertEquals(1, lookups)
    }

    @Test(expected = UnknownHostException::class)
    fun mixedPublicAndLoopbackAnswerIsRejected() {
        // 混合结果整体拒绝，不能从候选里只挑一个公网地址。
        PublicAddressDns(object : Dns {
            override fun lookup(hostname: String) = listOf(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("127.0.0.1"))
        })
            .lookup("example.test")
    }

    @Test(expected = IllegalArgumentException::class)
    fun literalAddressCannotBypassTheDnsGate() {
        // IP 字面量可被 OkHttp 直接建连，因此入口校验不能只依赖 Dns。
        PublicAddressPolicy.requireLiteralIfPresent("127.0.0.1")
    }
}
