package com.leapsea.aibrowser.automation

import com.leapsea.aibrowser.automation.autobrowse.AutoBrowseCoordinator
import com.leapsea.aibrowser.automation.checkin.SiteCheckInCoordinator
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.network.NetworkAvailability
import com.leapsea.aibrowser.domain.network.NetworkAvailabilityListener
import com.leapsea.aibrowser.domain.network.NetworkMonitor

/** 已验证的互联网连接消失时，停止所有自动化状态机。 */
class AutomationNetworkGuard(
    private val networkMonitor: NetworkMonitor,
    private val sessionCoordinator: AutomationSessionCoordinator,
    private val autoBrowseCoordinator: AutoBrowseCoordinator,
    private val siteCheckInCoordinator: SiteCheckInCoordinator,
) : NetworkAvailabilityListener {
    @Volatile
    private var started = false

    @Synchronized
    fun start() {
        if (started) return
        started = true
        networkMonitor.start()
        networkMonitor.addListener(this)
    }

    fun canStartAutomation(): Boolean =
        networkMonitor.availability == NetworkAvailability.AVAILABLE

    override fun onNetworkAvailabilityChanged(availability: NetworkAvailability) {
        if (availability != NetworkAvailability.UNAVAILABLE) return
        val activeRuleCount = sessionCoordinator.activeSessions().size
        val autoBrowseActive = autoBrowseCoordinator.currentState().active
        val siteCheckInActive = siteCheckInCoordinator.currentState().active
        // 没有任何 active 任务时不发布伪造的停止结果或日志。
        if (activeRuleCount == 0 && !autoBrowseActive && !siteCheckInActive) return

        sessionCoordinator.pauseAll(NETWORK_UNAVAILABLE_MESSAGE)
        // 先移除 boundary 中等待的签到，避免停止自动浏览释放 group 时启动已断网任务。
        if (siteCheckInActive) siteCheckInCoordinator.onNetworkUnavailable()
        if (autoBrowseActive) {
            autoBrowseCoordinator.stop(AutoBrowseMessage.NetworkUnavailable)
        }
        // AVAILABLE 分支刻意没有恢复调用，恢复网络只能允许下一次显式用户请求。
        AppLogger.info(
            "AUTOMATION_STOPPED_NETWORK_UNAVAILABLE rules=$activeRuleCount " +
                "autoBrowse=$autoBrowseActive siteCheckIn=$siteCheckInActive"
        )
    }

    companion object {
        const val NETWORK_UNAVAILABLE_MESSAGE = "NETWORK_UNAVAILABLE"
    }
}
