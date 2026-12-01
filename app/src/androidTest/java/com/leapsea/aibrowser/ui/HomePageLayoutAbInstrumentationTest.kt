package com.leapsea.aibrowser.ui

import android.content.Intent
import android.os.SystemClock
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import com.leapsea.aibrowser.data.home.HomePageDocument
import com.leapsea.aibrowser.domain.bookmarks.Bookmark
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeSnapshot
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.theme.ThemeColorScheme
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * 内置首页的 A/B 布局验收。debug-only 宿主不创建 AppGraph，测试 WebView 因而不会读取 Tab、
 * Profile、Cookie 或用户收藏；它只装载由 [HomePageDocument] 和固定数据合成的本地文档。
 */
class HomePageLayoutAbInstrumentationTest {

    private lateinit var host: HomePageLayoutTestHostActivity
    private lateinit var webView: WebView
    // 每次 loadData 使用不同代号，防止 WebView 重载竞争让旧页面满足新的数量断言。
    private var generation = 0

    // 统一经 Instrumentation 进入主线程，避免测试线程直接触碰 WebView 生命周期。
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    /**
     * 使用 debug-only 空容器启动同进程 WebView；它没有设置页和业务初始化路径，
     * 因而不会让被测页面的几何结果间接依赖设备上的任何用户状态。
     */
    @Before
    fun launchIsolatedWebViewHost() {
        host = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, HomePageLayoutTestHostActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        ) as HomePageLayoutTestHostActivity
        onMain {
            // Host 只提供 FrameLayout；WebView 从不接入 BrowserActivity 的 Tab 容器。
            webView = WebView(host).apply {
                settings.javaScriptEnabled = true
                // 模板的 CSP 和 WebView 双重禁止网络，避免合成 bookmark URL 触发真实访问。
                settings.blockNetworkLoads = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.domStorageEnabled = false
                webViewClient = WebViewClient()
            }
            host.webViewHost.addView(
                webView,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }
    }

    /**
     * WebView 持有渲染进程资源；即使断言失败也必须销毁，防止后续用例继承前页或驻留内存。
     */
    @After
    fun destroyIsolatedWebViewHost() {
        if (::webView.isInitialized) {
            onMain {
                host.webViewHost.removeView(webView)
                webView.destroy()
            }
        }
        if (::host.isInitialized) onMain { host.finish() }
    }

    /**
     * A 组以空集合验证隐身语义和搜索框中心。它不依赖“暂无收藏”文本的语言或可见性。
     */
    @Test
    fun layoutA_emptyBookmarks_centersOnlyTheCompactSearch() {
        val expectedGeneration = loadHome(
            bookmarks = emptyList(),
            viewportHeightDp = NORMAL_VIEWPORT_DP,
            searchEngines = emptyList(),
        )
        // 空态也校验 generation，避免首次页面装载慢时把 about:blank 的默认几何当成搜索框位置。
        val geometry = waitForGeometry(expectedGeneration, "无收藏无引擎首页应完成本地脚本渲染") {
            it.emptyEnginesReady
        }

        assertTrue("0 收藏必须保留 home--empty 状态", geometry.emptyState)
        assertFalse("0 收藏不能保留 home--bookmarks 状态", geometry.bookmarksState)
        assertTrue("0 收藏时整个收藏 section 必须 hidden", geometry.sectionHidden)
        assertTrue("旧的空收藏文案不得重新展示", geometry.emptyMessageHidden)
        // 无引擎时显示原因提示；输入框仍可用，网址可直接打开，与地址栏表现一致。
        assertFalse("无引擎提示必须可见", geometry.hintHidden)
        assertFalse("无引擎时输入框仍须可用", geometry.inputDisabled)
        assertFalse("无引擎时搜索按钮仍须可用", geometry.buttonDisabled)
        assertEquals("0 收藏不能渲染卡片", 0, geometry.gridCount)
        assertTrue("A 组必须等待 rAF 写入布局变量后再读取几何", geometry.layoutReady)
        assertEquals("hidden section 不能留下布局高度", 0.0, geometry.sectionHeight, EPSILON)
        // 几何值来自页面的 CSS 像素，不与 Android 设备像素混算，允许浏览器亚像素舍入误差。
        assertTrue(
            "搜索框中心应在 viewport 中心 8 CSS px 内：${geometry.searchCenterOffset}",
            geometry.searchCenterOffset <= CENTER_TOLERANCE_CSS_PX,
        )
        // 居中对象只限 search-shell；Logo 通过 28px 独立间距保持品牌层级。
        assertTrue("空态仍需保留 Logo 到搜索框的 28px 间距", near(geometry.brandSearchGap, BRAND_SEARCH_GAP_CSS_PX))
        assertTrue("Logo 不能覆盖搜索框", geometry.brandBottom <= geometry.searchTop)
        assertTrue("空态搜索框高度必须保持 40px", near(geometry.searchHeight, SEARCH_HEIGHT_CSS_PX))
        // 提示位于 search-region 内部，不得改变搜索框本身的中心计算。
        assertTrue("无引擎提示应距搜索框 10px", near(geometry.hintTop - geometry.searchBottom, HINT_GAP_CSS_PX))
        assertTrue("隐藏收藏后不应产生额外页面滚动", geometry.scrollHeight <= geometry.clientHeight + EPSILON)
    }

