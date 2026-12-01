package com.leapsea.aibrowser.ui.bookmarks

import android.app.AlertDialog
import android.view.View
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.ListView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 在一条可返回的目录路径中浏览、创建并选择收藏目标，不改动主收藏表单。 */
class BookmarkFolderPickerDialog(
    private val activity: ComponentActivity,
    private val repository: BookmarkRepository,
    private val initialFolderId: String?,
    private val onSelected: (BookmarkNode?, String) -> Unit,
    private val onFolderCreated: () -> Unit,
) {
    private companion object {
        const val MAX_LIST_HEIGHT_DP = 240
        const val MIN_LIST_HEIGHT_DP = 48
        const val WINDOW_HEIGHT_FRACTION = 3
    }

    // 弹窗的导航快照只在选择器存活期间有效；仓储是目录写入的唯一来源。
    private var dialog: AlertDialog? = null
    private var nameDialog: AlertDialog? = null
    private var navigation: BookmarkFolderNavigation? = null
    // 列表位置只映射本次渲染的直属目录，禁止用整棵树的位置定位点击目标。
    private var displayedFolders: List<BookmarkNode> = emptyList()
    // busy 同时阻断返回、进入和提交，避免异步写入时父目录发生变化。
    private var closed = false
    private var busy = true
    private lateinit var path: TextView
    private lateinit var up: Button
    private lateinit var list: ListView
    private lateinit var empty: TextView
    private lateinit var adapter: ArrayAdapter<String>

    fun show() {
        val content = activity.layoutInflater.inflate(R.layout.dialog_bookmark_folder_picker, null)
        path = content.findViewById(R.id.bookmark_folder_picker_path)
        up = content.findViewById(R.id.bookmark_folder_picker_up)
        list = content.findViewById(R.id.bookmark_folder_picker_list)
        empty = content.findViewById(R.id.bookmark_folder_picker_empty)
        // 限制列表占用的窗口高度，给路径、操作按钮和系统键盘保留空间。
        val windowHeight = activity.window.decorView.height.takeIf { it > 0 }
            ?: activity.resources.displayMetrics.heightPixels
        val density = activity.resources.displayMetrics.density
        val frame = content.findViewById<View>(R.id.bookmark_folder_picker_list_frame)
        frame.layoutParams = frame.layoutParams.apply {
            // 多窗口下按当前窗口计算，不按物理屏幕高度放大弹窗。
            height = minOf((MAX_LIST_HEIGHT_DP * density).toInt(), windowHeight / WINDOW_HEIGHT_FRACTION)
                .coerceAtLeast((MIN_LIST_HEIGHT_DP * density).toInt())
        }
        empty.visibility = View.GONE
        adapter = ArrayAdapter(activity, R.layout.item_bookmark_folder_picker, R.id.bookmark_folder_picker_row_title)
        list.adapter = adapter
        up.setOnClickListener { navigation?.up(); render() }
        list.setOnItemClickListener { _, _, position, _ ->
            // 行只能进入当前目录下正在显示的子目录；点击不会提前提交保存目标。
            displayedFolders.getOrNull(position)?.let { folder ->
                if (navigation?.enter(folder.id) == true) render()
            }
        }

        val picker = AlertDialog.Builder(activity)
            .setTitle(R.string.bookmark_folder_picker_title)
            .setView(content)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setNeutralButton(R.string.bookmark_folder_create, null)
            .setPositiveButton(R.string.bookmark_folder_picker_use_current, null)
            .create()
        dialog = picker
        picker.setOnDismissListener {
            // Activity 的协程可能仍在读取快照；关闭标记阻止旧结果回写新界面。
            closed = true
            nameDialog?.dismiss()
        }
        picker.setOnShowListener {
            // 自定义监听器使“新建收藏夹”保持选择器打开，便于继续深入和最终确认。
            picker.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { showCreateFolder() }
            picker.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val current = navigation ?: return@setOnClickListener
                // 浏览目录本身不改变主表单；只有明确确认才提交目标 ID。
                val separator = " ${activity.getString(R.string.bookmark_management_path_separator)} "
                val label = current.path(separator, activity.getString(R.string.bookmark_management_move_root))
                onSelected(current.currentFolder(), label)
                picker.dismiss()
            }
            render()
        }
        picker.show()
        activity.lifecycleScope.launch {
            // 收藏导入允许较大的树，快照和路径索引必须在后台构建。
            val result = withContext(Dispatchers.IO) {
                runCatching { BookmarkFolderNavigation(repository.snapshotTree().nodes, initialFolderId) }
            }
            if (closed || !picker.isShowing) return@launch
            result.onSuccess {
                navigation = it
                busy = false
                // 空状态跟随 ListView 的适配器数量，而不遮住已经加载的目录。
                list.emptyView = empty
                render()
            }.onFailure {
                Toast.makeText(activity, R.string.bookmark_management_load_failed, Toast.LENGTH_SHORT).show()
                picker.dismiss()
            }
        }
    }

    fun dismiss() {
        // 主收藏弹窗关闭时同步收起子弹窗，避免留下脱离主流程的选择器。
        closed = true
        nameDialog?.dismiss()
        dialog?.dismiss()
    }

    /** 每次只显示当前目录的直接子目录；返回一级和选择当前目录是独立动作。 */
    private fun render() {
        val current = navigation
        if (current != null) {
            val separator = " ${activity.getString(R.string.bookmark_management_path_separator)} "
            path.text = current.path(separator, activity.getString(R.string.bookmark_management_move_root))
            displayedFolders = current.children()
            // 批量替换子目录，避免清空和追加时各刷新一次列表。
            adapter.setNotifyOnChange(false)
            adapter.clear()
            adapter.addAll(displayedFolders.map(BookmarkNode::title))
            adapter.notifyDataSetChanged()
            list.setSelection(0)
        }
        up.isEnabled = !busy && current?.currentFolderId != null
        list.isEnabled = !busy
        // 加载完成前不允许把默认的根目录误认为用户选中的目标。
        dialog?.getButton(AlertDialog.BUTTON_NEUTRAL)?.isEnabled = !busy
        dialog?.getButton(AlertDialog.BUTTON_POSITIVE)?.isEnabled = !busy
    }

    private fun showCreateFolder() {
        val current = navigation ?: return
        // 父目录取自打开命名弹窗时的导航位置；忙碌期间禁止切换目录。
        val parentId = current.currentFolderId
        val input = EditText(activity).apply { hint = activity.getString(R.string.bookmark_folder_name_hint) }
        val prompt = AlertDialog.Builder(activity)
            .setTitle(R.string.bookmark_folder_create_title)
            .setView(input)
            .setNegativeButton(R.string.dialog_cancel, null)
            .setPositiveButton(R.string.bookmark_folder_create, null)
            .create()
        nameDialog = prompt
        prompt.setOnDismissListener { if (nameDialog === prompt) nameDialog = null }
        prompt.setOnShowListener {
            val create = prompt.getButton(AlertDialog.BUTTON_POSITIVE)
            create.setOnClickListener createClick@{
                val title = input.text.toString().trim()
                if (title.isEmpty()) {
                    input.error = activity.getString(R.string.bookmark_folder_name_required)
                    return@createClick
                }
                busy = true
                create.isEnabled = false
                render()
                activity.lifecycleScope.launch {
                    val result = withContext(Dispatchers.IO) {
                        runCatching { repository.createFolder(parentId, title) }
                    }
                    // 写入已提交后，无论选择器是否关闭，都通知浏览器刷新首页目录。
                    result.onSuccess { onFolderCreated() }
                    if (closed || dialog?.isShowing != true) return@launch
                    // 重建路径索引仍在后台执行，避免大目录树使主线程卡顿。
                    val updated: Result<Unit> = if (result.isSuccess) {
                        val folder = result.getOrThrow()
                        withContext(Dispatchers.IO) { runCatching { current.includeCreated(folder) } }
                    } else {
                        // 写入失败时保留命名弹窗和输入内容，方便原位修正后重试。
                        Result.failure(result.exceptionOrNull()!!)
                    }
                    if (closed || dialog?.isShowing != true) return@launch
                    busy = false
                    updated.onSuccess {
                        // 创建后进入新目录，仍需显式选择才能更改收藏保存位置。
                        render()
                        Toast.makeText(activity, R.string.bookmark_folder_created, Toast.LENGTH_SHORT).show()
                        prompt.dismiss()
                    }.onFailure {
                        render()
                        if (prompt.isShowing) {
                            create.isEnabled = true
                            input.error = activity.getString(R.string.bookmark_folder_create_failed)
                        }
                    }
                }
            }
        }
        prompt.show()
    }
}
