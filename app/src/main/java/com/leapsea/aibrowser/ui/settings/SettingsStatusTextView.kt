package com.leapsea.aibrowser.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.util.AttributeSet
import android.view.View
import android.widget.TextView

/**
 * 设置卡片底部的状态提示（“已保存”、错误原因等）：没有内容时不占位。
 *
 * 普通 TextView 文本为空时仍保留一行高度和上边距，让卡片底部比顶部明显更空；
 * 这里在文本变化时同步可见性，调用方照常 setText，无需各自维护显隐。
 */
@SuppressLint("AppCompatCustomView") // 应用使用平台 Material 主题，不引入 AppCompat。
class SettingsStatusTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.textViewStyle,
) : TextView(context, attrs, defStyleAttr) {
    override fun setText(text: CharSequence?, type: BufferType?) {
        super.setText(text, type)
        // 构造期间父类也会调用 setText，此时同样按初始文本决定是否占位。
        visibility = if (text.isNullOrEmpty()) View.GONE else View.VISIBLE
    }
}
