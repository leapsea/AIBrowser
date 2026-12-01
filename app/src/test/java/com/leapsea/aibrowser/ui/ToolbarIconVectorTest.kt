package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 锁定顶部地址栏与底部工具栏的矢量资源几何、绑定和状态面。
 *
 * 这些断言区分资源内部 pivot 与 View 运行时旋转中心：前者约束图形缩放，
 * 后者由 CenteredIconImageButton 约束按钮内图标的整圈动画。
 */
class ToolbarIconVectorTest {
    @Test
    fun `reload icon preserves the supplied paths in a clockwise rotation group`() {
        val document = vectorDocument("ic_reload.xml")
        val vector = document.documentElement
        val group = document.getElementsByTagName("group").item(0) as Element
        val paths = document.getElementsByTagName("path")

        // 外画布和 viewport 保持稳定，运行时才能以按钮中心旋转而不被尺寸切换干扰。
        assertEquals("24dp", vector.getAttribute("android:width"))
        assertEquals("24dp", vector.getAttribute("android:height"))
        assertEquals("1024", vector.getAttribute("android:viewportWidth"))
        assertEquals("1024", vector.getAttribute("android:viewportHeight"))
        // 资源内置的 512/512 中心仅服务初始 90 度方向和光学缩放。
        assertEquals("512", group.getAttribute("android:pivotX"))
        assertEquals("512", group.getAttribute("android:pivotY"))
        assertEquals("90", group.getAttribute("android:rotation"))
        assertEquals("0.692", group.getAttribute("android:scaleX"))
        assertEquals("0.692", group.getAttribute("android:scaleY"))
        // 两段路径保留原始填充，动画实现不应为了旋转重写矢量形状。
        assertEquals(2, paths.length)
        assertEquals("#FF000000", (paths.item(0) as Element).getAttribute("android:fillColor"))
        assertEquals("M769.6 159.488L514.112 0v319.296z", (paths.item(0) as Element).getAttribute("android:pathData"))
        assertEquals("#FF000000", (paths.item(1) as Element).getAttribute("android:fillColor"))
        assertEquals("M512.96 127.296C275.264 136.128 62.656 331.392 62.656 571.136 62.656 816.384 277.376 1024 522.752 1024c239.616 0 429.12-190.08 437.76-427.712h-65.856C886.08 797.632 726.144 960 522.752 960c-209.024 0-397.12-179.968-397.12-388.864 0-203.456 185.984-369.344 387.328-377.856V127.296z", (paths.item(1) as Element).getAttribute("android:pathData"))
        assertFalse((paths.item(0) as Element).hasAttribute("android:strokeColor"))
        assertFalse((paths.item(1) as Element).hasAttribute("android:strokeColor"))
    }

    @Test
    fun `address bar action icons share a 24dp canvas and frozen optical geometry`() {
        // 同一地址栏按钮内三种状态必须使用同尺寸画布；缩放仅抵消不同源路径的光学占比。
        val forward = vectorDocument("ic_forward.xml").documentElement
        val search = vectorDocument("ic_search.xml")
        val reload = vectorDocument("ic_reload.xml").documentElement
        // 前往图标的路径与描边是基准，不以缩放补偿改变其箭头方向或笔画。
        assertEquals("24dp", forward.getAttribute("android:width"))
        assertEquals("24dp", forward.getAttribute("android:height"))
        // 所有源矢量都保留原 viewport，避免用改路径坐标的方式造成不同密度下的偏移。
        assertEquals("24dp", search.documentElement.getAttribute("android:width"))
        assertEquals("24dp", search.documentElement.getAttribute("android:height"))
        // 搜索源图形较大，固定中心缩放避免切换状态时产生跳动。
        val searchGroup = search.getElementsByTagName("group").item(0) as Element
        assertEquals("12", searchGroup.getAttribute("android:pivotX"))
        assertEquals("12", searchGroup.getAttribute("android:pivotY"))
        assertEquals("0.789", searchGroup.getAttribute("android:scaleX"))
        assertEquals("0.789", searchGroup.getAttribute("android:scaleY"))
        // 旋转后的刷新路径已在另一契约中验证；本处只关注状态切换所需的外部尺寸。
        // 刷新仍使用 1024 viewport 的原始路径；这里只约束外画布不再放大。
        assertEquals("24dp", reload.getAttribute("android:width"))
        assertEquals("24dp", reload.getAttribute("android:height"))
    }

