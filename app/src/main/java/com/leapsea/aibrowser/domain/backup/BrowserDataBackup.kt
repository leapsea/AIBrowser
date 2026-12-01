package com.leapsea.aibrowser.domain.backup

import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRule
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreePolicy
import com.leapsea.aibrowser.domain.bookmarks.BookmarkUrlPolicy
import com.leapsea.aibrowser.domain.bookmarks.HomePageDestination
import com.leapsea.aibrowser.domain.bottomsheet.BottomSheetPresentationSettings
import com.leapsea.aibrowser.domain.download.DownloadActiveSortOrder
import com.leapsea.aibrowser.domain.localization.AppLanguage
import com.leapsea.aibrowser.domain.miniwindow.MiniWindowSettings
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarConfiguration
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarCatalog
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarConfigurationPolicy
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.search.SearchEnginePolicy
import com.leapsea.aibrowser.domain.search.SearchEngineSelectionPolicy
import com.leapsea.aibrowser.domain.tabs.BrowserTabGroupRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabRecord
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolPolicy
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolSettings
import com.leapsea.aibrowser.domain.theme.ThemePalette
import com.leapsea.aibrowser.domain.translation.TranslationSettings
import com.leapsea.aibrowser.domain.useragent.UserAgentPolicy
import com.leapsea.aibrowser.domain.useragent.UserAgentSettings
import com.leapsea.aibrowser.domain.webdisplay.TextZoomPolicy
import com.leapsea.aibrowser.domain.search.SearchResultLinkSettings
import com.leapsea.aibrowser.domain.webdisplay.WebDisplaySettings
import java.net.URI

/**
 * JSON 备份的稳定领域模型。本地文件路径、SAF URI、缓存和运行态不属于此契约。
 * Cookie 单独标注能力和边界，避免把不完整的 name=value 串伪装成可恢复备份。
 */
data class BrowserDataBackup(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAtEpochMs: Long,
    val core: BrowserCoreBackup,
    val settings: BrowserSettingsBackup,
    val cookies: CookieBackup,
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 1
    }
}

/**
 * SQLite 中可移植的四类业务数据形成同一快照。
 * 导入时它们作为一个整体覆盖，不允许拆分为多次局部写入。
 */
data class BrowserCoreBackup(
    val groups: List<BrowserTabGroupRecord>,
    val tabs: List<BrowserTabRecord>,
    /** iconPath 必须始终为 null，导入后由当前安装按需重新获取。 */
    val bookmarks: List<BookmarkNode>,
    val searchEngines: List<SearchEngine>,
)

/** 下载目录故意不在模型中；导入时必须回到未选择目录的安全状态。 */
data class PortableDownloadSettings(
    val parallelConnections: Int,
    val maxConcurrentDownloads: Int,
    val wifiOnly: Boolean,
    val overwriteExisting: Boolean,
    val activeSortOrder: DownloadActiveSortOrder,
)

/**
 * 用户可选配置的类型化快照，不携带 SharedPreferences 键名或文件名。
 * 目录授权、签到结果和正在运行的自动化不是可移植配置。
 * 枚举和值对象让各 Repository 在恢复时继续执行自身存储约束。
 */
data class BrowserSettingsBackup(
    val appLanguage: AppLanguage,
    val themePalette: ThemePalette,
    val homePage: HomePageDestination,
    val selectedSearchEngineId: String?,
    val userAgent: UserAgentSettings,
    val webDisplay: WebDisplaySettings,
    val download: PortableDownloadSettings,
    val moreToolbar: MoreToolbarConfiguration,
    val enabledPluginIds: Set<String>,
    val userNetworkFilterRules: List<UserNetworkFilterRule>,
    val translation: TranslationSettings,
    val showTabMoveWarning: Boolean,
    val tabWebViewPool: TabWebViewPoolSettings,
    val bottomSheet: BottomSheetPresentationSettings,
    val miniWindow: MiniWindowSettings,
    // 较早版本的备份没有该字段，缺省值与全新安装一致（开启直达）。
    val searchResultLinks: SearchResultLinkSettings = SearchResultLinkSettings(),
)

