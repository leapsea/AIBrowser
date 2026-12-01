package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 主色只用于小面积强调；按钮、卡片和选中块等大面积表面必须使用浅色 container。
 * 该测试扫描整个 Android 资源目录，防止新页面绕过语义 token 再次引入厚重色块。
 */
class ThemeSurfaceConsistencyTest {
    @Test
    fun `large primary actions and selections use light containers`() {
        val primaryButton = document("drawable/bg_settings_primary_button.xml")
        val primaryButtonItems = elements(primaryButton.documentElement, "item")
        assertEquals(
            "?attr/appPrimaryContainerPressedColor",
            solidColor(primaryButtonItems.single { it.getAttribute("android:state_pressed") == "true" }),
        )
        assertEquals(
            "?attr/appPrimaryContainerColor",
            solidColor(primaryButtonItems.single { !it.hasAttribute("android:state_pressed") }),
        )
        assertEquals("?attr/appPrimaryColor", styleItem("SettingsPrimaryButton", "android:textColor"))

        val tabLayout = document("layout/activity_browser.xml")
        val newGroup = element(tabLayout.documentElement, "tab_list_new_group_button")
        assertEquals("@drawable/bg_tab_new_group", newGroup.getAttribute("android:background"))
        assertFalse(newGroup.hasAttribute("android:backgroundTint"))
        assertFalse(newGroup.hasAttribute("android:alpha"))
        elements(newGroup, "ImageView").single().also {
            assertEquals("?attr/appPrimaryColor", it.getAttribute("android:tint"))
        }
        elements(newGroup, "TextView").single().also {
            assertEquals("?attr/appPrimaryColor", it.getAttribute("android:textColor"))
        }
    }

    @Test
    fun `direct primary fills remain limited to compact accents`() {
        // 白名单只允许面积小、语义明确的强调色元素。
        val allowedSolidFills = setOf(
            "bg_download_badge.xml",
            "bg_floating_ball.xml",
            "progress_page.xml",
            "switch_track_compact.xml",
        )
        // Drawable 扫描防止新卡片或按钮直接使用厚重主色。
        val directSolidFills = resourceDir().resolve("drawable").listFiles().orEmpty()
            .filter(File::isFile)
            .filter { file ->
                Regex("<solid\\s+android:color=\"\\?attr/appPrimaryColor\"")
                    .containsMatchIn(file.readText())
            }
            .map(File::getName)
            .toSet()
        assertEquals(allowedSolidFills, directSolidFills)

        // Layout 属性需要单独扫描，因为它们不会出现在 drawable 目录。
        val directLayoutFills = resourceDir().resolve("layout").listFiles().orEmpty()
            .filter(File::isFile)
            .flatMap { file ->
                val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).documentElement
                elements(root, "*").mapNotNull { node ->
                    val direct = node.getAttribute("android:background") == "?attr/appPrimaryColor" ||
                        node.getAttribute("android:backgroundTint") == "?attr/appPrimaryColor"
                    if (direct) file.name to node.getAttribute("android:id") else null
                }
            }
            .toSet()
        // 动态分页圆点在运行时着色，不应成为 XML 主色白名单。
        assertEquals(
            setOf(
                "item_tab_switcher.xml" to "@+id/tab_item_active_indicator",
            ),
            directLayoutFills,
        )
    }

    private fun solidColor(item: Element): String =
        elements(item, "solid").single().getAttribute("android:color")

    private fun styleItem(styleName: String, itemName: String): String {
        // 语义样式通过 name 查找，避免测试依赖 resources 中的声明顺序。
        val styles = document("values/styles.xml")
        val style = elements(styles.documentElement, "style")
            .single { it.getAttribute("name") == styleName }
        return elements(style, "item")
            .single { it.getAttribute("name") == itemName }
            .textContent
            .trim()
    }

    private fun element(root: Element, id: String): Element =
        elements(root, "*").single { it.getAttribute("android:id") == "@+id/$id" }

    private fun elements(root: Element, tagName: String): List<Element> {
        val nodes = root.getElementsByTagName(tagName)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun document(relativePath: String) = DocumentBuilderFactory.newInstance()
        // DOM 读取只验证静态 token 边界，不伪造 Android 主题解析。
        .newDocumentBuilder()
        .parse(resourceDir().resolve(relativePath))

    private fun resourceDir(): File =
        listOf(File("src/main/res"), File("app/src/main/res")).firstOrNull(File::isDirectory)
            ?: error("Missing Android resources")
}
