package com.leapsea.aibrowser.automation.checkin

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import com.leapsea.aibrowser.data.tabs.AndroidWebViewProfileManager
import com.leapsea.aibrowser.domain.checkin.SiteCheckInConfig
import com.leapsea.aibrowser.domain.checkin.SiteCheckInExecutor
import com.leapsea.aibrowser.domain.checkin.OneShotAttemptGate
import com.leapsea.aibrowser.domain.checkin.SiteCheckInPhase
import com.leapsea.aibrowser.domain.checkin.SiteCheckInRequest
import com.leapsea.aibrowser.domain.checkin.SiteCheckInResult
import org.json.JSONArray
import org.json.JSONObject

/**
 * 通过不加入 Tab 的临时 WebView 执行一次 DOM 签到。WebView 创建后第一个操作是绑定
 * 目标 group Profile；全程不读写 CookieManager，不复制也不跨 group 回退。
 * 临时 WebView 不加入 TabSessionManager，因此不改变用户当前 URL 和历史栈。
 * Profile 绑定必须早于 settings/client/loadUrl，防止请求落入默认数据分区。
 * 导航只允许 HTTPS allowedHosts，不调用外部 App 或其他 scheme。
 * 登录跳转直接结束为 LOGIN_REQUIRED，不尝试从其他 group 借用身份。
 * 执行脚本先判断已签到；已满足时绝不调用 click。
 * OneShotAttemptGate 在 evaluateJavascript 之前消费，回调丢失也不会补点。
 * 结果脚本只读 class 和文案，不含 click、submit 或导航。
 * 一次总超时包含加载、准备和验证，超时后不留任何 Handler。
 * 所有回调重新核对 requestId，取消后的 Chromium 迟到结果会被丢弃。
 * 销毁顺序是清 Handler、停止加载、解除 client、destroy，确保终态后无隐式行为。
 */
