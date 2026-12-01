package com.leapsea.aibrowser.data.backup

import com.leapsea.aibrowser.domain.backup.BrowserCoreBackup
import com.leapsea.aibrowser.domain.backup.BrowserDataBackup
import com.leapsea.aibrowser.domain.backup.BrowserDataBackupPolicy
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
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarCatalog
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarToolDefinition
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarToolKind
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.tabs.BrowserTabGroupRecord
import com.leapsea.aibrowser.domain.tabs.BrowserTabRecord
import com.leapsea.aibrowser.domain.tabs.TabWebViewPoolSettings
import com.leapsea.aibrowser.domain.theme.ThemePalette
import com.leapsea.aibrowser.domain.translation.TranslationSettings
import com.leapsea.aibrowser.domain.useragent.UserAgentSettings
import com.leapsea.aibrowser.domain.webdisplay.WebDisplaySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import com.leapsea.aibrowser.domain.search.SearchResultLinkSettings
import org.junit.Test

/**
 * 测试样本同时覆盖会话、收藏、设置和 Cookie，防止只验证局部子对象。
 * 所有用例是纯 JVM 测试，不读写真机或模拟器数据。
 */
class BrowserDataBackupJsonCodecTest {
    /**
     * 往返相等性固定 schema v1 的基本结构。
     * Cookie 断言额外保证安全属性没有被简化成 name=value。
     */
    @Test
    fun `round trip keeps portable values and cookie attributes`() {
        val backup = sampleBackup()

        val decoded = BrowserDataBackupJsonCodec.decode(BrowserDataBackupJsonCodec.encode(backup))

        assertEquals(backup, decoded)
        assertEquals("session=value; Domain=.example.com; Path=/; Secure; HttpOnly", decoded.cookies.boundaries.single().entries.single().setCookie)
    }

    /** 搜索结果直达开关随设置备份往返；缺少该字段的旧备份回落到默认开启。 */
    @Test
    fun `search result link setting round trips and defaults for older backups`() {
        val backup = sampleBackup().let { it.copy(settings = it.settings.copy(searchResultLinks = SearchResultLinkSettings(false))) }
        val encoded = BrowserDataBackupJsonCodec.encode(backup)
        assertEquals(false, BrowserDataBackupJsonCodec.decode(encoded).settings.searchResultLinks.directLinks)

        val legacy = org.json.JSONObject(encoded)
        legacy.getJSONObject("settings").remove("searchResultLinks")
        assertEquals(true, BrowserDataBackupJsonCodec.decode(legacy.toString()).settings.searchResultLinks.directLinks)
    }

    /**
     * 本地路径即使存在于输入领域对象，Codec 也只能输出白名单字段。
     * 解码结果以空图标返回，确认不会在另一安装上复用路径。
     */
    @Test
    fun `encoder never writes local bookmark icon or download directory fields`() {
        val backup = sampleBackup().let { source ->
            source.copy(
                core = source.core.copy(
                    bookmarks = source.core.bookmarks.map { it.copy(iconPath = "/data/user/0/app/files/icon.png") }
                )
            )
        }

        val json = BrowserDataBackupJsonCodec.encode(backup)
        val decoded = BrowserDataBackupJsonCodec.decode(json)

        assertFalse(json.contains("iconPath"))
        assertFalse(json.contains("destinationTreeUri"))
        assertFalse(json.contains("/data/user/0"))
        assertEquals(null, decoded.core.bookmarks.single().iconPath)
    }

    /**
     * Codec 的忽略行为不能替代领域防线。
     * 手工构造的路径对象在进入仓储前仍必须被整份拒绝。
     */
    @Test
    fun `policy rejects local icon injection before database writes`() {
        val backup = sampleBackup().let { source ->
            source.copy(
                core = source.core.copy(
                    bookmarks = source.core.bookmarks.map { it.copy(iconPath = "content://foreign/icon") }
                )
            )
        }

        assertThrows(IllegalArgumentException::class.java) {
            validate(backup)
        }
    }

    /**
     * GROUPED 备份的边界键必须来自同份快照的 group。
     * 未知键不能触发 ProfileStore 创建任意命名 Profile。
     */
    @Test
    fun `policy rejects cookie boundary for an unknown group`() {
        val backup = sampleBackup().copy(
            cookies = sampleBackup().cookies.copy(
                boundaries = listOf(CookieBackupBoundary("unknown-group", emptyList()))
            )
        )

        assertThrows(IllegalArgumentException::class.java) {
            validate(backup)
        }
    }

    /**
     * Cookie 只可写入其所属边界已打开 Tab 的精确 URL。
     * 这个约束阻止备份文件成为任意站点 Cookie 注入通道。
     */
    @Test
    fun `policy rejects cookies unrelated to imported open tabs`() {
        val backup = sampleBackup().let { source ->
            source.copy(
                cookies = source.cookies.copy(
                    boundaries = listOf(
                        CookieBackupBoundary(
                            "group-1",
                            listOf(CookieBackupEntry("https://other.example/", "session=value; Path=/")),
                        )
                    )
                )
            )
        }

        assertThrows(IllegalArgumentException::class.java) {
            validate(backup)
        }
    }

