package com.leapsea.aibrowser.ui.video

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** 视频增强的结构约束：不向网页暴露宿主对象、Cookie 不进 Intent、后台播放只在设置开启时工作。 */
class VideoPlaybackContractTest {
    private fun main(path: String): String {
        val roots = listOf(File("src/main"), File("app/src/main"))
        return roots.map { File(it, path) }.first { it.isFile }.readText()
    }

    @Test
    fun `web video control uses one shot scripts without javascript interfaces`() {
        val scripts = main("java/com/leapsea/aibrowser/ui/video/WebVideoScripts.kt")
        val background = main("java/com/leapsea/aibrowser/ui/browser/WebVideoBackgroundPlayback.kt")
        val presentation = main("java/com/leapsea/aibrowser/ui/browser/WebVideoPresentationController.kt")
        listOf(scripts, background, presentation).forEach { source ->
            assertFalse(source.contains("addJavascriptInterface"))
            assertFalse(source.contains("addWebMessageListener"))
            assertFalse(source.contains("addDocumentStartJavaScript"))
        }
        // 倍速守护只作用于选中的 video，并同步 defaultPlaybackRate 以覆盖切换片源。
        assertTrue(scripts.contains("v.defaultPlaybackRate = \$rate"))
        assertTrue(scripts.contains("'ratechange'"))
    }

    @Test
    fun `fullscreen locks landscape for wide videos and restores orientation`() {
        val presentation = main("java/com/leapsea/aibrowser/ui/browser/WebVideoPresentationController.kt")
        assertTrue(presentation.contains("ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE"))
        assertTrue(presentation.contains("activity.requestedOrientation = current.requestedOrientation"))
        assertTrue(presentation.contains("setAutoEnterEnabled(settings().autoPictureInPicture)"))
    }

    @Test
    fun `picture in picture moves the video out of the browser window`() {
        val presentation = main("java/com/leapsea/aibrowser/ui/browser/WebVideoPresentationController.kt")
        val layout = main("res/layout/browser_video_fullscreen.xml")
        val manifest = main("AndroidManifest.xml")
        // 小窗按钮把全屏视图交给独立任务的小窗页，浏览窗口不进入画中画。
        assertTrue(presentation.contains("setOnClickListener { moveToPipWindow(current) }"))
        assertTrue(presentation.contains("WebVideoPipBridge.start(activity"))
        assertTrue(presentation.contains("pinSourceTab(current.tabId)"))
        assertTrue(manifest.contains("android:name=\".ui.video.WebVideoPipActivity\""))
        // 内置播放器只由设置开关决定，全屏画面不再叠加“内置播放器”入口。
        assertFalse(layout.contains("web_video_native"))
        assertTrue(presentation.contains("builtIn && NativePlayableSourcePolicy.isPlayable(probe.src)"))
    }

    @Test
    fun `site player mode overlays nothing and built in web player replaces site controls`() {
        val presentation = main("java/com/leapsea/aibrowser/ui/browser/WebVideoPresentationController.kt")
        val layout = main("res/layout/browser_video_fullscreen.xml")
        // 控件层默认隐藏，只有内置网页播放器模式才显示并隐藏网站控件。
        assertTrue(layout.substringAfter("android:id=\"@+id/web_video_player\"").substringBefore(">").contains("android:visibility=\"gone\""))
        assertTrue(presentation.contains("if (mode == Mode.BUILT_IN) bindBuiltInPlayer(current, screen)"))
        assertTrue(presentation.contains("evaluateJavascript(WebVideoScripts.HIDE_PAGE_CONTROLS, null)"))
        assertTrue(presentation.contains("CHROME_HIDE_DELAY_MS"))
    }

    @Test
    fun `stale fullscreen sessions never block a new fullscreen request`() {
        val presentation = main("java/com/leapsea/aibrowser/ui/browser/WebVideoPresentationController.kt")
        val show = presentation.substringAfter("fun show(").substringBefore("val current = FullscreenSession")
        // 新请求到来时残留会话被清理而不是拒绝；关闭整体画中画时结束全屏，避免留下残留会话。
        assertFalse(show.contains("session != null ||"))
        assertTrue(show.contains("hide(notifyPage = false, expandPip = false)"))
        assertTrue(presentation.contains("if (!inPip && !visible)"))
        // 内置播放器先把全屏视图挂到窗口（黑色占位）再探测，Chromium 才能完整退出全屏。
        assertTrue(show.contains("attachScreen(current, Mode.PENDING)") || presentation.contains("attachScreen(current, Mode.PENDING)"))
        assertTrue(presentation.contains("evaluateJavascript(WebVideoScripts.EXIT_FULLSCREEN, null)"))
    }

    @Test
    fun `leaving fullscreen restores the page scroll position`() {
        val presentation = main("java/com/leapsea/aibrowser/ui/browser/WebVideoPresentationController.kt")
        assertTrue(presentation.contains("current.scrollY = source.scrollY"))
        assertTrue(presentation.contains("restoreScroll(previous)"))
    }

    @Test
    fun `handing off to the native player locks the web video until it closes`() {
        val presentation = main("java/com/leapsea/aibrowser/ui/browser/WebVideoPresentationController.kt")
        val player = main("java/com/leapsea/aibrowser/ui/video/NativeVideoPlayerActivity.kt")
        assertTrue(presentation.contains("source.evaluateJavascript(WebVideoScripts.HANDOFF_PAUSE, null)"))
        assertTrue(presentation.contains("WebVideoScripts.RELEASE_HANDOFF"))
        assertTrue(player.contains("request?.onClosed()"))
    }

    @Test
    fun `native player receives cookies in process and per request`() {
        val player = main("java/com/leapsea/aibrowser/ui/video/NativeVideoPlayerActivity.kt")
        // Intent 只带一次性令牌；Cookie 由 ResolvingDataSource 按每个请求地址读取。
        assertTrue(player.contains("putExtra(EXTRA_TOKEN, NativeVideoLaunchStore.put(request))"))
        assertFalse(player.contains("putExtra(\"Cookie\""))
        assertTrue(player.contains("ResolvingDataSource.Factory"))
        assertTrue(player.contains("request.cookieFor(target)"))
        assertTrue(player.contains("MediaRefererPolicy.refererFor(request.pageUrl, target)"))
    }

    @Test
    fun `background playback is gated by the setting and declared as media service`() {
        val background = main("java/com/leapsea/aibrowser/ui/browser/WebVideoBackgroundPlayback.kt")
        val browser = main("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt")
        val manifest = main("AndroidManifest.xml")
        assertTrue(background.contains("if (!settings().backgroundPlayback)"))
        assertTrue(browser.contains("!keepVideoPlaying) webVideoPresentation.onHostStopped()"))
        assertTrue(manifest.contains("android.permission.FOREGROUND_SERVICE_MEDIA_PLAYBACK"))
        assertTrue(manifest.contains("android:foregroundServiceType=\"mediaPlayback\""))
        assertTrue(manifest.contains("android:name=\".ui.video.NativeVideoPlayerActivity\""))
    }
}
