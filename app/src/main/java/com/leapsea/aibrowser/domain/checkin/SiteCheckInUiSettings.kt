package com.leapsea.aibrowser.domain.checkin

/**
 * 仅保存用户下次打开配置页时的目标分组与最近一次可展示结果。
 * 活跃请求和 requestId 不进入此模型，进程重启后必须保持 OFF。
 */
data class SiteCheckInUiSettings(
    val lastResultGroupId: String? = null,
    val lastResult: SiteCheckInResult? = null,
    val lastResultAtEpochMs: Long? = null,
)

/** 签到页的本地展示偏好端口，不承担任务调度或恢复职责。 */
interface SiteCheckInUiSettingsRepository {
    fun load(): SiteCheckInUiSettings
    fun save(settings: SiteCheckInUiSettings)
}
