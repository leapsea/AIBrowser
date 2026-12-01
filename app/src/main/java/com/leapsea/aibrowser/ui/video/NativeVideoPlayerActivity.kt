package com.leapsea.aibrowser.ui.video

import android.app.Activity
import android.app.ActivityOptions
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.view.View
import android.widget.Button
import android.widget.PopupMenu
import android.widget.TextView
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.annotation.OptIn
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import java.lang.ref.WeakReference
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.appGraph
import com.leapsea.aibrowser.domain.video.MediaRefererPolicy
import com.leapsea.aibrowser.domain.video.VideoSpeedPolicy

/**
 * 内置播放器：用 ExoPlayer 重新播放网页视频的直链，解决网站不提供倍速、倍速档位不够或无法熄屏播放的问题。
 *
 * 启动参数（地址、Cookie 读取方式等）经 [NativeVideoLaunchStore] 在进程内交接，Intent 只携带一次性令牌，
 * Cookie 不经过系统进程。播放器归本页面所有：返回即停止并释放；切到后台时按“熄屏 / 后台播放”设置
 * 决定继续播放（交给 [VideoPlaybackService] 显示通知）或暂停；离开应用时可自动进入系统画中画。
 */
@OptIn(UnstableApi::class)
class NativeVideoPlayerActivity : ComponentActivity() {
    private val settings get() = appGraph.videoPlaybackSettingsRepository.load()
    private val supportsPip get() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    private val windowController get() = WindowCompat.getInsetsController(window, window.decorView)

