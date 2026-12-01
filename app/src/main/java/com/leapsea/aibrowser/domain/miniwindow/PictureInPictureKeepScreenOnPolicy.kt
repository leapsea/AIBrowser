package com.leapsea.aibrowser.domain.miniwindow

/**
 * 只有用户明确开启、Activity 仍处于 started 且系统已确认进入 PiP 时才能持有 Window 标志。
 * 这使进入 PiP 前、退出 PiP 后及不可见状态都不会短暂保持常亮。
 */
object PictureInPictureKeepScreenOnPolicy {
    fun shouldKeepScreenOn(
        enabled: Boolean,
        inPictureInPicture: Boolean,
        started: Boolean,
    ): Boolean = enabled && inPictureInPicture && started
}
