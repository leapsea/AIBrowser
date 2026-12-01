package com.leapsea.aibrowser.ui.bottomsheet

import android.widget.FrameLayout
import com.leapsea.aibrowser.R

/**
 * 统一管理可传入底部弹框的外缘与背景，调用方无需复制贴边分支。
 * 只变更容器外观；各弹框的内容 padding 和业务布局不属于此规则。
 */
object BottomSheetPresentation {
    fun apply(panel: BottomSheetPanel, edgeToEdge: Boolean, floatingMarginPx: Int) {
        val layoutParams = panel.layoutParams as? FrameLayout.LayoutParams ?: return
        val outerMargin = if (edgeToEdge) 0 else floatingMarginPx

        // 四边同步收放，保证贴边态不会只消除左右或底部中的一部分外缘。
        layoutParams.setMargins(outerMargin, outerMargin, outerMargin, outerMargin)
        panel.layoutParams = layoutParams
        panel.setBackgroundResource(
            if (edgeToEdge) R.drawable.bg_bottom_sheet_edge else R.drawable.bg_bottom_sheet_floating,
        )
    }
}
