package com.leapsea.aibrowser.data.home

import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeSnapshot
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.theme.ThemeColorScheme
import java.util.Base64

object HomePageDocument {
    // 模板 token 分为 HTML 属性与 script JSON 两类，替换时不得混用转义器。
    private const val SEARCH_ENGINES_TOKEN = "__SEARCH_ENGINES_JSON__"
    // 选择 ID 和空态文案都是 JSON token，禁止直接插入 HTML 文本节点。
    private const val SELECTED_SEARCH_ENGINE_ID_TOKEN = "__SELECTED_SEARCH_ENGINE_ID_JSON__"
    private const val BOOKMARKS_TOKEN = "__BOOKMARKS_JSON__"
    private const val THEME_PRIMARY_TOKEN = "__THEME_PRIMARY__"
    private const val THEME_PRIMARY_PRESSED_TOKEN = "__THEME_PRIMARY_PRESSED__"
    private const val THEME_PRIMARY_CONTAINER_TOKEN = "__THEME_PRIMARY_CONTAINER__"
    private const val LANGUAGE_TOKEN = "__HOME_LANGUAGE__"
    private const val TITLE_TOKEN = "__HOME_TITLE__"
    private const val SEARCH_ENGINE_LABEL_TOKEN = "__SEARCH_ENGINE_LABEL__"
    private const val SEARCH_INPUT_LABEL_TOKEN = "__SEARCH_INPUT_LABEL__"
    private const val SEARCH_INPUT_HINT_TOKEN = "__SEARCH_INPUT_HINT__"
    private const val SEARCH_BUTTON_TOKEN = "__SEARCH_BUTTON__"
    private const val BOOKMARKS_EMPTY_TOKEN = "__BOOKMARKS_EMPTY__"
    private const val FOLDER_BACK_TOKEN = "__FOLDER_BACK__"
    private const val NO_SEARCH_ENGINES_TOKEN = "__NO_SEARCH_ENGINES_JSON__"
    private const val NO_DEFAULT_SEARCH_ENGINE_TOKEN = "__NO_DEFAULT_SEARCH_ENGINE_JSON__"

    fun render(
        template: String,
        searchEngines: List<SearchEngine>,
        selectedSearchEngineId: String? = null,
        bookmarkTree: BookmarkTreeSnapshot,
        iconBytes: (BookmarkNode) -> ByteArray? = { null },
        themeColors: ThemeColorScheme? = null,
        text: HomePageText = HomePageText(),
    ): String = template
        .replace(LANGUAGE_TOKEN, html(text.language))
        .replace(TITLE_TOKEN, html(text.title))
        .replace(SEARCH_ENGINE_LABEL_TOKEN, html(text.searchEngineLabel))
        .replace(SEARCH_INPUT_LABEL_TOKEN, html(text.searchInputLabel))
        .replace(SEARCH_INPUT_HINT_TOKEN, html(text.searchInputHint))
        .replace(SEARCH_BUTTON_TOKEN, html(text.searchButton))
        .replace(BOOKMARKS_EMPTY_TOKEN, html(text.bookmarksEmpty))
        .replace(FOLDER_BACK_TOKEN, html(text.folderBack))
        .replace(NO_SEARCH_ENGINES_TOKEN, json(text.noSearchEngines))
        .replace(NO_DEFAULT_SEARCH_ENGINE_TOKEN, json(text.noDefaultSearchEngine))
        // 未选中时注入空字符串，页面侧必须禁用搜索而不能按可排序数组首项猜测默认值。
        .replace(SELECTED_SEARCH_ENGINE_ID_TOKEN, json(selectedSearchEngineId.orEmpty()))
        .replace(
            SEARCH_ENGINES_TOKEN,
            searchEngines.joinToString(prefix = "[", postfix = "]") { engine ->
                """{"id":${json(engine.id)},"name":${json(engine.name)},"searchUrlTemplate":${json(engine.searchUrlTemplate)}}"""
            },
        )
        .replace(
            BOOKMARKS_TOKEN,
            bookmarkTreeJson(bookmarkTree, iconBytes),
        )
        .let { document ->
            if (themeColors == null) document else document
                .replace(THEME_PRIMARY_TOKEN, themeColors.primaryCss)
                .replace(THEME_PRIMARY_PRESSED_TOKEN, themeColors.primaryPressedCss)
                .replace(THEME_PRIMARY_CONTAINER_TOKEN, themeColors.primaryContainerCss)
        }

