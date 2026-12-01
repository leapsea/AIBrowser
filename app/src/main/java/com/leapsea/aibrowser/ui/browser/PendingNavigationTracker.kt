package com.leapsea.aibrowser.ui.browser

/**
 * 跟踪每个 Tab 中“用户点击链接后、新文档尚未渲染”的等待阶段。
 *
 * Chromium 在新文档提交前会一直绘制旧页面，慢链接（典型为搜索结果页点开的站点）会让用户误以为
 * 点击无效。浏览页据此在等待期间用空白遮罩盖住旧页面；本类只维护状态，不持有 View 或 WebView，
 * 所有入口都在主线程调用，可在 JVM 单测中直接验证每条撤销路径。
 *
 * 结束条件覆盖：新文档首次可见或加载完成、同文档跳转、主框架加载失败、加载停止（进度回到 100）、
 * 用户停止或返回、导航被应用接管（外跳、下载、订阅确认等）以及 Tab/WebView 释放。
 *
 * @param onChanged 某个 Tab 的等待状态出现或撤销时回调；宿主据此重绘当前 Tab。开始等待时
 * finished 为 null，撤销时为撤销前的快照，宿主可据 [PendingNavigation.committed] 判断是否需要把
 * 地址栏恢复为旧页面地址。
 */
class PendingNavigationTracker(
    private val onChanged: (tabId: String, finished: PendingNavigation?) -> Unit,
) {
    /**
     * 单个 Tab 的等待快照。
     *
     * @property targetUrl 用户点击的目标地址，地址栏在等待期间展示该地址。
     * @property committed 新文档已触发 onPageStarted；此后由页面自身回调同步地址栏。
     * @property loadingObserved 开始等待后是否观察到小于 100 的进度，用于识别真正的加载结束。
     */
    data class PendingNavigation(
        val targetUrl: String,
        val committed: Boolean = false,
        val loadingObserved: Boolean = false,
    )

    private val pending = mutableMapOf<String, PendingNavigation>()

    /** 返回该 Tab 的等待快照；未处于等待阶段时为 null。 */
    operator fun get(tabId: String): PendingNavigation? = pending[tabId]

    /**
     * 主框架用户点击产生的新文档导航开始等待。
     *
     * 只改变片段（#）的链接属于同文档跳转，不会产生新文档，因而不进入等待。
     *
     * @param currentUrl WebView 当前已提交的文档地址；可能为 null。
     * @param currentProgress WebView 当前进度；旧页面仍在加载（小于 100）时，下一次 100 即视为本次加载结束。
     */
    fun begin(tabId: String, targetUrl: String, currentUrl: String?, currentProgress: Int) {
        if (isSameDocumentNavigation(currentUrl, targetUrl)) return
        pending[tabId] = PendingNavigation(
            targetUrl = targetUrl,
            loadingObserved = currentProgress in 0 until COMPLETE_PROGRESS,
        )
        onChanged(tabId, null)
    }

    /** 新文档已提交但可能尚未绘制；保留遮罩直到首次可见，仅记录提交事实。 */
    fun onPageStarted(tabId: String) {
        val current = pending[tabId] ?: return
        pending[tabId] = current.copy(committed = true)
    }

    /**
     * History 变化回调。未提交新文档就收到该回调，说明是同文档跳转（hash、pushState），
     * 页面不会再触发首次可见，必须在此撤销。
     */
    fun onHistoryUpdated(tabId: String) {
        val current = pending[tabId] ?: return
        if (!current.committed) finish(tabId)
    }

    /**
     * 进度回调。开始等待后先出现过小于 100 的进度、再回到 100，表示本次加载已结束
     * （完成、被停止或服务端返回 204 等不产生新文档的响应），任何原因都不能让遮罩残留。
     */
    fun onProgressChanged(tabId: String, progress: Int) {
        val current = pending[tabId] ?: return
        if (progress < COMPLETE_PROGRESS) {
            if (!current.loadingObserved) pending[tabId] = current.copy(loadingObserved = true)
            return
        }
        if (current.loadingObserved) finish(tabId)
    }

    /**
     * 结束该 Tab 的等待（首次可见、加载完成、失败、停止、返回、被接管或释放）。
     *
     * 原本不在等待阶段时不回调。
     */
    fun finish(tabId: String) {
        val removed = pending.remove(tabId) ?: return
        onChanged(tabId, removed)
    }

    /** 只保留仍存在的 Tab，关闭后的 Tab 不残留等待状态；不触发重绘。 */
    fun retainTabs(tabIds: Set<String>) {
        pending.keys.retainAll(tabIds)
    }

    /** Activity 销毁时清空全部状态；不触发重绘。 */
    fun clear() {
        pending.clear()
    }

    private fun isSameDocumentNavigation(currentUrl: String?, targetUrl: String): Boolean {
        if (currentUrl == null || !targetUrl.contains(FRAGMENT_SEPARATOR)) return false
        return currentUrl.substringBefore(FRAGMENT_SEPARATOR) == targetUrl.substringBefore(FRAGMENT_SEPARATOR)
    }

    private companion object {
        const val COMPLETE_PROGRESS = 100
        const val FRAGMENT_SEPARATOR = '#'
    }
}
