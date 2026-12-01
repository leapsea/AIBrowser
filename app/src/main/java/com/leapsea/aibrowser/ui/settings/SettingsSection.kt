package com.leapsea.aibrowser.ui.settings

import androidx.annotation.DrawableRes
import androidx.annotation.IdRes
import androidx.annotation.LayoutRes
import androidx.annotation.StringRes
import com.leapsea.aibrowser.R

/**
 * 一级分类入口与二级页面的唯一映射表。
 *
 * 此类型只描述界面导航，不承载设置值或持久化语义。标题、摘要、图标与目标容器集中定义，
 * 防止首页卡片和二级页在后续演进中产生文案或跳转漂移。
 *
 * [menuViewId] 供一级入口与仪器测试稳定定位；[layoutRes] 是该分类在独立页面
 * [SettingsSectionActivity] 中展示的分区布局。null 表示该分类有专用页面（如收藏的虚拟化列表）。
 * 枚举顺序就是一级页展示顺序，因此不需要额外维护一份排序表。
 */
internal enum class SettingsSection(
    @param:StringRes val titleRes: Int,
    @param:StringRes val summaryRes: Int,
    @param:DrawableRes val iconRes: Int,
    @param:IdRes val menuViewId: Int,
    @param:LayoutRes val layoutRes: Int?,
) {
    APPEARANCE(
        R.string.settings_category_appearance,
        R.string.settings_category_appearance_summary,
        R.drawable.ic_palette,
        R.id.settings_menu_appearance,
        R.layout.settings_section_appearance,
    ),
    BROWSING(
        R.string.settings_category_browsing,
        R.string.settings_category_browsing_summary,
        R.drawable.ic_home,
        R.id.settings_menu_browsing,
        R.layout.settings_section_browsing,
    ),
    TRANSLATION(
        R.string.settings_category_translation,
        R.string.settings_category_translation_summary,
        R.drawable.ic_globe,
        R.id.settings_menu_translation,
        R.layout.settings_section_translation,
    ),
    VIDEO(
        R.string.settings_category_video,
        R.string.settings_category_video_summary,
        R.drawable.ic_video,
        R.id.settings_menu_video,
        R.layout.settings_section_video,
    ),
    COMPATIBILITY(
        R.string.settings_category_compatibility,
        R.string.settings_category_compatibility_summary,
        R.drawable.ic_network,
        R.id.settings_menu_compatibility,
        R.layout.settings_section_compatibility,
    ),
    TABS(
        R.string.settings_category_tabs,
        R.string.settings_category_tabs_summary,
        R.drawable.ic_tab_automation,
        R.id.settings_menu_tabs,
        R.layout.settings_section_tabs,
    ),
    BOOKMARKS(
        R.string.settings_category_bookmarks,
        R.string.settings_category_bookmarks_summary,
        R.drawable.ic_bookmark,
        R.id.settings_menu_bookmarks,
        null,
    ),
    PRIVACY(
        R.string.settings_category_privacy,
        R.string.settings_category_privacy_summary,
        R.drawable.ic_warning,
        R.id.settings_menu_privacy,
        R.layout.settings_section_privacy,
    ),
    DIAGNOSTICS(
        R.string.settings_category_diagnostics,
        R.string.settings_category_diagnostics_summary,
        R.drawable.ic_diagnostics,
        R.id.settings_menu_diagnostics,
        R.layout.settings_section_diagnostics,
    ),
    ;

    companion object {
        /** 容错解析 Intent 中的分类名，未知值返回 null。 */
        fun fromName(name: String?): SettingsSection? = entries.firstOrNull { it.name == name }
    }
}
