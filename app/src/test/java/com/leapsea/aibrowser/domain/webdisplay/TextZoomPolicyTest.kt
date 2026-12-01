package com.leapsea.aibrowser.domain.webdisplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class TextZoomPolicyTest {
    @Test
    fun `progress maps to stable five percent steps`() {
        // 滑条边界与中间值都使用同一离散公式，避免 UI 与仓储两套算法。
        assertEquals(80, TextZoomPolicy.fromProgress(0))
        assertEquals(85, TextZoomPolicy.fromProgress(1))
        assertEquals(100, TextZoomPolicy.fromProgress(4))
        assertEquals(200, TextZoomPolicy.fromProgress(TextZoomPolicy.MAX_PROGRESS))
    }

    @Test
    fun `stored values are bounded and aligned to nearest step`() {
        // 损坏值不能透传给 WebView，接近合法刻度的旧值则就近保留。
        assertEquals(80, TextZoomPolicy.normalizeStored(-1))
        assertEquals(115, TextZoomPolicy.normalizeStored(116))
        // 旧版 10% 刻度的值在新刻度上依然合法，原样保留。
        assertEquals(120, TextZoomPolicy.normalizeStored(120))
        assertEquals(200, TextZoomPolicy.normalizeStored(999))
    }

    @Test
    fun `save boundary rejects values outside selectable scale`() {
        // 非 5% 刻度和越界值都应在仓储之前失败。
        assertThrows(IllegalArgumentException::class.java) { TextZoomPolicy.requireSelectable(97) }
        assertThrows(IllegalArgumentException::class.java) { TextZoomPolicy.requireSelectable(210) }
        assertEquals(95, TextZoomPolicy.requireSelectable(95))
    }
}
