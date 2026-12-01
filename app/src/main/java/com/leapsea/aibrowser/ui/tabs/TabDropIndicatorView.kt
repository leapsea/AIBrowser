package com.leapsea.aibrowser.ui.tabs

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.View
import androidx.annotation.ColorInt
import kotlin.math.roundToInt

/**
 * Tab 排序的行间落点。静止时只保留极窄命中边界，激活后同时展开间距和主题色横线。
 * 动画仅改变自身测量高度，不缩放相邻 item，避免文字和图标在拖动期间变形。
 */
class TabDropIndicatorView(
    context: Context,
    @ColorInt indicatorColor: Int,
) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = indicatorColor }
    private var expansion = 0f
    private var animator: ValueAnimator? = null

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** 同一进度同时驱动高度和线条透明度，保证两种反馈不会错位。 */
    fun setDropPositionActive(active: Boolean, animate: Boolean = true) {
        val target = if (active) 1f else 0f
        if (expansion == target) return
        animator?.cancel()
        if (!animate) {
            expansion = target
            requestLayout()
            invalidate()
            return
        }
        animator = ValueAnimator.ofFloat(expansion, target).apply {
            duration = ANIMATION_DURATION_MS
            addUpdateListener { value ->
                expansion = value.animatedValue as Float
                requestLayout()
                invalidate()
            }
            start()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        // 父容器只重新测量当前分组，其他分组和 item 本身的高度保持稳定。
        val desiredHeight = lerp(dp(IDLE_HEIGHT_DP), dp(ACTIVE_HEIGHT_DP), expansion)
        setMeasuredDimension(
            resolveSize(suggestedMinimumWidth, widthMeasureSpec),
            resolveSize(desiredHeight, heightMeasureSpec),
        )
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (expansion <= 0f || width <= 0) return
        // 横向内缩避免指示线触碰卡片圆角，同时在窄窗口下按宽度自动收敛。
        paint.alpha = (MAX_ALPHA * expansion).roundToInt()
        val inset = dp(HORIZONTAL_INSET_DP).toFloat().coerceAtMost(width / 3f)
        val halfThickness = dp(LINE_HALF_THICKNESS_DP).toFloat()
        val centerY = height / 2f
        canvas.drawRoundRect(
            inset,
            centerY - halfThickness,
            width - inset,
            centerY + halfThickness,
            halfThickness,
            halfThickness,
            paint,
        )
    }

    override fun onDetachedFromWindow() {
        // Tab 列表重绘会替换整组 View，离屏时必须终止仍在运行的高度动画。
        animator?.cancel()
        animator = null
        super.onDetachedFromWindow()
    }

    private fun dp(value: Int): Int = (value * density).roundToInt()

    private fun lerp(start: Int, end: Int, fraction: Float): Int =
        (start + (end - start) * fraction).roundToInt()

    private companion object {
        const val IDLE_HEIGHT_DP = 2
        const val ACTIVE_HEIGHT_DP = 12
        const val HORIZONTAL_INSET_DP = 12
        const val LINE_HALF_THICKNESS_DP = 1
        const val ANIMATION_DURATION_MS = 120L
        const val MAX_ALPHA = 255
    }
}