/**
 * COMPLETE 才能执行覆盖恢复；PARTIAL 和 UNSUPPORTED 只作能力报告。
 * 该状态防止部分 Cookie 数据导致用户现有登录态被清空。
 */
enum class CookieBackupStatus { COMPLETE, PARTIAL, UNSUPPORTED }

/** 模式反映导出设备的真实 WebView Profile 能力，导入时必须匹配。 */
enum class CookieProfileMode { GROUPED, SHARED }

/** 使用查询 URL 与完整 Set-Cookie 字符串恢复属性。 */
data class CookieBackupEntry(val url: String, val setCookie: String)

data class CookieBackupBoundary(
    /** GROUPED 使用 groupId，SHARED 只允许稳定键 shared。 */
    val key: String,
    val entries: List<CookieBackupEntry>,
)

data class CookieBackup(
    val status: CookieBackupStatus,
    val profileMode: CookieProfileMode,
    val reason: String?,
    val boundaries: List<CookieBackupBoundary>,
)

/** 本机回滚快照是不透明句柄，JSON 编码器无法访问本地路径或把外部模型冒充句柄。 */
interface BrowserCoreRollbackSnapshot

interface BrowserCoreBackupRepository {
    fun snapshot(): BrowserCoreBackup
    fun captureRollback(): BrowserCoreRollbackSnapshot
    fun restoreRollback(snapshot: BrowserCoreRollbackSnapshot)
    /** 调用前整份快照已通过纯策略校验，实现必须在一个 SQLite 事务内替换。 */
    fun replace(backup: BrowserCoreBackup)
}

/** 所有资源限制都在写入前验证，防止恶意 JSON 把数据库或主线程拖垮。 */
object BrowserDataBackupPolicy {
    const val MAX_JSON_BYTES = 20 * 1024 * 1024
    const val MAX_TABS = 20
    const val MAX_GROUP_NAME_LENGTH = 40
    const val MAX_COOKIE_ENTRIES = 10_000
    const val MAX_COOKIE_LENGTH = 16 * 1024
    private const val MAX_ID_LENGTH = 128
    private const val MAX_TITLE_LENGTH = 2_048
    private const val MAX_URL_LENGTH = 16_384

    fun validate(
        backup: BrowserDataBackup,
        currentToolbarCatalog: MoreToolbarCatalog,
        knownPluginIds: Set<String>,
        supportedTranslationTags: Set<String>,
    ): BrowserDataBackup {
        // schema 不支持时整份拒绝，不猜测缺失字段的默认业务语义。
        require(backup.schemaVersion == BrowserDataBackup.CURRENT_SCHEMA_VERSION) { "BACKUP_SCHEMA_UNSUPPORTED" }
        require(backup.exportedAtEpochMs > 0L) { "BACKUP_EXPORT_TIME_INVALID" }
        validateCore(backup.core)
        val compatibleSettings = validateSettings(
            backup.settings,
            backup.core.searchEngines,
            currentToolbarCatalog,
            knownPluginIds,
            supportedTranslationTags,
        )
        validateCookies(backup.cookies, backup.core)
        return backup.copy(settings = compatibleSettings)
    }

