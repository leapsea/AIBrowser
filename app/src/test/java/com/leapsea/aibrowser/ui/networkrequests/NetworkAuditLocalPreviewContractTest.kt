package com.leapsea.aibrowser.ui.networkrequests

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定网络日志只记录请求侧信息：不接管响应、不缓存正文、不提供预览或重新获取。 */
class NetworkAuditLocalPreviewContractTest {
    @Test
    fun `browser records requests without intercepting responses`() {
        val browser = source("ui/browser/BrowserActivity.kt")
        // shouldInterceptRequest 与 Cookie 来源注册随 WebView 构造拆入 BrowserWebViewFactory。
        val webViewFactory = source("ui/browser/BrowserWebViewFactory.kt")

        assertTrue(webViewFactory.contains("NetworkResourceAuditPolicy.classify"))
        assertTrue(webViewFactory.contains("networkRequestRepository.record"))
        assertTrue(webViewFactory.contains("return super.shouldInterceptRequest(view, request)"))
        // 不再有任何由应用自建的响应接管路径。
        assertFalse(webViewFactory.contains("networkAuditWebResourceClient"))
        assertFalse(file("data/networkrequests/NetworkAuditWebResourceClient.kt").exists())
        assertFalse(file("data/networkrequests/NetworkResponseRefetchClient.kt").exists())
        // Tab 关闭撤销 Cookie 来源；Cookie 只在下载时按需读取。
        assertTrue(browser.contains("networkRequestRepository.releaseTab(tabId)"))
        assertTrue(webViewFactory.contains("networkRequestRepository.setCookieSource(tabId)"))
    }

    @Test
    fun `request tap opens detail without any response preview`() {
        val list = source("ui/networkrequests/NetworkRequestActivity.kt")
        val actions = source("ui/networkrequests/NetworkRequestActions.kt")
        val detail = source("ui/networkrequests/NetworkRequestDetailActivity.kt")
        val listLayout = resource("layout/activity_network_requests.xml")
        val row = resource("layout/item_network_request.xml")

        assertTrue(list.contains("?.let(::openDetail)"))
        assertTrue(list.contains("setOnItemLongClickListener"))
        assertTrue(list.contains("actions::showQuickActions"))
        assertTrue(actions.contains("copyUrl(record.url)"))
        // URL 单行省略，视觉截断不能改变复制时使用的完整记录值。
        assertTrue(row.contains("android:maxLines=\"1\""))
        assertTrue(row.contains("android:singleLine=\"true\""))
        // “记录响应”开关、正文查看页与预览入口都已移除。
        assertFalse(listLayout.contains("network_requests_live_capture"))
        assertFalse(actions.contains("openResponsePreview"))
        assertFalse(file("ui/networkrequests/NetworkResourceViewerActivity.kt").exists())
        assertFalse(detail.contains("responseHeaders"))
        assertFalse(resource("layout/activity_network_request_detail.xml").contains("network_detail_view_response"))
    }

    @Test
    fun `detail page scrolls content above a fixed three button action bar`() {
        val layout = resource("layout/activity_network_request_detail.xml")
        val detail = source("ui/networkrequests/NetworkRequestDetailActivity.kt")
        // 中间区域按权重占满剩余高度并独立滚动，操作栏固定在底部。
        assertTrue(layout.contains("<ScrollView\n            android:layout_width=\"match_parent\"\n            android:layout_height=\"0dp\"\n            android:layout_weight=\"1\">"))
        val bar = layout.substringAfterLast("</ScrollView>")
        // 复制详情、下载、资源操作三个按钮同样式、等宽。
        listOf("network_detail_copy", "network_detail_download", "network_detail_more").forEach { id ->
            val button = bar.substringAfter("@+id/$id").substringBefore("/>")
            assertTrue(id, button.contains("style=\"@style/SettingsSecondaryButton\""))
            assertTrue(id, button.contains("android:layout_width=\"0dp\""))
            assertTrue(id, button.contains("android:layout_weight=\"1\""))
        }
        // 下载独立成按钮后，资源操作菜单不再重复提供下载。
        assertTrue(detail.contains("actions.showQuickActions(it, includeDownload = false)"))
        assertTrue(detail.contains("download.isEnabled = actions.canDownload(record)"))
    }

    @Test
    fun `request rows use time and type badges without capture state labels`() {
        val list = source("ui/networkrequests/NetworkRequestActivity.kt")
        val row = resource("layout/item_network_request.xml")
        val strings = resource("values/strings.xml")

        // 列表一行只投影时间和资源类型。
        assertTrue(list.contains("DateFormat.format(REQUEST_TIME_PATTERN"))
        assertTrue(list.contains("formatTypeBadge(record)"))
        assertFalse(list.contains("record.captureState.labelRes"))
        assertFalse(strings.contains("name=\"network_capture_caching\""))
        assertTrue(row.contains("@+id/network_request_type"))
        assertTrue(row.contains("@drawable/bg_network_request_type_badge"))
        assertTrue(row.contains("android:singleLine=\"true\""))
    }

