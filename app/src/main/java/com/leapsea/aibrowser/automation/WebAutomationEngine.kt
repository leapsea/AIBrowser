package com.leapsea.aibrowser.automation

import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.automation.AutomationRepository
import com.leapsea.aibrowser.domain.automation.AutomationRule
import com.leapsea.aibrowser.domain.automation.AutomationSession
import com.leapsea.aibrowser.domain.automation.RuleStep
import org.json.JSONArray
import org.json.JSONObject

/** 把可信的 RuleStep 映射为固定的 WebView 脚本，绝不执行订阅提供的 JS。 */
class WebAutomationEngine(
    private val tabId: String,
    private val repository: AutomationRepository,
    private val coordinator: AutomationSessionCoordinator,
) : AutomationSessionCoordinator.Listener {
    private val handler = Handler(Looper.getMainLooper())
    private var webView: WebView? = null
    private var rule: AutomationRule? = null
    private var executing = false
    private var awaitingNavigation = false
    private var pageLoading = false

    fun attach(webView: WebView): Boolean {
        this.webView = webView
        coordinator.addListener(this)
        val activeSession = coordinator.attachBrowser(tabId)?.takeIf { it.active }
        activeSession?.let { resume(it) }
        return activeSession != null
    }

    fun detach() {
        handler.removeCallbacksAndMessages(null)
        executing = false
        awaitingNavigation = false
        pageLoading = false
        coordinator.removeListener(this)
        coordinator.detachBrowser(tabId)
        webView = null
    }

    fun start(rule: AutomationRule, currentUrl: String) {
        this.rule = rule
        coordinator.start(tabId, rule.id, currentUrl)
        executeNext()
    }

    fun onPageFinished(url: String) {
        pageLoading = false
        val session = coordinator.currentSession(tabId)?.takeIf { it.active } ?: return
        if (awaitingNavigation) {
            awaitingNavigation = false
            executing = false
            coordinator.checkpoint(tabId, session.nextStepIndex + 1, url, "NAVIGATION_COMPLETED")
        } else if (!executing) {
            coordinator.resumeInBrowser(tabId, url)
        }
        executeNext()
    }

    fun onPageStarted() {
        pageLoading = true
    }

    override fun onSessionsChanged(sessions: List<AutomationSession>) {
        val session = sessions.firstOrNull { it.tabId == tabId }
        if (session?.active != true) {
            handler.removeCallbacksAndMessages(null)
            executing = false
            awaitingNavigation = false
            return
        }
        if (rule?.id != session.ruleId) rule = repository.findRule(session.ruleId)
    }

    private fun resume(session: AutomationSession) {
        rule = repository.findRule(session.ruleId)
        val view = webView ?: return
        val targetUrl = session.currentUrl
        if (targetUrl.isNotBlank() && view.url != targetUrl) {
            view.loadUrl(targetUrl)
        } else {
            coordinator.resumeInBrowser(tabId, view.url ?: targetUrl)
            executeNext()
        }
    }

    private fun executeNext() {
        if (executing || awaitingNavigation || pageLoading) return
        val view = webView ?: return
        val session = coordinator.currentSession(tabId)?.takeIf { it.active } ?: return
        val activeRule = rule ?: repository.findRule(session.ruleId)?.also { rule = it }
        if (activeRule == null) {
            coordinator.fail(tabId, "ACTIVE_RULE_NOT_FOUND")
            return
        }
        if (session.nextStepIndex >= activeRule.steps.size) {
            coordinator.complete(tabId)
            return
        }
        executing = true
        when (val step = activeRule.steps[session.nextStepIndex]) {
            is RuleStep.Wait -> handler.postDelayed(
                { completeStep("WAIT_COMPLETED") },
                step.millis,
            )
            is RuleStep.Click -> evaluate(
                fixedScript(
                    """
                    const element = document.querySelector(SELECTOR);
                    if (!element) return 'missing';
                    element.click();
                    return 'ok';
                    """,
                    selector = step.selector,
                ),
                "CLICK_COMPLETED",
            )
            is RuleStep.Input -> evaluate(
                fixedScript(
                    """
                    const element = document.querySelector(SELECTOR);
                    if (!element) return 'missing';
                    element.focus();
                    element.value = VALUE;
                    element.dispatchEvent(new Event('input', { bubbles: true }));
                    element.dispatchEvent(new Event('change', { bubbles: true }));
                    return 'ok';
                    """,
                    selector = step.selector,
                    value = step.value,
                ),
                "INPUT_COMPLETED",
            )
            is RuleStep.Navigate -> {
                awaitingNavigation = true
                view.loadUrl(step.url)
            }
            is RuleStep.ExtractText -> evaluate(
                fixedScript(
                    """
                    const element = document.querySelector(SELECTOR);
                    if (!element) return 'missing';
                    return element.textContent || '';
                    """,
                    selector = step.selector,
                ),
                "TEXT_EXTRACTED:${step.key}",
                acceptAnyResult = true,
            )
        }
    }

    private fun evaluate(script: String, message: String, acceptAnyResult: Boolean = false) {
        val view = webView ?: return
        view.evaluateJavascript(script) { rawResult ->
            val result = decodeJavascriptResult(rawResult)
            if (!acceptAnyResult && result != "ok") {
                executing = false
                coordinator.fail(tabId, if (result == "missing") "PAGE_ELEMENT_MISSING" else "PAGE_ACTION_FAILED")
            } else if (acceptAnyResult && result == "missing") {
                executing = false
                coordinator.fail(tabId, "PAGE_ELEMENT_MISSING")
            } else {
                completeStep(message)
            }
        }
    }

    private fun completeStep(message: String) {
        val view = webView ?: return
        val session = coordinator.currentSession(tabId)?.takeIf { it.active } ?: return
        executing = false
        coordinator.checkpoint(tabId, session.nextStepIndex + 1, view.url ?: session.currentUrl, message)
        // 给点击/输入事件留出短暂窗口触发导航，再执行下一个 DOM 动作。
        handler.postDelayed({ executeNext() }, 150)
    }

    private fun fixedScript(template: String, selector: String, value: String? = null): String {
        val body = template
            .replace("SELECTOR", JSONObject.quote(selector))
            .replace("VALUE", JSONObject.quote(value ?: ""))
        return "(function() { try { $body } catch (error) { return 'error'; } })();"
    }

    private fun decodeJavascriptResult(raw: String?): String = try {
        if (raw == null || raw == "null") "" else JSONArray("[$raw]").getString(0)
    } catch (error: Exception) {
        AppLogger.error("Unable to decode WebView action result", error)
        "error"
    }
}
