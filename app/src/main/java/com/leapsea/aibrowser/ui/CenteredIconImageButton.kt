package com.leapsea.aibrowser.ui

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.util.AttributeSet
import android.view.animation.LinearInterpolator
import android.widget.ImageButton

/**
 * 仅旋转 ImageButton 的图标绘制层，按压背景与触摸区域保持静止。
 *
 * 旋转中心由 drawable bounds、缩放矩阵和实际 padding 共同计算；即使为对齐相邻图标
 * 使用非对称触控留白，刷新圆环仍会围绕自身光学中心旋转。
 */
@SuppressLint("AppCompatCustomView")
class CenteredIconImageButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.imageButtonStyle,
) : ImageButton(context, attrs, defStyleAttr) {
    private var iconRotationDegrees = 0f
    private var iconRotationAnimator: ValueAnimator? = null
    private val iconRotationPivot = FloatArray(2)

    /** 每次调用都从标准朝向顺时针旋转一圈，不累积上一次点击的角度。 */
    fun rotateIconClockwiseOnce() {
        resetIconRotation()
        val animator = ValueAnimator.ofFloat(0f, FULL_ROTATION_DEGREES).apply {
            duration = ROTATION_DURATION_MS
            interpolator = LinearInterpolator()
            addUpdateListener { valueAnimator ->
                iconRotationDegrees = valueAnimator.animatedValue as Float
                invalidate()
            }
            addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) {
                    // 只有当前动画能复位图标，旧动画的取消回调不覆盖新一轮。
                    if (iconRotationAnimator === animation) {
                        iconRotationAnimator = null
                        iconRotationDegrees = 0f
                        invalidate()
                    }
                }
            })
        }
        iconRotationAnimator = animator
        animator.start()
    }

    /**
     * 等待新页面期间持续顺时针旋转，表示正在加载；已在持续旋转时保持当前角度不重新开始。
     * 系统关闭动画时只显示静止图标。
     */
    fun startContinuousIconRotation() {
        if (iconRotationAnimator?.repeatCount == ValueAnimator.INFINITE) return
        resetIconRotation()
        if (!ValueAnimator.areAnimatorsEnabled()) return
        val animator = ValueAnimator.ofFloat(0f, FULL_ROTATION_DEGREES).apply {
            duration = CONTINUOUS_ROTATION_DURATION_MS
            interpolator = LinearInterpolator()
            repeatCount = ValueAnimator.INFINITE
            addUpdateListener { valueAnimator ->
                iconRotationDegrees = valueAnimator.animatedValue as Float
                invalidate()
            }
        }
        iconRotationAnimator = animator
        animator.start()
    }

    /** 结束加载态的持续旋转；单次点击旋转不受影响，可继续播放完。 */
    fun stopContinuousIconRotation() {
        if (iconRotationAnimator?.repeatCount == ValueAnimator.INFINITE) resetIconRotation()
    }

    /** 地址栏切换为搜索或前往图标时，立即停止旧的刷新动画。 */
    fun resetIconRotation() {
        val animator = iconRotationAnimator
        iconRotationAnimator = null
        animator?.cancel()
        if (iconRotationDegrees == 0f) return
        iconRotationDegrees = 0f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val checkpoint = canvas.save()
        try {
            updateReloadRingPivot()
            // View.draw 已绘制背景；此处只围绕刷新图标的圆环中心旋转 drawable。
            canvas.rotate(iconRotationDegrees, iconRotationPivot[0], iconRotationPivot[1])
            super.onDraw(canvas)
        } finally {
            canvas.restoreToCount(checkpoint)
        }
    }

    /**
     * 矢量圆环中心先在 drawable bounds 中取点，再经过 ImageView 的缩放矩阵和 padding
     * 映射到 View 坐标；按钮尺寸或系统密度变化时仍使用同一个视觉圆心。
     */
    private fun updateReloadRingPivot() {
        val icon = drawable
        val bounds = icon?.bounds
        if (icon == null || bounds == null || bounds.isEmpty) {
            iconRotationPivot[0] = width / 2f
            iconRotationPivot[1] = height / 2f
            return
        }
        iconRotationPivot[0] = bounds.left + bounds.width() * RELOAD_RING_CENTER_X_FRACTION
        iconRotationPivot[1] = bounds.top + bounds.height() * RELOAD_RING_CENTER_Y_FRACTION
        imageMatrix.mapPoints(iconRotationPivot)
        iconRotationPivot[0] += paddingLeft
        iconRotationPivot[1] += paddingTop
    }

    override fun onDetachedFromWindow() {
        // 离开窗口时不保留 Animator 对 View 的引用。
        resetIconRotation()
        super.onDetachedFromWindow()
    }

    private companion object {
        // ic_reload 的圆环中心经 90° 旋转和 0.692 缩放后落在 viewport 的 x=467.7、y=512。
        const val RELOAD_RING_CENTER_X_FRACTION = 0.45675f
        const val RELOAD_RING_CENTER_Y_FRACTION = 0.5f
        const val FULL_ROTATION_DEGREES = 360f
        const val ROTATION_DURATION_MS = 420L
        // 加载态转速放慢到每圈约 0.9 秒，持续旋转时不显得急躁。
        const val CONTINUOUS_ROTATION_DURATION_MS = 900L
    }
}
