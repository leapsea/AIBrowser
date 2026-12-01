package com.leapsea.aibrowser.data.checkin

import android.content.Context
import com.leapsea.aibrowser.domain.checkin.SiteCheckInResult
import com.leapsea.aibrowser.domain.checkin.SiteCheckInUiSettings
import com.leapsea.aibrowser.domain.checkin.SiteCheckInUiSettingsRepository

/**
 * 独立保存配置页偏好。结果采用枚举名，解析失败时丢弃旧值，
 * 这样资产或实现演进不会把未知状态误认作一项已完成的签到。
 */
class SharedPreferencesSiteCheckInUiSettingsRepository(context: Context) : SiteCheckInUiSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): SiteCheckInUiSettings = SiteCheckInUiSettings(
        lastResultGroupId = preferences.getString(KEY_LAST_RESULT_GROUP_ID, null),
        lastResult = preferences.getString(KEY_LAST_RESULT, null)
            ?.let { raw -> SiteCheckInResult.entries.firstOrNull { it.name == raw } },
        // 没有结果时不伪造时间戳，避免 UI 将默认 0 显示成真实的历史执行时间。
        lastResultAtEpochMs = preferences
            .takeIf { it.contains(KEY_LAST_RESULT_AT) }
            ?.getLong(KEY_LAST_RESULT_AT, 0L),
    )

    override fun save(settings: SiteCheckInUiSettings) {
        // 同一 Editor 原子提交结果分组、结果与时间，禁止出现“新结果配旧时间”的展示组合。
        // 同步 commit 后 Activity 才会显示最近结果，避免进程意外退出造成“显示已保存”的假象。
        check(
            preferences.edit()
                .putString(KEY_LAST_RESULT_GROUP_ID, settings.lastResultGroupId)
                .putString(KEY_LAST_RESULT, settings.lastResult?.name)
                .apply {
                    // 终态不存在时必须移除时间键，避免后来只清结果却向 UI 遗留过期日期。
                    if (settings.lastResultAtEpochMs == null) remove(KEY_LAST_RESULT_AT)
                    else putLong(KEY_LAST_RESULT_AT, settings.lastResultAtEpochMs)
                }
                .commit(),
        ) { "无法保存签到页面偏好" }
    }

    private companion object {
        // 独立 preference 文件避免未来清理规则订阅设置时误删最近签到结果。
        const val PREFERENCES_NAME = "site_check_in_ui_settings"
        const val KEY_LAST_RESULT_GROUP_ID = "last_result_group_id"
        const val KEY_LAST_RESULT = "last_result"
        const val KEY_LAST_RESULT_AT = "last_result_at"
    }
}
