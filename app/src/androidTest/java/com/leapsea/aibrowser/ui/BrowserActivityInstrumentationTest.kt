package com.leapsea.aibrowser.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.webkit.WebView
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseQueueItem
import com.leapsea.aibrowser.domain.tabs.BrowserTabRecord
import com.leapsea.aibrowser.ui.browser.BrowserActivity
import com.leapsea.aibrowser.ui.settings.SettingsActivity
import org.junit.After
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.util.UUID

/**
 * A platform-only smoke test for the primary browser flow.
 *
 * AndroidJUnitRunner only supplies JUnit test discovery; this test interacts through the platform
 * [android.app.Instrumentation] and [android.app.Instrumentation.ActivityMonitor] APIs. It avoids
 * Espresso/Compose dependencies and only uses stable view resource IDs. The verified home page is
 * the appassets document, so the test itself neither needs nor performs a network request.
 *
 * Notification permission is deliberately not driven here: reaching that request requires a
 * configured page automation rule, and manufacturing one would couple this smoke test to
 * external page data.  Its state machine is covered by NotificationPermissionGateTest on the JVM.
 */
class BrowserActivityInstrumentationTest {

    private lateinit var browser: BrowserActivity

    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    @Before
    fun launchBrowserActivity() {
        browser = instrumentation.startActivitySync(
            Intent(instrumentation.targetContext, BrowserActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        ) as BrowserActivity
    }

    @After
    fun finishBrowserActivity() {
        if (::browser.isInitialized) {
            onMain { browser.finishAndRemoveTask() }
        }
    }

    @Test
    fun testColdStartHomeTabLifecycleAndSettingsEntry() {
        // Starting a new task exercises BrowserActivity's cold-start path. Persisted browser
        // state is intentionally not cleared: a device may already contain several tabs or a
        // custom configured home page, neither of which should make this smoke test destructive.
        waitUntil("BrowserActivity should restore or create a tab") {
            onMain { browser.findViewById<FrameLayout>(R.id.tab_host).childCount >= 1 }
        }
        assertTrue(
            "The browser root must be visible after cold start",
            onMain { browser.findViewById<View>(R.id.browser_root).visibility == View.VISIBLE },
        )

        click(R.id.tabs_button)
        waitUntil("The tab switcher should open") {
            onMain { browser.findViewById<View>(R.id.tab_list_overlay).visibility == View.VISIBLE }
        }
        val initialTabCount = tabSwitcherCount()
        val initialGroupCount = tabGroupCount()
        assertTrue("A cold-start browser must have at least one tab", initialTabCount >= 1)
        assertTrue(
            "The floating automation control must not overlap the tab switcher",
            onMain { browser.findViewById<View>(R.id.floating_ball).visibility == View.GONE },
        )
        assertTrue(
            "Every rendered tab card should expose its count and location",
            onMain {
                val firstGroup = browser.findViewById<LinearLayout>(R.id.tab_list_container).getChildAt(0)
                firstGroup.findViewById<TextView>(R.id.tab_group_count).text.isNotBlank() &&
                    firstGroup.findViewById<TextView>(R.id.tab_item_url).text.isNotBlank()
            },
        )

        val multiProfileSupported = WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        if (multiProfileSupported) {
            click(R.id.tab_list_new_group_button)
            waitUntil("A new group should contain its selected default tab") {
                tabGroupCount() == initialGroupCount + 1 &&
                    tabSwitcherCount() == initialTabCount + 1 &&
                    emptyGroupCount() == 0
            }
            click(R.id.tabs_button)
            waitUntil("The tab switcher should reopen after creating the group") {
                onMain { browser.findViewById<View>(R.id.tab_list_overlay).visibility == View.VISIBLE }
            }
        }

        val tabCountBeforeHeaderAdd = tabSwitcherCount()
        val initialProfileName = if (multiProfileSupported) activeProfileName() else null
        val activeGroupId = onMain {
            browser.appGraph.browserTabRepository.listTabs().single { it.active }.groupId
        }

        onMain {
            val groups = browser.findViewById<LinearLayout>(R.id.tab_list_container)
            val activeGroup = (0 until groups.childCount)
                .map(groups::getChildAt)
                .single { it.tag == activeGroupId }
            activeGroup.findViewById<ImageButton>(R.id.tab_group_new_tab).performClick()
        }
        waitUntil("Creating a tab should increase the tab count") {
            tabButtonCount() == tabCountBeforeHeaderAdd + 1
        }
        assertEquals(
            "A group-header new tab must use that group instead of the active group implicitly",
            activeGroupId,
            onMain { browser.appGraph.browserTabRepository.listTabs().single { it.active }.groupId },
        )
        if (initialProfileName != null) {
            val newProfileName = activeProfileName()
            assertNotNull("A new tab must have a named WebView profile", newProfileName)
            assertEquals("A regular new tab must reuse the active group's profile", initialProfileName, newProfileName)
        }

        // Use the newly selected tab to exercise the bundled home without relying on any stored
        // home-page preference. This URL is intercepted by BrowserActivity and served from assets.
        onMain {
            browser.findViewById<EditText>(R.id.url_input).setText(INTERNAL_HOME_URL)
            browser.findViewById<View>(R.id.go_button).performClick()
        }
        waitUntil("The bundled home page should become the active WebView URL") {
            activeWebViewUrl() == INTERNAL_HOME_URL
        }

        click(R.id.tabs_button)
        waitUntil("The tab switcher should show the newly created tab") {
            tabSwitcherCount() == initialTabCount + 1
        }
        closeSelectedTab()
        waitUntil("Closing a tab should restore the previous tab count") {
            tabButtonCount() == initialTabCount
        }

        val settingsMonitor = instrumentation.addMonitor(
            SettingsActivity::class.java.name,
            null,
            false,
        )
        var settings: Activity? = null
        try {
            click(R.id.more_button)
            waitUntil("The more menu should open") {
                onMain { browser.findViewById<View>(R.id.more_menu_overlay).visibility == View.VISIBLE }
            }
            click(R.id.more_settings_button)
            settings = settingsMonitor.waitForActivityWithTimeout(ACTIVITY_LAUNCH_TIMEOUT_MS)
            assertNotNull("More menu settings entry should launch SettingsActivity", settings)
        } finally {
            settings?.finish()
            instrumentation.removeMonitor(settingsMonitor)
        }
    }

    @Test
    fun testAutomationQueueEntryShowsLiveCountAndOpens() {
        waitUntil("BrowserActivity should restore or create a tab") {
            onMain { browser.findViewById<FrameLayout>(R.id.tab_host).childCount >= 1 }
        }
        val activeTabId = onMain {
            browser.appGraph.browserTabRepository.listTabs().single { it.active }.id
        }
        onMain { findActiveWebView()?.loadUrl("https://example.com") }
        waitUntil("Floating automation control should appear outside the bundled home") {
            onMain { browser.findViewById<View>(R.id.floating_ball).visibility == View.VISIBLE }
        }

        try {
            onMain {
                browser.appGraph.autoBrowseCoordinator.start(
                    activeTabId,
                    "nodeloc",
                    AutoBrowseMessage.WaitingForListReady,
                )
                browser.appGraph.autoBrowseCoordinator.replaceUpcomingTopics(
                    listOf(
                        AutoBrowseQueueItem("next-1", "First queued topic"),
                        AutoBrowseQueueItem("next-2", "Second queued topic"),
                    )
                )
            }
            click(R.id.floating_ball)
            waitUntil("Queue entry should show the live count") {
                onMain {
                    val button = browser.findViewById<TextView>(R.id.automation_menu_queue_button)
                    button.visibility == View.VISIBLE && button.text.toString().contains("2")
                }
            }
            click(R.id.automation_menu_queue_button)
            waitUntil("Queue entry should leave the automation menu after opening") {
                onMain {
                    browser.findViewById<View>(R.id.automation_menu_overlay).visibility == View.GONE
                }
            }

            onMain {
                browser.appGraph.autoBrowseCoordinator.replaceUpcomingTopics(
                    listOf(AutoBrowseQueueItem("next-2", "Second queued topic"))
                )
            }
            instrumentation.waitForIdleSync()
        } finally {
            onMain {
                browser.appGraph.autoBrowseCoordinator.stop()
                findActiveWebView()?.loadUrl(INTERNAL_HOME_URL)
            }
        }
    }

    @Test
    fun testWebFileInputOpensSystemDocumentPicker() {
        waitUntil("BrowserActivity should restore or create a tab") {
            onMain { browser.findViewById<FrameLayout>(R.id.tab_host).childCount >= 1 }
        }
        waitUntil("The active WebView should finish its cold-start navigation") {
            onMain { findActiveWebView()?.url != null }
        }
        try {
            onMain {
                findActiveWebView()?.loadDataWithBaseURL(
                    UPLOAD_TEST_URL,
                    """
                        <!doctype html>
                        <title>$UPLOAD_TEST_TITLE</title>
                        <meta name="viewport" content="width=device-width,initial-scale=1">
                        <input type="file" accept="image/*,.pdf" multiple
                            style="position:fixed;inset:0;width:100%;height:100%;font-size:24px">
                    """.trimIndent(),
                    "text/html",
                    "UTF-8",
                    null,
                )
            }
            waitUntil("The isolated upload test page should load") {
                onMain { findActiveWebView()?.title == UPLOAD_TEST_TITLE }
            }

            val bounds = onMain {
                Rect().also { require(findActiveWebView()?.getGlobalVisibleRect(it) == true) }
            }
            val downTime = SystemClock.uptimeMillis()
            instrumentation.sendPointerSync(
                MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY(), 0),
            )
            instrumentation.sendPointerSync(
                MotionEvent.obtain(
                    downTime,
                    SystemClock.uptimeMillis(),
                    MotionEvent.ACTION_UP,
                    bounds.exactCenterX(),
                    bounds.exactCenterY(),
                    0,
                ),
            )
            waitUntil("A webpage file input should request the system document picker") {
                shellOutput("dumpsys activity top").contains(Intent.ACTION_OPEN_DOCUMENT)
            }
        } finally {
            if (shellOutput("dumpsys activity top").contains(Intent.ACTION_OPEN_DOCUMENT)) {
                instrumentation.uiAutomation.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK)
                instrumentation.waitForIdleSync()
            }
            onMain { findActiveWebView()?.loadUrl(INTERNAL_HOME_URL) }
        }
    }

    @Test
    fun testColdStartRestoresSavedUrlsAndActiveTabWithoutReplacingThemWithHome() {
        val repository = instrumentation.targetContext.appGraph.browserTabRepository
        val existingRecords = repository.listTabs()
        val originalActiveId = existingRecords.firstOrNull { it.active }?.id
        val groupId = requireNotNull(existingRecords.firstOrNull()?.groupId) {
            "Cold start must create a tab group before this regression test"
        }
        val nextPosition = existingRecords.filter { it.groupId == groupId }.maxOfOrNull { it.position }?.plus(1) ?: 0
        val firstTabId = "restore-url-${UUID.randomUUID()}"
        val secondTabId = "restore-url-${UUID.randomUUID()}"
        val firstUrl = "https://first-unreachable.invalid/session-recovery"
        val secondUrl = "https://second-unreachable.invalid/session-recovery"

        onMain { browser.finishAndRemoveTask() }
        repository.saveTab(
            BrowserTabRecord(
                id = firstTabId,
                groupId = groupId,
                url = firstUrl,
                title = "First unreachable target",
                position = nextPosition,
                active = false,
                desktopMode = false,
                updatedAtEpochMs = System.currentTimeMillis(),
            ),
        )
        repository.saveTab(
            BrowserTabRecord(
                id = secondTabId,
                groupId = groupId,
                url = secondUrl,
                title = "Second unreachable target",
                position = nextPosition + 1,
                active = true,
                desktopMode = true,
                updatedAtEpochMs = System.currentTimeMillis(),
            ),
        )
        repository.setActiveTab(secondTabId)

        try {
            browser = instrumentation.startActivitySync(
                Intent(instrumentation.targetContext, BrowserActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_CLEAR_TASK or Intent.FLAG_ACTIVITY_NEW_TASK)
                },
            ) as BrowserActivity

            waitUntil("冷启动应恢复关闭前的 active Tab 目标 URL") {
                activeWebViewUrl() == secondUrl
            }
            val restored = repository.listTabs().associateBy(BrowserTabRecord::id)
            assertEquals(firstUrl, restored.getValue(firstTabId).url)
            assertEquals(secondUrl, restored.getValue(secondTabId).url)
            assertTrue(restored.getValue(secondTabId).active)
        } finally {
            onMain { browser.finishAndRemoveTask() }
            repository.deleteTab(firstTabId)
            repository.deleteTab(secondTabId)
            originalActiveId?.let(repository::setActiveTab)
        }
    }

    private fun click(viewId: Int) {
        onMain { browser.findViewById<View>(viewId).performClick() }
    }

    private fun tabSwitcherCount(): Int = onMain {
        val groups = browser.findViewById<LinearLayout>(R.id.tab_list_container)
        (0 until groups.childCount).sumOf { index ->
            groups.getChildAt(index).findViewById<LinearLayout>(R.id.tab_group_tabs).childCount
        }
    }

    private fun tabGroupCount(): Int = onMain {
        browser.findViewById<LinearLayout>(R.id.tab_list_container).childCount
    }

    private fun emptyGroupCount(): Int = onMain {
        val groups = browser.findViewById<LinearLayout>(R.id.tab_list_container)
        (0 until groups.childCount).count { index ->
            groups.getChildAt(index).findViewById<LinearLayout>(R.id.tab_group_tabs).childCount == 0
        }
    }

    private fun tabButtonCount(): Int = onMain {
        browser.findViewById<TextView>(R.id.tabs_button).text.toString().toInt()
    }

    private fun closeSelectedTab() = onMain {
        val groups = browser.findViewById<LinearLayout>(R.id.tab_list_container)
        val selectedRow = (0 until groups.childCount).asSequence()
            .flatMap { groupIndex ->
                val rows = groups.getChildAt(groupIndex)
                    .findViewById<LinearLayout>(R.id.tab_group_tabs)
                (0 until rows.childCount).asSequence().map(rows::getChildAt)
            }
            .first { row -> row.findViewById<TextView>(R.id.tab_item_title).typeface.isBold }
        selectedRow.findViewById<ImageButton>(R.id.tab_item_close).performClick()
    }

    private fun activeWebViewUrl(): String? = onMain { findActiveWebView()?.url }

    private fun activeProfileName(): String? = onMain {
        findActiveWebView()?.let(WebViewCompat::getProfile)?.name
    }

    private fun findActiveWebView(): WebView? {
        val host = browser.findViewById<FrameLayout>(R.id.tab_host)
        return (0 until host.childCount)
            .mapNotNull { host.getChildAt(it) as? WebView }
            .firstOrNull { it.alpha >= ACTIVE_TAB_ALPHA }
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

    private fun shellOutput(command: String): String = ParcelFileDescriptor.AutoCloseInputStream(
        instrumentation.uiAutomation.executeShellCommand(command),
    ).bufferedReader().use { it.readText() }

    private companion object {
        const val INTERNAL_HOME_URL = "https://appassets.androidplatform.net/assets/home/index.html"
        const val UPLOAD_TEST_URL = "https://upload-test.invalid/"
        const val UPLOAD_TEST_TITLE = "Upload picker test"
        const val UI_TIMEOUT_MS = 10_000L
        const val ACTIVITY_LAUNCH_TIMEOUT_MS = 5_000L
        const val POLL_INTERVAL_MS = 50L
        const val ACTIVE_TAB_ALPHA = 0.99f
    }
}
