package com.leapsea.aibrowser.ui.video

import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.SimpleBasePlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.Util
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * 把网页里的 &lt;video&gt; 包装成 Media3 播放器，供媒体通知与熄屏控制使用。
 *
 * 真正的播放仍在 WebView 中；本类只保存最近一次探测到的状态，并把通知栏的
 * 播放 / 暂停 / 倍速指令转交 [Control] 执行脚本。状态由宿主定时探测后通过 [sync] 更新。
 */
@OptIn(UnstableApi::class)
internal class WebVideoSessionPlayer(
    looper: Looper,
    private val control: Control,
) : SimpleBasePlayer(looper) {
    interface Control {
        fun play()
        fun pause()
        fun setSpeed(speed: Float)
        fun stop()
    }

    private var playing = false
    private var ended = false
    private var title = ""
    private var positionMs = 0L
    private var durationMs = C.TIME_UNSET
    private var speed = 1f

    fun sync(probe: WebVideoProbe) {
        playing = probe.playing
        ended = probe.ended
        title = probe.title
        positionMs = probe.positionMs
        durationMs = if (probe.durationMs > 0) probe.durationMs else C.TIME_UNSET
        speed = probe.speed
        invalidateState()
    }

    /**
     * 只声明播放 / 暂停 / 倍速 / 停止：跨域与站点脚本使宿主无法可靠地跳转进度，
     * 不声明 SEEK，通知栏就不会出现无效的进度拖动。播放列表固定为一项，承载标题与时长。
     */
    override fun getState(): State {
        val item = MediaItemData.Builder(MEDIA_UID)
            .setMediaMetadata(MediaMetadata.Builder().setTitle(title).build())
            .setDurationUs(if (durationMs == C.TIME_UNSET) C.TIME_UNSET else Util.msToUs(durationMs))
            .build()
        return State.Builder()
            .setAvailableCommands(
                Player.Commands.Builder()
                    .addAll(
                        Player.COMMAND_PLAY_PAUSE,
                        Player.COMMAND_SET_SPEED_AND_PITCH,
                        Player.COMMAND_STOP,
                        Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
                        Player.COMMAND_GET_METADATA,
                        Player.COMMAND_GET_TIMELINE,
                    )
                    .build(),
            )
            .setPlaylist(listOf(item))
            .setPlaybackState(if (ended) Player.STATE_ENDED else Player.STATE_READY)
            .setPlayWhenReady(playing, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
            .setContentPositionMs(positionMs)
            .setPlaybackParameters(PlaybackParameters(speed))
            .build()
    }

    // 指令先乐观更新状态让通知立即响应，下一次探测再以网页真实状态校正。
    override fun handleSetPlayWhenReady(playWhenReady: Boolean): ListenableFuture<*> {
        playing = playWhenReady
        if (playWhenReady) control.play() else control.pause()
        return Futures.immediateVoidFuture()
    }

    override fun handleSetPlaybackParameters(playbackParameters: PlaybackParameters): ListenableFuture<*> {
        speed = playbackParameters.speed
        control.setSpeed(speed)
        return Futures.immediateVoidFuture()
    }

    override fun handleStop(): ListenableFuture<*> {
        playing = false
        control.stop()
        return Futures.immediateVoidFuture()
    }

    private companion object {
        const val MEDIA_UID = "web-video"
    }
}
