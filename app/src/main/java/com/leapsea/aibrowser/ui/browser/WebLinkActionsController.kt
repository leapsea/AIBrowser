package com.leapsea.aibrowser.ui.browser

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.webkit.CookieManager
import android.widget.Toast
import androidx.activity.ComponentActivity
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.download.DownloadFileNamePolicy
import com.leapsea.aibrowser.domain.download.DownloadUrlPolicy
import com.leapsea.aibrowser.domain.download.tasks.DownloadRequestHeaderPolicy
import com.leapsea.aibrowser.ui.downloads.DownloadManagementActivity
import com.leapsea.aibrowser.ui.tabs.TabSessionManager

/**
 * 网页链接长按菜单与下载交接的唯一所有者：链接操作菜单（新标签打开、下载、复制）、
 * WebView 下载到应用内下载页的一次性令牌交接，以及网络日志与下载任务的请求头快照。
 *
 * 从 BrowserActivity 拆出后，Activity 只在 WebView 的长按、下载监听、主框架直链下载与请求拦截处调用本类；
 * 请求头快照所需的每 Tab 实际 UA 与顶层页面 URL 仍由 Activity 维护，这里通过 [userAgentFor] 与 [topFrameUrlFor] 读取。
 * [observedRequestHeaders] 与 [downloadHeadersFor] 是纯函数式拼装，可在 WebView 请求线程调用；其余方法只在主线程调用。
 *
 * @param sessionManager 返回已装配的 TabSessionManager；数据恢复等待页返回 null。
 * @param userAgentFor 按 tabId 读取该 Tab 当前实际使用的 User-Agent 快照。
 * @param topFrameUrlFor 按 tabId 读取该 Tab 的顶层页面 URL，作为下载 Referer 的唯一来源。
 */
