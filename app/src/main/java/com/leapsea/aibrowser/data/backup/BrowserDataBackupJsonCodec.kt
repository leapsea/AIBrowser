package com.leapsea.aibrowser.data.backup

import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRule
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleAction
import com.leapsea.aibrowser.domain.adblock.UserNetworkFilterRuleScope
import com.leapsea.aibrowser.domain.backup.BrowserCoreBackup
import com.leapsea.aibrowser.domain.backup.BrowserDataBackup
import com.leapsea.aibrowser.domain.backup.BrowserSettingsBackup
import com.leapsea.aibrowser.domain.backup.CookieBackup
import com.leapsea.aibrowser.domain.backup.CookieBackupBoundary
import com.leapsea.aibrowser.domain.backup.CookieBackupEntry
import com.leapsea.aibrowser.domain.backup.CookieBackupStatus
import com.leapsea.aibrowser.domain.backup.CookieProfileMode
import com.leapsea.aibrowser.domain.backup.PortableDownloadSettings
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.bookmarks.HomePageDestination
import com.leapsea.aibrowser.domain.bottomsheet.BottomSheetPresentationSettings
import com.leapsea.aibrowser.domain.download.DownloadActiveSortOrder
import com.leapsea.aibrowser.domain.localization.AppLanguage
import com.leapsea.aibrowser.domain.miniwindow.MiniWindowSettings
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarConfiguration
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.tabs.BrowserTabGroupRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabRecord
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolSettings
import com.leapsea.aibrowser.domain.theme.ThemePalette
import com.leapsea.aibrowser.domain.translation.TranslationSettings
import com.leapsea.aibrowser.domain.useragent.UserAgentSettings
import com.leapsea.aibrowser.domain.search.SearchResultLinkSettings
import com.leapsea.aibrowser.domain.webdisplay.WebDisplaySettings
import org.json.JSONArray
import org.json.JSONObject

/**
 * Codec 只负责稳定 wire format，所有业务约束由 BrowserDataBackupPolicy 在写入前统一审核。
 * 字段为白名单显式写入，所以后续扩展的本地偏好不会意外泄漏到备份。
 */
object BrowserDataBackupJsonCodec {
    /**
     * 顶层字段按固定顺序生成，方便用户审查明文 JSON 和做文本差异比较。
     * 输出只来自类型化模型，不会枚举应用私有存储。
     */
    fun encode(backup: BrowserDataBackup): String = JSONObject()
        .put("schemaVersion", backup.schemaVersion)
        .put("exportedAtEpochMs", backup.exportedAtEpochMs)
        .put("sessions", encodeSessions(backup.core))
        .put("bookmarks", encodeBookmarks(backup.core.bookmarks))
        .put("searchEngines", encodeSearchEngines(backup.core.searchEngines))
        .put("settings", encodeSettings(backup.settings))
        .put("cookies", encodeCookies(backup.cookies))
        .toString(2)

    /**
     * 解码只建立候选模型，不代表数据已可信或可写入。
     * 调用者必须紧接着执行领域策略的整份校验。
     */
    fun decode(json: String): BrowserDataBackup {
        val root = JSONObject(json)
        val sessions = root.getJSONObject("sessions")
        return BrowserDataBackup(
            schemaVersion = root.getInt("schemaVersion"),
            exportedAtEpochMs = root.getLong("exportedAtEpochMs"),
            core = BrowserCoreBackup(
                groups = sessions.getJSONArray("groups").mapObjects(::decodeGroup),
                tabs = sessions.getJSONArray("tabs").mapObjects(::decodeTab),
                bookmarks = root.getJSONArray("bookmarks").mapObjects(::decodeBookmark),
                searchEngines = root.getJSONArray("searchEngines").mapObjects(::decodeSearchEngine),
            ),
            settings = decodeSettings(root.getJSONObject("settings")),
            cookies = decodeCookies(root.getJSONObject("cookies")),
        )
    }

