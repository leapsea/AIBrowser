package com.leapsea.aibrowser.ui.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 下载页处于 :web，测试锁定 WebView 授权只以一次性草稿进入当前任务，不成为 Tab 共享状态。
 */
class DownloadUiBoundaryContractTest {
    // 令牌测试不依赖 Android Runtime，因此可稳定验证进程内的一次性语义。
    @Test
    fun `pending URL token is opaque and consumed once`() {
        // 同一 token 只能把 URL 和命名提示交给一个下载页。
        val token = PendingDownloadUrlCoordinator.put(
            "https://example.test/archive.zip",
            "archive.zip",
            mapOf("Cookie" to "session=one"),
        )
        val draft = PendingDownloadUrlCoordinator.consume(token)
        assertEquals("https://example.test/archive.zip", draft?.url)
        assertEquals("archive.zip", draft?.displayName)
        assertEquals("session=one", draft?.requestHeaders?.get("Cookie"))
        assertNull(PendingDownloadUrlCoordinator.consume(token))
        assertNull(PendingDownloadUrlCoordinator.consume(null))
    }

    @Test
    fun `clipboard and SAF are explicit user initiated boundaries`() {
        val source = source("ui/downloads/DownloadManagementActivity.kt")

        // 读取点只存在于“粘贴”按钮点击体，生命周期回调不能悄悄获取跨应用剪贴板内容。
        val pasteClick = source.substringAfter("paste.setOnClickListener")
            .substringBefore("destinationButton.setOnClickListener")
        assertTrue(source.contains("paste.setOnClickListener"))
        assertTrue(pasteClick.contains("primaryClip"))
        assertTrue(pasteClick.contains("getItemAt(0)?.text"))
        assertFalse(source.contains("addPrimaryClipChangedListener"))
        assertFalse(source.contains("coerceToText"))
        assertFalse(source.substringAfter("override fun onResume", "").contains("primaryClip"))

        // 仅在 URL 已校验且默认目录取得持久 grant 后创建任务；引擎参数在创建时一并传入。
        assertTrue(source.contains("Intent.ACTION_OPEN_DOCUMENT_TREE"))
        assertTrue(source.contains("ActivityResultContracts.StartActivityForResult()"))
        assertTrue(source.contains("handleDirectoryResult(result.resultCode, result.data)"))
        assertFalse(source.contains("startActivityForResult("))
        assertFalse(source.contains("override fun onActivityResult"))
        assertTrue(source.contains("FLAG_GRANT_PERSISTABLE_URI_PERMISSION"))
        assertTrue(source.contains("takePersistableUriPermission"))
        // 页面经公共 create 接口提交，Bundle 编码（含 Cookie 与 Header 数组）只集中在 DownloadTaskClient。
        assertTrue(source.contains("client.create("))
        assertTrue(source.contains("parallelConnections = settings.parallelConnections"))
        assertTrue(source.contains("wifiOnly = settings.wifiOnly"))
        assertTrue(source.contains("overwriteExisting = fileAction == FileConflictAction.OVERWRITE"))
        assertTrue(source.contains("destinationMode = DownloadDestinationMode.TREE"))
        assertFalse(source.contains("DownloadTaskContract.EXTRA_COOKIE"))
        val client = source("ui/downloads/DownloadTaskClient.kt")
        assertTrue(client.contains("DownloadTaskContract.METHOD_CREATE"))
        assertTrue(client.contains("DownloadTaskContract.EXTRA_COOKIE, headers.cookie"))
        assertTrue(client.contains("DownloadTaskContract.EXTRA_REQUEST_HEADER_NAMES"))
    }

