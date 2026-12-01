package com.leapsea.aibrowser.domain.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class AddressBarActionPolicyTest {
    @Test
    fun `reload accepts trim scheme host case and default port equivalents`() {
        // 用户重新输入同一地址不应产生额外历史记录；大小写和默认端口不是页面差异。
        assertEquals(
            AddressBarActionPolicy.Action.RELOAD,
            AddressBarActionPolicy.action(" HTTPS://EXAMPLE.COM:443/path ", "https://example.com/path"),
        )
        // 默认端口规范化后与未显式端口的当前页等价。
        assertEquals(
            AddressBarActionPolicy.Action.RELOAD,
            AddressBarActionPolicy.action("http://EXAMPLE.com:80", "HTTP://example.COM"),
        )
    }

    @Test
    fun `direct addresses preserve path query fragment and normalize scheme`() {
        // 路径、query 与 fragment 都可能决定页面内容，不能因为主机合法而丢弃。
        val current = "https://example.com/path?q=one#top"
        listOf(
            "https://example.com/other?q=one#top",
            "https://example.com/path?q=two#top",
            "https://example.com/path?q=one#bottom",
            "example.com",
            "127.0.0.1:8080/path",
            "[2001:db8::1]:8443/health",
            "localhost:3000/app",
            "https://appassets.androidplatform.net/assets/home/index.html",
        ).forEach { input ->
            assertEquals(
                AddressBarActionPolicy.Action.GO,
                AddressBarActionPolicy.action(input, current),
            )
        }
        // 无 scheme 的目标强制使用 HTTPS；加载层无需再重复推测协议。
        assertEquals("https://example.com/path?q=one#top", AddressBarActionPolicy.directUrl("example.com/path?q=one#top"))
        // 国际化域名先转换为 ASCII，确保 WebView 接收的 URL 与比较键一致。
        assertEquals("https://xn--fsqu00a.xn--0zwm56d/", AddressBarActionPolicy.directUrl("例子.测试"))
        assertEquals(AddressBarActionPolicy.Action.GO, AddressBarActionPolicy.action(current, "about:blank"))
        assertEquals(
            AddressBarActionPolicy.Action.GO,
            AddressBarActionPolicy.action(
                input = "https://appassets.androidplatform.net/assets/home/index.html",
                currentUrl = "https://appassets.androidplatform.net/assets/home/index.html",
                currentPageInternal = true,
            ),
        )
    }

    @Test
    fun `search handles prose and invalid address syntax without network lookup`() {
        // “正常域名”只定义为本地可验证的语法，测试不依赖 DNS、TLD 列表或网络状态。
        // 非 HTTP(S) 协议不能被地址栏直达，避免绕过外部跳转确认流程。
        // 用户名形式和异常端口看似像 URL，但都必须回退为普通搜索词。
        val searches = listOf(
            "kotlin flows",
            "example..com",
            "user@example.com",
            "https://example.com:99999",
            "https://example.com:bad",
            "https://example.com:",
            "https://example.com:/path",
            "example.com:",
            "example.com:0",
            "ftp://example.com",
            "http://user@example.com",
            "192.168.1.999",
            "singlelabel",
        )
        searches.forEach { input ->
            // 动作与规范化结果共同锁定，避免 UI 显示搜索却意外加载半合法地址。
            assertEquals(AddressBarActionPolicy.Action.SEARCH, AddressBarActionPolicy.action(input, "https://example.com"))
            assertEquals(null, AddressBarActionPolicy.directUrl(input))
        }
        // 空输入没有查询意图，也不能退化成刷新当前页面。
        assertEquals(AddressBarActionPolicy.Action.DISABLED, AddressBarActionPolicy.action("  ", "https://example.com"))
    }

    @Test
    fun `fqdn root dot and empty HTTP path normalize before reload comparison`() {
        // WebView 通常返回带 / 的根路径；策略必须先统一这一表示才不会把同一页误判为 Go。
        assertEquals("https://example.com/", AddressBarActionPolicy.directUrl("example.com"))
        assertEquals("https://example.com/", AddressBarActionPolicy.directUrl("example.com."))
        assertEquals(
            AddressBarActionPolicy.Action.RELOAD,
            AddressBarActionPolicy.action("example.com", "https://example.com/"),
        )
        // 单个根点合法，多个连续点仍包含中间空 label，不能以兼容性为由放宽。
        assertEquals(AddressBarActionPolicy.Action.GO, AddressBarActionPolicy.action("example.com.", null))
        assertEquals(AddressBarActionPolicy.Action.SEARCH, AddressBarActionPolicy.action("example.com..", null))
    }

    @Test
    fun `query context reloads unchanged text and searches edits without replacing real url`() {
        // 策略只决定 chrome 行为；查询词不能替换浏览器实际保存的搜索 URL。
        // 未改 query 的刷新继续针对真实当前页，而不是把 query 当作 URL 重新导航。
        // 搜索结果页中的另一个合法地址仍优先直达，而不是把 URL 当作搜索关键字。
        assertEquals(
            AddressBarActionPolicy.Action.RELOAD,
            AddressBarActionPolicy.action("kotlin", "https://search.test/?q=kotlin", "kotlin"),
        )
        assertEquals(
            AddressBarActionPolicy.Action.SEARCH,
            AddressBarActionPolicy.action("kotlin flows", "https://search.test/?q=kotlin", "kotlin"),
        )
        // 编辑 query 后必须重新构建搜索 URL，但不会直接替换当前 Tab 的会话 URL。
        assertEquals(
            AddressBarActionPolicy.Action.GO,
            AddressBarActionPolicy.action("https://example.test", "https://search.test/?q=kotlin", "kotlin"),
        )
        // 绝对 URL 始终优先于搜索上下文，用户可从结果页直接跳转离开。
    }
}