class WebViewSiteCheckInExecutor(
    context: Context,
    private val profileManager: AndroidWebViewProfileManager,
) : SiteCheckInExecutor {
    private val appContext = context.applicationContext
    // WebView 只能在主线程创建和销毁；网络守卫可从其他回调线程请求取消。
    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null
    // Coordinator 已限制全局单请求，Executor 再次拒绝并发宿主以防止误用。

    private data class Session(
        // Session 聚合 requestId 与 WebView，异步回调必须先通过 current() 重新取得它。
        val request: SiteCheckInRequest,
        val config: SiteCheckInConfig,
        val callback: SiteCheckInExecutor.Callback,
        val webView: WebView,
        var pageProbeScheduled: Boolean = false,
        val clickAttemptGate: OneShotAttemptGate = OneShotAttemptGate(),
    )

    override fun execute(
        request: SiteCheckInRequest,
        config: SiteCheckInConfig,
        callback: SiteCheckInExecutor.Callback,
    ) = onMain {
        if (session != null) {
            // 不排队第二个 WebView；排队会引入未经用户再确认的延迟执行。
            callback.onFinished(request.requestId, SiteCheckInResult.HOST_UNAVAILABLE)
            return@onMain
        }
        val webView = runCatching { WebView(appContext) }.getOrElse {
            // 宿主创建失败是终态，不回退到当前 Tab，防止改变用户页面。
            callback.onFinished(request.requestId, SiteCheckInResult.HOST_UNAVAILABLE)
            return@onMain
        }
        // bind 必须早于 settings、client 和 loadUrl，避免 WebView 落入默认 Profile。
        runCatching { profileManager.bind(webView, request.targetGroupId) }.onFailure {
            // bind 失败的 WebView 从未 loadUrl，但仍需显式销毁其 native 资源。
            webView.destroy()
            callback.onFinished(request.requestId, SiteCheckInResult.HOST_UNAVAILABLE)
            return@onMain
        }
        configure(webView)
        // session 在设置 client 前公布，以允许极快的同步导航回调核对 requestId。
        val created = Session(request, config, callback, webView)
        session = created
        webView.webViewClient = clientFor(request.requestId)
        handler.postDelayed(
            // 超时是整个单次尝试的上界，不是失败后的下一次调度。
            // 正常终态清队列后，该回调因 requestId 检查也不能复活任务。
            { finishIfCurrent(request.requestId, SiteCheckInResult.HOST_UNAVAILABLE) },
            config.executionTimeoutMs,
        )
        callback.onPhaseChanged(request.requestId, SiteCheckInPhase.PREPARING)
        webView.loadUrl(config.entryUrl)
    }

    override fun cancel(requestId: String) = onMain {
        // requestId 不匹配时什么也不做，防止旧取消信号销毁新 WebView。
        val active = session?.takeIf { it.request.requestId == requestId } ?: return@onMain
        dispose(active)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun configure(webView: WebView) {
        // 仅开启 DOM 执行所需能力；禁止文件、content 和混合内容扩大页面权限。
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            setSupportMultipleWindows(false)
            javaScriptCanOpenWindowsAutomatically = false
        }
    }

    private fun clientFor(requestId: String) = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
            val active = current(requestId) ?: return true
            val uri = request.url
            // 临时宿主不处理外部 scheme，也不触发用户 App 跳转确认流程。
            // 重定向与首个入口使用同一 allowlist，防止登录态页面把宿主带到第三方域名。
            return uri.scheme != "https" || uri.host?.lowercase() !in active.config.allowedHosts
        }

        override fun onPageStarted(view: WebView, url: String, favicon: Bitmap?) {
            val active = current(requestId) ?: return
            val uri = Uri.parse(url)
            // 二次守卫覆盖未调用 shouldOverrideUrlLoading 的服务端或历史重定向。
            if (uri.scheme != "https" || uri.host?.lowercase() !in active.config.allowedHosts) {
                finishIfCurrent(requestId, SiteCheckInResult.HOST_UNAVAILABLE)
            }
        }

        override fun onPageFinished(view: WebView, url: String) {
            val active = current(requestId) ?: return
            val uri = Uri.parse(url)
            if (uri.host?.lowercase() !in active.config.allowedHosts) {
                finishIfCurrent(requestId, SiteCheckInResult.HOST_UNAVAILABLE)
                return
            }
            if (uri.path?.startsWith("/login") == true) {
                // 登录页说明选定 Profile 没有可用会话；禁止尝试其他 group Cookie。
                // 只按路径判定而不读取表单内容，避免账户页面文本进入应用状态。
                finishIfCurrent(requestId, SiteCheckInResult.LOGIN_REQUIRED)
                return
            }
            // WebView 可因子资源或 history 多次通知完成；单次门禁防止重复进入点击。
            if (active.pageProbeScheduled) return
            active.pageProbeScheduled = true
            handler.postDelayed({ probeAndMaybeClick(requestId) }, active.config.pageReadyDelayMs)
        }

        override fun onReceivedError(
            view: WebView,
            request: WebResourceRequest,
            error: WebResourceError,
        ) {
            // 子资源失败不代表主页不可用，只终止 main-frame 错误。
            if (request.isForMainFrame) finishIfCurrent(requestId, SiteCheckInResult.HOST_UNAVAILABLE)
        }
    }

    private fun probeAndMaybeClick(requestId: String) {
        val active = current(requestId) ?: return
        if (!active.clickAttemptGate.tryConsume()) return
        // 在 evaluateJavascript 前先消费尝试；回调丢失时也不会第二次点击。
        active.callback.onPhaseChanged(requestId, SiteCheckInPhase.EXECUTING)
        active.webView.evaluateJavascript(buildClickScript(active.config)) { raw ->
            // 回调首先重新查找 session，取消或新请求后的旧 JS 结果会被丢弃。
            val current = current(requestId) ?: return@evaluateJavascript
            val status = decodeObject(raw)?.optString("status").orEmpty()
            when (status) {
                "already" -> finishIfCurrent(requestId, SiteCheckInResult.ALREADY_CHECKED_IN)
                // 未找到或禁用按钮均结束当次尝试，不会等待 DOM 变化后重新查找。
                "missing" -> finishIfCurrent(requestId, SiteCheckInResult.BUTTON_NOT_FOUND)
                "clicked" -> {
                    // 只有明确 clicked 才进入结果稳定等待；脚本错误不伪装成点击成功。
                    current.callback.onPhaseChanged(requestId, SiteCheckInPhase.VERIFYING)
                    handler.postDelayed(
                        { verifyResult(requestId) },
                        current.config.resultSettleDelayMs,
                    )
                }
                else -> finishIfCurrent(requestId, SiteCheckInResult.SCRIPT_ERROR)
            }
        }
    }

    private fun verifyResult(requestId: String) {
        val active = current(requestId) ?: return
        // 验证只运行一次；未确认时直接终态，不因页面延迟重新执行 click。
        active.webView.evaluateJavascript(buildVerificationScript(active.config)) { raw ->
            // 验证返回无法解析时保守地报无法确认，不将未知冒充成功。
            val result = decodeObject(raw)
            val confirmed = result?.optBoolean("confirmed", false) == true
            finishIfCurrent(
                requestId,
                if (confirmed) SiteCheckInResult.SUCCESS else SiteCheckInResult.CONFIRMATION_UNAVAILABLE,
            )
        }
    }

    private fun buildClickScript(config: SiteCheckInConfig): String {
        // selector、class 和正则均由 JSON 编码注入，禁止资产配置破坏 JS 边界。
        val selector = JSONObject.quote(config.buttonSelector)
        val checkedClass = JSONObject.quote(config.checkedInClass)
        val patterns = JSONArray(config.successTextRegexes).toString()
        return """
            (function() {
              try {
                const button = document.querySelector($selector);
                if (!button) return JSON.stringify({ status: 'missing' });
                const label = [button.title || '', button.getAttribute('aria-label') || '', button.innerText || ''].join(' ');
                const patterns = $patterns.map(value => new RegExp(value, 'i'));
                const already = button.classList.contains($checkedClass) || patterns.some(pattern => pattern.test(label));
                // 已签到必须在 click 之前判定，这是“已完成不产生公开动作”的核心约束。
                if (already) return JSON.stringify({ status: 'already' });
                if (button.disabled || button.getAttribute('aria-disabled') === 'true') {
                  return JSON.stringify({ status: 'missing' });
                }
                button.click();
                // 该语句是整个执行器唯一的公开动作；验证脚本不含任何 click。
                return JSON.stringify({ status: 'clicked' });
              } catch (error) {
                return JSON.stringify({ status: 'script-error' });
              }
            })();
        """.trimIndent()
    }

    /** 验证脚本严格只读；即使页面未及时更新，也只结束为无法确认，不会补点。 */
    private fun buildVerificationScript(config: SiteCheckInConfig): String {
        val selector = JSONObject.quote(config.buttonSelector)
        val checkedClass = JSONObject.quote(config.checkedInClass)
        val patterns = JSONArray(config.successTextRegexes).toString()
        return """
            (function() {
              try {
                const button = document.querySelector($selector);
                if (!button) return JSON.stringify({ confirmed: false });
                const label = [button.title || '', button.getAttribute('aria-label') || '', button.innerText || ''].join(' ');
                const patterns = $patterns.map(value => new RegExp(value, 'i'));
                return JSON.stringify({
                  confirmed: button.classList.contains($checkedClass) || patterns.some(pattern => pattern.test(label))
                });
              } catch (error) {
                return JSON.stringify({ confirmed: false });
              }
            })();
        """.trimIndent()
    }

    private fun finishIfCurrent(requestId: String, result: SiteCheckInResult) {
        val active = current(requestId) ?: return
        val callback = active.callback
        // 先销毁 session，再通知 Coordinator；Coordinator 回调 cancel 时将幂等无效。
        dispose(active)
        callback.onFinished(requestId, result)
    }

    private fun current(requestId: String): Session? =
        session?.takeIf { it.request.requestId == requestId }

    private fun dispose(active: Session) {
        if (session !== active) return
        session = null
        // 清除所有本请求延迟回调，是“终态后无兜底行为”的生命周期保证。
        handler.removeCallbacksAndMessages(null)
        active.webView.stopLoading()
        active.webView.webViewClient = WebViewClient()
        active.webView.destroy()
    }

    private fun decodeObject(raw: String?): JSONObject? = runCatching {
        // evaluateJavascript 返回 JSON 字符串的二次编码，先解码外层再解析对象。
        val decoded = if (raw == null || raw == "null") "" else JSONArray("[$raw]").getString(0)
        JSONObject(decoded)
    }.getOrNull()

    private fun onMain(action: () -> Unit) {
        // post 不携带重试语义，只是 Android WebView 线程约束的调度。
        if (Looper.myLooper() == Looper.getMainLooper()) action() else handler.post(action)
    }
}
