package com.leapsea.aibrowser.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定 feature-first MVVM 的物理边界，防止新页面重新堆回 ui 根目录。 */
class FeatureMvvmStructureContractTest {
    @Test
    fun `stateful feature screens keep activity and view model together`() {
        // 这些页面都拥有可恢复 UI 状态，不允许只移动 Activity 而不建立 ViewModel 边界。
        val features = mapOf(
            "browser" to "Browser",
            "settings" to "Settings",
            "downloads" to "DownloadManagement",
            "bookmarks" to "BookmarkManagement",
            "search" to "SearchEngineManagement",
            "networkrequests" to "NetworkRequest",
            "adblock" to "AdBlockSubscription",
        )

        features.forEach { (feature, screen) ->
            assertTrue(source("ui/$feature/${screen}Activity.kt").isFile)
            assertTrue(source("ui/$feature/${screen}ViewModel.kt").isFile)
            // 根目录不再保留同名 Activity，避免 Manifest 与测试意外引用旧实现。
            assertFalse(source("ui/${screen}Activity.kt").exists())
        }
        assertTrue(source("ui/networkrequests/NetworkRequestDetailViewModel.kt").isFile)
    }

    @Test
    fun `every feature activity has a view model or an explicit exemption`() {
        // 新增页面必须同时建立 ViewModel 边界；无可恢复状态的页面需在此显式豁免并写明原因。
        val exemptions = mapOf(
            // 扫码页只持有相机会话，暂停即释放，没有需要跨重建恢复的界面状态。
            "ui/scan/ScanActivity.kt" to "camera-only",
            "ui/scan/ScanResultActivity.kt" to "stateless result",
            // PiP 小窗直接投影进程级自动化状态快照。
            "ui/miniwindow/AutomationMiniWindowActivity.kt" to "projects process state",
            // 内置播放器的状态全部在 ExoPlayer 内，启动参数为进程内一次性交接，不跨重建恢复。
            "ui/video/NativeVideoPlayerActivity.kt" to "player-owned state",
            // 网页视频小窗只承载浏览页交出的视图，状态全部属于浏览页的全屏会话。
            "ui/video/WebVideoPipActivity.kt" to "hosts browser-owned view",
        )
        val activities = source("ui").walkTopDown()
            .filter { it.isFile && it.name.endsWith("Activity.kt") }
            .filterNot { it.name in setOf("BaseChildActivity.kt", "ThemedActivity.kt") }
            .toList()
        assertTrue(activities.isNotEmpty())
        activities.forEach { activity ->
            val relative = "ui/" + activity.relativeTo(source("ui")).invariantSeparatorsPath
            if (relative in exemptions) return@forEach
            val text = activity.readText()
            assertTrue("$relative 缺少 ViewModel", text.contains("ViewModel"))
        }
    }

    @Test
    fun `manifest points to feature packages and hidden rule subscription has no surface`() {
        // Manifest、工具栏资源和设置映射必须同时消失，否则仍可从某个入口触达空页面。
        val manifest = resource("../AndroidManifest.xml").readText()
        val toolbar = resource("raw/more_toolbar_catalog.json").readText()
        val settings = source("ui/settings/SettingsSection.kt").readText()

        assertTrue(manifest.contains(".ui.browser.BrowserActivity"))
        assertTrue(manifest.contains(".ui.settings.SettingsActivity"))
        assertTrue(manifest.contains(".ui.downloads.DownloadManagementActivity"))
        // 旧的自动化规则订阅页必须隐藏；网络拦截规则管理是已实现的独立功能。
        assertFalse(manifest.contains(".ui.RuleManagementActivity"))
        assertTrue(manifest.contains(".ui.networkrequests.NetworkFilterRuleManagementActivity"))
        assertFalse(toolbar.contains("more_rules_button"))
        assertFalse(settings.contains("AUTOMATION("))
    }

    @Test
    fun `settings shell includes independent feature sections`() {
        // 一级页只放分类入口；各分区布局由 SettingsSection 映射，在独立的分类页中填充。
        val shell = resource("layout/activity_settings.xml").readText()
        val mapping = source("ui/settings/SettingsSection.kt").readText()
        val sections = listOf(
            "appearance", "browsing", "translation", "compatibility",
            "tabs", "privacy", "diagnostics",
        )
        sections.forEach { name ->
            assertFalse(shell.contains("@layout/settings_section_$name"))
            assertTrue(mapping.contains("R.layout.settings_section_$name"))
            assertTrue(resource("layout/settings_section_$name.xml").isFile)
        }
        // 更多工具栏编辑器已并入外观分区，不再保留独立分区文件。
        assertFalse(shell.contains("@layout/settings_section_more_toolbar"))
        assertTrue(resource("layout/settings_section_appearance.xml").readText().contains("@+id/more_toolbar_editor"))
        // 收藏直接复用独立的 ListView 页面，不在设置 ScrollView 中嵌套第二个滚动容器。
        assertFalse(shell.contains("@layout/settings_section_bookmarks"))
        assertTrue(source("ui/bookmarks/BookmarkManagementActivity.kt").isFile)
        assertFalse(shell.contains("settings_section_automation"))
    }

    // 文件查找兼容从仓库根目录或 app 模块目录启动 Gradle。
    private fun source(relativePath: String): File = locate(
        "src/main/java/com/leapsea/aibrowser/$relativePath",
        "app/src/main/java/com/leapsea/aibrowser/$relativePath",
    )

    // 资源合同不依赖 Android Runtime，保持 JVM 测试的快速反馈。
    private fun resource(relativePath: String): File = locate(
        "src/main/res/$relativePath",
        "app/src/main/res/$relativePath",
    )

    private fun locate(modulePath: String, repositoryPath: String): File =
        listOf(File(modulePath), File(repositoryPath)).firstOrNull { it.exists() }
            ?: File(repositoryPath)
}
