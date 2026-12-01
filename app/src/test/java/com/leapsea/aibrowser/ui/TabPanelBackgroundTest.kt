package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 校验底部面板与圆角边缘的统一外观约束。
 *
 * 测试同时核验布局声明与运行时代码同步使用同一 presenter。
 */
class TabPanelBackgroundTest {
    @Test
    /**
     * 列表与更多菜单共享面板骨架，避免贴边与内边距出现双分支实现。
     */
    fun `browser bottom sheets reuse the base overlay and shared panel padding`() {
        val layout = resourceFile("layout/activity_browser.xml")
        val panels = elements(
            layout,
            "com.leapsea.aibrowser.ui.bottomsheet.BottomSheetPanel",
        )
        val overlays = elements(
            layout,
            "com.leapsea.aibrowser.ui.bottomsheet.BottomSheetOverlay",
        )
        val tabPanel = panels.single { it.getAttribute("android:id") == "@+id/tab_list_panel" }
        val morePanel = panels.single { it.getAttribute("android:id") == "@+id/more_menu_panel" }
        val automationPanel = panels.single { it.getAttribute("android:id") == "@+id/automation_menu_panel" }
        val overlayIds = overlays.map { it.getAttribute("android:id") }.toSet()
        val tabOverlay = overlays.single { it.getAttribute("android:id") == "@+id/tab_list_overlay" }
        val moreOverlay = overlays.single { it.getAttribute("android:id") == "@+id/more_menu_overlay" }
        val automationOverlay = overlays.single { it.getAttribute("android:id") == "@+id/automation_menu_overlay" }

        assertEquals(
            setOf("@+id/tab_list_overlay", "@+id/automation_menu_overlay", "@+id/more_menu_overlay"),
            overlayIds,
        )
        // 两个由浏览器底栏发起的弹框必须共享页面宿主，不能再覆盖底栏。
        assertEquals("@+id/page_container", (tabOverlay.parentNode as Element).getAttribute("android:id"))
        assertEquals(tabOverlay.parentNode, moreOverlay.parentNode)
        // 悬浮球发起的自动化面板仍使用整窗口宿主，不改变原有交互。
        assertEquals("@+id/browser_root", (automationOverlay.parentNode as Element).getAttribute("android:id"))
        overlays.forEach { overlay ->
            val directGroups = List(overlay.childNodes.length) { overlay.childNodes.item(it) }
                .filterIsInstance<Element>()
            assertEquals(1, directGroups.size)
            assertEquals(
                "com.leapsea.aibrowser.ui.bottomsheet.BottomSheetPanel",
                directGroups.single().tagName,
            )
        }
        assertEquals("match_parent", tabPanel.getAttribute("android:layout_width"))
        assertEquals("bottom", tabPanel.getAttribute("android:layout_gravity"))
        assertFalse(tabPanel.hasAttribute("android:background"))
        assertFalse(tabPanel.hasAttribute("android:layout_margin"))
        assertFalse(tabPanel.hasAttribute("android:paddingStart"))
        assertFalse(tabPanel.hasAttribute("android:paddingTop"))
        assertFalse(tabPanel.hasAttribute("android:paddingEnd"))
        assertEquals("12dp", tabPanel.getAttribute("android:paddingBottom"))
        assertFalse(automationPanel.hasAttribute("android:background"))
        assertFalse(automationPanel.hasAttribute("android:layout_margin"))
        assertEquals("16dp", automationPanel.getAttribute("android:paddingBottom"))
        assertFalse(morePanel.hasAttribute("android:background"))
        assertFalse(morePanel.hasAttribute("android:layout_margin"))
        assertFalse(morePanel.hasAttribute("android:paddingStart"))
        assertFalse(morePanel.hasAttribute("android:paddingTop"))
        assertFalse(morePanel.hasAttribute("android:paddingEnd"))
        panels.forEach { assertFalse(it.hasAttribute("android:orientation")) }

        val overlaySource = sourceFile("java/com/leapsea/aibrowser/ui/bottomsheet/BottomSheetOverlay.kt").readText()
        val panelSource = sourceFile("java/com/leapsea/aibrowser/ui/bottomsheet/BottomSheetPanel.kt").readText()
        val padding = elements(resourceFile("values/dimens.xml"), "dimen").single {
            it.getAttribute("name") == "bottom_sheet_panel_padding"
        }
        assertTrue(overlaySource.contains("getChildAt(0) is BottomSheetPanel"))
        assertFalse(overlaySource.contains("R.drawable.bg_bottom_sheet_edge"))
        assertTrue(panelSource.contains("R.drawable.bg_bottom_sheet_edge"))
        assertTrue(panelSource.contains("orientation = VERTICAL"))
        assertTrue(panelSource.contains("setPaddingRelative(padding, padding, padding, paddingBottom)"))
        assertEquals("8dp", padding.textContent.trim())

        val newGroupButton = elements(layout, "LinearLayout").single {
            it.getAttribute("android:id") == "@+id/tab_list_new_group_button"
        }
        // 组件默认贴边；新建分组按钮仍以自身 2dp 横向外边距保持与内容卡片的紧凑分隔。
        assertEquals("44dp", newGroupButton.getAttribute("android:layout_height"))
        assertEquals("12dp", newGroupButton.getAttribute("android:layout_marginTop"))
        assertEquals("2dp", newGroupButton.getAttribute("android:layout_marginHorizontal"))
        val browserSource = sourceFile("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        assertTrue(browserSource.contains("applyPanelTransparency(tabListPanel)"))
        assertTrue(browserSource.contains("applyPanelTransparency(moreMenuPanel)"))
        // 浮球背景投影随自动化 UI 迁入 AutomationUiController。
        val automationSource = sourceFile("java/com/leapsea/aibrowser/ui/browser/AutomationUiController.kt").readText()
        assertTrue(automationSource.contains("ChromeTransparencyPolicy.floatingBallBackgroundColor("))
        assertTrue(browserSource.contains("ChromeTransparencyPolicy.PANEL_BACKGROUND_ALPHA"))
        // 自动化面板只复用外缘 presenter，不在本次三个透明组件中。
        assertFalse(browserSource.contains("applyPanelTransparency(automationMenuPanel)"))
        assertFalse(automationSource.contains("PANEL_BACKGROUND_ALPHA"))
    }

    @Test
    /**
     * 浮层阴影与圆角资源应仅在单点定义，后续皮肤切换按统一参数生效。
     */
    fun `shared floating sheet has all rounded corners`() {
        val shape = elements(resourceFile("drawable/bg_bottom_sheet_floating.xml"), "shape").single()
        val solid = child(shape, "solid")
        val corners = child(shape, "corners")

        assertEquals("@color/bottom_chrome", solid.getAttribute("android:color"))
        assertEquals("18dp", corners.getAttribute("android:radius"))
    }

    /**
     * Edge 偏好必须由同一 presenter 同时投影三个目标面板，避免视觉规则再次分叉。
     * 资源与源代码同时断言，防止只新增 drawable 却遗漏任一个运行时投影。
     */
    @Test
    fun `edge presentation changes every panel exterior while keeping readable padding`() {
        val layout = resourceFile("layout/activity_browser.xml")
        val panels = elements(
            layout,
            "com.leapsea.aibrowser.ui.bottomsheet.BottomSheetPanel",
        )
        val tabPanel = panels.single { it.getAttribute("android:id") == "@+id/tab_list_panel" }
        val automationPanel = panels.single { it.getAttribute("android:id") == "@+id/automation_menu_panel" }
        val morePanel = panels.single { it.getAttribute("android:id") == "@+id/more_menu_panel" }
        val edgeShape = elements(resourceFile("drawable/bg_bottom_sheet_edge.xml"), "shape").single()
        val corners = child(edgeShape, "corners")

        // 基础组件默认贴边；运行时仅在用户关闭贴边设置后才增加悬浮外边距。
        assertFalse(tabPanel.hasAttribute("android:layout_margin"))
        assertFalse(automationPanel.hasAttribute("android:layout_margin"))
        assertFalse(morePanel.hasAttribute("android:layout_margin"))
        assertEquals("12dp", tabPanel.getAttribute("android:paddingBottom"))
        assertEquals("16dp", automationPanel.getAttribute("android:paddingBottom"))
        assertEquals("18dp", corners.getAttribute("android:topLeftRadius"))
        assertEquals("18dp", corners.getAttribute("android:topRightRadius"))
        assertEquals("0dp", corners.getAttribute("android:bottomLeftRadius"))
        assertEquals("0dp", corners.getAttribute("android:bottomRightRadius"))

        val browserSource = sourceFile("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        // 边距可变但 padding 不可变，避免将贴边偏好错误扩展为压缩三个面板内容。
        assertTrue(browserSource.contains("BottomSheetPresentation.apply(tabListPanel, edgeToEdge, dp(12))"))
        assertTrue(browserSource.contains("BottomSheetPresentation.apply(automationMenuPanel, edgeToEdge, dp(12))"))
        assertTrue(browserSource.contains("BottomSheetPresentation.apply(moreMenuPanel, edgeToEdge, dp(12))"))
        assertTrue(
            browserSource.indexOf("BottomSheetPresentation.apply(moreMenuPanel, edgeToEdge, dp(12))") <
                browserSource.lastIndexOf("applyPanelTransparency(moreMenuPanel)"),
        )
        assertTrue(browserSource.contains("applyBottomSheetPresentationSettings()"))

        val presentationSource = sourceFile("java/com/leapsea/aibrowser/ui/bottomsheet/BottomSheetPresentation.kt").readText()
        // presenter 是两种外观资源与四边同步边距的唯一归属，避免任一面板产生独立分支。
        assertTrue(presentationSource.contains("layoutParams.setMargins(outerMargin, outerMargin, outerMargin, outerMargin)"))
        assertTrue(presentationSource.contains("R.drawable.bg_bottom_sheet_edge else R.drawable.bg_bottom_sheet_floating"))
    }

    /**
     * 设置页失败态必须对无障碍服务可见，并在实现层持有防止监听器重入的 guard。
     * 这里锁定静态契约，真实 SharedPreferences 失败分支由运行时集成测试补充验证。
     */
    @Test
    fun `settings exposes an accessible edge bottom sheet switch and error state`() {
        // 贴边底部弹框属于界面外观，开关位于外观分区。
        val settingsLayout = resourceFile("layout/settings_section_appearance.xml")
        val settings = settingsLayout.readText()
        val error = elements(settingsLayout, "TextView").single {
            it.getAttribute("android:id") == "@+id/bottom_sheet_edge_to_edge_error"
        }

        // 保存失败消息在相邻位置播报，防止开关回滚后用户没有可感知的失败原因。
        assertTrue(settings.contains("@+id/bottom_sheet_edge_to_edge_switch"))
        assertTrue(settings.contains("android:minHeight=\"52dp\""))
        assertTrue(settings.contains("@+id/bottom_sheet_edge_to_edge_error"))
        assertTrue(settings.contains("android:accessibilityLiveRegion=\"polite\""))
        assertEquals("?android:attr/colorError", error.getAttribute("android:textColor"))
        assertTrue(settings.contains("android:visibility=\"gone\""))

        // 底部面板贴边开关的绑定已从 SettingsActivity 拆入外观分区绑定器。
        val settingsSource = sourceFile("java/com/leapsea/aibrowser/ui/settings/AppearanceSettingsSection.kt").readText()
        assertTrue(settingsSource.contains("bindingBottomSheetEdgeToEdgeSwitch"))
        assertTrue(settingsSource.contains("bottomSheetEdgeToEdgeError.visibility = View.VISIBLE"))
        assertTrue(settingsSource.contains("bottomSheetPresentationSettingsRepository.load()"))
    }

    @Test
    fun `group header matches the chrome while its clipped card remains surface`() {
        val item = resourceFile("layout/item_tab_group.xml")
        val itemElements = elements(item, "LinearLayout")
        val group = itemElements.single { it.getAttribute("android:id") == "@+id/tab_group_item" }
        val header = itemElements.single { it.getAttribute("android:id") == "@+id/tab_group_header" }
        val card = elements(resourceFile("drawable/bg_tab_group_card.xml"), "shape").single()
        val groupSurface = elements(resourceFile("values/colors.xml"), "color").single {
            it.getAttribute("name") == "bottom_sheet_group_surface"
        }

        assertEquals("@drawable/bg_tab_group_card", group.getAttribute("android:background"))
        assertEquals("@android:color/transparent", header.getAttribute("android:background"))
        assertEquals("@color/bottom_sheet_group_surface", child(card, "solid").getAttribute("android:color"))
        assertEquals("#99FFFFFF", groupSurface.textContent.trim())
        assertEquals("12dp", child(card, "corners").getAttribute("android:radius"))
        assertFalse(resourceFile("drawable/bg_tab_group_card.xml").readText().contains("<stroke"))
        // 分组列表渲染已从 BrowserActivity 拆入 TabPanelController。
        assertTrue(sourceFile("java/com/leapsea/aibrowser/ui/browser/TabPanelController.kt").readText().contains("groupItem.clipToOutline = true"))
        // 父容器 6dp 加分组 2dp；首项顶部也保留 2dp，后续分组仅在顶部增加 6dp。
        val browserSource = sourceFile("java/com/leapsea/aibrowser/ui/browser/TabPanelController.kt").readText()
        assertTrue(browserSource.contains("groups.forEachIndexed { groupIndex, group ->"))
        assertTrue(browserSource.contains("setMargins(dp(2), if (groupIndex == 0) dp(2) else dp(6), dp(2), 0)"))
        // Tab 行只保留 6dp 横向留白；纵向 2dp 间隔由可展开的拖放指示器统一承担。
        assertTrue(browserSource.contains("setMargins(dp(6), 0, dp(6), 0)"))
        assertTrue(Regex("groupTabContainer\\.addView\\(\\s*followingDropIndicator,").containsMatchIn(browserSource))
        val dropIndicatorSource = sourceFile("java/com/leapsea/aibrowser/ui/tabs/TabDropIndicatorView.kt").readText()
        assertTrue(dropIndicatorSource.contains("const val IDLE_HEIGHT_DP = 2"))
        // 滚动区高度交给布局：wrap_content + 权重，溢出时只压缩列表，“新建分组”按钮始终完整显示。
        val browserLayout = resourceFile("layout/activity_browser.xml").readText()
        val scroll = browserLayout.substringAfter("android:id=\"@+id/tab_list_scroll\"").substringBefore(">")
        assertTrue(scroll.contains("android:layout_height=\"wrap_content\""))
        assertTrue(scroll.contains("android:layout_weight=\"1\""))
        assertTrue(scroll.contains("android:scrollbars=\"vertical\""))
        assertTrue(!browserSource.contains("tabListScroll.layoutParams"))
        assertTrue(browserSource.contains("rect.top - dp(6)"))

        val groupTabs = itemElements.single { it.getAttribute("android:id") == "@+id/tab_group_tabs" }
        assertEquals("6dp", groupTabs.getAttribute("android:layout_marginBottom"))
    }

    private fun child(parent: Element, name: String): Element =
        List(parent.childNodes.length) { parent.childNodes.item(it) }
            .filterIsInstance<Element>()
            .single { it.tagName == name }

    private fun elements(file: File, tag: String): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun resourceFile(relativePath: String): File = locate("src/main/res/$relativePath", "app/src/main/res/$relativePath")

    private fun sourceFile(relativePath: String): File = locate("src/main/$relativePath", "app/src/main/$relativePath")

    private fun locate(fromModule: String, fromRepository: String): File =
        listOf(File(fromModule), File(fromRepository)).firstOrNull(File::isFile)
            ?: error("Could not find $fromRepository from ${File(".").absolutePath}")
}
