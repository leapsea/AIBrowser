package com.leapsea.aibrowser.ui.browser

import android.app.AlertDialog
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.data.adblock.CosmeticFilterScriptFactory
import com.leapsea.aibrowser.data.adblock.SubscriptionCosmeticScriptFactory
import com.leapsea.aibrowser.domain.adblock.AbpCosmeticFilterIndex
import com.leapsea.aibrowser.domain.adblock.AdBlockFilterSet
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscribeLink
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscription
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionPolicy
import com.leapsea.aibrowser.domain.adblock.CosmeticFilterStyle
import com.leapsea.aibrowser.domain.plugin.PluginCapability
import com.leapsea.aibrowser.domain.search.SearchResultLinkScript
import java.io.ByteArrayInputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 浏览器内容过滤与注入脚本的唯一所有者：广告过滤快照、内置/订阅元素隐藏、`abp:subscribe`
 * 订阅确认、订阅到期更新，以及搜索结果直达脚本。
 *
 * 从 BrowserActivity 拆出后，Activity 只在 WebView 创建、释放与页面事件处调用本类；
 * 所有 document-start 脚本句柄都登记在这里，WebView 释放或 Activity 销毁时集中撤销。
 * WebView API 只在主线程调用；[filterSet] 以 @Volatile 发布给 WebView 请求线程无锁读取。
 */
