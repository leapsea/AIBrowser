package com.leapsea.aibrowser

import com.leapsea.aibrowser.data.video.SharedPreferencesVideoPlaybackSettingsRepository
import com.leapsea.aibrowser.domain.video.VideoPlaybackSettingsRepository
import android.content.Context
import com.leapsea.aibrowser.automation.AutomationNetworkGuard
import com.leapsea.aibrowser.automation.AutomationSessionCoordinator
import com.leapsea.aibrowser.automation.autobrowse.AutoBrowseCoordinator
import com.leapsea.aibrowser.automation.checkin.GroupAutomationBoundary
import com.leapsea.aibrowser.automation.checkin.GroupProfileBoundaryKeyPolicy
import com.leapsea.aibrowser.automation.checkin.SiteCheckInCoordinator
import com.leapsea.aibrowser.automation.checkin.WebViewSiteCheckInExecutor
import com.leapsea.aibrowser.automation.taskstatus.AutomationTaskStatusPublisher
import com.leapsea.aibrowser.data.checkin.AssetSiteCheckInConfigProvider
import com.leapsea.aibrowser.data.checkin.SharedPreferencesSiteCheckInUiSettingsRepository
import com.leapsea.aibrowser.data.checkin.SiteCheckInResultRecorder
import com.leapsea.aibrowser.data.autobrowse.AssetSiteAutoBrowseConfigProvider
import com.leapsea.aibrowser.data.autobrowse.LinearTopicExtractionModel
import com.leapsea.aibrowser.data.autobrowse.InMemoryTopicReplyHistory
import com.leapsea.aibrowser.data.adblock.PluginNetworkFilterCompiler
import com.leapsea.aibrowser.data.adblock.PluginCosmeticFilterCompiler
import com.leapsea.aibrowser.data.adblock.AdBlockSubscriptionUpdater
import com.leapsea.aibrowser.data.adblock.OkHttpAdBlockSubscriptionDownloader
import com.leapsea.aibrowser.data.adblock.FileAdBlockSubscriptionRepository
import com.leapsea.aibrowser.data.adblock.LegacyAdBlockSubscriptionReader
import com.leapsea.aibrowser.data.adblock.AdBlockFilterSetProvider
import com.leapsea.aibrowser.domain.adblock.AdBlockSubscriptionRepository
import com.leapsea.aibrowser.data.adblock.SharedPreferencesUserNetworkFilterRuleRepository
import com.leapsea.aibrowser.data.download.ProviderDownloadSettingsRepository
import com.leapsea.aibrowser.data.automation.BrowserDatabaseHelper
import com.leapsea.aibrowser.data.automation.SQLiteAutomationRepository
import com.leapsea.aibrowser.data.bookmarks.SQLiteBookmarkRepository
import com.leapsea.aibrowser.data.bookmarks.SharedPreferencesHomePageSettingsRepository
import com.leapsea.aibrowser.data.bookmarks.LocalBookmarkIconStore
import com.leapsea.aibrowser.data.bookmarks.BookmarkImportIconResolver
import com.leapsea.aibrowser.data.bookmarks.OkHttpBookmarkFaviconClient
import com.leapsea.aibrowser.data.backup.BrowserDataRestoreSession
import com.leapsea.aibrowser.data.backup.BrowserDataBackupCoordinator
import com.leapsea.aibrowser.data.backup.BrowserSettingsBackupStore
import com.leapsea.aibrowser.data.backup.SQLiteBrowserCoreBackupRepository
import com.leapsea.aibrowser.data.backup.WebViewCookieBackupGateway
import com.leapsea.aibrowser.data.home.AssetHomePageRenderer
import com.leapsea.aibrowser.data.localization.SharedPreferencesAppLanguageSettingsRepository
import com.leapsea.aibrowser.data.miniwindow.SharedPreferencesMiniWindowSettingsRepository
import com.leapsea.aibrowser.data.moretoolbar.RawResourceMoreToolbarCatalogProvider
import com.leapsea.aibrowser.data.moretoolbar.SharedPreferencesMoreToolbarConfigurationRepository
import com.leapsea.aibrowser.data.model.AssetLinearModelRuntime
import com.leapsea.aibrowser.data.network.AndroidNetworkMonitor
import com.leapsea.aibrowser.data.networkrequests.CacheNetworkRequestRepository
import com.leapsea.aibrowser.data.resourcesniff.InMemoryResourceSniffRepository
import com.leapsea.aibrowser.data.resourcesniff.SharedPreferencesResourceSniffFilterRepository
import com.leapsea.aibrowser.data.tabs.BackgroundTabMetadataWriter
import com.leapsea.aibrowser.data.plugin.AssetPluginCatalogProvider
import com.leapsea.aibrowser.data.plugin.SharedPreferencesPluginEnablementRepository
import com.leapsea.aibrowser.data.search.SQLiteSearchEngineRepository
import com.leapsea.aibrowser.data.search.SharedPreferencesSearchEngineSelectionRepository
import com.leapsea.aibrowser.data.search.SharedPreferencesSearchResultLinkSettingsRepository
import com.leapsea.aibrowser.data.subscription.RuleSubscriptionClient
import com.leapsea.aibrowser.data.tabs.SQLiteBrowserTabRepository
import com.leapsea.aibrowser.data.tabs.AndroidWebViewProfileManager
import com.leapsea.aibrowser.data.tabs.SharedPreferencesTabMoveWarningSettingsRepository
import com.leapsea.aibrowser.data.tabs.SharedPreferencesTabWebViewPoolSettingsRepository
import com.leapsea.aibrowser.data.bottomsheet.SharedPreferencesBottomSheetPresentationSettingsRepository
import com.leapsea.aibrowser.data.taskstatus.InMemoryAutomationTaskStatusRepository
import com.leapsea.aibrowser.data.theme.AndroidThemePaletteCatalog
import com.leapsea.aibrowser.data.theme.SharedPreferencesThemeSettingsRepository
import com.leapsea.aibrowser.data.translation.BundledTranslationLanguageCatalog
import com.leapsea.aibrowser.data.translation.ProcessTextTranslationEngine
import com.leapsea.aibrowser.data.translation.ProcessPageLanguageIdentifier
import com.leapsea.aibrowser.data.translation.ProcessTranslationModelManager
import com.leapsea.aibrowser.data.translation.SharedPreferencesTranslationSettingsRepository
import com.leapsea.aibrowser.data.translation.TranslationProcessConnector
import com.leapsea.aibrowser.data.useragent.SharedPreferencesUserAgentSettingsRepository
import com.leapsea.aibrowser.data.webdisplay.SharedPreferencesWebDisplaySettingsRepository
import com.leapsea.aibrowser.domain.automation.AutomationRepository
import com.leapsea.aibrowser.domain.model.ModelRuntime
import com.leapsea.aibrowser.domain.plugin.PluginRegistry
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskStatusReader
import com.leapsea.aibrowser.domain.translation.TextTranslationEngine
import com.leapsea.aibrowser.domain.translation.TranslationModelManagementCoordinator
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import com.leapsea.aibrowser.data.translation.FileTranslationModelStorageInspector
import com.leapsea.aibrowser.domain.translation.TranslationModelStorageInspector
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