    /**
     * B 组将相同结构放入三种固定高度，验证优先级是保持间距、压缩顶部留白、最后才滚动。
     */
    @Test
    fun layoutBCDE_bookmarks_center_shift_scroll_and_useNaturalFlowOnlyBelowThreshold() {
        // B 组：少量收藏仍可放下，搜索应继续精确居中且 section 不获得内部滚动。
        var expectedGeneration = loadHome(bookmarks = syntheticBookmarks(3), viewportHeightDp = NORMAL_VIEWPORT_DP)
        val fitting = waitForGeometry(expectedGeneration, "可放下收藏应完成居中布局") { it.bookmarkStateReady(3) }
        assertBookmarkState(fitting, expectedCount = 3)
        assertTrue("B 组搜索应保持居中", fitting.searchCenterOffset <= CENTER_TOLERANCE_CSS_PX)
        // section 未滚动时 clientHeight 与内容高度无需相等，页面滚动语义才是该分支的边界。
        assertFalse("B 组 section 不应内部滚动", fitting.sectionScrolling)
        assertTrue("B 组页面不应滚动", fitting.scrollHeight <= fitting.clientHeight + EPSILON)

        // C 组：轻微溢出优先消耗顶部余量，搜索上移但仍严格高于最小安全 top。
        expectedGeneration = loadHome(bookmarks = syntheticBookmarks(6), viewportHeightDp = LIGHT_OVERFLOW_VIEWPORT_DP)
        val shifted = waitForGeometry(expectedGeneration, "轻微溢出收藏应完成上移布局") { it.bookmarkStateReady(6) }
        assertBookmarkState(shifted, expectedCount = 6)
        assertTrue("C 组搜索应从中心上移", shifted.searchTop < (shifted.viewportHeight - SEARCH_HEIGHT_CSS_PX) / 2)
        // 这里使用严格大于，区分“轻微上移”与 D 组已经碰到120px钳位的状态。
        assertTrue("C 组未耗尽顶部安全余量", shifted.searchTop > MIN_SEARCH_TOP_CSS_PX)
        assertFalse("C 组不得提前启用 section 滚动", shifted.sectionScrolling)

        // D 组：顶部余量耗尽后只滚动收藏 section，页面本身仍保持单屏。
        expectedGeneration = loadHome(bookmarks = syntheticBookmarks(18), viewportHeightDp = LIGHT_OVERFLOW_VIEWPORT_DP)
        val scrolling = waitForGeometry(expectedGeneration, "大量收藏应进入 section 内部滚动") { it.bookmarkStateReady(18) }
        assertBookmarkState(scrolling, expectedCount = 18)
        assertTrue("D 组搜索 top 必须钳位到120px", near(scrolling.searchTop, MIN_SEARCH_TOP_CSS_PX))
        // section 底部保留24px安全区，避免最大高度变大后仍因页面无滚动而掩盖系统手势区域冲突。
        assertTrue("D 组 section 不得侵入底部安全区", scrolling.sectionBottom <= scrolling.viewportHeight - BOTTOM_SAFE_AREA_CSS_PX + EPSILON)
        // 最大可视高度直接锁定 V-218；仅验证出现内部滚动不足以发现该预算被悄然放宽。
        assertTrue("D 组 section 可视高度必须等于V-218", near(scrolling.sectionClientHeight, scrolling.viewportHeight - BOOKMARK_SCROLL_RESERVED_HEIGHT_CSS_PX))
        assertTrue("D 组 section 内容必须超过可视高度", scrolling.sectionScrollHeight > scrolling.sectionClientHeight + EPSILON)
        assertTrue("D 组 section 必须进入内部滚动", scrolling.sectionScrolling)
        // 页面高度不随 section 的 scrollHeight 扩张，才证明滚动责任没有错误泄漏到 body。
        assertTrue("D 组页面不得因卡片数量整体滚动", scrolling.scrollHeight <= scrolling.clientHeight + EPSILON)
        // 末项到达 section 可见底部时仍要求页面不滚动，避免通过把整个 viewport 下移制造假可达。
        assertTrue("D 组内部滚动应能到达末项", scrolling.lastCardReachable)

        // E 组：低于314px后恢复自然文档流，由页面而非 section 承担滚动。
        expectedGeneration = loadHome(bookmarks = syntheticBookmarks(18), viewportHeightDp = NATURAL_FLOW_VIEWPORT_DP)
        val natural = waitForGeometry(expectedGeneration, "极低视口应切换自然流") { it.bookmarkStateReady(18) }
        assertTrue("E 组必须标记自然流", natural.naturalFlow)
        assertFalse("E 组不得保留 section 内部滚动", natural.sectionScrolling)
        // 自然流不适用 V-218 固定窗口，section 高度应由页面文档而不是内部 max-height 决定。
        // 自然流不再断言搜索 top，页面可按正常文档顺序向下滚动而不压缩卡片。
        assertTrue("E 组页面必须允许滚动", natural.scrollHeight > natural.clientHeight + EPSILON)
    }

