package com.leapsea.aibrowser.ui.moremenu

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import com.leapsea.aibrowser.R

/**
 * 将工具页数投影为紧凑指示器。XML 只提供宿主，不预设页数。
 * 单页或空页时整个页脚收起，不留圆点或高度占位。
 */
internal class MoreMenuPageIndicatorController(
    private val context: Context,
    private val footer: View,
    private val container: LinearLayout,
    private val onPageRequested: (Int) -> Unit,
) {
    private val indicators = mutableListOf<Indicator>()

    /** 重建而非增量修补，避免用户调整工具配置后留下旧点位。 */
    fun rebuild(pageCount: Int) {
        indicators.clear()
        container.removeAllViews()
        // 隐藏外层 footer 才能同时移除圆点和其纵向占位。
        footer.visibility = if (pageCount > 1) View.VISIBLE else View.GONE
        if (pageCount <= 1) return

        repeat(pageCount) { pageIndex ->
            val visual = View(context).apply {
                id = View.generateViewId()
                setBackgroundResource(R.drawable.bg_more_menu_page_dot)
            }
            // 12dp 点击槽包裹 6dp 实体点，扩大命中区但不引入可见底色。
            val touchTarget = FrameLayout(context).apply {
                id = View.generateViewId()
                setBackgroundColor(Color.TRANSPARENT)
                isClickable = true
                isFocusable = true
                contentDescription = pageDescription(pageIndex, pageCount, current = false)
                setOnClickListener { onPageRequested(pageIndex) }
                addView(
                    visual,
                    FrameLayout.LayoutParams(
                        dp(INDICATOR_DOT_SIZE_DP),
                        dp(INDICATOR_DOT_SIZE_DP),
                        Gravity.CENTER,
                    ),
                )
            }
            container.addView(
                touchTarget,
                LinearLayout.LayoutParams(
                    dp(INDICATOR_SLOT_WIDTH_DP),
                    dp(INDICATOR_SLOT_HEIGHT_DP),
                ),
            )
            indicators += Indicator(touchTarget, visual)
        }
    }

    /** 滑动和点击都只更新同一组点位，越界页码按实际页数收敛。 */
    fun select(page: Int) {
        if (indicators.isEmpty()) return
        val currentPage = page.coerceIn(indicators.indices)
        val styled = context.theme.obtainStyledAttributes(intArrayOf(R.attr.appPrimaryColor))
        val primary = styled.getColor(
            0,
            context.resources.getColor(R.color.palette_teal_primary, context.theme),
        )
        styled.recycle()
        val inactive = context.resources.getColor(R.color.text_secondary, context.theme)

        // 每次选页都从当前主题重取颜色，切换调色板后不复用旧 tint。
        indicators.forEachIndexed { pageIndex, indicator ->
            indicator.visual.backgroundTintList = ColorStateList.valueOf(
                if (pageIndex == currentPage) primary else inactive,
            )
            indicator.touchTarget.contentDescription = pageDescription(
                pageIndex,
                indicators.size,
                current = pageIndex == currentPage,
            )
        }
    }

    private fun pageDescription(pageIndex: Int, pageCount: Int, current: Boolean): String =
        context.getString(R.string.more_menu_page_description, pageIndex + 1, pageCount) +
            if (current) context.getString(R.string.more_menu_current_page_suffix) else ""

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private data class Indicator(
        val touchTarget: View,
        val visual: View,
    )

    private companion object {
        const val INDICATOR_SLOT_WIDTH_DP = 12
        const val INDICATOR_SLOT_HEIGHT_DP = 24
        const val INDICATOR_DOT_SIZE_DP = 6
    }
}
