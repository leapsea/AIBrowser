package com.leapsea.aibrowser.ui.browser

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import androidx.core.view.NestedScrollingChildHelper
import androidx.core.view.ViewCompat

/**
 * 浏览页使用的 WebView。
 *
 * Chromium 在窗口变为不可见时会自动暂停带画面的视频（只保留纯音频）。以下场景需要视频继续：
 * 熄屏 / 后台播放会话，以及视频已移到独立小窗、浏览器窗口本身却不可见。
 * 只要有持有者调用 [holdPlaying]，窗口隐藏仍按可见通知 Chromium，页面也不会收到 visibilitychange
 * 而自行暂停；最后一个持有者释放后立即补发真实可见性，其余时间行为与普通 WebView 一致。
 *
 * 下拉刷新：Chromium WebView 不实现嵌套滚动，本类在网页回报顶部 overscroll 时以嵌套滚动子 View
 * 的身份把手指位移转交给祖先中的 SwipeRefreshLayout。判定规则见 [TopPullGestureTracker]；
 * 祖先不接受（例如内置首页禁用了刷新容器）时网页手势完全不受影响。
 */
internal class BackgroundPlayableWebView(context: Context) : WebView(context) {
    private var actualWindowVisibility = View.VISIBLE
    private val holders = mutableSetOf<Any>()
    private val pullGesture = TopPullGestureTracker()
    private val nestedScrolling = NestedScrollingChildHelper(this).apply { isNestedScrollingEnabled = true }
    private val nestedConsumed = IntArray(2)

    fun holdPlaying(holder: Any, hold: Boolean) {
        val before = holders.isNotEmpty()
        if (hold) holders += holder else holders -= holder
        // 后台期间最后一个持有者释放时，把一直被压住的隐藏状态交还 Chromium，恢复正常的后台节流。
        if (before && holders.isEmpty() && actualWindowVisibility != View.VISIBLE) {
            super.onWindowVisibilityChanged(actualWindowVisibility)
        }
    }

    override fun onWindowVisibilityChanged(visibility: Int) {
        actualWindowVisibility = visibility
        super.onWindowVisibilityChanged(if (holders.isNotEmpty()) View.VISIBLE else visibility)
    }

    /** 下拉阶段内为 true；刷新容器据此判断子 View 是否“不能再向上滚动”。 */
    val isTopPullInProgress: Boolean get() = pullGesture.isPulling

    @SuppressLint("ClickableViewAccessibility")
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> pullGesture.onDown(event.y, atTop = scrollY == 0)
            MotionEvent.ACTION_MOVE -> {
                val delta = pullGesture.onMove(event.y)
                if (pullGesture.isPulling) {
                    dispatchPullDelta(delta)
                    return true
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (pullGesture.onUpOrCancel()) {
                    // 刷新容器在停止嵌套滚动时按已拉动距离决定是否触发刷新。
                    nestedScrolling.stopNestedScroll(ViewCompat.TYPE_TOUCH)
                    return true
                }
            }
            // 下拉阶段内的多指事件不再交给网页，避免取消后的手势被第二根手指重新激活。
            else -> if (pullGesture.isPulling) return true
        }
        return super.dispatchTouchEvent(event)
    }

    /**
     * Chromium 只为页面未消费的位移调用该方法，回调可能晚于对应的触摸事件异步到达，
     * 因此用手势状态而不是 isTouchEvent 判断手指是否仍按住。
     */
    override fun overScrollBy(
        deltaX: Int,
        deltaY: Int,
        scrollX: Int,
        scrollY: Int,
        scrollRangeX: Int,
        scrollRangeY: Int,
        maxOverScrollX: Int,
        maxOverScrollY: Int,
        isTouchEvent: Boolean,
    ): Boolean {
        if (pullGesture.shouldStartPull(deltaY, scrollY) && startPull()) {
            dispatchPullDelta(deltaY.toFloat())
        }
        return super.overScrollBy(
            deltaX, deltaY, scrollX, scrollY, scrollRangeX, scrollRangeY,
            maxOverScrollX, maxOverScrollY, isTouchEvent,
        )
    }

    override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
        super.onScrollChanged(left, top, oldLeft, oldTop)
        pullGesture.onContentScrolled(top)
    }

    /**
     * 请求祖先接受纵向嵌套滚动；接受后向网页发送取消事件，结束其当前手势（不会触发点击或长按）。
     *
     * @return 祖先是否接受本次下拉。
     */
    private fun startPull(): Boolean {
        if (!nestedScrolling.startNestedScroll(ViewCompat.SCROLL_AXIS_VERTICAL, ViewCompat.TYPE_TOUCH)) return false
        pullGesture.onPullStarted()
        val now = SystemClock.uptimeMillis()
        val cancel = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            super.dispatchTouchEvent(cancel)
        } finally {
            cancel.recycle()
        }
        return true
    }

    /**
     * 向下拉（负数）交给刷新容器移动指示器；回推（正数）先让刷新容器收回指示器。
     * 位移按阻尼系数缩放，与 SwipeRefreshLayout 直接拖动时的手感一致。
     */
    private fun dispatchPullDelta(delta: Float) {
        val scaled = (delta * PULL_DRAG_RATE).toInt()
        if (scaled < 0) {
            nestedScrolling.dispatchNestedScroll(0, 0, 0, scaled, null, ViewCompat.TYPE_TOUCH)
        } else if (scaled > 0) {
            nestedConsumed.fill(0)
            nestedScrolling.dispatchNestedPreScroll(0, scaled, nestedConsumed, null, ViewCompat.TYPE_TOUCH)
        }
    }

    private companion object {
        // 与 SwipeRefreshLayout 内部拖动阻尼保持一致：手指移动 2px，指示器移动 1px。
        const val PULL_DRAG_RATE = 0.5f
    }
}
