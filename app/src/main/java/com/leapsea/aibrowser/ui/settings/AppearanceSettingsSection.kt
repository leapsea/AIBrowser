package com.leapsea.aibrowser.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.data.localization.AndroidAppLanguageController
import com.leapsea.aibrowser.domain.localization.AppLanguage
import com.leapsea.aibrowser.domain.theme.ThemePalette
import com.leapsea.aibrowser.ui.moremenu.MoreToolbarEditorView
import java.util.Locale

/**
 * 设置页“外观”相关偏好的绑定器：应用语言、主题色板、更多工具栏编辑器与底部面板贴边开关。
 *
 * 从 SettingsActivity 拆出，只持有这些控件与其绑定标志；Activity 负责在 onCreate 调用 [bind]、
 * onResume 调用 [render]。语言与主题变化需要重建 Activity，经 [recreate] 回调交给宿主：
 * 语言切换要求保留其他分区的编辑草稿（参数为 true），主题切换不需要（参数为 false）。
 * 所有偏好都是应用级设置，浏览页回到前台时自行读取，不在这里持有 BrowserActivity。
 *
 * @param dp 由宿主提供的 dp 换算，色板选项尺寸与设置页其他控件一致。
 * @param recreate 请求宿主重建页面；参数表示是否在重建后保留其他分区的编辑草稿。
 */
