package com.leapsea.aibrowser.ui.browser

/** 纯几何规则：浮球底边始终位于弹出工具栏顶边之上指定距离。 */
object FloatingBallPlacementPolicy {
    fun topAbovePanel(
        panelTop: Float,
        ballHeight: Int,
        gap: Int,
        containerHeight: Int,
    ): Float = (panelTop - gap - ballHeight)
        .coerceIn(0f, (containerHeight - ballHeight).coerceAtLeast(0).toFloat())
}
