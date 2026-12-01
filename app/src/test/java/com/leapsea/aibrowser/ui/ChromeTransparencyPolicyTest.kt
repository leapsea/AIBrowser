package com.leapsea.aibrowser.ui

import com.leapsea.aibrowser.ui.browser.ChromeTransparencyPolicy

import org.junit.Assert.assertEquals
import org.junit.Test

class ChromeTransparencyPolicyTest {
    // 透明度只属于组件背景，不能通过 View.alpha 让文字、阴影和触控反馈一起变淡。
    @Test
    fun `floating ball keeps source rgb while retaining 72 percent opacity`() {
        val source = 0x7F16835B
        val result = ChromeTransparencyPolicy.floatingBallBackgroundColor(source)

        // 0xB8 是约 72% 不透明度，输入 alpha 不得泄漏到输出。
        assertEquals(ChromeTransparencyPolicy.FLOATING_BALL_BACKGROUND_ALPHA, result ushr 24)
        assertEquals(0xB816835B.toInt(), result)
        assertEquals(source and 0x00FFFFFF, result and 0x00FFFFFF)
    }

    @Test
    fun `idle and active floating ball colors retain their existing opacity`() {
        val idle = ChromeTransparencyPolicy.floatingBallBackgroundColor(0x003157D5)
        val active = ChromeTransparencyPolicy.floatingBallBackgroundColor(0x0016835B)

        // 活动态继续通过绿色表达，悬浮球透明度不随面板的 80% 规则变化。
        assertEquals(ChromeTransparencyPolicy.FLOATING_BALL_BACKGROUND_ALPHA, idle ushr 24)
        assertEquals(idle ushr 24, active ushr 24)
        assertEquals(0xB816835B.toInt(), active)
    }

    @Test
    fun `tab and toolbar panels use 80 percent opacity independently from floating ball`() {
        assertEquals(0xCC, ChromeTransparencyPolicy.PANEL_BACKGROUND_ALPHA)
        assertEquals(0xB8, ChromeTransparencyPolicy.FLOATING_BALL_BACKGROUND_ALPHA)
    }
}
