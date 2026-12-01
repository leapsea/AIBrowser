package com.leapsea.aibrowser.ui

import com.leapsea.aibrowser.domain.adblock.AdBlockSubscribeLink
import com.leapsea.aibrowser.ui.browser.BrowserWebViewRoutePolicy
import com.leapsea.aibrowser.ui.browser.BrowserWebViewRoutePolicy.NavigationRoute
import com.leapsea.aibrowser.ui.browser.BrowserWebViewRoutePolicy.ResourceRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test
import java.net.URI

/** 以行为测试锁定 WebViewClient 导航与资源分流的判定顺序，取代对回调源码片段的字符串断言。 */
class BrowserWebViewRoutePolicyTest {
    @Test
    /** 订阅确认会改变全局过滤规则，必须同时满足用户点击与当前 Tab 两个条件。 */
    fun `abp link prompts only for a user gesture on the active tab`() {
        // location 经过百分号编码，解析后必须得到规范化的 HTTPS 订阅地址与标题。
        val link = "abp:subscribe?location=https%3A%2F%2Ffilters.example%2Flist.txt&title=Example"

        assertEquals(
            NavigationRoute.ConfirmSubscription(AdBlockSubscribeLink("https://filters.example/list.txt", "Example")),
            route(link, hasUserGesture = true, isActiveTab = true),
        )
        // 非手势、后台 Tab 与无法解析的订阅都不能交给 WebView，也不能弹出确认。
        assertSame(NavigationRoute.IgnoreSubscriptionLink, route(link, hasUserGesture = false, isActiveTab = true))
        assertSame(NavigationRoute.IgnoreSubscriptionLink, route(link, hasUserGesture = true, isActiveTab = false))
        assertSame(NavigationRoute.IgnoreSubscriptionLink, route("abp:subscribe?title=missing", hasUserGesture = true))
        // scheme 比较忽略大小写，大写 ABP 同样被吞掉。
        assertSame(NavigationRoute.IgnoreSubscriptionLink, route("ABP:subscribe?location=http://x", hasUserGesture = false))
    }

    @Test
    /** 惰性参数保持原回调的短路顺序，避免无手势请求读取 Tab 状态或触发设置加载。 */
    fun `abp branch never reads active tab without gesture nor the direct link switch`() {
        var activeTabReads = 0
        var directLinkReads = 0

        // 原回调依赖短路：没有手势时不查询活动 Tab，abp 链接也不读取直达开关。
        BrowserWebViewRoutePolicy.routeNavigation(
            url = "abp:subscribe?location=https://filters.example/list.txt",
            scheme = "abp",
            host = null,
            isMainFrame = true,
            hasUserGesture = false,
            isRedirect = false,
            isActiveTab = { activeTabReads++; true },
            searchResultDirectLinksEnabled = { directLinkReads++; true },
        )

        assertEquals(0, activeTabReads)
        assertEquals(0, directLinkReads)
    }

    @Test
    /** 内部管理入口只响应首页上的真实点击，脚本或子框架不能拉起管理页。 */
    fun `search engine management entry requires main frame gesture`() {
        val url = "aibrowser://search-engines"

        assertSame(NavigationRoute.OpenSearchEngineManagement, route(url, hasUserGesture = true))
        // 不满足条件时落入非网页分支，只能走外跳校验，不会被 WebView 加载。
        assertSame(NavigationRoute.ExternalCandidate, route(url, hasUserGesture = false))
        assertSame(NavigationRoute.ExternalCandidate, route(url, isMainFrame = false, hasUserGesture = true))
        // 内部 scheme 区分大小写，与 Uri 原始 scheme 比较保持一致。
        assertSame(NavigationRoute.ExternalCandidate, route("AIBROWSER://search-engines", hasUserGesture = true))
    }

