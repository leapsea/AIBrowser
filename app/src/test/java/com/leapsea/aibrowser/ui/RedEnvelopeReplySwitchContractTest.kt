package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 该契约防止后续 UI 重构重新引入独立计数行，确保开关状态与可见数字始终同步。
 */
class RedEnvelopeReplySwitchContractTest {
    @Test
    fun `red envelope count is merged into the enabled switch title`() {
        val layout = layoutFile().readText()
        val source = browserSource()

        // 独立计数控件会在关闭后残留历史数字，因此布局只能保留可动态替换标题的 Switch。
        assertTrue(layout.contains("@+id/automation_menu_red_envelope_reply_switch"))
        assertFalse(layout.contains("automation_menu_red_envelope_count"))
        // 两行上限避免长的本地化标题挤压右侧 Switch，同时保持规定的最小触控高度。
        assertTrue(layout.contains("android:minHeight=\"52dp\""))
        assertTrue(layout.contains("android:maxLines=\"2\""))
        assertTrue(layout.contains("android:ellipsize=\"end\""))

        // 断网必须同时清空待启动授权并撤销来源会话授权，恢复网络不能自动重新开启。
        // 截取渲染函数避免其他菜单文案意外满足断言，掩盖真正的投影逻辑回退。
        val render = source.substring(
            source.indexOf("private fun renderRedEnvelopeReplyMenuState("),
            source.indexOf("private fun updateFloatingBallBackground"),
        )
        assertTrue(render.contains("pendingRedEnvelopeReplyEnabled = false"))
        assertTrue(render.contains("autoBrowseCoordinator.setRedEnvelopeReplyEnabled(false)"))
        assertTrue(render.contains("isChecked = networkAvailable && requestedEnabled"))
        // 计数仍需同时受 checked 与网络可用性约束，避免离线禁用态暴露已领取结果。
        assertTrue(render.contains("val showClaimedCount = enabled && networkAvailable"))
        assertTrue(render.contains("automation_red_envelope_reply_switch_with_count"))
        assertTrue(render.contains("automation_red_envelope_reply_switch_enabled_description"))
        assertTrue(render.contains("automation_red_envelope_reply_switch_disabled_description"))
        assertFalse(source.contains("automationRedEnvelopeCount"))
    }

    // Gradle 既可能从根目录运行，也可能从 app 模块运行；两个候选路径使契约在两者下稳定。
    private fun layoutFile(): File = sourceFile("res/layout/activity_browser.xml")

    // 红包回复开关渲染已从 BrowserActivity 拆入 AutomationUiController。
    private fun browserSource(): String = sourceFile("java/com/leapsea/aibrowser/ui/browser/AutomationUiController.kt").readText()

    private fun sourceFile(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).firstOrNull(File::isFile)
            ?: error("Missing source: $path")
}