    @Test
    fun `new task dialog keeps the full creation flow visible and recoverable`() {
        val source = source("ui/downloads/DownloadManagementActivity.kt")
        val layout = resource("layout/dialog_create_download_task.xml")

        // 链接、文件名、目录与错误区常驻在同一布局中。
        assertTrue(layout.contains("@+id/download_create_url_input"))
        assertTrue(layout.contains("@+id/download_create_name_input"))
        assertTrue(layout.contains("@+id/download_create_destination_status"))
        assertTrue(layout.contains("@+id/download_create_error"))
        assertTrue(layout.contains("android:maxLength=\"120\""))
        assertFalse(source.contains("private fun dialogColumn"))
        assertFalse(layout.contains("@+id/download_create_engine_summary"))

        // 文件名与保存位置共用一个外轮廓；新建框不再重复展示下载规则。
        assertTrue(layout.contains("@string/download_create_file_section"))
        assertFalse(layout.contains("download_create_rules_section"))
        assertFalse(layout.contains("download_create_connections_value"))
        assertFalse(source.contains("private fun bindCreateRules"))
        assertTrue(source.contains("DocumentsContract.getTreeDocumentId"))

        // 目录选择往返和屏幕重建都保留草稿；提交中锁定按钮防止重复任务。
        assertTrue(source.contains("pendingDialogDraft = CreateDialogDraft"))
        assertTrue(source.contains("override fun onSaveInstanceState"))
        assertTrue(source.contains("incomingDraft?.displayName.orEmpty()"))
        assertTrue(source.contains("outState.putString(STATE_INCOMING_NAME, incomingDisplayName)"))
        assertTrue(source.contains("showCreateDialog(consumeIncomingDraft())"))
        assertTrue(source.contains("resumeCreateAfterDirectoryResult"))
        assertTrue(source.contains("setCreateBusy(true"))
        assertTrue(source.contains("DownloadFileNamePolicy::normalizeUserProvided"))
        // 界面按错误码显示本地化文案，不直接展示 Provider 的中文日志文本。
        assertTrue(source.contains("DownloadFailureMessages.messageFor("))
        assertFalse(source.contains("DownloadTaskContract.RESULT_ERROR_MESSAGE"))
    }

    @Test
    fun `browser and client keep transport and storage behind provider`() {
        val browser = source("ui/browser/BrowserActivity.kt")
        val client = source("ui/downloads/DownloadTaskClient.kt")

        // WebView 下载监听与导航回调已从 BrowserActivity 拆入 BrowserWebViewFactory，产物判定位于路由策略。
        val webViewFactory = source("ui/browser/BrowserWebViewFactory.kt")
        val routePolicy = source("ui/browser/BrowserWebViewRoutePolicy.kt")
        // Cookie/User-Agent 在触发时快照，通过令牌与 Provider 只绑定到这一个任务。
        assertTrue(webViewFactory.contains("setDownloadListener { url, _, contentDisposition, mimeType, _ ->"))
        // 下载交接已从 BrowserActivity 拆入 WebLinkActionsController，WebView 回调由 BrowserWebViewFactory 调用它。
        val linkActions = source("ui/browser/WebLinkActionsController.kt")
        assertTrue(webViewFactory.contains("webLinks.onWebViewDownload("))
        assertTrue(linkActions.contains("DownloadFileNamePolicy.suggest(contentDisposition, safeUri, mimeType)"))
        assertTrue(linkActions.contains(".put(safeUrl, displayName, requestHeaders)"))
        assertTrue(routePolicy.contains("DirectDownloadNavigationPolicy.shouldRouteToDownloader"))
        // 工厂必须把主框架与手势标记原样交给路由策略；判定行为由 BrowserWebViewRoutePolicyTest 覆盖。
        assertTrue(webViewFactory.contains("isMainFrame = request.isForMainFrame"))
        assertTrue(webViewFactory.contains("hasUserGesture = request.hasGesture()"))
        assertTrue(webViewFactory.contains("NavigationRoute.Download ->"))
        for (side in listOf(browser, webViewFactory, linkActions)) {
            assertFalse(side.contains("withWebViewCookie"))
            assertFalse(side.contains("DownloadRequest.fromWebView"))
            assertFalse(side.contains("graph.downloadExecutor.execute"))
        }
        assertTrue(linkActions.contains("cookieManager.getCookie(url)"))
        assertTrue(linkActions.contains("DownloadRequestHeaderPolicy.normalize"))

        // UI 通过稳定 URI 合同读取、观察和调用，不直接依赖默认进程的调度或 SQLite 类型。
        assertTrue(client.contains("resolver.query"))
        assertTrue(client.contains("resolver.call"))
        assertTrue(client.contains("registerContentObserver"))
        // 关闭后回调闸门与异常 Bundle 让 Provider 故障不会杀死后台串行线程或已销毁页面。
        assertTrue(client.contains("private val closed = AtomicBoolean(false)"))
        assertTrue(client.contains("runCatching { resolver.call"))
        assertTrue(client.contains("if (!closed.get()) callback"))
        assertFalse(client.contains("import androidx.work"))
        assertFalse(client.contains("import android.database.sqlite"))
    }

