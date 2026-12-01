package com.leapsea.aibrowser.ui.moremenu

import android.annotation.SuppressLint
import android.content.ClipData
import android.content.Context
import android.util.AttributeSet
import android.view.DragEvent
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Space
import android.widget.TextView
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarCatalog
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarConfiguration
import com.leapsea.aibrowser.domain.moretoolbar.MoreToolbarConfigurationPolicy

/**
 * 仿系统快捷设置的两区编辑器：点击在“已启用 / 可添加”间移动，长按拖动调整位置。
 * 它只管理视图交互，不直接访问 SharedPreferences，持久化仍由 Activity 组合。
 */
class MoreToolbarEditorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : LinearLayout(context, attrs) {
    private val enabledContainer = LinearLayout(context)
    private val availableContainer = LinearLayout(context)

    init {
        orientation = VERTICAL
        addHeading(R.string.more_toolbar_enabled_title)
        addView(enabledContainer, sectionLayoutParams())
        addHeading(R.string.more_toolbar_available_title)
        addView(availableContainer, sectionLayoutParams())
    }

    fun render(
        catalog: MoreToolbarCatalog,
        configuration: MoreToolbarConfiguration,
        onConfigurationChanged: (MoreToolbarConfiguration) -> Unit,
    ) {
        val enabled = configuration.enabledTools(catalog)
        val available = configuration.disabledTools(catalog)
        renderSection(enabledContainer, catalog, configuration, enabled.map { it.id }.toSet(), enabled = true, onConfigurationChanged)
        renderSection(availableContainer, catalog, configuration, available.map { it.id }.toSet(), enabled = false, onConfigurationChanged)

        installContainerDrop(enabledContainer, catalog, configuration, enabled = true, onConfigurationChanged)
        installContainerDrop(availableContainer, catalog, configuration, enabled = false, onConfigurationChanged)
    }

    /**
     * 每次配置变化都按不可变快照重建两区，避免拖放中的旧 View 继续写入过期顺序。
     * 行列只由目录的 columns 控制，设置页因此与浏览器弹框保持同一排列规则。
     */
    private fun renderSection(
        container: LinearLayout,
        catalog: MoreToolbarCatalog,
        configuration: MoreToolbarConfiguration,
        sectionIds: Set<String>,
        enabled: Boolean,
        onChanged: (MoreToolbarConfiguration) -> Unit,
    ) {
        container.removeAllViews()
        container.orientation = VERTICAL
        val tools = configuration.orderedToolIds
            .filter { it in sectionIds }
            .mapNotNull { id -> catalog.tools.firstOrNull { it.id == id } }
        tools.chunked(catalog.columns).forEach { rowTools ->
            val row = LinearLayout(context).apply {
                orientation = HORIZONTAL
                gravity = Gravity.START
            }
            rowTools.forEach { tool ->
                val button = MoreMenuButton(context).apply {
                    setText(resourceId(tool.labelResourceName, "string"))
                    setIcon(context.getDrawable(resourceId(tool.iconResourceName, "drawable")))
                    setCheckable(true)
                    isChecked = enabled
                    // 编辑器宿主是白色设置卡片，使用专用表面让已启用/可添加保持同一形状层级。
                    setBackgroundResource(R.drawable.bg_more_toolbar_editor_button)
                    setPadding(dp(4), dp(4), dp(4), dp(4))
                    contentDescription = getString(
                        if (enabled) R.string.more_toolbar_enabled_item_description
                        else R.string.more_toolbar_available_item_description,
                        getString(resourceId(tool.labelResourceName, "string")),
                    )
                    setOnClickListener {
                        if (enabled && tool.required) {
                            isChecked = true
                            return@setOnClickListener
                        }
                        onChanged(
                            MoreToolbarConfigurationPolicy.move(
                                configuration,
                                tool.id,
                                enabled = !enabled,
                            ),
                        )
                    }
                    setOnLongClickListener {
                        startDragAndDrop(
                            ClipData.newPlainText(DRAG_LABEL, tool.id),
                            DragShadowBuilder(this),
                            tool.id,
                            0,
                        )
                        true
                    }
                    if (enabled && tool.required) {
                        contentDescription = getString(
                            R.string.more_toolbar_required_item_description,
                            getString(resourceId(tool.labelResourceName, "string")),
                        )
                    }
                    setOnDragListener { _, event ->
                        when (event.action) {
                            DragEvent.ACTION_DRAG_STARTED -> event.localState is String
                            DragEvent.ACTION_DROP -> {
                                val draggedId = event.localState as? String ?: return@setOnDragListener false
                                onChanged(
                                    MoreToolbarConfigurationPolicy.move(
                                        configuration,
                                        draggedId,
                                        enabled = enabled || catalog.tools.firstOrNull { it.id == draggedId }?.required == true,
                                        beforeToolId = tool.id,
                                    ),
                                )
                                true
                            }
                            else -> true
                        }
                    }
                }
                row.addView(button, cellLayoutParams())
            }
            repeat(catalog.columns - rowTools.size) { row.addView(Space(context), cellLayoutParams()) }
            // 行高与浏览器弹框共用资源；空占位也继承同一单元格宽度，防止末行拉伸。
            container.addView(
                row,
                LayoutParams(
                    LayoutParams.MATCH_PARENT,
                    resources.getDimensionPixelSize(R.dimen.more_toolbar_item_height),
                ),
            )
        }
        if (tools.isEmpty()) {
            container.addView(
                TextView(context).apply {
                    setText(if (enabled) R.string.more_toolbar_enabled_empty else R.string.more_toolbar_available_empty)
                    gravity = Gravity.CENTER
                    setTextColor(context.getColor(R.color.text_secondary))
                },
                LayoutParams(LayoutParams.MATCH_PARENT, dp(64)),
            )
        }
    }

