package com.leapsea.aibrowser.ui.moremenu

import org.junit.Assert.assertEquals
import org.junit.Test

class MoreMenuPagingPolicyTest {
    @Test
    fun `directional swipe always advances to adjacent page after threshold`() {
        // 即使滚动量还没跨过半页，达到方向阈值也应完成用户的切页目标。
        assertEquals(1, target(startPage = 0, dragDistance = -32f, scrollX = 20))
        assertEquals(0, target(startPage = 1, dragDistance = 32f, scrollX = 80))
    }

    @Test
    fun `short drag snaps to nearest page instead of forcing direction`() {
        // 不足阈值时以实际滚动中点判定，保留跟手拖动而不会直接替换内容。
        assertEquals(0, target(startPage = 0, dragDistance = -8f, scrollX = 49))
        assertEquals(1, target(startPage = 0, dragDistance = -8f, scrollX = 51))
    }

    @Test
    fun `swipe is clamped at first and last page`() {
        assertEquals(0, target(startPage = 0, dragDistance = 32f, scrollX = 0))
        assertEquals(1, target(startPage = 1, dragDistance = -32f, scrollX = 100))
    }

    @Test
    fun `page calculations support one or more generated pages`() {
        // 单页容器即使收到滑动也只能停留在第一页。
        assertEquals(0, target(startPage = 0, dragDistance = -32f, scrollX = 0, pageCount = 1))
        // 三页用例防止计算逻辑被退化成二元页码。
        assertEquals(2, target(startPage = 1, dragDistance = -32f, scrollX = 100, pageCount = 3))
        assertEquals(2, MoreMenuPagingPolicy.nearestPage(scrollX = 230, pageWidth = 100, pageCount = 3))
    }

    private fun target(
        startPage: Int,
        dragDistance: Float,
        scrollX: Int,
        pageCount: Int = 2,
    ): Int =
        MoreMenuPagingPolicy.targetPage(
            gestureStartPage = startPage,
            dragDistancePx = dragDistance,
            minimumSwipeDistancePx = 24f,
            scrollX = scrollX,
            pageWidth = 100,
            pageCount = pageCount,
        )
}
