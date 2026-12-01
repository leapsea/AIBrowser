package com.leapsea.aibrowser.domain.webmedia

import com.leapsea.aibrowser.domain.navigation.ActivityResultRequestGate

/**
 * 记录网页确认和系统权限的先后关系；平台适配器另行保存 PermissionRequest。
 * 新请求可以替换网页确认，但绝不能继承旧请求的确认或占用旧系统回调。
 */
class WebMediaPermissionSession(private val runtimeResults: ActivityResultRequestGate) {
    private var currentId: Long? = null
    private var siteConfirmed = false
    private var awaitingRuntime = false

    // 新网页请求从未确认开始，不能继承上一请求的任何授权阶段。
    fun begin(): Long = runtimeResults.newRequestId().also {
        currentId = it
        siteConfirmed = false
        awaitingRuntime = false
    }

    /** 对话框也必须固定请求 ID，迟到按钮不能确认已经替换的新请求。 */
    fun confirmSite(requestId: Long): Boolean {
        if (currentId != requestId) return false
        siteConfirmed = true
        return true
    }

    fun beginRuntime(requestId: Long): Boolean {
        // 系统权限申请只能发生在同一请求的网站确认之后。
        if (!canGrant(requestId) || !runtimeResults.tryLaunch(requestId)) return false
        awaitingRuntime = true
        return true
    }

    /** 先消耗系统原槽位，再判断网页请求是否仍在等待这一结果。 */
    fun completeRuntime(): Long? {
        val completed = runtimeResults.consumeResult() ?: return null
        if (completed != currentId || !siteConfirmed || !awaitingRuntime) return null
        // 结果只可交付一次，重复系统回调不会让状态倒退回等待。
        awaitingRuntime = false
        return completed
    }

    fun runtimeLaunchFailed(requestId: Long) = runtimeResults.launchFailed(requestId)

    fun canGrant(requestId: Long): Boolean = currentId == requestId && siteConfirmed

    /** 释放网页身份时不清除系统槽位，旧回调返回后只能得到无效结果。 */
    fun finish(requestId: Long) {
        if (currentId != requestId) return
        currentId = null
        siteConfirmed = false
        awaitingRuntime = false
    }
}