    /**
     * 容器接收落在行尾或空白处的拖放；具体按钮仍负责“插入到此项之前”的精确排序。
     * 必选工具跨区拖动时继续留在启用区，避免设置页产生无法保存的配置。
     */
    private fun installContainerDrop(
        container: LinearLayout,
        catalog: MoreToolbarCatalog,
        configuration: MoreToolbarConfiguration,
        enabled: Boolean,
        onChanged: (MoreToolbarConfiguration) -> Unit,
    ) {
        container.setOnDragListener { _, event ->
            when (event.action) {
                DragEvent.ACTION_DRAG_STARTED -> event.localState is String
                DragEvent.ACTION_DROP -> {
                    val id = event.localState as? String ?: return@setOnDragListener false
                    val required = catalog.tools.firstOrNull { it.id == id }?.required == true
                    onChanged(MoreToolbarConfigurationPolicy.move(configuration, id, enabled || required))
                    true
                }
                else -> true
            }
        }
    }

    /** 分区标题不参与拖放，也不占用工具网格的行高计算。 */
    private fun addHeading(textRes: Int) {
        addView(
            TextView(context).apply {
                setText(textRes)
                setTextColor(context.getColor(R.color.text_primary))
                textSize = 14f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setPadding(0, dp(12), 0, dp(4))
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT),
        )
    }

    private fun sectionLayoutParams() = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)
    // 按钮背景自带每边 4dp inset，相邻色块因此刚好间隔 8dp。
    private fun cellLayoutParams() = LayoutParams(0, LayoutParams.MATCH_PARENT, 1f)
    @SuppressLint("DiscouragedApi") // 与 raw JSON 目录保持同一资源名协议。
    private fun resourceId(name: String, type: String): Int = resources.getIdentifier(name, type, context.packageName)
    private fun getString(id: Int, vararg args: Any): String = resources.getString(id, *args)
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private companion object {
        const val DRAG_LABEL = "more-toolbar-tool"
    }
}