    private fun validateCore(core: BrowserCoreBackup) {
        // 会话的父子关系和顺序需同时成立，否则重建 TabSessionManager 会二次改写数据。
        require(core.groups.isNotEmpty()) { "BACKUP_GROUPS_EMPTY" }
        require(core.tabs.isNotEmpty() && core.tabs.size <= MAX_TABS) { "BACKUP_TAB_COUNT_INVALID" }
        require(core.groups.size <= core.tabs.size) { "BACKUP_GROUP_COUNT_INVALID" }
        requireUniqueIds(core.groups.map(BrowserTabGroupRecord::id), "BACKUP_GROUP_ID_INVALID")
        requireUniqueIds(core.tabs.map(BrowserTabRecord::id), "BACKUP_TAB_ID_INVALID")
        require(core.groups.map { it.id.replace('-', '_') }.distinct().size == core.groups.size) {
            "BACKUP_GROUP_PROFILE_COLLISION"
        }
        requireContiguous(core.groups.map(BrowserTabGroupRecord::position), "BACKUP_GROUP_ORDER_INVALID")
        val groupIds = core.groups.mapTo(hashSetOf(), BrowserTabGroupRecord::id)
        core.groups.forEach { group ->
            require(
                group.name.isNotBlank() && group.name == group.name.trim() && group.name.length <= MAX_GROUP_NAME_LENGTH
            ) { "BACKUP_GROUP_NAME_INVALID" }
            require(group.updatedAtEpochMs >= 0L) { "BACKUP_GROUP_TIME_INVALID" }
        }
        require(core.tabs.count(BrowserTabRecord::active) == 1) { "BACKUP_ACTIVE_TAB_INVALID" }
        core.tabs.forEach { tab ->
            require(tab.groupId in groupIds) { "BACKUP_TAB_GROUP_MISSING" }
            require(isPortableWebUrl(tab.url)) { "BACKUP_TAB_URL_INVALID" }
            require(tab.title.length <= MAX_TITLE_LENGTH) { "BACKUP_TAB_TITLE_INVALID" }
            require(tab.updatedAtEpochMs >= 0L) { "BACKUP_TAB_TIME_INVALID" }
        }
        groupIds.forEach { groupId ->
            val positions = core.tabs.filter { it.groupId == groupId }.map(BrowserTabRecord::position)
            require(positions.isNotEmpty()) { "BACKUP_EMPTY_GROUP" }
            requireContiguous(positions, "BACKUP_TAB_ORDER_INVALID")
        }
        validateBookmarks(core.bookmarks)
        validateSearchEngines(core.searchEngines)
    }

    private fun validateBookmarks(nodes: List<BookmarkNode>) {
        // 树节点不信任 JSON 顺序，所有父节点、循环和深度均由 ID 图独立校验。
        require(nodes.size <= BookmarkTreePolicy.MAX_IMPORT_NODES) { "BACKUP_BOOKMARK_LIMIT" }
        requireUniqueIds(nodes.map(BookmarkNode::id), "BACKUP_BOOKMARK_ID_INVALID")
        val byId = nodes.associateBy(BookmarkNode::id)
        require(nodes.all { it.iconPath == null }) { "BACKUP_LOCAL_BOOKMARK_ICON_FORBIDDEN" }
        nodes.forEach { node ->
            require(
                node.title.length <= MAX_TITLE_LENGTH && node.position >= 0 &&
                    node.createdAtEpochMs >= 0L && node.updatedAtEpochMs >= 0L
            ) { "BACKUP_BOOKMARK_VALUE_INVALID" }
            require(node.parentId == null || node.parentId != node.id) { "BACKUP_BOOKMARK_PARENT_INVALID" }
            node.parentId?.let { parentId ->
                require(byId[parentId]?.kind == BookmarkNodeKind.FOLDER) { "BACKUP_BOOKMARK_PARENT_MISSING" }
            }
            when (node.kind) {
                BookmarkNodeKind.FOLDER -> {
                    require(node.url == null) { "BACKUP_FOLDER_URL_FORBIDDEN" }
                    require(node.title.isNotBlank() && node.title == node.title.trim()) {
                        "BACKUP_FOLDER_TITLE_INVALID"
                    }
                }
                BookmarkNodeKind.BOOKMARK -> require(BookmarkUrlPolicy.normalize(node.url.orEmpty()) == node.url) {
                    "BACKUP_BOOKMARK_URL_INVALID"
                }
            }
        }
        nodes.groupBy(BookmarkNode::parentId).values.forEach { siblings ->
            // 每层 position 必须从 0 连续，与表中 parent+position 唯一索引保持一致。
            requireContiguous(siblings.map(BookmarkNode::position), "BACKUP_BOOKMARK_ORDER_INVALID")
            val folderNames = siblings.filter { it.kind == BookmarkNodeKind.FOLDER }.map(BookmarkNode::title)
            require(folderNames.distinct().size == folderNames.size) { "BACKUP_FOLDER_NAME_DUPLICATE" }
        }
        val urls = nodes.mapNotNull { it.url }
        require(urls.distinct().size == urls.size) { "BACKUP_BOOKMARK_URL_DUPLICATE" }
        nodes.forEach { start ->
            // 向上遍历的上限固定为 32，即使输入节点很多也不会形成无界递归。
            var current: BookmarkNode? = start
            var depth = 0
            val visited = hashSetOf<String>()
            while (current?.parentId != null) {
                require(visited.add(current.id)) { "BACKUP_BOOKMARK_CYCLE" }
                depth += 1
                require(depth <= BookmarkTreePolicy.MAX_DEPTH) { "BACKUP_BOOKMARK_DEPTH" }
                current = byId[current.parentId]
            }
        }
    }

