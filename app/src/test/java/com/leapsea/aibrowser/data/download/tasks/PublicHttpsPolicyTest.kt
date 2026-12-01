package com.leapsea.aibrowser.data.download.tasks

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.net.InetAddress

class PublicHttpsPolicyTest {
    @Test
    fun `canonical URL keeps query but removes fragment`() {
        // query 是服务端资源身份的一部分必须保留，fragment 只属于客户端应移除。
        val result = PublicHttpsPolicy.canonicalize("  https://example.com/file?q=one#secret  ")

        assertEquals("https://example.com/file?q=one", result)
    }

    @Test
    fun `rejects non HTTPS credentials control chars and local domains`() {
        // 四类拒绝条件覆盖 Provider 初始输入，重定向会复用同一 canonicalize。
        listOf(
            "http://example.com/a",
            "https://user@example.com/a",
            "https://example.com/a\u0000b",
            "https://localhost/a",
            "https://printer.local/a",
        ).forEach { value ->
            // 每个值独立调用，确保某类异常不会短路后续拒绝样例。
            assertThrows(IllegalArgumentException::class.java) { PublicHttpsPolicy.canonicalize(value) }
        }
    }

    @Test
    fun `rejects private mapped and reserved literal addresses`() {
        // 字面量在发起 DNS 前拒绝，阻断 localhost、容器网段和云元数据常见绕过。
        listOf(
            "https://127.0.0.1/a",
            "https://10.0.0.1/a",
            "https://169.254.169.254/a",
            "https://192.168.1.1/a",
            "https://100.64.0.1/a",
            "https://[::1]/a",
            "https://[fc00::1]/a",
            "https://[64:ff9b::a00:1]/a",
            "https://[2002:0a00:0001::1]/a",
            "https://[2001:0000:4136:e378:8000:63bf:3fff:fdd2]/a",
            "https://[::ffff:10.0.0.1]/a",
            "https://192.0.2.1/a",
        ).forEach { value ->
            // 映射/转换地址与普通私网字面量共享同一拒绝断言。
            assertThrows(IllegalArgumentException::class.java) { PublicHttpsPolicy.canonicalize(value) }
        }
    }

    @Test
    fun `accepts representative public literal addresses`() {
        // IPv4 与 2000::/3 IPv6 各提供一个已知全球单播正例，防止策略过度全拒绝。
        assertEquals("https://8.8.8.8/a", PublicHttpsPolicy.canonicalize("https://8.8.8.8/a"))
        assertEquals("https://[2606:4700:4700::1111]/a", PublicHttpsPolicy.canonicalize("https://[2606:4700:4700::1111]/a"))
    }

    @Test
    fun `mixed public and private DNS answer rejects entire lookup`() {
        // 不允许过滤掉私网后仅返回公网，否则 DNS 重绑定可利用连接重试改变选择。
        val addresses = listOf(InetAddress.getByName("8.8.8.8"), InetAddress.getByName("10.0.0.1"))

        assertThrows(IllegalArgumentException::class.java) { PublicHttpsPolicy.requireAllPublic(addresses) }
        // 策略不得返回只含 8.8.8.8 的过滤子集，否则连接重试仍可能改变解析语义。
    }

    @Test
    fun `redirect resolves relative path and revalidates target`() {
        // relative Location 使用当前目录语义，随后仍去 fragment 并保留 query。
        val current = "https://example.com/a/file".toHttpUrl()
        assertEquals("https://example.com/b?q=1", PublicHttpsPolicy.redirect(current, "../b?q=1#x").toString())

        // 跨站本身允许，但目的地址仍必须是公网 HTTPS；私网跳转不能绕过初始检查。
        assertThrows(IllegalArgumentException::class.java) {
            // Location 的私网 host 在创建下一条 Request 之前被拒绝，不依赖真实联网结果。
            PublicHttpsPolicy.redirect(current, "https://127.0.0.1/admin")
        }
    }

    @Test
    fun `enforces exact URL length boundary`() {
        // 使用纯 ASCII path 使输入长度与规范化输出长度一致，避免百分号编码干扰边界。
        val prefix = "https://example.com/"
        val exact = prefix + "a".repeat(PublicHttpsPolicy.MAX_URL_LENGTH - prefix.length)
        assertEquals(PublicHttpsPolicy.MAX_URL_LENGTH, PublicHttpsPolicy.canonicalize(exact).length)

        assertThrows(IllegalArgumentException::class.java) { PublicHttpsPolicy.canonicalize(exact + "b") }
        // 超出一字符即失败，验证条件是 <=8192 而不是易错的 <8192。
    }
}
