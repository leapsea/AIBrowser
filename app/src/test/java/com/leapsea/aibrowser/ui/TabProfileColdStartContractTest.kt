package com.leapsea.aibrowser.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 冷启动必须先保护被 Tab 引用的 Profile，随后才允许 TabSessionManager 修复缺失的 Group 元数据。
 */
class TabProfileColdStartContractTest {
    @Test
    fun `profile reconcile protects both stored groups and tab referenced groups`() {
        val onCreate = onCreateSource()
        val activeIds = onCreate.substring(
            onCreate.indexOf("val activeProfileGroupIds"),
            onCreate.indexOf("graph.webViewProfileManager.reconcileProfiles(activeProfileGroupIds)"),
        )

        // 读取异常不能降级为空集合；否则健康 Tab 也会因一次存储故障丢失其隔离 Profile。
        // 数据库 Group 和 Tab 引用取并集，孤儿 Tab 的原 groupId 因此不能在冷启动时被删除。
        // 并集必须在 reconcile 调用前形成，事后补 Group 元数据无法找回已经删除的 Profile。
        assertTrue(activeIds.contains("listGroups()"))
        assertTrue(activeIds.contains("listTabs()"))
        assertTrue(activeIds.contains("addAll(graph.browserTabRepository.listTabs().map { it.groupId })"))
    }

    @Test
    fun `profile reconcile remains before tab restoration after protecting tab references`() {
        val onCreate = onCreateSource()
        val reconcile = onCreate.indexOf("reconcileProfiles(activeProfileGroupIds)")
        val configureTabs = onCreate.indexOf("configureTabs()")

        // 对账仍早于恢复流程；关键变化是对账输入已包含恢复流程将要修复的 Group 引用。
        assertTrue(reconcile >= 0 && configureTabs > reconcile)
    }

    // Gradle 可能从仓库根或 app 模块执行；双路径只解决定位差异，不改变契约验证范围。
    private fun onCreateSource(): String {
        // 源码契约不依赖 Android 生命周期实例，因而可专门守住持久化读取与对账的先后关系。
        val source = listOf(
            File("src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt"),
            File("app/src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt"),
        ).firstOrNull(File::isFile)?.readText() ?: error("Missing BrowserActivity.kt")
        return source.substring(
            source.indexOf("override fun onCreate(savedInstanceState: Bundle?)"),
            source.indexOf("private fun configureTabs()"),
        )
    }
}
