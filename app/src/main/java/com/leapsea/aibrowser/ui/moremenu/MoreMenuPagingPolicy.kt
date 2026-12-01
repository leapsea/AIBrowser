package com.leapsea.aibrowser.ui.moremenu

import kotlin.math.abs
import kotlin.math.roundToInt

/** 将手势方向与页面位移分离出 View，使左右滑动边界可在 JVM 中直接回归。 */
internal object MoreMenuPagingPolicy {
    fun targetPage(
        gestureStartPage: Int,
        dragDistancePx: Float,
        minimumSwipeDistancePx: Float,
        scrollX: Int,
        pageWidth: Int,
        pageCount: Int,
    ): Int {
        if (pageCount <= 0) return 0
        val candidate = when {
            abs(dragDistancePx) < minimumSwipeDistancePx -> nearestPage(scrollX, pageWidth, pageCount)
            // 手指向左移时内容向左滚动，因此进入后一页。
            dragDistancePx < 0f -> gestureStartPage + 1
            else -> gestureStartPage - 1
        }
        return candidate.coerceIn(0, pageCount - 1)
    }

    fun nearestPage(scrollX: Int, pageWidth: Int, pageCount: Int): Int {
        if (pageCount <= 0) return 0
        if (pageWidth <= 0) return 0
        return (scrollX.toFloat() / pageWidth).roundToInt().coerceIn(0, pageCount - 1)
    }
}