    /**
     * Group 和 Tab 分开列出，groupId 是唯一的聚合关联键。
     * position 使用整数而非数组下标暗示，便于校验顺序完整性。
     */
    private fun encodeSessions(core: BrowserCoreBackup): JSONObject = JSONObject()
        .put("groups", JSONArray().apply {
            core.groups.forEach { group ->
                put(JSONObject()
                    .put("id", group.id)
                    .put("name", group.name)
                    .put("position", group.position)
                    .put("updatedAtEpochMs", group.updatedAtEpochMs))
            }
        })
        .put("tabs", JSONArray().apply {
            core.tabs.forEach { tab ->
                put(JSONObject()
                    .put("id", tab.id)
                    .put("groupId", tab.groupId)
                    .put("url", tab.url)
                    .put("title", tab.title)
                    .put("position", tab.position)
                    .put("active", tab.active)
                    .put("desktopMode", tab.desktopMode)
                    .put("updatedAtEpochMs", tab.updatedAtEpochMs))
            }
        })

    /**
     * 书签树保留 parentId 和混排 position，不将层级摊平成只有 URL 的列表。
     * 图标由当前安装管理，与文件系统位置一起排除。
     */
    private fun encodeBookmarks(nodes: List<BookmarkNode>): JSONArray = JSONArray().apply {
        nodes.forEach { node ->
            // iconPath 是当前安装的私有相对路径，即使非空也永远不写入 JSON。
            put(JSONObject()
                .put("id", node.id)
                .put("kind", node.kind.name)
                .putNullable("parentId", node.parentId)
                .put("title", node.title)
                .putNullable("url", node.url)
                .put("position", node.position)
                .put("createdAtEpochMs", node.createdAtEpochMs)
                .put("updatedAtEpochMs", node.updatedAtEpochMs))
        }
    }

    /**
     * 自定义引擎保留稳定 ID，默认选择才能在 settings 中引用它。
     * 模板原文保留 {query} 占位符，编码阶段不重写 URL。
     */
    private fun encodeSearchEngines(engines: List<SearchEngine>): JSONArray = JSONArray().apply {
        engines.forEach { engine ->
            put(JSONObject()
                .put("id", engine.id)
                .put("name", engine.name)
                .put("searchUrlTemplate", engine.searchUrlTemplate)
                .put("position", engine.position))
        }
    }

    /**
     * 每类设置都是明确的子对象，不导出仓储的原始 key/value 集合。
     * download 子对象故意没有 URI 字段，结构层面无法表达目录授权。
     */
    private fun encodeSettings(settings: BrowserSettingsBackup): JSONObject {
        val homePage = when (val destination = settings.homePage) {
            HomePageDestination.Bookmarks -> JSONObject().put("mode", "BOOKMARKS")
            is HomePageDestination.CustomUrl -> JSONObject()
                .put("mode", "CUSTOM_URL")
                .put("url", destination.url)
        }
        return JSONObject()
            .put("appLanguage", settings.appLanguage.storageKey)
            .put("themePalette", settings.themePalette.storageKey)
            .put("homePage", homePage)
            .putNullable("selectedSearchEngineId", settings.selectedSearchEngineId)
            .put("userAgent", JSONObject()
                .putNullable("mobileOverride", settings.userAgent.mobileOverride)
                .putNullable("desktopOverride", settings.userAgent.desktopOverride))
            .put("webDisplay", JSONObject().put("textZoomPercent", settings.webDisplay.textZoomPercent))
            .put("download", JSONObject()
                .put("parallelConnections", settings.download.parallelConnections)
                .put("maxConcurrentDownloads", settings.download.maxConcurrentDownloads)
                .put("wifiOnly", settings.download.wifiOnly)
                .put("overwriteExisting", settings.download.overwriteExisting)
                .put("activeSortOrder", settings.download.activeSortOrder.name))
            .put("moreToolbar", JSONObject()
                .put("orderedToolIds", JSONArray(settings.moreToolbar.orderedToolIds))
                .put("enabledToolIds", JSONArray(settings.moreToolbar.enabledToolIds.sorted())))
            .put("enabledPluginIds", JSONArray(settings.enabledPluginIds.sorted()))
            .put("userNetworkFilterRules", JSONArray().apply {
                settings.userNetworkFilterRules.forEach { rule ->
                    put(JSONObject()
                        .put("value", rule.value)
                        .put("scope", rule.scope.name)
                        .put("action", rule.action.name)
                        .put("enabled", rule.enabled))
                }
            })
            .put("translation", JSONObject()
                .put("targetLanguageTag", settings.translation.targetLanguageTag)
                .put("wifiOnlyModelDownload", settings.translation.wifiOnlyModelDownload))
            .put("showTabMoveWarning", settings.showTabMoveWarning)
            .put("tabWebViewPool", JSONObject().put("maxLiveWebViews", settings.tabWebViewPool.maxLiveWebViews))
            .put("bottomSheet", JSONObject().put("edgeToEdge", settings.bottomSheet.edgeToEdge))
            .put("miniWindow", JSONObject().put(
                "keepScreenOnInPictureInPicture",
                settings.miniWindow.keepScreenOnInPictureInPicture,
            ))
            .put("searchResultLinks", JSONObject().put("directLinks", settings.searchResultLinks.directLinks))
    }

