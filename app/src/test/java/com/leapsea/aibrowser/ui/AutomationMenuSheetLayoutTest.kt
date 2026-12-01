package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 自动化面板与 Tab 列表共用基础弹框；组件默认贴边，恢复前台时再统一投影用户偏好。
 */
class AutomationMenuSheetLayoutTest {
    @Test
    fun `automation menu panel delegates shared exterior and top padding to base overlay`() {
        val panel = elements(layout()).single { it.getAttribute("android:id") == "@+id/automation_menu_panel" }

        // 用精确 ID 读取公共 Group 属性，避免内层 LinearLayout 误满足断言。
        assertEquals("match_parent", panel.getAttribute("android:layout_width"))
        assertEquals("wrap_content", panel.getAttribute("android:layout_height"))
        assertEquals("bottom", panel.getAttribute("android:layout_gravity"))
        assertEquals("", panel.getAttribute("android:background"))
        assertEquals("", panel.getAttribute("android:layout_margin"))
        assertEquals("", panel.getAttribute("android:paddingStart"))
        assertEquals("", panel.getAttribute("android:paddingTop"))
        assertEquals("", panel.getAttribute("android:paddingEnd"))
        // 底部留白仍属于内容布局，不由只统一 Start/Top/End 的基础组件覆盖。
        assertEquals("16dp", panel.getAttribute("android:paddingBottom"))
    }

    @Test
    fun `automation action icons keep start inset while labels remain centered`() {
        val tag = "com.leapsea.aibrowser.ui.automation.AutomationMenuActionButton"
        val buttons = elements(layout(), tag)
        assertEquals(2, buttons.size)
        buttons.forEach { button ->
            assertEquals("@style/AutomationMenuActionButton", button.getAttribute("style"))
            assertTrue(button.getAttribute("app:automationMenuIcon").startsWith("@drawable/"))
            // 不再回退到平台 compound drawable；子视图容器才是整体居中的事实源。
            assertFalse(button.hasAttribute("android:drawableStart"))
        }

        val source = automationActionButton().readText()
        assertTrue(source.contains(": FrameLayout(context, attrs, defStyleAttr)"))
        assertTrue(source.contains("LayoutParams(dp(24), dp(24), Gravity.START or Gravity.CENTER_VERTICAL)"))
        assertTrue(source.contains("LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER)"))
        // 左边距由父控件样式统一提供，图标内部不得再叠加不可见偏移。
        val style = elements(styles(), "style").single {
            it.getAttribute("name") == "AutomationMenuActionButton"
        }
        val items = elements(style, "item").associate {
            it.getAttribute("name") to it.textContent.trim()
        }
        assertEquals("12dp", items["android:paddingHorizontal"])
    }

    private fun layout(): File =
        listOf(File("src/main/res/layout/activity_browser.xml"), File("app/src/main/res/layout/activity_browser.xml"))
            .firstOrNull(File::isFile)
            ?: error("Missing activity_browser.xml")

    private fun elements(file: File): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            .getElementsByTagName("com.leapsea.aibrowser.ui.bottomsheet.BottomSheetPanel")
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun elements(file: File, tag: String): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
            .getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun elements(parent: Element, tag: String): List<Element> {
        val nodes = parent.getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun styles(): File =
        listOf(File("src/main/res/values/styles.xml"), File("app/src/main/res/values/styles.xml"))
            .firstOrNull(File::isFile)
            ?: error("Missing styles.xml")

    private fun automationActionButton(): File =
        listOf(
            File("src/main/java/com/leapsea/aibrowser/ui/automation/AutomationMenuActionButton.kt"),
            File("app/src/main/java/com/leapsea/aibrowser/ui/automation/AutomationMenuActionButton.kt"),
        )
            .firstOrNull(File::isFile)
            ?: error("Missing AutomationMenuActionButton.kt")
}
