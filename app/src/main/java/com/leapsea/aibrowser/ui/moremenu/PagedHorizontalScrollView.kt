package com.leapsea.aibrowser.ui.moremenu

import android.content.Context
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.widget.HorizontalScrollView
import android.widget.LinearLayout

/**
 * 多页工具网格必须完整停靠，不能让用户停留在半页导致两组操作同时可见。
 * 页面宽度每次随 viewport 重设，横屏和分屏时仍恰好一页一屏。
 */
class PagedHorizontalScrollView @JvmOverloads constructor(
    context: Context, attrs: AttributeSet? = null,
) : HorizontalScrollView(context, attrs) {
    private val minimumSwipeDistancePx = maxOf(
        ViewConfiguration.get(context).scaledTouchSlop * 2f,
        24f * resources.displayMetrics.density,
    )
    private var gestureStartX = 0f
    private var gestureStartPage = 0
    private var currentPage = 0

    /**
     * 页宽必须在测量阶段建立，而不是等 onSizeChanged 后再修补；否则首帧的
     * HorizontalScrollView 可滚动范围仍可能是单页，点击 smoothScrollTo 也不会位移。
     */
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
        val pageWidth = viewportWidth()
        val container = getChildAt(0) as? LinearLayout ?: return
        if (pageWidth <= 0) return
        var pageSizeChanged = false
        repeat(container.childCount) { index ->
            val page = container.getChildAt(index)
            val params = page.layoutParams
            if (params.width != pageWidth || params.height != LinearLayout.LayoutParams.MATCH_PARENT) {
                params.width = pageWidth
                params.height = LinearLayout.LayoutParams.MATCH_PARENT
                page.layoutParams = params
                pageSizeChanged = true
            }
        }
        // 子页宽度改变后立即重测，让内容宽度在本帧就稳定为 pageCount * viewport。
        if (pageSizeChanged) super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        // 旋转或分屏改宽时保持当前页，不保留旧宽度下的像素偏移。
        post { moveToPage(currentPage, animated = false) }
    }

    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) rememberGestureStart(event.x)
        return super.onInterceptTouchEvent(event)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) rememberGestureStart(event.x)
        val handled = super.onTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_UP -> settleGesture(event.x)
            // 系统手势抢占时也吸附到最近页，不留下两页同时可见的中间状态。
            MotionEvent.ACTION_CANCEL -> moveToPage(nearestPage(), animated = true)
        }
        return handled
    }

    /** 指示器点击和手势松开的唯一切页入口。 */
    fun moveToPage(page: Int, animated: Boolean = true) {
        val count = pageCount()
        if (count == 0) return
        currentPage = page.coerceIn(0, count - 1)
        val pageWidth = viewportWidth()
        if (pageWidth <= 0 || !isLaidOut) {
            post { moveToPage(currentPage, animated) }
            return
        }
        val targetX = currentPage * pageWidth
        if (animated) smoothScrollTo(targetX, 0) else scrollTo(targetX, 0)
    }

    private fun rememberGestureStart(x: Float) {
        gestureStartX = x
        gestureStartPage = nearestPage()
    }

    private fun settleGesture(endX: Float) {
        val dragDistance = endX - gestureStartX
        val targetPage = MoreMenuPagingPolicy.targetPage(
            gestureStartPage = gestureStartPage,
            dragDistancePx = dragDistance,
            minimumSwipeDistancePx = minimumSwipeDistancePx,
            scrollX = scrollX,
            pageWidth = viewportWidth(),
            pageCount = pageCount(),
        )
        moveToPage(targetPage, animated = true)
    }

    private fun nearestPage(): Int {
        val count = pageCount()
        if (count <= 0 || viewportWidth() <= 0) return currentPage
        return MoreMenuPagingPolicy.nearestPage(scrollX, viewportWidth(), count)
    }

    private fun pageCount(): Int = (getChildAt(0) as? LinearLayout)?.childCount ?: 0

    private fun viewportWidth(): Int = (measuredWidth - paddingLeft - paddingRight).coerceAtLeast(0)
}
