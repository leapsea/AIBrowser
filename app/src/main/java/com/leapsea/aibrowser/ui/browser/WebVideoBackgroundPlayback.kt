package com.leapsea.aibrowser.ui.browser

import android.app.Activity
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import com.leapsea.aibrowser.domain.video.VideoPlaybackSettings
import com.leapsea.aibrowser.ui.video.VideoPlaybackRegistry
import com.leapsea.aibrowser.ui.video.WebVideoScripts
import com.leapsea.aibrowser.ui.video.WebVideoSessionPlayer

/**
 * 网页视频的熄屏 / 后台播放（H5 方案）。只在“熄屏 / 后台播放”开启时工作。
 *
 * 前台可见时每 [POLL_INTERVAL_MS] 探测一次当前 Tab 的主文档视频：开始播放即注册媒体会话，
 * 此时应用位于前台，系统允许服务转为前台并显示媒体通知。宿主停止可见时，如果视频仍在播放，
 * [keepsPlaying] 为 true，浏览页跳过“暂停 WebView、退出全屏”的常规处理，声音与画面状态得以保留；
 * 后台期间继续低频探测，只用于同步通知栏的进度与播放状态。
 * 通知栏的播放 / 暂停 / 倍速通过一次性脚本作用于同一个 video，不向页面暴露宿主对象。
 */
@OptIn(UnstableApi::class)
internal class WebVideoBackgroundPlayback(
    private val activity: Activity,
    private val settings: () -> VideoPlaybackSettings,
    /** 当前前台 Tab 的 ID 与 WebView；浏览器未就绪或正在恢复时返回 null。 */
    private val activeSource: () -> Pair<String, WebView>?,
) {
    private val handler = Handler(Looper.getMainLooper())
    private var session: Session? = null
    private var visible = false
    // 前台连续未播放的次数；达到阈值才释放会话，避免缓冲或切集的短暂停顿误关通知。
    private var idlePolls = 0

    val keepsPlaying: Boolean get() = session?.player?.isPlaying == true

    private val poll = Runnable { probe() }

    fun onHostResumed() {
        visible = true
        schedule(immediate = true)
    }

    /** 不可见后只有正在播放的会话需要继续探测；否则停止计时器，不在后台执行脚本。 */
    fun onHostStopped() {
        visible = false
        if (session == null) cancelPolling()
    }

    /** Tab 切换、导航或实例回收时，旧来源的会话立即结束，通知不能控制另一页面。 */
    fun onSourceReleased(tabId: String, source: WebView) {
        val current = session ?: return
        if (current.tabId == tabId && current.source === source) release()
    }

    fun onTabSelected(tabId: String) {
        if (session?.tabId != tabId) release()
    }

    fun destroy() {
        release()
        cancelPolling()
    }

    private fun probe() {
        if (!settings().backgroundPlayback) {
            release()
            return
        }
        val current = session
        val target = current?.let { it.tabId to it.source } ?: (if (visible) activeSource() else null)
        if (target == null) {
            schedule()
            return
        }
        val (tabId, source) = target
        source.evaluateJavascript(WebVideoScripts.PROBE) { raw ->
            val probe = WebVideoScripts.parseProbe(raw)
            val active = session
            when {
                // 会话已被替换或释放，迟到的结果直接丢弃。
                active != null && active.source !== source -> Unit
                probe == null -> onIdle(active)
                active == null && probe.playing && visible -> {
                    idlePolls = 0
                    start(tabId, source).player.sync(probe)
                }
                active != null -> {
                    active.player.sync(probe)
                    if (probe.playing) idlePolls = 0 else onIdle(active)
                }
            }
            schedule()
        }
    }

    private fun onIdle(active: Session?) {
        if (active == null || !visible) return
        idlePolls += 1
        if (idlePolls >= IDLE_POLLS_BEFORE_RELEASE) release()
    }

    private fun start(tabId: String, source: WebView): Session {
        val player = WebVideoSessionPlayer(Looper.getMainLooper(), object : WebVideoSessionPlayer.Control {
            override fun play() = source.evaluateJavascript(WebVideoScripts.PLAY, null)
            override fun pause() = source.evaluateJavascript(WebVideoScripts.PAUSE, null)
            override fun setSpeed(speed: Float) = source.evaluateJavascript(WebVideoScripts.setSpeed(speed), null)
            override fun stop() {
                source.evaluateJavascript(WebVideoScripts.PAUSE, null)
                release()
            }
        })
        val created = Session(tabId, source, player)
        session = created
        // 会话期间窗口隐藏也不让 Chromium 暂停视频；释放时撤销。
        (source as? BackgroundPlayableWebView)?.holdPlaying(this, true)
        val reopen = Intent(activity, activity.javaClass).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
        VideoPlaybackRegistry.start(activity, player, reopen)
        return created
    }

    private fun release() {
        val current = session ?: return
        session = null
        idlePolls = 0
        (current.source as? BackgroundPlayableWebView)?.holdPlaying(this, false)
        VideoPlaybackRegistry.stop(current.player)
        current.player.release()
        if (!visible) cancelPolling()
    }

    private fun schedule(immediate: Boolean = false) {
        if (!visible && session == null) return
        if (!settings().backgroundPlayback && session == null) return
        handler.removeCallbacks(poll)
        handler.postDelayed(poll, if (immediate) 0L else POLL_INTERVAL_MS)
    }

    private fun cancelPolling() {
        handler.removeCallbacks(poll)
    }

    private class Session(val tabId: String, val source: WebView, val player: WebVideoSessionPlayer)

    private companion object {
        const val POLL_INTERVAL_MS = 2_000L
        const val IDLE_POLLS_BEFORE_RELEASE = 3
    }
}
