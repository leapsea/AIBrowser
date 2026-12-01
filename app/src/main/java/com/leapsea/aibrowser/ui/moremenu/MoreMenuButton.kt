package com.leapsea.aibrowser.ui.moremenu

import android.content.Context
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.Button
import android.widget.Checkable
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.ToggleButton
import androidx.annotation.StringRes
import com.leapsea.aibrowser.R

/**
 * 底部工具栏专用按钮：图标和文字分属独立 View，不使用平台 Button 的
 * compound drawable 测量，从而让两者的视觉间距始终精确为 2dp。
 *
 * 图标区可选承载数量角标，按钮本身仍是唯一的点击和无障碍节点。
 * 普通动作、可选开关和下载导航复用同一测量规则，宿主只投影图标、文案和计数。
 */
class MoreMenuButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr), Checkable {
    private val iconView = ImageView(context)
    private val labelView = TextView(context)
    private val badgeView = TextView(context)
    private var checkable: Boolean
    private var checked = false
    private var labelText: CharSequence = ""
    private var badgeCount = 0
    private var checkedChangeListener: ((MoreMenuButton, Boolean) -> Unit)? = null

    init {
        orientation = VERTICAL
        gravity = Gravity.CENTER
        isClickable = true
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES

        val values = context.obtainStyledAttributes(attrs, R.styleable.MoreMenuButton, defStyleAttr, 0)
        val label: CharSequence = values.getText(R.styleable.MoreMenuButton_android_text) ?: ""
        val icon = values.getDrawable(R.styleable.MoreMenuButton_moreMenuIcon)
        checkable = values.getBoolean(R.styleable.MoreMenuButton_moreMenuCheckable, false)
        values.recycle()

        addIcon(icon)
        addLabel(label)
        updateContentDescription()
    }

    /**
     * 图标居中于固定画布，角标居右上并在画布内自适应宽度。
     * 子 View 不接管可点击或无障碍语义，选中颜色由父状态统一驱动。
     */
    private fun addIcon(icon: Drawable?) {
        val container = FrameLayout(context).apply {
            // 图标外有一层定位容器；先把按钮 checked 状态透传进来，再交给 ImageView。
            isDuplicateParentStateEnabled = true
        }
        iconView.apply {
            setImageDrawable(icon)
            imageTintList = context.getColorStateList(R.color.more_menu_item_icon)
            scaleType = ImageView.ScaleType.CENTER
            isDuplicateParentStateEnabled = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        container.addView(
            iconView,
            FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER),
        )
        badgeView.apply {
            visibility = View.GONE
            gravity = Gravity.CENTER
            minWidth = dp(16)
            maxLines = 1
            setPadding(dp(3), 0, dp(3), 0)
            setTextColor(context.getColor(R.color.on_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 9f)
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setBackgroundResource(R.drawable.bg_download_badge)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            includeFontPadding = false
        }
        container.addView(
            badgeView,
            FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(16), Gravity.TOP or Gravity.END),
        )
        // 48dp 定位画布让角标只轻触图标右上角，不使用负边距逃出裁切区。
        addView(container, LayoutParams(dp(48), dp(26)))
    }

    /** 单行标签只负责视觉展示，完整文案由父按钮的 contentDescription 提供。 */
    private fun addLabel(label: CharSequence) {
        labelText = label
        labelView.apply {
            text = label
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            setTextColor(context.getColorStateList(R.color.more_menu_item_label))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            isDuplicateParentStateEnabled = true
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(
            labelView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                // 这是图标与文字的唯一间距事实源，不受 Button 主题默认值影响。
                topMargin = dp(2)
            },
        )
    }

    fun setText(@StringRes textRes: Int) {
        val label = context.getText(textRes)
        labelText = label
        labelView.text = label
        updateContentDescription()
    }

    fun setText(value: CharSequence) {
        labelText = value
        labelView.text = value
        updateContentDescription()
    }

    fun setIcon(drawable: Drawable?) {
        iconView.setImageDrawable(drawable)
    }

    fun setCheckable(value: Boolean) {
        if (checkable == value) return
        checkable = value
        if (!value) checked = false
        refreshDrawableState()
    }

    /**
     * 非正数表示没有角标；可见文案在 99 封顶，防止极端数量挤压相邻按钮。
     * 计数不改变 checked/selected 状态，下载页每次投影完整摘要即可幂等更新。
     */
    fun setBadgeCount(count: Int) {
        badgeCount = count.coerceAtLeast(0)
        badgeView.visibility = if (badgeCount > 0) View.VISIBLE else View.GONE
        badgeView.text = when {
            badgeCount <= 0 -> ""
            badgeCount > MAX_BADGE_COUNT -> "$MAX_BADGE_COUNT+"
            else -> badgeCount.toString()
        }
        updateContentDescription()
    }

    /** TalkBack 读出完整数量，不受可见角标的 99+ 截断影响。 */
    private fun updateContentDescription() {
        contentDescription = if (badgeCount > 0) {
            context.getString(R.string.more_menu_badge_content_description, labelText, badgeCount)
        } else {
            labelText
        }
    }

    /** 仅 checkable 工具项会回调，普通导航按钮继续使用标准 click listener。 */
    fun setOnCheckedChangeListener(listener: ((MoreMenuButton, Boolean) -> Unit)?) {
        checkedChangeListener = listener
    }

    override fun performClick(): Boolean {
        if (checkable) toggle()
        return super.performClick()
    }

    override fun isChecked(): Boolean = checked

    override fun setChecked(value: Boolean) {
        if (!checkable || checked == value) return
        checked = value
        refreshDrawableState()
        checkedChangeListener?.invoke(this, value)
    }

    override fun toggle() {
        setChecked(!checked)
    }

    override fun onCreateDrawableState(extraSpace: Int): IntArray {
        val state = super.onCreateDrawableState(extraSpace + 1)
        if (checkable && checked) mergeDrawableStates(state, CHECKED_STATE_SET)
        return state
    }

    override fun getAccessibilityClassName(): CharSequence =
        if (checkable) ToggleButton::class.java.name else Button::class.java.name

    @Suppress("DEPRECATION") // Checked 仍是 API 26 TalkBack 识别开关语义所需的兼容属性。
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.isCheckable = checkable
        info.isChecked = checked
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val MAX_BADGE_COUNT = 99
        val CHECKED_STATE_SET = intArrayOf(android.R.attr.state_checked)
    }
}