    /**
     * Cookie 字符串按 Set-Cookie 原子值保存，不拆分或重排安全属性。
     * status/reason 即使在无数据时也存在，用户可判断是空 Cookie 还是设备不支持。
     */
    private fun encodeCookies(cookies: CookieBackup): JSONObject = JSONObject()
        .put("status", cookies.status.name)
        .put("profileMode", cookies.profileMode.name)
        .putNullable("reason", cookies.reason)
        .put("boundaries", JSONArray().apply {
            cookies.boundaries.forEach { boundary ->
                put(JSONObject()
                    .put("key", boundary.key)
                    .put("entries", JSONArray().apply {
                        boundary.entries.forEach { entry ->
                            put(JSONObject().put("url", entry.url).put("setCookie", entry.setCookie))
                        }
                    }))
            }
        })

    /** 解码保留时间和顺序事实，策略层再决定它们是否合法。 */
    private fun decodeGroup(value: JSONObject): BrowserTabGroupRecord = BrowserTabGroupRecord(
        id = value.getString("id"),
        name = value.getString("name"),
        position = value.getInt("position"),
        updatedAtEpochMs = value.getLong("updatedAtEpochMs"),
    )

    /** active 和 desktopMode 必须是 JSON boolean，不接受字符串容错。 */
    private fun decodeTab(value: JSONObject): BrowserTabRecord = BrowserTabRecord(
        id = value.getString("id"),
        groupId = value.getString("groupId"),
        url = value.getString("url"),
        title = value.getString("title"),
        position = value.getInt("position"),
        active = value.getBoolean("active"),
        desktopMode = value.getBoolean("desktopMode"),
        updatedAtEpochMs = value.getLong("updatedAtEpochMs"),
    )

    /** 书签类型使用枚举名，未知节点类型会使整份导入失败。 */
    private fun decodeBookmark(value: JSONObject): BookmarkNode = BookmarkNode(
        id = value.getString("id"),
        kind = BookmarkNodeKind.valueOf(value.getString("kind")),
        parentId = value.nullableString("parentId"),
        title = value.getString("title"),
        url = value.nullableString("url"),
        // 备份不接受也不恢复任何本地图标地址。
        iconPath = null,
        position = value.getInt("position"),
        createdAtEpochMs = value.getLong("createdAtEpochMs"),
        updatedAtEpochMs = value.getLong("updatedAtEpochMs"),
    )

    /** 引擎实体不在 Codec 中调用网络，校验只会使用 URI 结构。 */
    private fun decodeSearchEngine(value: JSONObject): SearchEngine = SearchEngine(
        id = value.getString("id"),
        name = value.getString("name"),
        searchUrlTemplate = value.getString("searchUrlTemplate"),
        position = value.getInt("position"),
    )

