package com.leapsea.aibrowser.domain.tabs

import org.junit.Assert.assertEquals
import org.junit.Test

/** 验证可视行间边界与实际插入索引的方向语义。 */
class TabDropPositionPolicyTest {
    @Test
    fun `moving downward compensates for removed source`() {
        // A 拖到 B/C 之间时，A 移除后该边界由 2 前移到 1。
        assertEquals(1, insertion(sourceIndex = 0, targetBoundaryIndex = 2))
    }

    @Test
    fun `moving upward keeps the visible boundary index`() {
        // C 拖到 A/B 之间时，源项位于边界后方，不会影响边界索引。
        assertEquals(1, insertion(sourceIndex = 2, targetBoundaryIndex = 1))
    }

    @Test
    fun `dropping next to the original position remains stable`() {
        // 源项前后两个相邻边界都应投影回原位置，避免松手后无意义跳动。
        assertEquals(1, insertion(sourceIndex = 1, targetBoundaryIndex = 2))
    }

    @Test
    fun `cross group boundary is not shifted by source removal`() {
        // 源项来自其他容器，目标组的可视边界不受源组移除操作影响。
        assertEquals(
            3,
            TabDropPositionPolicy.insertionIndex(
                sourceGroupId = "source",
                targetGroupId = "target",
                sourceIndex = 0,
                targetBoundaryIndex = 3,
            ),
        )
    }

    private fun insertion(sourceIndex: Int, targetBoundaryIndex: Int): Int =
        TabDropPositionPolicy.insertionIndex(
            sourceGroupId = "group",
            targetGroupId = "group",
            sourceIndex = sourceIndex,
            targetBoundaryIndex = targetBoundaryIndex,
        )
}
