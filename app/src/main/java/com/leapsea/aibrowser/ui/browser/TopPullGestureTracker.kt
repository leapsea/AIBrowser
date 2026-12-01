package com.leapsea.aibrowser.ui.browser

/**
 * 网页下拉刷新的手势判定，纯状态机，不依赖 View。
 *
 * 判定原则是“只消费网页没有消费的下拉”：Chromium 只在页面与内部滚动区域都无法再向上滚动、
 * 且脚本没有阻止默认手势时，才把剩余位移作为根视口 overscroll 回报给 WebView。因此地图、
 * 横向轮播、页面内可滚动区域吃掉的手势不会进入下拉刷新。在此基础上再加两条限制：
 * - 手指按下时网页必须已在顶部，且本次手势中网页没有发生过向下滚动；
 * - 只认手指按住期间的顶部 overscroll，抬手后的惯性回弹不触发。
 *
 * 一旦进入下拉，后续手指位移全部由宿主转交刷新容器，网页收到取消事件，不会出现页面与指示器同时移动。
 */
class TopPullGestureTracker {
    /** 本次手势是否已进入下拉刷新阶段。 */
    var isPulling: Boolean = false
        private set

    // 手指按下时网页在顶部，且之后未发生过网页自身滚动，才具备进入下拉的资格。
    private var armed = false
    private var fingerDown = false
    private var lastY = 0f

    /** 手指按下；[atTop] 为网页根滚动位置是否为 0。 */
    fun onDown(y: Float, atTop: Boolean) {
        fingerDown = true
        isPulling = false
        armed = atTop
        lastY = y
    }

    /**
     * 网页根滚动位置变化。手势中网页一旦向下滚动过，本次手势不再触发下拉，
     * 与先上滑再拉回顶部的连续手势区分开。
     */
    fun onContentScrolled(scrollY: Int) {
        if (fingerDown && !isPulling && scrollY > 0) armed = false
    }

    /**
     * WebView 回报的未消费位移。
     *
     * @param deltaY 未消费的纵向位移，负数表示向下拉。
     * @param scrollY 回报时的根滚动位置。
     * @return 是否应进入下拉阶段；返回 true 后宿主需取消网页手势并开始转交位移。
     */
    fun shouldStartPull(deltaY: Int, scrollY: Int): Boolean =
        fingerDown && armed && !isPulling && deltaY < 0 && scrollY <= 0

    /** 宿主确认刷新容器已接受本次下拉。 */
    fun onPullStarted() {
        isPulling = true
    }

    /**
     * 手指移动。
     *
     * @return 下拉阶段内相对上一次事件的纵向位移（向下为负，与滚动方向一致）；未进入下拉时为 0。
     */
    fun onMove(y: Float): Float {
        val delta = lastY - y
        lastY = y
        return if (isPulling) delta else 0f
    }

    /**
     * 手指抬起或手势被取消。
     *
     * @return 本次手势是否处于下拉阶段，宿主据此结束刷新容器的嵌套滚动。
     */
    fun onUpOrCancel(): Boolean {
        val wasPulling = isPulling
        fingerDown = false
        armed = false
        isPulling = false
        return wasPulling
    }
}
