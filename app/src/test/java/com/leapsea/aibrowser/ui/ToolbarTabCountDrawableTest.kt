package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class ToolbarTabCountDrawableTest {
    @Test
    fun `toolbar actions keep aligned slots and centered state surfaces`() {
        // 同一个 View 同时负责 GO、搜索和刷新，因此只能共享状态资源，不能为每种图标创建槽位。
        // 地址栏按钮与输入框等高，状态面不额外挤占输入区。
        val goButton = elements(layoutFile(), "com.leapsea.aibrowser.ui.CenteredIconImageButton").single {
            it.getAttribute("android:id") == "@+id/go_button"
        }
        // 前往、搜索和刷新共用同一个 40dp 槽位。
        assertEquals("40dp", goButton.getAttribute("android:layout_width"))
        assertEquals("@drawable/bg_url_input_action_container", goButton.getAttribute("android:background"))

        // 渐变从操作槽左边界起步，约 10dp 后保持 90% 不透明；边框留给输入框绘制。
        val urlActionItems = elements(drawableFile("bg_url_input_action_container.xml"), "item")
        assertEquals(2, urlActionItems.size)
        val gradientItem = urlActionItems.first()
        assertEquals("", gradientItem.getAttribute("android:left"))
        assertEquals("1dp", gradientItem.getAttribute("android:top"))
        assertEquals("1dp", gradientItem.getAttribute("android:right"))
        assertEquals("1dp", gradientItem.getAttribute("android:bottom"))
        val gradient = gradientItem.getElementsByTagName("gradient").item(0) as Element
        assertEquals("0", gradient.getAttribute("android:angle"))
        assertEquals("0.25", gradient.getAttribute("android:centerX"))
        assertEquals("#00FFFFFF", gradient.getAttribute("android:startColor"))
        assertEquals("#E6FFFFFF", gradient.getAttribute("android:centerColor"))
        assertEquals("#E6FFFFFF", gradient.getAttribute("android:endColor"))

        // 状态层复用中性 selector，搜索、前往与刷新只替换图标。
        val stateItem = urlActionItems.last()
        assertEquals("40dp", stateItem.getAttribute("android:width"))
        assertEquals("40dp", stateItem.getAttribute("android:height"))
        assertEquals("center", stateItem.getAttribute("android:gravity"))
        assertEquals("@drawable/bg_toolbar_action_state", stateItem.getAttribute("android:drawable"))

        // 筛选 ID 而不是假定所有 ImageButton 都属于底栏，防止未来页面控件误纳入此契约。
        // 底栏仍是五个等分槽位；仅它们中央的反馈面统一为固定尺寸。
        val bottomActionIds = setOf("@+id/back_button", "@+id/forward_button", "@+id/home_button", "@+id/more_button")
        val bottomActions = elements(layoutFile(), "ImageButton").filter {
            it.getAttribute("android:id") in bottomActionIds
        }
        assertEquals(4, bottomActions.size)
        bottomActions.forEach { button ->
            // 宽度和权重共同保证相邻按钮的可点区域未随视觉调整收缩。
            assertEquals("0dp", button.getAttribute("android:layout_width"))
            assertEquals("1", button.getAttribute("android:layout_weight"))
            assertEquals("@drawable/bg_toolbar_action_container", button.getAttribute("android:background"))
        }

        // 固定 44dp 的圆角层承载状态，不使用 borderless ripple 的不确定形状。
        val actionItem = elements(drawableFile("bg_toolbar_action_container.xml"), "item").single()
        assertEquals("44dp", actionItem.getAttribute("android:width"))
        assertEquals("44dp", actionItem.getAttribute("android:height"))
        assertEquals("center", actionItem.getAttribute("android:gravity"))
        assertEquals("@drawable/bg_toolbar_action_state", actionItem.getAttribute("android:drawable"))
    }

    @Test
    fun `tab count draws a fixed centered outline above the shared action state without shrinking its slot`() {
        val layoutButton = elements(layoutFile(), "Button").single {
            it.getAttribute("android:id") == "@+id/tabs_button"
        }
        assertEquals("0dp", layoutButton.getAttribute("android:layout_width"))
        assertEquals("match_parent", layoutButton.getAttribute("android:layout_height"))
        assertEquals("1", layoutButton.getAttribute("android:layout_weight"))
        assertEquals("@drawable/bg_toolbar_tab_count_container", layoutButton.getAttribute("android:background"))
        assertEquals("", layoutButton.getAttribute("android:foreground"))
        assertEquals("center", layoutButton.getAttribute("android:gravity"))
        assertEquals("14sp", layoutButton.getAttribute("android:textSize"))
        assertEquals("bold", layoutButton.getAttribute("android:textStyle"))
        assertEquals("@color/toolbar_tab_count_text", layoutButton.getAttribute("android:textColor"))

        // layer-list 的声明顺序即绘制层级，索引在这里是明确的 UI 合同。
        // 先绘制 44dp 状态面，再叠加 24dp 数字框，避免按压时吞没数量边框。
        val containerItems = elements(drawableFile("bg_toolbar_tab_count_container.xml"), "item")
        assertEquals(2, containerItems.size)
        val actionItem = containerItems[0]
        assertEquals("44dp", actionItem.getAttribute("android:width"))
        assertEquals("44dp", actionItem.getAttribute("android:height"))
        assertEquals("center", actionItem.getAttribute("android:gravity"))
        assertEquals("@drawable/bg_toolbar_action_state", actionItem.getAttribute("android:drawable"))

        val containerItem = containerItems[1]
        assertEquals("24dp", containerItem.getAttribute("android:width"))
        assertEquals("24dp", containerItem.getAttribute("android:height"))
        assertEquals("center", containerItem.getAttribute("android:gravity"))
        assertEquals("@drawable/bg_toolbar_tab_count", containerItem.getAttribute("android:drawable"))
    }

    @Test
    fun `shared action state uses neutral rounded pressed focused and disabled surfaces`() {
        val items = elements(drawableFile("bg_toolbar_action_state.xml"), "item")

        // 颜色保持中性黑透明度，不能借用可配置主题主色而改变工具栏的状态语义。
        // disabled 必须先匹配，确保不可用导航不留下误导性的激活色。
        assertActionState(items.single { it.getAttribute("android:state_enabled") == "false" }, "@android:color/transparent")
        // pressed 优先于 focused，触摸过程应有更明确但仍中性的反馈。
        assertActionState(items.single { it.getAttribute("android:state_pressed") == "true" }, "#1F000000")
        assertActionState(items.single { it.getAttribute("android:state_focused") == "true" }, "#14000000")
        assertActionState(items.single { it.getAttribute("android:state_enabled").isEmpty() && it.getAttribute("android:state_pressed").isEmpty() && it.getAttribute("android:state_focused").isEmpty() }, "@android:color/transparent")
    }

    @Test
    fun `tab count outline has neutral normal pressed and disabled states`() {
        val items = elements(drawableFile("bg_toolbar_tab_count.xml"), "item")
        val disabled = items.single { it.getAttribute("android:state_enabled") == "false" }
        val pressed = items.single { it.getAttribute("android:state_pressed") == "true" }
        val normal = items.single { it.getAttribute("android:state_enabled").isEmpty() && it.getAttribute("android:state_pressed").isEmpty() }

        assertShape(disabled, "@color/text_secondary", "@android:color/transparent")
        assertShape(pressed, "@color/text_primary", "@android:color/transparent")
        assertShape(normal, "@color/text_primary", "@android:color/transparent")
    }

    @Test
    fun `tab count text uses the disabled and default neutral colors`() {
        val items = elements(resourceFile("color/toolbar_tab_count_text.xml"), "item")
        val disabled = items.single { it.getAttribute("android:state_enabled") == "false" }
        val normal = items.single { it.getAttribute("android:state_enabled").isEmpty() }

        assertEquals("@color/text_secondary", disabled.getAttribute("android:color"))
        assertEquals("@color/text_primary", normal.getAttribute("android:color"))
    }

    private fun assertShape(item: Element, strokeColor: String, fillColor: String) {
        val shape = item.getElementsByTagName("shape").item(0) as Element
        val stroke = shape.getElementsByTagName("stroke").item(0) as Element
        val solid = shape.getElementsByTagName("solid").item(0) as Element
        val corners = shape.getElementsByTagName("corners").item(0) as Element
        assertEquals("1.5dp", stroke.getAttribute("android:width"))
        assertEquals(strokeColor, stroke.getAttribute("android:color"))
        assertEquals(fillColor, solid.getAttribute("android:color"))
        assertEquals("6dp", corners.getAttribute("android:radius"))
    }

    private fun assertActionState(item: Element, fillColor: String) {
        // 只验证动作态背景自身；Tab 数字框的描边由另一组已有断言保护。
        val shape = item.getElementsByTagName("shape").item(0) as Element
        val solid = shape.getElementsByTagName("solid").item(0) as Element
        val corners = shape.getElementsByTagName("corners").item(0) as Element
        assertEquals(fillColor, solid.getAttribute("android:color"))
        assertEquals("12dp", corners.getAttribute("android:radius"))
    }

    private fun elements(file: File, tag: String): List<Element> {
        // 资源测试直接解析 XML，避免在 JVM 测试中依赖 Android runtime 或设备主题。
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun layoutFile(): File = resourceFile("layout/activity_browser.xml")

    private fun drawableFile(name: String): File = resourceFile("drawable/$name")

    private fun resourceFile(relativePath: String): File {
        val fromModule = File("src/main/res/$relativePath")
        val fromRepository = File("app/src/main/res/$relativePath")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find $relativePath from ${File(".").absolutePath}")
        }
    }
}
