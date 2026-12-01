package com.leapsea.aibrowser.ui.browser

import com.leapsea.aibrowser.domain.adblock.AdBlockSubscribeLink
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionPolicy
import com.leapsea.aibrowser.domain.download.DirectDownloadNavigationPolicy
import com.leapsea.aibrowser.domain.search.SearchRedirectUnwrapPolicy
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale

/**
 * WebViewClient 导航与资源请求的纯路由判定。
 *
 * 回调只把 WebResourceRequest 拆成字符串与布尔值传入，本对象不依赖 android.net.Uri 或 WebView，
 * 因而可在 JVM 单测中直接验证判定顺序；真正的副作用（弹确认、启动页面、交给下载器、外跳确认）
 * 仍由 [BrowserWebViewFactory] 按返回结果执行。判定顺序即产品语义，调整顺序等同修改行为。
 */
object BrowserWebViewRoutePolicy {
    /** 内置首页资源所在的 WebViewAssetLoader 虚拟主机。 */
    const val INTERNAL_HOME_HOST = "appassets.androidplatform.net"

    /** 内置首页文档地址；只有该地址返回渲染后的首页，其余同主机路径一律 404。 */
    const val INTERNAL_HOME_URL = "https://appassets.androidplatform.net/assets/home/index.html"

    /** 应用自有导航 scheme，只用于首页上的管理入口。 */
    const val INTERNAL_SCHEME = "aibrowser"

    /** 首页“管理搜索引擎”入口的主机名。 */
    const val SEARCH_ENGINES_HOST = "search-engines"

    /** 首页搜索框提交到原生地址栏逻辑的主机名；参数 q 是用户输入原文。 */
    const val ADDRESS_BAR_HOST = "address-bar"

    // 与地址栏可接受的长度同级；超长输入视为异常请求直接忽略。
    private const val MAX_ADDRESS_INPUT_LENGTH = 8_192

    private const val ADBLOCK_PLUS_SCHEME = "abp"
    private val webSchemes = setOf("http", "https")

    /** shouldOverrideUrlLoading 的处理结果；除 [WebView] 外均表示应用已接管本次导航。 */
    sealed interface NavigationRoute {
        /** 用户在当前 Tab 点击了可解析的 Adblock Plus 订阅链接，需要弹出确认。 */
        data class ConfirmSubscription(val link: AdBlockSubscribeLink) : NavigationRoute

        /** abp: 链接一律不交给 WebView；非用户点击、后台 Tab 或无法解析时静默吞掉。 */
        object IgnoreSubscriptionLink : NavigationRoute

        /** 不满足来源条件的应用内部链接，静默吞掉，不触发外跳确认。 */
        object IgnoreInternalLink : NavigationRoute

        /** 首页的搜索引擎管理入口。 */
        object OpenSearchEngineManagement : NavigationRoute

        /** 首页搜索框提交：[input] 按地址栏同一规则处理，网址直接打开，其余内容用默认引擎搜索。 */
        data class SubmitAddressInput(val input: String) : NavigationRoute

        /** 主框架用户点击的安装包/压缩包等产物地址，在 WebView 请求 302 前交给下载器。 */
        object Download : NavigationRoute

        /** 搜索结果跳转链接已还原为目标地址，由 WebView 直接加载 [target]。 */
        data class LoadDirectTarget(val target: String) : NavigationRoute

        /** 非 http(s) 导航；只有通过可见性与手势校验后才可请求外跳确认，否则直接吞掉。 */
        object ExternalCandidate : NavigationRoute

        /** 普通网页导航，交还 WebView 默认处理。 */
        object WebView : NavigationRoute
    }

    /** shouldInterceptRequest 对内置首页主机的分流结果。 */
    enum class ResourceRoute {
        /** 外部网络资源，进入过滤规则、网络日志与审计客户端。 */
        NETWORK,

        /** 内置首页文档，由应用直接渲染响应。 */
        INTERNAL_HOME,

        /** 内置主机下的其他路径，返回不缓存的空 404，避免回落到真实网络。 */
        INTERNAL_NOT_FOUND,
    }

