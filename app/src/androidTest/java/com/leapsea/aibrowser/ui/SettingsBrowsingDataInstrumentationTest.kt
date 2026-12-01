package com.leapsea.aibrowser.ui

import android.app.Activity
import android.content.Intent
import android.os.SystemClock
import android.view.View
import androidx.test.platform.app.InstrumentationRegistry
import com.leapsea.aibrowser.ui.settings.SettingsActivity
import com.leapsea.aibrowser.ui.settings.SettingsSectionActivity
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import org.junit.After
import org.junit.Assert.assertTrue
import org.junit.Assert.assertEquals
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

/**
 * 覆盖设置页两层导航（每个分类为独立的 SettingsSectionActivity）、语言选择入口与浏览数据清理的非破坏性入口。
 *
 * 测试只打开清理项目选择框，不点击最终确认，任何仪器测试都不得擦除设备上的登录数据。
 * 分类断言使用 isShown 而不是子 View 自身的 visibility，确保父容器收起时不会产生误判。
 * 每个测试重新启动 SettingsActivity，分类页在用例结束时一并关闭。
 */
class SettingsBrowsingDataInstrumentationTest {

    private lateinit var settings: SettingsActivity
    // 当前打开的分类页；用例结束时关闭，避免残留到下一个用例。
    private var section: Activity? = null

    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    @Before
    fun launchSettings() {
        settings = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, SettingsActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        ) as SettingsActivity
    }

    @After
    fun finishSettings() {
        section?.let { page -> onMain { page.finish() } }
        if (::settings.isInitialized) {
            onMain { settings.finish() }
        }
    }

    @Test
    fun browsingDataControlsOpenLocalizedCategorySelectionWithoutClearingAnything() {
        // 一级页先验证浏览分类，再返回并进入隐私分类，锁定“同屏只展开一个子菜单”的行为。
        val browsing = openCategory(R.id.settings_menu_browsing, R.id.settings_section_browsing)
        assertTrue(
            onMain {
                browsing.findViewById<View>(R.id.ad_block_enabled_switch).isShown &&
                    browsing.findViewById<View>(R.id.ad_block_enabled_switch).isEnabled
            },
        )
        // 关闭浏览分类页回到一级页，再进入隐私分类。
        onMain { browsing.finish() }
        val privacy = openCategory(R.id.settings_menu_privacy, R.id.settings_section_privacy)
        assertTrue(
            onMain {
                privacy.findViewById<View>(R.id.clear_browsing_data_button).isShown &&
                    privacy.findViewById<View>(R.id.clear_all_browsing_data_button).isShown
            },
        )

        onMain {
            privacy.findViewById<View>(R.id.clear_browsing_data_button).performClick()
        }

        val dialogTitle = instrumentation.targetContext.getString(R.string.browsing_data_selection_title)
        waitUntil("Browsing-data item selection should be shown") {
            instrumentation.uiAutomation.rootInActiveWindow
                ?.findAccessibilityNodeInfosByText(dialogTitle)
                ?.isNotEmpty() == true
        }
        // Back cancels the selection dialog; no browser data is modified by this test.
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
    }

    @Test
    fun languageEntryShowsAllSupportedChoicesWithoutChangingThePreference() {
        val originalLanguage = instrumentation.targetContext.appGraph
            .appLanguageSettingsRepository
            .load()

        val appearance = openCategory(R.id.settings_menu_appearance, R.id.settings_section_appearance)
        onMain {
            appearance.findViewById<View>(R.id.language_settings_row).performClick()
        }

        listOf(
            settings.getString(R.string.language_settings_system),
            settings.getString(R.string.language_settings_simplified_chinese),
            settings.getString(R.string.language_settings_english),
        ).forEach { label ->
            waitUntil("Language choice should be visible: $label") {
                instrumentation.uiAutomation.rootInActiveWindow
                    ?.findAccessibilityNodeInfosByText(label)
                    ?.isNotEmpty() == true
            }
        }
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)

        assertEquals(
            originalLanguage,
            instrumentation.targetContext.appGraph.appLanguageSettingsRepository.load(),
        )
    }

    /**
     * 点击一级入口后等待分类页 Activity 启动，并检查目标分区在其中可见。
     * performClick 走真实入口监听器，确保测试覆盖产品导航路径；isShown 沿父层级校验最终显示状态。
     */
    private fun openCategory(menuId: Int, sectionId: Int): Activity {
        val monitor = instrumentation.addMonitor(SettingsSectionActivity::class.java.name, null, false)
        try {
            onMain { settings.findViewById<View>(menuId).performClick() }
            val page = instrumentation.waitForMonitorWithTimeout(monitor, UI_TIMEOUT_MS)
                ?: error("Settings category page should open")
            section = page
            instrumentation.waitForIdleSync()
            assertTrue(onMain { page.findViewById<View>(sectionId).isShown })
            return page
        } finally {
            instrumentation.removeMonitor(monitor)
        }
    }

    private fun waitUntil(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + UI_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        fail(message)
    }

    private fun <T> onMain(block: () -> T): T {
        var result: T? = null
        var failure: Throwable? = null
        instrumentation.runOnMainSync {
            try {
                result = block()
            } catch (error: Throwable) {
                failure = error
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private companion object {
        const val UI_TIMEOUT_MS = 5_000L
        const val POLL_INTERVAL_MS = 50L
    }
}
