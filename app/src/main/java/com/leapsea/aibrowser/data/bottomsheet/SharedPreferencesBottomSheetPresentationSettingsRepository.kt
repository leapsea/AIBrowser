package com.leapsea.aibrowser.data.bottomsheet

import android.annotation.SuppressLint
import android.content.Context
import com.leapsea.aibrowser.domain.bottomsheet.BottomSheetPresentationSettings
import com.leapsea.aibrowser.domain.bottomsheet.BottomSheetPresentationSettingsRepository

/**
 * 沿用 Tab 列表时期的存储名和键，避免已保存的开启或关闭选择在泛化后丢失。
 * 设置页依赖同步提交的结果，以便持久化失败时立即恢复真实状态。
 */
@SuppressLint("UseKtx") // commit() 的返回值是设置页失败反馈的唯一可靠信号。
class SharedPreferencesBottomSheetPresentationSettingsRepository(context: Context) :
    BottomSheetPresentationSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): BottomSheetPresentationSettings = BottomSheetPresentationSettings(
        edgeToEdge = preferences.getBoolean(KEY_EDGE_TO_EDGE, true),
    )

    override fun save(settings: BottomSheetPresentationSettings) {
        check(preferences.edit().putBoolean(KEY_EDGE_TO_EDGE, settings.edgeToEdge).commit()) {
            "Unable to persist bottom sheet presentation preference"
        }
    }

    private companion object {
        const val PREFERENCES_NAME = "tab_list_presentation_settings"
        const val KEY_EDGE_TO_EDGE = "edge_to_edge"
    }
}
