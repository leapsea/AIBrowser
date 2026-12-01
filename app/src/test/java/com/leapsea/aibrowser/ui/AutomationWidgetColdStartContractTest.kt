package com.leapsea.aibrowser.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 冷启动必须用当前进程概览覆盖 Widget 缓存，但不能借此恢复已被 kill 的自动化任务。
 */
class AutomationWidgetColdStartContractTest {
    @Test
    fun `browser starts publisher before refreshing all widgets`() {
        val source = browserSource()
        // 只截取 onCreate 初始化链路，避免 Service 中的同名调用掩盖 Browser 冷启动顺序。
        val onCreate = source.substring(
            source.indexOf("override fun onCreate(savedInstanceState: Bundle?)"),
            source.indexOf("autoBrowseEngine = SiteAutoBrowseEngine"),
        )
        val publisherStart = onCreate.indexOf("graph.automationTaskStatusPublisher.start()")
        val widgetRefresh = onCreate.indexOf("AutomationWidgetUpdater.refreshAll(applicationContext)")

        // 发布器先建立新进程内存快照，随后再把空态或仍在运行的实时态写入所有已添加组件。
        assertTrue(publisherStart >= 0 && widgetRefresh > publisherStart)
    }

    @Test
    fun `browser service intents keep task context out of recovery extras`() {
        // 自动化启动路径已从 BrowserActivity 拆入 AutomationUiController。
        val source = automationControllerSource()
        val autoBrowse = source.substring(
            source.indexOf("private fun startAutoBrowseAfterPermission"),
            source.indexOf("private fun startStructuredRule(rule:"),
        )
        val structured = source.substring(
            source.indexOf("private fun startStructuredRuleAfterPermission"),
            source.indexOf("private fun submitAutomationAction"),
        )

        // 两条启动路径只交付 Action；任务上下文仍由当前进程 Coordinator 作为唯一事实来源。
        assertTrue(autoBrowse.contains("ACTION_START_AUTO_BROWSE") && !autoBrowse.contains("putExtra("))
        assertTrue(structured.contains("ACTION_START") && !structured.contains("putExtra("))
    }

    // Gradle 可能从仓库根或 app 模块执行；双路径避免测试位置影响冷启动契约本身。
    // 读取源码而非构造 Activity，可在 JVM 单测中锁定 Android 框架外的初始化顺序。
    private fun browserSource(): String =
        listOf(
            File("src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt"),
            File("app/src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt"),
        ).firstOrNull(File::isFile)?.readText() ?: error("Missing BrowserActivity.kt")

    // 与 browserSource 相同的双路径定位，只读取拆分后的自动化 UI 控制器。
    private fun automationControllerSource(): String =
        listOf(
            File("src/main/java/com/leapsea/aibrowser/ui/browser/AutomationUiController.kt"),
            File("app/src/main/java/com/leapsea/aibrowser/ui/browser/AutomationUiController.kt"),
        ).firstOrNull(File::isFile)?.readText() ?: error("Missing AutomationUiController.kt")
}