    private fun validateSearchEngines(engines: List<SearchEngine>) {
        // 搜索模板直接用于导航，必须复用与管理页完全相同的 URL 策略。
        require(engines.isNotEmpty() && engines.size <= 100) { "BACKUP_SEARCH_ENGINE_COUNT_INVALID" }
        requireUniqueIds(engines.map(SearchEngine::id), "BACKUP_SEARCH_ENGINE_ID_INVALID")
        requireContiguous(engines.map(SearchEngine::position), "BACKUP_SEARCH_ENGINE_ORDER_INVALID")
        engines.forEach { engine ->
            val validated = SearchEnginePolicy.validate(engine.name, engine.searchUrlTemplate)
            require(validated.name == engine.name && validated.searchUrlTemplate == engine.searchUrlTemplate) {
                "BACKUP_SEARCH_ENGINE_VALUE_INVALID"
            }
        }
    }

    private fun validateSettings(
        settings: BrowserSettingsBackup,
        searchEngines: List<SearchEngine>,
        currentToolbarCatalog: MoreToolbarCatalog,
        knownPluginIds: Set<String>,
        supportedTranslationTags: Set<String>,
    ): BrowserSettingsBackup {
        // 设置校验使用当前应用目录，不把备份中的资源 ID 当成可加载代码。
        when (val homePage = settings.homePage) {
            HomePageDestination.Bookmarks -> Unit
            is HomePageDestination.CustomUrl -> require(isPortableWebUrl(homePage.url)) { "BACKUP_HOME_URL_INVALID" }
        }
        settings.selectedSearchEngineId?.let { selected ->
            // 默认引擎必须与同一份快照中的引擎列表绑定。
            require(searchEngines.any { it.id == selected }) { "BACKUP_SEARCH_SELECTION_INVALID" }
        }
        UserAgentPolicy.settings(settings.userAgent.mobileOverride.orEmpty(), settings.userAgent.desktopOverride.orEmpty())
        TextZoomPolicy.requireSelectable(settings.webDisplay.textZoomPercent)
        com.leapsea.aibrowser.domain.download.DownloadThreadPolicy.requireValid(settings.download.parallelConnections)
        com.leapsea.aibrowser.domain.download.DownloadConcurrencyPolicy.requireValid(settings.download.maxConcurrentDownloads)
        require(settings.moreToolbar.orderedToolIds.isNotEmpty()) { "BACKUP_TOOLBAR_ORDER_INVALID" }
        require(settings.moreToolbar.orderedToolIds.all { it.isNotBlank() && it.length <= MAX_ID_LENGTH }) {
            "BACKUP_TOOLBAR_ID_INVALID"
        }
        require(settings.moreToolbar.orderedToolIds.distinct().size == settings.moreToolbar.orderedToolIds.size) {
            "BACKUP_TOOLBAR_ORDER_DUPLICATE"
        }
        require(settings.moreToolbar.enabledToolIds.isNotEmpty()) { "BACKUP_TOOLBAR_EMPTY" }
        require(settings.moreToolbar.enabledToolIds.all { it in settings.moreToolbar.orderedToolIds }) {
            "BACKUP_TOOLBAR_ENABLED_UNKNOWN"
        }
        require(settings.enabledPluginIds.all { it.isNotBlank() && it.length <= MAX_ID_LENGTH }) {
            "BACKUP_PLUGIN_ID_INVALID"
        }
        require(settings.userNetworkFilterRules.size <= com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRulePolicy.MAX_RULES) {
            "BACKUP_NETWORK_RULE_LIMIT"
        }
        require(settings.userNetworkFilterRules.mapNotNull(com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRulePolicy::normalize) == settings.userNetworkFilterRules) {
            "BACKUP_NETWORK_RULE_INVALID"
        }
        require(settings.userNetworkFilterRules.map(UserNetworkFilterRule::key).distinct().size == settings.userNetworkFilterRules.size) {
            "BACKUP_NETWORK_RULE_DUPLICATE"
        }
        require(settings.translation.targetLanguageTag in supportedTranslationTags) { "BACKUP_TRANSLATION_LANGUAGE_INVALID" }
        TabWebViewPoolPolicy.requireSelectable(settings.tabWebViewPool.maxLiveWebViews)
        // schemaVersion 不变时允许资源目录升级：旧工具被删除、新工具追加，不因资源差异拒绝整份备份。
        val compatibleToolbar = MoreToolbarConfigurationPolicy.reconcile(
            currentToolbarCatalog,
            settings.moreToolbar.orderedToolIds,
            settings.moreToolbar.enabledToolIds,
        )
        return settings.copy(
            // 缺失预置默认项时选取快照首项，避免恢复后首页无法搜索。
            selectedSearchEngineId = when {
                settings.selectedSearchEngineId != null -> settings.selectedSearchEngineId
                searchEngines.any { it.id == SearchEngineSelectionPolicy.INITIAL_ENGINE_ID } -> null
                else -> searchEngines.first().id
            },
            moreToolbar = compatibleToolbar,
            // 当前版本不存在的内置插件无法启用，只忽略开关而不放宽代码加载范围。
            enabledPluginIds = settings.enabledPluginIds.filterTo(linkedSetOf()) { it in knownPluginIds },
        )
    }

