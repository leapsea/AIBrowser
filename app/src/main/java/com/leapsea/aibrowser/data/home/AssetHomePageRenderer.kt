package com.leapsea.aibrowser.data.home

import android.content.Context
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.bookmarks.BookmarkRepository
import com.leapsea.aibrowser.domain.bookmarks.BookmarkIconStore
import com.leapsea.aibrowser.domain.home.HomePageRenderer
import com.leapsea.aibrowser.domain.search.SearchEngineRepository
import com.leapsea.aibrowser.domain.search.SearchEngineSelectionPolicy
import com.leapsea.aibrowser.domain.search.SearchEngineSelectionRepository
import com.leapsea.aibrowser.domain.theme.ThemePaletteCatalog
import com.leapsea.aibrowser.domain.theme.ThemeSettingsRepository

/**
 * 将应用级偏好与收藏树投影为单份自包含 HTML，WebView 不直接访问仓储或图标文件。
 * 每次内部首页刷新都读取一份完整快照，文件夹弹层与管理页因而共享同一层级事实源。
 */
class AssetHomePageRenderer(
    context: Context,
    private val searchEngineRepository: SearchEngineRepository,
    private val searchEngineSelectionRepository: SearchEngineSelectionRepository,
    private val bookmarkRepository: BookmarkRepository,
    private val bookmarkIconStore: BookmarkIconStore,
    private val themeSettingsRepository: ThemeSettingsRepository,
    private val themePaletteCatalog: ThemePaletteCatalog,
) : HomePageRenderer {
    private val appContext = context.applicationContext

    private val template: String by lazy {
        appContext.assets.open(ASSET_PATH).bufferedReader().use { it.readText() }
    }

    override fun render(): String {
        // 仓储读取失败仍按既有渲染失败路径处理；这里不吞掉异常伪造空搜索引擎。
        val engines = searchEngineRepository.list()
        // 首页只接收已解析的 ID；失效偏好回退不写回，以免渲染产生隐式持久化。
        val selected = SearchEngineSelectionPolicy.selected(engines, searchEngineSelectionRepository.loadSelectedId())
        // 同一默认 ID 跨 Profile 生效，但本次渲染不能因回退修改应用级偏好。
        return HomePageDocument.render(
            // token 在 Kotlin 侧先做 JSON 转义，HTML 仅消费已编码值。
            template = template,
            searchEngines = engines,
            selectedSearchEngineId = selected?.id,
            bookmarkTree = bookmarkRepository.snapshotTree(),
            iconBytes = { node -> node.iconPath?.let(bookmarkIconStore::read) },
            themeColors = themePaletteCatalog.colors(themeSettingsRepository.load()),
            text = HomePageText(
                language = appContext.getString(R.string.home_page_html_language),
                title = appContext.getString(R.string.home_page_html_title),
                searchEngineLabel = appContext.getString(R.string.home_page_html_search_engine_label),
                searchInputLabel = appContext.getString(R.string.home_page_html_search_input_label),
                searchInputHint = appContext.getString(R.string.home_page_html_search_input_hint),
                searchButton = appContext.getString(R.string.home_page_html_search_button),
                bookmarksEmpty = appContext.getString(R.string.home_page_html_bookmarks_empty),
                folderBack = appContext.getString(R.string.home_page_html_folder_back),
                noSearchEngines = appContext.getString(R.string.home_page_html_no_search_engines),
                noDefaultSearchEngine = appContext.getString(R.string.home_page_html_no_default_search_engine),
            ),
        )
    }

    companion object {
        private const val ASSET_PATH = "home/index.html"
    }
}
