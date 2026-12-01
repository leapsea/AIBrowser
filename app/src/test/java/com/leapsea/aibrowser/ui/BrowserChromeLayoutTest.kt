package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class BrowserChromeLayoutTest {
    @Test
    fun `progress is a non interactive overlay inside the fixed address bar`() {
        val layout = layoutFile()
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(layout)
        val fixedAddressBar = document.getElementsByTagName("FrameLayout")
            .let { nodes ->
                (0 until nodes.length)
                    .map { nodes.item(it) as Element }
                    .single { it.getAttribute("android:id") == "@+id/address_bar_container" }
            }
        val progress = document.getElementsByTagName("ProgressBar")
            .let { nodes ->
                (0 until nodes.length)
                    .map { nodes.item(it) as Element }
                    .single { it.getAttribute("android:id") == "@+id/page_progress" }
            }

        // 稳定 ID 防止未来另一个 56dp 容器让测试误判进度 overlay 的归属。
        // FrameLayout 的固定高度是防止 GONE/Visible 进度条改变 page_container 可用高度的事实源。
        assertEquals("56dp", fixedAddressBar.getAttribute("android:layout_height"))
        // 内边距已移至内部 addressRow 以保证背景形状不被裁切。
        assertFalse(fixedAddressBar.hasAttribute("android:paddingBottom"))
        // 输入框和操作按钮使用同一 FrameLayout 叠放，避免视觉合并时改变原有触控槽位。
        val addressRow = childElements(fixedAddressBar).first()
        assertEquals("FrameLayout", addressRow.tagName)
        assertEquals("match_parent", addressRow.getAttribute("android:layout_width"))
        assertEquals("match_parent", addressRow.getAttribute("android:layout_height"))
        assertEquals("6dp", addressRow.getAttribute("android:paddingStart"))
        assertEquals("6dp", addressRow.getAttribute("android:paddingEnd"))
        // 子控件状态不能向容器冒泡，否则输入焦点会错误驱动覆盖按钮的中性状态面。
        assertFalse(addressRow.hasAttribute("android:addStatesFromChildren"))
        // 固定行不得通过顶部 margin 挤压输入框和按钮，否则 match_parent 会产生裁切。
        assertFalse(addressRow.hasAttribute("android:layout_marginTop"))
        // 底部 margin 同样会缩短完整行的可用高度，不能用它替代地址栏内部的视觉留白。
        assertFalse(addressRow.hasAttribute("android:layout_marginBottom"))
        // 输入框背景铺满底座，文字两端使用相同留白；按钮作为后绘制的子控件叠加。
        val urlInput = childElements(addressRow).single { it.getAttribute("android:id") == "@+id/url_input" }
        assertEquals(urlInput, childElements(addressRow).first())
        assertEquals("match_parent", urlInput.getAttribute("android:layout_width"))
        assertEquals("match_parent", urlInput.getAttribute("android:layout_height"))
        assertFalse(urlInput.hasAttribute("android:layout_weight"))
        assertEquals("textUri", urlInput.getAttribute("android:inputType"))
        assertEquals("actionGo", urlInput.getAttribute("android:imeOptions"))
        assertEquals("1", urlInput.getAttribute("android:maxLines"))
        assertEquals("end", urlInput.getAttribute("android:ellipsize"))
        // 覆盖平台默认 underline，避免不同系统主题让地址栏与应用调色板脱节。
        assertEquals("@drawable/bg_url_input", urlInput.getAttribute("android:background"))
        assertEquals("12dp", urlInput.getAttribute("android:paddingStart"))
        assertEquals("12dp", urlInput.getAttribute("android:paddingEnd"))
        assertEquals("center_vertical|start", urlInput.getAttribute("android:gravity"))
        assertEquals("16sp", urlInput.getAttribute("android:textSize"))
        assertEquals("false", urlInput.getAttribute("android:includeFontPadding"))
        assertEquals("@color/url_input_text", urlInput.getAttribute("android:textColor"))
        assertEquals("@color/url_input_hint", urlInput.getAttribute("android:textColorHint"))
        // 前往按钮覆盖在输入框尾端；媒体容器的尾部偏移与槽位宽度相同。
        val goButton = childElements(addressRow).single { it.getAttribute("android:id") == "@+id/go_button" }
        assertEquals(goButton, childElements(addressRow).last())
        assertEquals("40dp", goButton.getAttribute("android:layout_width"))
        assertEquals("match_parent", goButton.getAttribute("android:layout_height"))
        assertEquals("end|center_vertical", goButton.getAttribute("android:layout_gravity"))
        assertEquals("4dp", goButton.getAttribute("android:paddingStart"))
        assertEquals("10dp", goButton.getAttribute("android:paddingTop"))
        assertEquals("4dp", goButton.getAttribute("android:paddingEnd"))
        assertEquals("10dp", goButton.getAttribute("android:paddingBottom"))
        assertFalse(goButton.hasAttribute("android:paddingHorizontal"))
        assertFalse(goButton.hasAttribute("android:paddingVertical"))
        assertEquals("@drawable/bg_url_input_action_container", goButton.getAttribute("android:background"))
        // 2dp 保持为原有绘制规格；本次只改变其父容器，不能改变主题 drawable 的语义。
        assertEquals("2dp", progress.getAttribute("android:layout_height"))
        assertEquals("bottom", progress.getAttribute("android:layout_gravity"))
        assertEquals("@drawable/progress_page", progress.getAttribute("android:progressDrawable"))
        assertEquals("gone", progress.getAttribute("android:visibility"))
        // 初始 GONE 与既有状态机兼容，overlay 结构负责消除显示切换时的布局抖动。
        // overlay 不得截获操作或被读屏当成独立控件。
        assertEquals("false", progress.getAttribute("android:clickable"))
        assertEquals("false", progress.getAttribute("android:focusable"))
        assertEquals("no", progress.getAttribute("android:importantForAccessibility"))

        // 最后 child 才能保证进度覆盖在地址栏之上，而不是作为会参与测量的 sibling。
        assertEquals(progress, childElements(fixedAddressBar).last())
        val nextElement = generateSequence(fixedAddressBar.nextSibling) { it.nextSibling }
            .firstOrNull { it.nodeType == Node.ELEMENT_NODE } as? Element
        assertNotNull("固定地址栏后应直接进入页面容器", nextElement)
        assertEquals("@+id/page_container", nextElement?.getAttribute("android:id"))

        // 独立 ProgressBar sibling 会重新引入 GONE 时的 2dp 抖动，结构上必须不存在。
        assertFalse(childElements(fixedAddressBar.parentNode as Element).any { it.tagName == "ProgressBar" })
    }

    @Test
    fun `url input background keeps theme tokens and selector priority`() {
        // disabled 必须排在最前：EditText 被禁用时不能被 pressed 或 focused 状态重新着色。
        // 主色只从 theme attr 读取，切换调色板无需为输入框维护重复的资源分支。
        // 12dp 圆角和 1dp 描边属于地址栏视觉边界，防止后续样式微调让输入区退化为无背景文本。
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(urlInputBackgroundFile())
        val selector = document.documentElement
        assertEquals("selector", selector.tagName)
        val states = childElements(selector)
        assertEquals(4, states.size)

        assertEquals("false", states[0].getAttribute("android:state_enabled"))
        assertFalse(states[0].hasAttribute("android:alpha"))
        assertBackgroundShape(
            states[0],
            "@color/url_input_disabled_surface",
            "@color/url_input_disabled_divider",
        )

        // 按压反馈使用更深的主题色，确保仍可在浅色 container 上辨识即时触控状态。
        assertEquals("true", states[1].getAttribute("android:state_pressed"))
        assertBackgroundShape(states[1], "?attr/appPrimaryContainerColor", "?attr/appPrimaryPressedColor")

        // 焦点仅强化描边，避免获取键盘时改变输入区的层级与文本对比度。
        assertEquals("true", states[2].getAttribute("android:state_focused"))
        assertBackgroundShape(states[2], "?attr/appPrimaryContainerColor", "?attr/appPrimaryColor")

        assertBackgroundShape(states[3], "@color/bottom_chrome", "@color/divider")
    }

    @Test
    fun `url input disabled colors and text selectors are explicit`() {
        // 禁用态颜色以 ARGB 资源表达，避免 drawable item alpha 与宿主背景混合顺序因系统而异。
        val colors = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(urlInputColorsFile())
        val colorNodes = childElements(colors.documentElement).associateBy { it.getAttribute("name") }
        assertEquals("#8FF4F5F8", colorNodes.getValue("url_input_disabled_surface").textContent.trim())
        assertEquals("#73D7D9E0", colorNodes.getValue("url_input_disabled_divider").textContent.trim())
        assertEquals("#8F6F727A", colorNodes.getValue("url_input_disabled_text").textContent.trim())

        // 文字与 hint 分开保留默认语义，禁用项始终位于首位以压过焦点和按压状态。
        assertColorSelector(urlInputColorFile("url_input_text"), "@color/text_primary")
        assertColorSelector(urlInputColorFile("url_input_hint"), "@color/text_secondary")
    }

    private fun assertBackgroundShape(item: Element, fill: String, stroke: String) {
        // 每个 selector 状态固定为单一 shape，避免 drawable layer 顺序意外覆盖边框。
        val shape = childElements(item).single()
        assertEquals("rectangle", shape.getAttribute("android:shape"))
        val children = childElements(shape)
        assertEquals(fill, children.single { it.tagName == "solid" }.getAttribute("android:color"))
        val strokeNode = children.single { it.tagName == "stroke" }
        assertEquals("1dp", strokeNode.getAttribute("android:width"))
        assertEquals(stroke, strokeNode.getAttribute("android:color"))
        assertEquals("12dp", children.single { it.tagName == "corners" }.getAttribute("android:radius"))
    }

    private fun assertColorSelector(file: File, defaultColor: String) {
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file)
        val states = childElements(document.documentElement)
        assertEquals(2, states.size)
        assertEquals("false", states[0].getAttribute("android:state_enabled"))
        assertEquals("@color/url_input_disabled_text", states[0].getAttribute("android:color"))
        assertEquals(defaultColor, states[1].getAttribute("android:color"))
    }

    private fun childElements(parent: Element): List<Element> =
        generateSequence(parent.firstChild) { it.nextSibling }
            .filter { it.nodeType == Node.ELEMENT_NODE }
            .map { it as Element }
            .toList()

    private fun layoutFile(): File {
        val fromModule = File("src/main/res/layout/activity_browser.xml")
        val fromRepository = File("app/src/main/res/layout/activity_browser.xml")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find activity_browser.xml from ${File(".").absolutePath}")
        }
    }

    private fun urlInputBackgroundFile(): File {
        // 单测既支持从 app 模块执行，也支持从仓库根执行，避免 CI 工作目录差异漏检资源。
        val fromModule = File("src/main/res/drawable/bg_url_input.xml")
        val fromRepository = File("app/src/main/res/drawable/bg_url_input.xml")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find bg_url_input.xml from ${File(".").absolutePath}")
        }
    }

    private fun urlInputColorsFile(): File {
        val fromModule = File("src/main/res/values/url_input_colors.xml")
        val fromRepository = File("app/src/main/res/values/url_input_colors.xml")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find url_input_colors.xml from ${File(".").absolutePath}")
        }
    }

    private fun urlInputColorFile(name: String): File {
        val fromModule = File("src/main/res/color/$name.xml")
        val fromRepository = File("app/src/main/res/color/$name.xml")
        return when {
            fromModule.isFile -> fromModule
            fromRepository.isFile -> fromRepository
            else -> error("Could not find $name.xml from ${File(".").absolutePath}")
        }
    }
}
