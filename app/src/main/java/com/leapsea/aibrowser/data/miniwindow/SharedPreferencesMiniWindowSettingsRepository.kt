package com.leapsea.aibrowser.data.miniwindow

import android.content.Context
import android.content.SharedPreferences
import com.leapsea.aibrowser.domain.miniwindow.MiniWindowSettings
import com.leapsea.aibrowser.domain.miniwindow.MiniWindowSettingsRepository
import java.util.concurrent.CopyOnWriteArraySet

/**
 * 使用 commit 保证设置页显示“已开启”前数据已落盘；SharedPreferences 回调仅向本进程订阅者传播。
 */
class SharedPreferencesMiniWindowSettingsRepository(context: Context) : MiniWindowSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
    private val listeners = CopyOnWriteArraySet<MiniWindowSettingsRepository.Listener>()
    private val preferenceListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == KEY_KEEP_SCREEN_ON_IN_PICTURE_IN_PICTURE) notifyListeners()
    }

    init {
        preferences.registerOnSharedPreferenceChangeListener(preferenceListener)
    }

    override fun load(): MiniWindowSettings = MiniWindowSettings(
        keepScreenOnInPictureInPicture = preferences.getBoolean(
            KEY_KEEP_SCREEN_ON_IN_PICTURE_IN_PICTURE,
            false,
        ),
    )

    override fun save(settings: MiniWindowSettings) {
        check(
            preferences.edit()
                .putBoolean(KEY_KEEP_SCREEN_ON_IN_PICTURE_IN_PICTURE, settings.keepScreenOnInPictureInPicture)
                .commit(),
        ) { "无法保存画中画窗口设置" }
    }

    override fun addListener(listener: MiniWindowSettingsRepository.Listener) {
        listeners += listener
    }

    override fun removeListener(listener: MiniWindowSettingsRepository.Listener) {
        listeners -= listener
    }

    private fun notifyListeners() {
        val settings = load()
        listeners.forEach { it.onSettingsChanged(settings) }
    }

    private companion object {
        const val PREFERENCES_NAME = "mini_window_settings"
        const val KEY_KEEP_SCREEN_ON_IN_PICTURE_IN_PICTURE = "keep_screen_on_in_picture_in_picture"
    }
}
