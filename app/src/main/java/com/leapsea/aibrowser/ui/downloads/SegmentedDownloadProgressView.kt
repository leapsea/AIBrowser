package com.leapsea.aibrowser.ui.downloads

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import com.leapsea.aibrowser.R

class SegmentedDownloadProgressView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {
    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.divider) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private var values: FloatArray = floatArrayOf(0f)

    init {
        val colors = context.theme.obtainStyledAttributes(intArrayOf(com.leapsea.aibrowser.R.attr.appPrimaryColor))
        fill.color = colors.getColor(0, context.getColor(R.color.palette_indigo_primary))
        colors.recycle()
        minimumHeight = dp(7)
    }

    fun bind(downloaded: Long, total: Long, segments: LongArray, activeConnections: Int) {
        val count = when {
            segments.isNotEmpty() -> segments.size
            activeConnections > 1 -> activeConnections
            else -> 1
        }.coerceIn(1, 16)
        val overall = if (total > 0L) (downloaded.toFloat() / total).coerceIn(0f, 1f) else 0f
        values = if (segments.isNotEmpty() && total > 0L) {
            val source = segments.size
            val partSize = (total + source - 1L) / source
            FloatArray(count) { visual ->
                val start = visual * source / count
                val end = (visual + 1) * source / count
                var done = 0L
                var expected = 0L
                for (index in start until end) {
                    val segmentStart = index * partSize
                    val segmentExpected = (total - segmentStart).coerceIn(0L, partSize)
                    done += segments[index].coerceIn(0L, segmentExpected)
                    expected += segmentExpected
                }
                if (expected > 0L) done.toFloat() / expected else 0f
            }
        } else FloatArray(count) { overall }
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val gap = if (values.size > 1) dp(3).toFloat().coerceAtMost(width / (values.size * 3f)) else 0f
        val block = ((width - gap * (values.size - 1)) / values.size).coerceAtLeast(0f)
        val radius = height / 2f
        values.forEachIndexed { index, value ->
            val left = index * (block + gap)
            canvas.drawRoundRect(left, 0f, left + block, height.toFloat(), radius, radius, track)
            canvas.drawRoundRect(left, 0f, left + block * value.coerceIn(0f, 1f), height.toFloat(), radius, radius, fill)
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