    private var player: ExoPlayer? = null
    private var request: NativeVideoLaunchRequest? = null
    // 小窗中只保留播放 / 暂停，进度、倍速等控件在小窗内隐藏。
    private val playPause = PipPlayPauseActions(
        activity = this,
        onPlay = { player?.play() },
        onPause = { player?.pause() },
    )
    private lateinit var playerView: PlayerView
    private lateinit var topBar: View
    private lateinit var speedButton: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 进程重建后令牌已失效（Cookie 读取方式只存在内存），直接结束而不是展示空播放器。
        val request = NativeVideoLaunchStore.take(intent.getStringExtra(EXTRA_TOKEN))
        if (request == null) {
            finish()
            return
        }
        // 同一时间只保留一个播放器：小窗中的旧播放器在新视频打开时结束，避免两路声音。
        active?.get()?.takeIf { it !== this }?.finishAndRemoveTask()
        active = WeakReference(this)
        // 打开与返回都淡入淡出，与网页全屏的观感一致，而不是普通页面的左右滑动。
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            overrideActivityTransition(OVERRIDE_TRANSITION_CLOSE, 0, android.R.anim.fade_out)
        }
        // 方向在首帧之前确定：网页已知视频宽高时直接按其方向创建窗口，不再先竖后横。
        request.landscape?.let(::applyOrientation)
        setContentView(R.layout.activity_native_video_player)
        playerView = findViewById(R.id.native_video_player_view)
        topBar = findViewById(R.id.native_video_top_bar)
        speedButton = findViewById(R.id.native_video_speed)
        findViewById<View>(R.id.native_video_back).setOnClickListener { finish() }
        findViewById<View>(R.id.native_video_pip).apply {
            visibility = if (supportsPip) View.VISIBLE else View.GONE
            setOnClickListener { enterPip() }
        }
        speedButton.setOnClickListener { showSpeedMenu() }
        // 顶部宿主栏与 Media3 控件同步显隐，避免画面上长期悬浮按钮。
        playerView.setControllerVisibilityListener(
            PlayerView.ControllerVisibilityListener { visibility -> topBar.visibility = visibility },
        )
        hideSystemBars()
        playPause.register()
        startPlayback(request)
    }

    /**
     * Cookie 按每个请求的目标地址从网页同一 Profile 读取，HLS 分片位于其他 CDN 域名时不会带上原站 Cookie；
     * Referer 按浏览器默认策略计算，User-Agent 与网页一致，避免被站点当作异常客户端。
     */
    /**
     * 页面为单实例：从网页再次打开视频时替换当前播放内容；从媒体通知返回时没有令牌，只回到前台。
     * Cookie 读取方式随请求变化，因此重新创建播放器而不是只换地址。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val request = NativeVideoLaunchStore.take(intent.getStringExtra(EXTRA_TOKEN)) ?: return
        setIntent(intent)
        startPlayback(request)
    }

    private fun startPlayback(request: NativeVideoLaunchRequest) {
        player?.let { old ->
            VideoPlaybackRegistry.stop(old)
            old.release()
        }
        this.request?.onClosed()
        this.request = request
        findViewById<TextView>(R.id.native_video_title).text = request.title
        player = createPlayer(request).also { exo ->
            playerView.player = withoutBuiltInSpeed(exo)
            exo.setMediaItem(MediaItem.fromUri(request.url), request.startPositionMs)
            // 沿用网页中已选的倍速，转到内置播放器后不需要重新设置。
            exo.setPlaybackSpeed(request.speed)
            exo.playWhenReady = true
            exo.prepare()
        }
        renderSpeed(request.speed)
    }

    private fun createPlayer(request: NativeVideoLaunchRequest): ExoPlayer {
        val http = DefaultHttpDataSource.Factory()
            .setUserAgent(request.userAgent)
            .setAllowCrossProtocolRedirects(false)
        val resolving = ResolvingDataSource.Factory(http) { spec ->
            val target = spec.uri.toString()
            val headers = buildMap {
                request.cookieFor(target)?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
                MediaRefererPolicy.refererFor(request.pageUrl, target)?.let { put("Referer", it) }
            }
            if (headers.isEmpty()) spec else spec.withAdditionalHeaders(headers)
        }
        val mediaSourceFactory = DefaultMediaSourceFactory(this)
            .setDataSourceFactory(DefaultDataSource.Factory(this, resolving))
        return ExoPlayer.Builder(this)
            .setMediaSourceFactory(mediaSourceFactory)
            .setHandleAudioBecomingNoisy(true)
            .build()
            .apply {
                addListener(object : Player.Listener {
                    override fun onIsPlayingChanged(isPlaying: Boolean) {
                        playerView.keepScreenOn = isPlaying
                        // 首次开始播放时应用仍在前台，此时注册媒体会话才能被系统允许转为前台服务。
                        if (isPlaying && settings.backgroundPlayback) {
                            VideoPlaybackRegistry.start(this@NativeVideoPlayerActivity, this@apply, sessionIntent())
                        }
                        updatePipParams()
                    }

                    override fun onVideoSizeChanged(videoSize: VideoSize) {
                        // 网页未提供尺寸时（或片源实际方向不同）以解码出的尺寸为准。
                        if (videoSize.width > 0 && videoSize.height > 0 && !isInPictureInPictureMode) {
                            applyOrientation(videoSize.width >= videoSize.height)
                        }
                        updatePipParams()
                    }

                    override fun onPlaybackParametersChanged(playbackParameters: androidx.media3.common.PlaybackParameters) {
                        renderSpeed(playbackParameters.speed)
                    }

                    override fun onPlayerError(error: PlaybackException) {
                        Toast.makeText(this@NativeVideoPlayerActivity, R.string.native_video_play_failed, Toast.LENGTH_LONG).show()
                    }
                })
            }
    }

    /**
     * Media3 控件的设置菜单自带倍速，但最高只有 2x。向控件隐藏倍速能力，
     * 只保留顶部宿主栏的完整档位，避免两处入口显示不一致。
     */
    private fun withoutBuiltInSpeed(exo: ExoPlayer): Player = object : ForwardingPlayer(exo) {
        override fun getAvailableCommands(): Player.Commands =
            super.getAvailableCommands().buildUpon().remove(Player.COMMAND_SET_SPEED_AND_PITCH).build()

        override fun isCommandAvailable(command: Int): Boolean =
            command != Player.COMMAND_SET_SPEED_AND_PITCH && super.isCommandAvailable(command)
    }

    /** 与网页全屏一致：横向视频锁定横屏且不受系统旋转锁限制，竖向视频保持竖屏。 */
    private fun applyOrientation(landscape: Boolean) {
        val target = if (landscape) {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        }
        if (requestedOrientation != target) requestedOrientation = target
    }

    @Suppress("DEPRECATION")
    override fun finish() {
        super.finish()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) overridePendingTransition(0, android.R.anim.fade_out)
    }

    private fun showSpeedMenu() {
        val exo = player ?: return
        PopupMenu(this, speedButton).apply {
            VideoSpeedPolicy.SPEEDS.forEachIndexed { index, speed ->
                menu.add(0, index, index, VideoSpeedPolicy.label(speed)).apply {
                    isCheckable = true
                    isChecked = speed == VideoSpeedPolicy.nearest(exo.playbackParameters.speed)
                }
            }
            menu.setGroupCheckable(0, true, true)
            setOnMenuItemClickListener { item ->
                exo.setPlaybackSpeed(VideoSpeedPolicy.SPEEDS[item.itemId])
                true
            }
        }.show()
    }

    private fun renderSpeed(speed: Float) {
        speedButton.text = VideoSpeedPolicy.label(speed)
    }

    /** 用户离开应用时按设置自动进入小窗；Android 12 起由系统参数 autoEnter 处理。 */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && settings.autoPictureInPicture && player?.isPlaying == true) {
            enterPip()
        }
    }

    private fun enterPip() {
        if (!supportsPip || isInPictureInPictureMode || isFinishing) return
        val entered = runCatching { enterPictureInPictureMode(pipParams()) }.getOrDefault(false)
        if (!entered) Toast.makeText(this, R.string.web_video_pip_failed, Toast.LENGTH_SHORT).show()
    }

    private fun updatePipParams() {
        // 小窗中也要更新：播放状态变化后按钮需在“播放 / 暂停”间切换。
        if (supportsPip && !isFinishing) {
            runCatching { setPictureInPictureParams(pipParams()) }
        }
    }

    private fun pipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        val size = player?.videoSize
        if (size != null && size.width > 0 && size.height > 0) {
            // Android 画中画只接受 1:2.39 到 2.39:1 的比例。
            val ratio = (size.width.toFloat() / size.height).coerceIn(1 / MAX_PIP_RATIO, MAX_PIP_RATIO)
            builder.setAspectRatio(Rational((ratio * PIP_RATIO_SCALE).toInt(), PIP_RATIO_SCALE))
        }
        val bounds = Rect()
        if (!isInPictureInPictureMode && ::playerView.isInitialized && playerView.getGlobalVisibleRect(bounds)) builder.setSourceRectHint(bounds)
        builder.setActions(playPause.actions(player?.isPlaying == true))
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAutoEnterEnabled(settings.autoPictureInPicture && player?.isPlaying == true)
            builder.setSeamlessResizeEnabled(true)
        }
        return builder.build()
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        playerView.useController = !isInPictureInPictureMode
        if (isInPictureInPictureMode) {
            topBar.visibility = View.GONE
        } else if (!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
            // 用户关闭小窗：页面已不可见，结束播放而不是在后台留下无画面的声音。
            finish()
        } else {
            hideSystemBars()
        }
    }

    override fun onStop() {
        super.onStop()
        // 小窗中仍可见时不会走到这里；真正不可见时按设置决定继续播放还是暂停。
        val exo = player ?: return
        if (!settings.backgroundPlayback) {
            exo.pause()
        } else if (exo.isPlaying) {
            VideoPlaybackRegistry.start(this, exo, sessionIntent())
        }
    }

    override fun onStart() {
        super.onStart()
        if (::playerView.isInitialized && !isInPictureInPictureMode) hideSystemBars()
    }

    override fun onDestroy() {
        if (active?.get() === this) active = null
        playPause.unregister()
        player?.let { exo ->
            VideoPlaybackRegistry.stop(exo)
            exo.release()
        }
        player = null
        // 网页视频在转交时被锁定暂停，播放器结束后解锁，用户回到网页可继续自行播放。
        request?.onClosed()
        request = null
        super.onDestroy()
    }

    private fun sessionIntent(): Intent = Intent(this, NativeVideoPlayerActivity::class.java)
        .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)

    private fun hideSystemBars() {
        windowController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        windowController.hide(WindowInsetsCompat.Type.systemBars())
    }

    companion object {
        private const val EXTRA_TOKEN = "native_video_token"
        private const val MAX_PIP_RATIO = 2.39f
        private const val PIP_RATIO_SCALE = 1000

        // 当前播放器实例；只在主线程读写，用于新视频打开时结束小窗中的旧播放器。
        private var active: WeakReference<NativeVideoPlayerActivity>? = null

        /** 交接参数并以淡入打开；同一时间只保留最新一次请求。 */
        internal fun start(activity: Activity, request: NativeVideoLaunchRequest) {
            val intent = Intent(activity, NativeVideoPlayerActivity::class.java)
                .putExtra(EXTRA_TOKEN, NativeVideoLaunchStore.put(request))
            val options = ActivityOptions.makeCustomAnimation(activity, android.R.anim.fade_in, 0)
            activity.startActivity(intent, options.toBundle())
        }
    }
}

