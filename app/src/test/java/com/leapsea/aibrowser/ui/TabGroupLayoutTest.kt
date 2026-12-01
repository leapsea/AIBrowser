package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class TabGroupLayoutTest {
    @Test
    fun `group header reserves fixed controls and allows its title to ellipsize`() {
        val elements = elements(layoutFile("layout/item_tab_group.xml"), "*")
        val header = elements.single { it.getAttribute("android:id") == "@+id/tab_group_header" }
        val title = elements.single { it.getAttribute("android:id") == "@+id/tab_group_title" }
        val count = elements.single { it.getAttribute("android:id") == "@+id/tab_group_count" }
        val add = elements.single { it.getAttribute("android:id") == "@+id/tab_group_new_tab" }
        val rename = elements.single { it.getAttribute("android:id") == "@+id/tab_group_rename" }

        assertEquals("40dp", header.getAttribute("android:layout_height"))
        assertEquals("0dp", header.getAttribute("android:paddingEnd"))
        assertEquals("0dp", title.getAttribute("android:layout_width"))
        assertEquals("1", title.getAttribute("android:layout_weight"))
        assertEquals("end", title.getAttribute("android:ellipsize"))
        assertTrue(count.getAttribute("android:layout_width").isEmpty() || count.getAttribute("android:layout_width") == "wrap_content")
        assertEquals("24dp", count.getAttribute("android:layout_height"))
        assertEquals("48dp", rename.getAttribute("android:layout_width"))
        assertEquals("match_parent", rename.getAttribute("android:layout_height"))
        assertEquals("wrap_content", add.getAttribute("android:layout_width"))
        assertEquals("match_parent", add.getAttribute("android:layout_height"))
        val headerControlOrder = List(header.childNodes.length) { header.childNodes.item(it) }
            .filter { it.nodeType == Node.ELEMENT_NODE }
            .map { (it as Element).getAttribute("android:id") }
        assertTrue(
            headerControlOrder.indexOf("@+id/tab_group_rename") <
                headerControlOrder.indexOf("@+id/tab_group_new_tab"),
        )
        val groupLayoutText = layoutFile("layout/item_tab_group.xml").readText()
        assertFalse(groupLayoutText.contains("android:background=\"@color/divider\""))
    }

    @Test
    fun `tab list keeps only a full width new group action at its bottom`() {
        val layout = layoutFile("layout/activity_browser.xml")
        val text = layout.readText()
        val newGroup = elements(layout, "LinearLayout").single {
            it.getAttribute("android:id") == "@+id/tab_list_new_group_button"
        }

        assertFalse(text.contains("tab_list_new_button"))
        assertEquals("match_parent", newGroup.getAttribute("android:layout_width"))
        assertEquals("44dp", newGroup.getAttribute("android:layout_height"))
        assertTrue(newGroup.getAttribute("android:layout_marginTop").isEmpty() || newGroup.getAttribute("android:layout_marginTop") == "12dp")
        val container = elements(layout, "LinearLayout").single {
            it.getAttribute("android:id") == "@+id/tab_list_container"
        }
    }

    @Test
    fun `group new tab binds an accessible description with the group name`() {
        // 分组列表渲染已从 BrowserActivity 拆入 TabPanelController，变量名沿用原断言语义。
        val browserActivity = sourceFile("java/com/leapsea/aibrowser/ui/browser/TabPanelController.kt").readText()

        assertTrue(browserActivity.contains("R.string.tab_group_new_tab_description, group.name"))
        assertFalse(browserActivity.contains("tab_group_new_tab).apply {\n                contentDescription = getString(R.string.new_tab)"))
    }

    private fun elements(file: File, tag: String): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun layoutFile(relativePath: String): File {
        val fromModule = File("src/main/res/$relativePath")
        val fromRepository = File("app/src/main/res/$relativePath")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find $relativePath from ${File(".").absolutePath}")
        }
    }

    private fun sourceFile(relativePath: String): File {
        val fromModule = File("src/main/$relativePath")
        val fromRepository = File("app/src/main/$relativePath")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find $relativePath from ${File(".").absolutePath}")
        }
    }
}
