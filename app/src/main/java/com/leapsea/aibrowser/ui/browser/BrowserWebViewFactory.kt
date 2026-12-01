package com.leapsea.aibrowser.ui.browser

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebResourceError
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.automation.autobrowse.SiteAutoBrowseEngine
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.adblock.NetworkFilterDecision
import com.leapsea.aibrowser.domain.adblock.NetworkFilterRequest
import com.leapsea.aibrowser.domain.bookmarks.BookmarkIconPolicy
import com.leapsea.aibrowser.domain.download.DownloadUrlPolicy
import com.leapsea.aibrowser.domain.model.ModelRequest
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestBlock
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceAuditPolicy
import com.leapsea.aibrowser.domain.resourcesniff.ResourceSniffClassifier
import com.leapsea.aibrowser.domain.useragent.UserAgentSettings
import com.leapsea.aibrowser.ui.browser.BrowserActivity.CapturedFavicon
import com.leapsea.aibrowser.ui.browser.BrowserWebViewRoutePolicy.NavigationRoute
import com.leapsea.aibrowser.ui.browser.BrowserWebViewRoutePolicy.ResourceRoute
import com.leapsea.aibrowser.ui.search.SearchEngineManagementActivity
import com.leapsea.aibrowser.ui.tabs.TabSessionManager
import java.io.ByteArrayInputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * 浏览页 WebView 的唯一构造入口：绑定分组 Profile、安全设置、注入脚本、UA，并安装
 * WebChromeClient、WebViewClient、下载监听与链接长按监听。
 *
 * 从 BrowserActivity 拆出后，TabSessionManager 通过 [createWebView] 按需创建实例；回调中的页面
 * 状态（顶层 URL、UA、favicon、页面分类）仍写入宿主持有的共享表，地址栏、进度、导航按钮等
 * Activity 视图投影经 [Host] 回调。导航与内置首页的路由判定交给 [BrowserWebViewRoutePolicy]，
 * 本类只执行判定结果的副作用。
 *
 * 线程约束：shouldInterceptRequest 运行在 WebView 网络线程，只读取 [topFrameUrls]、[tabUserAgents]
 * 两张并发表与已编译的过滤快照；其余回调都在主线程。回调闭包只捕获 tabId 与 Profile CookieManager，
 * 不额外持有 Tab 对象，WebView 释放后由 TabSessionManager 负责解除引用。
 *
 * @param sessionManager 返回已装配的 TabSessionManager；只有 configureTabs 之后才会创建 WebView。
 * @param tabFavicons 当前文档捕获到的页面图标，Tab 面板与收藏对话框按同站点规则读取。
 * @param topFrameUrls 每个 Tab 的顶层文档 URL，供过滤规则、网络日志与下载请求头使用。
 * @param tabUserAgents 每个 Tab 实际生效的 UA 快照，由 [Host.applyUserAgent] 写入。
 * @param tabIntents 页面分类结果，自动化面板据此匹配结构化规则。
 * @param pendingNavigations 点击链接后等待新文档渲染的状态；本类只上报导航事件，遮罩由宿主绘制。
 * @param host 宿主 Activity 提供的协作控制器与视图投影。
 */
