package com.leapsea.aibrowser.ui.base

import android.os.Bundle
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.ui.applySystemBarInsets
import com.leapsea.aibrowser.ui.theme.ThemedActivity

/**
 * 从 BrowserActivity 打开的全屏子页面的标准外壳。浏览器与 PiP 窗口刻意不继承该外壳，因为它们的导航与窗口几何不同于普通子页面。
 */
abstract class BaseChildActivity : ThemedActivity() {
    private lateinit var content: FrameLayout
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var iconAction: ImageButton
    private lateinit var textAction: TextView
    private var contentInstalled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        super.setContentView(R.layout.activity_base_child)
        applySystemBarInsets(findViewById(R.id.child_page_root))
        content = findViewById(R.id.child_page_content)
        title = findViewById(R.id.child_page_title)
        subtitle = findViewById(R.id.child_page_subtitle)
        iconAction = findViewById(R.id.child_page_icon_action)
        textAction = findViewById(R.id.child_page_text_action)
        findViewById<View>(R.id.child_page_back).setOnClickListener { finish() }
    }

    /** 在共享工具栏下方安装唯一的正文布局，并设置初始标题。 */
    protected fun setChildContentView(@LayoutRes layoutRes: Int, @StringRes titleRes: Int) {
        check(!contentInstalled) { "Child content can only be installed once" }
        layoutInflater.inflate(layoutRes, content, true)
        contentInstalled = true
        setChildTitle(titleRes)
    }

    protected fun setChildTitle(@StringRes titleRes: Int) {
        title.setText(titleRes)
    }

    protected fun setChildTitle(value: CharSequence) {
        title.text = value
    }

    protected fun setChildSubtitle(value: CharSequence?) {
        subtitle.text = value
        subtitle.visibility = if (value.isNullOrBlank()) View.GONE else View.VISIBLE
    }

    /** 页面自行处理嵌套返回导航时，替换默认的 finish 行为。 */
    protected fun setChildBackAction(action: () -> Unit) {
        findViewById<View>(R.id.child_page_back).setOnClickListener { action() }
    }

    protected fun setChildIconAction(
        @DrawableRes iconRes: Int,
        @StringRes contentDescriptionRes: Int,
        action: () -> Unit,
    ) {
        textAction.visibility = View.GONE
        iconAction.apply {
            setImageResource(iconRes)
            contentDescription = getString(contentDescriptionRes)
            visibility = View.VISIBLE
            setOnClickListener { action() }
        }
    }

    protected fun setChildTextAction(@StringRes textRes: Int, action: () -> Unit) {
        iconAction.visibility = View.GONE
        textAction.apply {
            setText(textRes)
            contentDescription = getString(textRes)
            visibility = View.VISIBLE
            setOnClickListener { action() }
        }
    }
}