internal class WebLinkActionsController(
    private val activity: ComponentActivity,
    private val graph: AppGraph,
    private val sessionManager: () -> TabSessionManager?,
    private val userAgentFor: (String) -> String?,
    private val topFrameUrlFor: (String) -> String?,
) {
    // 调用方均在 TabSessionManager 装配后进入；未装配时 requireNotNull 与原 lateinit 访问同样立即失败。
    private val tabManager: TabSessionManager get() = requireNotNull(sessionManager())

    /**
     * 下载页只消费安全 URL 和可编辑文件名建议；网页会话数据不进入一次性令牌。
     */
    fun onWebViewDownload(
        url: String?,
        contentDisposition: String? = null,
        mimeType: String? = null,
        requestHeaders: Map<String, String> = emptyMap(),
    ) {
        val safeUri = runCatching {
            DownloadUrlPolicy.requireFor(
                com.leapsea.aibrowser.domain.download.DownloadUse.IN_APP,
                requireNotNull(url),
            )
        }.getOrElse {
            toast(getString(R.string.download_invalid_link))
            return
        }
        val safeUrl = safeUri.toString()
        // 服务端附件名高于 CDN UUID 路径；查询参数与原始路径由领域策略继续兜底。
        val displayName = DownloadFileNamePolicy.suggest(contentDisposition, safeUri, mimeType)
        val token = com.leapsea.aibrowser.ui.downloads.PendingDownloadUrlCoordinator
            .put(safeUrl, displayName, requestHeaders)
        activity.startActivity(Intent(activity, DownloadManagementActivity::class.java)
            .putExtra(DownloadManagementActivity.EXTRA_PENDING_URL_TOKEN, token))
    }

    /**
     * Cookie 只查询目标 URL 可见的值；Header 快照不保存在 Tab，也不会被下一个任务复用。
     * WebView 提供的头不符合下载协议边界时，退回 UA/Referer/Cookie 最小集合。
     * CookieManager 必须来自源 WebView 所属 Profile，不能读取当前选中 Tab 的其他分组会话。
     * User-Agent 使用任务触发时的实际模式快照，后续切换桌面模式不会修改已创建任务。
     * Referer 只来自该 Tab 的顶层页面，网络日志行或重定向参数不会成为隐式来源页。
     * DownloadRequestHeaderPolicy 负责数量、大小、控制字符和协议保留头的统一限制。
     * 通用 Header 校验失败时不保留其中任意一项，避免半合法授权集合产生不可解释请求。
     * 最小回退仍执行同一策略校验，Cookie 与 Referer 不能绕过长度或换行约束。
     * 返回值随后复制进一次性草稿和任务行，不写入全局下载设置。
     */
    /** 网络日志的请求头快照：页面实际请求头补齐 UA 与 Referer，不读取 Cookie。 */
    fun observedRequestHeaders(
        userAgent: String,
        sourcePageUrl: String?,
        requestHeaders: Map<String, String>,
    ): Map<String, String> = requestHeaders.toMutableMap().apply {
        if (keys.none { it.equals("User-Agent", ignoreCase = true) } && userAgent.isNotBlank()) {
            put("User-Agent", userAgent)
        }
        if (keys.none { it.equals("Referer", ignoreCase = true) } && !sourcePageUrl.isNullOrBlank()) {
            put("Referer", sourcePageUrl)
        }
    }

    fun downloadHeadersFor(
        url: String,
        cookieManager: CookieManager,
        userAgent: String,
        sourcePageUrl: String?,
        requestHeaders: Map<String, String> = emptyMap(),
    ): Map<String, String> {
        val cookie = runCatching { cookieManager.getCookie(url) }.getOrNull()
        val supplied = requestHeaders.toMutableMap().apply {
            if (keys.none { it.equals("User-Agent", ignoreCase = true) } && userAgent.isNotBlank()) {
                put("User-Agent", userAgent)
            }
            if (keys.none { it.equals("Referer", ignoreCase = true) } && !sourcePageUrl.isNullOrBlank()) {
                put("Referer", sourcePageUrl)
            }
        }
        return runCatching { DownloadRequestHeaderPolicy.normalize(cookie, supplied) }.getOrElse {
            DownloadRequestHeaderPolicy.normalize(
                cookie,
                buildMap {
                    if (userAgent.isNotBlank()) put("User-Agent", userAgent)
                    if (!sourcePageUrl.isNullOrBlank()) put("Referer", sourcePageUrl)
                },
            )
        }
    }

    /**
     * 链接操作只暴露产品指定的入口，避免将 WebView 内部菜单或外部应用混入。
     */
    fun showWebLinkActions(sourceTabId: String, safeUrl: String) {
        AlertDialog.Builder(activity)
            .setItems(
                arrayOf(
                    getString(R.string.web_link_open_new_tab),
                    getString(R.string.web_link_download),
                    getString(R.string.web_link_copy),
                )
            ) { _, selected ->
                when (selected) {
                    0 -> openWebLinkInSourceGroup(sourceTabId, safeUrl)
                    1 -> {
                        val sourceWebView = tabManager.findTab(sourceTabId)?.webViewOrNull
                        val headers = sourceWebView?.let { webView ->
                            downloadHeadersFor(
                                url = safeUrl,
                                cookieManager = graph.webViewProfileManager.cookieManager(webView),
                                userAgent = userAgentFor(sourceTabId).orEmpty(),
                                sourcePageUrl = topFrameUrlFor(sourceTabId),
                            )
                        }.orEmpty()
                        onWebViewDownload(safeUrl, requestHeaders = headers)
                    }
                    2 -> copyWebLink(safeUrl)
                }
            }
            .show()
    }

    /**
     * 使用长按发生时的源 Tab 分组，不依赖弹框确认时可能已变化的全局选中状态。
     */
    private fun openWebLinkInSourceGroup(sourceTabId: String, safeUrl: String) {
        val sourceGroupId = tabManager.findTab(sourceTabId)?.groupId ?: return
        runCatching { tabManager.createTabInGroup(sourceGroupId, safeUrl) }
            .onFailure { toast(getString(R.string.tab_limit_reached, MAX_TABS)) }
    }

    /**
     * 剪贴板只写入已通过 HTTP(S) 策略校验的链接，并明确提示跨应用读取风险。
     */
    private fun copyWebLink(safeUrl: String) {
        val clipboard = activity.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(
            ClipData.newPlainText(getString(R.string.download_clipboard_label), safeUrl)
        )
        toast(getString(R.string.download_link_copied_privacy))
    }

    /** 链接与下载反馈统一使用短 Toast，与浏览页其他入口保持一致。 */
    private fun toast(message: String) {
        Toast.makeText(activity, message, Toast.LENGTH_SHORT).show()
    }

    /** 文案统一按宿主 Activity 的语言配置解析，保证与浏览页其他文本一致。 */
    private fun getString(resId: Int, vararg formatArgs: Any): String = activity.getString(resId, *formatArgs)

    private companion object {
        // 与 TabSessionManager 同源，提示文案中的数字不会与实际上限不一致。
        const val MAX_TABS = TabSessionManager.DEFAULT_MAX_TABS
    }
}