    /**
     * 有收藏的共同约束集中在这里，避免不同 viewport 分支遗漏同一条信息层间距断言。
     */
    private fun assertBookmarkState(geometry: HomeGeometry, expectedCount: Int) {
        // section hidden 与 empty 文案是独立语义：有收藏时必须显示内容，但永不回退旧空态提示。
        assertFalse("有收藏时 section 不应 hidden", geometry.sectionHidden)
        assertTrue("有收藏时旧空文案仍必须 hidden", geometry.emptyMessageHidden)
        assertEquals("卡片数量必须等于合成输入", expectedCount, geometry.gridCount)
        // class、变量和当前 grid 高度同时吻合，才代表 rAF 布局而非初始 CSS fallback 已生效。
        assertTrue("收藏布局必须完成后再断言几何", geometry.layoutReady)
        assertEquals("首页收藏每行必须保持五列", 5, geometry.gridColumnCount)
        // 两段间距把品牌、输入和收藏定义为三个层级；只验证实际 DOM 关系而非 CSS 文本。
        assertTrue("Logo 到搜索框的冻结间距必须为28px", near(geometry.brandSearchGap, BRAND_SEARCH_GAP_CSS_PX))
        assertTrue("搜索框到收藏区的冻结间距必须为 34px", near(geometry.searchSectionGap, SEARCH_SECTION_GAP_CSS_PX))
        assertTrue("收藏区不能与搜索框重叠", geometry.sectionTop >= geometry.searchBottom)
    }

