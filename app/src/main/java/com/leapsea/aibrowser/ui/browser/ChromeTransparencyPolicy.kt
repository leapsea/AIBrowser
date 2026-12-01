package com.leapsea.aibrowser.ui.browser

import androidx.core.graphics.ColorUtils

/** 浮动浏览器控件的背景透明度规则；前景内容始终完全不透明。 */
object ChromeTransparencyPolicy {
    const val FLOATING_BALL_BACKGROUND_ALPHA = 0xB8
    const val PANEL_BACKGROUND_ALPHA = 0xCC

    fun floatingBallBackgroundColor(baseColor: Int): Int =
        ColorUtils.setAlphaComponent(baseColor, FLOATING_BALL_BACKGROUND_ALPHA)
}