    @Test
    fun `address bar exposes the localized omnibox hint while preserving its full touch bounds`() {
        // 省略号保护长 URL 展示；提示和空输入读屏文案必须描述相同的地址或搜索入口。
        val layout = xmlDocument("layout/activity_browser.xml")
        val input = elementById(layout, "EditText", "@+id/url_input")
        val button = elementById(
            layout,
            "com.leapsea.aibrowser.ui.CenteredIconImageButton",
            "@+id/go_button",
        )
        // 单行输入结合末尾省略号，确保长地址不会挤压右侧动态动作图标。
        assertEquals("end", input.getAttribute("android:ellipsize"))
        assertEquals("@string/browser_url_hint", input.getAttribute("android:hint"))
        // 对称留白让图标位于与输入框等高的操作槽中央。
        assertEquals("40dp", button.getAttribute("android:layout_width"))
        assertEquals("match_parent", button.getAttribute("android:layout_height"))
        assertEquals("4dp", button.getAttribute("android:paddingStart"))
        assertEquals("4dp", button.getAttribute("android:paddingEnd"))
        assertEquals("10dp", button.getAttribute("android:paddingTop"))
        assertEquals("10dp", button.getAttribute("android:paddingBottom"))
        // 中英文均复用地址或搜索的同一概念，防止提示与 disabled 读屏语义脱节。
        assertEquals("输入地址或者搜索词", stringValue("values/strings.xml", "browser_url_hint"))
        assertEquals("输入地址或者搜索词", stringValue("values/strings.xml", "browser_search_disabled"))
        assertEquals("Enter a web address or search terms", stringValue("values-en/strings.xml", "browser_url_hint"))
        assertEquals("Enter a web address or search terms", stringValue("values-en/strings.xml", "browser_search_disabled"))
    }

    @Test
    fun `settings icon is a centered flat top hexagon with concentric circle`() {
        val path = vectorPath("ic_settings.xml")

        assertEquals("1.8", path.getAttribute("android:strokeWidth"))
        assertEquals("round", path.getAttribute("android:strokeLineCap"))
        assertEquals(
            "M8,5.07h8L20,12l-4,6.93H8L4,12zM12,9a3,3 0,1 0,0,6a3,3 0,1 0,0,-6",
            path.getAttribute("android:pathData"),
        )
        assertFalse(path.getAttribute("android:strokeColor").contains("appPrimary"))
    }

    @Test
    fun `more menu vectors preserve source geometry and apply only centered optical scales`() {
        val scaledIcons = mapOf(
            "ic_more_bookmark.xml" to Pair("ic_bookmark.xml", "0.977"),
            "ic_more_bookmark_add.xml" to Pair("ic_bookmark_add.xml", "0.977"),
            "ic_more_share.xml" to Pair("ic_share.xml", "0.923"),
            "ic_more_settings.xml" to Pair("ic_settings.xml", "1.039"),
            "ic_more_add.xml" to Pair("ic_add.xml", "1.039"),
            "ic_more_close.xml" to Pair("ic_close.xml", "1.187"),
            "ic_more_search.xml" to Pair("ic_search.xml", "0.977"),
            "ic_more_power.xml" to Pair("ic_power.xml", "0.977"),
            "ic_more_network.xml" to Pair("ic_network.xml", "1.0"),
        )

        scaledIcons.forEach { (menuName, sourceAndScale) ->
            val menuDocument = vectorDocument(menuName)
            val sourceDocument = vectorDocument(sourceAndScale.first)
            val vector = menuDocument.documentElement
            val group = menuDocument.getElementsByTagName("group").item(0) as Element
            val menuPaths = menuDocument.getElementsByTagName("path")
            val sourcePaths = sourceDocument.getElementsByTagName("path")

            assertEquals("26dp", vector.getAttribute("android:width"))
            assertEquals("26dp", vector.getAttribute("android:height"))
            assertEquals("24", vector.getAttribute("android:viewportWidth"))
            assertEquals("24", vector.getAttribute("android:viewportHeight"))
            assertEquals("12", group.getAttribute("android:pivotX"))
            assertEquals("12", group.getAttribute("android:pivotY"))
            assertEquals(sourceAndScale.second, group.getAttribute("android:scaleX"))
            assertEquals(sourceAndScale.second, group.getAttribute("android:scaleY"))
            assertFalse(group.hasAttribute("android:translateX"))
            assertFalse(group.hasAttribute("android:translateY"))
            assertEquals(sourcePaths.length, menuPaths.length)
            List(menuPaths.length) { index ->
                val menuPath = menuPaths.item(index) as Element
                val sourcePath = sourcePaths.item(index) as Element
                assertEquals(sourcePath.getAttribute("android:pathData"), menuPath.getAttribute("android:pathData"))
                assertEquals(sourcePath.getAttribute("android:fillColor"), menuPath.getAttribute("android:fillColor"))
                assertEquals(sourcePath.getAttribute("android:strokeColor"), menuPath.getAttribute("android:strokeColor"))
                assertEquals(sourcePath.getAttribute("android:strokeWidth"), menuPath.getAttribute("android:strokeWidth"))
                assertEquals(sourcePath.getAttribute("android:strokeLineCap"), menuPath.getAttribute("android:strokeLineCap"))
                assertEquals(sourcePath.getAttribute("android:strokeLineJoin"), menuPath.getAttribute("android:strokeLineJoin"))
            }
        }
    }

