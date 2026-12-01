package com.leapsea.aibrowser.data.home

import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeSnapshot
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.theme.ThemeColorScheme
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomePageDocumentTest {
    @Test
    fun `renders engines and bookmarks into template`() {
        val rendered = HomePageDocument.render(
            template = "engines=__SEARCH_ENGINES_JSON__;bookmarks=__BOOKMARKS_JSON__",
            searchEngines = listOf(SearchEngine("engine", "Example", "https://e.test/?q={query}", 0)),
            bookmarkTree = BookmarkTreeSnapshot(listOf(bookmarkNode())),
        )

        assertTrue(rendered.contains("\"searchUrlTemplate\":\"https://e.test/?q={query}\""))
        assertTrue(rendered.contains("\"title\":\"Bookmark\""))
        assertFalse(rendered.contains("__SEARCH_ENGINES_JSON__"))
        assertFalse(rendered.contains("__BOOKMARKS_JSON__"))
    }

    @Test
    fun `escapes script closing text from user controlled titles`() {
        val rendered = HomePageDocument.render(
            template = "const bookmarks=__BOOKMARKS_JSON__",
            searchEngines = emptyList(),
            bookmarkTree = BookmarkTreeSnapshot(
                listOf(bookmarkNode(title = "</script><script>alert(1)</script>\u2028\u2029")),
            ),
        )

        assertFalse(rendered.contains("</script>"))
        assertTrue(rendered.contains("\\u003c/script\\u003e"))
        assertTrue(rendered.contains("\\u2028\\u2029"))
    }

    @Test
    fun `embeds only locally supplied bookmark icon bytes`() {
        val bookmark = bookmarkNode(iconPath = "bookmark_icons/site.png")
        val rendered = HomePageDocument.render(
            template = "const bookmarks=__BOOKMARKS_JSON__",
            searchEngines = emptyList(),
            bookmarkTree = BookmarkTreeSnapshot(listOf(bookmark)),
            iconBytes = { byteArrayOf(1, 2, 3) },
        )

        assertTrue(rendered.contains("\"iconDataUrl\":\"data:image/png;base64,AQID\""))
        assertFalse(rendered.contains("bookmark_icons/site.png"))
        assertFalse(rendered.contains("https://b.test/favicon.ico"))
    }

    @Test
    fun `injects selected palette into internal home css`() {
        val rendered = HomePageDocument.render(
            template = "__THEME_PRIMARY__|__THEME_PRIMARY_PRESSED__|__THEME_PRIMARY_CONTAINER__",
            searchEngines = emptyList(),
            bookmarkTree = BookmarkTreeSnapshot(emptyList()),
            themeColors = ThemeColorScheme("#D96300", "#B85100", "#FFF0E2"),
        )

        assertTrue(rendered.contains("#D96300|#B85100|#FFF0E2"))
        assertFalse(rendered.contains("__THEME_"))
    }

    @Test
    fun `injects locale text into home template without leaving text tokens`() {
        val rendered = HomePageDocument.render(
            template = """
                <html lang="__HOME_LANGUAGE__"><title>__HOME_TITLE__</title>
                <input aria-label="__SEARCH_INPUT_LABEL__" placeholder="__SEARCH_INPUT_HINT__">
                <button>__SEARCH_BUTTON__</button><span>__BOOKMARKS_EMPTY__</span>
                <script>const noEngines = __NO_SEARCH_ENGINES_JSON__; const noDefault = __NO_DEFAULT_SEARCH_ENGINE_JSON__;</script>
            """.trimIndent(),
            searchEngines = emptyList(),
            bookmarkTree = BookmarkTreeSnapshot(emptyList()),
            text = HomePageText(
                language = "zh-CN",
                title = "首页",
                searchEngineLabel = "搜索引擎",
                searchInputLabel = "搜索关键词",
                searchInputHint = "搜索或输入内容",
                searchButton = "搜索",
                bookmarksEmpty = "暂无收藏",
                noSearchEngines = "无搜索引擎",
                noDefaultSearchEngine = "请选择默认搜索引擎",
            ),
        )

        assertTrue(rendered.contains("lang=\"zh-CN\""))
        assertTrue(rendered.contains("placeholder=\"搜索或输入内容\""))
        assertTrue(rendered.contains("const noEngines = \"无搜索引擎\""))
        // 无默认与空引擎列表有不同下一步，两个 JSON token 都必须由 native 侧完成替换。
        assertTrue(rendered.contains("const noDefault = \"请选择默认搜索引擎\""))
        assertFalse(rendered.contains("__HOME_"))
        assertFalse(rendered.contains("__SEARCH_"))
        assertFalse(rendered.contains("__NO_DEFAULT_SEARCH_ENGINE_JSON__"))
        assertFalse(rendered.contains("__BOOKMARKS_EMPTY__"))
    }

    @Test
    fun `injects native selected engine id without exposing a storage mechanism`() {
        // 内部首页只消费 native 解析出的 ID，避免 WebView storage 按 profile 分叉默认选择。
        // token 经 JSON 编码后可安全放入 script 常量，不允许拼接未转义的用户值。
        val rendered = HomePageDocument.render(
            template = "const selected = __SELECTED_SEARCH_ENGINE_ID_JSON__;",
            searchEngines = emptyList(),
            selectedSearchEngineId = "builtin-bing",
            bookmarkTree = BookmarkTreeSnapshot(emptyList()),
        )

        // ID 只代表默认选择，不承担 Tab URL 或搜索 query 的持久化职责。
        assertTrue(rendered.contains("const selected = \"builtin-bing\";"))
        assertFalse(rendered.contains("__SELECTED_SEARCH_ENGINE_ID_JSON__"))
    }

    @Test
    fun `preserves folders and ordered children in homepage json`() {
        val rendered = HomePageDocument.render(
            template = "const bookmarks=__BOOKMARKS_JSON__",
            searchEngines = emptyList(),
            bookmarkTree = BookmarkTreeSnapshot(
                listOf(
                    BookmarkNode("folder", BookmarkNodeKind.FOLDER, null, "Tools", null, null, 0, 1, 1),
                    bookmarkNode(id = "nested", parentId = "folder", title = "Nested"),
                    bookmarkNode(id = "root", title = "Root", position = 1),
                ),
            ),
        )

        assertTrue(rendered.contains("\"kind\":\"folder\""))
        assertTrue(rendered.contains("\"children\":[{\"kind\":\"bookmark\""))
        assertTrue(rendered.indexOf("\"title\":\"Tools\"") < rendered.indexOf("\"title\":\"Root\""))
    }

    private fun bookmarkNode(
        id: String = "id",
        parentId: String? = null,
        title: String = "Bookmark",
        iconPath: String? = null,
        position: Int = 0,
    ) = BookmarkNode(
        id = id,
        kind = BookmarkNodeKind.BOOKMARK,
        parentId = parentId,
        title = title,
        url = "https://b.test/$id",
        iconPath = iconPath,
        position = position,
        createdAtEpochMs = 1,
        updatedAtEpochMs = 2,
    )
}
