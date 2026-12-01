package com.leapsea.aibrowser.ui

import com.leapsea.aibrowser.ui.browser.TopPullGestureTracker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定网页下拉刷新的进入条件：只消费网页已在顶部且未被页面消费的手指下拉。 */
class TopPullGestureTrackerTest {
    private val tracker = TopPullGestureTracker()

    @Test
    /** 网页在顶部且手指按住时，未消费的下拉进入刷新。 */
    fun `downward overscroll at top during touch starts pull`() {
        tracker.onDown(y = 100f, atTop = true)

        assertTrue(tracker.shouldStartPull(deltaY = -12, scrollY = 0))
    }

    @Test
    /** 按下时网页不在顶部，本次手势只用于滚动网页。 */
    fun `gesture that began below top never pulls`() {
        tracker.onDown(y = 100f, atTop = false)

        assertFalse(tracker.shouldStartPull(deltaY = -12, scrollY = 0))
    }

    @Test
    /** 手势中网页自身滚动过即失去资格。 */
    fun `page scrolled during gesture disarms pull`() {
        // 先上滑使网页离开顶部、再拉回顶部的连续手势不是下拉刷新。
        tracker.onDown(y = 100f, atTop = true)
        tracker.onContentScrolled(scrollY = 40)
        tracker.onContentScrolled(scrollY = 0)

        assertFalse(tracker.shouldStartPull(deltaY = -12, scrollY = 0))
    }

    @Test
    /** 只认顶部、向下、手指按住期间的 overscroll。 */
    fun `upward or bottom overscroll and fling after release are ignored`() {
        tracker.onDown(y = 100f, atTop = true)
        assertFalse(tracker.shouldStartPull(deltaY = 12, scrollY = 0))
        assertFalse(tracker.shouldStartPull(deltaY = -12, scrollY = 30))

        tracker.onUpOrCancel()
        // 抬手后的惯性 overscroll 异步到达，也不能触发。
        assertFalse(tracker.shouldStartPull(deltaY = -12, scrollY = 0))
    }

    @Test
    /** 进入下拉后位移转交刷新容器，抬手结束嵌套滚动。 */
    fun `moves report deltas only while pulling and release ends pull`() {
        tracker.onDown(y = 100f, atTop = true)
        assertEquals(0f, tracker.onMove(110f), 0f)

        tracker.onPullStarted()
        assertTrue(tracker.isPulling)
        // 向下拉为负数，回推为正数，与滚动方向约定一致。
        assertEquals(-20f, tracker.onMove(130f), 0f)
        assertEquals(5f, tracker.onMove(125f), 0f)
        assertFalse(tracker.shouldStartPull(deltaY = -12, scrollY = 0))

        assertTrue(tracker.onUpOrCancel())
        assertFalse(tracker.isPulling)
        assertFalse(tracker.onUpOrCancel())
    }
}