    /**
     * 每次都由 asset 模板重新渲染，而不是修改已加载 DOM；这使 4 条、8 条、空集合和空引擎
     * 之间没有脚本残留。递增 generation 仅注入测试文档，拒绝上一代异步回调伪装为本代布局。
     * HTTPS base URL 只提供安全 origin，CSP 与 WebView 设置均阻断网络。
     */
    private fun loadHome(
        bookmarks: List<Bookmark>,
        viewportHeightDp: Int,
        searchEngines: List<SearchEngine> = listOf(TEST_ENGINE),
    ): Int {
        setViewportHeight(viewportHeightDp)
        val currentGeneration = ++generation
        val template = instrumentation.targetContext.assets.open(HOME_ASSET_PATH)
            .bufferedReader()
            .use { it.readText() }
        val document = HomePageDocument.render(
            template = template,
            searchEngines = searchEngines,
            selectedSearchEngineId = searchEngines.firstOrNull()?.id,
            bookmarkTree = BookmarkTreeSnapshot(
                bookmarks.map { bookmark ->
                    BookmarkNode(
                        bookmark.id,
                        BookmarkNodeKind.BOOKMARK,
                        bookmark.parentId,
                        bookmark.title,
                        bookmark.url,
                        bookmark.iconPath,
                        bookmark.position,
                        bookmark.createdAtEpochMs,
                        bookmark.updatedAtEpochMs,
                    )
                },
            ),
            themeColors = TEST_THEME,
        ).replace(
            // 属性只存在于送入本次 WebView 的字符串，asset 与生产渲染器均不被修改。
            "<body class=\"home--empty\">",
            "<body class=\"home--empty\" data-test-generation=\"$currentGeneration\">",
        )
        onMain {
            webView.loadDataWithBaseURL(INTERNAL_TEST_ORIGIN, document, "text/html", "UTF-8", null)
        }
        return currentGeneration
    }

    /**
     * 视口高度以 dp 固定，再由 WebView 自己换算 CSS px；断言只比较页面返回的 CSS 几何值，
     * 因而不会将设备 density 当作布局回归。
     */
    private fun setViewportHeight(heightDp: Int) {
        onMain {
            host.webViewHost.layoutParams = host.webViewHost.layoutParams.apply { height = dp(heightDp) }
            host.webViewHost.requestLayout()
        }
        // 不能使用“至少目标高度”：从 840dp 缩到 600dp 时旧高度也会错误通过。
        waitUntil("WebView 应应用测试视口高度 $heightDp dp") {
            onMain { kotlin.math.abs(webView.height - dp(heightDp)) <= VIEW_SIZE_TOLERANCE_PX }
        }
    }

    /**
     * WebView 的 document 装载和脚本执行均异步。就绪谓词同时确认 DOM 状态、卡片数量和
     * generation，防止 loadDataWithBaseURL 重载时读取到上一份合成文档。
     */
    private fun waitForGeometry(
        expectedGeneration: Int,
        message: String,
        ready: (HomeGeometry) -> Boolean,
    ): HomeGeometry {
        var latest: HomeGeometry? = null
        waitUntil(message) {
            // loadDataWithBaseURL 是异步的；about:blank 或旧文档尚未具备 DOM 时继续轮询，
            // 不能把加载窗口期误报为页面布局回归。
            latest = readGeometryOrNull()
            latest?.takeIf { it.generation == expectedGeneration }?.let(ready) == true
        }
        // 成功退出循环的唯一条件已包含 generation，因此这里返回的快照与本次 load 一一对应。
        return requireNotNull(latest)
    }

    /**
     * evaluateJavascript 的回调把 JSON.stringify 结果再包为 JavaScript 字符串；JSONTokener
     * 先解这一层，随后才交给 JSONObject。加载窗口期返回 null 供外层重试而非立即失败。
     */
    private fun readGeometryOrNull(): HomeGeometry? {
        val callback = CountDownLatch(1)
        // evaluateJavascript 的返回不是同步值；只在 callback 已写入结果后解析。
        var rawResult: String? = null
        onMain {
            webView.evaluateJavascript(GEOMETRY_SCRIPT) {
                rawResult = it
                callback.countDown()
            }
        }
        // 单次脚本回调超时视为“尚未可测”，总超时仍由 waitUntil 给出明确失败。
        if (!callback.await(JAVASCRIPT_TIMEOUT_MS, TimeUnit.MILLISECONDS)) return null
        val jsonText = runCatching {
            JSONTokener(requireNotNull(rawResult)).nextValue() as? String
        }.getOrNull() ?: return null
        return runCatching { HomeGeometry(JSONObject(jsonText)) }.getOrNull()
    }

