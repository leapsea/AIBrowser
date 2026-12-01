package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class TabAutomationBadgeContractTest {
    @Test
    fun `active automation uses one compact robot badge without competing row styles`() {
        val item = resource("layout/item_tab_switcher.xml")
        val badge = elements(item, "ImageView").single {
            it.getAttribute("android:id") == "@+id/tab_item_automation_badge"
        }

        // 固定高度跟随整行，只有图标内容保留 6dp 内缩，点击目标仍由 Tab 行承担。
        assertEquals("28dp", badge.getAttribute("android:layout_width"))
        assertEquals("match_parent", badge.getAttribute("android:layout_height"))
        assertEquals("6dp", badge.getAttribute("android:padding"))
        assertEquals("@drawable/ic_tab_automation", badge.getAttribute("android:src"))
        assertEquals("?attr/appPrimaryColor", badge.getAttribute("android:tint"))
        assertEquals("gone", badge.getAttribute("android:visibility"))
        assertEquals("no", badge.getAttribute("android:importantForAccessibility"))

        // View 渲染与纯状态聚合分别检查，避免源码迁移后宽泛 contains 产生假通过。
        val browser = source("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt")
        // Tab 列表重绘入口已迁入 TabPanelController，Activity 只转发投影结果。
        val tabPanel = source("java/com/leapsea/aibrowser/ui/browser/TabPanelController.kt")
        // 自动化投影随自动化 UI 迁入 AutomationUiController，经回调通知 Tab 面板。
        val automation = source("java/com/leapsea/aibrowser/ui/browser/AutomationUiController.kt")
        // 显示状态迁入行绑定器，仍要求标识与朗读文案同步更新。
        val binder = source("java/com/leapsea/aibrowser/ui/browser/TabListRowBinder.kt")
        val projector = source("java/com/leapsea/aibrowser/ui/automation/AutomationMenuStateProjector.kt")
        assertTrue(binder.contains("automationBadge.visibility = if (automationActive) View.VISIBLE else View.GONE"))
        assertTrue(binder.contains("R.string.tab_automation_active_description, tabDescription"))
        assertFalse(browser.contains("R.string.tab_automation_marker"))
        assertFalse(tabPanel.contains("R.string.tab_automation_marker"))
        // 标识聚合三种真实活跃任务；Activity 只消费纯投影，不再维护第二套判断。
        assertTrue(projector.contains("sessions.filter(AutomationSession::active)"))
        assertTrue(projector.contains("autoBrowseState.tabId?.takeIf { autoBrowseState.active }"))
        assertTrue(projector.contains("checkInState.sourceTabId?.takeIf { checkInState.active }"))
        // 任务投影的通知入口保持存在，避免拆分后徽标停留在首次渲染。
        assertTrue(automation.contains("onAutomationTabsChanged(menuOverview.activeTabIds)"))
        assertTrue(browser.contains("onAutomationTabsChanged = { activeTabIds -> tabPanel.refreshAutomationBadges(activeTabIds) }"))
        assertTrue(tabPanel.substringAfter("fun refreshAutomationBadges").contains("renderTabList(tabManager.allTabs())"))
    }

    private fun resource(path: String): File = locate("src/main/res/$path", "app/src/main/res/$path")
    private fun source(path: String): String = locate("src/main/$path", "app/src/main/$path").readText()

    // XML 解析锁定真实属性值，不依赖 Android Runtime 的主题解析环境。
    private fun elements(file: File, tag: String): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun locate(module: String, repository: String): File =
        listOf(File(module), File(repository)).firstOrNull(File::isFile)
            ?: error("Missing $repository")
}
