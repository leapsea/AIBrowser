package com.leapsea.aibrowser.ui.search

import android.app.AlertDialog
import android.content.ClipData
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Bundle
import android.os.SystemClock
import android.view.DragEvent
import android.view.LayoutInflater
import android.view.View
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.PopupMenu
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.viewModels
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.domain.search.SearchEngine
import com.leapsea.aibrowser.domain.search.SearchEngineDragAutoScrollPolicy
import com.leapsea.aibrowser.domain.search.SearchEngineDragOrderPolicy
import com.leapsea.aibrowser.domain.search.SearchEngineSelectionPolicy
import com.leapsea.aibrowser.ui.base.BaseChildActivity
import com.leapsea.aibrowser.ui.base.ScreenViewModelFactory

class SearchEngineManagementActivity : BaseChildActivity() {
    private val viewModel: SearchEngineManagementViewModel by viewModels {
        ScreenViewModelFactory {
            SearchEngineManagementViewModel(
                appGraph.searchEngineRepository,
                appGraph.searchEngineSelectionRepository,
            )
        }
    }
    // 空态和读失败提示独立于列表容器，错误恢复无需重新创建 Activity。
    private lateinit var state: TextView
    // 选择 LinearLayout 是为了避免为一个小型可排序集合引入 RecyclerView 依赖。
    private lateinit var enginesContainer: LinearLayout
    // 自动滚动只操作管理页自身的 ScrollView，不影响底层浏览页或系统滚动位置。
    private lateinit var managementScroll: ScrollView
    // 元数据快照支持 drop 后按 ID 更新顺序，行 View 不承担领域数据所有权。
    private var engines: List<SearchEngine> = emptyList()
    // 这里保存的是已持久化偏好；null 与失效 ID 不能退化为“第一项”。
    private var selectedId: String? = null
    // 仅在一次平台拖放会话中持有，结束后立即释放以避免错误复用旧 View。
    private var draggedRow: View? = null
    // 拖拽开始前快照用于取消恢复；成功持久化前不得把临时 View 顺序当作事实。
    private var dragOriginalIds: List<String>? = null
    // DROP 被目标接收不代表 SQLite 已成功提交，因此需要单独记录持久化结果。
    private var dragPersisted = false
    // 边缘滚动节流避免 LOCATION 事件在同一帧内重复累计，导致跨屏时跳跃过大。
    private var lastEdgeScrollAtMs = -EDGE_SCROLL_COOLDOWN_MS

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setChildContentView(R.layout.activity_search_engine_management, R.string.search_engine_management_title)
        state = findViewById(R.id.search_engine_state)
        enginesContainer = findViewById(R.id.search_engine_list)
        managementScroll = findViewById(R.id.search_engine_management_root)
        // 新增入口始终可用，即使本地列表读取失败也保留用户修复数据的路径。
        setChildIconAction(R.drawable.ic_add, R.string.search_engine_add) { showEditor(null) }
        viewModel.state.observe(this, ::renderState)
    }

    override fun onResume() {
        // 从编辑弹窗或设置页返回时重新读取，避免旧快照覆盖外部修改。
        super.onResume()
        viewModel.load()
    }

    private fun renderEngines() {
        viewModel.load()
    }

    private fun renderState(next: SearchEngineManagementState) {
        if (next.loadFailed) {
            enginesContainer.removeAllViews()
            state.setText(R.string.search_engine_load_failed)
            state.visibility = View.VISIBLE
            return
        }
        engines = next.engines
        selectedId = next.selectedId
        state.visibility = if (engines.isEmpty()) View.VISIBLE else View.GONE
        // 空列表不再展示冗长的功能说明，避免和顶部“新增”入口竞争注意力。
        if (engines.isEmpty()) state.setText(R.string.search_engine_empty_compact)
        renderRows()
    }

    private fun renderRows() {
        // 整体重建保持默认标签、更多菜单和无障碍边界与当前 position 同步。
        enginesContainer.removeAllViews()
        val resolvedId = SearchEngineSelectionPolicy.selected(engines, selectedId)?.id
        // 无效非空 selectedId 没有匹配行，用户可通过任意单选按钮恢复有效默认值。
        engines.forEach { engine -> enginesContainer.addView(engineRow(engine, engine.id == resolvedId)) }
    }

    private fun engineRow(engine: SearchEngine, isDefault: Boolean): View {
        // 每行只暴露一个默认控件，避免可点击整行与拖拽手柄产生手势歧义。
        val row = LayoutInflater.from(this).inflate(R.layout.item_search_engine, enginesContainer, false)
        // 行 tag 只存稳定 ID，拖拽时无需依赖会变化的 adapter position。
        row.tag = engine.id
        val content = row.findViewById<View>(R.id.search_engine_row_content)
        row.findViewById<TextView>(R.id.search_engine_name).text = engine.name
        row.findViewById<TextView>(R.id.search_engine_url).text = engine.searchUrlTemplate
        // URL 只作辅助识别，单行省略由布局承担，避免挤压默认单选触点。
        row.findViewById<TextView>(R.id.search_engine_default_label).visibility =
            if (isDefault) View.VISIBLE else View.GONE
        row.findViewById<RadioButton>(R.id.search_engine_default).apply {
            isChecked = isDefault
            contentDescription = getString(
                if (isDefault) R.string.search_engine_default_selected_description
                else R.string.search_engine_set_default_named,
                engine.name,
            )
            setOnClickListener { selectDefault(engine.id) }
        }
        row.findViewById<ImageButton>(R.id.search_engine_more).apply {
            contentDescription = getString(R.string.search_engine_more_actions_named, engine.name)
            setOnClickListener { anchor ->
            showActions(anchor, engine)
            }
        }
        // 长按而非单击保留手柄的可发现性，同时避免正常扫描列表时出现拖动。
        val dragHandle = row.findViewById<ImageButton>(R.id.search_engine_drag_handle)
        dragHandle.contentDescription = getString(R.string.search_engine_drag_handle_named, engine.name)
        dragHandle.setOnLongClickListener { beginDrag(row) }
        // drop 目标设在完整内容区，让拖动到标题或 URL 上都有相同的插入语义。
        content.setOnDragListener { _, event -> handleRowDrag(row, event) }
        // 手柄本身是可聚焦按钮，读屏动作挂在它上面才能实际被辅助技术发现。
        installAccessibilityMoves(dragHandle, row)
        return row
    }

    private fun beginDrag(row: View): Boolean {
        // 只有明确手柄可启动拖拽，避免点击默认单选框或更多操作时误排序。
        draggedRow = row
        dragOriginalIds = displayedIds()
        dragPersisted = false
        lastEdgeScrollAtMs = -EDGE_SCROLL_COOLDOWN_MS
        row.background = getDrawable(R.drawable.bg_search_engine_dragging)
        row.elevation = dp(4).toFloat()
        // ClipData 仅用于满足平台 drag API；真实源行来自受控的 localState。
        val started = row.startDragAndDrop(
            ClipData.newPlainText("search-engine-id", row.tag as String),
            View.DragShadowBuilder(row),
            row,
            0,
        )
        // 平台可能拒绝启动拖放；此时不会收到 ENDED 事件，必须在当前调用栈恢复状态。
        if (!started) finishDrag(restoreOriginal = true)
        return started
    }

    private fun handleRowDrag(targetRow: View, event: DragEvent): Boolean = when (event.action) {
        // localState 限制为本页面创建的行，拒绝来自其他应用的拖放内容。
        DragEvent.ACTION_DRAG_STARTED -> event.localState is View
        DragEvent.ACTION_DRAG_ENTERED -> {
            // 使用 ENTERED 提前反馈插入位置，用户无需精确落在窄小的行间分隔线上。
            val sourceRow = event.localState as? View
            if (sourceRow != null && sourceRow !== targetRow) moveRowAtTarget(sourceRow, targetRow)
            true
        }
        DragEvent.ACTION_DROP -> {
            // 成功与否由仓储事务决定；失败会从数据库重新绘制，而不是保留幻象顺序。
            dragPersisted = persistDisplayedOrder()
            true
        }
        DragEvent.ACTION_DRAG_LOCATION -> {
            // LOCATION 不改变行顺序，只用于让跨屏拖放逐步露出后续候选行。
            maybeAutoScroll(targetRow, event)
            true
        }
        DragEvent.ACTION_DRAG_ENDED -> {
            // 每个接受 STARTED 的目标都会收到 ENDED，只让源行负责收尾和一次恢复。
            if (draggedRow != null) finishDrag(restoreOriginal = !event.result || !dragPersisted)
            true
        }
        else -> true
    }

    private fun moveRowAtTarget(sourceRow: View, targetRow: View) {
        val reorderedIds = SearchEngineDragOrderPolicy.moveAtTarget(
            displayedIds(),
            sourceRow.tag as String,
            targetRow.tag as String,
        )
        // 纯策略负责方向语义；View 层仅按目标 ID 序列重新挂载行以避免索引计算重复。
        val rowsById = (0 until enginesContainer.childCount).associate { index ->
            val row = enginesContainer.getChildAt(index)
            (row.tag as String) to row
        }
        enginesContainer.removeAllViews()
        reorderedIds.forEach { enginesContainer.addView(rowsById.getValue(it)) }
    }

    private fun maybeAutoScroll(targetRow: View, event: DragEvent) {
        // DragEvent.y 是目标内容区局部坐标，必须转换到屏幕坐标才能与 ScrollView 边缘比较。
        val scrollLocation = IntArray(2).also(managementScroll::getLocationOnScreen)
        val rowLocation = IntArray(2).also(targetRow::getLocationOnScreen)
        val pointerScreenY = rowLocation[1] + event.y.toInt()
        val delta = SearchEngineDragAutoScrollPolicy.delta(
            pointerScreenY = pointerScreenY,
            containerTop = scrollLocation[1],
            containerBottom = scrollLocation[1] + managementScroll.height,
            thresholdPx = dp(EDGE_SCROLL_THRESHOLD_DP),
            stepPx = dp(EDGE_SCROLL_STEP_DP),
            nowMs = SystemClock.uptimeMillis(),
            lastScrollMs = lastEdgeScrollAtMs,
            cooldownMs = EDGE_SCROLL_COOLDOWN_MS,
        )
        // 小步滚动保留目标行的 ENTERED 顺序反馈，长列表也能逐行跨越而非突然跳到页尾。
        if (delta != 0) {
            managementScroll.scrollBy(0, delta)
            lastEdgeScrollAtMs = SystemClock.uptimeMillis()
        }
    }

    private fun persistDisplayedOrder(): Boolean {
        // 仅在 DROP 或无障碍动作结束后写一次，拖动经过多行不会产生多次 SQLite 事务。
        val ids = (0 until enginesContainer.childCount).map { index ->
            enginesContainer.getChildAt(index).tag as String
        }
        val saved = viewModel.reorder(ids)
        if (!saved) Toast.makeText(this, R.string.search_engine_reorder_failed, Toast.LENGTH_LONG).show()
        return saved
    }

    private fun finishDrag(restoreOriginal: Boolean) {
        // 取消或写入失败必须回到数据库快照，不能保留用户看见但没有保存的临时顺序。
        if (restoreOriginal) {
            dragOriginalIds?.let { originalIds ->
                engines = originalIds.mapNotNull { id -> engines.firstOrNull { it.id == id } }
            }
            renderRows()
        }
        // 使用透明背景而非重新 inflate，避免拖放结束时丢失当前行的触摸焦点。
        // ACTION_DRAG_ENDED 无论 drop 是否成功都会发生，必须恢复阴影和 elevation。
        draggedRow?.apply {
            background = ColorDrawable(Color.TRANSPARENT)
            elevation = 0f
        }
        draggedRow = null
        dragOriginalIds = null
        dragPersisted = false
    }

    private fun installAccessibilityMoves(content: View, row: View) {
        // 手柄长按无法被部分辅助技术可靠触发，因此行内容提供等价的离散移动动作。
        content.accessibilityDelegate = object : View.AccessibilityDelegate() {
            override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(host, info)
                val index = enginesContainer.indexOfChild(row)
                // 不注册越界动作，读屏用户不会得到实际无效的“上移”或“下移”。
                if (index > 0) {
                    info.addAction(
                        AccessibilityNodeInfo.AccessibilityAction(
                            MOVE_UP_ACTION_ID,
                            getString(R.string.search_engine_move_up),
                        )
                    )
                }
                if (index in 0 until enginesContainer.childCount - 1) {
                    info.addAction(
                        AccessibilityNodeInfo.AccessibilityAction(
                            MOVE_DOWN_ACTION_ID,
                            getString(R.string.search_engine_move_down),
                        )
                    )
                }
            }

            override fun performAccessibilityAction(host: View, action: Int, arguments: Bundle?): Boolean = when (action) {
                MOVE_UP_ACTION_ID -> moveRowForAccessibility(row, -1)
                MOVE_DOWN_ACTION_ID -> moveRowForAccessibility(row, 1)
                else -> super.performAccessibilityAction(host, action, arguments)
            }
        }
    }

    private fun moveRowForAccessibility(row: View, offset: Int): Boolean {
        // 先更新视觉顺序，再复用同一个持久化入口，保证触控和读屏排序规则一致。
        val current = enginesContainer.indexOfChild(row)
        val target = current + offset
        if (current == -1 || target !in 0 until enginesContainer.childCount) return false
        val movingId = row.tag as String
        // 先保持当前焦点所属引擎 ID，重绘后不能假定相同 child index 仍指向它。
        moveRowAtTarget(row, enginesContainer.getChildAt(target))
        // 立刻重绘可刷新首尾行可用的动作集合，避免读屏保留已过期的位置。
        // 写入失败时仓储已恢复真实排序，返回 false 让 TalkBack 不宣告一次不存在的成功操作。
        if (!persistDisplayedOrder()) return false
        renderRows()
        // 重绘后把焦点还给同一引擎的手柄，读屏用户不会被抛回列表开头。
        (0 until enginesContainer.childCount)
            .map { enginesContainer.getChildAt(it) }
            .firstOrNull { it.tag == movingId }
            ?.findViewById<ImageButton>(R.id.search_engine_drag_handle)
            ?.requestFocus()
        return true
    }

    private fun selectDefault(id: String) {
        // 默认与排序完全独立，单选只保存稳定 ID，不触碰 position。
        if (!viewModel.selectDefault(id)) {
            Toast.makeText(this, R.string.search_engine_default_save_failed, Toast.LENGTH_LONG).show()
            renderRows()
        }
    }

    private fun showActions(anchor: View, engine: SearchEngine) {
        // 编辑和删除收敛在溢出菜单，列表行始终保持单行高度和可扫描性。
        PopupMenu(this, anchor).apply {
            menu.add(R.string.search_engine_edit).setOnMenuItemClickListener {
                showEditor(engine)
                true
            }
            menu.add(R.string.search_engine_delete).setOnMenuItemClickListener {
                confirmDelete(engine)
                true
            }
            show()
        }
    }

    private fun showEditor(existing: SearchEngine?) {
        // 编辑保留引擎 ID，因此不影响当前默认选择或用户已经排好的 position。
        val content = layoutInflater.inflate(R.layout.dialog_search_engine, null)
        val nameInput = content.findViewById<EditText>(R.id.search_engine_name_input)
        val templateInput = content.findViewById<EditText>(R.id.search_engine_template_input)
        nameInput.setText(existing?.name.orEmpty())
        templateInput.setText(existing?.searchUrlTemplate.orEmpty())
        val dialog = AlertDialog.Builder(this)
            .setTitle(if (existing == null) R.string.search_engine_add_title else R.string.search_engine_edit_title)
            .setView(content)
            .setPositiveButton(R.string.bookmark_save, null)
            .setNegativeButton(R.string.dialog_cancel, null)
            .create()
        dialog.setOnShowListener {
            // 保持对话框打开以展示校验失败，避免用户重新输入名称和 URL 模板。
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                if (viewModel.save(existing, nameInput.text.toString(), templateInput.text.toString())) {
                    Toast.makeText(this, R.string.search_engine_saved, Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                } else {
                    Toast.makeText(this, R.string.search_engine_save_failed, Toast.LENGTH_LONG).show()
                }
            }
        }
        dialog.show()
    }

    private fun confirmDelete(engine: SearchEngine) {
        // 命名显示在确认文案中，让相似搜索引擎模板也能被用户明确区分。
        // 删除需要二次确认，防止溢出菜单误触导致内置或自定义引擎不可恢复地消失。
        AlertDialog.Builder(this)
            .setTitle(R.string.search_engine_delete_title)
            .setMessage(getString(R.string.search_engine_delete_message, engine.name))
            .setPositiveButton(R.string.search_engine_delete) { _, _ -> deleteEngine(engine) }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun deleteEngine(engine: SearchEngine) {
        if (!viewModel.delete(engine)) {
            Toast.makeText(this, R.string.search_engine_delete_failed, Toast.LENGTH_LONG).show()
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun displayedIds(): List<String> = (0 until enginesContainer.childCount).map { index ->
        enginesContainer.getChildAt(index).tag as String
    }

    private companion object {
        // 自定义动作 ID 固定，TalkBack 可在不依赖 RecyclerView 的前提下提供同等排序能力。
        const val MOVE_UP_ACTION_ID = 0x01030001
        const val MOVE_DOWN_ACTION_ID = 0x01030002
        const val EDGE_SCROLL_THRESHOLD_DP = 64
        const val EDGE_SCROLL_STEP_DP = 24
        const val EDGE_SCROLL_COOLDOWN_MS = 80L
    }
}