/** 进程内组合根；翻译 SDK 对象只归 :translation Service 所有。 */
class AppGraph(context: Context) {
    private val appContext = context.applicationContext
    private val databaseHelper by lazy { BrowserDatabaseHelper(appContext) }

    val sharedOkHttpClient: OkHttpClient by lazy {
        OkHttpClient.Builder().build()
    }

    init {
        // 旧开发版的脱敏任务快照也属于运行态；即使新代码不再读取，冷启动仍应主动从磁盘清除。
        appContext.deleteSharedPreferences(LEGACY_AUTOMATION_TASK_STATUS_PREFERENCES)
    }

    val automationRepository: AutomationRepository by lazy {
        SQLiteAutomationRepository(databaseHelper)
    }
    val browserTabRepository by lazy { SQLiteBrowserTabRepository(databaseHelper) }
    val webViewProfileManager by lazy { AndroidWebViewProfileManager(appContext) }
    val tabMoveWarningSettingsRepository by lazy {
        SharedPreferencesTabMoveWarningSettingsRepository(appContext)
    }
    val tabWebViewPoolSettingsRepository by lazy {
        SharedPreferencesTabWebViewPoolSettingsRepository(appContext)
    }
    // 底部弹框外观是应用级偏好，不能与单个 Tab、分组或自动化任务数据耦合。
    val bottomSheetPresentationSettingsRepository by lazy {
        SharedPreferencesBottomSheetPresentationSettingsRepository(appContext)
    }
    val videoPlaybackSettingsRepository: VideoPlaybackSettingsRepository by lazy {
        SharedPreferencesVideoPlaybackSettingsRepository(appContext)
    }
    val searchResultLinkSettingsRepository by lazy {
        SharedPreferencesSearchResultLinkSettingsRepository(appContext)
    }
    val moreToolbarCatalogProvider by lazy { RawResourceMoreToolbarCatalogProvider(appContext) }
    val moreToolbarConfigurationRepository by lazy {
        SharedPreferencesMoreToolbarConfigurationRepository(appContext)
    }
    val bookmarkRepository by lazy { SQLiteBookmarkRepository(databaseHelper) }
    val bookmarkIconStore by lazy { LocalBookmarkIconStore(appContext) }
    // 导入图标的有界 HTTP 并发不占用设置页通用 I/O 线程，避免拖慢列表查询。
    private val bookmarkIconFetchExecutor by lazy { Executors.newFixedThreadPool(4) }
    val bookmarkImportIconResolver by lazy {
        BookmarkImportIconResolver(
            OkHttpBookmarkFaviconClient(sharedOkHttpClient),
            bookmarkIconStore,
            bookmarkIconFetchExecutor,
        )
    }
    val searchEngineRepository by lazy { SQLiteSearchEngineRepository(databaseHelper) }
    // 默认引擎属于应用级偏好，不能随 tab group 的 WebView Profile 复制。
    val searchEngineSelectionRepository by lazy {
        SharedPreferencesSearchEngineSelectionRepository(appContext)
    }
    val homePageSettingsRepository by lazy { SharedPreferencesHomePageSettingsRepository(appContext) }
    val themeSettingsRepository by lazy { SharedPreferencesThemeSettingsRepository(appContext) }
    val appLanguageSettingsRepository by lazy {
        SharedPreferencesAppLanguageSettingsRepository(appContext)
    }
    val miniWindowSettingsRepository by lazy {
        SharedPreferencesMiniWindowSettingsRepository(appContext)
    }
    val themePaletteCatalog by lazy { AndroidThemePaletteCatalog(appContext) }
    val userAgentSettingsRepository by lazy {
        SharedPreferencesUserAgentSettingsRepository(appContext)
    }
    // 网页字号是应用级显示偏好，所有 Tab 共用但不写入站点 Profile。
    val webDisplaySettingsRepository by lazy {
        SharedPreferencesWebDisplaySettingsRepository(appContext)
    }
    val homePageRenderer by lazy {
        // 首页只注入已解析的默认引擎，不给 asset 暴露持久化实现。
        AssetHomePageRenderer(
            appContext,
            searchEngineRepository,
            searchEngineSelectionRepository,
            bookmarkRepository,
            bookmarkIconStore,
            themeSettingsRepository,
            themePaletteCatalog,
        )
    }
    val modelRuntime: ModelRuntime by lazy { AssetLinearModelRuntime(appContext) }
    val pluginCatalogProvider by lazy { AssetPluginCatalogProvider(appContext) }
    val pluginRegistry by lazy { PluginRegistry(pluginCatalogProvider.load()) }
    val pluginEnablementRepository by lazy { SharedPreferencesPluginEnablementRepository(appContext) }
    val userNetworkFilterRuleRepository by lazy {
        SharedPreferencesUserNetworkFilterRuleRepository(appContext)
    }
    // 订阅元数据与规则正文分文件保存；首次访问时把旧版 SharedPreferences 订阅迁移过来。
    val adBlockSubscriptionRepository: AdBlockSubscriptionRepository by lazy {
        val legacy = LegacyAdBlockSubscriptionReader(appContext)
        FileAdBlockSubscriptionRepository(
            filesDir = appContext.filesDir,
            legacySource = legacy::read,
            onLegacyMigrated = legacy::delete,
        )
    }
    val adBlockSubscriptionUpdater by lazy {
        AdBlockSubscriptionUpdater(
            repository = adBlockSubscriptionRepository,
            // 过滤列表达数 MB 且 CDN 响应慢，单独放宽超时；默认 10 秒常在握手阶段就失败。
            downloader = OkHttpAdBlockSubscriptionDownloader(
                client = sharedOkHttpClient.newBuilder()
                    .connectTimeout(20, TimeUnit.SECONDS)
                    .readTimeout(60, TimeUnit.SECONDS)
                    .callTimeout(120, TimeUnit.SECONDS)
                    .build(),
                userAgent = "AIBrowser/${BuildConfig.VERSION_NAME} (Android; filter list updater)",
            ),
        )
    }
    // 编译器每次重建引擎时取得最新快照，不持有 SharedPreferences 实现。
    val networkFilterCompiler by lazy {
        PluginNetworkFilterCompiler(
            userRules = userNetworkFilterRuleRepository::activeRules,
        )
    }
    val cosmeticFilterCompiler by lazy { PluginCosmeticFilterCompiler() }
    /** 进程级广告过滤快照：输入不变时复用，避免每次返回浏览器都在主线程重新编译。 */
    val adBlockFilterSetProvider by lazy {
        AdBlockFilterSetProvider(
            pluginRegistry = { pluginRegistry },
            enabledPluginIds = pluginEnablementRepository::enabledPluginIds,
            activeUserRules = userNetworkFilterRuleRepository::activeRules,
            subscriptions = adBlockSubscriptionRepository,
            networkCompiler = networkFilterCompiler,
            cosmeticCompiler = cosmeticFilterCompiler,
        )
    }
    val siteAutoBrowseConfigProvider by lazy { AssetSiteAutoBrowseConfigProvider(appContext) }
    val topicExtractionModel by lazy { LinearTopicExtractionModel() }
    /** 红包回复去重只在当前 App 进程生效，不持久化落盘。 */
    val topicReplyHistory by lazy { InMemoryTopicReplyHistory() }
    val subscriptionClient by lazy { RuleSubscriptionClient(automationRepository) }
    /** 结构化规则运行态只属于当前 :web 进程，新进程不会恢复旧会话。 */
    val sessionCoordinator by lazy { AutomationSessionCoordinator() }
    val autoBrowseCoordinator by lazy { AutoBrowseCoordinator() }
    // 边界必须是进程级单例，否则自动浏览和签到会在两个独立锁上错误并行。
    val groupAutomationBoundary by lazy { GroupAutomationBoundary() }
    // 以实际 WebView 能力决定互斥身份；不支持多 Profile 时所有 group 共用一个边界键。
    val groupProfileBoundaryKeyPolicy by lazy {
        GroupProfileBoundaryKeyPolicy(webViewProfileManager.isSupported)
    }
    // 独立 Provider 与自动浏览 JSON 没有任何 fallback 关系。
    val siteCheckInConfigProvider by lazy { AssetSiteCheckInConfigProvider(appContext) }
    // 仅保留签到页选择与最近结果，绝不保存活跃请求或可恢复的开关状态。
    val siteCheckInUiSettingsRepository by lazy {
        SharedPreferencesSiteCheckInUiSettingsRepository(appContext)
    }
    val siteCheckInExecutor by lazy {
        // 执行器使用同一 ProfileManager 绑定 group，不创建 Cookie 复制通道。
        WebViewSiteCheckInExecutor(appContext, webViewProfileManager)
    }
    /** 任务只在本进程存活；冷启动创建的新 Graph 不会重放上次签到。 */
    val siteCheckInCoordinator: SiteCheckInCoordinator by lazy {
        SiteCheckInCoordinator(
            configProvider = siteCheckInConfigProvider,
            executor = siteCheckInExecutor,
            boundary = groupAutomationBoundary,
            boundaryGroupKey = groupProfileBoundaryKeyPolicy::resolve,
            // 启动门复用全局 NetworkGuard，断网恢复不会重放 Coordinator 状态。
            isNetworkAvailable = { automationNetworkGuard.canStartAutomation() },
            // 执行前实时查询 group，不缓存可能已被删除的 Profile 身份。
            groupExists = { groupId -> browserTabRepository.listGroups().any { it.id == groupId } },
        )
    }
    // 记录器不保存 active/requestId，进程重建时只保留历史展示，不会恢复签到。
    val siteCheckInResultRecorder by lazy {
        SiteCheckInResultRecorder(siteCheckInUiSettingsRepository)
    }
    private val automationTaskStatusRepository by lazy {
        // PiP、通知和桌面组件同处 :web 进程；冷启动的新实例必须从空任务快照开始。
        InMemoryAutomationTaskStatusRepository()
    }
    /** 稳定的只读状态 API，供 PiP 与未来不同尺寸的 App Widget 共同使用。 */
    val automationTaskStatusReader: AutomationTaskStatusReader
        get() = automationTaskStatusRepository
    val automationTaskStatusPublisher by lazy {
        AutomationTaskStatusPublisher(
            sessionCoordinator = sessionCoordinator,
            autoBrowseCoordinator = autoBrowseCoordinator,
            siteCheckInCoordinator = siteCheckInCoordinator,
            automationRepository = automationRepository,
            snapshotRepository = automationTaskStatusRepository,
        )
    }
    val networkMonitor by lazy { AndroidNetworkMonitor(appContext) }
    /** 网络日志只在 :web 进程内存中记录请求侧信息，关闭 Tab 即清理。 */
    val networkRequestRepository by lazy { CacheNetworkRequestRepository(appContext.cacheDir) }
    /** 资源嗅探的开关与结果同样只在 :web 进程内存中按 Tab 保存，默认关闭。 */
    val resourceSniffRepository by lazy { InMemoryResourceSniffRepository() }
    val resourceSniffFilterRepository by lazy { SharedPreferencesResourceSniffFilterRepository(appContext) }
    val automationNetworkGuard: AutomationNetworkGuard by lazy {
        AutomationNetworkGuard(
            networkMonitor,
            sessionCoordinator,
            autoBrowseCoordinator,
            siteCheckInCoordinator,
        )
    }
    // 设置页仍提供历史并发参数；新的下载管理页不直接使用该旧客户端。
    // UI 不读取 download_settings 文件；通过 Provider 到唯一写入进程取值。
    // Worker 留在默认进程读取该文件，不建立跨进程偏好缓存。
    val downloadSettingsRepository by lazy { ProviderDownloadSettingsRepository(appContext) }
    val translationSettingsRepository by lazy {
        SharedPreferencesTranslationSettingsRepository(appContext)
    }
    // 语种选择也不得在 :web 进程装载 ML Kit 类。
    val translationLanguageCatalog by lazy { BundledTranslationLanguageCatalog() }
    // Connector 构造不会 bind；只有用户点击翻译或模型操作后，第一条调用才启动独立进程。
    private val translationProcessConnector by lazy { TranslationProcessConnector(appContext) }
    val translationModelManager by lazy {
        ProcessTranslationModelManager(translationProcessConnector)
    }
    val pageLanguageIdentifier by lazy {
        ProcessPageLanguageIdentifier(translationProcessConnector)
    }
    // 协调器跨 Activity 重建保留下载中状态，但不持有 View 或 Activity Context。
    // 只读统计模型文件占用，不加载 ML Kit SDK，可在浏览器进程使用。
    val translationModelStorageInspector: TranslationModelStorageInspector by lazy {
        FileTranslationModelStorageInspector(appContext)
    }
    val translationModelManagementCoordinator by lazy {
        TranslationModelManagementCoordinator(translationModelManager)
    }
    /** 备份组合根只注入可移植的领域仓储，不暴露 SharedPreferences 文件或本地目录。 */
    private val browserSettingsBackupStore by lazy {
        BrowserSettingsBackupStore(
            appLanguageSettingsRepository,
            themeSettingsRepository,
            homePageSettingsRepository,
            searchEngineSelectionRepository,
            userAgentSettingsRepository,
            webDisplaySettingsRepository,
            downloadSettingsRepository,
            moreToolbarCatalogProvider,
            moreToolbarConfigurationRepository,
            pluginEnablementRepository,
            userNetworkFilterRuleRepository,
            translationSettingsRepository,
            tabMoveWarningSettingsRepository,
            tabWebViewPoolSettingsRepository,
            bottomSheetPresentationSettingsRepository,
            miniWindowSettingsRepository,
            siteCheckInUiSettingsRepository,
            searchResultLinkSettingsRepository,
        )
    }
    // Coordinator 只编排数据库与领域设置，WebView Cookie 仍由主线程网关独立处理。
    val browserDataBackupCoordinator by lazy {
        BrowserDataBackupCoordinator(
            SQLiteBrowserCoreBackupRepository(databaseHelper),
            browserSettingsBackupStore,
            moreToolbarCatalogProvider,
            pluginRegistry,
            translationLanguageCatalog,
        )
    }
    val webViewCookieBackupGateway by lazy { WebViewCookieBackupGateway() }
    // 恢复会话与页面实例解耦，只持有 applicationContext 和操作阶段。
    // 同一进程只允许一个覆盖操作，Activity 重建后继续观察已有结果。
    // 此对象不承担跨进程自动重放，也不把备份内容写入新文件。
    val browserDataRestoreSession by lazy {
        BrowserDataRestoreSession(appContext, browserDataBackupCoordinator, webViewCookieBackupGateway, ioExecutor)
    }
    /** 客户端只持有 AIDL 身份；真正 Translator 由 :translation Service 按 clientId 管理。 */
    fun createPageTranslationEngine(targetLanguageTag: String): TextTranslationEngine =
        ProcessTextTranslationEngine(translationProcessConnector, targetLanguageTag)

    /** Tab 标题/网址的后台串行写入；结构性 Tab 命令仍在调用线程同步执行。 */
    val tabMetadataWriter by lazy { BackgroundTabMetadataWriter(browserTabRepository, tabMetadataExecutor) }
    private val tabMetadataExecutor: ExecutorService by lazy { Executors.newSingleThreadExecutor() }

    val downloadExecutor: ExecutorService by lazy { Executors.newSingleThreadExecutor() }
    val ioExecutor: ExecutorService by lazy { Executors.newSingleThreadExecutor() }

    private companion object {
        const val LEGACY_AUTOMATION_TASK_STATUS_PREFERENCES = "automation_task_status"
    }
}
