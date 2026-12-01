package com.leapsea.aibrowser.ui.browser

import android.content.Context
import android.content.Intent
import android.view.View
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.test.platform.app.InstrumentationRegistry
import com.leapsea.aibrowser.R
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 在真实 Android 视图树中验证全屏会话、来源校验和 PiP 控件切换，不依赖站点或联网视频。
 * 系统画中画的实际播放与设备兼容性仍需使用真实网页视频验收。
 */
class WebVideoPresentationInstrumentationTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private lateinit var browser: BrowserActivity
    private lateinit var source: TrackingWebView
    private lateinit var controller: WebVideoPresentationController
    private lateinit var content: View

    @Before
    fun launch() {
        // 测试来源是独立的空 WebView，不改写用户已保存 Tab 的导航或播放状态。
        browser = instrumentation.startActivitySync(Intent(instrumentation.targetContext, BrowserActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }) as BrowserActivity
        onMain {
            content = browser.findViewById(R.id.browser_root)
            source = TrackingWebView(browser)
            controller = WebVideoPresentationController(browser, content) { tabId, page ->
                tabId == ACTIVE_TAB && page === source
            }
        }
    }

    @After
    fun finish() = onMain {
        // 控制器先释放回调，再销毁测试 WebView，保持与生产回收顺序一致。
        if (::controller.isInitialized) controller.destroy()
        if (::source.isInitialized) source.destroy()
        if (::browser.isInitialized) browser.finishAndRemoveTask()
    }

    @Test
    fun fullscreenExitRestoresContentAndNotifiesOnlyOnce() = onMain {
        val video = FrameLayout(browser)
        var hidden = 0
        controller.show(ACTIVE_TAB, source, video) { hidden++ }
        // 检查父节点而非仅看可见性，确保视图已交给真正的全屏绘制容器。
        assertSame(browser.findViewById(R.id.web_video_surface), video.parent)
        assertEquals(View.GONE, content.visibility)
        browser.findViewById<View>(R.id.web_video_exit).performClick()
        // Chromium 可以在宿主退出后再补发 hide；重复清理必须幂等。
        assertFalse(controller.hide())
        assertEquals(1, hidden)
        assertNull(video.parent)
        assertEquals(View.VISIBLE, content.visibility)
    }

    @Test
    fun backgroundAndDuplicateRequestsCannotReplaceCurrentPlayer() = onMain {
        var rejected = 0
        val backgroundVideo = FrameLayout(browser)
        controller.show(BACKGROUND_TAB, source, backgroundVideo) { rejected++ }
        assertEquals(1, rejected)
        assertNull(backgroundVideo.parent)
        assertEquals(View.VISIBLE, content.visibility)
        val currentVideo = FrameLayout(browser)
        controller.show(ACTIVE_TAB, source, currentVideo) { }
        // 两次请求来自同一 Tab 时也不能替换正在播放的实例。
        val duplicateVideo = FrameLayout(browser)
        controller.show(ACTIVE_TAB, source, duplicateVideo) { rejected++ }
        assertEquals(2, rejected)
        assertNull(duplicateVideo.parent)
        assertSame(browser.findViewById(R.id.web_video_surface), currentVideo.parent)
    }

    @Test
    fun pipUiChangesRetainTheSamePlayerAndRestoreControls() = onMain {
        val video = FrameLayout(browser)
        controller.show(ACTIVE_TAB, source, video) { }
        val parent = video.parent
        val host = browser.findViewById<View>(R.id.web_video_fullscreen)
        val controls = browser.findViewById<View>(R.id.web_video_controls)
        // 这里只驱动系统回调后的投影；实际进入 PiP 需要设备的系统授权。
        controller.onPipModeChanged(true)
        assertEquals(View.GONE, controls.visibility)
        assertFalse(host.keepScreenOn)
        assertSame(parent, video.parent)
        controller.onPipModeChanged(false)
        assertEquals(View.VISIBLE, controls.visibility)
        assertTrue(host.keepScreenOn)
        assertEquals(View.GONE, content.visibility)
        assertSame(parent, video.parent)
    }

    @Test
    fun stoppingHostPausesSourceAndReleasedSourcesAreNeverResumed() = onMain {
        controller.show(ACTIVE_TAB, source, FrameLayout(browser)) { }
        controller.onHostStopped()
        assertEquals(1, source.pauses)
        assertEquals(View.VISIBLE, content.visibility)
        // 返回宿主恢复一次；再次回调不能反复唤醒网页资源。
        controller.onHostStarted()
        controller.onHostStarted()
        assertEquals(1, source.resumes)
        controller.show(ACTIVE_TAB, source, FrameLayout(browser)) { }
        controller.onHostStopped()
        // LRU 回收会清除待恢复来源，不能再触碰已销毁 WebView。
        controller.onWebViewReleased(ACTIVE_TAB, source, rendererGone = false)
        controller.onHostStarted()
        assertEquals(1, source.resumes)
    }

    @Test
    fun switchingTabsAndRendererLossReleaseThePlayerSafely() = onMain {
        var hidden = 0
        controller.show(ACTIVE_TAB, source, FrameLayout(browser)) { hidden++ }
        // 当前 Tab 的普通元数据刷新不会撤销播放器，实际换页才撤销。
        controller.onTabSelected(ACTIVE_TAB)
        assertEquals(View.GONE, content.visibility)
        controller.onTabSelected(BACKGROUND_TAB)
        assertEquals(1, hidden)
        controller.show(ACTIVE_TAB, source, FrameLayout(browser)) { hidden++ }
        // 崩溃后的渲染器不应再被 CustomViewCallback 调用。
        controller.onWebViewReleased(ACTIVE_TAB, source, rendererGone = true)
        assertEquals(1, hidden)
        assertEquals(View.VISIBLE, content.visibility)
        assertNull(browser.findViewById<View>(R.id.web_video_fullscreen))
    }

    @Test
    fun staleSourceHideCannotCloseReplacementAndPageExitDoesNotEchoCallback() = onMain {
        var hidden = 0
        val stale = WebView(browser)
        try {
            // 来源释放与全屏退出必须分别处理，当前视图不会因另一个实例被回收而移除。
            val video = FrameLayout(browser)
            controller.show(ACTIVE_TAB, source, video) { hidden++ }
            // 渲染器恢复可以沿用 Tab ID，必须同时验证具体 WebView 实例。
            controller.hideForSource(ACTIVE_TAB, stale)
            assertEquals(View.GONE, content.visibility)
            assertEquals(0, hidden)
            // 网页已自行退出时只拆除视图，不能重复发送退出请求。
            controller.hideForSource(ACTIVE_TAB, source, notifyPage = false)
            assertEquals(0, hidden)
            assertNull(video.parent)
            assertEquals(View.VISIBLE, content.visibility)
        } finally {
            stale.destroy()
        }
    }

    private fun onMain(block: () -> Unit) = instrumentation.runOnMainSync(block)

    private class TrackingWebView(context: Context) : WebView(context) {
        // 记录平台生命周期调用次数，检测重复恢复和销毁后回调，不替代真实 WebView 行为。
        var pauses = 0
        var resumes = 0
        override fun onPause() { pauses++; super.onPause() }
        override fun onResume() { resumes++; super.onResume() }
    }

    private companion object {
        const val ACTIVE_TAB = "active-video-tab"
        const val BACKGROUND_TAB = "background-video-tab"
    }
}