    /**
     * 枚举使用稳定 key 或名称解析，不使用 ordinal 跨版本传递。
     * nullable 字段要求真正 JSON null，空字符串仍交给业务策略判断。
     */
    private fun decodeSettings(value: JSONObject): BrowserSettingsBackup {
        val homePageValue = value.getJSONObject("homePage")
        val homePage = when (homePageValue.getString("mode")) {
            "BOOKMARKS" -> HomePageDestination.Bookmarks
            "CUSTOM_URL" -> HomePageDestination.CustomUrl(homePageValue.getString("url"))
            else -> error("BACKUP_HOME_MODE_INVALID")
        }
        val download = value.getJSONObject("download")
        val toolbar = value.getJSONObject("moreToolbar")
        val translation = value.getJSONObject("translation")
        return BrowserSettingsBackup(
            appLanguage = AppLanguage.entries.firstOrNull { it.storageKey == value.getString("appLanguage") }
                ?: error("BACKUP_LANGUAGE_INVALID"),
            themePalette = ThemePalette.entries.firstOrNull { it.storageKey == value.getString("themePalette") }
                ?: error("BACKUP_THEME_INVALID"),
            homePage = homePage,
            selectedSearchEngineId = value.nullableString("selectedSearchEngineId"),
            userAgent = value.getJSONObject("userAgent").let { userAgent ->
                UserAgentSettings(userAgent.nullableString("mobileOverride"), userAgent.nullableString("desktopOverride"))
            },
            webDisplay = WebDisplaySettings(value.getJSONObject("webDisplay").getInt("textZoomPercent")),
            download = PortableDownloadSettings(
                parallelConnections = download.getInt("parallelConnections"),
                maxConcurrentDownloads = download.getInt("maxConcurrentDownloads"),
                wifiOnly = download.getBoolean("wifiOnly"),
                overwriteExisting = download.getBoolean("overwriteExisting"),
                activeSortOrder = DownloadActiveSortOrder.valueOf(download.getString("activeSortOrder")),
            ),
            moreToolbar = MoreToolbarConfiguration(
                orderedToolIds = toolbar.getJSONArray("orderedToolIds").stringList(),
                enabledToolIds = toolbar.getJSONArray("enabledToolIds").stringList().toSet(),
            ),
            enabledPluginIds = value.getJSONArray("enabledPluginIds").stringList().toSet(),
            userNetworkFilterRules = value.getJSONArray("userNetworkFilterRules").mapObjects { rule ->
                UserNetworkFilterRule(
                    value = rule.getString("value"),
                    scope = UserNetworkFilterRuleScope.valueOf(rule.getString("scope")),
                    action = UserNetworkFilterRuleAction.valueOf(rule.getString("action")),
                    enabled = rule.getBoolean("enabled"),
                )
            },
            translation = TranslationSettings(
                targetLanguageTag = translation.getString("targetLanguageTag"),
                wifiOnlyModelDownload = translation.getBoolean("wifiOnlyModelDownload"),
            ),
            showTabMoveWarning = value.getBoolean("showTabMoveWarning"),
            tabWebViewPool = TabWebViewPoolSettings(value.getJSONObject("tabWebViewPool").getInt("maxLiveWebViews")),
            bottomSheet = BottomSheetPresentationSettings(value.getJSONObject("bottomSheet").getBoolean("edgeToEdge")),
            miniWindow = MiniWindowSettings(
                value.getJSONObject("miniWindow").getBoolean("keepScreenOnInPictureInPicture")
            ),
            // 旧备份缺少该对象时沿用默认值，保证向前兼容。
            searchResultLinks = value.optJSONObject("searchResultLinks")
                ?.let { SearchResultLinkSettings(it.optBoolean("directLinks", true)) }
                ?: SearchResultLinkSettings(),
        )
    }

    /**
     * 边界和条目只做结构映射，不在这里触碰 CookieManager。
     * 与打开 Tab 的对应性由同一份快照上的策略校验完成。
     */
    private fun decodeCookies(value: JSONObject): CookieBackup = CookieBackup(
        status = CookieBackupStatus.valueOf(value.getString("status")),
        profileMode = CookieProfileMode.valueOf(value.getString("profileMode")),
        reason = value.nullableString("reason"),
        boundaries = value.getJSONArray("boundaries").mapObjects { boundary ->
            CookieBackupBoundary(
                key = boundary.getString("key"),
                entries = boundary.getJSONArray("entries").mapObjects { entry ->
                    CookieBackupEntry(entry.getString("url"), entry.getString("setCookie"))
                },
            )
        },
    )

    /** 显式 null 让缺失字段与“已知无值”在 wire format 中保持区分。 */
    private fun JSONObject.putNullable(key: String, value: String?): JSONObject = put(key, value ?: JSONObject.NULL)

    private fun JSONObject.nullableString(key: String): String? = if (isNull(key)) null else getString(key)

    private fun JSONArray.stringList(): List<String> = List(length()) { index -> getString(index) }

    private fun <T> JSONArray.mapObjects(transform: (JSONObject) -> T): List<T> =
        List(length()) { index -> transform(getJSONObject(index)) }
}