    /** 基准样本必须能通过全部约束，否则其他失败用例没有有效对照。 */
    @Test
    fun `sample backup satisfies full prevalidation`() {
        val backup = sampleBackup()
        assertEquals(backup, validate(backup))
    }

    /**
     * schema 不变时，资源目录可以演进：退役 ID 被忽略，当前必需项被补入。
     * 默认搜索引擎不存在时使用快照首项，保持首页可用。
     */
    @Test
    fun `same schema reconciles retired toolbar and plugin ids`() {
        val source = sampleBackup().let { backup ->
            backup.copy(
                settings = backup.settings.copy(
                    selectedSearchEngineId = null,
                    moreToolbar = MoreToolbarConfiguration(listOf("retired-tool"), setOf("retired-tool")),
                    enabledPluginIds = setOf("retired-plugin"),
                )
            )
        }

        val compatible = validate(source)

        assertEquals("search-1", compatible.settings.selectedSearchEngineId)
        assertEquals(listOf("bookmarks"), compatible.settings.moreToolbar.orderedToolIds)
        assertEquals(setOf("bookmarks"), compatible.settings.moreToolbar.enabledToolIds)
        assertEquals(emptySet<String>(), compatible.settings.enabledPluginIds)
    }

    /** 当前资源目录在单一辅助方法中固定，所有用例共享相同目标环境。 */
    private fun validate(backup: BrowserDataBackup): BrowserDataBackup = BrowserDataBackupPolicy.validate(
        backup,
        currentToolbarCatalog = MoreToolbarCatalog(
            schemaVersion = 1,
            columns = 1,
            tools = listOf(
                MoreToolbarToolDefinition(
                    id = "bookmarks",
                    viewIdResourceName = "bookmarks",
                    labelResourceName = "bookmarks",
                    iconResourceName = "bookmarks",
                    kind = MoreToolbarToolKind.ACTION,
                    enabledByDefault = true,
                )
            ),
        ),
        knownPluginIds = setOf("network-filter"),
        supportedTranslationTags = setOf("zh", "en"),
    )

    /** 样本仅使用可移植 HTTPS 地址，不嵌入任何当前工作站路径。 */
    private fun sampleBackup(): BrowserDataBackup {
        val group = BrowserTabGroupRecord("group-1", "工作", 0, 1_000L)
        val tab = BrowserTabRecord(
            id = "tab-1",
            groupId = group.id,
            url = "https://example.com/account",
            title = "Example",
            position = 0,
            active = true,
            desktopMode = false,
            updatedAtEpochMs = 2_000L,
        )
        val bookmark = BookmarkNode(
            id = "bookmark-1",
            kind = BookmarkNodeKind.BOOKMARK,
            parentId = null,
            title = "Example",
            url = "https://example.com/",
            iconPath = null,
            position = 0,
            createdAtEpochMs = 3_000L,
            updatedAtEpochMs = 3_000L,
        )
        val settings = BrowserSettingsBackup(
            appLanguage = AppLanguage.SIMPLIFIED_CHINESE,
            themePalette = ThemePalette.INDIGO,
            homePage = HomePageDestination.Bookmarks,
            selectedSearchEngineId = "search-1",
            userAgent = UserAgentSettings(null, "Mozilla/5.0 Test"),
            webDisplay = WebDisplaySettings(100),
            download = PortableDownloadSettings(2, 2, true, false, DownloadActiveSortOrder.RUNNING_FIRST),
            moreToolbar = MoreToolbarConfiguration(listOf("bookmarks"), setOf("bookmarks")),
            enabledPluginIds = setOf("network-filter"),
            userNetworkFilterRules = emptyList(),
            translation = TranslationSettings("zh", true),
            showTabMoveWarning = true,
            tabWebViewPool = TabWebViewPoolSettings(3),
            bottomSheet = BottomSheetPresentationSettings(true),
            miniWindow = MiniWindowSettings(false),
        )
        return BrowserDataBackup(
            exportedAtEpochMs = 4_000L,
            core = BrowserCoreBackup(
                groups = listOf(group),
                tabs = listOf(tab),
                bookmarks = listOf(bookmark),
                searchEngines = listOf(SearchEngine("search-1", "Example", "https://example.com/?q={query}", 0)),
            ),
            settings = settings,
            cookies = CookieBackup(
                status = CookieBackupStatus.COMPLETE,
                profileMode = CookieProfileMode.GROUPED,
                reason = null,
                boundaries = listOf(
                    CookieBackupBoundary(
                        group.id,
                        listOf(
                            CookieBackupEntry(
                                tab.url,
                                "session=value; Domain=.example.com; Path=/; Secure; HttpOnly",
                            )
                        ),
                    )
                ),
            ),
        )
    }
}
