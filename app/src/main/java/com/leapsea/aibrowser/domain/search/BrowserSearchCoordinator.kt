package com.leapsea.aibrowser.domain.search

import com.leapsea.aibrowser.domain.navigation.AddressBarActionPolicy

/**
 * 组合搜索仓储、地址栏规则与当前搜索页的短生命周期上下文。
 *
 * 真实 URL 仍是 Tab 持久化的唯一导航事实；query 只用于当前可见页的 Chrome 投影。
 * 该协调器不持有 Activity、WebView 或 Context，因此可在领域测试中验证导航语义。
 */
class BrowserSearchCoordinator(
    private val searchEngineRepository: SearchEngineRepository,
    private val selectionRepository: SearchEngineSelectionRepository,
) {
    private var activePageContext: SearchPageContext? = null

    /** 地址栏动作始终使用协调器内当前页的 query，避免 UI 复制状态。 */
    fun addressBarAction(
        input: String,
        currentUrl: String?,
        currentPageInternal: Boolean,
    ): AddressBarActionPolicy.Action = AddressBarActionPolicy.action(
        input = input,
        currentUrl = currentUrl,
        searchQuery = activePageContext?.query,
        currentPageInternal = currentPageInternal,
    )

    /**
     * 仅在真实 URL 能被当前引擎列表解析时建立搜索页投影。
     * 仓储故障与普通非搜索页均降级为 null，同时撤销旧上下文。
     */
    fun resolvePage(url: String?, currentPageInternal: Boolean): BrowserSearchPageState? {
        if (url.isNullOrBlank() || currentPageInternal) return clearAndReturnNull()
        val engines = runCatching(searchEngineRepository::list).getOrElse {
            return clearAndReturnNull()
        }
        val context = SearchPageResolver.resolve(url, engines) ?: return clearAndReturnNull()
        activePageContext = context
        return BrowserSearchPageState(engines, context)
    }

    /** 地址栏搜索优先复用当前搜索页引擎，普通页才读取应用默认项。 */
    fun targetForCurrentSearch(query: String): String? {
        val engine = activePageContext?.engine ?: selectedDefaultEngine() ?: return null
        return SearchPageResolver.buildUrl(engine, query)
    }

    /** 选中文本新建 Tab 时不继承另一个 Tab 的临时搜索上下文。 */
    fun targetForDefaultSearch(query: String): String? = selectedDefaultEngine()?.let { engine ->
        SearchPageResolver.buildUrl(engine, query)
    }

    /**
     * 候选引擎切换只返回经编码的目标 URL，真实页面回调会再次确认投影。
     * 绝对 HTTP(S) 草稿属于地址导航，不能被候选条劫持为 query。
     */
    fun targetForEngineSwitch(input: String, committedQuery: String, engine: SearchEngine): String? {
        val query = SearchCandidateSwitchPolicy.queryForSwitch(input, committedQuery) ?: return null
        return SearchPageResolver.buildUrl(engine, query)
    }

    /** 内部首页显示空地址，搜索页显示 query，其余页面显示真实 URL。 */
    fun visibleAddress(url: String, currentPageInternal: Boolean): String = when {
        currentPageInternal -> ""
        else -> activePageContext?.query ?: url
    }

    /** 当前 Tab 不再呈现搜索页时，必须同步清除短生命周期上下文。 */
    fun clear() {
        activePageContext = null
    }

    private fun selectedDefaultEngine(): SearchEngine? = runCatching {
        SearchEngineSelectionPolicy.selected(
            searchEngineRepository.list(),
            selectionRepository.loadSelectedId(),
        )
    }.getOrNull()

    private fun clearAndReturnNull(): BrowserSearchPageState? {
        clear()
        return null
    }
}

/** 视图渲染只消费该快照，不再直接读取搜索仓储。 */
data class BrowserSearchPageState(
    val engines: List<SearchEngine>,
    val context: SearchPageContext,
)
