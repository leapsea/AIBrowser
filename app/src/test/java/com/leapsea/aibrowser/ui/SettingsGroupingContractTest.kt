package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 设置分区用“分组标题 + 卡片”区分不同设置，不再把所有设置塞进一张卡片只靠分割线隔开；
 * 进入下一级页面的入口使用跳转条目样式，与“保存/导出”等操作按钮区分。
 */
class SettingsGroupingContractTest {
    private val sections = listOf("appearance", "browsing", "compatibility", "tabs", "privacy", "diagnostics")

    @Test
    fun `each section is a transparent container of headed cards`() {
        sections.forEach { name ->
            val layout = layout("settings_section_$name.xml")
            // 分区根节点只负责显隐，不再自带卡片背景与内边距。
            val root = layout.substringAfter("android:id=\"@+id/settings_section_$name\"").substringBefore(">")
            assertFalse(name, root.contains("android:background"))
            assertTrue(name, layout.contains("style=\"@style/SettingsGroupHeader\""))
            assertTrue(name, layout.contains("style=\"@style/SettingsCard\""))
        }
    }

    @Test
    fun `entries that open another page use navigation rows`() {
        val browsing = layout("settings_section_browsing.xml")
        // 搜索引擎管理、订阅源管理与自定义规则都会进入独立页面。
        listOf("search_engine_management_button", "ad_block_subscriptions_button", "ad_block_rules_button").forEach { id ->
            val button = browsing.substringAfter("@+id/$id").substringBefore("/>")
            assertTrue(id, button.contains("style=\"@style/SettingsNavigationRow\""))
        }
    }

    @Test
    fun `settings live in the section that owns them`() {
        // 贴边底部弹框属于外观；下载连接数归入浏览体验的下载分组。
        assertTrue(layout("settings_section_appearance.xml").contains("@+id/bottom_sheet_edge_to_edge_switch"))
        assertFalse(layout("settings_section_tabs.xml").contains("@+id/bottom_sheet_edge_to_edge_switch"))
        assertTrue(layout("settings_section_browsing.xml").contains("@+id/download_parallel_connections"))
        assertFalse(layout("settings_section_compatibility.xml").contains("@+id/download_parallel_connections"))
    }

    private fun layout(name: String): String =
        listOf(File("src/main/res/layout/$name"), File("app/src/main/res/layout/$name"))
            .firstOrNull(File::isFile)?.readText() ?: error("Missing layout $name")
}
