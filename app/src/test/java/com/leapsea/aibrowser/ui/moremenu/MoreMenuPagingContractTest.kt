package com.leapsea.aibrowser.ui.moremenu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 更多菜单的默认目录改由 raw JSON 管理，XML 只保留分页容器和固定页脚。
 */
class MoreMenuPagingContractTest {
    // 页面内容按 XML 片段判断，避免文本本地化影响工具顺序断言。
    @Test
    fun `raw catalog owns default order while browser layout only keeps a dynamic host`() {
        val layout = layout()
        val raw = layout.readText()
        val catalog = catalog().readText()
        val expected = listOf("bookmarks", "current_bookmark", "downloads", "translation", "share")
        assertTrue(expected.zipWithNext().all { (left, right) ->
            catalog.indexOf("\"id\": \"$left\"") < catalog.indexOf("\"id\": \"$right\"")
        })
        assertTrue(catalog.contains("\"id\": \"desktop_mode\""))
        // 新目录不再把地址栏的刷新动作暴露为底部工具，扫码需在默认目录中可见。
        assertTrue(catalog.contains("\"id\": \"scan\""))
        assertFalse(catalog.contains("\"id\": \"reload\""))
        assertTrue(catalog.contains("\"kind\": \"toggle\""))
        assertTrue(catalog.contains("\"id\": \"settings\"") && catalog.contains("\"required\": true"))
        assertTrue(raw.contains("android:id=\"@+id/more_menu_page_container\""))
        assertFalse(raw.contains("android:id=\"@+id/more_bookmarks_button\""))
        assertFalse(raw.contains("more_exit_button"))
        assertFalse(raw.contains("more_menu_dismiss_button"))
    }

    @Test
    fun `compact indicators are generated from actual page count and hidden for one page`() {
        val layout = layout()
        val frames = elements(layout, "FrameLayout")
        val linearLayouts = elements(layout, "LinearLayout")
        // 更多菜单渲染、分页与桌面模式投影已从 BrowserActivity 拆入 MoreMenuController。
        val browser = source("ui/browser/MoreMenuController.kt")
        val indicatorController = source("ui/moremenu/MoreMenuPageIndicatorController.kt")
        val raw = layout.readText()

        // 页脚自身负责收起高度，只隐藏内层容器会留下 24dp 空白。
        val footer = frames.single { it.getAttribute("android:id") == "@+id/more_menu_page_footer" }
        assertEquals("24dp", footer.getAttribute("android:layout_height"))
        assertEquals("gone", footer.getAttribute("android:visibility"))
        val indicators = linearLayouts.single { it.getAttribute("android:id") == "@+id/more_menu_page_indicators" }
        assertEquals("center", indicators.getAttribute("android:layout_gravity"))
        assertEquals("center_vertical", indicators.getAttribute("android:gravity"))
        assertEquals("24dp", indicators.getAttribute("android:layout_height"))
        // XML 只定义宿主，任何预置圆点都会重新引入固定页数。
        assertEquals(0, indicators.getElementsByTagName("FrameLayout").length)
        assertFalse(raw.contains("more_menu_page_one_dot"))
        assertFalse(raw.contains("more_menu_page_two_dot"))
        assertFalse(raw.contains("more_menu_footer_actions"))
        assertFalse(raw.contains("more_exit_button"))
        assertFalse(raw.contains("more_menu_dismiss_button"))
        assertTrue(browser.contains("findViewById<View>(R.id.more_button).setOnClickListener { toggleMoreMenu() }"))
        assertTrue(browser.contains("if (moreMenuOverlay.isVisible) hideMoreMenu() else showMoreMenu()"))
        // 页容器渲染完成后才能得到真实页数并创建等量点位。
        assertTrue(browser.contains("moreMenuPageIndicatorController.rebuild(moreMenuPageContainer.childCount)"))
        assertTrue(indicatorController.contains("footer.visibility = if (pageCount > 1) View.VISIBLE else View.GONE"))
        assertTrue(indicatorController.contains("repeat(pageCount) { pageIndex ->"))
        assertTrue(indicatorController.contains("setOnClickListener { onPageRequested(pageIndex) }"))
        assertTrue(indicatorController.contains("container.addView("))
        assertTrue(indicatorController.contains("View.generateViewId()"))
        assertTrue(browser.contains("moreMenuPages.setOnScrollChangeListener"))
        // 滑动高亮与点击切页共用通用页码，不再以中点布尔值推导 0/1。
        assertTrue(browser.contains("MoreMenuPagingPolicy.nearestPage("))
        assertTrue(browser.contains("moreMenuPages.moveToPage(0, animated = false)"))
        assertTrue(browser.contains("moreMenuPages.moveToPage(page, animated = true)"))
        assertTrue(browser.contains("if (moreMenuOverlay.isVisible) positionFloatingBallAboveMoreMenu()"))
        assertTrue(browser.contains("R.dimen.floating_ball_more_menu_gap"))
        assertTrue(indicatorController.contains("indicator.visual.backgroundTintList"))
        // 主题切换后圆点仍取当前 appPrimaryColor，页码文案也不得固定为两页。
        // 同一份动态数量也用于 TalkBack 的“第 N 页/共 M 页”描述。
        assertTrue(indicatorController.contains("R.attr.appPrimaryColor"))
        assertTrue(indicatorController.contains("R.string.more_menu_page_description"))
        assertTrue(indicatorController.contains("more_menu_current_page_suffix"))
        // 自定义分页器必须实际替换更多菜单实例，单有类文件不会带来运行时吸附。
        assertEquals(
            1,
            elements(layout, "com.leapsea.aibrowser.ui.moremenu.PagedHorizontalScrollView")
                .count { it.getAttribute("android:id") == "@+id/more_menu_pages" },
        )
        val pager = source("ui/moremenu/PagedHorizontalScrollView.kt")
        assertTrue(pager.contains("override fun onMeasure"))
        assertTrue(pager.contains("minimumSwipeDistancePx"))
        assertTrue(pager.contains("MoreMenuPagingPolicy.targetPage"))
        assertTrue(pager.contains("MotionEvent.ACTION_UP"))
        assertTrue(pager.contains("smoothScrollTo(targetX, 0)"))
        assertTrue(pager.contains("scrollTo(targetX, 0)"))
        assertFalse(pager.contains("visibility ="))
    }

