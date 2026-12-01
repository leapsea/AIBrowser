package com.leapsea.aibrowser.domain.checkin

/**
 * 签到任务的短生命周期阶段。开关状态由 [OFF] 与其他阶段直接派生，
 * 不持久化“待执行”，避免冷启动在无新的用户确认时执行公开动作。
 */
enum class SiteCheckInPhase {
    OFF,
    PENDING_BOUNDARY,
    PREPARING,
    EXECUTING,
    VERIFYING,
}

/** 每一项都是本次请求的终态；终态后不会调度重试或等待网络恢复。 */
enum class SiteCheckInResult {
    // SUCCESS 与 ALREADY_CHECKED_IN 都是无重试终态，但后者保证没有产生 click。
    SUCCESS,
    ALREADY_CHECKED_IN,
    BUTTON_NOT_FOUND,
    CONFIRMATION_UNAVAILABLE,
    SCRIPT_ERROR,
    LOGIN_REQUIRED,
    NETWORK_UNAVAILABLE,
    HOST_UNAVAILABLE,
    TARGET_GROUP_REMOVED,
    USER_CANCELLED,
}

data class SiteCheckInConfig(
    // schemaVersion 只描述该独立资产，不与自动浏览规则版本联动。
    val schemaVersion: Int,
    val siteId: String,
    // entryUrl 和 allowedHosts 必须组合校验，单独校验任一字段都可能放宽导航边界。
    val entryUrl: String,
    val allowedHosts: Set<String>,
    val buttonSelector: String,
    val checkedInClass: String,
    val successTextRegexes: List<String>,
    // 三段时间只限制同一次请求，不能解释为下一次调度或恢复期限。
    val pageReadyDelayMs: Long,
    val resultSettleDelayMs: Long,
    val executionTimeoutMs: Long,
)

data class SiteCheckInRequest(
    // requestId 是异步回调隔离键，不能用 groupId 代替，否则同组新请求会接收旧回调。
    val requestId: String,
    val siteId: String,
    /** groupId 同时是 WebView Profile 身份；执行期间禁止跨组回退或复制 Cookie。 */
    val targetGroupId: String,
    /** 仅进程内归属当前 Tab；用于在页面离开时撤销本次用户明确开启的任务。 */
    val sourceTabId: String? = null,
    /** 页面 URL 仅供 BrowserActivity 进行同页重验，不进入持久化设置或诊断日志。 */
    val sourcePageUrl: String? = null,
)

data class SiteCheckInState(
    // OFF 可保留最近终态供界面解释，但 requestId 不代表任务仍可恢复。
    val requestId: String? = null,
    val siteId: String? = null,
    val targetGroupId: String? = null,
    val sourceTabId: String? = null,
    val sourcePageUrl: String? = null,
    val phase: SiteCheckInPhase = SiteCheckInPhase.OFF,
    val result: SiteCheckInResult? = null,
    val updatedAtEpochMs: Long = System.currentTimeMillis(),
) {
    // UI 开关仅是状态机的投影，不存在可与 phase 矛盾的第二个 enabled 真值源。
    val active: Boolean
        get() = phase != SiteCheckInPhase.OFF
}

fun interface SiteCheckInConfigProvider {
    // Provider 只按明确 siteId 加载，禁止站点不匹配时回退到 NodeLoc 配置。
    fun load(siteId: String): SiteCheckInConfig
}

/** Android 执行宿主只能消费一个已确认的请求，不得自行创建或重放请求。 */
interface SiteCheckInExecutor {
    interface Callback {
        fun onPhaseChanged(requestId: String, phase: SiteCheckInPhase)
        fun onFinished(requestId: String, result: SiteCheckInResult)
    }

    fun execute(request: SiteCheckInRequest, config: SiteCheckInConfig, callback: Callback)
    fun cancel(requestId: String)
}

/**
 * 单次公开动作门禁。网页回调可能重入，因此必须在发送 JS 之前先消费机会；
 * 后续超时或脚本错误也不会返还机会，以 at-most-once 优先于自动补偿。
 */
class OneShotAttemptGate {
    private var consumed = false

    @Synchronized
    fun tryConsume(): Boolean {
        if (consumed) return false
        consumed = true
        return true
    }
}
