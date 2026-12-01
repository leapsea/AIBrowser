package com.leapsea.aibrowser.automation.checkin

/**
 * 把用户可见 group 映射为实际 WebView Profile 的互斥身份。
 * 支持 MULTI_PROFILE 时每个 group 有独立 Profile，因此保留 groupId。
 * 不支持时 bind 是 no-op，所有 WebView 共享系统 Cookie/Profile，必须归一为同一键。
 * 支持能力在进程组合根创建策略时冻结，避免任务执行中途改变边界身份。
 */
class GroupProfileBoundaryKeyPolicy(
    private val multiProfileSupported: Boolean,
) {
    fun resolve(groupId: String): String = if (multiProfileSupported) {
        groupId
    } else {
        // 稳定共享键只用于进程内协调，不替代请求、UI 或 Executor 的真实 groupId。
        SHARED_SYSTEM_PROFILE_KEY
    }

    companion object {
        const val SHARED_SYSTEM_PROFILE_KEY = "webview-profile:shared-system"
    }
}