    /**
     * 首页数据保留父子结构，但只从根节点开始输出，避免异常孤儿节点成为隐式根目录。
     * ancestorIds 是最后一道环防线；正常 SQLite 外键树不会命中该分支。
     * childrenByParent 保留快照的已排序顺序，文件夹和收藏依旧可混合排列。
     * 图标只从应用私有存储读取并内联，生成的首页不会自行请求 favicon 或暴露文件路径。
     * 用户标题和 URL 必须通过 json 编码，不能直接拼接到 script 中。
     */
    private fun bookmarkTreeJson(
        snapshot: BookmarkTreeSnapshot,
        iconBytes: (BookmarkNode) -> ByteArray?,
    ): String {
        val childrenByParent = snapshot.nodes.groupBy { it.parentId }

        // 局部递归只有一个入口，使文件夹与链接的 JSON 边界保持穷举。
        fun nodeJson(node: BookmarkNode, ancestorIds: Set<String>): String? {
            // 异常环中只舍弃重复节点，不让首页渲染陷入无限递归。
            if (node.id in ancestorIds) return null
            val base = """"id":${json(node.id)},"title":${json(node.title)}"""
            return when (node.kind) {
                BookmarkNodeKind.FOLDER -> {
                    // 子数组作为文件夹卡片的唯一数据源，JS 无需再按 parentId 重建树。
                    val childJson = childrenByParent[node.id].orEmpty()
                        .mapNotNull { child -> nodeJson(child, ancestorIds + node.id) }
                        .joinToString(prefix = "[", postfix = "]")
                    """{"kind":"folder",$base,"children":$childJson}"""
                }
                BookmarkNodeKind.BOOKMARK -> {
                    // 缺失 URL 的损坏收藏不具备导航语义，不应生成可点击卡片。
                    val url = node.url ?: return null
                    val iconDataUrl = iconBytes(node)?.let {
                        json("data:image/png;base64,${Base64.getEncoder().encodeToString(it)}")
                    } ?: "null"
                    """{"kind":"bookmark",$base,"url":${json(url)},"iconDataUrl":$iconDataUrl}"""
                }
            }
        }

        return childrenByParent[null].orEmpty()
            // 只有 parentId=null 才是首页根项，子节点必须经所属文件夹进入弹层。
            .mapNotNull { node -> nodeJson(node, emptySet()) }
            .joinToString(prefix = "[", postfix = "]")
    }

    // HTML 文案 token 可以出现在属性中，因此引号与单引号也必须编码。
    private fun html(value: String): String = buildString(value.length) {
        value.forEach { char ->
            when (char) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&#39;")
                else -> append(char)
            }
        }
    }

    // JSON 额外转义 HTML 边界字符和行分隔符，防止用户文本结束 script 标签。
    private fun json(value: String): String = buildString(value.length + 2) {
        append('"')
        value.forEach { char ->
            when (char) {
                '"' -> append("\\\"")
                '\\' -> append("\\\\")
                '\b' -> append("\\b")
                '\u000C' -> append("\\f")
                '\n' -> append("\\n")
                '\r' -> append("\\r")
                '\t' -> append("\\t")
                '<' -> append("\\u003c")
                '>' -> append("\\u003e")
                '&' -> append("\\u0026")
                '\u2028' -> append("\\u2028")
                '\u2029' -> append("\\u2029")
                else -> if (char.code < 0x20) {
                    append("\\u")
                    append(char.code.toString(16).padStart(4, '0'))
                } else {
                    append(char)
                }
            }
        }
        append('"')
    }
}

data class HomePageText(
    val language: String = "en",
    val title: String = "Home",
    val searchEngineLabel: String = "Search engine",
    val searchInputLabel: String = "Search terms",
    val searchInputHint: String = "Search or enter a web address",
    val searchButton: String = "Search",
    val bookmarksEmpty: String = "No bookmarks yet",
    val folderBack: String = "Back",
    val noSearchEngines: String = "No search engines",
    val noDefaultSearchEngine: String = "Select a default search engine",
)