internal class BrowserWebViewFactory(
    private val activity: ComponentActivity,
    private val graph: AppGraph,
    private val sessionManager: () -> TabSessionManager?,
    private val tabFavicons: MutableMap<String, CapturedFavicon>,
    private val topFrameUrls: ConcurrentHashMap<String, String>,
    private val tabUserAgents: ConcurrentHashMap<String, String>,
    private val tabIntents: MutableMap<String, String>,
    private val pendingNavigations: PendingNavigationTracker,
    private val host: Host,
) {
    /**
     * 宿主 Activity 参与的协作点。协作控制器以属性形式按需读取，保持宿主侧 lazy/lateinit 的初始化时机；
     * 视图投影方法均在主线程回调。
     */
    interface Host {
        /** 广告过滤、元素隐藏与注入脚本控制器。 */
        val contentFilter: BrowserContentFilterController

        /** 网页全屏视频呈现控制器。 */
        val webVideoPresentation: WebVideoPresentationController

        /** 网页摄像头/麦克风权限协调器。 */
        val webMediaPermissionCoordinator: WebMediaPermissionCoordinator

        /** 网页文件上传协调器。 */
        val webUploadCoordinator: WebUploadCoordinator

        /** 整页翻译控制器。 */
        val translation: PageTranslationController

        /** 自动化面板与签到来源撤销控制器。 */
        val automation: AutomationUiController

        /** 站点自动浏览引擎。 */
        val autoBrowseEngine: SiteAutoBrowseEngine

        /** 链接长按菜单与下载交接控制器。 */
        val webLinks: WebLinkActionsController

        /** 收起软键盘但不清除网页焦点，供网页进入全屏时使用。 */
        fun hideKeyboardWithoutClearingWebFocus()

        /** 投影当前 Tab 的页面加载进度。 */
        fun renderPageLoadProgress(value: Int)

        /** SPA 标题或 History 变化时回写 Tab 摘要，并按需同步地址栏。 */
        fun updateTabFromLivePageChange(tabId: String, url: String, observedTitle: String?)

        /** 把当前 Tab 的地址与标题写入 ViewModel。 */
        fun updatePage(tabId: String, url: String, title: String)

        /** 判断是否为内置首页文档。 */
        fun isInternalHomeUrl(url: String): Boolean

        /** 压缩网页图标；超出尺寸上限或编码失败时返回 null。 */
        fun encodeFavicon(icon: Bitmap): ByteArray?

        /** 按页面类型应用文字缩放；内置首页固定为默认比例。 */
        fun applyTextZoom(webView: WebView, url: String?)

        /** 解析并应用 UA，同时更新 UA 快照表。 */
        fun applyUserAgent(tabId: String, webView: WebView, desktopMode: Boolean, userAgentSettings: UserAgentSettings)

        /** 撤销该 Tab 仍在等待用户确认的外跳。 */
        fun cancelExternalNavigationForTab(tabId: String)

        /** 判断非网页导航是否来自当前可见 Tab 的用户手势，满足后才可请求外跳确认。 */
        fun isEligibleExternalNavigation(tabId: String, webView: WebView, request: WebResourceRequest): Boolean

        /** 弹出外跳确认。 */
        fun requestExternalNavigation(tabId: String, rawUrl: String)

        /** 按页面类型投影浮球等页面级 chrome。 */
        fun renderPageChrome(internalHome: Boolean)

        /** 按当前地址刷新搜索引擎切换条。 */
        fun refreshSearchEngineTabs(url: String?)

        /** 刷新前进/后退按钮状态。 */
        fun refreshNavigationControls()

        /** 用页面地址同步地址栏；[preserveDraft] 为 true 时保留正在编辑的草稿。 */
        fun syncAddressBarFromPage(url: String, preserveDraft: Boolean)

        /** 首页搜索框提交：按地址栏同一规则打开网址或搜索。 */
        fun submitHomeAddressInput(webView: WebView, input: String)

        /** 显示短提示。 */
        fun toast(message: String)
    }

    // WebView 只在 configureTabs 之后创建，此时 TabSessionManager 必然已装配。
    private val tabManager: TabSessionManager get() = requireNotNull(sessionManager())

    // 协作控制器每次经宿主读取，不在构造时触发宿主侧的 lazy 初始化。
    private val contentFilter: BrowserContentFilterController get() = host.contentFilter
    private val webVideoPresentation: WebVideoPresentationController get() = host.webVideoPresentation
    private val webMediaPermissionCoordinator: WebMediaPermissionCoordinator get() = host.webMediaPermissionCoordinator
    private val webUploadCoordinator: WebUploadCoordinator get() = host.webUploadCoordinator
    private val translation: PageTranslationController get() = host.translation
    private val automation: AutomationUiController get() = host.automation
    private val autoBrowseEngine: SiteAutoBrowseEngine get() = host.autoBrowseEngine
    private val webLinks: WebLinkActionsController get() = host.webLinks

    @Suppress("SetJavaScriptEnabled")
    fun createWebView(tabId: String, groupId: String, desktopMode: Boolean): WebView {
        val webView = BackgroundPlayableWebView(activity)
        graph.webViewProfileManager.bind(webView, groupId)
        // 从已绑定的 WebView 取得 Profile CookieManager，审计请求不得跨分组复制会话。
        val profileCookieManager = graph.webViewProfileManager.cookieManager(webView)
        // 网络日志转下载时才读取 Cookie；回调只捕获 Profile CookieManager，不捕获 WebView 或 Activity。
        graph.networkRequestRepository.setCookieSource(tabId) { url ->
            runCatching { profileCookieManager.getCookie(url) }.getOrNull()
        }
        // 资源嗅探转下载同样在点击时才按本 Tab 的 Profile 读取 Cookie。
        graph.resourceSniffRepository.setCookieSource(tabId) { url ->
            runCatching { profileCookieManager.getCookie(url) }.getOrNull()
        }
        return webView.apply {
            settings.apply {
                // 结构化规则需要 JavaScript，但不向页面代码暴露任何 Java 对象。
                javaScriptEnabled = true
                domStorageEnabled = true
                allowFileAccess = false
                allowContentAccess = false
                mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
                setSupportMultipleWindows(false)
                javaScriptCanOpenWindowsAutomatically = false
                textZoom = graph.webDisplaySettingsRepository.load().textZoomPercent
            }
            contentFilter.installScripts(this)
            host.applyUserAgent(tabId, this, desktopMode, graph.userAgentSettingsRepository.load())
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_AUTO
            webChromeClient = object : WebChromeClient() {
            // 标准全屏回调同时覆盖 HTML 视频与嵌入播放器，不依赖域名或视频地址格式。
            override fun onShowCustomView(view: View, callback: CustomViewCallback) {
                // 只有被接受的前台请求才能收起键盘，后台回调不能打断地址栏输入。
                if (webVideoPresentation.show(tabId, this@apply, view, callback)) {
                    host.hideKeyboardWithoutClearingWebFocus()
                }
            }

            override fun onHideCustomView() {
                // 网页已经结束全屏时只解除视图，避免向 Chromium 重复发送退出指令。
                webVideoPresentation.hideForSource(tabId, this@apply, notifyPage = false)
            }

            override fun onProgressChanged(view: WebView?, newProgress: Int) {
                // 后台 Tab 同样需要结束等待，切回时才不会残留空白遮罩。
                pendingNavigations.onProgressChanged(tabId, newProgress)
                if (tabManager.activeTabId != tabId) return
                host.renderPageLoadProgress(newProgress)
            }

            override fun onReceivedTitle(view: WebView?, title: String?) {
                val page = view ?: return
                val pageUrl = page.url ?: return
                // document.title 可在不触发页面完成回调时变化，必须立即投影到 Tab 摘要。
                host.updateTabFromLivePageChange(tabId, pageUrl, title)
                host.updatePage(tabId, pageUrl, title.orEmpty())
            }

            override fun onReceivedIcon(view: WebView?, icon: Bitmap?) {
                val pageUrl = view?.url ?: return
                if (icon == null || host.isInternalHomeUrl(pageUrl)) return
                host.encodeFavicon(icon)?.let { png ->
                    tabFavicons[tabId] = CapturedFavicon(pageUrl, png)
                }
            }

            override fun onPermissionRequest(request: PermissionRequest?) {
                val mediaRequest = request ?: return
                // 协调器会拒绝后台 Tab、内置页、未知资源和已经发生导航的旧实例。
                webMediaPermissionCoordinator.onPermissionRequest(tabId, this@apply, mediaRequest)
            }

            override fun onPermissionRequestCanceled(request: PermissionRequest?) {
                // 网页可能在用户操作弹框前停止请求，必须同步收起来源确认界面。
                request?.let(webMediaPermissionCoordinator::onPermissionRequestCanceled)
            }

            override fun onShowFileChooser(
                webView: WebView?,
                filePathCallback: ValueCallback<Array<Uri>>?,
                fileChooserParams: FileChooserParams?,
            ): Boolean {
                val page = webView ?: return false
                val callback = filePathCallback ?: return false
                val params = fileChooserParams ?: run {
                    callback.onReceiveValue(null)
                    return true
                }
                return webUploadCoordinator.show(tabId, page, callback, params)
            }
        }
        webViewClient = object : WebViewClient() {
            override fun onPageStarted(
                view: WebView?,
                url: String?,
                favicon: Bitmap?,
            ) {
                webVideoPresentation.hideForSource(tabId, this@apply)
                // 新文档已提交，遮罩保留到首次可见；地址栏此后由页面回调同步。
                pendingNavigations.onPageStarted(tabId)
                view?.let { host.applyTextZoom(it, url) }
                // 新文档不继承上一页的媒体状态；在更新地址栏前先清理对应图标。
                webMediaPermissionCoordinator.onPageNavigationStarted(tabId)
                translation.onPageStarted(tabId)
                // 主文档开始变化后，旧页面的文件 input 不再有资格接收用户稍后选择的 URI。
                webUploadCoordinator.cancel(tabId)
                // 签到临时 WebView 不依赖当前 DOM；用户离开原始页面即撤销这次页面级授权。
                automation.cancelCheckInForSourceChange(tabId, url)
                url?.let { topFrameUrls[tabId] = it }
                if (url == null || host.isInternalHomeUrl(url)) {
                    graph.networkRequestRepository.clear(tabId)
                } else {
                    graph.networkRequestRepository.beginPage(tabId, url)
                }
                url?.let { tabManager.updateTabUrlForStartedNavigation(tabId, it) }
                url?.let { tabManager.markHistoryResetHomeNavigationStarted(tabId, it) }
                host.cancelExternalNavigationForTab(tabId)
                val captured = tabFavicons[tabId]
                if (url == null || captured == null || !BookmarkIconPolicy.isSameSite(captured.pageUrl, url)) {
                    tabFavicons.remove(tabId)
                }
                if (tabManager.activeTabId == tabId) {
                    // 完成页才可覆盖地址输入，保证 started 阶段保留用户编辑草稿。
                    host.renderPageLoadProgress((view?.progress ?: 0).coerceAtLeast(1))
                    host.renderPageChrome(url?.let(host::isInternalHomeUrl) == true)
                    host.refreshSearchEngineTabs(url)
                    host.refreshNavigationControls()
                    url?.let { host.updatePage(tabId, it, view?.title.orEmpty()) }
                }
                if (url == null || host.isInternalHomeUrl(url)) return
                tabManager.findTab(tabId)?.automationEngine?.onPageStarted()
                autoBrowseEngine.onPageStarted(tabId)
            }

            override fun doUpdateVisitedHistory(view: WebView, url: String, isReload: Boolean) {
                // 跨文档导航的 onPageStarted 与本回调先后顺序不固定；延后一帧判定，
                // 届时仍未提交新文档即为同文档跳转，不会再有首次可见回调。
                view.post { pendingNavigations.onHistoryUpdated(tabId) }
                automation.cancelCheckInForSourceChange(tabId, url)
                val previousUrl = topFrameUrls.put(tabId, url)
                if (previousUrl != null && previousUrl != url) {
                    // SPA 仍可继续既有媒体流，但等待确认的请求必须绑定发起时的 URL。
                    webMediaPermissionCoordinator.onPageLocationChanged(tabId)
                    translation.onPageLocationChanged(
                        tabId = tabId,
                        webView = view,
                        active = tabManager.activeTabId == tabId,
                    )
                }
                // History API、hash 与 popstate 不保证触发 onPageFinished，URL 必须在此持久化。
                host.updateTabFromLivePageChange(tabId, url, view.title)
                // 自动浏览也必须消费 SPA 的 History 更新，否则手动切换帖子会取消旧计时却不启动新计时。
                autoBrowseEngine.onPageLocationChanged(tabId, view, url)
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                // 失效实例必须在回调内移出并销毁；返回 true 阻止 WebView 将应用一起终止。
                AppLogger.error(
                    "WEBVIEW_RENDERER_GONE tabId=$tabId didCrash=${detail.didCrash()}",
                )
                val wasActive = tabManager.activeTabId == tabId
                pendingNavigations.finish(tabId)
                // renderer 回调不能再向系统抛异常；即使某个清理钩子失败，也要明确返回 true。
                val recovery = runCatching {
                    tabManager.recoverAfterRenderProcessGone(tabId, view)
                }.onFailure { error ->
                    AppLogger.error("WEBVIEW_RENDERER_RECOVERY_FAILED tabId=$tabId", error)
                }
                val recovered = recovery.getOrNull()
                if (recovered == null) {
                    if (recovery.isSuccess) AppLogger.error("WEBVIEW_RENDERER_RECOVERY_FAILED tabId=$tabId")
                } else if (wasActive) {
                    // 后台 Tab 的恢复不打断用户，只在当前页恢复成功时提示。
                    host.toast(activity.getString(R.string.webview_renderer_recovered))
                }
                return true
            }

            override fun shouldInterceptRequest(
                view: WebView,
                request: WebResourceRequest,
            ): WebResourceResponse? {
                // 拦截判定与网络日志共用该回调，不为审计重复发起请求。
                // 内置首页资源由应用直接响应，不进入外部网络规则和资源日志。
                val resourceRoute = BrowserWebViewRoutePolicy.routeResource(request.url.toString(), request.url.host)
                if (resourceRoute == ResourceRoute.NETWORK) {
                    // 资源分类同时服务订阅规则的类型选项与网络日志。
                    val classifiedType = NetworkResourceAuditPolicy.classify(
                        url = request.url.toString(),
                        mainFrame = request.isForMainFrame,
                        requestHeaders = request.requestHeaders,
                    )
                    // 决策引擎只消费已编译快照，WebView 请求线程不读 SharedPreferences。
                    val decision = contentFilter.filterSet.evaluate(
                        NetworkFilterRequest(
                            requestUrl = request.url.toString(),
                            topFrameUrl = topFrameUrls[tabId],
                            method = request.method,
                            mainFrame = request.isForMainFrame,
                            resourceType = classifiedType,
                        )
                    )
                    // 只快照页面请求头与 UA/Referer；Cookie 在用户点击下载时才按需读取。网络日志与资源嗅探共用同一份快照。
                    val observedHeaders = webLinks.observedRequestHeaders(
                        userAgent = tabUserAgents[tabId].orEmpty(),
                        sourcePageUrl = topFrameUrls[tabId],
                        requestHeaders = request.requestHeaders,
                    )
                    // 所有请求（含 fetch/XHR 与非 GET 方法）先按 Tab 记录 URL 与请求头；被过滤的资源也作为审计证据保留。
                    run {
                        // 分类为 null 只剩 WebSocket，它不经过 HTTP 正文通道。
                        classifiedType?.let { resourceType ->
                            graph.networkRequestRepository.record(
                                // 请求 ID 只在当前 Tab 内存快照中定位，不作为跨进程路由参数。
                                tabId = tabId,
                                url = request.url.toString(),
                                method = request.method,
                                mainFrame = request.isForMainFrame,
                                resourceTypeHint = resourceType,
                                requestHeaders = observedHeaders,
                                blockedBy = (decision as? NetworkFilterDecision.Block)?.let { blocked ->
                                    // 只保留本地插件/规则标识，日志不展示也不持久化 Header。
                                    NetworkRequestBlock(blocked.pluginId, blocked.ruleId)
                                },
                            )
                        }
                    }
                    // 资源嗅探默认关闭；只有用户在嗅探页为本 Tab 开启后才分类记录，未开启时仅一次集合查询。
                    if (graph.resourceSniffRepository.isEnabled(tabId)) {
                        ResourceSniffClassifier.classify(
                            url = request.url.toString(),
                            method = request.method,
                            blocked = decision is NetworkFilterDecision.Block,
                            resourceType = classifiedType,
                        )?.let { category ->
                            graph.resourceSniffRepository.record(tabId, request.url.toString(), category, observedHeaders)
                        }
                    }
                    // 网络日志从不接管响应：被拦截的请求返回空响应，其余请求一律交给 WebView 默认网络栈。
                    if (decision is NetworkFilterDecision.Block) return contentFilter.blockedSubresourceResponse()
                    return super.shouldInterceptRequest(view, request)
                }
                return if (resourceRoute == ResourceRoute.INTERNAL_HOME) {
                    internalHomeResponse()
                } else {
                    WebResourceResponse(
                        "text/plain",
                        "utf-8",
                        404,
                        "Not Found",
                        mapOf("Cache-Control" to "no-store"),
                        ByteArrayInputStream(ByteArray(0)),
                    )
                }
            }

            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                // 判定顺序由纯策略负责；这里只按结果执行副作用，返回 true 表示应用已接管本次导航。
                val route = BrowserWebViewRoutePolicy.routeNavigation(
                    url = request.url.toString(),
                    scheme = request.url.scheme,
                    host = request.url.host,
                    isMainFrame = request.isForMainFrame,
                    hasUserGesture = request.hasGesture(),
                    isRedirect = request.isRedirect,
                    isActiveTab = { tabManager.activeTabId == tabId },
                    searchResultDirectLinksEnabled = { contentFilter.searchResultDirectLinksEnabled },
                    isInternalHomePage = { view.url?.let(host::isInternalHomeUrl) == true },
                )
                trackPendingNavigation(tabId, request, route, view)
                return when (route) {
                    // Adblock Plus 订阅链接只在用户点击时弹出确认，不自动添加。
                    is NavigationRoute.ConfirmSubscription -> {
                        contentFilter.confirmSubscription(route.link)
                        true
                    }
                    NavigationRoute.IgnoreSubscriptionLink -> true
                    NavigationRoute.IgnoreInternalLink -> true
                    // 首页搜索框与地址栏共用同一套提交逻辑：网址直接打开，其余内容搜索。
                    is NavigationRoute.SubmitAddressInput -> {
                        if (tabManager.activeTabId == tabId) host.submitHomeAddressInput(view, route.input)
                        true
                    }
                    NavigationRoute.OpenSearchEngineManagement -> {
                        activity.startActivity(Intent(activity, SearchEngineManagementActivity::class.java))
                        true
                    }
                    // 主框架、用户手势和非媒体产物扩展名缺一不可，子资源不进入下载 UI。
                    NavigationRoute.Download -> {
                        // 在 WebView 请求 302 前交给下载器，保留原始路径中的可读文件名。
                        webLinks.onWebViewDownload(
                            request.url.toString(),
                            requestHeaders = webLinks.downloadHeadersFor(
                                url = request.url.toString(),
                                cookieManager = profileCookieManager,
                                userAgent = tabUserAgents[tabId].orEmpty(),
                                sourcePageUrl = topFrameUrls[tabId],
                                requestHeaders = request.requestHeaders,
                            ),
                        )
                        true
                    }
                    // 注入脚本未覆盖到的跳转链接（如页面在点击时才生成）在此兜底直达。
                    is NavigationRoute.LoadDirectTarget -> {
                        view.loadUrl(route.target)
                        true
                    }
                    NavigationRoute.ExternalCandidate -> {
                        if (host.isEligibleExternalNavigation(tabId, view, request)) {
                            host.requestExternalNavigation(tabId, request.url.toString())
                        }
                        true
                    }
                    NavigationRoute.WebView -> false
                }
            }

            override fun onPageCommitVisible(view: WebView, url: String) {
                // 新文档已开始绘制，撤掉遮罩即可看到新页面而不是旧页面。
                pendingNavigations.finish(tabId)
                // 新文档首次可见时即注入订阅隐藏样式，减少广告闪现；onPageFinished 会幂等补一次。
                contentFilter.applySubscriptionCosmetics(view, url)
            }

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                super.onReceivedError(view, request, error)
                // 主框架失败（断网、DNS、被取消等）时恢复正常显示；子资源失败不影响等待状态。
                if (request.isForMainFrame) pendingNavigations.finish(tabId)
            }

            override fun onPageFinished(view: WebView, url: String) {
                // 首次可见回调缺失时的兜底（例如空文档），保证遮罩不残留。
                pendingNavigations.finish(tabId)
                topFrameUrls[tabId] = url
                // 内置与订阅隐藏样式；不支持 document-start 注入时控制器会补注入搜索直达脚本。
                contentFilter.onPageFinished(view, url)
                val internalHome = host.isInternalHomeUrl(url)
                val title = if (internalHome) activity.getString(R.string.internal_home_title) else {
                    view.title.orEmpty().ifBlank { url }
                }
                tabManager.updateTab(tabId, url, title)
                // 配置的首页可能是普通 https 网址而不只是内置首页文档；在按界面分支前先消费一次性的重置标记。
                tabManager.clearHistoryAfterResetHomeFinished(tabId)
                if (internalHome) {
                    tabIntents.remove(tabId)
                } else {
                    classifyPage(tabId, title, url)
                    tabManager.findTab(tabId)?.automationEngine?.onPageFinished(url)
                    autoBrowseEngine.onPageFinished(tabId, view, url)
                }
                if (tabManager.activeTabId == tabId) {
                    host.updatePage(tabId, url, title)
                    host.renderPageLoadProgress(100)
                    host.renderPageChrome(internalHome)
                    host.refreshSearchEngineTabs(url)
                    // 页面加载完成属于页面事件，用户正在编辑地址栏时不覆盖其草稿。
                    host.syncAddressBarFromPage(url, preserveDraft = true)
                    host.refreshNavigationControls()
                    if (!internalHome) {
                        translation.onPageFinished(tabId, view)
                    }
                }
            }
        }
        setDownloadListener { url, _, contentDisposition, mimeType, _ ->
            // 响应被识别为下载时不会产生新文档，旧页面需要立即恢复显示。
            pendingNavigations.finish(tabId)
            // DownloadListener 没有请求头参数，在触发时从源 Tab 构造该任务的独立会话快照。
            webLinks.onWebViewDownload(
                url,
                contentDisposition,
                mimeType,
                webLinks.downloadHeadersFor(
                    url = url.orEmpty(),
                    cookieManager = profileCookieManager,
                    userAgent = tabUserAgents[tabId].orEmpty(),
                    sourcePageUrl = topFrameUrls[tabId],
                ),
            )
        }
        setOnLongClickListener { target ->
            val page = target as? WebView ?: return@setOnLongClickListener false
            val hit = page.hitTestResult
            val linkHit = hit.type == WebView.HitTestResult.SRC_ANCHOR_TYPE ||
                hit.type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE
            if (!linkHit) return@setOnLongClickListener false

            // 只接管真实网页链接；文本选择、图片等其他长按行为仍交给 WebView。
            val safeUrl = runCatching {
                DownloadUrlPolicy.requireHttpOrHttps(hit.extra.orEmpty()).toString()
            }.getOrNull() ?: return@setOnLongClickListener false
            webLinks.showWebLinkActions(tabId, safeUrl)
            true
        }
    }

    }

    /**
     * 主框架用户点击的网页导航开始等待新文档；同一主框架导航被应用接管（外跳、下载、订阅确认、
     * 内部入口等）时不会产生新文档，立即结束等待。服务端重定向沿用开始时的等待状态。
     */
    private fun trackPendingNavigation(
        tabId: String,
        request: WebResourceRequest,
        route: NavigationRoute,
        view: WebView,
    ) {
        if (!request.isForMainFrame) return
        val target = when (route) {
            NavigationRoute.WebView -> request.url.toString().takeIf { request.hasGesture() && !request.isRedirect }
            is NavigationRoute.LoadDirectTarget -> route.target.takeIf { request.hasGesture() }
            else -> {
                pendingNavigations.finish(tabId)
                null
            }
        } ?: return
        pendingNavigations.begin(tabId, target, view.url, view.progress)
    }

    private fun classifyPage(tabId: String, title: String, url: String) {
        runCatching { graph.modelRuntime.classify(ModelRequest("$title $url")) }
            .onSuccess { decision ->
                tabIntents[tabId] = decision.label
            }
    }

    private fun internalHomeResponse(): WebResourceResponse {
        val document = runCatching { graph.homePageRenderer.render() }
            .getOrElse {
                activity.getString(R.string.internal_home_load_failed_html)
            }
        return WebResourceResponse(
            "text/html",
            "utf-8",
            200,
            "OK",
            mapOf(
                "Cache-Control" to "no-store",
                "X-Content-Type-Options" to "nosniff",
            ),
            ByteArrayInputStream(document.toByteArray(Charsets.UTF_8)),
        )
    }
}
