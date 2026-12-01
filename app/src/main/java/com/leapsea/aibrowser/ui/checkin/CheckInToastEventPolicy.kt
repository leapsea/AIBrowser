package com.leapsea.aibrowser.ui.checkin

import com.leapsea.aibrowser.domain.checkin.SiteCheckInState

/** 仅在当前 Activity 可见期内去重签到反馈；不持久化，不能把旧任务状态补播为新提示。 */
class CheckInToastEventPolicy {
    private var initialized = false
    private var lastStateKey: String? = null
    private var lastBusyKey: String? = null

    fun shouldShowState(state: SiteCheckInState): Boolean {
        // 有 requestId 的活动请求以阶段和终态精确区分，避免同一阶段重复回调。
        val key = state.requestId?.let { "$it:${state.phase}:${state.result}" }
            // 即时失败没有执行所有权，时间和来源共同避免把不同用户动作折叠为一次。
            ?: "${state.updatedAtEpochMs}:${state.sourceTabId}:${state.phase}:${state.result}"
        if (!initialized) {
            // Coordinator 注册会同步回放快照；这一步只记录基线而不向用户补播历史。
            initialized = true
            lastStateKey = key
            return false
        }
        if (key == lastStateKey) return false
        lastStateKey = key
        // 空闲 OFF 无终态不是用户反馈事件；其他阶段和终态才通知。
        return state.active || state.result != null
    }

    fun shouldShowBusy(sourceRequestId: String?, currentTabId: String): Boolean {
        // 观察方 Tab 也是键的一部分，用户切到另一 NodeLoc Tab 时可获得一次新的占用解释。
        val key = "$sourceRequestId:$currentTabId"
        if (key == lastBusyKey) return false
        lastBusyKey = key
        return true
    }

    /** 首次页面渲染只记录既有占用，避免监听器尚未注册前把历史任务误提示为新事件。 */
    fun primeBusy(sourceRequestId: String?, currentTabId: String) {
        lastBusyKey = "$sourceRequestId:$currentTabId"
    }

    fun clearBusy() {
        // 任务结束后释放去重键，下一次不同签到可在同一 NodeLoc Tab 正常提示。
        lastBusyKey = null
    }
}