/** 内置播放器的一次启动参数；只在 :web 进程内存中传递。 */
internal class NativeVideoLaunchRequest(
    val url: String,
    val title: String,
    val pageUrl: String?,
    val userAgent: String,
    val startPositionMs: Long,
    val speed: Float,
    /** 视频方向：true 横向、false 竖向，null 表示网页尚未读到尺寸，由解码结果决定。 */
    val landscape: Boolean?,
    /** 读取网页所在 Profile 中目标地址的 Cookie；不持有 WebView。 */
    val cookieFor: (String) -> String?,
    /** 播放器结束（返回、关闭小窗或被新视频替换）时回调一次，用于解除网页视频的暂停锁。 */
    val onClosed: () -> Unit = {},
)

/** 进程内一次性交接：取出即删除，只保留最新的一条，旧请求不会残留 Cookie 读取能力。 */
internal object NativeVideoLaunchStore {
    private var pending: Pair<String, NativeVideoLaunchRequest>? = null

    fun put(request: NativeVideoLaunchRequest): String {
        val token = java.util.UUID.randomUUID().toString()
        pending = token to request
        return token
    }

    fun take(token: String?): NativeVideoLaunchRequest? {
        val current = pending ?: return null
        if (token == null || current.first != token) return null
        pending = null
        return current.second
    }
}
