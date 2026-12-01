package com.leapsea.aibrowser.domain.navigation

/**
 * 一个 Activity Result 启动器对应一个槽位，只保存请求身份，不保留平台回调或页面。
 * 宿主 ViewModel 保留槽位以跨越配置重建；新进程从空槽位开始，旧结果自然失效。
 * 所有入口由 UI 线程串行调用，不能将取消网页请求误当成系统结果已经交付。
 */
class ActivityResultRequestGate {
    private var sequence = 0L
    private var launchedRequestId: Long? = null

    fun newRequestId(): Long = Math.incrementExact(sequence).also { sequence = it }

    /** 前一系统页面未返回时不复用启动器，避免无法辨认结果属于哪一次 launch。 */
    fun tryLaunch(requestId: Long): Boolean {
        if (launchedRequestId != null) return false
        launchedRequestId = requestId
        return true
    }

    /** 结果即使对应已取消的网页请求，也必须消耗原槽位一次。 */
    fun consumeResult(): Long? = launchedRequestId.also { launchedRequestId = null }

    /** 只有 launch 同步失败才可提前释放；网页取消必须等系统回调清理槽位。 */
    fun launchFailed(requestId: Long) {
        if (launchedRequestId == requestId) launchedRequestId = null
    }
}
