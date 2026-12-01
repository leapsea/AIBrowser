package com.leapsea.aibrowser.ui.bookmarks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 树仓储行为由领域/数据库测试覆盖；本测试只锁定页面不会丢失目录导航与 SAF 的可访问呈现。
 * 使用资源和源码契约可在无设备环境阻止关键 ID、触达尺寸和回调边界被视觉重构意外删除。
 */
class BookmarkTreeSurfaceContractTest {
    @Test
    fun `browser bookmark dialog selects or creates a folder before saving`() {
        val layout = resource("layout/dialog_bookmarks.xml")
        val pickerLayout = resource("layout/dialog_bookmark_folder_picker.xml")
        // 当前页收藏对话框已从 BrowserActivity 拆入 CurrentPageBookmarkDialog。
        val source = source("ui/browser/CurrentPageBookmarkDialog.kt")
        val picker = source("ui/bookmarks/BookmarkFolderPickerDialog.kt")
        val controls = elements(layout, "LinearLayout").single {
            it.getAttribute("android:id") == "@+id/bookmark_dialog_folder_controls"
        }
        val buttons = elements(layout, "Button")

        // 管理页沿用当前目录；只有浏览器添加入口显式展开目录选择。
        assertEquals("gone", controls.getAttribute("android:visibility"))
        assertTrue(source.contains("R.id.bookmark_dialog_folder_controls).visibility = View.VISIBLE"))
        assertEquals("48dp", buttons.single {
            it.getAttribute("android:id") == "@+id/bookmark_dialog_folder_select"
        }.getAttribute("android:layout_height"))
        // 选择器内逐级进入已有目录，在当前目录创建并显式选择后才回填主表单。
        assertTrue(pickerLayout.readText().contains("@+id/bookmark_folder_picker_up"))
        assertTrue(pickerLayout.readText().contains("@+id/bookmark_folder_picker_list"))
        assertTrue(picker.contains("repository.createFolder(parentId, title)"))
        assertTrue(picker.contains("current.includeCreated(folder)"))
        assertTrue(picker.contains("onSelected(current.currentFolder(), label)"))
        assertTrue(source.contains("selectedFolderId = folder?.id"))
        assertTrue(source.contains("graph.bookmarkRepository.createBookmark("))
        assertTrue(source.contains("selectedFolderId, normalizedUrl, titleInput.text.toString(), iconPath"))
    }

