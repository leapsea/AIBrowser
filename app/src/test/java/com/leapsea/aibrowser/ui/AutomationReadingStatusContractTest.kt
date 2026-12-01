package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 锁定阅读状态的三段式布局，避免长标题再次挤压或截断剩余阅读时间。
 */
class AutomationReadingStatusContractTest {
    @Test
    fun `reading status reserves a single line suffix while only the title ellipsizes`() {
        val views = elements(layout())
        val row = views.single { it.getAttribute("android:id") == "@+id/automation_menu_reading_row" }
        val prefix = views.single { it.getAttribute("android:id") == "@+id/automation_menu_reading_prefix" }
        val title = views.single { it.getAttribute("android:id") == "@+id/automation_menu_reading_title" }
        val suffix = views.single { it.getAttribute("android:id") == "@+id/automation_menu_reading_suffix" }

        // 与普通状态叠放在同一个槽位，切换阅读状态时不会改变 Sheet 的垂直节奏。
        assertEquals("match_parent", row.getAttribute("android:layout_width"))
        assertEquals("horizontal", row.getAttribute("android:orientation"))
        assertEquals("gone", row.getAttribute("android:visibility"))
        // 容器接管整句阅读状态；子节点若重新可访问，TalkBack 会重复播报被截断的标题。
        assertEquals("yes", row.getAttribute("android:importantForAccessibility"))
        assertEquals("no", prefix.getAttribute("android:importantForAccessibility"))
        assertEquals("no", title.getAttribute("android:importantForAccessibility"))
        assertEquals("no", suffix.getAttribute("android:importantForAccessibility"))
        // 标题是唯一可压缩区域；尾部时长必须占据自然宽度且没有省略策略。
        assertEquals("0dp", title.getAttribute("android:layout_width"))
        assertEquals("1", title.getAttribute("android:layout_weight"))
        assertEquals("0dp", title.getAttribute("android:minWidth"))
        assertEquals("1", title.getAttribute("android:maxLines"))
        assertEquals("end", title.getAttribute("android:ellipsize"))
        assertEquals("wrap_content", suffix.getAttribute("android:layout_width"))
        assertEquals("1", suffix.getAttribute("android:maxLines"))
        assertTrue(suffix.getAttribute("android:ellipsize").isEmpty())
    }

    @Test
    fun `reading renderer keeps the accessible text complete while toggling the two presentations`() {
        // 自动化面板渲染已从 BrowserActivity 拆入 AutomationUiController。
        val source = sourceFile("java/com/leapsea/aibrowser/ui/browser/AutomationUiController.kt").readText()
        val render = source.substring(
            source.indexOf("private fun renderAutomationMenuStatus("),
            source.indexOf("private fun renderRedEnvelopeReplyMenuState("),
        )

        // 视觉文本会被截断，但容器描述必须来自未截断的完整本地化消息。
        assertTrue(render.contains("message as? AutoBrowseMessage.ReadingTopic"))
        assertTrue(render.contains("automationMenuReadingRow.contentDescription = autoBrowseMessageText(reading)"))
        // 同一轮渲染原子地隐藏旧 TextView、展示三段行，防止两份状态同时被读出。
        // 这个互斥性也是状态槽边界：普通状态不能覆盖 ReadingTopic 的专用可访问容器。
        assertTrue(render.contains("automationMenuStatus.visibility = if (reading == null) View.VISIBLE else View.GONE"))
        assertTrue(render.contains("automationMenuReadingRow.visibility = if (reading == null) View.GONE else View.VISIBLE"))
        assertTrue(render.contains("automation_menu_reading_suffix"))
        assertFalse(render.contains("未命名主题"))
    }

    // 测试既可从根目录运行，也可从 app 模块运行，避免路径差异掩盖布局契约回归。
    private fun layout(): File = sourceFile("res/layout/activity_browser.xml")

    private fun sourceFile(path: String): File =
        listOf(File("src/main/$path"), File("app/src/main/$path")).firstOrNull(File::isFile)
            ?: error("Missing source: $path")

    private fun elements(file: File): List<Element> {
        // 两类节点分别查询，确保横向行本身和三个文本片段都受同一静态契约覆盖。
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("TextView")
        val textViews = List(nodes.length) { nodes.item(it) as Element }
        val rows = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName("LinearLayout")
        return textViews + List(rows.length) { rows.item(it) as Element }
    }
}