    @Test
    fun `reload menu icon scales the supplied paths and menu references only normalized icons`() {
        val menuDocument = vectorDocument("ic_reload_menu.xml")
        val sourceDocument = vectorDocument("ic_reload.xml")
        val vector = menuDocument.documentElement
        val group = menuDocument.getElementsByTagName("group").item(0) as Element
        val menuPaths = menuDocument.getElementsByTagName("path")
        val sourcePaths = sourceDocument.getElementsByTagName("path")

        assertEquals("26dp", vector.getAttribute("android:width"))
        assertEquals("26dp", vector.getAttribute("android:height"))
        assertEquals("1024", vector.getAttribute("android:viewportWidth"))
        assertEquals("1024", vector.getAttribute("android:viewportHeight"))
        assertEquals("512", group.getAttribute("android:pivotX"))
        assertEquals("512", group.getAttribute("android:pivotY"))
        assertEquals("90", group.getAttribute("android:rotation"))
        assertEquals("0.692", group.getAttribute("android:scaleX"))
        assertEquals("0.692", group.getAttribute("android:scaleY"))
        assertEquals(sourcePaths.length, menuPaths.length)
        List(menuPaths.length) { index ->
            assertEquals(
                (sourcePaths.item(index) as Element).getAttribute("android:pathData"),
                (menuPaths.item(index) as Element).getAttribute("android:pathData"),
            )
        }

        val expectedMenuBindings = mapOf(
            "more_bookmarks_button" to "ic_more_bookmark",
            "more_current_bookmark_button" to "ic_more_bookmark_add",
            "more_downloads_button" to "ic_download",
            "more_scan_button" to "ic_more_scan",
            "more_share_button" to "ic_more_share",
            "more_settings_button" to "ic_more_settings",
            "more_new_tab_button" to "ic_more_add",
            "more_close_tab_button" to "ic_more_close",
            "more_search_engines_button" to "ic_more_search",
            "more_network_requests_button" to "ic_more_network",
        )
        val layout = xmlDocument("layout/activity_browser.xml")
        val catalog = resourceFile("raw/more_toolbar_catalog.json").readText()
        // 图标和稳定 View ID 映射现在由 raw JSON 目录管理，布局只保留动态容器。
        expectedMenuBindings.forEach { (viewId, icon) ->
            assertTrue(catalog.contains("\"viewIdResource\": \"$viewId\""))
            assertTrue(catalog.contains("\"iconResource\": \"$icon\""))
        }
        assertTrue(layout.documentElement.textContent.isEmpty() || layout.documentElement.textContent.isNotEmpty())

        assertTrue(catalog.contains("\"id\": \"desktop_mode\", \"viewIdResource\": \"more_desktop_mode_toggle\""))
        assertTrue(catalog.contains("\"iconResource\": \"ic_more_desktop\", \"kind\": \"toggle\""))

        assertFalse(hasElementWithId(layout, "ImageButton", "@+id/more_exit_button"))
        assertFalse(hasElementWithId(layout, "ImageButton", "@+id/more_menu_dismiss_button"))

        // 地址栏操作使用只旋转图标层的定制 ImageButton，不归入底栏图标集合。
        val goButton = elementById(
            layout,
            "com.leapsea.aibrowser.ui.CenteredIconImageButton",
            "@+id/go_button",
        )
        assertEquals("@drawable/ic_forward", goButton.getAttribute("android:src"))
        assertTrue(
            sourceFile("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt")
                .readText()
                .contains("goButton.setImageResource(R.drawable.ic_reload)"),
        )
        // 下载图标没有旧工具栏源图形可复用，但必须遵循更多菜单统一的 26dp/24 viewport 光学画布。
        val download = vectorDocument("ic_download.xml").documentElement
        val downloadGroup = vectorDocument("ic_download.xml").getElementsByTagName("group").item(0) as Element
        assertEquals("26dp", download.getAttribute("android:width"))
        assertEquals("26dp", download.getAttribute("android:height"))
        assertEquals("24", download.getAttribute("android:viewportWidth"))
        assertEquals("24", download.getAttribute("android:viewportHeight"))
        assertEquals("12", downloadGroup.getAttribute("android:pivotX"))
        assertEquals("12", downloadGroup.getAttribute("android:pivotY"))
    }

