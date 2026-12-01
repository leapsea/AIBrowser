package com.leapsea.aibrowser.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.net.Uri
import android.widget.Button
import android.widget.TextView
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.backup.BrowserDataBackup
import com.leapsea.aibrowser.domain.backup.BrowserDataBackupPolicy
import com.leapsea.aibrowser.domain.backup.CookieBackup
import com.leapsea.aibrowser.domain.backup.CookieBackupStatus
import com.leapsea.aibrowser.domain.browsingdata.BrowsingDataCategory
import com.leapsea.aibrowser.domain.browsingdata.BrowsingDataClearCoordinator
import com.leapsea.aibrowser.domain.browsingdata.BrowsingDataClearRequest
import com.leapsea.aibrowser.domain.translation.TranslationModelCleaner
import com.leapsea.aibrowser.ui.browsingdata.BrowsingDataClearRegistry
import java.io.ByteArrayOutputStream

/**
 * 设置页“隐私”分区的绑定器：按类别清理浏览数据，以及浏览器数据的备份导出与覆盖式导入。
 *
 * 从 SettingsActivity 拆出。系统文档选择器的启动器必须在 Activity 构造期注册，因此仍由 Activity 持有，
 * 本类只通过 [launchExport]/[launchImport] 发起选择，并由 Activity 把选择结果转交
 * [exportBrowserData]/[readBrowserDataBackup]。导入校验通过后只登记进程内一次性恢复令牌，
 * 经 [onRestoreStaged] 交回宿主；设置页不持有 WebView，不能在这里清理旧会话或写入 Cookie。
 * 后台读写沿用进程级 I/O 执行器，回调回到主线程后先检查 Activity 是否已销毁再触碰视图。
 *
 * @param launchExport 以建议文件名启动“创建文档”选择器。
 * @param launchImport 以允许的 MIME 类型启动“打开文档”选择器。
 * @param onRestoreStaged 恢复令牌登记成功后交给宿主，由宿主携带令牌结束设置页并返回浏览页。
 */
