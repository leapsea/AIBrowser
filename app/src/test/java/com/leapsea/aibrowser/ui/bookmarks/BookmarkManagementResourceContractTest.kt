package com.leapsea.aibrowser.ui.bookmarks

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

class BookmarkManagementResourceContractTest {
    // 该 JVM 测试读取实际产物源码，锁定冻结交互而不依赖尚未执行的设备渲染。
    @Test
    fun `manifest and browser use the isolated activity result boundary`() {
        val manifest = file("AndroidManifest.xml").readText()
        val browser = file("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()

        // 独立页面不对外导出且运行在既有 web 进程，避免新增组件暴露或进程语义变化。
        assertTrue(
            Regex("""BookmarkManagementActivity"\s+android:exported="false"\s+android:process=":web"""")
                .containsMatchIn(manifest),
        )
        // 独立启动器、当前 Tab 加载和旧 dialog 移除共同定义实际迁移完成。
        assertTrue(browser.contains("Intent(this, BookmarkManagementActivity::class.java)"))
        // 强类型 Activity Result 启动器防止收藏结果落入文件选择或权限回调分支。
        assertTrue(browser.contains("private val bookmarkManagementLauncher = registerForActivityResult("))
        assertTrue(browser.contains("handleBookmarkManagementResult(result.resultCode, result.data)"))
        assertTrue(browser.contains("bookmarkManagementLauncher.launch(Intent(this, BookmarkManagementActivity::class.java))"))
        assertFalse(browser.contains("startActivityForResult("))
        assertFalse(browser.contains("override fun onActivityResult"))
        assertFalse(browser.contains("override fun onRequestPermissionsResult"))
        // 返回 Intent 视作不可信输入，必须在拥有 WebView 的 Browser 再次限制 HTTP(S)。
        assertTrue(browser.contains("RuleValidator.requireHttpUrl(url)"))
        assertTrue(browser.contains("tabManager.activeTab()?.webView?.loadUrl(safeUrl)"))
        // 删除实现和布局文件两个断言可防止旧入口在未来重构中死灰复燃。
        assertFalse(browser.contains("showBookmarkListDialog"))
        assertFalse(browser.contains("bookmarkListDialog"))
        assertFalse(File(file("res/layout"), "dialog_bookmark_list.xml").exists())
    }

    // DOM 无法解析资源引用语义时直接检查最终布局文本，防止样式回退为旧的紧凑行。
    @Test
    fun `layout preserves search row actions icons and three state messages`() {
        val activity = document("res/layout/activity_bookmark_management.xml")
        val shell = document("res/layout/activity_base_child.xml")
        val row = document("res/layout/item_bookmark.xml")
        val activitySource = file("java/com/leapsea/aibrowser/ui/bookmarks/BookmarkManagementActivity.kt").readText()
        val zh = file("res/values/strings.xml").readText()
        val en = file("res/values-en/strings.xml").readText()

        // 搜索图标由现有约 20dp 可视路径提供，文字距离和内边距均为冻结数值。
        val root = elementById(activity, "bookmark_management_root")
        val search = elementById(activity, "bookmark_management_search")
        assertTrue(elementById(shell, "child_page_content").getAttribute("android:background") == "@color/bottom_chrome")
        assertTrue(search.getAttribute("android:drawableStart") == "@drawable/ic_search")
        assertTrue(search.getAttribute("android:drawableTint") == "@color/text_secondary")
        assertTrue(search.getAttribute("android:drawablePadding") == "8dp")
        assertTrue(search.getAttribute("android:paddingStart") == "12dp")
        // 60dp 精简行高仍容纳两行文字，所有管理操作收敛到一个 48dp 溢出触点。
        val rowContent = elementById(row, "bookmark_row_content")
        val more = elementById(row, "bookmark_row_more")
        val fallback = elementById(row, "bookmark_row_icon_fallback")
        // 两项尺寸归属同一行容器，避免根节点或相邻控件的同名属性造成误通过。
        assertTrue(rowContent.getAttribute("android:layout_height") == "wrap_content")
        assertTrue(rowContent.getAttribute("android:minHeight") == "60dp")
        assertTrue(rowContent.getAttribute("android:paddingEnd") == "4dp")
        assertTrue(elementById(row, "bookmark_row_text_container").getAttribute("android:layout_marginStart") == "8dp")
        assertTrue(more.getAttribute("android:layout_width") == "48dp")
        assertTrue(more.getAttribute("android:tint") == "@color/text_secondary")
        assertTrue(activitySource.contains("showBookmarkManagementActions"))
        assertTrue(activitySource.contains("showMovePicker(bookmark.id, bookmark.title, bookmark.parentId)"))
        assertTrue(activitySource.contains("confirmDelete(bookmark)"))
        // Bitmap 必须由 ImageView 的 CENTER_CROP 呈现，不能退化为 TextView background 拉伸。
        assertTrue(elementById(row, "bookmark_row_icon_image").getAttribute("android:scaleType") == "centerCrop")
        assertTrue(elementById(row, "bookmark_row_icon_container").getAttribute("android:importantForAccessibility") == "no")
        // 10dp 圆角在运行时构造，源码契约将其绑定到真正的 fallback 实现而非 XML 偶然值。
        assertTrue(activitySource.contains("cornerRadius = dp(10).toFloat()"))
        assertTrue(activitySource.contains("getString(R.string.bookmark_management_open_named, bookmark.title, bookmark.url)"))
        // 绑定 detail View 防止新增文案资源却未被错误态或空态真正使用。
        assertTrue(activitySource.contains("stateDetail = findViewById(R.id.bookmark_management_state_detail)"))
        // 三种状态与不可撤销删除提示在两种语言中都有独立可读文案。
        // 每个 key 独立存在，防止以同一模糊文案伪装三种不同的恢复语义。
        listOf("bookmark_management_empty_detail", "bookmark_management_search_empty", "bookmark_management_load_failed_detail").forEach { key ->
            assertTrue(zh.contains("name=\"$key\""))
            assertTrue(en.contains("name=\"$key\""))
        }
        assertTrue(zh.contains("此操作无法撤销"))
        assertTrue(en.contains("cannot be undone"))
    }

    private fun file(relativePath: String): File {
        // Gradle 可从 app 模块或仓库根启动，双路径解析使资源契约不依赖 CI 工作目录。
        val moduleFile = File("src/main/$relativePath")
        val rootFile = File("app/src/main/$relativePath")
        return when {
            moduleFile.isFile || moduleFile.isDirectory -> moduleFile
            rootFile.isFile || rootFile.isDirectory -> rootFile
            else -> error("Missing source resource: $relativePath")
        }
    }

    private fun document(relativePath: String) = DocumentBuilderFactory.newInstance()
        // 本测试只需属性级 XML 验证，不需要启动 Android 资源系统。
        .newDocumentBuilder()
        .parse(file(relativePath))

    private fun elementById(document: org.w3c.dom.Document, id: String): Element {
        // 精确 ID 定位避免另一个 wrap_content 或 text_secondary 属性使契约测试假通过。
        val nodes = document.getElementsByTagName("*")
        return (0 until nodes.length)
            .map { nodes.item(it) as Element }
            .single { it.getAttribute("android:id") == "@+id/$id" }
    }
}
