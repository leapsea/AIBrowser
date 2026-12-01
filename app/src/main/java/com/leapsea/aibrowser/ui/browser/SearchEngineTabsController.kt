package com.leapsea.aibrowser.ui.browser

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextPaint
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.isVisible
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.search.BrowserSearchPageState
import com.leapsea.aibrowser.domain.search.SearchEngine

/**
 * 只负责搜索引擎候选条的 View 投影，不读取仓储也不操作 WebView。
 *
 * 搜索页判定、query 编码与引擎选择由 BrowserSearchCoordinator 负责；
 * 控制器只把用户点击转换为引擎和已提交 query 回调，从而保持 UI 层单一职责。
 */
class SearchEngineTabsController(
    private val scrollView: HorizontalScrollView,
    private val container: LinearLayout,
    private val toolbarDivider: View,
    private val primaryColor: Int,
    private val regularTextColor: Int,
    private val dividerColor: Int,
    private val currentDescription: (String) -> String,
    private val switchDescription: (String) -> String,
    private val onEngineRequested: (SearchEngine, String) -> Unit,
) {
    private val context = scrollView.context

    /** 每次消费完整快照，避免管理页删除或重命名后留下旧 View。 */
    fun render(state: BrowserSearchPageState) {
        container.removeAllViews()
        var selectedView: View? = null
        state.engines.forEachIndexed { index, engine ->
            if (index > 0) container.addView(createDivider())
            val selected = engine.id == state.context.engine.id
            val item = createEngineView(engine, state.context.query, selected)
            if (selected) selectedView = item
            container.addView(item)
        }
        toolbarDivider.visibility = View.GONE
        scrollView.visibility = View.VISIBLE
        selectedView?.let { view ->
            scrollView.post {
                if (scrollView.isVisible) {
                    scrollView.smoothScrollTo((view.left - dp(SELECTED_SCROLL_INSET_DP)).coerceAtLeast(0), 0)
                }
            }
        }
    }

    /** 隐藏时同步清空子 View，TalkBack 不会读到不可见的旧候选。 */
    fun hide() {
        scrollView.visibility = View.GONE
        container.removeAllViews()
        toolbarDivider.visibility = View.VISIBLE
    }

    private fun createEngineView(engine: SearchEngine, query: String, selected: Boolean): View =
        LinearLayout(context).apply {
            // 当前项可读不可点，非当前项才拥有可点击的有界 ripple。
            orientation = LinearLayout.VERTICAL
            minimumWidth = dp(MINIMUM_ITEM_WIDTH_DP)
            layoutParams = LinearLayout.LayoutParams(
                candidateWidth(engine.name),
                LinearLayout.LayoutParams.MATCH_PARENT,
            )
            isClickable = !selected
            isFocusable = true
            isSelected = selected
            contentDescription = if (selected) currentDescription(engine.name) else switchDescription(engine.name)
            addView(
                createIndicator(if (selected) Color.TRANSPARENT else dividerColor),
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(TOP_INDICATOR_HEIGHT_DP)).apply {
                    setMargins(dp(INDICATOR_HORIZONTAL_MARGIN_DP), 0, dp(INDICATOR_HORIZONTAL_MARGIN_DP), 0)
                },
            )
            addView(
                TextView(context).apply {
                    text = engine.name
                    gravity = Gravity.CENTER
                    maxLines = 1
                    maxWidth = dp(MAXIMUM_ITEM_WIDTH_DP)
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(ITEM_HORIZONTAL_PADDING_DP), 0, dp(ITEM_HORIZONTAL_PADDING_DP), 0)
                    setTextColor(if (selected) primaryColor else regularTextColor)
                    setTypeface(typeface, if (selected) Typeface.BOLD else Typeface.NORMAL)
                    textSize = ITEM_TEXT_SIZE_SP
                },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f),
            )
            addView(
                // 底线是唯一的选中强调，同时以粗体和内容描述提供非颜色线索。
                createIndicator(if (selected) primaryColor else Color.TRANSPARENT),
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    dp(BOTTOM_INDICATOR_HEIGHT_DP),
                ).apply {
                    setMargins(dp(INDICATOR_HORIZONTAL_MARGIN_DP), 0, dp(INDICATOR_HORIZONTAL_MARGIN_DP), 0)
                },
            )
            if (!selected) {
                setBackgroundResource(R.drawable.bg_toolbar_action_state)
                setOnClickListener { onEngineRequested(engine, query) }
            }
        }

    /** 以真实字体像素测量，中文宽字符和拉丁字符不按字符数粗略估算。 */
    private fun candidateWidth(name: String): Int {
        val textSizePx = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP,
            ITEM_TEXT_SIZE_SP,
            context.resources.displayMetrics,
        )
        val contentWidth = TextPaint().apply { textSize = textSizePx }.measureText(name).toInt()
        return (contentWidth + dp(ITEM_HORIZONTAL_PADDING_DP * 2))
            .coerceIn(dp(MINIMUM_ITEM_WIDTH_DP), dp(MAXIMUM_ITEM_WIDTH_DP))
    }

    private fun createIndicator(color: Int): View = View(context).apply {
        background = GradientDrawable().apply {
            setColor(color)
            cornerRadius = dp(INDICATOR_CORNER_RADIUS_DP).toFloat()
        }
    }

    /** 短分隔线不占满候选条高度，避免与底部选中线混淆。 */
    private fun createDivider(): View = View(context).apply {
        setBackgroundColor(dividerColor)
        layoutParams = LinearLayout.LayoutParams(dp(DIVIDER_WIDTH_DP), dp(DIVIDER_HEIGHT_DP)).apply {
            gravity = Gravity.CENTER_VERTICAL
        }
    }

    private fun dp(value: Int): Int = (value * context.resources.displayMetrics.density).toInt()

    private companion object {
        const val MINIMUM_ITEM_WIDTH_DP = 76
        const val MAXIMUM_ITEM_WIDTH_DP = 132
        const val ITEM_HORIZONTAL_PADDING_DP = 12
        const val ITEM_TEXT_SIZE_SP = 14f
        const val TOP_INDICATOR_HEIGHT_DP = 2
        const val BOTTOM_INDICATOR_HEIGHT_DP = 3
        const val INDICATOR_HORIZONTAL_MARGIN_DP = 4
        const val INDICATOR_CORNER_RADIUS_DP = 3
        const val DIVIDER_WIDTH_DP = 1
        const val DIVIDER_HEIGHT_DP = 16
        const val SELECTED_SCROLL_INSET_DP = 16
    }
}