internal class PrivacySettingsSection(
    private val activity: Activity,
    private val graph: AppGraph,
    private val launchExport: (String) -> Unit,
    private val launchImport: (Array<String>) -> Unit,
    private val onRestoreStaged: (String) -> Unit,
) {
    private lateinit var browsingDataStatus: TextView
    private lateinit var browserDataTransferStatus: TextView
    private lateinit var exportBrowserDataButton: Button
    private lateinit var importBrowserDataButton: Button
    // 文件选择、读写与待确认状态共用此门，避免同一 Activity 内出现并发传输。
    private var browserDataTransferInProgress = false

    /** 查找本分区 View 并注册交互；布局缺失时会在打开设置页时立即暴露。 */
    fun bind() {
        browsingDataStatus = activity.findViewById(R.id.browsing_data_status)
        browserDataTransferStatus = activity.findViewById(R.id.browser_data_transfer_status)
        exportBrowserDataButton = activity.findViewById(R.id.export_browser_data_button)
        importBrowserDataButton = activity.findViewById(R.id.import_browser_data_button)
        // “选择清除项”列出全部类别（含翻译语言包）且不预选；“全部清除”只列网页数据并全部预选，
        // 不会连带删除需要重新下载的翻译语言包。二者都要经过同一确认流程。
        activity.findViewById<Button>(R.id.clear_browsing_data_button).setOnClickListener {
            showBrowsingDataSelection(BrowsingDataCategory.entries, emptySet())
        }
        activity.findViewById<Button>(R.id.clear_all_browsing_data_button).setOnClickListener {
            val browserData = BrowsingDataCategory.entries.filter { it in BrowsingDataCategory.browserData }
            showBrowsingDataSelection(browserData, browserData.toSet())
        }
        exportBrowserDataButton.setOnClickListener {
            showBrowserDataExportWarning()
        }
        importBrowserDataButton.setOnClickListener {
            launchImport(
                arrayOf("application/json", "text/json", "text/plain", "application/octet-stream")
            )
        }
    }

    /**
     * 在创建文档前展示明文 Cookie 风险，取消时不会留下空文件。
     * 文件名只是系统选择器的建议值，应用不会缓存最终路径。
     * 由用户在系统选择器中决定 Provider 和存放位置。
     * 这一步不读取数据库，因此尚不存在可被其他页面观察到的快照。
     */
    private fun showBrowserDataExportWarning() {
        AlertDialog.Builder(activity)
            .setTitle(R.string.browser_data_export_warning_title)
            .setMessage(R.string.browser_data_export_warning_message)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.browser_data_export_choose) { _, _ ->
                launchExport(BrowserDataTransferContract.defaultExportFileName())
            }
            .show()
    }

    /**
     * ProfileStore 的 Profile 取得要求主线程，实际 JSON 生成和 SAF 写入则移到 I/O 线程。
     * Cookie 捕获失败不阻断其他数据导出，文档会以 UNSUPPORTED 显式记录该能力结果。
     */
    fun exportBrowserData(uri: Uri) {
        if (!beginBrowserDataTransfer()) return
        browserDataTransferStatus.setText(R.string.browser_data_exporting)
        val groups = graph.browserTabRepository.listGroups()
        val tabs = graph.browserTabRepository.listTabs()
        val cookies = runCatching { graph.webViewCookieBackupGateway.capture(groups, tabs) }
            .getOrElse {
                CookieBackup(
                    status = CookieBackupStatus.UNSUPPORTED,
                    profileMode = graph.webViewCookieBackupGateway.currentProfileMode(),
                    reason = "COOKIE_CAPTURE_FAILED",
                    boundaries = emptyList(),
                )
            }
        graph.ioExecutor.execute {
            runCatching {
                val document = graph.browserDataBackupCoordinator.exportDocument(cookies)
                val bytes = document.json.toByteArray(Charsets.UTF_8)
                require(bytes.size <= BrowserDataBackupPolicy.MAX_JSON_BYTES) { "BACKUP_JSON_TOO_LARGE" }
                requireNotNull(activity.contentResolver.openOutputStream(uri, "wt")) { "BACKUP_OUTPUT_UNAVAILABLE" }
                    .use { stream -> stream.write(bytes); stream.flush() }
                document.backup
            }.onSuccess { backup ->
                activity.runOnUiThread {
                    if (activity.isDestroyed) return@runOnUiThread
                    endBrowserDataTransfer()
                    browserDataTransferStatus.text = getString(
                        R.string.browser_data_exported,
                        backup.core.groups.size,
                        backup.core.tabs.size,
                        backup.core.bookmarks.size,
                        cookieExportStatus(backup.cookies.status),
                    )
                }
            }.onFailure {
                activity.runOnUiThread {
                    if (!activity.isDestroyed) {
                        endBrowserDataTransfer()
                        browserDataTransferStatus.setText(R.string.browser_data_export_failed)
                    }
                }
            }
        }
    }

    /**
     * 从系统返回的一次性 URI 读取受大小限制的 UTF-8 JSON。
     * 解码、结构校验和领域校验都在 I/O 线程执行。
     * 校验完成后仅保留不可变备份对象，原 URI 不进入后续流程。
     * 因此确认对话框停留期间既不占用文件句柄，也不依赖目录权限。
     */
    fun readBrowserDataBackup(uri: Uri) {
        if (!beginBrowserDataTransfer()) return
        browserDataTransferStatus.setText(R.string.browser_data_reading)
        graph.ioExecutor.execute {
            // 解码和完整校验都在后台完成，确认前不会改写数据库或偏好设置。
            runCatching {
                val json = requireNotNull(activity.contentResolver.openInputStream(uri)) { "BACKUP_INPUT_UNAVAILABLE" }
                    .use(::readBoundedBackupJson)
                graph.browserDataBackupCoordinator.parseAndValidate(json)
            }.onSuccess { backup ->
                activity.runOnUiThread {
                    if (!activity.isDestroyed) {
                        endBrowserDataTransfer()
                        showBrowserDataImportConfirmation(backup)
                    }
                }
            }.onFailure {
                activity.runOnUiThread {
                    if (!activity.isDestroyed) {
                        endBrowserDataTransfer()
                        browserDataTransferStatus.setText(R.string.browser_data_import_invalid)
                    }
                }
            }
        }
    }

    /** 输入流在内存分配过大前立即拒绝，不依赖 Provider 声明的文件大小。 */
    private fun readBoundedBackupJson(input: java.io.InputStream): String {
        val output = ByteArrayOutputStream()
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        var total = 0
        while (true) {
            val count = input.read(buffer)
            if (count < 0) break
            total += count
            require(total <= BrowserDataBackupPolicy.MAX_JSON_BYTES) { "BACKUP_JSON_TOO_LARGE" }
            output.write(buffer, 0, count)
        }
        return output.toString(Charsets.UTF_8.name())
    }

    /**
     * 用已验证对象生成覆盖式导入摘要，不再重复读取外部文档。
     * 摘要只展示数据规模和 Cookie 能力，避免敏感值出现在界面。
     * 下载目录会被清空的行为由固定文案明确告知用户。
     * 取消确认只丢弃内存对象，不产生持久化副作用。
     */
    private fun showBrowserDataImportConfirmation(backup: BrowserDataBackup) {
        browserDataTransferStatus.text = ""
        // 确认页仅显示条目数量和 Cookie 能力，不回显网址或 Cookie 内容。
        AlertDialog.Builder(activity)
            .setTitle(R.string.browser_data_import_confirm_title)
            .setMessage(
                getString(
                    R.string.browser_data_import_confirm_message,
                    backup.core.groups.size,
                    backup.core.tabs.size,
                    backup.core.bookmarks.size,
                    backup.core.searchEngines.size,
                    cookieExportStatus(backup.cookies.status),
                )
            )
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.browser_data_import_confirm) { _, _ ->
                restoreBrowserData(backup)
            }
            .show()
    }

    /**
     * 将已验证快照登记为进程内一次性恢复任务，并把 token 交回 Browser。
     * Settings 不持有 WebView，不能在这里安全清理旧会话或写入 Cookie。
     * token 不包含 JSON、Cookie 或目录地址，也不会写入 savedInstanceState。
     * Browser 消费 token 后先销毁旧运行态，再开始数据库覆盖事务。
     */
    private fun restoreBrowserData(backup: BrowserDataBackup) {
        if (!beginBrowserDataTransfer()) return
        browserDataTransferStatus.setText(R.string.browser_data_importing)
        graph.ioExecutor.execute {
            // Settings 不拥有 WebView；验证后的对象以进程内令牌交回 Browser 串行恢复。
            runCatching { graph.browserDataBackupCoordinator.stageRestore(backup) }
                .onSuccess { token ->
                    activity.runOnUiThread {
                        if (activity.isDestroyed) return@runOnUiThread
                        onRestoreStaged(token)
                    }
                }
                .onFailure {
                    activity.runOnUiThread {
                        if (!activity.isDestroyed) {
                            endBrowserDataTransfer()
                            browserDataTransferStatus.setText(R.string.browser_data_import_failed)
                        }
                    }
                }
        }
    }

    /** 文件读写和覆盖恢复共用一个串行门，避免用户快速点击排队多次导入。 */
    private fun beginBrowserDataTransfer(): Boolean {
        if (browserDataTransferInProgress) return false
        browserDataTransferInProgress = true
        exportBrowserDataButton.isEnabled = false
        importBrowserDataButton.isEnabled = false
        return true
    }

    private fun endBrowserDataTransfer() {
        // 只恢复当前存活页面的交互状态，销毁后的回调会在调用方提前退出。
        browserDataTransferInProgress = false
        exportBrowserDataButton.isEnabled = true
        importBrowserDataButton.isEnabled = true
    }

    private fun cookieExportStatus(status: CookieBackupStatus): String = getString(
        // 导出结果与导入确认复用同一套用户可见能力说明。
        when (status) {
            CookieBackupStatus.COMPLETE -> R.string.browser_data_cookie_complete
            CookieBackupStatus.PARTIAL -> R.string.browser_data_cookie_partial
            CookieBackupStatus.UNSUPPORTED -> R.string.browser_data_cookie_unavailable
        }
    )

    private fun showBrowsingDataSelection(
        categories: List<BrowsingDataCategory>,
        initialSelection: Set<BrowsingDataCategory>,
    ) {
        val checked = BooleanArray(categories.size) { categories[it] in initialSelection }
        AlertDialog.Builder(activity)
            .setTitle(R.string.browsing_data_selection_title)
            .setMultiChoiceItems(categories.map(::browsingDataCategoryLabel).toTypedArray(), checked) { _, index, isChecked ->
                checked[index] = isChecked
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.browsing_data_continue) { _, _ ->
                val selected = categories.filterIndexed { index, _ -> checked[index] }.toSet()
                if (selected.isEmpty()) {
                    browsingDataStatus.setText(R.string.browsing_data_select_at_least_one)
                } else {
                    showBrowsingDataConfirmation(BrowsingDataClearRequest(selected))
                }
            }
            .show()
    }

    private fun showBrowsingDataConfirmation(request: BrowsingDataClearRequest) {
        AlertDialog.Builder(activity)
            .setTitle(R.string.browsing_data_confirmation_title)
            .setMessage(
                getString(
                    R.string.browsing_data_confirmation_message,
                    request.categories
                        .sortedBy(BrowsingDataCategory::ordinal)
                        .joinToString(
                            separator = getString(R.string.browsing_data_category_separator),
                            transform = ::browsingDataCategoryLabel,
                        ),
                )
            )
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.browsing_data_confirm_clear) { _, _ ->
                clearBrowsingData(request)
            }
            .show()
    }

    /**
     * 网页数据交给浏览器网关清理，翻译语言包交给翻译进程删除，两部分都完成后汇总结果。
     * 只勾选翻译语言包时不需要浏览器在线。
     */
    private fun clearBrowsingData(request: BrowsingDataClearRequest) {
        val clearsBrowserData = request.categories.any { it in BrowsingDataCategory.browserData }
        val clearsTranslationModels = BrowsingDataCategory.TRANSLATION_MODELS in request.categories
        val gateway = BrowsingDataClearRegistry.current()
        if (clearsBrowserData && gateway == null) {
            browsingDataStatus.setText(R.string.browsing_data_browser_unavailable)
            return
        }
        browsingDataStatus.setText(R.string.browsing_data_clearing)
        var pending = (if (clearsBrowserData) 1 else 0) + (if (clearsTranslationModels) 1 else 0)
        var translationFailed = false
        // 两个回调可能来自不同线程，统一切回主线程计数，最后一个完成时投影结果。
        fun finishOne() = activity.runOnUiThread {
            pending -= 1
            if (pending > 0) return@runOnUiThread
            val labels = request.categories
                .sortedBy(BrowsingDataCategory::ordinal)
                .joinToString(
                    separator = getString(R.string.browsing_data_category_separator),
                    transform = ::browsingDataCategoryLabel,
                )
            browsingDataStatus.text = if (translationFailed) {
                getString(R.string.browsing_data_translation_models_failed)
            } else {
                getString(R.string.browsing_data_cleared, labels)
            }
        }
        if (clearsBrowserData) BrowsingDataClearCoordinator(requireNotNull(gateway)).clear(request) { finishOne() }
        if (clearsTranslationModels) {
            TranslationModelCleaner(graph.translationModelManager).deleteAll { result ->
                if (result.isFailure) translationFailed = true
                // 同步翻译设置页的模型状态，删除后的列表与占用立即更新。
                graph.translationModelManagementCoordinator.refresh()
                finishOne()
            }
        }
    }

    private fun browsingDataCategoryLabel(category: BrowsingDataCategory): String = when (category) {
        BrowsingDataCategory.COOKIES -> getString(R.string.browsing_data_category_cookies)
        BrowsingDataCategory.CACHE -> getString(R.string.browsing_data_category_cache)
        BrowsingDataCategory.SITE_STORAGE -> getString(R.string.browsing_data_category_site_storage)
        BrowsingDataCategory.HISTORY -> getString(R.string.browsing_data_category_history)
        BrowsingDataCategory.TRANSLATION_MODELS -> getString(R.string.browsing_data_category_translation_models)
    }

    /** 文案统一按宿主 Activity 的语言配置解析，保证与设置页其他文本一致。 */
    private fun getString(resId: Int, vararg formatArgs: Any): String = activity.getString(resId, *formatArgs)
}
