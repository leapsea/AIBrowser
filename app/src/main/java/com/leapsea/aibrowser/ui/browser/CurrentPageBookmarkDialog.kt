package com.leapsea.aibrowser.ui.browser

import android.app.AlertDialog
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.automation.RuleValidator
import com.leapsea.aibrowser.domain.bookmarks.BookmarkIconPolicy
import com.leapsea.aibrowser.domain.bookmarks.HomePagePolicy
import com.leapsea.aibrowser.ui.bookmarks.BookmarkFolderPickerDialog
import com.leapsea.aibrowser.ui.tabs.TabSessionManager

/**
 * 当前页面收藏对话框的唯一所有者：新增时选择目录、编辑已有收藏的标题与地址、移除收藏，
 * 以及把同站点的已捕获网页图标保存为收藏图标。
 *
 * 从 BrowserActivity 拆出后，Activity 只在更多菜单的“收藏当前页”入口调用 [showBookmarkDialog]，
 * 并在销毁时调用 [dismiss]；对话框同一时刻只保留一个实例，目录选择器随宿主对话框一起关闭。
 * 所有仓储写入都在用户点击确认后同步执行，成功后通知宿主刷新已打开的内置首页。
 *
 * @param sessionManager 返回已装配的 TabSessionManager；数据恢复等待页返回 null。
 * @param isInternalHomeUrl 判断内置首页，内置页不可收藏。
 * @param capturedFavicon 按 tabId 读取内存中的网页图标，仅同站点时保存为收藏图标。
 * @param hideOverlays 打开对话框前收起底部弹框与软键盘，避免与对话框叠加。
 * @param reloadInternalHomeTabs 收藏或目录变化后重载已打开的内置首页。
 */
