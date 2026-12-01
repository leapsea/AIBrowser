package com.leapsea.aibrowser.ui.video

import android.app.PictureInPictureParams
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.lifecycle.Lifecycle
import com.leapsea.aibrowser.R

/**
 * 网页视频的独立小窗页面。
 *
 * 浏览页把 WebView 交出的全屏视图（任何格式的视频都在其中渲染）移到本页，本页位于独立任务并立即
 * 进入系统画中画，浏览器窗口因此保持完整、可继续浏览其他标签或网页。视频仍由原 WebView 播放，
 * 本页只承载视图并提供播放 / 暂停动作。用户关闭小窗时通知浏览页结束网页全屏；展开小窗时把视图交回
 * 浏览页的全屏界面，而不是在本页放大。
 */
class WebVideoPipActivity : ComponentActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private var host: WebVideoPipBridge.Host? = null
    private lateinit var container: FrameLayout
    private lateinit var playPause: PipPlayPauseActions
    private var playing = true
    private var enteredPip = false
    // 关闭与展开只能结算一次；系统回调顺序在不同版本上不一致。
    private var resolved = false

    private val syncPlaying = object : Runnable {
        override fun run() {
            val current = host ?: return
            current.probePlaying { value ->
                if (value != null && value != playing) {
                    playing = value
                    updateParams()
                }
            }
            handler.postDelayed(this, SYNC_INTERVAL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 进程重建后视图已不存在，直接结束而不是展示空小窗。
        val current = WebVideoPipBridge.attach(this)
        if (current == null) {
            resolved = true
            finish()
            return
        }
        host = current
        container = FrameLayout(this).apply {
            setBackgroundColor(android.graphics.Color.BLACK)
            keepScreenOn = true
        }
        setContentView(container)
        (current.view.parent as? ViewGroup)?.removeView(current.view)
        container.addView(current.view, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        playPause = PipPlayPauseActions(
            activity = this,
            onPlay = { current.play(); playing = true; updateParams() },
            onPause = { current.pause(); playing = false; updateParams() },
        )
        playPause.register()
    }

    override fun onResume() {
        super.onResume()
        if (enteredPip || host == null || isInPictureInPictureMode) return
        enteredPip = true
        val entered = runCatching { enterPictureInPictureMode(params()) }.getOrDefault(false)
        if (!entered) {
            Toast.makeText(this, R.string.web_video_pip_failed, Toast.LENGTH_SHORT).show()
            resolve(expanded = true)
        }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        if (isInPictureInPictureMode) {
            handler.removeCallbacks(syncPlaying)
            handler.post(syncPlaying)
            return
        }
        // 仍处于可见周期说明用户点了“展开”，否则是关闭了小窗。
        resolve(expanded = lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
    }

    override fun onStop() {
        super.onStop()
        // 部分系统关闭小窗时只走 onStop，不再回调模式变化。
        if (enteredPip && !isInPictureInPictureMode && !isFinishing) resolve(expanded = false)
    }

    override fun onDestroy() {
        handler.removeCallbacks(syncPlaying)
        if (::playPause.isInitialized) playPause.unregister()
        if (::container.isInitialized) container.removeAllViews()
        resolve(expanded = false)
        WebVideoPipBridge.detach(this)
        super.onDestroy()
    }

    /** 浏览页结束了网页全屏（页面跳转、标签关闭等），小窗随之关闭，不再回调浏览页。 */
    internal fun closeFromHost() {
        resolved = true
        host = null
        if (::container.isInitialized) container.removeAllViews()
        finishAndRemoveTask()
    }

    private fun resolve(expanded: Boolean) {
        if (resolved) return
        resolved = true
        val current = host
        host = null
        if (::container.isInitialized) container.removeAllViews()
        if (expanded) current?.onExpand() else current?.onClose()
        if (!isFinishing) finishAndRemoveTask()
    }

    private fun updateParams() {
        if (!isFinishing) runCatching { setPictureInPictureParams(params()) }
    }

    private fun params(): PictureInPictureParams = PictureInPictureParams.Builder()
        .apply { host?.aspectRatio?.let(::setAspectRatio) }
        .setActions(playPause.actions(playing))
        .build()

    companion object {
        private const val SYNC_INTERVAL_MS = 2_000L

        internal fun intent(context: Context): Intent = Intent(context, WebVideoPipActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
    }
}

/**
 * 浏览页与小窗页之间的进程内交接。只在主线程访问；同一时间只有一个网页视频小窗。
 */
internal object WebVideoPipBridge {
    interface Host {
        /** WebView 交出的全屏视图，小窗期间挂在小窗页。 */
        val view: View
        val aspectRatio: Rational?
        fun play()
        fun pause()
        fun probePlaying(result: (Boolean?) -> Unit)
        /** 用户关闭小窗：浏览页结束网页全屏。 */
        fun onClose()
        /** 用户展开小窗：浏览页把视图放回自己的全屏界面。 */
        fun onExpand()
    }

    private var pending: Host? = null
    private var activity: WebVideoPipActivity? = null

    fun start(context: Context, host: Host) {
        activity?.closeFromHost()
        pending = host
        context.startActivity(WebVideoPipActivity.intent(context))
    }

    fun attach(target: WebVideoPipActivity): Host? {
        val host = pending ?: return null
        pending = null
        activity = target
        return host
    }

    fun detach(target: WebVideoPipActivity) {
        if (activity === target) activity = null
    }

    /** 浏览页一侧结束会话时调用；尚未启动的请求一并作废。 */
    fun close() {
        pending = null
        activity?.closeFromHost()
        activity = null
    }
}
