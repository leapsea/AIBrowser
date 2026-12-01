package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class SearchHomeAndChromeContractTest {
    @Test
    fun `home has an icon search button but no selector or local storage`() {
        // 首页不能重新引入 WebView-local 默认值，否则跨 Profile 的应用级选择会漂移。
        val home = resource("assets/home/index.html").readText()
        assertFalse(home.contains("<select"))
        // 下拉引擎 UI 已移到原生候选条，首页不能保留第二个选择入口。
        assertFalse(home.contains("localStorage"))
        assertTrue(home.contains("__SELECTED_SEARCH_ENGINE_ID_JSON__"))
        // JSON token 必须在脚本中赋给 textContent，不能直接作为 HTML 文本节点而留下引号。
        assertFalse(home.contains(">__NO_SEARCH_ENGINES_JSON__<"))
        assertTrue(home.contains("const noSearchEngines = __NO_SEARCH_ENGINES_JSON__;"))
        assertTrue(home.contains("const noDefaultSearchEngine = __NO_DEFAULT_SEARCH_ENGINE_JSON__;"))
        assertTrue(home.contains("searchEmpty.textContent = searchEngines.length ? noDefaultSearchEngine : noSearchEngines;"))
        // 失效默认项和空引擎列表使用相同空态，首页不能依据可排序数组猜测首项。
        assertTrue(home.contains("const engine = searchEngines.find(item => item.id === selectedEngineId);"))
        assertTrue(home.contains("if (!engine) {"))
        assertTrue(home.contains("searchEngines.length ? noDefaultSearchEngine : noSearchEngines"))
        assertFalse(home.contains("searchEngines[0]"))
        // 空引擎时输入框仍可用：网址可直接打开，搜索词由原生提示，与地址栏表现一致。
        assertFalse(home.contains("searchInput.disabled = true"))
        assertTrue(home.contains("viewBox=\"0 0 24 24\""))
    }

    @Test
    fun `home search region keeps a compact shell and dynamic bookmark stage`() {
        val home = resource("assets/home/index.html").readText()
        // 分段读取独立规则，避免共享 reset 选择器意外满足首页布局断言。
        val brandCss = cssRule(home, ".brand")
        val brandMarkCss = cssRule(home, ".brand-mark")
        val shellCss = cssRule(home, ".search-shell")
        val regionCss = cssRule(home, ".search-region")
        val sectionCss = cssRule(home, ".bookmark-section")
        val bookmarkGridCss = cssRule(home, ".bookmark-grid")
        val scrollingCss = cssRule(home, ".bookmark-section--scrolling")
        val inputCss = cssRule(home, ".search-shell input")
        val buttonCss = cssRule(home, ".search-shell button")
        val activeCss = cssRule(home, ".search-shell button:active")
        val disabledCss = cssRule(home, ".search-shell button:disabled")
        val buttonTag = home.substringAfter("<button").substringBefore("</button>")

        // 品牌顶部由搜索基线减去28+68计算，避免另一个 hero padding 重新参与高度分支。
        assertTrue(brandCss.contains("top: calc(var(--home-search-top, 50vh) - 96px);") && brandCss.contains("height: 68px;"))
        assertTrue(brandMarkCss.contains("width: 88px;") && brandMarkCss.contains("height: 68px;") && brandMarkCss.contains("font-size: 42px;"))
        // 40px 搜索框是居中基线，动态脚本不能回退此前较高的输入组件。
        assertTrue(shellCss.contains("height: 40px;") && shellCss.contains("border-radius: 22px;"))
        // region 是表单和空引擎提示的共同坐标系，提示不应再次改变首页主舞台高度。
        assertTrue(regionCss.contains("top: var(--home-search-top, 50vh);") && regionCss.contains("transform: translateX(-50%);"))
        assertTrue(sectionCss.contains("top: calc(var(--home-search-top, 50vh) + 74px);") && sectionCss.contains("position: absolute;"))
        // 宽窄屏均每行五项，列宽仍使用 minmax(0, 1fr) 等分策略。
        assertTrue(bookmarkGridCss.contains("grid-template-columns: repeat(5, minmax(0, 1fr));"))
        assertTrue(home.contains(".bookmark-grid { grid-template-columns: repeat(5, minmax(0, 1fr)); gap: 9px; }"))
        assertFalse(bookmarkGridCss.contains("repeat(4") || bookmarkGridCss.contains("repeat(3"))
        // 文件夹列数由数量的平方根动态注入，不改变首页根收藏的五列策略。
        assertTrue(cssRule(home, ".folder-dialog-grid").contains("repeat(var(--folder-columns, 1)"))
        // 只有 section 自身允许内部滚动，grid 仍是普通网格以保持卡片高度与阅读顺序。
        assertTrue(scrollingCss.contains("max-height: var(--bookmark-scroll-max-height, 0px);") && scrollingCss.contains("overflow-y: auto;"))
        assertTrue(scrollingCss.contains("overflow-x: hidden;") && scrollingCss.contains("touch-action: pan-y;") && scrollingCss.contains("scroll-behavior: auto;"))
        assertTrue(scrollingCss.contains("scrollbar-width: thin;") && home.contains(".bookmark-section--scrolling::-webkit-scrollbar { width: 4px; }"))
        assertFalse(scrollingCss.contains("transition:") || scrollingCss.contains("box-shadow:") || scrollingCss.contains("scrollbar-gutter:"))
        // 文字字号和行高不随容器变矮，避免紧凑框牺牲输入文本的可读性。
        assertTrue(inputCss.contains("font-size: 16px;") && inputCss.contains("line-height: 20px;"))
        assertTrue(inputCss.contains("padding: 0 6px 0 16px;"))
        assertTrue(buttonCss.contains("width: 48px;") && buttonCss.contains("min-width: 48px;"))
        assertTrue(buttonCss.contains("height: 40px;") && buttonCss.contains("align-self: center;"))
        assertTrue(buttonCss.contains("margin: 0 4px 0 0;") && buttonCss.contains("padding: 0;"))
        assertTrue(buttonCss.contains("display: grid;") && buttonCss.contains("place-items: center;"))
        // 搜索动作在输入框内保留独立 12px 圆角状态面，外层搜索框仍是唯一常驻边界。
        assertTrue(buttonCss.contains("border-radius: 12px;") && buttonCss.contains("color: var(--primary);"))
        assertTrue(buttonCss.contains("background: transparent;"))
        assertTrue(activeCss.contains("color: var(--primary-pressed);") && activeCss.contains("background: var(--primary-soft);"))
        assertTrue(disabledCss.contains("opacity: .45;") && disabledCss.contains("background: transparent;"))
        // SVG 继承 currentColor 才能与两种主题状态同步，固定 white 会破坏无背景设计的可见性。
        assertTrue(buttonTag.contains("id=\"search-button\"") && buttonTag.contains("type=\"submit\""))
        assertTrue(buttonTag.contains("aria-label=\"__SEARCH_BUTTON__\""))
        assertTrue(buttonTag.contains("width=\"20\" height=\"20\"") && buttonTag.contains("stroke=\"currentColor\""))
        // 视觉选择器不能改变表单提交入口；首页不自行拼搜索 URL，原文交给原生地址栏的同一套提交逻辑。
        assertTrue(home.contains("document.getElementById('search-form').addEventListener('submit'"))
        val handOff = "window.location.href = `aibrowser://address-bar?q=\${encodeURIComponent(query)}`;"
        // 有效提交必须先让首页 input 失焦，页面跳转后不能继续保留软键盘。
        assertTrue(home.indexOf("searchInput.blur();") in 1 until home.indexOf(handOff))
        assertFalse(home.contains("engine.searchUrlTemplate.split"))
        assertFalse(home.contains("stroke=\"white\"") || buttonCss.contains("background: var(--primary);"))
        assertFalse(shellCss.contains("height: 48px;") || shellCss.contains("height: 56px;"))
        assertTrue(home.contains(".bookmark-card:focus-visible { outline: 2px solid var(--primary); outline-offset: 2px; }"))
        assertTrue(home.contains("id=\"folder-overlay\"") && home.contains("role=\"dialog\""))
        assertTrue(home.contains("function folderPreviewBookmarks(folder, limit = 4)"))
        assertTrue(home.contains("function openFolder(folder, trigger)"))
        val folderIconCss = cssRule(home, ".bookmark-icon--folder")
        assertTrue(folderIconCss.contains("overflow: hidden;") && folderIconCss.contains("border-radius: 10px;"))
        assertFalse(home.contains(".bookmark-icon--folder::before"))
        assertTrue(home.contains("Math.ceil(Math.sqrt(Math.max(1, itemCount)))"))
        assertTrue(home.contains("return Math.min(squareColumns, availableColumns)"))
        // 弹层中心是“从底部向上 1/3”，水平始终居中。
        val folderDialogCss = cssRule(home, ".folder-dialog")
        assertTrue(folderDialogCss.contains("top: 66.6667%;") && folderDialogCss.contains("left: 50%;"))
        assertTrue(folderDialogCss.contains("scale(.28)") && folderDialogCss.contains("transform-origin: var(--folder-origin-x"))
        val folderHeaderCss = cssRule(home, ".folder-dialog-header")
        assertTrue(folderHeaderCss.contains("min-height: 36px;") && folderHeaderCss.contains("padding: 0 6px;"))
        assertFalse(folderHeaderCss.contains("border-bottom"))
        // 返回按钮以 36px 视觉尺寸对齐标题栏，四周 6px 扩展区保持 48px 触控面。
        val folderActionCss = cssRule(home, ".folder-dialog-action")
        assertTrue(folderActionCss.contains("width: 36px;") && folderActionCss.contains("height: 36px;"))
        assertTrue(folderActionCss.contains("border-radius: 10px;"))
        assertTrue(home.contains(".folder-dialog-action::before { content: \"\"; position: absolute; inset: -6px; }"))
        assertTrue(home.contains("viewBox=\"0 0 24 24\" width=\"18\" height=\"18\""))
        // 单项与完整网格均在弹层内整体居中，额外项仍按 DOM 顺序在末行左对齐。
        assertTrue(cssRule(home, ".folder-dialog-grid").contains("justify-content: center;"))
        assertTrue(home.contains("const folderMinimumDialogWidth = 120;"))
        assertTrue(home.contains("Math.max(folderMinimumDialogWidth, contentWidth)"))
        assertTrue(home.contains("folder-dialog--visible") && home.contains("prefers-reduced-motion: reduce"))
        val folderOverlayCss = cssRule(home, ".folder-overlay")
        // 旧内核仍使用半透明遮罩，Chromium WebView 则叠加双前缀毛玻璃滤镜。
        assertTrue(folderOverlayCss.contains("background: rgba(18, 24, 38, .24);"))
        assertTrue(folderOverlayCss.contains("-webkit-backdrop-filter: blur(14px) saturate(120%);"))
        assertTrue(folderOverlayCss.contains("backdrop-filter: blur(14px) saturate(120%);"))
        // 关闭按钮和空目录说明不再占据弹层，遮罩空白区是主要退出路径。
        assertFalse(home.contains("id=\"folder-close\"") || home.contains("id=\"folder-dialog-empty\""))
        assertTrue(home.contains("if (event.target === folderOverlay) closeFolder();"))
    }

    @Test
    fun `home layout script centers then shifts then scrolls without persistent work`() {
        val home = resource("assets/home/index.html").readText()
        val naturalCss = cssRule(home, "body.home--natural-flow .bookmark-section")
        // section 放入 hero 后，绝对舞台可以共享搜索基线；空态仍由 hidden 防止脚本失败时闪现。
        assertTrue(home.contains("<body class=\"home--empty\">") && home.contains("id=\"bookmark-section\" class=\"bookmark-section\" hidden"))
        assertTrue(home.contains("<div class=\"search-region\">") && home.contains("<section id=\"bookmark-section\""))
        assertTrue(home.contains("id=\"bookmark-empty\" class=\"empty\" hidden"))
        // 自然流明确取消 section 的内部裁剪，让极低视口使用浏览器页面滚动。
        assertTrue(naturalCss.contains("position: static;") && naturalCss.contains("max-height: none;") && naturalCss.contains("overflow: visible;"))
        // 公式固定安全边界：搜索高度40、品牌间距28、收藏间距34、最小top120、自然流阈值314。
        assertTrue(home.contains("const centered = (viewport - 40) / 2;") && home.contains("const maxShift = Math.max(0, centered - 120);"))
        assertTrue(home.contains("centered + 40 + 34 + gridHeight + 24 - viewport") && home.contains("const naturalFlow = viewport < 314;"))
        // V-218 同时保留120px最小搜索top和24px底部安全区，是收藏内部窗口而非页面高度。
        assertTrue(home.contains("const maxHeight = Math.max(0, viewport - 218);"))
        assertTrue(home.contains("window.visualViewport ? window.visualViewport.height : window.innerHeight") && home.contains("window.visualViewport.addEventListener('resize', scheduleHomeLayout)"))
        assertTrue(home.contains("new ResizeObserver(scheduleHomeLayout).observe(grid)") && home.contains("window.requestAnimationFrame(layoutHome)"))
        // 三项变量和两个布局 class 构成 instrumentation 的异步就绪边界，不能退化为只等卡片插入。
        assertTrue(home.contains("--home-viewport-height") && home.contains("--home-search-top") && home.contains("--bookmark-scroll-max-height"))
        assertTrue(home.contains("classList.toggle('home--natural-flow', naturalFlow)") && home.contains("classList.toggle('bookmark-section--scrolling', !naturalFlow && scrolling)"))
        // 仅恢复已存在的 section 位置，并在已聚焦卡片离开可见区域时执行 nearest 对齐。
        assertTrue(home.contains("bookmarkSection.scrollTop") && home.contains("scrollIntoView({ block: 'nearest', inline: 'nearest', behavior: 'auto' })"))
        assertFalse(home.contains("setInterval(") || home.contains("setTimeout(") || home.contains("localStorage") || home.contains("sessionStorage"))
    }

    @Test
    fun `home hero keeps one brand search region and bookmark section as direct children`() {
        val home = resource("assets/home/index.html").readText()
        // 将 void element 规范成 XML 形式后解析，直接验证层级而不是让重复 closing tag 被字符串包含检查掩盖。
        val document = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(homeAsStructuralXml(home))
        val hero = elements(document, "div").single { it.getAttribute("class") == "hero" }
        val children = childElements(hero)

        // 三个直接子节点共享首页舞台：品牌、搜索区域、收藏 section 均不能被意外移出 hero。
        assertEquals(listOf("header", "div", "section"), children.map { it.tagName })
        assertEquals("brand", children[0].getAttribute("class"))
        assertEquals("search-region", children[1].getAttribute("class"))
        assertEquals("bookmark-section", children[2].getAttribute("class"))
        assertEquals("bookmark-section", children[2].getAttribute("id"))
    }

    @Test
    fun `search candidate chrome keeps frozen dimensions and hides toolbar divider in search state`() {
        // XML 是固定容器尺寸的事实来源；动态候选项尺寸由纯测量逻辑覆盖。
        // 解析资源而非匹配 Activity 源码字符串，避免重构实现细节时丢失真实布局契约。
        val layout = resource("res/layout/activity_browser.xml")
        val scroll = elements(layout, "HorizontalScrollView").single {
            it.getAttribute("android:id") == "@+id/search_engine_tabs"
        }
        val container = elements(layout, "LinearLayout").single {
            it.getAttribute("android:id") == "@+id/search_engine_tabs_container"
        }
        assertEquals("44dp", scroll.getAttribute("android:layout_height"))
        // 外侧留白属于候选条，不得改成按钮文字的内部 padding。
        assertEquals("8dp", container.getAttribute("android:paddingHorizontal"))
    }

    @Test
    fun `address bar search icon stays close to the right edge`() {
        val layout = resource("res/layout/activity_browser.xml")
        val goButton = elements(layout, "com.leapsea.aibrowser.ui.CenteredIconImageButton").single {
            it.getAttribute("android:id") == "@+id/go_button"
        }

        assertEquals("4dp", goButton.getAttribute("android:paddingEnd"))
    }

    @Test
    fun `launcher adaptive icon fills the visible area with the original artwork`() {
        // 前景沿用 ic_app 原稿并缩放到 72/108，地球外圆贴合可见区域；旧式图标会被 Launcher 缩进白色底板。
        val manifest = resource("AndroidManifest.xml").readText()
        assertTrue(manifest.contains("android:icon=\"@mipmap/ic_launcher\""))
        assertTrue(manifest.contains("android:roundIcon=\"@mipmap/ic_launcher_round\""))
        listOf("ic_launcher.xml", "ic_launcher_round.xml").forEach { name ->
            val adaptive = resource("res/mipmap-anydpi-v26/$name").readText()
            assertTrue(adaptive.contains("<background android:drawable=\"@color/launcher_background\""))
            assertTrue(adaptive.contains("<foreground android:drawable=\"@drawable/ic_launcher_foreground\""))
        }
        val foreground = resource("res/drawable/ic_launcher_foreground.xml")
        assertEquals("108dp", elements(foreground, "vector").single().getAttribute("android:width"))
        val core = elements(foreground, "group").single { it.getAttribute("android:name") == "launcher_icon_core" }
        assertEquals("54", core.getAttribute("android:pivotX"))
        assertEquals(0.6f, core.getAttribute("android:scaleX").toFloat(), 0.001f)
        val foregroundPaths = elements(foreground, "path").map { it.getAttribute("android:pathData") }
        assertEquals(4, foregroundPaths.size)
    }

    @Test
    fun `notification small icon is monochrome`() {
        // 通知小图标只取 alpha 通道，全彩图标会变成白色色块。
        val service = resource("java/com/leapsea/aibrowser/service/AutomationKeepAliveService.kt").readText()
        assertTrue(service.contains(".setSmallIcon(R.drawable.ic_stat_automation)"))
        val stat = resource("res/drawable/ic_stat_automation.xml")
        assertEquals(setOf("#FFFFFFFF"), elements(stat, "path").map { it.getAttribute("android:fillColor") }.toSet())
    }

    @Test
    fun `address bar submission clears native input focus before navigation`() {
        val browser = resource("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()
        val action = browser.substringAfter("private fun executeAddressBarAction(").substringBefore("private fun executeSearch")
        val focusHelper = browser.substringAfter("private fun clearAddressBarFocusAndHideKeyboard()").substringBefore("private fun encodeFavicon")

        // Disabled 保留编辑态；GO、SEARCH 与 RELOAD 共用有效提交后的清焦点入口。
        val disabledGuard = "if (action == AddressBarActionPolicy.Action.DISABLED) return"
        assertTrue(action.contains(disabledGuard) && action.contains("clearAddressBarFocusAndHideKeyboard()"))
        assertTrue(action.indexOf(disabledGuard) < action.indexOf("clearAddressBarFocusAndHideKeyboard()"))
        assertTrue(focusHelper.contains("urlInput.clearFocus()"))
        assertTrue(focusHelper.contains("hideSoftInputFromWindow(token, 0)"))
    }

    private fun elements(file: File, tag: String): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun elements(document: org.w3c.dom.Document, tag: String): List<Element> {
        // 同一解析快照供 hero 查询复用，避免重新读取文件后掩盖结构转换步骤的错误。
        val nodes = document.getElementsByTagName(tag)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun childElements(parent: Element): List<Element> =
        // 只保留直接 element child，孙节点 form/grid 不能误算为首页舞台层级。
        generateSequence(parent.firstChild) { it.nextSibling }
            .filter { it.nodeType == org.w3c.dom.Node.ELEMENT_NODE }
            .map { it as Element }
            .toList()

    private fun homeAsStructuralXml(home: String): java.io.ByteArrayInputStream {
        // script 含 JavaScript 的 && 等非 XML 文本，结构断言只需解析 DOM 壳而无需执行脚本。
        val withoutScript = home
            .replace(Regex("<!doctype html>", RegexOption.IGNORE_CASE), "")
            .replace(Regex("<script>[\\s\\S]*?</script>"), "")
            // HTML boolean attribute 没有值；为 XML 结构解析补全值而不修改生产语义。
            .replace(Regex("\\bhidden(?=[\\s>])"), "hidden=\"hidden\"")
        // HTML void 元素补全自闭合形式，保持生产 asset 仍为正常 HTML 而不要求改成 XHTML。
        val xml = withoutScript.replace(Regex("<(meta|input)([^>]*?)(?<!/)>", RegexOption.IGNORE_CASE)) {
            "<${it.groupValues[1]}${it.groupValues[2]} />"
        }
        return java.io.ByteArrayInputStream(xml.toByteArray(Charsets.UTF_8))
    }

    /**
     * selector 必须独占一整行，避免 `.hero` 被 `body.home--empty .hero` 或组合 selector 假命中。
     */
    private fun cssRule(home: String, selector: String): String {
        val opening = Regex("(?m)^\\s*${Regex.escape(selector)}\\s*\\{").findAll(home)
            // 多行 `.input,` / `.button {` 的第二行不是独立规则，必须继续寻找 standalone selector。
            .firstOrNull { match -> !isGroupedSelectorContinuation(home, match.range.first) }
            ?: error("Could not find exact CSS rule for selector '$selector'")
        val closing = home.indexOf('}', opening.range.last + 1)
        check(closing >= 0) { "Could not find closing brace for CSS selector '$selector'" }
        return home.substring(opening.range.first, closing + 1)
    }

    private fun isGroupedSelectorContinuation(home: String, selectorStart: Int): Boolean {
        val precedingSelectorLine = home.substring(0, selectorStart)
            .lineSequence()
            .lastOrNull { it.isNotBlank() }
            ?.trimEnd()
        return precedingSelectorLine?.endsWith(',') == true
    }

    // 测试可从 app 模块或仓库根执行，避免验证位置影响资源契约。
    private fun resource(relative: String): File = locate("src/main/$relative", "app/src/main/$relative")
    private fun locate(module: String, repository: String): File =
        listOf(File(module), File(repository)).firstOrNull(File::isFile) ?: error("Missing $repository")
}