    @Test
    fun `engine settings use grouped custom layout with stable single line controls`() {
        val source = source("ui/downloads/DownloadManagementActivity.kt")
        val settings = source.substringAfter("private fun showSettingsDialog")
            .substringBefore("private fun requestDirectory")
        val layout = resource("layout/dialog_download_settings.xml")

        // 设置页必须通过可审查 XML 定义层级，不再在 Activity 中动态堆叠默认控件。
        assertTrue(settings.contains("R.layout.dialog_download_settings"))
        assertFalse(source.contains("private fun numberSettingRow"))
        assertTrue(layout.contains("@drawable/bg_download_settings_card"))
        assertEquals(2, Regex("<Switch\\b").findAll(layout).count())
        assertEquals(2, Regex("<RadioButton\\b").findAll(layout).count())

        // 两个数值框、标题和辅助文案均单行，狭屏不会再把范围拆到第二行。
        assertTrue(layout.contains("@+id/download_settings_connections_input"))
        assertTrue(layout.contains("@+id/download_settings_tasks_input"))
        assertTrue(layout.contains("@string/download_settings_connections_description"))
        assertTrue(layout.contains("@string/download_settings_tasks_description"))
        assertTrue(Regex("android:maxLines=\"1\"").findAll(layout).count() >= 8)
        assertTrue(layout.contains("android:orientation=\"horizontal\""))

        // 设置页不得复用底部工具栏的超小 Switch 素材；条件行仍保留 48dp 触控高度。
        assertFalse(layout.contains("switch_thumb_compact"))
        assertFalse(layout.contains("switch_track_compact"))
        assertEquals(2, Regex("android:layout_height=\"48dp\"").findAll(layout).count())
        assertEquals(3, Regex("android:layout_height=\"60dp\"").findAll(layout).count())

        // 排序是单一外边框的分段控件：子项只绘制选中半区，中间使用 1dp 分割线。
        assertTrue(layout.contains("@drawable/bg_download_settings_segmented"))
        assertTrue(layout.contains("@drawable/bg_download_settings_segment_left"))
        assertTrue(layout.contains("@drawable/bg_download_settings_segment_right"))
        assertTrue(layout.contains("@+id/download_settings_sort_divider"))
        assertTrue(layout.contains("android:layout_width=\"1dp\""))
        assertTrue(layout.contains("android:padding=\"1dp\""))
        assertFalse(layout.contains("bg_download_settings_sort_option"))
    }

    @Test
    fun `batch actions use a descriptive grouped dialog with a distinct file deletion state`() {
        val source = source("ui/downloads/DownloadManagementActivity.kt")
        val batchSource = source.substringAfter("private fun showBatchActions")
            .substringBefore("private fun performBatchAction")
        val dialog = resource("layout/dialog_download_batch_actions.xml")
        val item = resource("layout/item_download_batch_action.xml")

        // 当前分类和任务数先于动作展示，避免把“当前页”误解成分页范围。
        assertTrue(batchSource.contains("R.layout.dialog_download_batch_actions"))
        assertTrue(batchSource.contains("R.string.download_batch_summary"))
        assertFalse(batchSource.contains("setItems("))
        assertTrue(dialog.contains("@+id/download_batch_summary"))
        assertTrue(dialog.contains("@drawable/bg_download_settings_card"))

        // 动作标题与结果说明分层，整行维持大于系统最小触控目标的高度。
        assertTrue(item.contains("@+id/download_batch_action_title"))
        assertTrue(item.contains("@+id/download_batch_action_description"))
        assertTrue(item.contains("android:minHeight=\"64dp\""))
        assertTrue(item.contains("?android:attr/selectableItemBackground"))

        // 只有会删除本地文件的动作使用错误色，删除前仍进入原有确认流程。
        assertTrue(batchSource.contains("if (action.deletesFiles)"))
        assertTrue(source.contains("BatchAction.DELETE_FILE -> confirmDelete(rows, true)"))
        assertTrue(source.contains("BatchAction.DELETE_RECORD -> confirmDelete(rows, false)"))
    }

