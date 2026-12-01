package com.leapsea.aibrowser.domain.miniwindow

/** PiP 窗口的本地偏好；默认关闭，避免在未明确选择时延长亮屏时间。 */
data class MiniWindowSettings(val keepScreenOnInPictureInPicture: Boolean = false)

/**
 * PiP 设置的进程内可观察端口。
 *
 * 设置页和 PiP Activity 位于同一进程，保存成功后必须立即通知当前 PiP，而不等待下一次重建。
 */
interface MiniWindowSettingsRepository {
    fun load(): MiniWindowSettings
    fun save(settings: MiniWindowSettings)
    fun addListener(listener: Listener)
    fun removeListener(listener: Listener)

    fun interface Listener {
        fun onSettingsChanged(settings: MiniWindowSettings)
    }
}