internal class BrowserContentFilterController(
    private val activity: ComponentActivity,
    private val graph: AppGraph,
    private val liveWebViews: () -> List<WebView>,
    private val isInternalPage: (String) -> Boolean,
) {
    /** 不可变过滤快照由后台编译后原子替换，WebView 请求线程无锁读取。 */
    @Volatile
    var filterSet: AdBlockFilterSet = AdBlockFilterSet.disabled()
        private set
    // 脚本句柄按 WebView 登记，释放实例时必须逐个 remove，否则 Chromium 会保留注册。
    private val cosmeticScriptHandlers = mutableMapOf<WebView, List<ScriptHandler>>()
    private val searchResultLinkScriptHandlers = mutableMapOf<WebView, ScriptHandler>()
    // 创建 WebView 前从仓储读取；之后仅在宿主 onResume 时与设置页同步。
    private var searchResultDirectLinksOverride: Boolean? = null
    private val initialSearchResultDirectLinksEnabled by lazy { graph.searchResultLinkSettingsRepository.load().directLinks }

    val searchResultDirectLinksEnabled: Boolean
        get() = searchResultDirectLinksOverride ?: initialSearchResultDirectLinksEnabled

    /**
     * 编译在后台线程完成，修订号不变时直接返回进程缓存；只有快照真正变化才替换引擎并重注脚本。
     * 进程缓存存在时先同步应用，避免 Activity 重建后的首批请求处于未过滤空窗。
     */
    fun refresh() {
        graph.adBlockFilterSetProvider.cachedOrNull()?.let { cached ->
            if (cached.revision != filterSet.revision) apply(cached)
        }
        activity.lifecycleScope.launch {
            val next = withContext(Dispatchers.Default) { graph.adBlockFilterSetProvider.current() }
            if (!activity.isDestroyed && next.revision != filterSet.revision) apply(next)
        }
    }

    private fun apply(next: AdBlockFilterSet) {
        val previousStyles = filterSet.pluginCosmetic.allStyles()
        filterSet = next
        // 只有快照变化时才重注脚本，避免每次返回浏览器都操作所有页面。
        liveWebViews().forEach { webView -> replaceCosmeticScripts(webView, previousStyles) }
    }

    /**
     * 到期订阅在后台静默更新；只在广告过滤开启时进行，成功后重新编译快照。
     * 失败只写入订阅的错误状态，不打扰当前浏览。
     */
    fun updateStaleSubscriptions() {
        activity.lifecycleScope.launch {
            val updated = withContext(Dispatchers.IO) {
                runCatching {
                    val subscriptions = graph.adBlockSubscriptionRepository.all()
                    val now = System.currentTimeMillis()
                    if (subscriptions.none { it.enabled && AdBlockSubscriptionPolicy.isStale(it, now) }) return@runCatching false
                    val networkPluginIds = graph.pluginRegistry.withCapability(PluginCapability.NETWORK_FILTER)
                        .map { it.manifest.id }
                    val enabledIds = graph.pluginEnablementRepository.enabledPluginIds()
                    if (networkPluginIds.isEmpty() || !networkPluginIds.all(enabledIds::contains)) return@runCatching false
                    graph.adBlockSubscriptionUpdater.updateStale()
                }.getOrDefault(false)
            }
            if (updated && !activity.isDestroyed) refresh()
        }
    }

    /** 网页中的 `abp:subscribe` 链接：确认后添加订阅并立即下载。 */
    fun confirmSubscription(link: AdBlockSubscribeLink) {
        val name = AdBlockSubscriptionPolicy.displayName(link.title, link.url)
        AlertDialog.Builder(activity)
            .setTitle(R.string.ad_block_subscription_add_title)
            .setMessage(activity.getString(R.string.ad_block_subscription_link_message, name, link.url))
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.ad_block_subscription_add) { _, _ -> addSubscription(link.url, name) }
            .show()
    }

    private fun addSubscription(url: String, name: String) {
        activity.lifecycleScope.launch {
            val messageRes = withContext(Dispatchers.IO) {
                val subscription = AdBlockSubscription(
                    id = AdBlockSubscriptionPolicy.idFor(url),
                    name = name,
                    url = url,
                    enabled = true,
                )
                if (!graph.adBlockSubscriptionRepository.add(subscription)) {
                    R.string.ad_block_subscription_duplicate
                } else if (graph.adBlockSubscriptionUpdater.update(subscription.id).isSuccess) {
                    R.string.ad_block_subscription_added
                } else {
                    R.string.ad_block_subscription_added_update_failed
                }
            }
            if (activity.isDestroyed) return@launch
            Toast.makeText(activity, messageRes, Toast.LENGTH_SHORT).show()
            refresh()
        }
    }

    /** 新建 WebView 时注册内置元素隐藏与搜索直达的 document-start 脚本。 */
    fun installScripts(webView: WebView) {
        replaceCosmeticScripts(webView)
        syncSearchResultLinkScript(webView)
    }

    /** 渲染进程已退出时只丢弃句柄，不能再调用失效 Chromium 的 remove。 */
    fun onWebViewReleased(webView: WebView, rendererGone: Boolean) {
        if (rendererGone) {
            cosmeticScriptHandlers.remove(webView)
            searchResultLinkScriptHandlers.remove(webView)
        } else {
            clearCosmeticScripts(webView)
            clearSearchResultLinkScript(webView)
        }
    }

    /** 页面加载完成：注入内置站点隐藏样式与订阅隐藏样式；不支持 document-start 时补注入搜索直达脚本。 */
    fun onPageFinished(webView: WebView, url: String) {
        applyCosmetics(webView, url)
        if (searchResultDirectLinksEnabled && !WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            webView.evaluateJavascript(SearchResultLinkScript.SOURCE, null)
        }
    }

    /** 宿主 onResume：设置页可能切换了搜索直达开关，只影响之后的导航。 */
    fun applyUpdatedSearchResultLinkSettings() {
        val enabled = graph.searchResultLinkSettingsRepository.load().directLinks
        if (enabled == searchResultDirectLinksEnabled) return
        searchResultDirectLinksOverride = enabled
        liveWebViews().forEach(::syncSearchResultLinkScript)
    }

    /** 被拦截子资源的本地空响应；no-store 防止被缓存后在关闭过滤时仍然生效。 */
    fun blockedSubresourceResponse(): WebResourceResponse = WebResourceResponse(
        "text/plain",
        "utf-8",
        BLOCKED_STATUS_CODE,
        "OK",
        mapOf("Cache-Control" to "no-store"),
        ByteArrayInputStream(ByteArray(0)),
    )

    /** Activity 销毁：在 WebView 销毁之前撤销全部脚本句柄。 */
    fun destroy() {
        cosmeticScriptHandlers.keys.toList().forEach(::clearCosmeticScripts)
        searchResultLinkScriptHandlers.keys.toList().forEach(::clearSearchResultLinkScript)
    }

    private fun replaceCosmeticScripts(webView: WebView, previousStyles: List<CosmeticFilterStyle> = emptyList()) {
        cosmeticScriptHandlers.remove(webView).orEmpty().forEach { handler -> runCatching(handler::remove) }
        // 撤销旧快照写入当前文档的样式，新快照随后重新注入。
        previousStyles.forEach { style -> webView.evaluateJavascript(CosmeticFilterScriptFactory.remove(style), null) }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            cosmeticScriptHandlers[webView] = filterSet.pluginCosmetic.allStyles().map { style ->
                WebViewCompat.addDocumentStartJavaScript(webView, CosmeticFilterScriptFactory.install(style), style.allowedOriginRules)
            }
        }
        applyCosmetics(webView, webView.url)
    }

    private fun clearCosmeticScripts(webView: WebView) {
        cosmeticScriptHandlers.remove(webView).orEmpty().forEach { handler -> runCatching(handler::remove) }
    }

    /** 开关关闭后只影响之后的导航；已改写的当前页保持不变直到刷新。 */
    private fun syncSearchResultLinkScript(webView: WebView) {
        if (!searchResultDirectLinksEnabled) {
            searchResultLinkScriptHandlers.remove(webView)?.let { runCatching(it::remove) }
            return
        }
        if (webView in searchResultLinkScriptHandlers) return
        if (WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            // 脚本自身按域名判断是否生效，Google 多国家域名无法用 origin 规则穷举。
            searchResultLinkScriptHandlers[webView] = WebViewCompat.addDocumentStartJavaScript(
                webView,
                SearchResultLinkScript.SOURCE,
                setOf("*"),
            )
        }
    }

    private fun clearSearchResultLinkScript(webView: WebView) {
        searchResultLinkScriptHandlers.remove(webView)?.let { runCatching(it::remove) }
    }

    private fun applyCosmetics(webView: WebView, pageUrl: String?) {
        // 先取同一份快照，保证内置样式与订阅样式来自同一次编译。
        val current = filterSet
        current.pluginCosmetic.stylesFor(pageUrl).forEach { style ->
            webView.evaluateJavascript(CosmeticFilterScriptFactory.install(style), null)
        }
        applySubscriptionCosmetics(webView, pageUrl, current)
    }

    /**
     * 订阅元素隐藏：选择器与 CSS 在后台生成（通用规则可达上万条），主线程只负责注入。
     * 注入前确认 WebView 仍停留在同一页面，避免把旧站点的样式写进新文档。
     */
    fun applySubscriptionCosmetics(webView: WebView, pageUrl: String?, current: AdBlockFilterSet = filterSet) {
        if (pageUrl.isNullOrBlank() || isInternalPage(pageUrl)) return
        activity.lifecycleScope.launch {
            val script = withContext(Dispatchers.Default) {
                SubscriptionCosmeticScriptFactory.install(AbpCosmeticFilterIndex.css(current.subscriptionSelectors(pageUrl)))
            }
            if (activity.isDestroyed || current !== filterSet || webView.url != pageUrl) return@launch
            webView.evaluateJavascript(script, null)
        }
    }

    private companion object {
        const val BLOCKED_STATUS_CODE = 200
    }
}