    @Test
    fun `floating ball default anchor clears the more toolbar`() {
        val layout = layout()
        val ball = elements(layout, "TextView").single {
            it.getAttribute("android:id") == "@+id/floating_ball"
        }
        val morePanel = elements(
            layout,
            "com.leapsea.aibrowser.ui.bottomsheet.BottomSheetPanel",
        ).single { it.getAttribute("android:id") == "@+id/more_menu_panel" }
        val pages = elements(
            layout,
            "com.leapsea.aibrowser.ui.moremenu.PagedHorizontalScrollView",
        ).single { it.getAttribute("android:id") == "@+id/more_menu_pages" }
        val dimens = elements(
            locate("src/main/res/values/dimens.xml", "app/src/main/res/values/dimens.xml"),
            "dimen",
        ).associate { it.getAttribute("name") to it.textContent.trim() }

        // 底部留白只属于更多工具面板，不应改变公共 BottomSheetPanel 默认值。
        assertEquals("8dp", morePanel.getAttribute("android:paddingBottom"))
        assertEquals("@dimen/more_toolbar_page_height", pages.getAttribute("android:layout_height"))
        assertEquals("64dp", dimens.getValue("more_toolbar_item_height"))
        assertEquals("128dp", dimens.getValue("more_toolbar_page_height"))
        // 面板增高量必须同步纳入默认锚点，否则悬浮球会与加高后的工具面板重叠。
        assertEquals("@dimen/floating_ball_default_bottom_margin", ball.getAttribute("android:layout_marginBottom"))
        assertEquals("229dp", dimens.getValue("floating_ball_default_bottom_margin"))
        assertEquals("8dp", dimens.getValue("floating_ball_more_menu_gap"))
    }

