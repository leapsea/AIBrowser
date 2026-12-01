package com.leapsea.aibrowser.ui

import com.leapsea.aibrowser.ui.browser.PendingNavigationTracker
import com.leapsea.aibrowser.ui.browser.PendingNavigationTracker.PendingNavigation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定慢链接空白遮罩的开始与每条撤销路径，任何结束方式都不能让遮罩残留。 */
class PendingNavigationTrackerTest {
    // 记录每次回调：开始等待时 finished 为 null，撤销时为撤销前的快照。
    private val events = mutableListOf<Pair<String, PendingNavigation?>>()
    private val tracker = PendingNavigationTracker { tabId, finished -> events += tabId to finished }

    @Test
    /** 地址栏在等待期间展示目标地址，开始时通知宿主立即重绘遮罩。 */
    fun `link click starts pending state with target url`() {
        tracker.begin(TAB, TARGET, currentUrl = OLD, currentProgress = 100)

        assertEquals(TARGET, tracker[TAB]?.targetUrl)
        assertEquals(listOf(TAB to null), events)
    }

    @Test
    /** 只改片段的链接不进入等待，否则遮罩没有撤销时机。 */
    fun `fragment only link does not start pending state`() {
        // 同文档跳转不会产生新文档，也就没有首次可见回调来撤销遮罩。
        tracker.begin(TAB, "$OLD#section", currentUrl = OLD, currentProgress = 100)

        assertNull(tracker[TAB])
        assertTrue(events.isEmpty())
    }

    @Test
    /** 新文档首次绘制前保留遮罩，撤销快照带上已提交标记。 */
    fun `overlay stays after commit and clears on first visible paint`() {
        tracker.begin(TAB, TARGET, OLD, 100)
        tracker.onPageStarted(TAB)
        // 提交后到首次绘制之间旧页面仍可能显示，遮罩必须保留。
        assertTrue(tracker[TAB]?.committed == true)

        tracker.finish(TAB)

        assertNull(tracker[TAB])
        assertTrue(events.last().second?.committed == true)
    }

    @Test
    /** hash/pushState 只触发 History 回调，必须据此撤销。 */
    fun `history update without commit is a same document navigation`() {
        tracker.begin(TAB, TARGET, OLD, 100)
        tracker.onHistoryUpdated(TAB)

        assertNull(tracker[TAB])
        // 未提交即结束，宿主需要把地址栏恢复为旧页面。
        assertFalse(events.last().second!!.committed)
    }

    @Test
    /** 跨文档导航的 History 回调不能提前撤掉遮罩露出旧页面。 */
    fun `history update after commit keeps overlay until visible`() {
        tracker.begin(TAB, TARGET, OLD, 100)
        tracker.onPageStarted(TAB)
        tracker.onHistoryUpdated(TAB)

        assertEquals(TARGET, tracker[TAB]?.targetUrl)
    }

    @Test
    /** 停止、204 等不产生新文档的结束统一由进度回到 100 兜底。 */
    fun `load stop after observed progress clears overlay`() {
        tracker.begin(TAB, TARGET, OLD, 100)
        // 旧页面残留的 100 不能提前撤销遮罩。
        tracker.onProgressChanged(TAB, 100)
        assertEquals(TARGET, tracker[TAB]?.targetUrl)

        tracker.onProgressChanged(TAB, 10)
        // 停止加载、204 响应等不产生新文档的结束都会把进度报回 100。
        tracker.onProgressChanged(TAB, 100)

        assertNull(tracker[TAB])
    }

    @Test
    /** 旧页面仍在加载时，下一次 100 已属于本次导航。 */
    fun `old page still loading treats next complete progress as end`() {
        tracker.begin(TAB, TARGET, OLD, currentProgress = 60)
        tracker.onProgressChanged(TAB, 100)

        assertNull(tracker[TAB])
    }

    @Test
    /** 多个结束信号可能先后到达（首次可见与加载完成），只通知一次。 */
    fun `finish is idempotent and only notifies once`() {
        tracker.begin(TAB, TARGET, OLD, 100)
        tracker.finish(TAB)
        tracker.finish(TAB)

        assertEquals(2, events.size)
    }

    @Test
    /** 后台 Tab 的结束不影响当前 Tab；关闭的 Tab 不触发重绘。 */
    fun `tabs are independent and closed tabs are dropped silently`() {
        tracker.begin(TAB, TARGET, OLD, 100)
        tracker.begin(OTHER_TAB, TARGET, OLD, 100)
        tracker.finish(OTHER_TAB)
        assertEquals(TARGET, tracker[TAB]?.targetUrl)

        val eventCount = events.size
        tracker.retainTabs(setOf(OTHER_TAB))

        assertNull(tracker[TAB])
        assertEquals(eventCount, events.size)
    }

    // 旧页面是搜索结果页，目标是点开的慢站点，对应真实复现场景。
    private companion object {
        const val TAB = "tab-1"
        const val OTHER_TAB = "tab-2"
        const val OLD = "https://search.example/s?q=kotlin"
        const val TARGET = "https://slow.example/article"
    }
}
