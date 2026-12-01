package com.leapsea.aibrowser.ui.browser

import com.leapsea.aibrowser.data.backup.BrowserRestorePhase
import android.view.WindowManager
import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.os.Build
import android.os.Bundle
import android.net.Uri
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.ActionMode
import android.view.View
import android.view.inputmethod.EditorInfo
import android.content.ComponentCallbacks2
import android.view.inputmethod.InputMethodManager
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.core.graphics.scale
import androidx.core.net.toUri
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import android.window.OnBackInvokedDispatcher
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import com.leapsea.aibrowser.BuildConfig
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.automation.AutomationSessionCoordinator
import com.leapsea.aibrowser.automation.WebAutomationEngine
import com.leapsea.aibrowser.automation.autobrowse.AutoBrowseCoordinator
import com.leapsea.aibrowser.automation.autobrowse.SiteAutoBrowseEngine
import com.leapsea.aibrowser.data.backup.CookieRestoreResult
import com.leapsea.aibrowser.domain.automation.AutomationSession
import com.leapsea.aibrowser.domain.automation.FloatingBallVisibilityPolicy
import com.leapsea.aibrowser.domain.automation.RuleValidator
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseState
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.browsingdata.BrowsingDataClearGateway
import com.leapsea.aibrowser.domain.bookmarks.HomePageDestination
import com.leapsea.aibrowser.domain.navigation.AddressBarActionPolicy
import com.leapsea.aibrowser.domain.navigation.BrowserViewIntentPolicy
import com.leapsea.aibrowser.domain.network.NetworkAvailability
import com.leapsea.aibrowser.domain.network.NetworkAvailabilityListener
import com.leapsea.aibrowser.domain.search.BrowserSearchCoordinator
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.scan.ScanResultUrlPolicy
import com.leapsea.aibrowser.domain.useragent.UserAgentPolicy
import com.leapsea.aibrowser.domain.useragent.UserAgentSettings
import com.leapsea.aibrowser.domain.webdisplay.TextZoomPolicy
import com.leapsea.aibrowser.domain.webdisplay.WebDisplaySettings
import com.leapsea.aibrowser.domain.webmedia.WebMediaResource
import com.leapsea.aibrowser.ui.resourcesniff.ResourceSniffActivity
import com.leapsea.aibrowser.ui.tabs.BrowserTabSession
import com.leapsea.aibrowser.ui.tabs.PooledWebViewFocusStrategy
import com.leapsea.aibrowser.ui.tabs.TabSessionManager
import com.leapsea.aibrowser.ui.widget.AutomationWidgetUpdater
import com.leapsea.aibrowser.ui.browsingdata.BrowsingDataClearRegistry
import com.leapsea.aibrowser.ui.CenteredIconImageButton
import com.leapsea.aibrowser.ui.applySystemBarInsets
import com.leapsea.aibrowser.ui.bookmarks.BookmarkManagementContract
import com.leapsea.aibrowser.ui.bookmarks.BookmarkManagementActivity
import com.leapsea.aibrowser.ui.bookmarks.BookmarkTransferCoordinator
import com.leapsea.aibrowser.ui.bottomsheet.BottomSheetPresentation
import com.leapsea.aibrowser.ui.downloads.DownloadManagementActivity
import com.leapsea.aibrowser.ui.scan.ScanActivity
import com.leapsea.aibrowser.ui.scan.ScanResultActivity
import com.leapsea.aibrowser.ui.settings.SettingsActivity
import com.leapsea.aibrowser.ui.settings.BrowserDataTransferContract
import com.leapsea.aibrowser.ui.theme.ThemedActivity
import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import androidx.core.view.isVisible
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

