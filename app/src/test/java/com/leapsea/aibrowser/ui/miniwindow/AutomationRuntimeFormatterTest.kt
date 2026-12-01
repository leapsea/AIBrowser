package com.leapsea.aibrowser.ui.miniwindow

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 纯格式化测试独立于 Android Locale/View，使 PiP 每秒本地刷新时的时钟边界可稳定回归。
 * 用秒作为输入是为了直接覆盖显示合同，单调纳秒换算只在额外负差测试中验证。
 */
class AutomationRuntimeFormatterTest {
    @Test
    fun `formats runtime boundaries as compact clock values`() {
        // 边界覆盖分钟进位、小时进位和一天内长会话，防止展示为总秒数或错误补零。
        val expected = mapOf(
            0L to "00:00",
            59L to "00:59",
            60L to "01:00",
            1234L to "20:34",
            3599L to "59:59",
            3600L to "1:00:00",
            3661L to "1:01:01",
            86399L to "23:59:59",
        )

        expected.forEach { (seconds, formatted) ->
            assertEquals(formatted, AutomationRuntimeFormatter.formatElapsedSeconds(seconds))
        }
    }

    @Test
    fun `clamps negative monotonic deltas to zero`() {
        // 起点晚于当前值不能把设备或测试异常显示为负运行时间。
        assertEquals("00:00", AutomationRuntimeFormatter.formatElapsedNanos(5_000_000_000L, 1L))
    }

    @Test
    fun `rounds remaining duration up until the exact deadline`() {
        val deadline = 5_000_000_000L

        assertEquals(2L, AutomationRuntimeFormatter.remainingSeconds(deadline, 3_999_999_999L))
        assertEquals(1L, AutomationRuntimeFormatter.remainingSeconds(deadline, 4_000_000_000L))
        assertEquals(1L, AutomationRuntimeFormatter.remainingSeconds(deadline, 4_999_999_999L))
        assertEquals(0L, AutomationRuntimeFormatter.remainingSeconds(deadline, deadline))
        assertEquals(0L, AutomationRuntimeFormatter.remainingSeconds(deadline, deadline + 1L))
    }
}