    @Test
    fun `request menu persists URL and domain rules through the shared ad blocker switch`() {
        val list = source("ui/networkrequests/NetworkRequestActions.kt")
        // 过滤决策在 WebView 请求线程执行，随 shouldInterceptRequest 位于 BrowserWebViewFactory。
        val webViewFactory = source("ui/browser/BrowserWebViewFactory.kt")
        val graph = source("AppGraph.kt")
        val compiler = source("data/adblock/PluginNetworkFilterCompiler.kt")

        // 只有通过 HTTPS 子资源策略的记录才显示 URL/域名拦截。
        assertTrue(list.contains("UserNetworkFilterRulePolicy.urlForSubresource"))
        assertTrue(list.contains("UserNetworkFilterRulePolicy.hostForUrl"))
        assertTrue(list.contains("R.string.network_request_block_url"))
        assertTrue(list.contains("R.string.network_request_block_host"))
        assertTrue(list.contains("userNetworkFilterRuleRepository.add(rule)"))
        assertTrue(list.contains("R.string.network_request_unblock_url"))
        assertTrue(list.contains("pluginEnablementRepository.setEnabled(it, true)"))

        // 浏览器返回时重建原有引擎，设置开关关闭后不传入用户规则。
        assertTrue(graph.contains("SharedPreferencesUserNetworkFilterRuleRepository"))
        assertTrue(graph.contains("subscriptions = adBlockSubscriptionRepository"))
        assertTrue(graph.contains("userRules = userNetworkFilterRuleRepository::activeRules"))
        // 浏览器只消费进程级快照，编译在后台按修订号进行；过滤状态由独立控制器持有。
        val contentFilter = source("ui/browser/BrowserContentFilterController.kt")
        assertTrue(contentFilter.contains("graph.adBlockFilterSetProvider.current()"))
        assertTrue(contentFilter.contains("withContext(Dispatchers.Default)"))
        assertTrue(webViewFactory.contains("contentFilter.filterSet.evaluate("))
        assertTrue(compiler.contains("networkPluginIds.all(enabledPluginIds::contains)"))
        assertTrue(compiler.contains("requestUrlExact"))
        assertTrue(compiler.contains("USER_RULE_PRIORITY"))
        // 成功写入不弹通知条，管理页继续复用同一规则仓储。
        assertFalse(list.contains("undoLastBlock"))
        assertFalse(list.contains("ACTION_RELOAD_TAB"))
        assertTrue(list.contains("NetworkFilterRuleManagementActivity"))
    }

    @Test
    fun `blocked resources remain visible without starting a second request`() {
        // 拦截记录与空响应位于 BrowserWebViewFactory 的 shouldInterceptRequest。
        val browser = source("ui/browser/BrowserWebViewFactory.kt")
        val model = source("domain/networkrequests/NetworkRequestModels.kt")

        assertTrue(browser.contains("blockedBy = (decision as? NetworkFilterDecision.Block)"))
        assertTrue(browser.contains("if (decision is NetworkFilterDecision.Block) return contentFilter.blockedSubresourceResponse()"))
        assertTrue(model.contains("val blockedBy: NetworkRequestBlock?"))
    }

    @Test
    fun `media download is explicit and reuses captured request headers`() {
        val list = source("ui/networkrequests/NetworkRequestActions.kt")

        assertTrue(list.contains("R.string.network_request_download to { downloadResource(record) }"))
        assertTrue(list.contains("requestHeadersForDownload(tabId, record.id)"))
        // 经下载器的统一入口交接，令牌生成与 URL 校验在 PendingDownloadUrlCoordinator.launch 内完成。
        assertTrue(list.contains("PendingDownloadUrlCoordinator.launch"))
        assertFalse(list.contains("shouldInterceptRequest") && list.contains("startActivity(Intent(this, DownloadManagementActivity"))
    }

    // 源码与资源使用独立根目录，断言不能因同名相对路径意外读取错误文件。
    private fun source(relativePath: String): String =
        listOf(
            File("src/main/java/com/leapsea/aibrowser/$relativePath"),
            File("app/src/main/java/com/leapsea/aibrowser/$relativePath"),
        ).firstOrNull(File::isFile)?.readText() ?: error("Missing $relativePath")

    private fun resource(relativePath: String): String =
        listOf(File("src/main/res/$relativePath"), File("app/src/main/res/$relativePath"))
            .firstOrNull(File::isFile)?.readText() ?: error("Missing $relativePath")

    // 用于断言已删除的文件不再存在：按模块根与仓库根两种工作目录解析同一路径。
    private fun file(relativePath: String): File {
        val module = File("src/main/java/com/leapsea/aibrowser/$relativePath")
        return if (File("src/main/java").isDirectory) module else File("app/src/main/java/com/leapsea/aibrowser/$relativePath")
    }
}
