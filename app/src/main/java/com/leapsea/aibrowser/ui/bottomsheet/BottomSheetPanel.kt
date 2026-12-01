package com.leapsea.aibrowser.ui.bottomsheet

import android.content.Context
import android.util.AttributeSet
import android.widget.LinearLayout
import com.leapsea.aibrowser.R

/**
 * 底部弹框的公共内容 Group。
 *
 * 业务弹框只提供内容与底部留白；背景、纵向布局和 Start/Top/End padding
 * 均由本组件统一，避免 Tab、自动化和更多工具各自复制规则。
 */
class BottomSheetPanel @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : LinearLayout(context, attrs, defStyleAttr) {

    init {
        orientation = VERTICAL
        setBackgroundResource(R.drawable.bg_bottom_sheet_edge)
        val padding = resources.getDimensionPixelSize(R.dimen.bottom_sheet_panel_padding)
        setPaddingRelative(padding, padding, padding, paddingBottom)
    }
}
