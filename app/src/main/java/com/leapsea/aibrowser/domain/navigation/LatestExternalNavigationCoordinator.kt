package com.leapsea.aibrowser.domain.navigation

/**
 * 同一时间只保留一个待确认的外跳请求。
 *
 * 用户回应对话框之前，浏览器可能收到多次渲染器回调。最新请求替换所有更早的请求，即使它解析到不同的处理应用；令牌防止被替换的旧对话框回调打开过期目标。
 */
data class ExternalNavigationRequest(
    val sourceTabId: String,
    val scheme: String,
    val destination: String,
    val handlerKey: String,
    val handlerLabel: String,
)

data class ExternalNavigationPrompt(
    val token: Long,
    val request: ExternalNavigationRequest,
)

class LatestExternalNavigationCoordinator {
    private var nextToken = 0L
    private var pending: ExternalNavigationPrompt? = null

    fun submit(request: ExternalNavigationRequest): ExternalNavigationPrompt {
        val prompt = ExternalNavigationPrompt(token = ++nextToken, request = request)
        pending = prompt
        return prompt
    }

    fun current(): ExternalNavigationPrompt? = pending

    /** 只有当它仍是最新的待确认请求时才返回该请求。 */
    fun confirm(token: Long): ExternalNavigationRequest? {
        val prompt = pending?.takeIf { it.token == token } ?: return null
        pending = null
        return prompt.request
    }

    fun cancel(token: Long): Boolean {
        if (pending?.token != token) return false
        pending = null
        return true
    }

    fun cancelForTab(tabId: String): Boolean {
        if (pending?.request?.sourceTabId != tabId) return false
        pending = null
        return true
    }

    fun clear() {
        pending = null
    }
}