    @Test
    fun `completed rows open on click and support individual deletion`() {
        val source = source("ui/downloads/DownloadManagementActivity.kt")
        val provider = source("provider/DownloadTaskProvider.kt")
        val contract = source("domain/download/tasks/DownloadTaskContract.kt")
        val layout = resource("layout/item_download_task.xml")
        val manifest = projectFile("src/main/AndroidManifest.xml", "app/src/main/AndroidManifest.xml")

        // 完成行整行仍负责打开；行按钮与长按进入同一完成项菜单，删除仍区分记录与文件。
        assertTrue(source.contains("if (row.status == \"COMPLETED\") openCompletedOutput(row)"))
        assertTrue(source.contains("\"COMPLETED\" -> showCompletedActions(row)"))
        assertTrue(source.contains("CompletedAction.DELETE_RECORD -> confirmDelete(listOf(row), deleteFile = false)"))
        assertTrue(source.contains("CompletedAction.DELETE_FILE -> confirmDelete(listOf(row), deleteFile = true)"))
        assertTrue(source.contains("if (rows.size == 1) taskCall(method, rows.single().taskId)"))
        assertTrue(layout.contains("@+id/download_task_size"))
        assertTrue(layout.contains("android:layout_height=\"48dp\""))
        assertTrue(layout.contains("android:textSize=\"12sp\""))
        // 行内按钮不能抢占 ListView 焦点，否则整行点击与长按全部失效。
        assertTrue(layout.contains("android:descendantFocusability=\"blocksDescendants\""))

        // 完成项菜单提供打开、分享、路径复制与尝试打开目录，不重新引入全盘访问。
        assertTrue(source.contains("list.setOnItemLongClickListener"))
        assertTrue(source.contains("CompletedAction.OPEN -> openCompletedOutput(row)"))
        assertTrue(source.contains("CompletedAction.SHARE -> shareCompletedOutput(row)"))
        assertTrue(source.contains("Intent.ACTION_SEND"))
        assertTrue(source.contains("CompletedAction.COPY_PATH"))
        assertTrue(source.contains("CompletedAction.OPEN_LOCATION"))
        assertTrue(source.contains("DocumentsContract.Document.MIME_TYPE_DIR"))

        // 真实 URI 仅在 resolve_output 返回；列表展示的是工作目录与文件名拼接结果。
        assertTrue(contract.contains("RESULT_DISPLAY_PATH"))
        assertTrue(contract.contains("RESULT_DIRECTORY_URI"))
        assertTrue(provider.contains("DownloadDisplayPathPolicy.fromWorkingDirectory"))
        assertTrue(source.contains("resolvedOutputs[row.taskId]?.displayPath"))

        // APK 必须声明来源安装权限，仍由用户在系统设置中单独授权。
        assertTrue(manifest.contains("android.permission.REQUEST_INSTALL_PACKAGES"))
        assertTrue(source.contains("packageManager.canRequestPackageInstalls()"))
        assertTrue(source.contains("Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES"))
        assertTrue(source.contains("FLAG_GRANT_READ_URI_PERMISSION"))
    }

