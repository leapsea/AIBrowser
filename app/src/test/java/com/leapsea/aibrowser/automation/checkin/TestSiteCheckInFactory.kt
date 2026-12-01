package com.leapsea.aibrowser.automation.checkin

import com.leapsea.aibrowser.domain.checkin.SiteCheckInConfig
import com.leapsea.aibrowser.domain.checkin.SiteCheckInConfigProvider
import com.leapsea.aibrowser.domain.checkin.SiteCheckInExecutor
import com.leapsea.aibrowser.domain.checkin.SiteCheckInRequest

/**
 * Fake 刻意持有 callback 而不自动完成，
 * 让测试能分别观察 PENDING、PREPARING 和任意终态。
 * 它不模拟 DOM；DOM 的单点击边界由 OneShotAttemptGate 独立验证。
 */
internal class HoldingCheckInExecutor : SiteCheckInExecutor {
    // executeCount 是 at-most-once 的直接证据，不用 callback 次数间接推断。
    var executeCount = 0
    var request: SiteCheckInRequest? = null
    // callback 保持最后一次执行宿主，测试可精确注入迟到或重复终态。
    var callback: SiteCheckInExecutor.Callback? = null
    val cancelledRequestIds = mutableListOf<String>()

    override fun execute(
        request: SiteCheckInRequest,
        config: SiteCheckInConfig,
        callback: SiteCheckInExecutor.Callback,
    ) {
        // 记录次数而不立即回调，才能检查重复 request 是否被 Coordinator 拦截。
        executeCount += 1
        this.request = request
        this.callback = callback
    }

    override fun cancel(requestId: String) {
        // 保留所有取消 ID，用于验证断网只中止当前 requestId。
        // Fake 不自动完成取消，boundary 是否释放完全由 Coordinator 契约决定。
        cancelledRequestIds += requestId
    }
}

internal fun testCheckInConfig() = SiteCheckInConfig(
    // 时间值取生产校验的下界，测试不引入真实等待。
    // URL 与 allowedHosts 保持生产要求的组合，避免 fake 绕开配置契约。
    schemaVersion = 1,
    siteId = "nodeloc",
    entryUrl = "https://www.nodeloc.com/latest",
    allowedHosts = setOf("www.nodeloc.com"),
    buttonSelector = ".checkin-button",
    checkedInClass = "checked-in",
    successTextRegexes = listOf("签到成功"),
    pageReadyDelayMs = 500,
    resultSettleDelayMs = 500,
    executionTimeoutMs = 5_000,
)

internal fun testSiteCheckInCoordinator(
    executor: HoldingCheckInExecutor = HoldingCheckInExecutor(),
    boundary: GroupAutomationBoundary = GroupAutomationBoundary(),
    boundaryGroupKey: (String) -> String = { it },
    networkAvailable: () -> Boolean = { true },
    groupExists: (String) -> Boolean = { true },
    requestIds: Iterator<String> = listOf("request-1", "request-2", "request-3").iterator(),
): SiteCheckInCoordinator = SiteCheckInCoordinator(
    // 每个依赖均可注入，测试可只改变它关心的网络、group 或 requestId 条件。
    // 固定时钟和顺序 ID 让迟到回调测试不依赖墙钟或随机 UUID。
    configProvider = SiteCheckInConfigProvider { testCheckInConfig() },
    executor = executor,
    boundary = boundary,
    boundaryGroupKey = boundaryGroupKey,
    isNetworkAvailable = networkAvailable,
    groupExists = groupExists,
    clock = { 100L },
    requestIdFactory = { requestIds.next() },
)
