package com.leapsea.aibrowser.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定地址栏刷新图标的旋转层、方向、中心点与点击触发顺序。 */
class AddressBarReloadAnimationContractTest {
    @Test
    fun `reload action rotates only the centered icon before reloading webview`() {
        val layout = source("res/layout/activity_browser.xml")
        val button = source("java/com/leapsea/aibrowser/ui/CenteredIconImageButton.kt")
        val browser = source("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt")
        val reloadBranch = browser.substringAfter("AddressBarActionPolicy.Action.RELOAD -> {")
            .substringBefore("}")

        // 自定义 View 只替换地址栏动作按钮，不扩散到其他 ImageButton。
        assertTrue(layout.contains("<com.leapsea.aibrowser.ui.CenteredIconImageButton"))
        assertTrue(layout.contains("android:id=\"@+id/go_button\""))
        // 圆环中心必须经过 drawable 的实际缩放与 padding 映射，不能再用 View 外框中心代替。
        assertTrue(button.contains("RELOAD_RING_CENTER_X_FRACTION = 0.45675f"))
        assertTrue(button.contains("imageMatrix.mapPoints(iconRotationPivot)"))
        assertTrue(button.contains("iconRotationPivot[0] += paddingLeft"))
        assertTrue(button.contains("iconRotationPivot[1] += paddingTop"))
        assertTrue(button.contains("canvas.rotate(iconRotationDegrees, iconRotationPivot[0], iconRotationPivot[1])"))
        assertFalse(button.contains("canvas.rotate(iconRotationDegrees, width / 2f, height / 2f)"))
        assertTrue(button.contains("ValueAnimator.ofFloat(0f, FULL_ROTATION_DEGREES)"))
        assertTrue(button.contains("FULL_ROTATION_DEGREES = 360f"))
        assertTrue(button.contains("LinearInterpolator()"))
        assertTrue(browser.contains("executeAddressBarAction(animateReload = true)"))
        assertTrue(reloadBranch.contains("if (animateReload) goButton.rotateIconClockwiseOnce()"))
        // 先启动动画再刷新，保证快速页面回调也不会取消点击反馈。
        assertTrue(reloadBranch.indexOf("goButton.rotateIconClockwiseOnce()") < reloadBranch.indexOf("webView?.reload()"))
    }

    private fun source(relativePath: String): String = listOf(
        File("src/main/$relativePath"),
        File("app/src/main/$relativePath"),
    ).firstOrNull(File::isFile)?.readText() ?: error("Missing $relativePath")
}