    @Test
    fun `management surface keeps directory navigation and accessible row targets`() {
        val layout = resource("layout/activity_bookmark_management.xml")
        val shell = resource("layout/activity_base_child.xml")
        val buttons = elements(shell, "ImageButton")
        val source = source("ui/bookmarks/BookmarkManagementActivity.kt")
        val viewModel = source("ui/bookmarks/BookmarkManagementViewModel.kt")

        assertTrue(layout.readText().contains("@+id/bookmark_management_breadcrumbs"))
        // 目录返回必须由平台 dispatcher 统一处理，API 33+ predictive back 与标题栏返回才会走同一层级规则。
        assertTrue(source.contains("OnBackInvokedDispatcher.PRIORITY_DEFAULT"))
        assertTrue(source.contains(") { handleBookmarkManagementBack() }"))
        assertTrue(source.contains("handleBookmarkManagementBack()"))
        assertTrue(source.contains("if (currentParentId != null) navigateTo(parentOf(currentParentId)) else finishWithResult()"))
        assertTrue(source.contains("override fun onBackPressed()"))
        // 返回和新建必须是独立标题栏操作，深层目录不能依赖横向滚动的面包屑才能离开。
        assertEquals("48dp", buttons.single { it.getAttribute("android:id") == "@+id/child_page_back" }.getAttribute("android:layout_width"))
        assertEquals("48dp", buttons.single { it.getAttribute("android:id") == "@+id/child_page_icon_action" }.getAttribute("android:layout_height"))
        assertTrue(source.contains("setChildBackAction(::handleBookmarkManagementBack)"))
        assertTrue(source.contains("setChildIconAction(R.drawable.ic_folder_add, R.string.bookmark_folder_create)"))
        // 新建目录与新建收藏是两个明确入口；收藏写入当前目录而不是固定回到根层。
        assertTrue(layout.readText().contains("@+id/bookmark_management_create_bookmark"))
        val createBookmark = elements(layout, "TextView").single {
            it.getAttribute("android:id") == "@+id/bookmark_management_create_bookmark"
        }
        // 点击与键盘焦点复用默认 12dp 圆角状态，不再显示无边界的圆形水波纹。
        assertEquals("@drawable/bg_toolbar_action_state", createBookmark.getAttribute("android:background"))
        assertTrue(source.contains("showEditor()"))
        assertTrue(source.contains("viewModel.createBookmark(currentParentId"))

        val folderRow = resource("layout/item_bookmark_folder.xml").readText()
        // 文件夹主体和溢出操作独立，窄屏时不会以牺牲 48dp 触点换取单行文本。
        assertTrue(folderRow.contains("android:minHeight=\"60dp\""))
        assertTrue(folderRow.contains("android:paddingEnd=\"4dp\""))
        assertTrue(folderRow.contains("@+id/bookmark_folder_row_more"))
        assertTrue(folderRow.contains("android:layout_width=\"48dp\""))

        val bookmarkRow = resource("layout/item_bookmark.xml").readText()
        // 编辑、移动和删除收敛到一个 48dp 溢出入口，窄屏不再被三个图标按钮挤压。
        assertTrue(bookmarkRow.contains("@+id/bookmark_row_more"))
        assertTrue(bookmarkRow.contains("android:contentDescription=\"@string/bookmark_management_bookmark_actions\""))
        assertTrue(bookmarkRow.contains("android:minHeight=\"60dp\""))
        assertTrue(bookmarkRow.contains("android:paddingEnd=\"4dp\""))
        assertTrue(source.contains("showBookmarkManagementActions"))
        assertTrue(source.contains("R.string.bookmark_management_edit_title"))
        assertTrue(source.contains("R.string.bookmark_management_move"))
        assertTrue(source.contains("R.string.bookmark_management_delete"))
        // 右侧操作按钮长按启动同层排序，搜索结果不会把跨目录节点提交为一个 position 序列。
        assertTrue(source.contains("setOnLongClickListener(if (showPath) null else View.OnLongClickListener"))
        assertTrue(source.contains("list.setOnDragListener { _, event -> handleBookmarkDrag(event) }"))
        assertTrue(source.contains("if (!search.text.isNullOrBlank() || rowsAdapter.count < 2) return false"))
        assertTrue(source.contains("viewModel.reorderChildren(currentParentId, rowsAdapter.displayedIds())"))
        assertTrue(viewModel.contains("fun reorderChildren(parentId: String?, idsInDisplayOrder: List<String>): Boolean"))
        assertTrue(viewModel.contains("changed = true"))
        // 目录浏览不再强制文件夹置顶，否则收藏和目录之间的拖动会在下一帧被显示排序撤销。
        assertTrue(viewModel.contains("currentNodes = index.children(resolvedParent)"))
        assertTrue(source.contains("bookmarkReorderAccessibilityDelegate"))

        // 文件夹图标是装饰，不再以 Unicode 字符伪装图标并触发硬编码文案告警。
        assertTrue(folderRow.contains("android:src=\"@drawable/ic_bookmark_folder\""))
        val folderIcon = resource("drawable/ic_bookmark_folder.xml").readText()
        // 外部 SVG 的 1024 视口与实心单路径保持原样，列表层继续通过 tint 适配主题色。
        assertTrue(folderIcon.contains("android:viewportWidth=\"1024\""))
        assertTrue(folderIcon.contains("android:viewportHeight=\"1024\""))
        assertTrue(folderIcon.contains("android:fillColor=\"#FF000000\""))
        assertTrue(folderIcon.contains("M938.7,298.7v-85.3"))
        assertFalse(folderIcon.contains("android:strokeColor"))
        // 搜索路径与 URL 由本地化格式资源合成，不能在 Kotlin 中把方向性文本硬拼接。
        assertTrue(source.contains("R.string.bookmark_management_search_path_url"))

        // 50k 搜索结果只能交由平台虚拟化容器按需创建行，静态契约禁止 ScrollView 回退。
        assertTrue(layout.readText().contains("<ListView"))
        assertTrue(layout.readText().contains("android:layout_marginTop=\"8dp\""))
        assertTrue(!layout.readText().contains("<ScrollView"))
        assertTrue(source.contains("private inner class BookmarkRowsAdapter : BaseAdapter()"))
        assertTrue(source.contains("override fun getView(position: Int, convertView: View?, parent: ViewGroup)"))
        assertTrue(viewModel.contains("withContext(Dispatchers.IO)"))
        // 只有当前 generation 可以发布后台读取，防止目录切换或页面离开后旧快照覆盖当前搜索结果。
        assertTrue(viewModel.contains("requestGeneration == generation.get()"))
    }