    @Test
    fun `list rows show file type, failure reason and accessible single actions`() {
        val source = source("ui/downloads/DownloadManagementActivity.kt")
        val layout = resource("layout/item_download_task.xml")
        val client = source("ui/downloads/DownloadTaskClient.kt")

        // 行布局包含类别图标、状态、百分比，主操作为带圆角状态面的图标按钮。
        assertTrue(layout.contains("@+id/download_task_icon"))
        assertTrue(layout.contains("@+id/download_task_status"))
        assertTrue(layout.contains("@+id/download_task_percent"))
        assertTrue(layout.contains("<ImageButton"))
        assertTrue(layout.contains("@drawable/bg_toolbar_action_state"))
        assertTrue(source.contains("DownloadFileType.classify(row.displayName, row.mimeType)"))

        // 失败原因来自 Provider 的终态错误码列，经本地化映射后展示。
        assertTrue(client.contains("DownloadTaskContract.COLUMN_FAILURE_CODE"))
        assertTrue(source.contains("DownloadFailureMessages.reasonFor(row.failureCode)"))

        // 图标按钮与整行都提供朗读文本，按钮描述包含文件名。
        assertTrue(source.contains("holder.action.contentDescription"))
        assertTrue(source.contains("view.contentDescription"))
        assertTrue(source.contains("R.string.download_cancel_action_description"))
    }

    @Test
    fun `page feedback uses inline snackbar and terminal notifications open the matching filter`() {
        val source = source("ui/downloads/DownloadManagementActivity.kt")
        val layout = resource("layout/activity_download_management.xml")
        val worker = source("data/download/tasks/PersistentDownloadWorker.kt")
        val notifier = source("data/download/tasks/DownloadResultNotifier.kt")

        // 页内提示条、空状态与活动摘要均由布局声明，提示条带就地动作。
        assertTrue(layout.contains("@+id/download_snackbar"))
        assertTrue(layout.contains("@+id/download_snackbar_action"))
        assertTrue(layout.contains("@+id/download_empty_action"))
        assertTrue(layout.contains("@+id/download_active_speed"))
        assertTrue(source.contains("viewModel.finished.observe"))
        assertTrue(source.contains("R.string.download_back_to_page"))

        // 冲突对话框是系统标准外壳，不能套用透明窗口背景。
        val fileConflict = source.substringAfter("private fun showFileConflict").substringBefore("private fun persistGrant")
        assertFalse(fileConflict.contains("styleDialog(dialog)"))

        // Worker 只在终态写入成功后通知；通知点击参数与下载页常量一致。
        assertTrue(worker.contains("DownloadResultNotifier.notifyCompleted"))
        assertTrue(worker.contains("if (failed) claimedDisplayName?.let { DownloadResultNotifier.notifyFailed"))
        val extra = Regex("EXTRA_INITIAL_FILTER = \"([^\"]+)\"")
        assertEquals(extra.find(notifier)?.groupValues?.get(1), extra.find(source)?.groupValues?.get(1))
        assertTrue(notifier.contains("\"com.leapsea.aibrowser.ui.downloads.DownloadManagementActivity\""))
        assertEquals(
            "com.leapsea.aibrowser.ui.downloads.DownloadManagementActivity",
            DownloadManagementActivity::class.java.name,
        )
    }

    private fun source(relativePath: String): String =
        // 同时支持从 app 模块目录或仓库根执行 Gradle 测试。
        listOf(File("src/main/java/com/leapsea/aibrowser/$relativePath"), File("app/src/main/java/com/leapsea/aibrowser/$relativePath"))
            .firstOrNull(File::isFile)?.readText() ?: error("Missing $relativePath")

    private fun resource(relativePath: String): String =
        // XML 契约与源码契约使用同一目录推导规则，确保 IDE 和 CI 执行结果一致。
        listOf(File("src/main/res/$relativePath"), File("app/src/main/res/$relativePath"))
            .firstOrNull(File::isFile)?.readText() ?: error("Missing $relativePath")

    private fun projectFile(vararg candidates: String): String = candidates.asSequence()
        .map(::File)
        .firstOrNull(File::isFile)
        ?.readText()
        ?: error("Missing project file: ${candidates.joinToString()}")
}
