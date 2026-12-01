package com.leapsea.aibrowser.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.w3c.dom.Document
import org.w3c.dom.Element
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory

/**
 * 锁定设置的两层结构：一级页只呈现分类入口，每个分类与“收藏”一样以独立 Activity 打开，
 * 进入与返回统一使用系统页面切换动画。
 *
 * 真实点击与对话框行为由 SettingsBrowsingDataInstrumentationTest 补充覆盖。
 */
class SettingsNavigationContractTest {

    @Test
    fun `settings menu holds only category entries`() {
        val settings = file("res/layout/activity_settings.xml").readText()
        // 一级页不再内嵌任何分区布局；分区根节点保持默认隐藏，由分类页填充后显示。
        assertTrue(settings.contains("@+id/settings_category_menu"))
        assertFalse(settings.contains("@layout/settings_section_"))
        listOf("appearance", "browsing", "translation", "compatibility", "tabs", "privacy", "diagnostics").forEach { name ->
            val section = document("res/layout/settings_section_$name.xml").documentElement
            assertEquals("gone", section.getAttribute("android:visibility"))
        }
    }

    @Test
    fun `category row is concise touch friendly and visually grouped`() {
        val item = document("res/layout/item_settings_category.xml")
        val root = item.documentElement

        // 独立圆角卡片和双行摘要兼顾扫读效率，尺寸覆盖手机端最小触控目标。
        assertEquals("78dp", root.getAttribute("android:minHeight"))
        assertEquals("true", root.getAttribute("android:clickable"))
        assertEquals("true", root.getAttribute("android:focusable"))
        assertEquals("@drawable/bg_settings_category_row", root.getAttribute("android:background"))
        assertEquals("2", element(item, "settings_category_summary").getAttribute("android:maxLines"))
    }

    @Test
    fun `theme chooser uses the same light container semantics as category cards`() {
        // 主题色板渲染在外观分区绑定器中。
        val source = file("java/com/leapsea/aibrowser/ui/settings/AppearanceSettingsSection.kt").readText()

        // 色板圆点不再大面积直接填充 primary，而是与分类图标一致的 container + primary。
        assertTrue(source.contains("setColor(graph.themePaletteCatalog.primaryContainerColor(palette))"))
        assertTrue(source.contains("setTextColor(graph.themePaletteCatalog.primaryColor(palette))"))
        assertTrue(source.contains("setStroke(dp(2), graph.themePaletteCatalog.primaryColor(palette))"))
        assertTrue(file("res/drawable/bg_settings_category_icon.xml").readText().contains("?attr/appPrimaryContainerColor"))
    }

    @Test
    fun `each category opens its own activity`() {
        val menu = file("java/com/leapsea/aibrowser/ui/settings/SettingsActivity.kt").readText()
        val mapping = file("java/com/leapsea/aibrowser/ui/settings/SettingsSection.kt").readText()
        val page = file("java/com/leapsea/aibrowser/ui/settings/SettingsSectionActivity.kt").readText()
        val manifest = file("AndroidManifest.xml").readText()

        // 单一枚举维护入口与分区布局；收藏有专用页面，映射为 null。
        assertTrue(mapping.contains("internal enum class SettingsSection"))
        assertEquals(8, Regex("R\\.layout\\.settings_section_").findAll(mapping).count())
        assertTrue(mapping.substringAfter("BOOKMARKS(").substringBefore("PRIVACY(").contains("null"))
        // 收藏与其他分类都以 Activity 打开，一级页不做页内显隐切换。
        assertTrue(menu.contains("bookmarkManagementLauncher.launch(Intent(this, BookmarkManagementActivity::class.java))"))
        assertTrue(menu.contains("SettingsSectionActivity.intent(this, section,"))
        assertFalse(menu.contains("View.GONE"))
        assertTrue(manifest.contains("android:name=\".ui.settings.SettingsSectionActivity\""))
        // 分类页只绑定自己的分区，并把分区布局填入滚动容器后显示。
        assertTrue(page.contains("layoutInflater.inflate(layoutRes, body, true)"))
        assertTrue(page.contains("when (section) {"))
    }

    @Test
    fun `back from the menu always reports bookmark changes`() {
        val menu = file("java/com/leapsea/aibrowser/ui/settings/SettingsActivity.kt").readText()
        // 工具栏返回、旧版返回键与预测性返回手势都经 finishSettings 带上收藏变化结果。
        assertTrue(menu.contains("setChildBackAction(::finishSettings)"))
        assertTrue(menu.contains("registerOnBackInvokedCallback(OnBackInvokedDispatcher.PRIORITY_DEFAULT)"))
        assertTrue(menu.substringAfter("override fun onBackPressed()").substringBefore("}").contains("finishSettings()"))
        // 分类页暂存的恢复令牌经一级页原样转交浏览器。
        assertTrue(menu.contains("BrowserDataTransferContract.EXTRA_RESTORE_TOKEN"))
    }

    // Android 资源是普通 XML，直接解析能在 JVM 测试中快速捕获错误的默认可见性和触控规格。
    private fun document(relativePath: String): Document = DocumentBuilderFactory.newInstance()
        .newDocumentBuilder()
        .parse(file(relativePath))

    private fun element(document: Document, id: String): Element {
        val nodes = document.getElementsByTagName("*")
        return List(nodes.length) { nodes.item(it) as Element }
            .single { it.getAttribute("android:id") == "@+id/$id" }
    }

    // 同时兼容从仓库根目录和 app 模块目录启动测试的两种 Gradle 工作目录。
    private fun file(relativePath: String): File =
        listOf(File("src/main/$relativePath"), File("app/src/main/$relativePath"))
            .firstOrNull(File::isFile)
            ?: error("Missing $relativePath")
}