internal class AppearanceSettingsSection(
    private val activity: Activity,
    private val graph: AppGraph,
    private val dp: (Int) -> Int,
    private val recreate: (preserveDrafts: Boolean) -> Unit,
) {
    private lateinit var languageValue: TextView
    private lateinit var languageStatus: TextView
    private lateinit var themePaletteContainer: LinearLayout
    private lateinit var moreToolbarEditor: MoreToolbarEditorView
    private lateinit var moreToolbarStatus: TextView
    private lateinit var bottomSheetEdgeToEdgeSwitch: Switch
    private lateinit var bottomSheetEdgeToEdgeError: TextView
    // 保存失败时以最后一次成功读取的值兜底，不能让未提交的 Switch 状态滞留在界面上。
    private var bindingBottomSheetEdgeToEdgeSwitch = false
    private var lastBottomSheetEdgeToEdgeEnabled = false

    /** 查找本分区 View 并注册交互；布局缺失时会在打开设置页时立即暴露。 */
    fun bind() {
        languageValue = activity.findViewById(R.id.language_settings_value)
        languageStatus = activity.findViewById(R.id.language_settings_status)
        themePaletteContainer = activity.findViewById(R.id.theme_palette_container)
        moreToolbarEditor = activity.findViewById(R.id.more_toolbar_editor)
        moreToolbarStatus = activity.findViewById(R.id.more_toolbar_settings_status)
        bottomSheetEdgeToEdgeSwitch = activity.findViewById(R.id.bottom_sheet_edge_to_edge_switch)
        bottomSheetEdgeToEdgeError = activity.findViewById(R.id.bottom_sheet_edge_to_edge_error)
        activity.findViewById<View>(R.id.language_settings_row).setOnClickListener { showLanguagePicker() }
        // Switch 的程序化回显不得触发二次保存。
        bottomSheetEdgeToEdgeSwitch.setOnCheckedChangeListener { _, enabled ->
            if (!bindingBottomSheetEdgeToEdgeSwitch) saveBottomSheetEdgeToEdgeSetting(enabled)
        }
    }

    /** 每次回到设置页都从仓储重新投影，保证显示值与已落盘偏好一致。 */
    fun render() {
        renderLanguageSetting()
        renderThemePalette()
        renderBottomSheetPresentationSettings()
        renderMoreToolbarSettings()
    }

    /**
     * 目录读取失败时隐藏编辑器并提示，避免用户编辑一份无法落盘的配置。
     * 编辑器回调交出完整新配置；与当前配置相同表示用户试图移除最后一个工具，只提示不保存。
     */
    private fun renderMoreToolbarSettings() {
        val catalog = runCatching { graph.moreToolbarCatalogProvider.load() }.getOrElse {
            moreToolbarEditor.visibility = View.GONE
            moreToolbarStatus.setText(R.string.more_toolbar_catalog_error)
            return
        }
        val configuration = graph.moreToolbarConfigurationRepository.load(catalog)
        moreToolbarEditor.visibility = View.VISIBLE
        moreToolbarEditor.render(catalog, configuration) { updated ->
            if (updated == configuration) {
                moreToolbarStatus.setText(R.string.more_toolbar_keep_one)
                return@render
            }
            runCatching { graph.moreToolbarConfigurationRepository.save(updated) }
                .onSuccess {
                    moreToolbarStatus.setText(R.string.more_toolbar_saved)
                    renderMoreToolbarSettings()
                }
                .onFailure { moreToolbarStatus.setText(R.string.more_toolbar_save_failed) }
        }
    }

    /**
     * 语言切换先落盘再在进程内应用；任一步失败都回滚到原语言，避免偏好与实际界面语言不一致。
     * 成功后经宿主重建页面以重新加载资源，并保留其他分区的未保存草稿。
     */
    private fun showLanguagePicker() {
        val languages = AppLanguage.entries
        val current = graph.appLanguageSettingsRepository.load()
        AlertDialog.Builder(activity)
            .setTitle(R.string.language_settings_choose)
            .setSingleChoiceItems(
                languages.map(::languageLabel).toTypedArray(),
                languages.indexOf(current),
            ) { dialog, index ->
                val selected = languages[index]
                if (selected == current) {
                    dialog.dismiss()
                    return@setSingleChoiceItems
                }
                val applied = runCatching {
                    graph.appLanguageSettingsRepository.save(selected)
                    AndroidAppLanguageController.applyInProcess(activity.applicationContext, selected)
                }
                applied.onSuccess {
                    dialog.dismiss()
                    recreate(true)
                }.onFailure {
                    runCatching {
                        graph.appLanguageSettingsRepository.save(current)
                        AndroidAppLanguageController.applyInProcess(activity.applicationContext, current)
                    }
                    languageStatus.setText(R.string.language_settings_save_failed)
                }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    /** “跟随系统”时额外显示当前解析出的系统语言，便于用户确认实际生效的语言。 */
    private fun renderLanguageSetting() {
        val language = graph.appLanguageSettingsRepository.load()
        val label = when (language) {
            AppLanguage.SYSTEM -> {
                val locale = Locale.forLanguageTag(AndroidAppLanguageController.resolvedLocaleTag(language))
                getString(
                    R.string.language_settings_system_current,
                    locale.getDisplayName(activity.resources.configuration.locales[0]),
                )
            }
            else -> languageLabel(language)
        }
        languageValue.text = label
        activity.findViewById<View>(R.id.language_settings_row).contentDescription =
            getString(R.string.language_settings_row_description, label)
    }

    /** 语言选项的本地化名称；新增语言枚举时编译器会强制补齐映射。 */
    private fun languageLabel(language: AppLanguage): String = getString(
        when (language) {
            AppLanguage.SYSTEM -> R.string.language_settings_system
            AppLanguage.SIMPLIFIED_CHINESE -> R.string.language_settings_simplified_chinese
            AppLanguage.ENGLISH -> R.string.language_settings_english
        }
    )

    /**
     * 重建和返回设置页时统一从仓储投影，确保应用级偏好不受当前 Tab 或分组上下文影响。
     * 成功投影会清除旧错误；失败路径则必须单独保留错误直到下一次有效投影。
     */
    private fun renderBottomSheetPresentationSettings() {
        val settings = graph.bottomSheetPresentationSettingsRepository.load()
        lastBottomSheetEdgeToEdgeEnabled = settings.edgeToEdge
        bindingBottomSheetEdgeToEdgeSwitch = true
        bottomSheetEdgeToEdgeSwitch.isChecked = settings.edgeToEdge
        bottomSheetEdgeToEdgeSwitch.contentDescription = bottomSheetEdgeToEdgeContentDescription(settings.edgeToEdge)
        bindingBottomSheetEdgeToEdgeSwitch = false
        bottomSheetEdgeToEdgeError.visibility = View.GONE
    }

    /**
     * Switch 变更需要同步持久化，commit 失败后将控件恢复为真实落盘值而不是用户刚刚点击的值。
     * 该回滚使用 binding guard，避免程序性 isChecked 更新被误当成第二次保存请求。
     */
    private fun saveBottomSheetEdgeToEdgeSetting(enabled: Boolean) {
        runCatching {
            graph.bottomSheetPresentationSettingsRepository.save(
                com.leapsea.aibrowser.domain.bottomsheet.BottomSheetPresentationSettings(edgeToEdge = enabled),
            )
        }.onSuccess {
            // 成功后重读，保证辅助功能文案与实际落盘值一致且收起历史错误。
            renderBottomSheetPresentationSettings()
        }.onFailure {
            // commit 失败后优先重新读取真实值；读取异常才回退到本页最后一次已知值。
            val restored = runCatching { graph.bottomSheetPresentationSettingsRepository.load() }
                .getOrDefault(
                    com.leapsea.aibrowser.domain.bottomsheet.BottomSheetPresentationSettings(lastBottomSheetEdgeToEdgeEnabled),
                )
            lastBottomSheetEdgeToEdgeEnabled = restored.edgeToEdge
            bindingBottomSheetEdgeToEdgeSwitch = true
            bottomSheetEdgeToEdgeSwitch.isChecked = restored.edgeToEdge
            bottomSheetEdgeToEdgeSwitch.contentDescription = bottomSheetEdgeToEdgeContentDescription(restored.edgeToEdge)
            bindingBottomSheetEdgeToEdgeSwitch = false
            bottomSheetEdgeToEdgeError.visibility = View.VISIBLE
        }
    }

    // 辅助功能状态直接来自仓储投影或失败后的恢复值，避免朗读与视觉开关出现分叉。
    private fun bottomSheetEdgeToEdgeContentDescription(enabled: Boolean): String = getString(
        R.string.bottom_sheet_edge_to_edge_switch_description,
        getString(R.string.bottom_sheet_edge_to_edge_title),
        getString(
            if (enabled) R.string.bottom_sheet_edge_to_edge_enabled
            else R.string.bottom_sheet_edge_to_edge_disabled,
        ),
    )

    /**
     * 每次投影都重建色板选项：选中项显示对勾与描边，点击其他色板立即保存并重建页面应用新主题。
     * 色板圆点使用 container 填充 + primary 前景，与一级分类图标的视觉语义一致。
     */
    private fun renderThemePalette() {
        val selected = graph.themeSettingsRepository.load()
        themePaletteContainer.removeAllViews()
        ThemePalette.entries.forEach { palette ->
            val name = getString(paletteName(palette))
            val active = palette == selected
            val item = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setBackgroundResource(R.drawable.bg_toolbar_action_state)
                contentDescription = getString(
                    if (active) R.string.theme_palette_option_selected
                    else R.string.theme_palette_option,
                    name,
                )
                setPadding(dp(4), 0, dp(4), 0)
                setOnClickListener {
                    if (palette == graph.themeSettingsRepository.load()) return@setOnClickListener
                    graph.themeSettingsRepository.save(palette)
                    recreate(false)
                }
            }
            item.addView(
                TextView(activity).apply {
                    text = if (active) "✓" else ""
                    gravity = Gravity.CENTER
                    setTextColor(graph.themePaletteCatalog.primaryColor(palette))
                    textSize = 20f
                    setTypeface(typeface, Typeface.BOLD)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(graph.themePaletteCatalog.primaryContainerColor(palette))
                        if (active) {
                            setStroke(dp(2), graph.themePaletteCatalog.primaryColor(palette))
                        }
                    }
                },
                LinearLayout.LayoutParams(dp(44), dp(44)),
            )
            item.addView(
                TextView(activity).apply {
                    text = name
                    gravity = Gravity.CENTER
                    textSize = 12f
                    setTextColor(getColor(R.color.text_primary))
                },
                // 标签高度随文字，避免固定高度在卡片底部留下多余空白。
                LinearLayout.LayoutParams(dp(64), LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) },
            )
            themePaletteContainer.addView(item)
        }
    }

    /** 色板枚举到本地化名称的一一映射。 */
    private fun paletteName(palette: ThemePalette): Int = when (palette) {
        ThemePalette.INDIGO -> R.string.theme_palette_indigo
        ThemePalette.ORANGE -> R.string.theme_palette_orange
        ThemePalette.EMERALD -> R.string.theme_palette_emerald
        ThemePalette.VIOLET -> R.string.theme_palette_violet
        ThemePalette.ROSE -> R.string.theme_palette_rose
        ThemePalette.TEAL -> R.string.theme_palette_teal
    }

    /** 文案统一按宿主 Activity 的语言配置解析，保证与设置页其他文本一致。 */
    private fun getString(resId: Int, vararg formatArgs: Any): String = activity.getString(resId, *formatArgs)

    /** 颜色资源按宿主 Activity 的主题解析。 */
    private fun getColor(resId: Int): Int = activity.getColor(resId)
}