    private fun validateCookies(cookies: CookieBackup, core: BrowserCoreBackup) {
        // Cookie 边界名必须属于本快照，不允许 JSON 指向任意 Profile。
        val groupIds = core.groups.mapTo(hashSetOf(), BrowserTabGroupRecord::id)
        require(cookies.reason?.length.orZero() <= 256) { "BACKUP_COOKIE_REASON_INVALID" }
        require(cookies.boundaries.map(CookieBackupBoundary::key).distinct().size == cookies.boundaries.size) {
            "BACKUP_COOKIE_BOUNDARY_DUPLICATE"
        }
        when (cookies.status) {
            CookieBackupStatus.UNSUPPORTED -> require(cookies.boundaries.isEmpty()) { "BACKUP_COOKIE_UNSUPPORTED_HAS_DATA" }
            CookieBackupStatus.COMPLETE, CookieBackupStatus.PARTIAL -> Unit
        }
        when (cookies.profileMode) {
            CookieProfileMode.GROUPED -> {
                require(cookies.boundaries.all { it.key in groupIds }) { "BACKUP_COOKIE_GROUP_UNKNOWN" }
                if (cookies.status == CookieBackupStatus.COMPLETE) {
                    require(cookies.boundaries.mapTo(hashSetOf(), CookieBackupBoundary::key) == groupIds) {
                        "BACKUP_COOKIE_GROUP_INCOMPLETE"
                    }
                }
            }
            CookieProfileMode.SHARED -> {
                require(cookies.boundaries.all { it.key == SHARED_COOKIE_BOUNDARY }) {
                    "BACKUP_COOKIE_SHARED_BOUNDARY_INVALID"
                }
                if (cookies.status == CookieBackupStatus.COMPLETE) {
                    require(cookies.boundaries.size == 1) { "BACKUP_COOKIE_SHARED_BOUNDARY_MISSING" }
                }
            }
        }
        val entries = cookies.boundaries.flatMap(CookieBackupBoundary::entries)
        require(entries.size <= MAX_COOKIE_ENTRIES) { "BACKUP_COOKIE_LIMIT" }
        val urlsByGroup = core.tabs.groupBy(BrowserTabRecord::groupId)
            .mapValues { (_, tabs) -> tabs.mapTo(hashSetOf(), BrowserTabRecord::url) }
        val allTabUrls = core.tabs.mapTo(hashSetOf(), BrowserTabRecord::url)
        cookies.boundaries.forEach { boundary ->
            // 只允许为同边界打开 Tab 的精确 URL 写 Cookie，拒绝借导入注入其他站点。
            val allowedUrls = if (cookies.profileMode == CookieProfileMode.GROUPED) {
                urlsByGroup[boundary.key].orEmpty()
            } else {
                allTabUrls
            }
            require(boundary.entries.map { "${it.url}\u0000${it.setCookie}" }.distinct().size == boundary.entries.size) {
                "BACKUP_COOKIE_ENTRY_DUPLICATE"
            }
            boundary.entries.forEach { entry ->
                // Set-Cookie 作为 HTTP 头值不得包含控制字符，避免换行注入。
                require(entry.url in allowedUrls && isPortableWebUrl(entry.url)) { "BACKUP_COOKIE_URL_INVALID" }
                require(entry.setCookie.isNotBlank() && entry.setCookie.length <= MAX_COOKIE_LENGTH) {
                    "BACKUP_COOKIE_VALUE_INVALID"
                }
                require(isSetCookieHeader(entry.setCookie)) {
                    "BACKUP_COOKIE_NAME_INVALID"
                }
                require(entry.setCookie.none { it.code in 0x00..0x1F || it.code == 0x7F }) {
                    "BACKUP_COOKIE_CONTROL_CHARACTER_FORBIDDEN"
                }
            }
        }
    }

