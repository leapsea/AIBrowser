package com.leapsea.aibrowser.ui.browser

import androidx.swiperefreshlayout.widget.SwipeRefreshLayout

/**
 * 浏览页下拉刷新容器的投影与生命周期。
 *
 * 容器自身从不拦截触摸：子 View 是否“还能向上滚动”只在网页回报顶部下拉期间返回 false，
 * 位移全部经 [BackgroundPlayableWebView] 的嵌套滚动转交，网页内部滚动、地图与轮播不受影响。
 * 刷新指示器在当前页面加载结束（进度先低于 100 再回到 100）时收起，并设置兜底超时，
 * 避免没有任何进度回调时指示器常驻。
 *
 * @param refreshLayout 包裹 Tab 宿主容器的刷新容器。
 * @param activeWebView 返回当前 Tab 的 WebView；尚未装配时为 null。
 * @param reloadActivePage 刷新当前页面；返回 false 表示当前页不可刷新，指示器立即收起。
 */
internal class PullToRefreshController(
    private val refreshLayout: SwipeRefreshLayout,
    private val activeWebView: () -> BackgroundPlayableWebView?,
    private val reloadActivePage: () -> Boolean,
    indicatorColor: Int,
    indicatorBackgroundColor: Int,
) {
    // 刷新开始后是否观察到未完成的进度；用于区分旧页面残留的 100 与本次刷新完成的 100。
    private var loadingObserved = false
    private val finishFallback = Runnable { finishRefreshing() }

    init {
        refreshLayout.setColorSchemeColors(indicatorColor)
        refreshLayout.setProgressBackgroundColorSchemeColor(indicatorBackgroundColor)
        refreshLayout.setOnChildScrollUpCallback { _, _ -> activeWebView()?.isTopPullInProgress != true }
        refreshLayout.setOnRefreshListener(::onRefreshRequested)
    }

    /** 内置首页属于应用界面、本身没有刷新入口，不提供下拉刷新；离开首页立即恢复。 */
    fun setEnabledForPage(enabled: Boolean) {
        if (!enabled) finishRefreshing()
        refreshLayout.isEnabled = enabled
    }

    /** 当前 Tab 的加载进度；刷新完成后收起指示器，进度条继续承担加载反馈。 */
    fun onActivePageProgress(progress: Int) {
        if (!refreshLayout.isRefreshing) return
        if (progress < COMPLETE_PROGRESS) {
            loadingObserved = true
        } else if (loadingObserved) {
            finishRefreshing()
        }
    }

    /** 切换 Tab 或 Activity 销毁时收起指示器，刷新状态不跨页面保留。 */
    fun finishRefreshing() {
        refreshLayout.removeCallbacks(finishFallback)
        loadingObserved = false
        refreshLayout.isRefreshing = false
    }

    private fun onRefreshRequested() {
        loadingObserved = false
        if (!reloadActivePage()) {
            finishRefreshing()
            return
        }
        refreshLayout.removeCallbacks(finishFallback)
        refreshLayout.postDelayed(finishFallback, MAX_REFRESH_INDICATOR_MS)
    }

    private companion object {
        const val COMPLETE_PROGRESS = 100
        // 慢页面的后续进度由顶部进度条展示，指示器最多停留 10 秒。
        const val MAX_REFRESH_INDICATOR_MS = 10_000L
    }
}
