package com.leapsea.aibrowser.ui.miniwindow

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Spannable
import android.text.SpannableString
import android.text.style.ReplacementSpan
import androidx.annotation.StringRes
import kotlin.math.ceil

/**
 * 为 PiP 中按秒刷新的数字生成固定测量宽度的屏显文本。
 *
 * 倒计时和运行时间共用同一个数字单元格实现；即使设备发生字体回退，
 * Android 布局得到的数字区域宽度仍由 [FixedWidthDigitSpan] 强制固定。
 */
internal object StableNumericTextFactory {
    private const val COUNTDOWN_DIGIT_SLOT_COUNT = 3
    private const val CLOCK_GROUP_MINIMUM_SLOT_COUNT = 2
    private const val PLACEHOLDER = "\uFFFC"
    private val clockDigitGroup = Regex("\\d+")

    fun createCountdown(
        context: Context,
        @StringRes templateResId: Int,
        remainingSeconds: Long,
    ): CharSequence = createTemplatedText(
        context = context,
        templateResId = templateResId,
        visualValue = remainingSeconds.coerceAtLeast(0L).toString(),
    ) { valueStart, value ->
        listOf(
            FixedDigitRange(
                start = valueStart,
                end = valueStart + value.length,
                slotCount = COUNTDOWN_DIGIT_SLOT_COUNT,
            )
        )
    }

    fun createClock(
        context: Context,
        @StringRes templateResId: Int,
        formattedClock: String,
    ): CharSequence = createTemplatedText(
        context = context,
        templateResId = templateResId,
        visualValue = formattedClock,
    ) { valueStart, value ->
        clockDigitGroup.findAll(value).map { match ->
            FixedDigitRange(
                start = valueStart + match.range.first,
                end = valueStart + match.range.last + 1,
                slotCount = maxOf(CLOCK_GROUP_MINIMUM_SLOT_COUNT, match.value.length),
            )
        }.toList()
    }

    private fun createTemplatedText(
        context: Context,
        @StringRes templateResId: Int,
        visualValue: String,
        ranges: (valueStart: Int, value: String) -> List<FixedDigitRange>,
    ): CharSequence {
        val template = context.getString(templateResId, PLACEHOLDER)
        val valueStart = template.indexOf(PLACEHOLDER)
        if (valueStart < 0) return context.getString(templateResId, visualValue)

        val rendered = template.replaceFirst(PLACEHOLDER, visualValue)
        return SpannableString(rendered).apply {
            ranges(valueStart, visualValue).forEach { range ->
                setSpan(
                    FixedWidthDigitSpan(range.slotCount),
                    range.start,
                    range.end,
                    Spannable.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
            }
        }
    }

    /** 跨语言模板替换后的绝对字符范围，避免 Activity 感知 Span 细节。 */
    private data class FixedDigitRange(
        val start: Int,
        val end: Int,
        val slotCount: Int,
    )
}

/**
 * ReplacementSpan 同时接管测量和绘制：测量使用“最宽数字 × 槽位数”，
 * 绘制时把每个数字分别放入固定单元格，数字值改变不会改变外部布局或内部位点。
 */
private class FixedWidthDigitSpan(
    private val digitSlotCount: Int,
) : ReplacementSpan() {
    override fun getSize(
        paint: Paint,
        text: CharSequence,
        start: Int,
        end: Int,
        fm: Paint.FontMetricsInt?,
    ): Int = slotWidth(paint, maxOf(digitSlotCount, end - start))

    override fun draw(
        canvas: Canvas,
        text: CharSequence,
        start: Int,
        end: Int,
        x: Float,
        top: Int,
        y: Int,
        bottom: Int,
        paint: Paint,
    ) {
        val characterCount = end - start
        val effectiveSlotCount = maxOf(digitSlotCount, characterCount)
        val cellWidth = widestDigitWidth(paint)
        val leadingEmptySlots = effectiveSlotCount - characterCount
        repeat(characterCount) { offset ->
            val characterStart = start + offset
            val characterWidth = paint.measureText(text, characterStart, characterStart + 1)
            val cellStart = x + (leadingEmptySlots + offset) * cellWidth
            val centeredX = cellStart + (cellWidth - characterWidth) / 2f
            canvas.drawText(text, characterStart, characterStart + 1, centeredX, y.toFloat(), paint)
        }
    }

    private fun slotWidth(paint: Paint, slotCount: Int): Int =
        ceil(widestDigitWidth(paint) * slotCount).toInt()

    private fun widestDigitWidth(paint: Paint): Float =
        ('0'..'9').maxOf { digit -> paint.measureText(digit.toString()) }
}