    private fun requireUniqueIds(ids: List<String>, error: String) {
        // 安全字符集同时适用 SQLite 主键和 WebView Profile 名，不接受路径分隔符。
        require(ids.all { it.length in 1..MAX_ID_LENGTH && safeIdPattern.matches(it) }) { error }
        require(ids.distinct().size == ids.size) { error }
    }

    private fun requireContiguous(positions: List<Int>, error: String) {
        // 连续排序可让覆盖后的 UI 无需在首次读取时再归一化。
        require(positions.sorted() == positions.indices.toList()) { error }
    }

    private fun isPortableWebUrl(value: String): Boolean = value.length <= MAX_URL_LENGTH && isHttpUrl(value)

    private fun isHttpUrl(value: String): Boolean {
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank() && uri.userInfo == null
    }

    private fun isSetCookieHeader(value: String): Boolean {
        // 只验证 RFC token 形式的名称段，具体属性解析仍交由 WebView CookieManager。
        val pair = value.substringBefore(';')
        val delimiter = pair.indexOf('=')
        if (delimiter <= 0) return false
        return pair.substring(0, delimiter).all { character ->
            character in 'a'..'z' || character in 'A'..'Z' || character in '0'..'9' ||
                character in COOKIE_NAME_SYMBOLS
        }
    }

    private fun Int?.orZero(): Int = this ?: 0

    private val safeIdPattern = Regex("[A-Za-z0-9._-]+")
    private const val COOKIE_NAME_SYMBOLS = "!#$%&'*+-.^_`|~"
    const val SHARED_COOKIE_BOUNDARY = "shared"
}