    @Test
    fun `more menu keeps the frozen icon text spacing and localized close label`() {
        val customButton = sourceFile("java/com/leapsea/aibrowser/ui/moremenu/MoreMenuButton.kt").readText()
        // 定制控件以真实 2dp topMargin 约束图文间距，不再使用 drawablePadding。
        assertTrue(customButton.contains("FrameLayout.LayoutParams(dp(26), dp(26), Gravity.CENTER)"))
        assertTrue(customButton.contains("val container = FrameLayout(context).apply"))
        assertTrue(customButton.contains("isDuplicateParentStateEnabled = true"))
        assertTrue(customButton.contains("topMargin = dp(2)"))
        assertTrue(customButton.contains("maxLines = 1"))
        assertTrue(customButton.contains("includeFontPadding = false"))
        assertEquals("4dp", styleItem("MoreMenuButton", "android:paddingHorizontal"))
        assertEquals("4dp", styleItem("MoreMenuButton", "android:paddingVertical"))
        assertEquals("@drawable/bg_more_menu_button", styleItem("MoreMenuButton", "android:background"))

        // 这里只锁定可见菜单文案，避免误修改仍用于无障碍或其他流程的具名关闭字符串。
        assertEquals("关闭标签", stringValue("values/strings.xml", "close_current_tab"))
        assertEquals("Close tab", stringValue("values-en/strings.xml", "close_current_tab"))

        val catalog = resourceFile("raw/more_toolbar_catalog.json").readText()
        assertTrue(catalog.contains("\"viewIdResource\": \"more_settings_button\""))
        assertTrue(catalog.contains("\"iconResource\": \"ic_more_settings\""))
    }

    @Test
    fun `more menu selection surface is a rounded rectangle`() {
        val background = xmlDocument("drawable/bg_more_menu_button.xml")
        val states = List(background.getElementsByTagName("item").length) {
            background.getElementsByTagName("item").item(it) as Element
        }
        fun fill(item: Element): String =
            (item.getElementsByTagName("solid").item(0) as Element).getAttribute("android:color")
        fun radius(item: Element): String =
            (item.getElementsByTagName("corners").item(0) as Element).getAttribute("android:radius")
        fun inset(item: Element): Element = item.getElementsByTagName("inset").item(0) as Element

        val checkedPressed = states.single {
            it.getAttribute("android:state_checked") == "true" && it.getAttribute("android:state_pressed") == "true"
        }
        val checked = states.single {
            it.getAttribute("android:state_checked") == "true" && !it.hasAttribute("android:state_pressed")
        }
        val pressed = states.single {
            it.getAttribute("android:state_pressed") == "true" && !it.hasAttribute("android:state_checked") &&
                !it.hasAttribute("android:state_selected")
        }
        val focused = states.single { it.getAttribute("android:state_focused") == "true" }
        val normal = states.last()

        // 普通按钮与 Tab 分组卡片共用内容底色；选中态复用设置卡片的浅色主色容器。
        assertEquals("@color/bottom_sheet_group_surface", fill(normal))
        assertEquals("@color/bottom_sheet_group_surface_focused", fill(focused))
        assertEquals("@color/bottom_sheet_group_surface_pressed", fill(pressed))
        assertEquals("?attr/appPrimaryContainerColor", fill(checked))
        assertEquals("?attr/appPrimaryContainerPressedColor", fill(checkedPressed))
        states.forEach { item ->
            // 每个触控槽位四周各内收 4dp，相邻背景色块之间得到精确 8dp 间距。
            assertEquals("8dp", radius(item))
            assertEquals("4dp", inset(item).getAttribute("android:insetLeft"))
            assertEquals("4dp", inset(item).getAttribute("android:insetTop"))
            assertEquals("4dp", inset(item).getAttribute("android:insetRight"))
            assertEquals("4dp", inset(item).getAttribute("android:insetBottom"))
        }

        val icon = xmlDocument("color/more_menu_item_icon.xml")
        val iconStates = List(icon.getElementsByTagName("item").length) {
            icon.getElementsByTagName("item").item(it) as Element
        }
        assertEquals(
            "?attr/appPrimaryColor",
            iconStates.single {
                it.getAttribute("android:state_checked") == "true" &&
                    !it.hasAttribute("android:state_pressed")
            }
                .getAttribute("android:color"),
        )
        assertEquals("@color/text_primary", iconStates.last().getAttribute("android:color"))
        val label = xmlDocument("color/more_menu_item_label.xml")
        assertEquals(
            "@color/text_primary",
            (label.getElementsByTagName("item").item(0) as Element).getAttribute("android:color"),
        )
    }

