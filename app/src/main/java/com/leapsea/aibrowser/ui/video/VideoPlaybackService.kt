package com.leapsea.aibrowser.ui.video

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * 熄屏 / 后台播放的媒体会话服务，与浏览页、内置播放器同在 :web 进程。
 *
 * 服务本身不创建播放器：当前播放器（ExoPlayer 或网页视频代理）由 [VideoPlaybackRegistry] 提供。
 * Media3 在播放器进入播放状态时自动转为前台服务并显示媒体通知，暂停后退出前台；
 * 播放方调用 [VideoPlaybackRegistry.stop] 后释放会话并结束服务，通知随之移除。
 */
class VideoPlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val owner = VideoPlaybackRegistry.current
        if (owner == null) {
            stopSelf()
            return
        }
        VideoPlaybackRegistry.service = this
        bind(owner)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    /** 播放方切换（如从网页视频转到内置播放器）时复用同一服务，只替换会话。 */
    internal fun bind(owner: VideoPlaybackRegistry.Owner) {
        session?.let { current ->
            removeSession(current)
            current.release()
        }
        session = MediaSession.Builder(this, owner.player)
            .setSessionActivity(
                PendingIntent.getActivity(
                    this,
                    0,
                    owner.sessionActivity,
                    PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
                ),
            )
            .build()
            .also(::addSession)
    }

    /** 从最近任务划掉应用时，未在播放就直接结束，不留下孤立通知。 */
    @OptIn(UnstableApi::class)
    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = session?.player
        if (player == null || !player.playWhenReady || player.playbackState == Player.STATE_ENDED) {
            VideoPlaybackRegistry.current?.let { VideoPlaybackRegistry.stop(it.player) }
            stopSelf()
        }
    }

    override fun onDestroy() {
        session?.let { current ->
            removeSession(current)
            current.release()
        }
        session = null
        if (VideoPlaybackRegistry.service === this) VideoPlaybackRegistry.service = null
        super.onDestroy()
    }
}

/**
 * 进程内的当前媒体会话归属。只在主线程访问。
 *
 * 同一时间只有一个播放方拥有通知：新的播放方注册会顶替旧的，旧播放方的 stop 不会误关新会话。
 */
internal object VideoPlaybackRegistry {
    class Owner(val player: Player, val sessionActivity: Intent)

    var current: Owner? = null
        private set
    var service: VideoPlaybackService? = null

    /** 必须在应用位于前台时调用：此时允许启动服务，后续转前台由 Media3 完成。 */
    fun start(context: Context, player: Player, sessionActivity: Intent) {
        if (current?.player === player) return
        val owner = Owner(player, sessionActivity)
        current = owner
        val running = service
        if (running != null) {
            running.bind(owner)
        } else {
            runCatching { context.startService(Intent(context, VideoPlaybackService::class.java)) }
                .onFailure { current = null }
        }
    }

    fun stop(player: Player) {
        if (current?.player !== player) return
        current = null
        service?.stopSelf()
    }

    fun isActive(player: Player): Boolean = current?.player === player
}