internal class CurrentPageBookmarkDialog(
    private val activity: ComponentActivity,
    private val graph: AppGraph,
    private val sessionManager: () -> TabSessionManager?,
    private val isInternalHomeUrl: (String) -> Boolean,
    private val capturedFavicon: (String) -> BrowserActivity.CapturedFavicon?,
    private val hideOverlays: () -> Unit,
    private val reloadInternalHomeTabs: () -> Unit,
) {
    // 当前显示中的对话框；关闭监听只在仍指向自身时置空，避免覆盖随后新开的实例。
    private var bookmarkDialog: AlertDialog? = null

    // 调用方均在 TabSessionManager 装配后进入；未装配时 requireNotNull 与原 lateinit 访问同样立即失败。
    private val tabManager: TabSessionManager get() = requireNotNull(sessionManager())

    /** Activity 销毁时关闭对话框，目录选择器由关闭监听一并关闭。 */
    fun dismiss() {
        bookmarkDialog?.dismiss()
        bookmarkDialog = null
    }

    /**
     * 打开当前页收藏对话框：已收藏的页面进入编辑模式并提供移除按钮，未收藏的页面额外展开目录选择。
     * 只接受通过 HTTP(S) 校验的真实页面 URL；内置首页或无效地址只提示不可收藏。
     */
    fun showBookmarkDialog() {
        hideOverlays()
        bookmarkDialog?.dismiss()

        val tab = tabManager.activeTab()
            ?: return toast(getString(R.string.bookmark_current_unavailable))
        val rawCurrentUrl = tab.webView.url ?: tab.url
        if (isInternalHomeUrl(rawCurrentUrl)) {
            return toast(getString(R.string.bookmark_current_unavailable))
        }
        val currentUrl = runCatching {
            RuleValidator.requireHttpUrl(rawCurrentUrl).toString()
        }.getOrNull() ?: return toast(getString(R.string.bookmark_current_unavailable))
        // 以规范化 URL 查询，决定对话框处于新增还是编辑模式。
        val existing = graph.bookmarkRepository.findByUrl(currentUrl)
        val content = activity.layoutInflater.inflate(R.layout.dialog_bookmarks, null)
        val titleInput = content.findViewById<EditText>(R.id.bookmark_dialog_title_input)
        val urlInput = content.findViewById<EditText>(R.id.bookmark_dialog_url_input)
        var selectedFolderId: String? = null
        var folderPrompt: BookmarkFolderPickerDialog? = null
        if (existing == null) {
            // 目录浏览、在当前目录创建和最终选择均由同一个选择器承载。
            content.findViewById<View>(R.id.bookmark_dialog_folder_controls).visibility = View.VISIBLE
            val folderSelect = content.findViewById<Button>(R.id.bookmark_dialog_folder_select)
            folderSelect.setOnClickListener {
                val ownerDialog = bookmarkDialog ?: return@setOnClickListener
                folderPrompt?.dismiss()
                folderPrompt = BookmarkFolderPickerDialog(
                    activity = activity,
                    repository = graph.bookmarkRepository,
                    initialFolderId = selectedFolderId,
                    onSelected = { folder, label ->
                        if (bookmarkDialog === ownerDialog && ownerDialog.isShowing) {
                            selectedFolderId = folder?.id
                            folderSelect.text = label
                        }
                    },
                    onFolderCreated = reloadInternalHomeTabs,
                ).also { it.show() }
            }
        }
        // 标题优先沿用已有收藏，其次是网页实时标题、Tab 标题，最后回退到 URL。
        titleInput.setText(
            existing?.title
                ?: tab.webView.title.orEmpty().ifBlank { tab.title }.ifBlank { currentUrl }
        )
        urlInput.setText(existing?.url ?: currentUrl)

        val builder = AlertDialog.Builder(activity)
            .setTitle(R.string.bookmark_editor_title)
            .setView(content)
            .setPositiveButton(R.string.bookmark_save, null)
            .setNegativeButton(R.string.bookmark_dialog_close, null)
        if (existing != null) builder.setNeutralButton(R.string.bookmark_current_remove, null)
        val dialog = builder.create()
        bookmarkDialog = dialog
        dialog.setOnDismissListener {
            folderPrompt?.dismiss()
            if (bookmarkDialog === dialog) bookmarkDialog = null
        }
        dialog.show()
        // 覆盖确认按钮的默认关闭行为：校验或写入失败时保留对话框，供用户修改后重试。
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            runCatching {
                // 用户可能修改了地址；与首页设置共用同一规范化规则，并拒绝与其他收藏重复。
                val normalizedUrl = HomePagePolicy.customUrl(urlInput.text.toString()).url
                val duplicate = graph.bookmarkRepository.findByUrl(normalizedUrl)
                if (duplicate != null && duplicate.id != existing?.id) {
                    throw AppError.InvalidInput("BOOKMARK_URL_ALREADY_SAVED")
                }
                // 只有与最终地址同站点的已捕获图标才保存；否则沿用已有收藏的图标路径。
                val captured = capturedFavicon(tab.id)
                val capturedPath = captured
                    ?.takeIf { BookmarkIconPolicy.isSameSite(it.pageUrl, normalizedUrl) }
                    ?.let { graph.bookmarkIconStore.save(normalizedUrl, it.png) }
                val iconPath = capturedPath
                    ?: BookmarkIconPolicy.existingPathFor(normalizedUrl, existing)
                if (existing == null) {
                    graph.bookmarkRepository.createBookmark(
                        selectedFolderId, normalizedUrl, titleInput.text.toString(), iconPath,
                    )
                } else {
                    graph.bookmarkRepository.update(
                        id = existing.id,
                        url = normalizedUrl,
                        title = titleInput.text.toString(),
                        iconPath = iconPath,
                    )
                }
            }.onSuccess {
                reloadInternalHomeTabs()
                toast(getString(if (existing == null) R.string.bookmark_added_short else R.string.bookmark_updated))
                dialog.dismiss()
            }.onFailure { error ->
                toast(
                    getString(
                        if (error.message == "BOOKMARK_URL_ALREADY_SAVED") {
                            R.string.bookmark_url_already_saved
                        } else {
                            R.string.bookmark_update_failed
                        }
                    )
                )
            }
        }
        // 移除按钮只在编辑模式存在，按原始收藏 URL 删除，不受用户编辑中的地址影响。
        if (existing != null) {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
                graph.bookmarkRepository.deleteByUrl(existing.url)
                reloadInternalHomeTabs()
                toast(getString(R.string.bookmark_removed))
                dialog.dismiss()
            }
        }
    }

    /** 收藏操作反馈统一使用短 Toast，与浏览页其他入口保持一致。 */
    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    /** 文案统一按宿主 Activity 的语言配置解析，保证与浏览页其他文本一致。 */
    private fun getString(resId: Int, vararg formatArgs: Any): String = activity.getString(resId, *formatArgs)
}