    /**
     * 采用短轮询而不用固定 sleep：页面已就绪时立即继续，超时时保留调用点的业务失败信息。
     */
    private fun waitUntil(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + UI_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        fail(message)
    }

    // 原生容器尺寸需要 dp→px；页面内断言不调用该转换，避免 CSS px 与物理像素混用。
    private fun dp(value: Int): Int = (value * instrumentation.targetContext.resources.displayMetrics.density).toInt()

    private fun near(actual: Double, expected: Double): Boolean = kotlin.math.abs(actual - expected) <= EPSILON

    /**
     * 所有 WebView 创建、查询和销毁都回到 UI 线程；异常被带回测试线程，避免 Instrumentation
     * 在失败后继续等待造成看似超时的二次错误。
     */
    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        var failure: Throwable? = null
        instrumentation.runOnMainSync {
            try {
                result = block()
            } catch (error: Throwable) {
                failure = error
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    /**
     * 只承载脚本测得的可观察布局，不缓存 native View 尺寸，确保断言针对实际 WebView 渲染结果。
     */
    private data class HomeGeometry(private val data: JSONObject) {
        // generation 属于测试注入标记，不是生产首页状态，也不会进入 WebView 存储。
        val generation get() = data.getInt("generation")
        // 状态字段与矩形字段一并来自同一次 evaluateJavascript，避免跨帧比较造成伪重叠。
        val emptyState get() = data.getBoolean("emptyState")
        val bookmarksState get() = data.getBoolean("bookmarksState")
        val sectionHidden get() = data.getBoolean("sectionHidden")
        val emptyMessageHidden get() = data.getBoolean("emptyMessageHidden")
        val hintHidden get() = data.getBoolean("hintHidden")
        // disabled 读取页面控件属性而非视觉样式，覆盖键盘提交与点击两条不可用路径。
        val inputDisabled get() = data.getBoolean("inputDisabled")
        val buttonDisabled get() = data.getBoolean("buttonDisabled")
        val gridCount get() = data.getInt("gridCount")
        val gridColumnCount get() = data.getInt("gridColumnCount")
        val sectionHeight get() = data.getDouble("sectionHeight")
        val searchTop get() = data.getDouble("searchTop")
        val searchBottom get() = data.getDouble("searchBottom")
        // 高度直接取同一 DOMRect，明确锁定 40px，且无需由 top/bottom 重新计算。
        val searchHeight get() = data.getDouble("searchHeight")
        val sectionTop get() = data.getDouble("sectionTop")
        // bottom 与 viewport 同源于单次脚本快照，专门保护收藏区的底部安全边界。
        val sectionBottom get() = data.getDouble("sectionBottom")
        // client 与 scrollHeight 的差值是内部滚动的可观察证据，不能用页面总高度替代。
        val sectionClientHeight get() = data.getDouble("sectionClientHeight")
        val sectionScrollHeight get() = data.getDouble("sectionScrollHeight")
        // 这两个 class 字段区分“收藏内部滚动”和“极低视口的页面自然流”。
        val sectionScrolling get() = data.getBoolean("sectionScrolling")
        val naturalFlow get() = data.getBoolean("naturalFlow")
        val layoutReady get() = data.getBoolean("layoutReady")
        // 末项可达性由脚本暂存 section 偏移测得，恢复后不影响后续断言的初始位置。
        val lastCardReachable get() = data.getBoolean("lastCardReachable")
        // 该值与生产 layoutHome 的 visualViewport fallback 取值相同，避免测试用另一高度源制造边界偏差。
        val viewportHeight get() = data.getDouble("viewportHeight")
        // 提示 top 与 search bottom 从同一页面快照读取，供常规屏 10px 关系断言使用。
        val hintTop get() = data.getDouble("hintTop")
        val brandBottom get() = data.getDouble("brandBottom")
        val brandSearchGap get() = data.getDouble("brandSearchGap")
        val searchSectionGap get() = data.getDouble("searchSectionGap")
        val scrollHeight get() = data.getDouble("scrollHeight")
        val clientHeight get() = data.getDouble("clientHeight")
        val searchCenterOffset get() = data.getDouble("searchCenterOffset")
        val brandPosition get() = data.getString("brandPosition")
        val searchPosition get() = data.getString("searchPosition")
        val hintPosition get() = data.getString("hintPosition")

        val emptyStateReady get() = emptyState && sectionHidden && gridCount == 0
        // 提示可见属于空引擎脚本完成条件，避免仅 class 切换完成就开始测距离。
        val emptyEnginesReady get() = emptyStateReady && layoutReady && !hintHidden
        // 就绪条件不纳入几何阈值，避免布局动画或亚像素舍入影响文档状态同步。
        fun bookmarkStateReady(expectedCount: Int): Boolean = layoutReady && bookmarksState && !sectionHidden && gridCount == expectedCount
    }

    /**
     * 合成 URL 指向保留测试域，长标题覆盖网格文本截断路径；数据从不写入 BookmarkRepository。
     */
    private fun syntheticBookmarks(count: Int): List<Bookmark> = List(count) { index ->
        // 时间戳是 Bookmark 模型构造必填项；首页 renderer 不按它排序，固定零排除无关时钟输入。
        Bookmark(
            id = "test-bookmark-$index",
            url = "https://bookmark-$index.example.test/path",
            title = if (index == count - 1) "A deliberately long synthetic bookmark title $index" else "Bookmark $index",
            createdAtEpochMs = 0L,
            updatedAtEpochMs = 0L,
        )
    }

    private companion object {
        // 三档高度分别覆盖完整居中、轻微溢出和低于314px的自然流阈值。
        // 常量单位为 dp；几何回调中的所有比较值则是 CSS px，二者只在容器设置阶段转换一次。
        const val HOME_ASSET_PATH = "home/index.html"
        const val INTERNAL_TEST_ORIGIN = "https://home-layout-test.invalid/"
        const val NORMAL_VIEWPORT_DP = 840
        const val LIGHT_OVERFLOW_VIEWPORT_DP = 440
        const val NATURAL_FLOW_VIEWPORT_DP = 280
        const val UI_TIMEOUT_MS = 8_000L
        const val JAVASCRIPT_TIMEOUT_MS = 2_000L
        const val POLL_INTERVAL_MS = 50L
        const val VIEW_SIZE_TOLERANCE_PX = 2
        const val EPSILON = 1.0
        const val CENTER_TOLERANCE_CSS_PX = 8.0
        const val MIN_SEARCH_TOP_CSS_PX = 120.0
        const val BOTTOM_SAFE_AREA_CSS_PX = 24.0
        const val BOOKMARK_SCROLL_RESERVED_HEIGHT_CSS_PX = 218.0
        const val BRAND_SEARCH_GAP_CSS_PX = 28.0
        const val SEARCH_SECTION_GAP_CSS_PX = 34.0
        const val SEARCH_HEIGHT_CSS_PX = 40.0
        const val HINT_GAP_CSS_PX = 10.0

        // 首页需要至少一个合法引擎才能维持正常可提交状态，但测试不提交表单或访问该 URL。
        // 固定主题仅补全模板 token，颜色不进入任何位置或尺寸断言。
        val TEST_ENGINE = SearchEngine(
            id = "test-engine",
            name = "Test",
            searchUrlTemplate = "https://search.example.test/?q={query}",
            position = 0,
        )
        val TEST_THEME = ThemeColorScheme("#3857D6", "#2945B1", "#E8EDFF")

        // JSON.stringify 让 evaluateJavascript 回调稳定返回一个 JSON 字符串；所有坐标都是 CSS px。
        // 不读取 innerText 或截图，避免本地化、字体渲染差异影响结构性布局验收。
        val GEOMETRY_SCRIPT = """
            (() => {
              const byId = id => document.getElementById(id);
              const rect = element => element.getBoundingClientRect();
              const brand = rect(document.querySelector('.brand'));
              const search = rect(byId('search-form'));
              const section = rect(byId('bookmark-section'));
              const hint = rect(byId('search-empty'));
              const sectionNode = byId('bookmark-section');
              const root = document.documentElement;
              // 页面 scrollHeight/clientHeight 与 section 对应字段分开读取，分别验证两层滚动责任。
              const scrollHeight = Math.max(root.scrollHeight, document.body.scrollHeight);
              const searchCenter = (search.top + search.bottom) / 2;
              // rAF 写入的三个变量是生产布局完成的可观测边界，不能只凭卡片插入完成开始测量。
              const inlineStyle = root.style;
              const viewportHeight = window.visualViewport ? window.visualViewport.height : window.innerHeight;
              const gridHeight = document.querySelector('#bookmark-grid').scrollHeight;
              const centered = (viewportHeight - 40) / 2;
              const overflow = Math.max(0, centered + 40 + 34 + gridHeight + 24 - viewportHeight);
              const maxShift = Math.max(0, centered - 120);
              const expectedNatural = viewportHeight < 314;
              const expectedScroll = !expectedNatural && gridHeight > 0 && overflow > maxShift + 0.5;
              const expectedTop = centered - Math.min(overflow, maxShift);
              const writtenVariables = ['--home-viewport-height', '--home-search-top', '--bookmark-scroll-max-height']
                .every(name => inlineStyle.getPropertyValue(name).trim().endsWith('px'));
              // 同时核对 class 和 top，防止上一帧变量残留时仅因非空而产生假就绪。
              const layoutReady = writtenVariables &&
                document.body.classList.contains('home--natural-flow') === expectedNatural &&
                sectionNode.classList.contains('bookmark-section--scrolling') === expectedScroll &&
                Math.abs(parseFloat(inlineStyle.getPropertyValue('--home-search-top')) - expectedTop) <= 1;
              const lastCard = document.querySelector('#bookmark-grid .bookmark-card:last-child');
              // 末项可达检测暂存内部偏移，不能将测试行为泄漏到下一次几何快照。
              const previousSectionScroll = sectionNode.scrollTop;
              if (sectionNode.classList.contains('bookmark-section--scrolling')) {
                sectionNode.scrollTop = sectionNode.scrollHeight;
              }
              const lastCardReachable = !lastCard || !sectionNode.classList.contains('bookmark-section--scrolling') ||
                rect(lastCard).bottom <= section.bottom + 1;
              sectionNode.scrollTop = previousSectionScroll;
              return JSON.stringify({
                emptyState: document.body.classList.contains('home--empty'),
                generation: Number(document.body.dataset.testGeneration || -1),
                bookmarksState: document.body.classList.contains('home--bookmarks'),
                sectionHidden: byId('bookmark-section').hidden,
                emptyMessageHidden: byId('bookmark-empty').hidden,
                hintHidden: byId('search-empty').hidden,
                inputDisabled: byId('search-input').disabled,
                buttonDisabled: byId('search-button').disabled,
                gridCount: document.querySelectorAll('#bookmark-grid .bookmark-card').length,
                gridColumnCount: getComputedStyle(document.querySelector('#bookmark-grid')).gridTemplateColumns
                  .split(/\s+/).filter(Boolean).length,
                sectionHeight: section.height,
                searchTop: search.top,
                searchBottom: search.bottom,
                searchHeight: search.height,
                sectionTop: section.top,
                sectionBottom: section.bottom,
                sectionClientHeight: sectionNode.clientHeight,
                sectionScrollHeight: sectionNode.scrollHeight,
                sectionScrolling: sectionNode.classList.contains('bookmark-section--scrolling'),
                naturalFlow: document.body.classList.contains('home--natural-flow'),
                layoutReady,
                lastCardReachable,
                viewportHeight,
                hintTop: hint.top,
                brandBottom: brand.bottom,
                brandSearchGap: search.top - brand.bottom,
                searchSectionGap: section.top - search.bottom,
                scrollHeight,
                clientHeight: root.clientHeight,
                searchCenterOffset: Math.abs(searchCenter - window.innerHeight / 2),
                // computed position 专门验证极矮屏媒体规则已把提示从 absolute 还原到自然流。
                brandPosition: getComputedStyle(document.querySelector('.brand')).position,
                searchPosition: getComputedStyle(byId('search-form')).position,
                hintPosition: getComputedStyle(byId('search-empty')).position
              });
            })()
        """.trimIndent()
    }
}
