package com.leapsea.aibrowser.ui.scan

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.view.View
import android.util.AttributeSet
import kotlin.math.min

/**
 * 取景框按可用窗口计算大小，横竖屏与分屏时都保持可见。
 * 它只绘制遮罩和角标，扫描范围仍是完整相机帧，避免对靠近边缘的码漏识别。
 */
class ScanGuideOverlay(context: Context, attrs: AttributeSet?) : View(context, attrs) {
    private val shade = Paint().apply { color = 0x66000000 }
    private val corners = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.WHITE
        style = Paint.Style.STROKE
        strokeWidth = 3f * resources.displayMetrics.density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val cornerPath = Path()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = min(width, height) * 0.66f
        val left = (width - side) / 2f
        // 底部操作区占据一部分预览，中心略上移以免遮住码图。
        val top = ((height - side) / 2f - height * 0.05f).coerceAtLeast(0f)
        val right = left + side
        val bottom = top + side
        // 分块绘制遮罩，中心保持透明，不依赖离屏图层或大尺寸位图。
        canvas.drawRect(0f, 0f, width.toFloat(), top, shade)
        canvas.drawRect(0f, bottom, width.toFloat(), height.toFloat(), shade)
        canvas.drawRect(0f, top, left, bottom, shade)
        canvas.drawRect(right, top, width.toFloat(), bottom, shade)

        val arm = side * 0.14f
        // 四组折线共用一条 Path，窗口缩放时同步保持角标比例。
        cornerPath.reset()
        cornerPath.apply {
            moveTo(left, top + arm); lineTo(left, top); lineTo(left + arm, top)
            moveTo(right - arm, top); lineTo(right, top); lineTo(right, top + arm)
            moveTo(left, bottom - arm); lineTo(left, bottom); lineTo(left + arm, bottom)
            moveTo(right - arm, bottom); lineTo(right, bottom); lineTo(right, bottom - arm)
        }
        canvas.drawPath(cornerPath, corners)
    }
}