    @Test
    /** 下载 UI 只由用户在主框架点击产物链接触发，其余仍由 WebView 自行处理。 */
    fun `artifact downloads route only for main frame user gestures`() {
        // 安装包是最常见的直链产物，扩展名判定不区分 CDN 主机。
        val apk = "https://cdn.example.com/files/app-release.apk"

        assertSame(NavigationRoute.Download, route(apk, hasUserGesture = true))
        // 子框架或脚本触发的产物地址仍交给 WebView，不弹出下载 UI。
        assertSame(NavigationRoute.WebView, route(apk, isMainFrame = false, hasUserGesture = true))
        assertSame(NavigationRoute.WebView, route(apk, hasUserGesture = false))
        // 媒体与网页扩展名不属于下载产物。
        assertSame(NavigationRoute.WebView, route("https://cdn.example.com/video.mp4", hasUserGesture = true))
    }

    @Test
    /** 判定顺序固定为下载在前、跳转还原在后，两者不会互相吞掉。 */
    fun `download is checked before search redirect unwrapping`() {
        val trackedApk = "https://www.google.com/url?q=https%3A%2F%2Fexample.com%2Fa.apk"

        // 直达开关开启时，产物地址仍先进入下载判定。
        assertSame(
            NavigationRoute.Download,
            route("https://example.com/a.apk", hasUserGesture = true, directLinks = true),
        )
        // 跳转地址自身路径不是产物扩展名，因此进入直达还原，由下一次导航再判定下载。
        assertEquals(
            NavigationRoute.LoadDirectTarget("https://example.com/a.apk"),
            route(trackedApk, hasUserGesture = true, directLinks = true),
        )
    }

    @Test
    /** 直达开关只作用于主框架的首次导航，服务器重定向链不再二次改写。 */
    fun `search redirect is unwrapped only for enabled non redirect main frame navigation`() {
        // Google 点击统计跳转，q 参数为编码后的真实目标。
        val tracked = "https://www.google.com/url?q=https%3A%2F%2Fexample.com%2Fpage"

        assertEquals(
            NavigationRoute.LoadDirectTarget("https://example.com/page"),
            route(tracked, directLinks = true),
        )
        assertSame(NavigationRoute.WebView, route(tracked, directLinks = false))
        assertSame(NavigationRoute.WebView, route(tracked, directLinks = true, isRedirect = true))
        assertSame(NavigationRoute.WebView, route(tracked, directLinks = true, isMainFrame = false))
        // 不是已知跳转格式时保持原导航。
        assertSame(NavigationRoute.WebView, route("https://example.com/", directLinks = true))
    }

    @Test
    /** 非网页 scheme 一律不交给 WebView；是否真正外跳由工厂按可见性与手势再判定。 */
    fun `non web schemes become external candidates and web schemes stay in WebView`() {
        // intent: 与 tel: 都需要系统应用接管，只能进入外跳确认。
        assertSame(NavigationRoute.ExternalCandidate, route("intent://scan/#Intent;scheme=zxing;end"))
        assertSame(NavigationRoute.ExternalCandidate, route("tel:10086"))
        // scheme 缺失同样不能交给 WebView。
        assertSame(
            NavigationRoute.ExternalCandidate,
            BrowserWebViewRoutePolicy.routeNavigation(
                url = "relative/path",
                scheme = null,
                host = null,
                isMainFrame = true,
                hasUserGesture = true,
                isRedirect = false,
                isActiveTab = { true },
                searchResultDirectLinksEnabled = { false },
            ),
        )
        // 网页 scheme 比较忽略大小写，与原回调的 lowercase 判定一致。
        assertSame(NavigationRoute.WebView, route("HTTPS://example.com/"))
        assertSame(NavigationRoute.WebView, route("http://example.com/"))
    }

