package com.leapsea.aibrowser.ui.miniwindow

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.domain.miniwindow.MiniWindowSettings
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test

/**
 * 端到端验证 MiniWindow 的 PiP 行为与任务快照显示。
 */
class AutomationMiniWindowActivityInstrumentationTest {
    private val instrumentation
        get() = InstrumentationRegistry.getInstrumentation()

    private val graph
        get() = instrumentation.targetContext.appGraph

    private var activity: AutomationMiniWindowActivity? = null
    private var originalMiniWindowSettings: MiniWindowSettings? = null

    /**
     * 每条测试启动前构造最小运行会话，并关闭用户设置干扰。
     */
    @Before
    fun createActiveTask() {
        assumeTrue(AutomationMiniWindowActivity.isSupported(instrumentation.targetContext))
        originalMiniWindowSettings = graph.miniWindowSettingsRepository.load()
        graph.miniWindowSettingsRepository.save(MiniWindowSettings())
        graph.automationTaskStatusPublisher.start()
        graph.sessionCoordinator.start(
            tabId = TEST_TAB_ID,
            ruleId = TEST_RULE_ID,
            currentUrl = "https://example.com",
        )
    }

    /**
     * 清理阶段移除会话与测试设置，确保环境可复用。
     */
    @After
    fun cleanup() {
        graph.sessionCoordinator.pause(TEST_TAB_ID, "PIP_TEST_CLEANUP")
        graph.autoBrowseCoordinator.stop()
        activity?.let { launched ->
            instrumentation.runOnMainSync { launched.finish() }
        }
        originalMiniWindowSettings?.let(graph.miniWindowSettingsRepository::save)
    }

    @Test
    /**
     * 校验启动后能够进入 PiP 且展示的为共享快照接口字段。
     */
    fun statusActivityEntersPipAndUsesSharedSnapshotApi() {
        activity = instrumentation.startActivitySync(
            AutomationMiniWindowActivity.createIntent(instrumentation.targetContext).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        ) as AutomationMiniWindowActivity

        waitUntil("状态 Activity 应进入系统画中画") {
            instrumentation.runOnMainSyncResult { activity?.isInPictureInPictureMode == true }
        }
        val overview = graph.automationTaskStatusReader.readOverview()
        assertEquals(TEST_TAB_ID, overview.primaryTask()?.tabId)
        assertEquals(1, overview.activeTaskCount)
        assertTrue(
            instrumentation.runOnMainSyncResult {
                activity?.findViewById<TextView>(R.id.automation_mini_window_title)
                    ?.text
                    ?.isNotBlank() == true
                }
        )
        if (Build.VERSION.SDK_INT >= 33) {
            val actions = instrumentation.runOnMainSyncResult {
                activity?.createPictureInPictureParams()?.actions.orEmpty()
            }
            assertEquals(2, actions.size)
            assertEquals(
                instrumentation.targetContext.getString(R.string.notification_pause),
                actions[0].title.toString(),
            )
            assertEquals(
                instrumentation.targetContext.getString(R.string.notification_return),
                actions[1].title.toString(),
            )
        }
    }

    @Test
    /**
     * 进行中自动浏览任务的阶段显示必须包含剩余秒数。
     */
    fun autoBrowseReadingShowsRemainingSecondsInPhase() {
        graph.autoBrowseCoordinator.start(
            tabId = AUTO_BROWSE_TAB_ID,
            siteId = "nodeloc",
            message = com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage.WaitingForListReady,
        )
        graph.autoBrowseCoordinator.beginTopicReading(
            topicId = "topic-1",
            title = "Countdown topic",
            dwellTimeMs = 80_000L,
        )
        activity = launchMiniWindow()

        waitUntil("自动浏览阅读阶段应显示剩余秒数") {
            instrumentation.runOnMainSyncResult {
                val phaseText = activity?.findViewById<TextView>(R.id.automation_mini_window_phase)
                    ?.text
                    ?.toString()
                    .orEmpty()
                phaseText.contains(instrumentation.targetContext.getString(R.string.automation_mini_window_phase_running)) &&
                    phaseText.any(Char::isDigit)
            }
        }
    }

    @Test
    /**
     * 关闭设置后，PiP 中不应持有 FLAG_KEEP_SCREEN_ON。
     */
    fun disabledSettingDoesNotKeepScreenOnInPip() {
        activity = launchMiniWindow()

        waitUntil("状态 Activity 应进入系统画中画") {
            instrumentation.runOnMainSyncResult { activity?.isInPictureInPictureMode == true }
        }
        assertFalse(
            instrumentation.runOnMainSyncResult {
                activity?.window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
            },
        )
    }

    @Test
    /**
     * 打开设置后，PiP 中应立即保持常亮标志。
     */
    fun enabledSettingKeepsScreenOnInPip() {
        graph.miniWindowSettingsRepository.save(MiniWindowSettings(keepScreenOnInPictureInPicture = true))
        activity = launchMiniWindow()

        waitUntil("状态 Activity 应进入系统画中画并保持屏幕常亮") {
            instrumentation.runOnMainSyncResult {
                activity?.isInPictureInPictureMode == true &&
                    activity?.window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
            }
        }
    }

    @Test
    /**
     * 动态关闭设置后，当前 PiP 实例必须立即清除常亮标志。
     */
    fun disablingSettingImmediatelyClearsScreenOnFlagForCurrentPip() {
        graph.miniWindowSettingsRepository.save(MiniWindowSettings(keepScreenOnInPictureInPicture = true))
        activity = launchMiniWindow()

        waitUntil("状态 Activity 应进入系统画中画并保持屏幕常亮") {
            instrumentation.runOnMainSyncResult {
                activity?.isInPictureInPictureMode == true &&
                    activity?.window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) != 0
            }
        }
        graph.miniWindowSettingsRepository.save(MiniWindowSettings(keepScreenOnInPictureInPicture = false))
        waitUntil("关闭设置后当前画中画应立即清除屏幕常亮标志") {
            instrumentation.runOnMainSyncResult {
                activity?.window?.attributes?.flags?.and(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) == 0
            }
        }
    }

    private fun launchMiniWindow(): AutomationMiniWindowActivity =
        instrumentation.startActivitySync(
            AutomationMiniWindowActivity.createIntent(instrumentation.targetContext).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            },
        ) as AutomationMiniWindowActivity

    private fun waitUntil(message: String, condition: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + UI_TIMEOUT_MS
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return
            SystemClock.sleep(POLL_INTERVAL_MS)
        }
        throw AssertionError(message)
    }

    private fun <T> android.app.Instrumentation.runOnMainSyncResult(block: () -> T): T {
        var result: T? = null
        runOnMainSync { result = block() }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private companion object {
        const val TEST_TAB_ID = "pip-instrumentation-tab"
        const val AUTO_BROWSE_TAB_ID = "pip-auto-browse-tab"
        const val TEST_RULE_ID = "builtin-example-headline"
        const val UI_TIMEOUT_MS = 10_000L
        const val POLL_INTERVAL_MS = 50L
    }
}