class BrowserActivity : ThemedActivity(),
    AutomationSessionCoordinator.Listener,
    AutoBrowseCoordinator.Listener,
    NetworkAvailabilityListener,
    BrowsingDataClearGateway {
    private val viewModel: BrowserViewModel by viewModels()
    // 启动器按结果类型拆分，避免共享 requestCode 导致文件、书签和权限回调互相污染。
    private val webUploadLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        webUploadCoordinator.onResult(result.resultCode, result.data)
    }
    private val webUploadCameraPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        webUploadCoordinator.onCameraPermissionResult(granted)
    }
    private val bookmarkManagementLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        handleBookmarkManagementResult(result.resultCode, result.data)
    }
    private val scanLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        if (result.resultCode != RESULT_OK || !::tabManager.isInitialized || browserDataRestoreInProgress) return@registerForActivityResult
        // 结果页只提交用户点开的 URL；浏览器边界仍需再次校验再创建新 Tab。
        val url = ScanResultUrlPolicy.openableUrl(
            result.data?.getStringExtra(ScanResultActivity.EXTRA_OPEN_URL).orEmpty(),
        ) ?: return@registerForActivityResult
        runCatching { tabManager.createTab(url) }
            .onFailure { toast(getString(R.string.scan_open_failed)) }
    }
    // 设置中的收藏页可返回同一合同；Browser 仍是唯一负责 Tab 导航和首页刷新的边界。
    private val settingsLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val restoreToken = result.data
            ?.takeIf { result.resultCode == RESULT_OK }
            ?.getStringExtra(BrowserDataTransferContract.EXTRA_RESTORE_TOKEN)
        if (restoreToken != null) {
            restoreStagedBrowserData(restoreToken)
            return@registerForActivityResult
        }
        handleBookmarkManagementResult(result.resultCode, result.data)
    }
    // 启动器必须先于 onCreate 注册；结果交给自动化控制器中的启动协调器消费。
    private val notificationPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        if (::automation.isInitialized) automation.handleNotificationPermissionResult(granted)
    }
    /**
     * WebView 的 PermissionRequest 与 Android 危险权限是两层独立授权。
     * 启动器只负责系统层结果，网页来源、Tab 和请求对象仍由媒体协调器核验。
     * 多权限合同覆盖网站一次同时请求音视频的常见 WebRTC 场景。
     * 回调可能在 Activity 重建后返回；协调器未完成初始化时不能恢复旧网页请求。
     */
    private val webMediaRuntimePermissionLauncher: ActivityResultLauncher<Array<String>> = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (::webMediaPermissionCoordinator.isInitialized) {
            webMediaPermissionCoordinator.onRuntimePermissionResult(result)
        } else {
            // 恢复等待页没有网页控制器，但仍须消耗旧系统结果，避免槽位永久占用。
            // 此分支只丢弃身份，没有任何网站请求可被授权。
            viewModel.mediaPermissionResults.consumeResult()
        }
    }
    private lateinit var webMediaPermissionCoordinator: WebMediaPermissionCoordinator
    private lateinit var urlInput: EditText
    private lateinit var progress: ProgressBar
    private lateinit var floatingBall: TextView
    private lateinit var tabHost: FrameLayout
    private lateinit var webVideoPresentation: WebVideoPresentationController
    private lateinit var webVideoBackground: WebVideoBackgroundPlayback
    private lateinit var searchEngineTabsController: SearchEngineTabsController
    private var observedBookmarkTransferRevision = 0L
    // 状态只在主线程读写；它屏蔽 remove 后仍可能被锁外通知队列投递的旧回调。
    private var bookmarkTransferListenerActive = false
    private val bookmarkTransferListener = BookmarkTransferCoordinator.ImportListener { revision ->
        runOnUiThread {
            // 销毁或停止后可能仍有锁外回调排队，只有仍注册的可见页面可以重载内置首页。
            if (bookmarkTransferListenerActive && !isFinishing && !isDestroyed) {
                refreshInternalHomesForBookmarkRevision(revision)
            }
        }
    }
    // 下拉刷新容器的投影；手势判定在 BackgroundPlayableWebView，Activity 只决定刷新什么。
    private lateinit var pullToRefresh: PullToRefreshController
    // 点击链接后等待新文档渲染期间盖住旧页面的空白遮罩，只投影当前 Tab 的等待状态。
    private lateinit var pendingNavigationOverlay: View
    private val pendingNavigations = PendingNavigationTracker(::onPendingNavigationChanged)
    private lateinit var backButton: ImageButton
    private lateinit var forwardButton: ImageButton
    private lateinit var goButton: CenteredIconImageButton
    /** 控制器只投影当前 Tab，不持有 WebView 或网页授权对象。 */
    // URL 尾部间距由控制器随可见图标数恢复，地址栏布局不保存权限业务状态。
    private lateinit var webMediaIndicatorController: AddressBarMediaIndicatorController
    // 内置首页的地址栏标签模式；普通网页不受影响。
    private lateinit var homeAddressBar: HomeAddressBarController
    // 三个底部弹框的内容 Group 均为公共组件，业务层只持有强类型引用。
    // Tab 面板的渲染、拖拽与分组操作集中在控制器；Activity 只在 Tab 变化、返回键和生命周期节点调用它。
    private lateinit var tabPanel: TabPanelController
    // 浮球、自动化面板、队列弹框与自动化启动反馈集中在控制器；Activity 只转发协调器回调与页面事件。
    private lateinit var automation: AutomationUiController
    // 更多菜单的分页渲染与工具分发集中在控制器；需要 Activity 启动器的入口经其 Actions 回调。
    private lateinit var moreMenu: MoreMenuController
    private lateinit var tabManager: TabSessionManager
    private lateinit var autoBrowseEngine: SiteAutoBrowseEngine
    private val tabIntents = mutableMapOf<String, String>()
    private val tabFavicons = mutableMapOf<String, CapturedFavicon>()
    private val topFrameUrls = ConcurrentHashMap<String, String>()
    // WebView API 只在主线程读写；拦截线程通过快照获取每个 Tab 的实际 UA。
    private val tabUserAgents = ConcurrentHashMap<String, String>()
    // 文字选择栏中的搜索与翻译动作；选区文本不在 Activity 中保存。
    private val selectionActions by lazy {
        WebSelectionActionsController(
            activity = this,
            sessionManager = ::tabManagerOrNull,
            searchCoordinator = searchCoordinator,
            translateSelectedText = translation::translateSelectedText,
        )
    }
    // 链接长按菜单、下载交接与请求头快照集中由该控制器管理；UA 与顶层 URL 快照仍由 Activity 维护。
    private val webLinks by lazy {
        WebLinkActionsController(
            activity = this,
            graph = graph,
            sessionManager = ::tabManagerOrNull,
            userAgentFor = { tabId -> tabUserAgents[tabId] },
            topFrameUrlFor = { tabId -> topFrameUrls[tabId] },
        )
    }
    // 当前页收藏对话框；只由更多菜单入口打开，Activity 销毁时关闭。
    private val bookmarkEditor by lazy {
        CurrentPageBookmarkDialog(
            activity = this,
            graph = graph,
            sessionManager = ::tabManagerOrNull,
            isInternalHomeUrl = ::isInternalHomeUrl,
            capturedFavicon = { tabId -> tabFavicons[tabId] },
            hideOverlays = {
                hideMoreMenu()
                automation.hideAutomationMenu()
                hideTabList()
                hideKeyboardWithoutClearingWebFocus()
            },
            reloadInternalHomeTabs = ::reloadInternalHomeTabs,
        )
    }
    // 广告过滤、元素隐藏与注入脚本集中由该控制器管理；Activity 只在 WebView 生命周期节点调用它。
    // WebView 构造与 Chrome/WebViewClient 回调集中在工厂；页面状态表仍由 Activity 持有并共享给工厂。
    // 首次访问发生在 configureTabs 把 createWebView 交给 TabSessionManager 时，数据恢复等待页不会构造它。
    private val webViewFactory by lazy {
        BrowserWebViewFactory(
            activity = this,
            graph = graph,
            sessionManager = ::tabManagerOrNull,
            tabFavicons = tabFavicons,
            topFrameUrls = topFrameUrls,
            tabUserAgents = tabUserAgents,
            tabIntents = tabIntents,
            pendingNavigations = pendingNavigations,
            host = webViewHost,
        )
    }
    // 协作控制器按属性转发，读取时才触发各自的 lazy/lateinit，保持原有初始化时机。
    private val webViewHost = object : BrowserWebViewFactory.Host {
        override val contentFilter get() = this@BrowserActivity.contentFilter
        override val webVideoPresentation get() = this@BrowserActivity.webVideoPresentation
        override val webMediaPermissionCoordinator get() = this@BrowserActivity.webMediaPermissionCoordinator
        override val webUploadCoordinator get() = this@BrowserActivity.webUploadCoordinator
        override val translation get() = this@BrowserActivity.translation
        override val automation get() = this@BrowserActivity.automation
        override val autoBrowseEngine get() = this@BrowserActivity.autoBrowseEngine
        override val webLinks get() = this@BrowserActivity.webLinks

        // 网页进入全屏时只收起输入法，网页焦点仍保留给播放器的遥控器/键盘事件。
        override fun hideKeyboardWithoutClearingWebFocus() = this@BrowserActivity.hideKeyboardWithoutClearingWebFocus()

        // 进度与页面信息只由工厂在 activeTabId 匹配时投影，Activity 不再二次过滤。
        override fun renderPageLoadProgress(value: Int) = this@BrowserActivity.renderPageLoadProgress(value)

        // 地址栏草稿保护依赖 urlInput 焦点，必须留在 Activity，工厂不直接读写地址栏视图。
        override fun updateTabFromLivePageChange(tabId: String, url: String, observedTitle: String?) =
            this@BrowserActivity.updateTabFromLivePageChange(tabId, url, observedTitle)

        override fun updatePage(tabId: String, url: String, title: String) = viewModel.updatePage(tabId, url, title)

        // 内置首页判定与 favicon 压缩复用 Activity 同一实现，Tab 面板与收藏对话框读取结果一致。
        override fun isInternalHomeUrl(url: String) = this@BrowserActivity.isInternalHomeUrl(url)

        override fun encodeFavicon(icon: Bitmap) = this@BrowserActivity.encodeFavicon(icon)

        // 设置页修改字号/UA 时 Activity 也调用同一实现，新建实例与存量实例的生效规则一致。
        override fun applyTextZoom(webView: WebView, url: String?) = this@BrowserActivity.applyTextZoom(webView, url)

        override fun applyUserAgent(
            tabId: String,
            webView: WebView,
            desktopMode: Boolean,
            userAgentSettings: UserAgentSettings,
        ) = this@BrowserActivity.applyUserAgent(tabId, webView, desktopMode, userAgentSettings)

        // 外跳资格依赖窗口焦点、Tab 可见性与透明度，只有 Activity 能给出可信判定。
        override fun cancelExternalNavigationForTab(tabId: String) =
            this@BrowserActivity.cancelExternalNavigationForTab(tabId)

        override fun isEligibleExternalNavigation(tabId: String, webView: WebView, request: WebResourceRequest) =
            this@BrowserActivity.isEligibleExternalNavigation(tabId, webView, request)

        override fun requestExternalNavigation(tabId: String, rawUrl: String) =
            this@BrowserActivity.requestExternalNavigation(tabId, rawUrl)

        override fun renderPageChrome(internalHome: Boolean) = this@BrowserActivity.renderPageChrome(internalHome)

        override fun refreshSearchEngineTabs(url: String?) = this@BrowserActivity.refreshSearchEngineTabs(url)

        override fun refreshNavigationControls() = this@BrowserActivity.refreshNavigationControls()

        override fun syncAddressBarFromPage(url: String, preserveDraft: Boolean) =
            this@BrowserActivity.syncAddressBarFromPage(url, preserveDraft)

        override fun submitHomeAddressInput(webView: WebView, input: String) =
            this@BrowserActivity.submitHomeAddressInput(webView, input)

        override fun toast(message: String) = this@BrowserActivity.toast(message)
    }
    private val contentFilter by lazy {
        BrowserContentFilterController(
            activity = this,
            graph = graph,
            liveWebViews = { if (::tabManager.isInitialized) tabManager.liveTabs().map { it.webView } else emptyList() },
            isInternalPage = ::isInternalHomeUrl,
        )
    }
    // 备份恢复已销毁旧 WebView 时，onResume 不能再投影旧会话或设置。
    private var browserDataRestoreInProgress = false
    private var appliedUserAgentSettings: UserAgentSettings? = null
    private var appliedWebDisplaySettings: WebDisplaySettings? = null
    private val systemDefaultUserAgent by lazy { WebSettings.getDefaultUserAgent(this) }
    // 同一 Activity 最多持有一个网页文件选择回调；新请求、页面离开、Tab 关闭和销毁都会先取消旧回调。
    private val webUploadCoordinator: WebUploadCoordinator by lazy {
        WebUploadCoordinator(
            activity = this,
            results = viewModel.uploadResults,
            cameraPermissionResults = viewModel.uploadCameraPermissionResults,
            launchPicker = { webUploadLauncher.launch(it) },
            requestCameraPermission = { webUploadCameraPermissionLauncher.launch(Manifest.permission.CAMERA) },
            isSourceCurrent = ::isActiveWebMediaRequestContext,
            showMessage = { toast(getString(it)) },
        )
    }
    // 网页翻译（整页开关、语种识别、动态轮询、选区翻译）集中由该控制器管理；
    // 未触发翻译时控制器内不创建 Translator，冷启动不会绑定翻译进程。
    private val translation by lazy {
        PageTranslationController(
            activity = this,
            graph = graph,
            sessionManager = ::tabManagerOrNull,
            isInternalPage = ::isInternalHomeUrl,
            translationToggle = { if (::moreMenu.isInitialized) moreMenu.translationToggle() else null },
            hideMoreMenu = ::hideMoreMenu,
            launchSettings = { intent -> settingsLauncher.launch(intent) },
        )
    }

    @androidx.annotation.VisibleForTesting
    internal var graphOverride: com.leapsea.aibrowser.AppGraph? = null

    private val graph by lazy { graphOverride ?: appGraph }
    /** 搜索会话属于当前 Activity，不进入进程级 AppGraph 或持久化层。 */
    private val searchCoordinator by lazy {
        BrowserSearchCoordinator(
            graph.searchEngineRepository,
            graph.searchEngineSelectionRepository,
        )
    }
    private val coordinator by lazy { graph.sessionCoordinator }
    private val autoBrowseCoordinator by lazy { graph.autoBrowseCoordinator }
    /** 外跳确认只属于当前 Activity，不得进入进程级会话或持久化层。 */
    private val externalNavigationController by lazy {
        BrowserExternalNavigationController(
            activity = this,
            isSourceVisible = ::isExternalNavigationSourceVisible,
            showMessage = { messageRes -> toast(getString(messageRes)) },
        )
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_browser)
        applySystemBarInsets(findViewById(R.id.browser_root))
        bindViews()
        // 全屏只接受当前前台 Tab 的实例，后台网页不能抢占屏幕或进入视频小窗。
        webVideoPresentation = WebVideoPresentationController(
            activity = this,
            browserContent = findViewById(R.id.browser_root),
            settings = { graph.videoPlaybackSettingsRepository.load() },
            cookieReader = { page ->
                val cookies = graph.webViewProfileManager.cookieManager(page)
                ({ url -> runCatching { cookies.getCookie(url) }.getOrNull() })
            },
            activeTabId = { if (::tabManager.isInitialized) tabManager.activeTabId else null },
            selectTab = { tabId -> if (::tabManager.isInitialized) tabManager.selectTab(tabId) },
            pinSourceTab = { tabId -> if (::tabManager.isInitialized) tabManager.updateMediaPinnedTab(tabId) },
        ) { tabId, page ->
            ::tabManager.isInitialized && !browserDataRestoreInProgress &&
                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) &&
                tabManager.activeTab()?.let { it.id == tabId && it.webView === page } == true
        }
        // 熄屏 / 后台播放只跟随当前前台 Tab；恢复数据期间不探测任何页面。
        webVideoBackground = WebVideoBackgroundPlayback(
            activity = this,
            settings = { graph.videoPlaybackSettingsRepository.load() },
        ) {
            if (!::tabManager.isInitialized || browserDataRestoreInProgress) {
                null
            } else {
                tabManager.activeTab()?.let { tab -> tab.webViewOrNull?.let { tab.id to it } }
            }
        }
        // 先订阅操作阶段，再决定是否装配浏览器，覆盖完成发生在 onCreate/onStart 之间的窗口。
        graph.browserDataRestoreSession.state.observe(this) { state ->
            if (!state.running && state.phase != BrowserRestorePhase.IDLE) finishBrowserDataRestore()
        }
        if (graph.browserDataRestoreSession.current.phase != BrowserRestorePhase.IDLE) {
            // 恢复中的重建页只等待操作终态，不能从半完成的存储重新创建 WebView。
            browserDataRestoreInProgress = true
            // 等待页不注册浏览器业务监听，也不允许触摸尚未装配的控制器。
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
            return
        }
        // 地址栏 View 就绪后再组装协调器；随后的 Tab 恢复才能安全投影首个页面状态。
        webMediaPermissionCoordinator = createWebMediaPermissionCoordinator()
        viewModel.chrome.observe(this, ::renderBrowserChromeState)
        translation.start()
        graph.automationNetworkGuard.start()
        graph.siteCheckInResultRecorder.start(graph.siteCheckInCoordinator)
        graph.automationTaskStatusPublisher.start()
        // 新进程的任务概览为空；主动刷新可立即覆盖 Launcher 缓存的旧 RemoteViews，而不会恢复旧任务。
        AutomationWidgetUpdater.refreshAll(applicationContext)
        autoBrowseEngine = SiteAutoBrowseEngine(
            configProvider = graph.siteAutoBrowseConfigProvider,
            extractionModel = graph.topicExtractionModel,
            coordinator = autoBrowseCoordinator,
            topicReplyHistory = graph.topicReplyHistory,
            groupAutomationBoundary = graph.groupAutomationBoundary,
            boundaryGroupKey = graph.groupProfileBoundaryKeyPolicy::resolve,
            // 自动浏览只能按任务 tabId 取 WebView，切换前台 Tab 不得改变执行目标。
            taskTabWebViewProvider = { taskTabId -> tabManager.findTab(taskTabId)?.webViewOrNull },
        )
        contentFilter.refresh()
        contentFilter.updateStaleSubscriptions()
        configureGlobalWebViewFeatures()
        // Group 元数据可能在异常退出时晚于 Tab 写入；先保护所有被 Tab 引用的 Profile，
        // 再交由 TabSessionManager 补齐缺失 Group，避免把仍有页面的隔离 Cookie 误删。
        val activeProfileGroupIds = graph.browserTabRepository.listGroups()
            .mapTo(linkedSetOf()) { it.id }
            .apply {
                addAll(graph.browserTabRepository.listTabs().map { it.groupId })
            }
        graph.webViewProfileManager.reconcileProfiles(activeProfileGroupIds)
        configureControls()
        configureBackNavigation()
        configureTabs()
        // 已恢复的 Activity 只还原 Tab，不重放此前已执行的外部打开命令。
        // 恢复期间新到达的外部命令显式交接一次，不能与原启动 Intent 混为一谈。
        if (savedInstanceState == null || intent.getBooleanExtra(REPLAY_AFTER_RESTORE, false)) {
            intent.removeExtra(REPLAY_AFTER_RESTORE)
            handleBrowserViewIntent(intent)
        }
        BrowsingDataClearRegistry.register(this)
        coordinator.addListener(this)
        autoBrowseCoordinator.addListener(this)
        automation.start()
        graph.networkMonitor.addListener(this)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        // 外部打开命令在恢复完成前暂存于当前 Intent，避免向半恢复的 TabManager 写入。
        if (browserDataRestoreInProgress) intent.putExtra(REPLAY_AFTER_RESTORE, true)
        else handleBrowserViewIntent(intent)
    }

    /** 选区菜单的追加与执行由 [selectionActions] 负责；这里只转发系统回调。 */
    override fun onActionModeStarted(mode: ActionMode) {
        super.onActionModeStarted(mode)
        selectionActions.onActionModeStarted(mode)
    }

    private fun handleBrowserViewIntent(source: Intent) {
        if (!::tabManager.isInitialized) return

        when (source.action) {
            ACTION_OPEN_AUTOMATION_TASK -> {
                source.action = null
                val taskId = source.getStringExtra(EXTRA_AUTOMATION_TASK_ID).orEmpty()
                val targetTab = resolveAutomationTaskTab(taskId)
                if (targetTab == null) {
                    toast(getString(R.string.automation_task_no_longer_available))
                    return
                }
                hideTabList()
                automation.hideAutomationMenu()
                hideMoreMenu()
                tabManager.selectTab(targetTab.id)
                return
            }
            ACTION_WIDGET_SEARCH -> {
                // 消费后清空 action，避免 Activity 重建时再次执行桌面快捷动作。
                source.action = null
                hideTabList()
                automation.hideAutomationMenu()
                hideMoreMenu()
                // 首页标签模式下输入框不可见，统一经控制器恢复可见后再聚焦并弹出输入法。
                homeAddressBar.beginEditing()
                return
            }
            ACTION_WIDGET_BOOKMARKS -> {
                source.action = null
                bookmarkManagementLauncher.launch(Intent(this, BookmarkManagementActivity::class.java))
                return
            }
            ACTION_WIDGET_DOWNLOADS -> {
                source.action = null
                startActivity(Intent(this, DownloadManagementActivity::class.java))
                return
            }
        }

        val target = BrowserViewIntentPolicy.resolve(
            action = source.action,
            dataUrl = source.dataString,
            launchedFromHistory = source.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0,
        ) ?: return
        hideTabList()
        automation.hideAutomationMenu()
        hideMoreMenu()
        runCatching { tabManager.createTabInNewGroup(target) }
            .onSuccess { source.action = null }
            .onFailure { toast(getString(R.string.tab_limit_reached, MAX_TABS)) }
    }

    /**
     * 组签到的快照槽保存 groupId，其他任务才能直接按 tabId 解析。
     * 外部组件只提交不透明 taskId，Browser 进程再用当前脱敏概览解析目标。
     * taskId 不存在、任务已结束或 Tab 已关闭时返回 null，不从字符串猜测 URL。
     * 签到临时 WebView 不属于用户 Tab 列表，因此返回该分组第一个仍存活页面。
     * 普通规则和自动浏览直接使用快照 tabId，仍需确认当前 TabSessionManager 持有实例。
     * 解析只用于用户点击动作，不改变任务状态或自动恢复已经结束的任务。
     */
    private fun resolveAutomationTaskTab(taskId: String): com.leapsea.aibrowser.ui.tabs.BrowserTabSession? {
        // 不从 taskId 的前缀或文本内容猜测 Tab，路由关系必须来自当前任务快照。
        // 组签到的临时执行页不在 TabManager 中，因此只能返回所属分组的可见页。
        val task = graph.automationTaskStatusReader.readOverview().tasks
            .firstOrNull { it.taskId == taskId } ?: return null
        return if (task.kind == com.leapsea.aibrowser.domain.taskstatus.AutomationTaskKind.SITE_CHECK_IN) {
            tabManager.allTabs().firstOrNull { it.groupId == task.tabId }
        } else {
            tabManager.findTab(task.tabId)
        }
    }

    override fun onRestart() {
        // 管理页修改引擎后没有页面导航回调，必须主动刷新临时搜索 chrome。
        super.onRestart()
        // 等待恢复的 Activity 没有可用 Tab，返回前台也不能触发页面刷新。
        if (browserDataRestoreInProgress) return
        reloadInternalHomeTabs()
        refreshSearchChromeForActiveTab()
        applyUpdatedUserAgentSettings()
        contentFilter.refresh()
    }

    private fun bindViews() {
        urlInput = findViewById(R.id.url_input)
        progress = findViewById(R.id.page_progress)
        floatingBall = findViewById(R.id.floating_ball)
        tabHost = findViewById(R.id.tab_host)
        pendingNavigationOverlay = findViewById(R.id.page_pending_navigation_overlay)
        pullToRefresh = PullToRefreshController(
            refreshLayout = findViewById<SwipeRefreshLayout>(R.id.page_refresh),
            activeWebView = { tabManagerOrNull()?.activeTab()?.webViewOrNull as? BackgroundPlayableWebView },
            reloadActivePage = ::reloadActivePageFromPull,
            indicatorColor = themeColor(R.attr.appPrimaryColor),
            indicatorBackgroundColor = getColor(R.color.surface),
        )
        searchEngineTabsController = SearchEngineTabsController(
            scrollView = findViewById(R.id.search_engine_tabs),
            container = findViewById(R.id.search_engine_tabs_container),
            toolbarDivider = findViewById(R.id.toolbar_top_divider),
            primaryColor = themeColor(R.attr.appPrimaryColor),
            regularTextColor = getColor(R.color.text_primary),
            dividerColor = getColor(R.color.divider),
            currentDescription = { name -> getString(R.string.search_engine_current_description, name) },
            switchDescription = { name -> getString(R.string.search_engine_switch_description, name) },
            onEngineRequested = ::onSearchEngineRequested,
        )
        backButton = findViewById(R.id.back_button)
        forwardButton = findViewById(R.id.forward_button)
        goButton = findViewById(R.id.go_button)
        webMediaIndicatorController = AddressBarMediaIndicatorController(
            urlInput = urlInput,
            actionSlotWidth = goButton.layoutParams.width,
            container = findViewById(R.id.web_media_indicator_container),
            cameraIndicator = findViewById(R.id.web_camera_indicator),
            microphoneIndicator = findViewById(R.id.web_microphone_indicator),
            sniffIndicator = findViewById(R.id.web_sniff_indicator),
            primaryColor = themeColor(R.attr.appPrimaryColor),
            regularColor = getColor(R.color.text_secondary),
        )
        // 嗅探图标只在当前 Tab 开启时可见，点击回到该 Tab 的嗅探页。
        findViewById<View>(R.id.web_sniff_indicator).setOnClickListener { openResourceSniffForActiveTab() }
        homeAddressBar = HomeAddressBarController(
            urlInput = urlInput,
            homeLabel = findViewById(R.id.address_bar_home_label),
            goButton = goButton,
            scanButton = findViewById(R.id.address_bar_scan_button),
            isActiveTabInternalHome = ::isActiveTabInternalHome,
            endEditing = ::clearAddressBarFocusAndHideKeyboard,
        )
        homeAddressBar.bind(onScan = { scanLauncher.launch(Intent(this, ScanActivity::class.java)) })
        tabPanel = TabPanelController(
            activity = this,
            graph = graph,
            sessionManager = ::tabManagerOrNull,
            themeColor = ::themeColor,
            isInternalPage = ::isInternalHomeUrl,
            configuredHomeUrl = ::configuredHomeUrl,
            capturedFavicon = { tabId -> tabFavicons[tabId] },
            hideOtherPanels = {
                hideMoreMenu()
                automation.hideAutomationMenu()
            },
            hideFloatingBall = { floatingBall.visibility = View.GONE },
            onHidden = ::renderPageChromeForActiveTab,
        )
        // 控制器构造时即投影浮球的初始背景透明度，避免首帧显示 XML 的全不透明填充。
        automation = AutomationUiController(
            activity = this,
            graph = graph,
            floatingBall = floatingBall,
            sessionManager = ::tabManagerOrNull,
            autoBrowseEngineProvider = { if (::autoBrowseEngine.isInitialized) autoBrowseEngine else null },
            pageIntent = { tabId -> tabIntents[tabId] },
            themeColor = ::themeColor,
            isInternalHomeUrl = ::isInternalHomeUrl,
            requestNotificationPermission = {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
            },
            hideOtherPanels = {
                hideMoreMenu()
                hideTabList()
            },
            onAutomationTabsChanged = { activeTabIds -> tabPanel.refreshAutomationBadges(activeTabIds) },
            onPageAutomationChanged = ::renderFloatingBallVisibility,
        )
        moreMenu = MoreMenuController(
            activity = this,
            graph = graph,
            floatingBall = floatingBall,
            sessionManager = ::tabManagerOrNull,
            isInternalHomeUrl = ::isInternalHomeUrl,
            homeUrl = ::homeFallbackUrl,
            actions = moreMenuActions,
        )
        applyPanelTransparency(moreMenu.moreMenuPanel)
    }

    /** 更多菜单中依赖本 Activity 结果启动器或其他控制器的入口。 */
    private val moreMenuActions = object : MoreMenuController.Actions {
        override fun hideOtherPanels() {
            automation.hideAutomationMenu()
            hideTabList()
        }

        override fun openBookmarks() {
            bookmarkManagementLauncher.launch(Intent(this@BrowserActivity, BookmarkManagementActivity::class.java))
        }

        override fun editCurrentBookmark() {
            bookmarkEditor.showBookmarkDialog()
        }

        override fun openScanner() {
            scanLauncher.launch(Intent(this@BrowserActivity, ScanActivity::class.java))
        }

        override fun openSettings() {
            // 设置页据此标注当前页需要的源语种模型；未开启翻译时为 null。
            val sourceTag = translation.resolvedSourceLanguageTag(tabManager.activeTabId)
            settingsLauncher.launch(SettingsActivity.settingsIntent(this@BrowserActivity, sourceTag))
        }

        override fun onTranslationToggleChanged(enabled: Boolean) {
            translation.onTranslationToggleChanged(enabled)
        }

        override fun renderTranslationToggle() {
            translation.renderTranslationUi()
        }
    }

    /**
     * Activity Result 启动器必须先于 onCreate 注册，协调器则等待地址栏 View 就绪后组装。
     * Coordinator 集中持有短生命周期 PermissionRequest，Activity 只提供 Tab 身份校验。
     * 系统权限被拒绝后沿用全局 Toast 反馈，不向页面 DOM 注入错误内容。
     * 各回调均在主线程触碰 WebView、Dialog 和地址栏，避免跨线程响应平台请求。
     */
    private fun createWebMediaPermissionCoordinator(): WebMediaPermissionCoordinator =
        WebMediaPermissionCoordinator(
            activity = this,
            runtimeResults = viewModel.mediaPermissionResults,
            launchRuntimePermissions = webMediaRuntimePermissionLauncher::launch,
            isRequestContextValid = ::isActiveWebMediaRequestContext,
            onIndicatorStateChanged = ::onWebMediaIndicatorStateChanged,
            onRuntimePermissionDenied = {
                // 系统弹框已表达具体权限，结果提示保持简短且不破坏浏览器布局。
                toast(getString(R.string.web_media_permission_system_denied))
            },
        )

    @SuppressLint("WebViewApiAvailability")
    private fun configureGlobalWebViewFeatures() {
        WebView.setWebContentsDebuggingEnabled(BuildConfig.DEBUG)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.START_SAFE_BROWSING)) {
            WebViewCompat.startSafeBrowsing(this, null)
        }
    }

    private fun configureTabs() {
        // 首次创建和恢复已有 Tab 都会在下方装载 WebView；先让空宿主接收初始焦点，
        // 避免地址栏在页面加载前成为默认输入目标，也不干预之后的主动编辑。
        tabHost.isFocusableInTouchMode = true
        tabHost.requestFocus()
        tabManager = TabSessionManager(
            host = tabHost,
            repository = graph.browserTabRepository,
            focusStrategy = PooledWebViewFocusStrategy(),
            webViewFactory = webViewFactory::createWebView,
            engineFactory = { tabId ->
                WebAutomationEngine(tabId, graph.automationRepository, coordinator)
            },
            // 关闭 Tab 同时撤销该页面上传回调，系统选择器返回后只能丢弃旧结果。
            beforeTabClosed = { tabId, _ ->
                webUploadCoordinator.cancel(tabId)
                // 关闭 Tab 必须先拒绝仍在等待的系统/网页权限请求，再释放 WebView。
                webMediaPermissionCoordinator.onTabClosed(tabId)
                translation.onTabClosed(tabId)
                // Tab 关闭同时撤销记录响应开关与 Cookie 来源，不只是清空列表。
                graph.networkRequestRepository.releaseTab(tabId)
                // 嗅探开关按 Tab 生效，关闭后不得残留给复用同一 ID 的新 Tab。
                graph.resourceSniffRepository.releaseTab(tabId)
                tabUserAgents.remove(tabId)
                tabFavicons.remove(tabId)
                topFrameUrls.remove(tabId)
                automation.onTabClosed(tabId)
                cancelExternalNavigationForTab(tabId)
                coordinator.pause(tabId, "TAB_CLOSED")
                if (autoBrowseCoordinator.currentState().tabId == tabId) {
                    autoBrowseEngine.stop(AutoBrowseMessage.TabClosed)
                }
                tabIntents.remove(tabId)
            },
            beforeWebViewReleased = { tabId, webView, rendererGone ->
                // 渲染器已退出时只移除本地视图，不能再调用失效 Chromium 的全屏回调。
                webVideoPresentation.onWebViewReleased(tabId, webView, rendererGone)
                webVideoBackground.onSourceReleased(tabId, webView)
                webUploadCoordinator.cancel(tabId)
                // LRU 与渲染器恢复都会走这里，权限图标不能依附已经回收的实例。
                webMediaPermissionCoordinator.onWebViewReleased(tabId)
                translation.onWebViewReleased(tabId)
                contentFilter.onWebViewReleased(webView, rendererGone)
                tabUserAgents.remove(tabId)
                topFrameUrls.remove(tabId)
                cancelExternalNavigationForTab(tabId)
                // 实例回收后不会再有页面回调结束等待，遮罩状态随实例一并撤销。
                pendingNavigations.finish(tabId)
            },
            onWebViewInitialized = { tabId, webView ->
                // 普通初始化不改变任务；renderer 重建时让运行中自动浏览更换实例引用。
                autoBrowseEngine.onTaskWebViewAvailable(tabId, webView)
            },
            beforeGroupReleased = { groupId, webView ->
                // TabSessionManager 先释放数据再删除 group；必须在清站点数据前终止临时签到 WebView。
                graph.siteCheckInCoordinator.onTargetGroupRemoved(groupId)
                graph.webViewProfileManager.clearBrowsingData(webView)
            },
            onGroupDeleted = { groupId ->
                // 删除目标 Profile 前结束其签到，避免临时 WebView 继续访问已释放的数据分区。
                graph.siteCheckInCoordinator.onTargetGroupRemoved(groupId)
                graph.webViewProfileManager.delete(groupId)
            },
            onSelectionChanged = ::onTabSelected,
            onTabsChanged = ::onTabsChanged,
            onDesktopModeChanged = ::onDesktopModeChanged,
            defaultTitle = { getString(R.string.tab_default_title) },
            defaultGroupName = { position -> getString(R.string.tab_group_default_name, position + 1) },
            initialLiveWebViewLimit = graph.tabWebViewPoolSettingsRepository.load().maxLiveWebViews,
            // SPA 标题与网址变化频繁，交给后台串行队列写库，避免主线程 SQLite I/O。
            pageMetadataWriter = graph.tabMetadataWriter::enqueue,
        )
        tabManager.restoreOrCreate(homeFallbackUrl())
        if (!graph.webViewProfileManager.isSupported) {
            toast(getString(R.string.tab_group_isolation_unavailable))
        }
        appliedUserAgentSettings = graph.userAgentSettingsRepository.load()
        appliedWebDisplaySettings = graph.webDisplaySettingsRepository.load()
    }

    /**
     * SPA 的标题和地址变化可能以任意顺序到达；统一入口确保每次都写回同一 Tab，且只有
     * 实际 location 变化才同步地址栏。用户正在编辑地址栏时保留草稿，不被页面事件覆盖。
     */
    private fun updateTabFromLivePageChange(tabId: String, url: String, observedTitle: String?) {
        val tab = tabManager.findTab(tabId) ?: return
        val locationChanged = tab.url != url
        if (locationChanged) webUploadCoordinator.cancel(tabId)
        val title = if (isInternalHomeUrl(url)) {
            getString(R.string.internal_home_title)
        } else {
            observedTitle.orEmpty().ifBlank { tab.title.ifBlank { url } }
        }
        // WebView 可能重复派发相同 title/history；无变化时不写库，也不重复刷新已打开的列表。
        if (!locationChanged && tab.title == title) return
        tabManager.updateTab(tabId, url, title)
        if (!locationChanged || tabManager.activeTabId != tabId) return

        // 地址发生变化即撤销绑定旧页面的授权；重复的 history 回调由 Coordinator 幂等处理。
        automation.cancelCheckInForSourceChange(tabId, url)
        topFrameUrls[tabId] = url
        refreshSearchEngineTabs(url)
        // SPA 的 pushState 不是用户发起的导航，地址栏正在编辑时保留草稿与软键盘。
        if (!urlInput.hasFocus()) syncAddressBarFromPage(url)
        refreshNavigationControls()
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun configureControls() {
        goButton.setOnClickListener {
            // 等待新页面期间按钮显示旋转的加载图标，点击即停止加载并回到旧页面。
            if (stopPendingNavigation()) return@setOnClickListener
            executeAddressBarAction(animateReload = true)
        }
        backButton.setOnClickListener {
            // 等待新页面期间“返回”即放弃本次跳转，停留在点击前的页面。
            if (stopPendingNavigation()) return@setOnClickListener
            tabManager.activeTab()?.webView?.goBack()
        }
        forwardButton.setOnClickListener { tabManager.activeTab()?.webView?.goForward() }
        findViewById<View>(R.id.home_button).setOnClickListener {
            tabManager.activeTab()?.webView?.loadUrl(homeFallbackUrl())
        }
        moreMenu.bind()
        tabPanel.bind()
        automation.bind()
        urlInput.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_GO) {
                executeAddressBarAction()
                true
            } else false
        }
        urlInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit

            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) {
                refreshAddressBarAction()
            }

            override fun afterTextChanged(text: Editable?) = Unit
        })
    }

    private fun isEligibleExternalNavigation(
        tabId: String,
        webView: WebView,
        request: WebResourceRequest,
    ): Boolean = request.isForMainFrame &&
        request.hasGesture() &&
        !isFinishing &&
        !isDestroyed &&
        hasWindowFocus() &&
        tabManager.activeTabId == tabId &&
        tabManager.activeTab()?.webView === webView &&
        webView.isVisible &&
        webView.alpha >= ACTIVE_TAB_ALPHA

    private fun requestExternalNavigation(tabId: String, rawUrl: String) {
        externalNavigationController.request(tabId, rawUrl)
    }

    private fun isExternalNavigationSourceVisible(tabId: String): Boolean {
        val webView = tabManager.activeTab()?.takeIf { it.id == tabId }?.webView ?: return false
        return !isFinishing &&
            !isDestroyed &&
            hasWindowFocus() &&
            webView.isVisible &&
            webView.alpha >= ACTIVE_TAB_ALPHA
    }

    private fun cancelExternalNavigationForTab(tabId: String) {
        externalNavigationController.cancelForTab(tabId)
    }

    private fun navigate(directUrl: String) {
        runCatching { RuleValidator.requireHttpUrl(directUrl) }
            .onSuccess {
                tabManager.activeTab()?.webView?.loadUrl(directUrl)
            }
            .onFailure { toast(getString(R.string.browser_invalid_url)) }
    }

    private fun configuredHomeUrl(): String = when (val destination = graph.homePageSettingsRepository.load()) {
        HomePageDestination.Bookmarks -> INTERNAL_HOME_URL
        is HomePageDestination.CustomUrl -> destination.url
    }

    private fun homeFallbackUrl(): String = configuredHomeUrl()

    override fun clearCookies(onComplete: () -> Unit) {
        val managers = profileRepresentativeTabs().mapNotNull { tab ->
            tabManager.withWebView(tab.id, graph.webViewProfileManager::cookieManager)
        }
        if (managers.isEmpty()) return onComplete()
        val remaining = AtomicInteger(managers.size)
        managers.forEach { manager ->
            manager.removeAllCookies {
                manager.flush()
                if (remaining.decrementAndGet() == 0) onComplete()
            }
        }
    }

    override fun clearCache() {
        profileRepresentativeTabs().forEach { tab ->
            tabManager.withWebView(tab.id) { webView -> webView.clearCache(true) }
        }
        // 显式预览正文同样属于可重建缓存，清理后不应再读取旧文件。
        tabManager.allTabs().forEach { tab -> graph.networkRequestRepository.clear(tab.id) }
    }

    override fun clearSiteStorage() {
        profileRepresentativeTabs().forEach { tab ->
            tabManager.withWebView(tab.id) { webView ->
                graph.webViewProfileManager.webStorage(webView).deleteAllData()
            }
        }
    }

    private fun profileRepresentativeTabs(): List<BrowserTabSession> {
        val tabs = tabManager.allTabs()
        return if (graph.webViewProfileManager.isSupported) {
            tabs.distinctBy(BrowserTabSession::groupId)
        } else {
            tabs.take(1)
        }
    }

    override fun clearHistoryAndResetTabsToHome() {
        // 绑定在旧页面上的任务，在该 Tab 被重置回首页后不得恢复。
        tabManager.allTabs().forEach { coordinator.pause(it.id, "BROWSING_HISTORY_CLEARED") }
        if (autoBrowseCoordinator.currentState().active) autoBrowseEngine.stop(AutoBrowseMessage.UserStopped)
        tabIntents.clear()
        tabFavicons.clear()
        // 行缓存不可跨越 Activity 生命周期，防止保留主题 Context 和旧点击闭包。
        tabPanel.clearRowCache()
        topFrameUrls.clear()
        tabManager.clearHistoryAndResetAllTabsToHome(homeFallbackUrl())
    }

    private fun handleBookmarkManagementResult(resultCode: Int, data: Intent?) {
        // 取消从不导航或刷新，避免用户仅浏览列表就产生页面副作用。
        if (resultCode != RESULT_OK) return
        // 数据修改与 URL 打开是正交结果；没有 URL 时仍要刷新已打开的内置首页。
        if (data?.getBooleanExtra(BookmarkManagementContract.EXTRA_CHANGED, false) == true) {
            reloadInternalHomeTabs()
        }
        val url = data?.getStringExtra(BookmarkManagementContract.EXTRA_OPEN_URL) ?: return
        // 结果 Intent 不可信，浏览页再次执行 HTTP(S) 校验后才交给 WebView。
        val safeUrl = runCatching { RuleValidator.requireHttpUrl(url).toString() }.getOrNull() ?: return
        val target = data.getStringExtra(BookmarkManagementContract.EXTRA_OPEN_TARGET)
            ?.let { runCatching { BookmarkManagementContract.OpenTarget.valueOf(it) }.getOrNull() }
            ?: BookmarkManagementContract.OpenTarget.CURRENT_TAB
        when (target) {
            BookmarkManagementContract.OpenTarget.CURRENT_TAB -> tabManager.activeTab()?.webView?.loadUrl(safeUrl)
            BookmarkManagementContract.OpenTarget.NEW_TAB_CURRENT_GROUP -> {
                val groupId = tabManager.activeTab()?.groupId ?: return
                runCatching { tabManager.createTabInGroup(groupId, safeUrl) }
                    .onFailure { toast(getString(R.string.tab_limit_reached, MAX_TABS)) }
            }
            BookmarkManagementContract.OpenTarget.NEW_GROUP -> runCatching {
                tabManager.createTabInNewGroup(safeUrl)
            }.onFailure { toast(getString(R.string.tab_limit_reached, MAX_TABS)) }
        }
    }

    /**
     * 先销毁旧 WebView/自动化运行态，再在 I/O 线程覆盖数据，从时序上阻断旧 Tab 回写新快照。
     * 交接 Intent 只有一次性 token；快照不进 Binder、Bundle 或临时文件。
     * token 消费失败时不触碰现有状态，用户仍可继续使用当前页面。
     * 成功消费后立即设置恢复门，onResume 不再投影即将失效的会话。
     * 翻译监听和页面翻译器先释放，防止其持有旧 WebView。
     * 自动化会话统一暂停，避免后台动作继续操作已经导出的 Tab 标识。
     * 签到任务只在实际运行时取消，不创建额外历史记录。
     * 自动浏览引擎与 TabManager 都在数据库事务前销毁。
     * 数据库和偏好覆盖放到单线程 I/O 执行器，保持写入顺序确定。
     * Cookie 依赖 WebView 主线程 API，由进程级 RestoreSession 在持久化提交后接力。
     * Profile 能力不兼容时仅跳过 Cookie，不回滚其他已确认数据。
     * 语言设置在恢复结束后应用，确保重建页面采用导入语言。
     * Activity 重建会从新的数据库事实源创建 group、Tab 和 WebView。
     * 持久化阶段失败时协调器执行回滚，随后重建当前 Activity 恢复运行态。
     * 整条路径不安装 APK、不请求存储权限，也不保留外部文档 URI。
     * 恢复结果仅报告 Cookie 条目计数，不把来源 URL 或值写入日志。
     */
    private fun restoreStagedBrowserData(token: String) {
        // 暂存令牌必须一次消费，失效令牌不能触发会话销毁或数据覆盖。
        val backup = graph.browserDataBackupCoordinator.consumeStagedRestore(token)
        if (backup == null) {
            toast(getString(R.string.browser_data_import_failed))
            return
        }
        browserDataRestoreInProgress = true
        // 持久化和 Cookie 阶段都禁止用户动作写回已销毁会话的旧元数据。
        window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE)
        translation.release()
        coordinator.pauseAll(BROWSER_DATA_RESTORE_MESSAGE)
        if (graph.siteCheckInCoordinator.currentState().active) graph.siteCheckInCoordinator.cancel()
        if (::autoBrowseEngine.isInitialized) autoBrowseEngine.destroy()
        if (::tabManager.isInitialized) tabManager.destroy()

        // 从这里起任务只持有 applicationContext，旧 Activity 销毁不会停止提交。
        graph.browserDataRestoreSession.start(backup)
    }

    /** 生命周期观察只消费完成结果，业务写入不再依赖旧 Activity 的 runOnUiThread 回调。 */
    private fun finishBrowserDataRestore() {
        // 结果消费门归进程所有，两个先后重建的页面不会各显示一次成功。
        val result = graph.browserDataRestoreSession.consumeFinished() ?: return
        val message = when (result.phase) {
            BrowserRestorePhase.SUCCEEDED -> getString(
                R.string.browser_data_imported,
                browserDataCookieRestoreStatus(requireNotNull(result.cookieResult)),
            )
            BrowserRestorePhase.INTERRUPTED -> getString(R.string.browser_data_restore_interrupted)
            else -> getString(R.string.browser_data_import_failed)
        }
        // 终态后从事实源装配新页面，旧的 WebView 引用不参与恢复。
        toast(message)
        recreate()
    }

    private fun browserDataCookieRestoreStatus(result: CookieRestoreResult): String = when {
        result.skippedReason != null -> getString(R.string.browser_data_cookie_restore_skipped)
        result.failedEntries > 0 -> getString(
            R.string.browser_data_cookie_restore_partial,
            result.restoredEntries,
            result.failedEntries,
        )
        else -> getString(R.string.browser_data_cookie_restored, result.restoredEntries)
    }

    private fun reloadInternalHomeTabs() {
        if (!::tabManager.isInitialized) return
        tabManager.liveTabs()
            .filter { isInternalHomeUrl(it.webView.url ?: it.url) }
            .forEach { it.webView.reload() }
    }

    /** 各控制器按需读取 TabSessionManager；数据恢复等待页尚未装配时返回 null，控制器据此跳过操作。 */
    private fun tabManagerOrNull(): TabSessionManager? = if (::tabManager.isInitialized) tabManager else null

    private fun isInternalHomeUrl(url: String): Boolean =
        url.substringBefore('#').substringBefore('?') == INTERNAL_HOME_URL

    private fun onTabSelected(tab: BrowserTabSession) {
        webVideoPresentation.onTabSelected(tab.id)
        webVideoBackground.onTabSelected(tab.id)
        // 先作废上一 Tab 的在途回调，再投影新 Tab 开关并决定是否续译。
        translation.onActiveTabChanged(tab.id)
        // Tab 已切换后再取消旧来源请求，使状态回调不会覆盖新地址栏。
        webMediaPermissionCoordinator.onTabSelected(tab.id)
        externalNavigationController.onActiveTabChanged(tab.id)
        hideKeyboardWithoutClearingWebFocus()
        val url = tab.webView.url ?: tab.url
        val internalHome = isInternalHomeUrl(url)
        viewModel.selectTab(tab.id, url, tab.title, tab.webView.progress)
        renderPageChrome(internalHome)
        renderPageLoadProgress(tab.webView.progress)
        refreshSearchEngineTabs(url)
        syncAddressBarFromPage(url)
        refreshNavigationControls()
        renderActiveWebMediaIndicators()
        renderActiveResourceSniffIndicator()
        translation.renderTranslationUi()
        // 刷新指示器不跨 Tab 保留；新 Tab 若仍在等待链接返回，继续显示其遮罩与目标地址。
        pullToRefresh.finishRefreshing()
        renderPendingNavigation()
        pendingNavigations[tab.id]?.let { syncAddressBarFromPage(it.targetUrl) }
        if (!internalHome) {
            // 只有此处的当前 Tab 会恢复 IDLE/MONITORING 翻译流水线。
            translation.onTabActivated(tab)
        }
        automation.refresh()
    }

    /**
     * 网页媒体授权只接受当前前台 Tab 的存活 WebView。
     * 后台自动化页面不能弹出敏感权限界面，也不能借用当前 Tab 的 Android 授权。
     * 页面在系统权限弹框期间发生导航时，URL 校验会让旧请求失效。
     * 渲染器异常退出或 LRU 回收后，实例校验会拒绝向替换后的 WebView 交付旧结果。
     * 内置首页属于应用内容，不提供真实媒体采集入口。
     */
    private fun isActiveWebMediaRequestContext(
        tabId: String,
        webView: WebView,
        pageUrl: String?,
    ): Boolean {
        // 数据恢复等待页尚未装配 TabManager，不能把旧页面回调视为有效来源。
        if (!::tabManager.isInitialized || browserDataRestoreInProgress) return false
        if (isFinishing || isDestroyed || pageUrl == null || isInternalHomeUrl(pageUrl)) return false
        val tab = tabManager.findTab(tabId) ?: return false
        return tabManager.activeTabId == tabId && tab.webViewOrNull === webView && webView.url == pageUrl
    }

    /**
     * 后台 Tab 的状态变化只更新内存，不能占用当前地址栏空间。
     * emphasized 是一次性视觉事件，不会在普通 Tab 回切时重新闪烁。
     */
    private fun onWebMediaIndicatorStateChanged(
        tabId: String,
        resources: Set<WebMediaResource>,
        emphasized: Set<WebMediaResource>,
    ) {
        if (!::tabManager.isInitialized || tabManager.activeTabId != tabId ||
            !::webMediaIndicatorController.isInitialized
        ) return
        webMediaIndicatorController.render(resources, emphasized)
    }

    /**
     * Tab 回切只恢复稳定图标颜色；权限请求发生时的短动画不会跨 Tab 重放。
     * 没有媒体状态时控制器同步恢复 URL 输入框原始尾部间距。
     */
    private fun renderActiveWebMediaIndicators() {
        if (!::webMediaIndicatorController.isInitialized) return
        val tabId = tabManager.activeTabId
        webMediaIndicatorController.render(
            tabId?.let(webMediaPermissionCoordinator::resourcesFor).orEmpty(),
        )
    }

    private fun isActiveTabInternalHome(): Boolean {
        val tab = tabManagerOrNull()?.activeTab() ?: return false
        return isInternalHomeUrl(tab.webView.url ?: tab.url)
    }

    /** 首页搜索框提交：只接受当前前台 Tab 仍停留在首页的请求，旧页面的延迟回调直接忽略。 */
    private fun submitHomeAddressInput(webView: WebView, input: String) {
        val tab = tabManagerOrNull()?.activeTab() ?: return
        if (tab.webViewOrNull !== webView || !isActiveTabInternalHome()) return
        executeAddressBarAction(input = input)
    }

    /** 地址栏嗅探图标只反映当前 Tab；后台 Tab 的开关不占用地址栏空间。 */
    private fun renderActiveResourceSniffIndicator() {
        if (!::tabManager.isInitialized || !::webMediaIndicatorController.isInitialized) return
        val tabId = tabManager.activeTabId
        webMediaIndicatorController.renderSniffing(tabId != null && graph.resourceSniffRepository.isEnabled(tabId))
    }

    private fun openResourceSniffForActiveTab() {
        val tabId = tabManager.activeTabId ?: return
        startActivity(
            Intent(this, ResourceSniffActivity::class.java).putExtra(ResourceSniffActivity.EXTRA_TAB_ID, tabId),
        )
    }

    /** 页面变化后重新解析当前页可用的 AI 任务；解析完成经回调更新浮球可见性。 */
    private fun renderPageChrome(internalHome: Boolean) {
        // 地址栏在首页切换为标签模式，离开首页立即恢复输入框。
        if (::homeAddressBar.isInitialized) homeAddressBar.render()
        // 首页无需等待解析即可隐藏，避免切回首页时浮球闪现一帧。
        if (internalHome) floatingBall.visibility = View.GONE
        // 内置首页与地址栏刷新按钮策略一致：首页隐藏刷新入口，也不提供下拉刷新。
        if (::pullToRefresh.isInitialized) pullToRefresh.setEnabledForPage(!internalHome)
        if (::automation.isInitialized && ::tabManager.isInitialized) {
            automation.refresh()
        } else {
            floatingBall.visibility = View.GONE
        }
    }

    /** 未配置 AI 任务的网页隐藏浮球；当前 Tab 任务运行中时保留作为控制入口。 */
    private fun renderFloatingBallVisibility() {
        val url = tabManagerOrNull()?.activeTab()?.let { it.webView.url ?: it.url }
        val visible = FloatingBallVisibilityPolicy.isVisible(
            internalHome = url == null || isInternalHomeUrl(url),
            tabPanelVisible = ::tabPanel.isInitialized && tabPanel.isVisible,
            hasPageAutomation = automation.hasPageAutomation,
            currentTabTaskActive = automation.isCurrentTabTaskActive,
        )
        floatingBall.visibility = if (visible) View.VISIBLE else View.GONE
    }

    private fun renderPageLoadProgress(value: Int) {
        viewModel.updateProgress(value)
        if (::pullToRefresh.isInitialized) pullToRefresh.onActivePageProgress(value)
    }

    /** 下拉刷新只重载当前普通网页；内置首页或尚未装配 Tab 时返回 false 收起指示器。 */
    private fun reloadActivePageFromPull(): Boolean {
        val tab = tabManagerOrNull()?.activeTab() ?: return false
        if (isInternalHomeUrl(tab.webView.url ?: tab.url)) return false
        tab.webView.reload()
        return true
    }

    /**
     * 等待状态变化只投影当前 Tab。开始等待时地址栏立即显示目标地址、进度条从起始值推进；
     * 未提交新文档就结束（失败、停止、返回、外跳或下载）时，地址栏与进度恢复为旧页面状态，
     * 已提交的情况交给页面自身回调同步。
     */
    private fun onPendingNavigationChanged(tabId: String, finished: PendingNavigationTracker.PendingNavigation?) {
        if (!::tabManager.isInitialized || tabManager.activeTabId != tabId) return
        val tab = tabManager.activeTab() ?: return
        val pending = pendingNavigations[tabId]
        if (pending != null) {
            syncAddressBarFromPage(pending.targetUrl, preserveDraft = true)
            val progressValue = tab.webView.progress
            renderPageLoadProgress(
                if (progressValue in 1 until PAGE_PROGRESS_COMPLETE) progressValue else PENDING_NAVIGATION_START_PROGRESS,
            )
        } else if (finished != null && !finished.committed) {
            syncAddressBarFromPage(tab.webView.url ?: tab.url, preserveDraft = true)
            renderPageLoadProgress(tab.webView.progress)
        }
        renderPendingNavigation()
    }

    /** 遮罩与地址栏加载图标均由当前 Tab 的等待状态派生。 */
    private fun renderPendingNavigation() {
        if (!::pendingNavigationOverlay.isInitialized) return
        val activeTabId = tabManagerOrNull()?.activeTabId
        pendingNavigationOverlay.isVisible = activeTabId?.let(pendingNavigations::get) != null
        refreshAddressBarAction()
    }

    /**
     * 停止当前 Tab 正在等待的链接跳转，回到点击前的页面。
     *
     * @return 当前 Tab 原本处于等待状态并已停止；false 时调用方继续执行按钮原有动作。
     */
    private fun stopPendingNavigation(): Boolean {
        val tab = tabManagerOrNull()?.activeTab() ?: return false
        if (pendingNavigations[tab.id] == null) return false
        tab.webView.stopLoading()
        pendingNavigations.finish(tab.id)
        // stopLoading 的进度回调异步到达，先收起进度条，避免停止后仍显示推进中的进度。
        renderPageLoadProgress(PAGE_PROGRESS_COMPLETE)
        return true
    }

    private fun refreshNavigationControls() {
        if (!::tabManager.isInitialized) return
        val webView = tabManager.activeTab()?.webView
        viewModel.updateNavigation(webView?.canGoBack() == true, webView?.canGoForward() == true)
    }

    private fun renderBrowserChromeState(state: BrowserChromeState) {
        progress.progress = state.progress
        progress.visibility = if (state.progress in 1..99) View.VISIBLE else View.GONE
        backButton.isEnabled = state.canGoBack
        forwardButton.isEnabled = state.canGoForward
        backButton.alpha = if (state.canGoBack) 1f else 0.35f
        forwardButton.alpha = if (state.canGoForward) 1f else 0.35f
        refreshAddressBarAction()
    }

    /**
     * 将真实页面与 UI-only query 一起交给纯策略，Activity 不复制 URL 等价规则。
     */
    private fun addressBarAction(
        input: String = urlInput.text.toString(),
    ): AddressBarActionPolicy.Action = searchCoordinator.addressBarAction(
        input = input,
        currentUrl = tabManager.activeTab()?.url,
        currentPageInternal = tabManager.activeTab()?.url?.let(::isInternalHomeUrl) == true,
    )

    /**
     * 按钮和 IME 使用同一动作，避免 query 编辑后出现图标和提交目标不一致。
     * 首页搜索框提交同样走这里（传入其输入原文），保证两处输入的网址判断与搜索完全一致。
     */
    private fun executeAddressBarAction(
        input: String = urlInput.text.toString(),
        animateReload: Boolean = false,
    ) {
        // Disabled 不产生副作用，避免空输入意外触发 reload 或默认搜索。
        val action = addressBarAction(input)
        if (action == AddressBarActionPolicy.Action.DISABLED) return
        // 有效提交立即结束地址栏编辑态，网页加载期间不应继续保留输入法。
        clearAddressBarFocusAndHideKeyboard()
        @Suppress("UNREACHABLE_CODE")
        when (action) {
            AddressBarActionPolicy.Action.DISABLED -> Unit
            // Reload 始终交给当前 WebView，保留缓存与历史语义。
            AddressBarActionPolicy.Action.RELOAD -> {
                // 只有顶部按钮点击触发动画，IME 提交仍只执行动作语义。
                if (animateReload) goButton.rotateIconClockwiseOnce()
                tabManager.activeTab()?.webView?.reload()
            }
            // 策略产出的 URL 是唯一规范化结果，navigate 不再猜测或补全 scheme。
            AddressBarActionPolicy.Action.GO -> AddressBarActionPolicy.directUrl(input)?.let(::navigate)
            AddressBarActionPolicy.Action.SEARCH -> executeSearch(input.trim())
        }
    }

    /**
     * 搜索页优先沿用当前引擎，普通页则读取应用默认项；没有可用引擎时不加载伪造 URL。
     * 仓储读取失败与空列表使用相同的用户反馈，避免把本地数据故障误表现为网页导航失败。
     */
    private fun executeSearch(query: String) {
        val target = searchCoordinator.targetForCurrentSearch(query)
        if (target == null) {
            toast(getString(R.string.browser_search_engine_unavailable))
            return
        }
        tabManager.activeTab()?.webView?.loadUrl(target)
    }

    /** 图标、读屏文本与点击动作均以同一纯策略为准，避免界面状态和执行动作偏离。 */
    private fun refreshAddressBarAction() {
        // 视觉图标、可访问名称、enabled 和实际执行均由同一策略派生。
        if (!::tabManager.isInitialized || !::goButton.isInitialized) return
        // 等待新页面期间固定为旋转的加载图标，点击语义为停止，不随地址栏文字变化。
        if (tabManager.activeTabId?.let(pendingNavigations::get) != null) {
            goButton.setImageResource(R.drawable.ic_reload)
            goButton.contentDescription = getString(R.string.browser_stop_loading)
            goButton.isEnabled = true
            goButton.alpha = 1f
            goButton.startContinuousIconRotation()
            return
        }
        when (addressBarAction()) {
            AddressBarActionPolicy.Action.DISABLED -> {
                goButton.resetIconRotation()
                goButton.setImageResource(R.drawable.ic_search)
                goButton.contentDescription = getString(R.string.browser_search_disabled)
                goButton.isEnabled = false
                goButton.alpha = 0.35f
            }
            AddressBarActionPolicy.Action.GO -> {
                goButton.resetIconRotation()
                goButton.setImageResource(R.drawable.ic_forward)
                goButton.contentDescription = getString(R.string.browser_go)
                goButton.isEnabled = true
                goButton.alpha = 1f
            }
            AddressBarActionPolicy.Action.SEARCH -> {
                goButton.resetIconRotation()
                goButton.setImageResource(R.drawable.ic_search)
                goButton.contentDescription = getString(R.string.browser_search)
                goButton.isEnabled = true
                goButton.alpha = 1f
            }
            AddressBarActionPolicy.Action.RELOAD -> {
                // 结束加载态时停止持续旋转；单次点击动画由 executeAddressBarAction 在之后触发。
                goButton.stopContinuousIconRotation()
                goButton.setImageResource(R.drawable.ic_reload)
                goButton.contentDescription = getString(R.string.browser_reload)
                goButton.isEnabled = true
                goButton.alpha = 1f
            }
        }
    }

    /** 管理页返回后原子重算 query、地址文字与动作，失效引擎不会遗留旧查询词。 */
    private fun refreshSearchChromeForActiveTab() {
        // 顺序固定为 resolver→地址文本→动作；最终真实 URL 仍以 WebView 回调为准。
        if (!::tabManager.isInitialized) return
        val tab = tabManager.activeTab() ?: return
        val url = tab.webView.url ?: tab.url
        refreshSearchEngineTabs(url)
        syncAddressBarFromPage(url)
        refreshNavigationControls()
    }

    /**
     * 解析失败必须同时撤销 context 和候选，保证后续地址栏只呈现真实 URL。
     */
    private fun refreshSearchEngineTabs(url: String?) {
        // 仓储故障、内部页和普通网页都由协调器原子撤销旧 query。
        val state = searchCoordinator.resolvePage(
            url = url,
            currentPageInternal = url?.let(::isInternalHomeUrl) == true,
        ) ?: return hideSearchEngineTabs()
        searchEngineTabsController.render(state)
    }

    /**
     * 退出搜索态是完整状态转换，不是仅把容器设为 GONE。
     */
    private fun hideSearchEngineTabs() {
        searchCoordinator.clear()
        if (::searchEngineTabsController.isInitialized) searchEngineTabsController.hide()
    }

    /** 候选条只上报用户意图，Activity 根据协调器的受控 URL 执行唯一网页副作用。 */
    private fun onSearchEngineRequested(
        engine: SearchEngine,
        committedQuery: String,
    ) {
        val targetUrl = searchCoordinator.targetForEngineSwitch(
            input = urlInput.text.toString(),
            committedQuery = committedQuery,
            engine = engine,
        ) ?: return
        // 先投影目标快照，最终仍由 WebView 的真实 URL 回调再确认。
        clearAddressBarFocusAndHideKeyboard()
        refreshSearchEngineTabs(targetUrl)
        tabManager.activeTab()?.webView?.loadUrl(targetUrl)
    }

    /**
     * 仅稳定页面、SPA 网址变化或 Tab 切换调用；started 阶段仍保留未提交草稿。
     * [preserveDraft] 为 true 表示由页面事件触发：地址栏处于编辑态时整体跳过，不抢焦点也不改写文字。
     */
    private fun syncAddressBarFromPage(url: String, preserveDraft: Boolean = false) {
        if (preserveDraft && urlInput.hasFocus()) return
        // 用户上下文（切换 Tab、管理页返回）写入网址前先结束编辑态，避免新网址继续占用输入焦点与软键盘。
        if (urlInput.hasFocus()) clearAddressBarFocusAndHideKeyboard()
        val visibleText = searchCoordinator.visibleAddress(
            url = url,
            currentPageInternal = isInternalHomeUrl(url),
        )
        urlInput.setText(visibleText)
    }

    private fun onTabsChanged(tabs: List<BrowserTabSession>) {
        tabPanel.onTabsChanged(tabs)
        // 已关闭的 Tab 不会再有页面回调，等待状态随之丢弃。
        pendingNavigations.retainTabs(tabs.mapTo(mutableSetOf()) { it.id })
    }

    private fun hideTabList() {
        tabPanel.hide()
    }

    /** Tab 面板收起后按当前页面重新决定浮球可见性；未装配 TabManager 时保持现状。 */
    private fun renderPageChromeForActiveTab() {
        if (!::tabManager.isInitialized) return
        val url = tabManager.activeTab()?.let { it.webView.url ?: it.url }
        renderPageChrome(url?.let(::isInternalHomeUrl) == true)
    }

    private fun hideMoreMenu() {
        if (::moreMenu.isInitialized) moreMenu.hideMoreMenu()
    }

    private fun onDesktopModeChanged(tab: BrowserTabSession) {
        applyUserAgent(tab.id, tab.webView, tab.desktopMode, graph.userAgentSettingsRepository.load())
        hideMoreMenu()
        tab.webView.reload()
        toast(
            getString(
                if (tab.desktopMode) R.string.desktop_mode_enabled
                else R.string.desktop_mode_disabled
            )
        )
    }

    private fun applyUpdatedUserAgentSettings() {
        if (!::tabManager.isInitialized) return
        val latest = graph.userAgentSettingsRepository.load()
        if (latest == appliedUserAgentSettings) return
        tabManager.liveTabs().forEach { tab ->
            applyUserAgent(tab.id, tab.webView, tab.desktopMode, latest)
        }
        appliedUserAgentSettings = latest
        tabManager.activeTab()?.webView?.reload()
    }

    /**
     * 将应用级字号偏好投影到所有存活 Tab。WebSettings 可即时生效，因此无需重载并打断表单或滚动位置。
     */
    private fun applyUpdatedWebDisplaySettings() {
        if (!::tabManager.isInitialized) return
        val latest = graph.webDisplaySettingsRepository.load()
        if (latest == appliedWebDisplaySettings) return
        tabManager.liveTabs().forEach { tab ->
            applyTextZoom(tab.webView, tab.webView.url ?: tab.url, latest)
        }
        appliedWebDisplaySettings = latest
    }

    /** 内建首页属于应用 UI，不跟随网页字号设置；其余页面仅调整文字，不缩放图片和页面坐标系。 */
    private fun applyTextZoom(
        webView: WebView,
        url: String?,
        displaySettings: WebDisplaySettings = graph.webDisplaySettingsRepository.load(),
    ) {
        webView.settings.textZoom = if (url?.let(::isInternalHomeUrl) == true) {
            TextZoomPolicy.DEFAULT_PERCENT
        } else {
            displaySettings.textZoomPercent
        }
    }

    private fun applyUserAgent(
        tabId: String,
        webView: WebView,
        desktopMode: Boolean,
        userAgentSettings: UserAgentSettings,
    ) {
        webView.settings.apply {
            val resolvedUserAgent = UserAgentPolicy.resolve(
                systemDefault = systemDefaultUserAgent,
                settings = userAgentSettings,
                desktopMode = desktopMode,
            )
            userAgentString = resolvedUserAgent
            tabUserAgents[tabId] = resolvedUserAgent
            useWideViewPort = desktopMode
            loadWithOverviewMode = desktopMode
        }
    }

    override fun onSessionsChanged(sessions: List<AutomationSession>) {
        runOnUiThread {
            automation.refreshAutomationUi(sessions, autoBrowseCoordinator.currentState())
            if (::tabManager.isInitialized) tabPanel.renderTabSummary(tabManager.allTabs())
        }
    }

    override fun onAutoBrowseStateChanged(state: AutoBrowseState) {
        runOnUiThread {
            automation.onAutoBrowseStateChanged(state)
        }
    }

    override fun onNetworkAvailabilityChanged(availability: NetworkAvailability) {
        runOnUiThread {
            if (::tabManager.isInitialized) {
                automation.refresh()
            }
        }
    }

    private fun applyPanelTransparency(view: View) {
        // Drawable 透明度只影响面板背景，子级文字与图标保持完全不透明。
        view.background?.mutate()?.alpha = ChromeTransparencyPolicy.PANEL_BACKGROUND_ALPHA
    }

    private fun configureBackNavigation() {
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                OnBackInvokedDispatcher.PRIORITY_DEFAULT,
            ) { handleBack() }
        }
    }

    private fun handleBack() {
        if (browserDataRestoreInProgress) return
        // 退出播放器优先于网页历史导航，返回不会把播放页直接带回首页。
        if (webVideoPresentation.hide()) return
        if (::moreMenu.isInitialized && moreMenu.isVisible) {
            hideMoreMenu()
            return
        }
        if (::automation.isInitialized && automation.isMenuVisible) {
            automation.hideAutomationMenu()
            return
        }
        if (::tabPanel.isInitialized && tabPanel.isVisible) {
            hideTabList()
            return
        }
        // 等待新页面期间返回即放弃本次跳转，停留在点击前的页面而不是再退一页。
        if (stopPendingNavigation()) return
        val active = tabManager.activeTab() ?: return
        if (active.webView.canGoBack()) {
            active.webView.goBack()
            return
        }
        val homeUrl = homeFallbackUrl()
        val currentUrl = active.webView.url ?: active.url
        // 返回键只操作当前 Tab 的页面栈；到达首页后保持当前界面，不切换或退出。
        if (!isCurrentHomeUrl(currentUrl, homeUrl)) {
            tabManager.resetTabToHome(active.id, homeUrl)
        }
    }

    private fun isCurrentHomeUrl(currentUrl: String, homeUrl: String): Boolean {
        if (isInternalHomeUrl(homeUrl)) return isInternalHomeUrl(currentUrl)
        val current = runCatching { currentUrl.substringBefore('#').toUri() }.getOrNull() ?: return false
        val home = runCatching { homeUrl.substringBefore('#').toUri() }.getOrNull() ?: return false
        // WebView 可能把域名根路径补成“/”；这两种写法应视为同一个自定义首页。
        fun normalizedPath(uri: Uri): String = uri.encodedPath.orEmpty().ifBlank { "/" }
        return current.scheme.equals(home.scheme, ignoreCase = true) &&
            current.authority.equals(home.authority, ignoreCase = true) &&
            normalizedPath(current) == normalizedPath(home) &&
            current.encodedQuery == home.encodedQuery
    }

    /** 阻止可打印的硬件按键传到被其他 Tab 遮挡但仍持有焦点的 WebView。 */
    @SuppressLint("RestrictedApi")
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (::tabManager.isInitialized && event.unicodeChar != 0) {
            val focusedTab = tabManager.liveTabs().firstOrNull { it.webView.hasFocus() }
            if (focusedTab != null && focusedTab.id != tabManager.activeTabId) return true
        }
        // ComponentActivity 的实现是 AndroidX 组内 API；这里使用 Activity 的标准 Window 分发语义。
        if (window.superDispatchKeyEvent(event)) return true
        return event.dispatch(this, window.decorView.keyDispatcherState, this)
    }

    private fun hideKeyboardWithoutClearingWebFocus() {
        val token = currentFocus?.windowToken ?: return
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(token, 0)
    }

    private fun clearAddressBarFocusAndHideKeyboard() {
        // 必须在 clearFocus 前保存 token，否则当前焦点清空后无法通知输入法窗口退出。
        val token = urlInput.windowToken
        val addressBarHadFocus = urlInput.hasFocus()
        urlInput.clearFocus()
        // 宿主可在触摸模式下接收焦点，避免系统把焦点重新分配给地址输入框。
        if (addressBarHadFocus) tabHost.requestFocus()
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(token, 0)
    }

    private fun encodeFavicon(icon: Bitmap): ByteArray? = runCatching {
        if (icon.width <= 0 || icon.height <= 0) return@runCatching null
        val scale = (FAVICON_EDGE_PX.toFloat() / maxOf(icon.width, icon.height)).coerceAtMost(1f)
        val scaled = if (scale < 1f) {
            icon.scale(
                (icon.width * scale).toInt().coerceAtLeast(1),
                (icon.height * scale).toInt().coerceAtLeast(1),
            )
        } else {
            icon
        }
        val bytes = try {
            ByteArrayOutputStream().use { output ->
                if (!scaled.compress(Bitmap.CompressFormat.PNG, 100, output)) return@runCatching null
                output.toByteArray()
            }
        } finally {
            if (scaled !== icon) scaled.recycle()
        }
        bytes.takeIf { it.size <= FAVICON_MAX_BYTES }
    }.getOrNull()

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    @SuppressLint("GestureBackNavigation", "MissingSuperCall")
    @Suppress("OVERRIDE_DEPRECATION", "DEPRECATION")
    override fun onBackPressed() {
        handleBack()
    }

    override fun onPause() {
        // 外跳确认只在来源页仍可见的 Activity 周期内有效。
        externalNavigationController.clear()
        // WebView 状态留在内存，但 Activity 不可见时停止所有动态内容探测。
        translation.pause()
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        // 小窗重新可见时可能只有 onStart，没有 onResume；来源 WebView 在此恢复。
        if (::webVideoPresentation.isInitialized) webVideoPresentation.onHostStarted()
        // 只在可见周期订阅，后台 Browser 不应因导入完成而重载不可见的 WebView 首页。
        bookmarkTransferListenerActive = true
        BookmarkTransferCoordinator.addImportListener(bookmarkTransferListener)
    }

    override fun onStop() {
        // PiP 中 Activity 虽已暂停但仍可见；真正不可见时才释放网页全屏视图。
        // 熄屏 / 后台播放生效时保留正在播放的网页与全屏视图，由媒体通知继续控制。
        val keepVideoPlaying = ::webVideoBackground.isInitialized && webVideoBackground.keepsPlaying
        if (::webVideoBackground.isInitialized) webVideoBackground.onHostStopped()
        if (::webVideoPresentation.isInitialized && !keepVideoPlaying) webVideoPresentation.onHostStopped()
        if (::webMediaPermissionCoordinator.isInitialized) webMediaPermissionCoordinator.onHostStopped()
        // 解除页面回调而不取消传输；Coordinator 会保留 revision 供下次 onResume 补偿。
        bookmarkTransferListenerActive = false
        BookmarkTransferCoordinator.removeImportListener(bookmarkTransferListener)
        super.onStop()
    }

    /** Android 12 以下由宿主转发离开应用事件，全屏视频按设置自动进入小窗。 */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (::webVideoPresentation.isInitialized) webVideoPresentation.onUserLeaveHint()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        // 只切换宿主控件；网页播放器实例和时间轴不随窗口形态改变。
        if (::webVideoPresentation.isInitialized) webVideoPresentation.onPipModeChanged(isInPictureInPictureMode)
    }

    /**
     * 系统内存紧张或应用进入后台列表时释放普通后台页的 WebView，只保留当前页与自动化页，
     * 降低被系统回收整个进程的概率。被释放的 Tab 下次选中时按网址重建。
     */
    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!::tabManager.isInitialized) return
        if (level >= ComponentCallbacks2.TRIM_MEMORY_BACKGROUND ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
            level == ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL
        ) {
            tabManager.releaseBackgroundWebViews()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // Manifest 保留当前 Activity，旋转与 PiP 尺寸变化仅重算布局和过渡区域。
        if (::webVideoPresentation.isInitialized) webVideoPresentation.onConfigurationChanged()
    }

    override fun onResume() {
        super.onResume()
        if (browserDataRestoreInProgress) return
        // 先处理设置页可能发生的语种变更，再恢复当前 Tab 的轮询。
        translation.resume()
        // 从 PiP 或设置页返回时优先从仓储重新投影，不能依赖已缓存的 Switch 状态。
        automation.renderPipKeepScreenOnSetting()
        applyBottomSheetPresentationSettings()
        contentFilter.applyUpdatedSearchResultLinkSettings()
        applyUpdatedWebDisplaySettings()
        applyUpdatedWebViewPoolSettings()
        // 嗅探开关在独立页面中切换，返回浏览页时重新投影当前 Tab 的地址栏图标。
        renderActiveResourceSniffIndicator()
        // 设置页可能刚开启或关闭熄屏播放，可见周期内按新值决定是否探测当前视频。
        webVideoBackground.onHostResumed()
        // 先采样再投影，覆盖注册前、停止期间或回调被生命周期屏蔽时已经完成的导入。
        refreshInternalHomesForBookmarkRevision(BookmarkTransferCoordinator.snapshot().bookmarkRevision)
    }

    private fun applyUpdatedWebViewPoolSettings() {
        if (!::tabManager.isInitialized) return
        tabManager.updateLiveWebViewLimit(
            graph.tabWebViewPoolSettingsRepository.load().maxLiveWebViews,
        )
    }

    private fun refreshInternalHomesForBookmarkRevision(revision: Long) {
        // onResume 处理未注册期间的完成事件；监听器处理页面已恢复但导入稍后完成的窗口。
        if (revision <= observedBookmarkTransferRevision) return
        // revision 单调递增，合并同一轮重复回调可避免对每个内置首页重复执行 WebView reload。
        observedBookmarkTransferRevision = revision
        reloadInternalHomeTabs()
    }

    /**
     * 前台恢复时只读取一次应用级偏好，并让三个公共底部 Group 共享同一外缘与位置规则。
     * presenter 不触碰内容内边距；更多工具的透明度必须在替换背景后重新应用。
     */
    private fun applyBottomSheetPresentationSettings() {
        val edgeToEdge = graph.bottomSheetPresentationSettingsRepository.load().edgeToEdge
        val tabListPanel = tabPanel.tabListPanel
        BottomSheetPresentation.apply(tabListPanel, edgeToEdge, dp(12))
        // 每次投影边缘偏好时 Presenter 都会替换背景 Drawable，因此透明度必须在之后再应用。
        applyPanelTransparency(tabListPanel)
        val automationMenuPanel = automation.automationMenuPanel
        BottomSheetPresentation.apply(automationMenuPanel, edgeToEdge, dp(12))
        val moreMenuPanel = moreMenu.moreMenuPanel
        BottomSheetPresentation.apply(moreMenuPanel, edgeToEdge, dp(12))
        applyPanelTransparency(moreMenuPanel)
    }

    override fun onDestroy() {
        if (::webVideoPresentation.isInitialized) webVideoPresentation.destroy()
        if (::webVideoBackground.isInitialized) webVideoBackground.destroy()
        // 销毁只取消网页回调，系统结果槽位仍由保留的 ViewModel 等待消费。
        webUploadCoordinator.cancel()
        // WebView 销毁前先对在途媒体请求作出拒绝响应，避免 Chromium 等待宿主回调。
        if (::webMediaPermissionCoordinator.isInitialized) webMediaPermissionCoordinator.destroy()
        // Animator 解除 View 引用后，地址栏才可以随 Activity 一起回收。
        if (::webMediaIndicatorController.isInitialized) webMediaIndicatorController.destroy()
        if (::homeAddressBar.isInitialized) homeAddressBar.destroy()
        translation.destroy()
        externalNavigationController.clear()
        BrowsingDataClearRegistry.unregister(this)
        bookmarkEditor.dismiss()
        // 先关闭签到投影门再撤销 Toast/监听器，保证已经排队的回调不会触碰销毁中的窗口。
        if (::automation.isInitialized) automation.destroy()
        coordinator.removeListener(this)
        autoBrowseCoordinator.removeListener(this)
        BookmarkTransferCoordinator.removeImportListener(bookmarkTransferListener)
        graph.networkMonitor.removeListener(this)
        if (::autoBrowseEngine.isInitialized) autoBrowseEngine.destroy()
        contentFilter.destroy()
        if (::tabManager.isInitialized) tabManager.destroy()
        tabFavicons.clear()
        if (::tabPanel.isInitialized) tabPanel.clearRowCache()
        topFrameUrls.clear()
        pendingNavigations.clear()
        if (::pullToRefresh.isInitialized) pullToRefresh.finishRefreshing()
        super.onDestroy()
    }

    private fun toast(message: String) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    companion object {
        // 内置首页地址与 WebView 资源路由共用同一常量，避免两处字面量漂移。
        private const val INTERNAL_HOME_URL = BrowserWebViewRoutePolicy.INTERNAL_HOME_URL
        private const val MAX_TABS = TabSessionManager.DEFAULT_MAX_TABS
        // 仅用于恢复窗口内收到的新 Intent，不恢复已执行过的外部命令。
        private const val REPLAY_AFTER_RESTORE = "browser_replay_after_restore"
        private const val BROWSER_DATA_RESTORE_MESSAGE = "BROWSER_DATA_RESTORE"
        private const val FAVICON_EDGE_PX = 64
        private const val FAVICON_MAX_BYTES = 128 * 1024
        internal const val ACTION_WIDGET_SEARCH = "com.leapsea.aibrowser.action.WIDGET_SEARCH"
        internal const val ACTION_WIDGET_BOOKMARKS = "com.leapsea.aibrowser.action.WIDGET_BOOKMARKS"
        internal const val ACTION_WIDGET_DOWNLOADS = "com.leapsea.aibrowser.action.WIDGET_DOWNLOADS"
        internal const val ACTION_OPEN_AUTOMATION_TASK = "com.leapsea.aibrowser.action.OPEN_AUTOMATION_TASK"
        internal const val EXTRA_AUTOMATION_TASK_ID = "browser_automation_task_id"
        private const val ACTIVE_TAB_ALPHA = 0.99f
        private const val PAGE_PROGRESS_COMPLETE = 100
        // 点击链接后网络尚无回报时，进度条先显示的起始值，让用户立即看到加载已开始。
        private const val PENDING_NAVIGATION_START_PROGRESS = 10
    }

    /** 页面图标只保存在内存；Tab 面板与收藏对话框按同站点规则读取。 */
    internal data class CapturedFavicon(
        val pageUrl: String,
        val png: ByteArray,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (javaClass != other?.javaClass) return false

            other as CapturedFavicon

            if (pageUrl != other.pageUrl) return false
            return png.contentEquals(other.png)
        }

        override fun hashCode(): Int {
            var result = pageUrl.hashCode()
            result = 31 * result + png.contentHashCode()
            return result
        }
    }



}