    /**
     * 判定主框架/子框架导航的去向。
     *
     * [isActiveTab] 与 [searchResultDirectLinksEnabled] 以函数传入，只在对应分支才求值，
     * 与回调内原有的短路读取顺序保持一致。
     *
     * @param url 请求完整地址。
     * @param scheme 地址 scheme，保持 Uri 解析出的原始大小写；可能为 null。
     * @param host 地址主机名；可能为 null。
     * @param isMainFrame 是否主框架导航。
     * @param hasUserGesture 是否由用户手势触发。
     * @param isRedirect 是否服务器重定向产生的导航。
     */
    fun routeNavigation(
        url: String,
        scheme: String?,
        host: String?,
        isMainFrame: Boolean,
        hasUserGesture: Boolean,
        isRedirect: Boolean,
        isActiveTab: () -> Boolean,
        searchResultDirectLinksEnabled: () -> Boolean,
        isInternalHomePage: () -> Boolean = { false },
    ): NavigationRoute {
        // Adblock Plus 订阅链接只在用户点击时弹出确认，不自动添加。
        if (scheme.equals(ADBLOCK_PLUS_SCHEME, ignoreCase = true)) {
            if (hasUserGesture && isActiveTab()) {
                AdBlockSubscriptionPolicy.parseSubscribeLink(url)?.let { return NavigationRoute.ConfirmSubscription(it) }
            }
            return NavigationRoute.IgnoreSubscriptionLink
        }
        if (scheme == INTERNAL_SCHEME &&
            host == SEARCH_ENGINES_HOST &&
            isMainFrame &&
            hasUserGesture
        ) {
            return NavigationRoute.OpenSearchEngineManagement
        }
        // 只有首页文档里的用户提交才会执行；其他页面伪造该链接时同样不会交给 WebView 或外跳。
        if (scheme == INTERNAL_SCHEME && host == ADDRESS_BAR_HOST) {
            val input = addressInput(url)
            return if (input != null && isMainFrame && hasUserGesture && isInternalHomePage()) {
                NavigationRoute.SubmitAddressInput(input)
            } else {
                NavigationRoute.IgnoreInternalLink
            }
        }
        // 主框架、用户手势和非媒体产物扩展名缺一不可，子资源不进入下载 UI。
        if (DirectDownloadNavigationPolicy.shouldRouteToDownloader(
                url = url,
                isMainFrame = isMainFrame,
                hasUserGesture = hasUserGesture,
            )
        ) {
            return NavigationRoute.Download
        }
        // 注入脚本未覆盖到的跳转链接（如页面在点击时才生成）在此兜底直达。
        if (searchResultDirectLinksEnabled() && isMainFrame && !isRedirect) {
            SearchRedirectUnwrapPolicy.unwrap(url)?.let { target ->
                return NavigationRoute.LoadDirectTarget(target)
            }
        }
        // scheme 缺失也视为非网页导航，交给外跳校验而不是 WebView。
        if (scheme?.lowercase(Locale.ROOT) !in webSchemes) return NavigationRoute.ExternalCandidate
        return NavigationRoute.WebView
    }

    /** 取出参数 q 的解码原文；缺失、空白、解码失败或超长时返回 null。 */
    private fun addressInput(url: String): String? {
        val rawQuery = runCatching { URI(url).rawQuery }.getOrNull() ?: return null
        val encoded = rawQuery.split('&').firstOrNull { it.startsWith("q=") }?.removePrefix("q=") ?: return null
        val decoded = runCatching { URLDecoder.decode(encoded, StandardCharsets.UTF_8.name()) }.getOrNull() ?: return null
        return decoded.trim().takeIf { it.isNotEmpty() && it.length <= MAX_ADDRESS_INPUT_LENGTH }
    }

    /**
     * 判定资源请求是否属于内置首页主机。
     *
     * @param url 请求完整地址，需与 [INTERNAL_HOME_URL] 逐字比较。
     * @param host 请求主机名；可能为 null。
     */
    fun routeResource(url: String, host: String?): ResourceRoute = when {
        // 内置首页资源由应用直接响应，不进入外部网络规则和资源日志。
        host != INTERNAL_HOME_HOST -> ResourceRoute.NETWORK
        url == INTERNAL_HOME_URL -> ResourceRoute.INTERNAL_HOME
        else -> ResourceRoute.INTERNAL_NOT_FOUND
    }
}