    @Test
    /** 内置首页主机与真实网络隔离：只有首页文档有内容，其余路径都是不缓存的 404。 */
    fun `internal home host serves only the home document`() {
        assertEquals(
            ResourceRoute.INTERNAL_HOME,
            BrowserWebViewRoutePolicy.routeResource(
                BrowserWebViewRoutePolicy.INTERNAL_HOME_URL,
                BrowserWebViewRoutePolicy.INTERNAL_HOME_HOST,
            ),
        )
        // 同主机其他路径或带查询参数的首页都按逐字比较返回 404，不回落网络。
        assertEquals(
            ResourceRoute.INTERNAL_NOT_FOUND,
            BrowserWebViewRoutePolicy.routeResource(
                "https://appassets.androidplatform.net/assets/home/other.js",
                BrowserWebViewRoutePolicy.INTERNAL_HOME_HOST,
            ),
        )
        assertEquals(
            ResourceRoute.INTERNAL_NOT_FOUND,
            BrowserWebViewRoutePolicy.routeResource(
                "${BrowserWebViewRoutePolicy.INTERNAL_HOME_URL}?v=1",
                BrowserWebViewRoutePolicy.INTERNAL_HOME_HOST,
            ),
        )
        assertEquals(ResourceRoute.NETWORK, BrowserWebViewRoutePolicy.routeResource("https://example.com/", "example.com"))
        assertEquals(ResourceRoute.NETWORK, BrowserWebViewRoutePolicy.routeResource("data:text/plain,x", null))
    }

    /** 以 java.net.URI 模拟 Uri 拆分，默认值对应一次主框架、非重定向、未开启直达的普通导航。 */
    @Test
    fun `home search box submits raw input to the address bar logic`() {
        // 网址与搜索词都原样交给原生，由地址栏同一规则决定打开还是搜索。
        assertEquals(
            NavigationRoute.SubmitAddressInput("example.com/a?b=1"),
            route("aibrowser://address-bar?q=example.com%2Fa%3Fb%3D1", hasUserGesture = true, internalHome = true),
        )
        assertEquals(
            NavigationRoute.SubmitAddressInput("天气 北京"),
            route("aibrowser://address-bar?q=%E5%A4%A9%E6%B0%94%20%E5%8C%97%E4%BA%AC", hasUserGesture = true, internalHome = true),
        )
    }

    @Test
    fun `home submit requires home page user gesture main frame and input`() {
        val link = "aibrowser://address-bar?q=example.com"
        // 普通网页伪造、脚本自动跳转、子框架或空输入都只吞掉，不导航也不外跳。
        assertSame(NavigationRoute.IgnoreInternalLink, route(link, hasUserGesture = true, internalHome = false))
        assertSame(NavigationRoute.IgnoreInternalLink, route(link, hasUserGesture = false, internalHome = true))
        assertSame(NavigationRoute.IgnoreInternalLink, route(link, isMainFrame = false, hasUserGesture = true, internalHome = true))
        assertSame(NavigationRoute.IgnoreInternalLink, route("aibrowser://address-bar?q=%20", hasUserGesture = true, internalHome = true))
        assertSame(NavigationRoute.IgnoreInternalLink, route("aibrowser://address-bar", hasUserGesture = true, internalHome = true))
    }

    private fun route(
        url: String,
        isMainFrame: Boolean = true,
        hasUserGesture: Boolean = false,
        isRedirect: Boolean = false,
        isActiveTab: Boolean = true,
        directLinks: Boolean = false,
        internalHome: Boolean = false,
    ): NavigationRoute {
        val uri = runCatching { URI(url) }.getOrNull()
        return BrowserWebViewRoutePolicy.routeNavigation(
            url = url,
            scheme = uri?.scheme ?: url.substringBefore(':', ""),
            host = uri?.host,
            isMainFrame = isMainFrame,
            hasUserGesture = hasUserGesture,
            isRedirect = isRedirect,
            isActiveTab = { isActiveTab },
            searchResultDirectLinksEnabled = { directLinks },
            isInternalHomePage = { internalHome },
        )
    }
}
