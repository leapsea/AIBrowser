package com.leapsea.aibrowser.ui.automation

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.annotation.StringRes
import com.leapsea.aibrowser.R

/**
 * 自动化面板的横向动作按钮。
 *
 * 图标锚定左侧内容边界，文字沿按钮几何中心独立对齐，不依赖平台 Button 对
 * compound drawable 的排版差异；父 View 继续承载完整点击、焦点和无障碍语义。
 */
@SuppressLint("CustomViewStyleable")
class AutomationMenuActionButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {
    private val iconView = ImageView(context)
    private val labelView = TextView(context)

    init {
        isClickable = true
        isFocusable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES

        val values = context.obtainStyledAttributes(
            attrs,
            R.styleable.AutomationMenuActionButton,
            defStyleAttr,
            0,
        )
        val label = values.getText(R.styleable.AutomationMenuActionButton_android_text) ?: ""
        val icon = values.getDrawable(R.styleable.AutomationMenuActionButton_automationMenuIcon)
        values.recycle()

        iconView.apply {
            setImageDrawable(icon)
            imageTintList = primaryColorStateList()
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(
            iconView,
            LayoutParams(dp(24), dp(24), Gravity.START or Gravity.CENTER_VERTICAL),
        )

        labelView.apply {
            text = label
            gravity = Gravity.CENTER
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            includeFontPadding = false
            // 左右保留同等安全区，长队列文案不会覆盖左侧图标，也不会破坏几何居中。
            setPadding(dp(36), 0, dp(36), 0)
            setTextColor(context.getColor(R.color.text_primary))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        addView(
            labelView,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER),
        )
        updateLabel(label)
    }

    /** 动态队列数量更新时，同时刷新可见文案与 TalkBack 朗读内容。 */
    fun setText(value: CharSequence) {
        updateLabel(value)
    }

    fun setText(@StringRes textRes: Int) {
        updateLabel(context.getText(textRes))
    }

    private fun updateLabel(value: CharSequence) {
        labelView.text = value
        contentDescription = value
    }

    /** 图标是装饰节点，父容器向无障碍服务暴露为单一按钮。 */
    override fun getAccessibilityClassName(): CharSequence = Button::class.java.name

    private fun primaryColorStateList(): ColorStateList {
        val attributes = context.theme.obtainStyledAttributes(intArrayOf(R.attr.appPrimaryColor))
        return try {
            ColorStateList.valueOf(attributes.getColor(0, context.getColor(R.color.text_primary)))
        } finally {
            attributes.recycle()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
