package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 锁定系统返回键只消费当前页面历史，不隐式关闭或切换 Tab。 */
class BrowserBackNavigationContractTest {
    @Test
    fun `back without page history returns current tab to home`() {
        val activity = source("ui/browser/BrowserActivity.kt")
        val handleBack = activity.substringAfter("private fun handleBack()")
            .substringBefore("private fun isCurrentHomeUrl")

        // 历史为空时仍保留当前 Tab，显式关闭入口不受该约束影响。
        assertTrue(handleBack.contains("tabManager.resetTabToHome(active.id, homeUrl)"))
        assertTrue(handleBack.contains("if (!isCurrentHomeUrl(currentUrl, homeUrl))"))
        assertFalse(handleBack.contains("tabManager.closeTab("))
        assertFalse(handleBack.contains("tabManager.allTabs()"))
        assertFalse(handleBack.contains("finish()"))
    }

    @Test
    fun `single tab reset clears the previous page after home finishes`() {
        val manager = source("ui/tabs/TabSessionManager.kt")
        val reset = manager.substringAfter("fun resetTabToHome")
            .substringBefore("fun clearHistoryAndResetAllTabsToHome")
        val stateReset = manager.substringAfter("private fun resetTabStateToHome")
            .substringBefore("fun clearAllWebViewCaches")

        // 单 Tab 与全局历史清理共享同一状态迁移，避免两条首页重置链路产生差异。
        assertTrue(reset.contains("resetTabStateToHome(tab, homeUrl)"))
        assertTrue(stateReset.contains("historyResetTracker.markPending(tab.id, homeUrl)"))
        assertTrue(stateReset.contains("webView.loadUrl(homeUrl)"))
    }

    private fun source(path: String): String = listOf(
        // 支持从仓库根目录或 app 模块目录执行定向测试。
        File("app/src/main/java/com/leapsea/aibrowser/$path"),
        File("src/main/java/com/leapsea/aibrowser/$path"),
    ).firstOrNull(File::isFile)?.readText() ?: error("Missing source: $path")
}