    @Test
    fun `settings opens the bookmark list directly and transfer results use toast`() {
        val settings = resource("layout/activity_settings.xml").readText()
        val management = resource("layout/activity_bookmark_management.xml").readText()
        val source = source("ui/bookmarks/BookmarkManagementActivity.kt")
        val settingsSource = source("ui/settings/SettingsActivity.kt")
        val importWork = source.substringAfter("private fun importChromeBookmarks").substringBefore("private fun exportChromeBookmarks")
        val exportWork = source.substringAfter("private fun exportChromeBookmarks").substringBefore("private fun renderBookmarkTransferState")

        // 设置分类直接进入既有虚拟化列表，不能再挂载只含迁移按钮的中间页面。
        assertFalse(settings.contains("settings_section_bookmarks"))
        assertTrue(settingsSource.contains("section == SettingsSection.BOOKMARKS"))
        assertTrue(settingsSource.contains("bookmarkManagementLauncher.launch"))
        assertTrue(management.contains("@+id/bookmark_management_list"))
        assertTrue(management.contains("@+id/bookmark_transfer_import"))
        assertTrue(management.contains("@+id/bookmark_transfer_export"))
        assertFalse(management.contains("bookmark_transfer_summary"))
        // 固定高度操作条只替换工作态文本，不通过插入结果 View 改变列表起点。
        assertTrue(management.contains("android:layout_height=\"52dp\""))
        assertTrue(source.contains("Toast.makeText(this, message, Toast.LENGTH_LONG).show()"))
        assertTrue(source.contains("BookmarkTransferCoordinator.consumeResult()"))
        assertTrue(source.contains("ActivityResultContracts.OpenDocument()"))
        assertTrue(source.contains("ActivityResultContracts.CreateDocument(\"text/html\")"))
        assertTrue(source.contains("bookmarkImportLauncher.launch(arrayOf(\"text/html\"))"))
        assertTrue(source.contains("bookmarkExportLauncher.launch(bookmarkExportFileName())"))
        assertFalse(source.contains("startActivityForResult("))
        assertFalse(source.contains("override fun onActivityResult"))
        assertTrue(source.contains("isEnabled = !working"))
        // 两条 SAF 传输只能占用专属串行线程，坏 DocumentProvider 不能反向拖慢诊断或普通设置 I/O。
        assertTrue(importWork.contains("BookmarkTransferCoordinator.execute"))
        assertTrue(exportWork.contains("BookmarkTransferCoordinator.execute"))
        assertTrue(!importWork.contains("graph.ioExecutor.execute"))
        assertTrue(!exportWork.contains("graph.ioExecutor.execute"))
        // Chromium 标记的根书签栏只在导入转换边界展开，不依赖本地化目录名。
        assertTrue(source.contains("importRootItems().map { it.toTreeDraftEntry() }"))
        assertFalse(source.contains("item.title == \"书签栏\""))
        // 导入 Toast 必须含目录创建/复用与收藏跳过计数，避免把树合并误说成仅链接导入。
        assertTrue(source.contains("result.importedFolders"))
        assertTrue(source.contains("result.reusedFolders"))
        // 失败清理由 write 路径限定；用户取消尚未进入该方法，成功路径也不会触碰目标文档。
        assertTrue(source.contains("contentResolver.delete(uri, null, null) > 0"))
        // 仅输出流已打开才允许删除目标，快照或编码失败不能误删既有 SAF 文档。
        assertTrue(source.contains("var outputOpened = false"))
        assertTrue(source.contains("val cleaned = outputOpened &&"))
        assertTrue(source.contains("FailureKind.EXPORT_INCOMPLETE"))
        assertTrue(resource("values/strings.xml").readText().contains("新增 %3${'$'}d 个收藏、%1${'$'}d 个目录"))
        assertTrue(resource("values/strings.xml").readText().contains("文件可能不完整"))
    }

