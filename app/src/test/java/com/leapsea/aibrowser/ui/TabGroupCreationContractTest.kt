package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 锁定“新分组必须同时创建默认 Tab”的产品边界。 */
class TabGroupCreationContractTest {
    @Test
    fun `new group opens configured home as its first selected tab`() {
        val activity = source("ui/browser/BrowserActivity.kt")
        // 新建分组按钮的绑定随 Tab 面板迁入控制器，首页解析仍由 Activity 提供。
        val tabPanel = source("ui/browser/TabPanelController.kt")
        val manager = source("ui/tabs/TabSessionManager.kt")
        // 只截取按钮绑定区域，避免其他入口保留内部分组调用导致假阳性。
        val newGroupClick = tabPanel.substringAfter("R.id.tab_list_new_group_button")
            .substringBefore("fun renderTabSummary")
        // 内置首页和用户自定义 URL 必须共用同一个解析边界。
        val configuredHome = activity.substringAfter("private fun configuredHomeUrl()")
            .substringBefore("private fun homeFallbackUrl()")
        val createTabInNewGroup = manager.substringAfter("fun createTabInNewGroup(")
            .substringBefore("fun createTabInGroup(")

        assertTrue(newGroupClick.contains("createGroupAtConfiguredHome()"))
        assertFalse(newGroupClick.contains("tabManager.createGroup()"))
        assertTrue(tabPanel.contains("sessionManager()?.createTabInNewGroup(configuredHomeUrl())"))
        assertTrue(activity.contains("configuredHomeUrl = ::configuredHomeUrl"))
        assertTrue(configuredHome.contains("HomePageDestination.Bookmarks -> INTERNAL_HOME_URL"))
        assertTrue(configuredHome.contains("is HomePageDestination.CustomUrl -> destination.url"))
        // Tab 上限校验先于分组落盘，失败不得留下空分组。
        assertTrue(
            createTabInNewGroup.indexOf("if (tabs.size >= maxTabs)") <
                createTabInNewGroup.indexOf("val group = createGroup"),
        )
        assertTrue(createTabInNewGroup.contains("return createTabInGroup(group.id, url, title, select = true)"))
        assertTrue(manager.contains("private fun createGroup(name: String)"))
        assertFalse(manager.contains("fun createGroup(): BrowserTabGroupSession"))
    }

    private fun source(path: String): String = listOf(
        File("src/main/java/com/leapsea/aibrowser/$path"),
        File("app/src/main/java/com/leapsea/aibrowser/$path"),
    ).firstOrNull(File::isFile)?.readText() ?: error("Missing source: $path")
}
