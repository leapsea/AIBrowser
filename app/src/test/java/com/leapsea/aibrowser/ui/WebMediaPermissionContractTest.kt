package com.leapsea.aibrowser.ui

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定网页媒体权限的 Manifest、WebView 回调和地址栏状态边界。 */
class WebMediaPermissionContractTest {
    @Test
    fun `manifest declares camera and microphone runtime permissions`() {
        val manifest = projectFile("app/src/main/AndroidManifest.xml", "src/main/AndroidManifest.xml").readText()

        assertTrue(manifest.contains("android.permission.CAMERA"))
        assertTrue(manifest.contains("android.permission.RECORD_AUDIO"))
    }

    @Test
    fun `WebView callbacks delegate request cancellation and lifecycle cleanup`() {
        val browser = projectFile(
            "app/src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt",
            "src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt",
        ).readText()
        // WebChromeClient/WebViewClient 回调已拆入 BrowserWebViewFactory；Tab 生命周期清理仍在 Activity。
        val webViewFactory = projectFile(
            "app/src/main/java/com/leapsea/aibrowser/ui/browser/BrowserWebViewFactory.kt",
            "src/main/java/com/leapsea/aibrowser/ui/browser/BrowserWebViewFactory.kt",
        ).readText()

        assertTrue(webViewFactory.contains("override fun onPermissionRequest(request: PermissionRequest?)"))
        assertTrue(webViewFactory.contains("override fun onPermissionRequestCanceled(request: PermissionRequest?)"))
        assertTrue(webViewFactory.contains("webMediaPermissionCoordinator.onPageNavigationStarted(tabId)"))
        assertTrue(browser.contains("webMediaPermissionCoordinator.onWebViewReleased(tabId)"))
        assertTrue(browser.contains("webMediaPermissionCoordinator.onTabClosed(tabId)"))
    }

    @Test
    fun `restore waiting activity consumes stale runtime result without granting`() {
        // 恢复等待页会提前结束浏览器装配；平台结果仍可在 onStart 交付。
        val browser = projectFile(
            "app/src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt",
            "src/main/java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt",
        ).readText()
        // 只检查平台注册回调的作用域，避免其他位置的同名调用造成假通过。
        val callback = browser.substringAfter("private val webMediaRuntimePermissionLauncher")
            .substringBefore("private lateinit var webMediaPermissionCoordinator")
        // 已装配页面交给请求状态机，未装配分支只能丢弃原槽位。
        assertTrue(callback.contains("webMediaPermissionCoordinator.onRuntimePermissionResult(result)"))
        assertTrue(callback.substringAfter("} else {").contains("viewModel.mediaPermissionResults.consumeResult()"))
        // 等待期间没有可授权的网页，来源校验在访问 TabManager 前失败关闭。
        val sourceCheck = browser.substringAfter("private fun isActiveWebMediaRequestContext")
            .substringBefore("private fun onWebMediaIndicatorStateChanged")
        assertTrue(sourceCheck.contains("if (!::tabManager.isInitialized || browserDataRestoreInProgress) return false"))
    }

    @Test
    fun `address bar reserves independent camera and microphone indicators`() {
        val layout = projectFile(
            "app/src/main/res/layout/activity_browser.xml",
            "src/main/res/layout/activity_browser.xml",
        ).readText()

        assertTrue(layout.contains("@+id/web_media_indicator_container"))
        assertTrue(layout.contains("@+id/web_camera_indicator"))
        assertTrue(layout.contains("@+id/web_microphone_indicator"))
        // 媒体容器的尾部偏移必须等于按钮槽位宽度，才不会压住刷新图标。
        assertTrue(layout.contains("android:layout_marginEnd=\"40dp\""))

        val mediaIndicators = layout
            .substringAfter("@+id/web_media_indicator_container")
            .substringBefore("@+id/go_button")
        val goButton = layout.substringAfter("@+id/go_button").substringBefore("/>")

        // 状态图标（资源嗅探、摄像头、麦克风）可视区域为 20dp，刷新按钮使用与输入框等高的 40dp 槽位。
        assertTrue(mediaIndicators.contains("@+id/web_sniff_indicator"))
        assertEquals(3, Regex("android:layout_width=\\\"32dp\\\"").findAll(mediaIndicators).count())
        assertTrue(goButton.contains("android:layout_width=\"40dp\""))
        assertTrue(goButton.contains("android:paddingStart=\"4dp\""))
        assertTrue(goButton.contains("android:paddingEnd=\"4dp\""))
    }

    @Test
    fun `new media requests pulse once and then use the regular color`() {
        val controller = projectFile(
            "app/src/main/java/com/leapsea/aibrowser/ui/browser/AddressBarMediaIndicatorController.kt",
            "src/main/java/com/leapsea/aibrowser/ui/browser/AddressBarMediaIndicatorController.kt",
        ).readText()

        // 480ms × 6 个半周期约为 2.9 秒；结束后不保留主题色或半透明状态。
        assertTrue(controller.contains("const val PULSE_HALF_CYCLE_MS = 480L"))
        assertTrue(controller.contains("const val PULSE_REPEAT_COUNT = 5"))
        assertTrue(controller.contains("setTint(indicator, regularColor)"))
        assertTrue(controller.contains("ValueAnimator.areAnimatorsEnabled()"))
    }

    private fun projectFile(vararg candidates: String): File =
        candidates.map(::File).firstOrNull(File::isFile) ?: error("Missing ${candidates.joinToString()}")
}
