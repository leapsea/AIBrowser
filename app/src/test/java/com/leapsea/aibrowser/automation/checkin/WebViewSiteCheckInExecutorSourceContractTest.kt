package com.leapsea.aibrowser.automation.checkin

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * WebView 生命周期依赖 Android 主线程，纯 JVM 环境无法可靠实例化真实宿主。
 * 本测试因此只锁定高风险源码片段，并以函数边界切片，避免全文件 contains 误报。
 * 行为正确性仍需设备测试验证；这里防止静态回归扩大公开动作或导航权限。
 */
class WebViewSiteCheckInExecutorSourceContractTest {
    private val source by lazy { sourceFile().readText() }
    // 测试先按函数锚点缩小范围，避免其他注释或 API 名称形成假阳性。

    @Test
    fun `executor contains exactly one public click and verification remains read only`() {
        // `.click()` 是公开动作的窄签名；生产执行器全文件只能出现一次。
        assertEquals(1, Regex("\\.click\\(\\)").findAll(source).count())
        val verification = functionRegion("private fun buildVerificationScript", "private fun finishIfCurrent")

        // 验证阶段不得因结果未及时出现而再次点击或提交表单。
        assertFalse(verification.contains(".click("))
        assertFalse(verification.contains(".submit("))
    }

    @Test
    fun `redirect guard rejects non https and hosts outside allowlist`() {
        val guard = functionRegion("override fun shouldOverrideUrlLoading", "override fun onPageStarted")

        // 两个谓词必须位于同一重定向守卫，缺少任一项都会扩大临时 WebView 权限。
        assertTrue(guard.contains("uri.scheme != \"https\""))
        assertTrue(guard.contains("uri.host?.lowercase() !in active.config.allowedHosts"))
    }

    @Test
    fun `dispose cancels delayed work and destroys web view`() {
        val dispose = functionRegion("private fun dispose", "private fun decodeObject")

        // 清 Handler、停止加载、解除 client、destroy 构成终态后的完整资源边界。
        assertTrue(dispose.contains("handler.removeCallbacksAndMessages(null)"))
        assertTrue(dispose.contains("active.webView.stopLoading()"))
        assertTrue(dispose.contains("active.webView.webViewClient = WebViewClient()"))
        assertTrue(dispose.contains("active.webView.destroy()"))
    }

    private fun functionRegion(startMarker: String, endMarker: String): String {
        // 明确的相邻函数锚点让断言只观察目标职责，不受其他方法同名 API 干扰。
        val afterStart = source.substringAfter(startMarker, missingDelimiterValue = "")
        require(afterStart.isNotEmpty()) { "missing source marker: $startMarker" }
        return afterStart.substringBefore(endMarker).also {
            require(it != afterStart) { "missing source marker: $endMarker" }
        }
    }

    private fun sourceFile(): File {
        // 支持从仓库根或 app 模块运行 Gradle，两个路径都指向同一生产源码。
        val relative = "src/main/java/com/leapsea/aibrowser/automation/checkin/WebViewSiteCheckInExecutor.kt"
        return listOf(File(relative), File("app/$relative")).firstOrNull(File::isFile)
            ?: error("WebViewSiteCheckInExecutor source not found")
    }
}