    @Test
    fun `dynamic renderer keeps five columns two rows and single line buttons`() {
        // 更多菜单渲染、分页与桌面模式投影已从 BrowserActivity 拆入 MoreMenuController。
        val browser = source("ui/browser/MoreMenuController.kt")
        assertTrue(catalog().readText().contains("\"columns\": 5"))
        assertTrue(browser.contains("MORE_TOOLBAR_ROWS = 2"))
        assertTrue(browser.contains("tools.chunked(pageSize)"))
        assertTrue(browser.contains("pageTools.chunked(catalog.columns)"))
        assertTrue(browser.contains("LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)"))
        assertTrue(browser.contains("R.dimen.more_toolbar_item_height"))
        val customButton = source("ui/moremenu/MoreMenuButton.kt")
        val editor = source("ui/moremenu/MoreToolbarEditorView.kt")
        assertTrue(customButton.contains("maxLines = 1"))
        assertTrue(customButton.contains("ellipsize = TextUtils.TruncateAt.END"))
        assertTrue(customButton.contains("topMargin = dp(2)"))
        assertTrue(editor.contains("R.dimen.more_toolbar_item_height"))
        assertTrue(editor.contains("setBackgroundResource(R.drawable.bg_more_toolbar_editor_button)"))
    }

    @Test
    fun `editor uses one tile geometry with distinct enabled and available surfaces`() {
        val background = locate(
            "src/main/res/drawable/bg_more_toolbar_editor_button.xml",
            "app/src/main/res/drawable/bg_more_toolbar_editor_button.xml",
        )
        val items = elements(background, "item")
        fun fill(item: Element): String =
            (item.getElementsByTagName("solid").item(0) as Element).getAttribute("android:color")

        val enabled = items.single {
            it.getAttribute("android:state_checked") == "true" &&
                !it.hasAttribute("android:state_pressed")
        }
        val available = items.last()
        assertEquals("?attr/appPrimaryContainerColor", fill(enabled))
        assertEquals("@color/bottom_chrome", fill(available))

        // 两区只用颜色表达可用状态，内收、圆角和占位完全一致。
        items.forEach { item ->
            val inset = item.getElementsByTagName("inset").item(0) as Element
            val corners = item.getElementsByTagName("corners").item(0) as Element
            assertEquals("4dp", inset.getAttribute("android:insetLeft"))
            assertEquals("4dp", inset.getAttribute("android:insetTop"))
            assertEquals("4dp", inset.getAttribute("android:insetRight"))
            assertEquals("4dp", inset.getAttribute("android:insetBottom"))
            assertEquals("8dp", corners.getAttribute("android:radius"))
        }
    }

    @Test
    fun `desktop toggle projects active tab state without recursive reload`() {
        // 更多菜单渲染、分页与桌面模式投影已从 BrowserActivity 拆入 MoreMenuController。
        val browser = source("ui/browser/MoreMenuController.kt")

        // 打开菜单时先屏蔽 listener 再绑定 checked，用户点击才能写回 TabSessionManager。
        assertTrue(browser.contains("bindingDesktopModeToggle = true"))
        assertTrue(browser.contains("moreToolButtons[MORE_TOOL_DESKTOP_MODE]?.isChecked = tab?.desktopMode == true"))
        assertTrue(browser.contains("bindingDesktopModeToggle = false"))
        assertTrue(browser.contains("MORE_TOOL_DESKTOP_MODE -> setOnCheckedChangeListener"))
        assertTrue(browser.contains("tabManager.setDesktopMode(it, checked)"))
    }

    private fun layout(): File = locate("src/main/res/layout/activity_browser.xml", "app/src/main/res/layout/activity_browser.xml")
    private fun catalog(): File = locate("src/main/res/raw/more_toolbar_catalog.json", "app/src/main/res/raw/more_toolbar_catalog.json")
    // 资源定位兼容 IDE 与 Gradle 的不同工作目录。
    private fun source(path: String): String = locate("src/main/java/com/leapsea/aibrowser/$path", "app/src/main/java/com/leapsea/aibrowser/$path").readText()
    // id 查找限定在 LinearLayout 页面容器，防止同名文本节点造成误匹配。
    private fun element(file: File, id: String): Element = elements(file, "LinearLayout").single { it.getAttribute("android:id") == "@+id/$id" }
    private fun elements(file: File, name: String): List<Element> {
        // DOM 解析仅用于结构断言，不依赖 Android 资源编译产物。
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(name)
        return List(nodes.length) { nodes.item(it) as Element }
    }
    private fun locate(module: String, root: String): File = listOf(File(module), File(root)).firstOrNull(File::isFile) ?: error("Missing $root")
}
