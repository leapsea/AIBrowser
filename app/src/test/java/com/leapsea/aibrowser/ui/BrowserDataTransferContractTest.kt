package com.leapsea.aibrowser.ui

import com.leapsea.aibrowser.ui.settings.BrowserDataTransferContract
import java.io.File
import java.util.Date
import java.util.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 主机契约测试固定 SAF 交互与“不持久化目录”边界，不启动或安装真机包。 */
class BrowserDataTransferContractTest {
    /** 文件名日期必须稳定采用年-月-日，并保留原有产品前缀。 */
    @Test
    fun `export file name contains calendar date`() {
        assertEquals(
            "aibrowser-backup-1970-01-01.json",
            BrowserDataTransferContract.defaultExportFileName(Date(0L), TimeZone.getTimeZone("UTC")),
        )
    }

    /** 两个操作都必须具有稳定 ID 和至少 48dp 触控高度。 */
    @Test
    fun `privacy section exposes accessible import and export actions`() {
        val layout = projectFile("res/layout/settings_section_privacy.xml").readText()

        assertTrue(layout.contains("@+id/export_browser_data_button"))
        assertTrue(layout.contains("@+id/import_browser_data_button"))
        assertTrue(layout.count { it == '<' } > 0)
        assertTrue(layout.contains("android:minHeight=\"48dp\""))
    }

    @Test
    fun `file exchange uses one shot SAF results without persisting directory permissions`() {
        // 只验证本功能 Activity，下载模块保留自身的持久化目录授权契约。
        // 导入导出在隐私分类页 SettingsSectionActivity 中，契约限定该文件防止其他合法 SAF 用法造成误报。
        val activity = projectFile("java/com/leapsea/aibrowser/ui/settings/SettingsSectionActivity.kt").readText()

        assertTrue(activity.contains("ActivityResultContracts.CreateDocument(\"application/json\")"))
        assertTrue(activity.contains("ActivityResultContracts.OpenDocument()"))
        // 启动器仍在 Activity 注册；一次性读写已拆入隐私分区绑定器，两处都不得持久化目录授权。
        val privacy = projectFile("java/com/leapsea/aibrowser/ui/settings/PrivacySettingsSection.kt").readText()
        assertTrue(privacy.contains("openOutputStream(uri, \"wt\")"))
        assertTrue(privacy.contains("openInputStream(uri)"))
        assertTrue(activity.contains("privacySection.exportBrowserData(uri)"))
        assertTrue(activity.contains("privacySection.readBrowserDataBackup(uri)"))
        assertFalse(activity.contains("takePersistableUriPermission"))
        assertFalse(privacy.contains("takePersistableUriPermission"))
    }

    @Test
    fun `portable settings clear download tree uri and browser reloads restored sessions`() {
        // 导入不仅要落库，还必须丢弃旧 WebView 所持有的会话快照。
        val store = projectFile("java/com/leapsea/aibrowser/data/backup/BrowserSettingsBackupStore.kt").readText()
        val browser = projectFile("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt").readText()

        assertTrue(store.contains("destinationTreeUri = null"))
        assertTrue(browser.contains("BrowserDataTransferContract.EXTRA_RESTORE_TOKEN"))
        assertTrue(browser.contains("tabManager.destroy()"))
        assertTrue(browser.contains("recreate()"))
    }

    private fun projectFile(relativePath: String): File = listOf(
        File("src/main/$relativePath"),
        File("app/src/main/$relativePath"),
    ).firstOrNull(File::isFile) ?: error("Missing source: $relativePath")
}
