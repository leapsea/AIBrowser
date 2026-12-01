package com.leapsea.aibrowser.ui.bottomsheet

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout
import com.leapsea.aibrowser.R

/**
 * 浏览器底部弹层的基础覆盖层。
 *
 * 覆盖层只负责遮罩与关闭状态；唯一的直接子 View 必须是 [BottomSheetPanel]，避免内容分组样式悄悄退化为任意 ViewGroup。
 */
class BottomSheetOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {

    init {
        setBackgroundResource(R.color.overlay_scrim)
        isClickable = true
        isFocusable = false
        visibility = GONE
    }

    override fun onFinishInflate() {
        super.onFinishInflate()
        check(childCount == 1) { "BottomSheetOverlay requires exactly one panel child" }
        check(getChildAt(0) is BottomSheetPanel) {
            "BottomSheetOverlay child must be BottomSheetPanel"
        }
    }
}