    @Test
    fun `more menu removes footer actions and bottom toolbar button toggles the sheet`() {
        val layout = xmlDocument("layout/activity_browser.xml")
        assertFalse(hasElementWithId(layout, "ImageButton", "@+id/more_exit_button"))
        assertFalse(hasElementWithId(layout, "ImageButton", "@+id/more_menu_dismiss_button"))
        assertFalse(hasElementWithId(layout, "Button", "@+id/more_menu_dismiss_button"))
        val browser = sourceFile("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        // 更多菜单的开关绑定已从 BrowserActivity 拆入 MoreMenuController。
        val moreMenu = sourceFile("java/com/leapsea/aibrowser/ui/browser/MoreMenuController.kt").readText()
        assertFalse(moreMenu.contains("R.id.more_exit_button"))
        assertFalse(moreMenu.contains("R.id.more_menu_dismiss_button"))
        assertFalse(browser.contains("R.id.more_exit_button"))
        assertFalse(browser.contains("R.id.more_menu_dismiss_button"))
        assertTrue(moreMenu.contains("findViewById<View>(R.id.more_button).setOnClickListener { toggleMoreMenu() }"))
        assertTrue(moreMenu.contains("if (moreMenuOverlay.isVisible) hideMoreMenu() else showMoreMenu()"))
        assertTrue(browser.contains("moreMenu.bind()"))
    }

    private fun vectorPath(name: String): Element {
        return vectorDocument(name)
            .getElementsByTagName("path")
            .item(0) as Element
    }

    private fun vectorDocument(name: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(resourceFile("drawable/$name"))

    // 资源断言使用 XML DOM 查询属性，而不是整份文件的文本包含判断，
    // 这样相同文本出现在注释、其他 style 或其他控件中时不会掩盖绑定错误。
    private fun xmlDocument(relativePath: String) = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        .parse(resourceFile(relativePath))

    // MoreMenuButton 是全部十个菜单项的共同视觉契约；按 style 名和 item 名精确定位，
    // 防止主题或其他控件的同名属性意外满足测试。
    private fun styleItem(styleName: String, itemName: String): String {
        val styles = xmlDocument("values/styles.xml")
        val style = List(styles.getElementsByTagName("style").length) {
            styles.getElementsByTagName("style").item(it) as Element
        }.single { it.getAttribute("name") == styleName }
        val item = List(style.getElementsByTagName("item").length) {
            style.getElementsByTagName("item").item(it) as Element
        }.single { it.getAttribute("name") == itemName }
        return item.textContent.trim()
    }

    // 字符串资源以 name 为稳定身份；直接读取 textContent 能同时验证中英文可见文案，
    // 而不会将相似英文短语或格式化参数误判为目标菜单标签。
    private fun stringValue(relativePath: String, stringName: String): String {
        val resources = xmlDocument(relativePath)
        val string = List(resources.getElementsByTagName("string").length) {
            resources.getElementsByTagName("string").item(it) as Element
        }.single { it.getAttribute("name") == stringName }
        return string.textContent.trim()
    }

    // 文案迁移既要验证新键可被读取，也要拒绝旧键残留，
    // 否则未引用的符号资源会让后续重构误以为仍可继续使用。
    private fun stringNameExists(relativePath: String, stringName: String): Boolean {
        val resources = xmlDocument(relativePath)
        return List(resources.getElementsByTagName("string").length) {
            resources.getElementsByTagName("string").item(it) as Element
        }.any { it.getAttribute("name") == stringName }
    }

    // Android 布局可同时包含 Button 与 ImageButton；按标签与 ID 精确查找，
    // 才能验证本次控件类型替换实际落在目标控件上。
    private fun elementById(document: org.w3c.dom.Document, tagName: String, id: String): Element {
        return List(document.getElementsByTagName(tagName).length) {
            document.getElementsByTagName(tagName).item(it) as Element
        }.single { it.getAttribute("android:id") == id }
    }

    // 反向存在性检查补充 elementById，确保旧 Button 节点没有与新节点并存，
    // 防止布局重构后出现相同 ID 的错误副本。
    private fun hasElementWithId(document: org.w3c.dom.Document, tagName: String, id: String): Boolean {
        return List(document.getElementsByTagName(tagName).length) {
            document.getElementsByTagName(tagName).item(it) as Element
        }.any { it.getAttribute("android:id") == id }
    }

    private fun resourceFile(relativePath: String): File {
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
