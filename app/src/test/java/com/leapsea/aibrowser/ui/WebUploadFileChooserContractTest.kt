package com.leapsea.aibrowser.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 文件上传协议校验：严格控制单选、权限与结果验证。
 */
class WebUploadFileChooserContractTest {
    @Test
    /**
     * 选择器只能请求 read-only 的单文件，防止写入型 URI 权限注入。
     */
    fun `web file input opens a single read only system document grant`() {
        // WebChromeClient 与 WebSettings 已从 BrowserActivity 拆入 BrowserWebViewFactory。
        val browser = source("java/com/leapsea/aibrowser/ui/browser/BrowserWebViewFactory.kt")
        // Intent 参数由独立控制器负责，工厂只转发 WebChromeClient 请求。
        val chooser = source("java/com/leapsea/aibrowser/ui/browser/WebUploadCoordinator.kt")

        assertTrue(browser.contains("override fun onShowFileChooser("))
        val documentIntent = chooser.substringAfter("val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)")
            .substringBefore("if (!results.tryLaunch(requestId))")
        assertTrue(documentIntent.contains("Intent.CATEGORY_OPENABLE"))
        assertTrue(documentIntent.contains("Intent.EXTRA_ALLOW_MULTIPLE, false"))
        assertTrue(documentIntent.contains("Intent.FLAG_GRANT_READ_URI_PERMISSION"))
        assertTrue(documentIntent.contains("DocumentsContract.EXTRA_INITIAL_URI"))
        assertFalse(documentIntent.contains("FLAG_GRANT_WRITE_URI_PERMISSION"))
        assertFalse(chooser.contains("FLAG_GRANT_PERSISTABLE_URI_PERMISSION"))
        assertFalse(chooser.contains("takePersistableUriPermission"))
        // 任意网页仍不能主动加载猜测到的 content URI；只有选择器回调拿到本次文件。
        assertTrue(browser.contains("allowContentAccess = false"))
        assertTrue(browser.contains("allowFileAccess = false"))
    }

    @Test
    /**
     * 结果回调必须进行来源和生命周期双重校验，防止越权文件访问。
     */
    fun `untrusted picker result and page lifecycle fail closed`() {
        val browser = source("java/com/leapsea/aibrowser/ui/browser/BrowserActivity.kt")
        // 校验与结果消费保持在同一控制器，不能拆分后遗漏本应用 Provider 的拒绝。
        val validation = source("java/com/leapsea/aibrowser/ui/browser/WebUploadCoordinator.kt")

        assertTrue(validation.contains("candidates.singleOrNull()"))
        assertTrue(validation.contains("ContentResolver.SCHEME_CONTENT"))
        assertTrue(validation.contains("provider?.applicationInfo?.uid == activity.applicationInfo.uid"))
        assertTrue(validation.contains("openFileDescriptor(uri, \"r\")"))
        assertTrue(browser.contains("beforeTabClosed = { tabId, _ ->\n                webUploadCoordinator.cancel(tabId)"))
        // SPA 同一实例换地址也要撤销请求，不能只覆盖完整页面加载。
        assertTrue(browser.contains("if (locationChanged) webUploadCoordinator.cancel(tabId)"))
        // 在销毁方法范围检查顺序，不让无关注释或格式变化影响生命周期合同。
        val destruction = browser.substringAfter("override fun onDestroy()").substringBefore("private fun toast")
        // 必须先把 null 结果交给仍存活的网页，再销毁 WebView，避免宿主回调悬空。
        assertTrue(destruction.contains("webUploadCoordinator.cancel()"))
        assertTrue(destruction.indexOf("webUploadCoordinator.cancel()") < destruction.indexOf("tabManager.destroy()"))
    }

    @Test
    /**
     * 清单不得请求文件读写大范围权限；由系统选择器和持久 URI 校验承担边界。
     */
    fun `manifest requests no broad storage permission`() {
        val manifest = source("AndroidManifest.xml")
        assertFalse(manifest.contains("READ_EXTERNAL_STORAGE"))
        assertFalse(manifest.contains("WRITE_EXTERNAL_STORAGE"))
        assertFalse(manifest.contains("READ_MEDIA_"))
        assertFalse(manifest.contains("MANAGE_EXTERNAL_STORAGE"))
    }

    private fun source(relative: String): String = listOf(
        File("app/src/main/$relative"),
        File("src/main/$relative"),
    ).firstOrNull(File::isFile)?.readText() ?: error("Missing $relative")
}
