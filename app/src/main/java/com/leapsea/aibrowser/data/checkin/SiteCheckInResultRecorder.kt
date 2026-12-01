package com.leapsea.aibrowser.data.checkin

import com.leapsea.aibrowser.automation.checkin.SiteCheckInCoordinator
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.checkin.SiteCheckInPhase
import com.leapsea.aibrowser.domain.checkin.SiteCheckInState
import com.leapsea.aibrowser.domain.checkin.SiteCheckInUiSettingsRepository

/**
 * 进程级签到终态记录器。它只观察 Coordinator，不拥有请求创建、网络恢复或 WebView，
 * 所以 Activity 不可见和 Service 存活期间仍能保存结果，同时绝不会把结果转换成重试任务。
 */
class SiteCheckInResultRecorder(
    private val settingsRepository: SiteCheckInUiSettingsRepository,
) : SiteCheckInCoordinator.Listener {
    // addListener 会立即投递当前状态；该标记防止多个宿主重复注册导致同一终态被并发记录。
    private var started = false

    @Synchronized
    fun start(coordinator: SiteCheckInCoordinator) {
        if (started) return
        started = true
        coordinator.addListener(this)
    }

    override fun onSiteCheckInStateChanged(state: SiteCheckInState) {
        // 观测回调没有权力修改 Coordinator；它只能在终态后写一份供下次打开页面展示的快照。
        recordTerminalState(state)
    }

    /**
     * 仅 OFF 与非空 result 可被记录。相同终态重复投递时跳过写入，
     * 这样 Coordinator 的幂等 finish 与监听器重订阅均不会伪造新的执行时间。
     */
    internal fun recordTerminalState(state: SiteCheckInState) {
        // active 阶段即使包含 target group 也不能记录，避免用户把历史卡片理解为任务可恢复。
        if (state.phase != SiteCheckInPhase.OFF || state.result == null) return
        runCatching {
            val previous = settingsRepository.load()
            if (
                previous.lastResult == state.result &&
                previous.lastResultAtEpochMs == state.updatedAtEpochMs &&
                previous.lastResultGroupId == state.targetGroupId
            ) return@runCatching
            // 结果所属分组只用于解释最近终态，不承担下一次页面级签到的目标选择。
            settingsRepository.save(
                previous.copy(
                    lastResultGroupId = state.targetGroupId,
                    lastResult = state.result,
                    lastResultAtEpochMs = state.updatedAtEpochMs,
                ),
            )
        }.onFailure {
            // 记录器是观测者；读取、去重或落盘失败都不能抛回 Coordinator 阻塞 boundary continuation。
            AppLogger.error("Unable to persist site check-in result", it)
        }
    }
}