    @Test
    fun `home preserves bookmark folders instead of flattening the tree`() {
        val source = source("data/home/AssetHomePageRenderer.kt")
        val browser = source("ui/browser/BrowserActivity.kt")

        // 首页消费完整快照，文件夹才能以桌面文件夹卡片而非扁平链接呈现。
        assertTrue(source.contains("bookmarkTree = bookmarkRepository.snapshotTree()"))
        assertFalse(source.contains("bookmarkRepository.listBookmarks()"))
        // 成功导入可在设置页销毁后完成，Browser 仅用 revision 补刷新内置首页，不观察临时 SAF URI。
        assertTrue(browser.contains("BookmarkTransferCoordinator.snapshot().bookmarkRevision"))
        assertTrue(browser.contains("reloadInternalHomeTabs()"))
        // onResume 补偿不足以覆盖前台中的延迟导入，监听器必须随页面可见生命周期注册并撤销。
        assertTrue(browser.contains("BookmarkTransferCoordinator.addImportListener(bookmarkTransferListener)"))
        assertTrue(browser.contains("BookmarkTransferCoordinator.removeImportListener(bookmarkTransferListener)"))
        assertTrue(browser.contains("runOnUiThread"))
    }

    @Test
    fun `folder deletion describes the actual cascade size`() {
        val source = source("ui/bookmarks/BookmarkManagementActivity.kt")
        val strings = resource("values/strings.xml").readText()

        // 计数来自快照只用于确认文案；删除本身仍由仓储事务执行，避免测试把 UI 预览当成数据保证。
        assertTrue(source.contains("val contents = folderDeleteCounts(folder.id)"))
        assertTrue(source.contains("it.parentId == folderId || it.parentId in descendants"))
        assertTrue(strings.contains("%2${'$'}d 个目录和 %3${'$'}d 个收藏"))
        assertTrue(strings.contains("此目录为空"))
    }

    private fun elements(file: File, name: String): List<Element> {
        val nodes = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(file).getElementsByTagName(name)
        return List(nodes.length) { nodes.item(it) as Element }
    }

    private fun resource(relativePath: String): File = locate("src/main/res/$relativePath", "app/src/main/res/$relativePath")

    private fun source(relativePath: String): String = locate("src/main/java/com/leapsea/aibrowser/$relativePath", "app/src/main/java/com/leapsea/aibrowser/$relativePath").readText()

    private fun locate(modulePath: String, repositoryPath: String): File =
        listOf(File(modulePath), File(repositoryPath)).firstOrNull(File::isFile) ?: error("Missing $repositoryPath")
}
