package com.leapsea.aibrowser.data.video

import android.content.Context
import com.leapsea.aibrowser.domain.video.VideoPlaybackSettings
import com.leapsea.aibrowser.domain.video.VideoPlaybackSettingsRepository

/**
 * 视频偏好是轻量开关，不进入业务数据库。
 * 同步提交保证设置页返回前已落盘，浏览页回到前台时读到的就是新值。
 */
class SharedPreferencesVideoPlaybackSettingsRepository(context: Context) : VideoPlaybackSettingsRepository {
    private val preferences = context.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)

    override fun load(): VideoPlaybackSettings {
        val defaults = VideoPlaybackSettings()
        return VideoPlaybackSettings(
            speedControlEnabled = preferences.getBoolean(KEY_SPEED_CONTROL, defaults.speedControlEnabled),
            autoPictureInPicture = preferences.getBoolean(KEY_AUTO_PIP, defaults.autoPictureInPicture),
            backgroundPlayback = preferences.getBoolean(KEY_BACKGROUND, defaults.backgroundPlayback),
            builtInPlayerEnabled = preferences.getBoolean(KEY_BUILT_IN_PLAYER, defaults.builtInPlayerEnabled),
        )
    }

    override fun save(settings: VideoPlaybackSettings) {
        check(
            preferences.edit()
                .putBoolean(KEY_SPEED_CONTROL, settings.speedControlEnabled)
                .putBoolean(KEY_AUTO_PIP, settings.autoPictureInPicture)
                .putBoolean(KEY_BACKGROUND, settings.backgroundPlayback)
                .putBoolean(KEY_BUILT_IN_PLAYER, settings.builtInPlayerEnabled)
                .commit(),
        ) { "无法保存视频设置" }
    }

    private companion object {
        const val PREFERENCES_NAME = "video_playback_settings"
        const val KEY_SPEED_CONTROL = "speed_control_enabled"
        const val KEY_AUTO_PIP = "auto_picture_in_picture"
        const val KEY_BACKGROUND = "background_playback"
        const val KEY_BUILT_IN_PLAYER = "built_in_player_enabled"
    }
}
