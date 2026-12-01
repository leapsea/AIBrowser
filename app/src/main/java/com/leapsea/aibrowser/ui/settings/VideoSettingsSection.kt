package com.leapsea.aibrowser.ui.settings

import android.app.Activity
import android.widget.Switch
import android.widget.TextView
import com.leapsea.aibrowser.AppGraph
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.video.VideoPlaybackSettings

/**
 * “视频”分区绑定器：内置播放器总开关与倍速、离开应用自动小窗、熄屏 / 后台播放。
 *
 * 只写入应用级偏好；浏览页与内置播放器在下次使用时读取，不持有它们的引用。
 */
internal class VideoSettingsSection(
    private val activity: Activity,
    private val graph: AppGraph,
) {
    private lateinit var speedSwitch: Switch
    private lateinit var autoPipSwitch: Switch
    private lateinit var backgroundSwitch: Switch
    private lateinit var builtInPlayerSwitch: Switch
    private lateinit var status: TextView
    // 程序性回显期间置位，阻止监听器把投影当作用户操作重复保存。
    private var rendering = false

    fun bind() {
        speedSwitch = activity.findViewById(R.id.video_speed_control_switch)
        autoPipSwitch = activity.findViewById(R.id.video_auto_pip_switch)
        backgroundSwitch = activity.findViewById(R.id.video_background_playback_switch)
        builtInPlayerSwitch = activity.findViewById(R.id.video_built_in_player_switch)
        status = activity.findViewById(R.id.video_settings_status)
        speedSwitch.setOnCheckedChangeListener { _, checked -> update { it.copy(speedControlEnabled = checked) } }
        autoPipSwitch.setOnCheckedChangeListener { _, checked -> update { it.copy(autoPictureInPicture = checked) } }
        backgroundSwitch.setOnCheckedChangeListener { _, checked -> update { it.copy(backgroundPlayback = checked) } }
        builtInPlayerSwitch.setOnCheckedChangeListener { _, checked -> update { it.copy(builtInPlayerEnabled = checked) } }
    }

    fun render() {
        val settings = graph.videoPlaybackSettingsRepository.load()
        rendering = true
        speedSwitch.isChecked = settings.speedControlEnabled
        autoPipSwitch.isChecked = settings.autoPictureInPicture
        backgroundSwitch.isChecked = settings.backgroundPlayback
        builtInPlayerSwitch.isChecked = settings.builtInPlayerEnabled
        // 倍速只存在于内置播放器中；使用网站播放器时保留取值但不可切换。
        speedSwitch.isEnabled = settings.builtInPlayerEnabled
        rendering = false
    }

    /** 保存失败时回显上次落盘的值，界面不得停留在未生效的状态。 */
    private fun update(change: (VideoPlaybackSettings) -> VideoPlaybackSettings) {
        if (rendering) return
        val repository = graph.videoPlaybackSettingsRepository
        runCatching { repository.save(change(repository.load())) }
            .onSuccess { status.text = null }
            .onFailure { status.setText(R.string.video_settings_save_failed) }
        render()
    }
}
