package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 入口迁移的源码契约：设置页不得留下失效控件，自动化菜单必须复用同一个 PiP 设置仓储。
 */
class PipKeepScreenOnMenuContractTest {
    @Test
    fun `automation menu owns PiP screen on setting and settings page has no stale card`() {
        val browserLayout = resource("res/layout/activity_browser.xml").readText()
        val settingsLayout = resource("res/layout/activity_settings.xml").readText()
        val browserActivitySource = source("browser/BrowserActivity.kt").readText()
        // PiP 常亮开关的保存与投影已从 BrowserActivity 拆入 AutomationUiController。
        val browserSource = source("browser/AutomationUiController.kt").readText()
        val settingsSource = source("settings/SettingsActivity.kt").readText()

        // 该行必须位于小窗动作之前，且不会随自动化任务数量隐藏。
        val switchIndex = browserLayout.indexOf("automation_menu_pip_keep_screen_on_switch")
        val actionIndex = browserLayout.indexOf("automation_menu_mini_window_button")
        assertTrue(switchIndex >= 0 && switchIndex < actionIndex)
        assertTrue(browserLayout.contains("android:minHeight=\"52dp\""))
        assertTrue(browserLayout.contains("android:gravity=\"center_vertical\""))
        assertTrue(browserLayout.contains("android:maxLines=\"2\""))
        assertTrue(browserLayout.contains("android:ellipsize=\"end\""))

        // 删除分类及其控件，避免设置页出现无法生效的重复入口或留白卡片。
        assertFalse(settingsLayout.contains("pip_keep_screen_on_switch"))
        assertFalse(settingsLayout.contains("pip_window_settings_category"))
        assertFalse(settingsSource.contains("savePipKeepScreenOn"))

        // 浏览器保存后必须走真实仓储，失败时重读值；生命周期恢复也要重新投影。
        assertTrue(browserSource.contains("miniWindowSettingsRepository.save(MiniWindowSettings(enabled))"))
        assertTrue(browserSource.contains("renderPipKeepScreenOnSetting()"))
        assertTrue(browserSource.contains("pip_keep_screen_on_save_failed"))
        assertTrue(browserSource.contains("AutomationMiniWindowActivity.isSupported(activity)"))
        assertTrue(browserActivitySource.contains("override fun onResume()"))
        // Activity 回到前台时仍须经控制器重新投影，不能依赖缓存的 Switch 状态。
        assertTrue(
            browserActivitySource.substringAfter("override fun onResume()")
                .contains("automation.renderPipKeepScreenOnSetting()"),
        )
    }

    // 测试既支持从仓库根运行，也支持 Android app 模块作为 Gradle 当前目录的场景。
    private fun resource(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).firstOrNull(File::isFile)
            ?: error("Missing resource: $path")

    private fun source(name: String): File = resource("java/com/leapsea/aibrowser/ui/$name")
}
