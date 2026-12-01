package com.leapsea.aibrowser.ui.browser

import android.app.Activity
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Rational
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.PopupMenu
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.video.NativePlayableSourcePolicy
import com.leapsea.aibrowser.domain.video.VideoPlaybackSettings
import com.leapsea.aibrowser.domain.video.VideoSpeedPolicy
import com.leapsea.aibrowser.ui.video.NativeVideoLaunchRequest
import com.leapsea.aibrowser.ui.video.NativeVideoPlayerActivity
import com.leapsea.aibrowser.ui.video.PipPlayPauseActions
import com.leapsea.aibrowser.ui.video.WebVideoPipBridge
import com.leapsea.aibrowser.ui.video.WebVideoProbe
import com.leapsea.aibrowser.ui.video.WebVideoScripts
import java.util.Locale

/**
 * 接收 WebView 的标准全屏视图，不复制视频地址或重建网页播放器。会话只在宿主 Activity 内存中存在；
 * Tab 关闭、导航和实例回收都必须显式撤销。
 *
 * 播放器由设置“使用内置播放器”决定：
 * - 关闭：网站播放器模式，全屏画面不叠加任何宿主控件，只做横屏锁定与离开应用时的整体画中画。
 * - 开启：直链视频转交原生播放器；其他主文档视频使用内置网页播放器——隐藏网站控件，由宿主提供返回、
 *   倍速、小窗、播放 / 暂停与进度，点击显隐、播放中自动隐藏。跨域 iframe 等无法接管的视频退回网站播放器模式。
 * 内置网页播放器的“小窗”把全屏视图移到独立小窗页，浏览窗口保持可用；来源页被固定并显示占位。
 */
internal class WebVideoPresentationController(
    private val activity: Activity,
    private val browserContent: View,
    private val settings: () -> VideoPlaybackSettings,
    /** 读取网页所在 Profile 的 Cookie，供原生播放器按请求地址使用。 */
    private val cookieReader: (WebView) -> ((String) -> String?),
    private val activeTabId: () -> String?,
    private val selectTab: (String) -> Unit,
    /** 视频进入独立小窗时固定来源页（null 撤销），避免切换标签后被暂停或回收。 */
    private val pinSourceTab: (String?) -> Unit,
    private val isCurrentSource: (String, WebView) -> Boolean,
) {
    /** PENDING：内置播放器探测中，画面暂以黑色遮住，随后转为原生播放器、内置网页播放器或网站播放器。 */
    private enum class Mode { PENDING, SITE, BUILT_IN }

    private var session: FullscreenSession? = null
    private var pausedSource: WebView? = null
    private val handler = Handler(Looper.getMainLooper())
    private val windowController get() = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
    private val supportsPip get() = activity.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)
    private val placeholder: View? get() = activity.findViewById(R.id.web_video_pip_placeholder)

    // 浏览页整体进入画中画（离开应用时）只保留播放 / 暂停。
    private val playPause = PipPlayPauseActions(
        activity = activity,
        onPlay = { session?.let { runPlayback(it, play = true) } },
        onPause = { session?.let { runPlayback(it, play = false) } },
    ).also { it.register() }

    // 内置网页播放器的进度刷新：仅在浏览页内全屏、未进入画中画时运行。
    private val pollProgress = object : Runnable {
        override fun run() {
            val current = session ?: return
            if (current.mode != Mode.BUILT_IN || current.screen == null || activity.isInPictureInPictureMode) return
            current.source.evaluateJavascript(WebVideoScripts.PROBE) { raw ->
                if (session !== current) return@evaluateJavascript
                WebVideoScripts.parseProbe(raw)?.let { probe ->
                    current.probe = probe
                    current.playing = probe.playing
                    renderPlayer(current)
                }
            }
            handler.postDelayed(this, PROGRESS_INTERVAL_MS)
        }
    }

    private val autoHideChrome = Runnable { session?.let { setChromeVisible(it, visible = false) } }

    init {
        placeholder?.setOnClickListener { session?.takeIf { it.inPipWindow }?.let(::expandFromPipWindow) }
    }

    /**
     * 后台页、画中画中与已销毁窗口的请求及时收到拒绝回调。
     * Chromium 只有在自身未处于全屏时才会发起新请求，因此此时仍存在的会话一定是残留的（例如上次画中画被关闭、
     * 页面回调丢失）；直接清理旧会话并接受新请求，不能拒绝——否则之后所有全屏都会表现为“点了没反应”。
     */
    fun show(tabId: String, source: WebView, customView: View, callback: WebChromeClient.CustomViewCallback): Boolean {
        if (activity.isFinishing || activity.isDestroyed || activity.isInPictureInPictureMode || !isCurrentSource(tabId, source)) {
            // 被拒绝的全屏在页面上表现为“点了没反应”，记录拒绝原因便于排查。
            Log.w(TAG, "全屏请求被拒绝 pip=${activity.isInPictureInPictureMode} current=${isCurrentSource(tabId, source)}")
            callback.onCustomViewHidden()
            return false
        }
        if (session != null) {
            Log.w(TAG, "清理残留的全屏会话后接受新请求")
            // 旧回调属于 Chromium 已结束的全屏，再次通知可能误关新的全屏。
            hide(notifyPage = false, expandPip = false)
        }
        (customView.parent as? ViewGroup)?.removeView(customView)
        val current = FullscreenSession(tabId, source, customView, callback, activity.requestedOrientation)
        // 全屏期间浏览区隐藏并可能转为横屏，网页按新宽度重排后滚动位置会丢失；先记下进入前的位置。
        current.scrollX = source.scrollX
        current.scrollY = source.scrollY
        session = current
        if (settings().builtInPlayerEnabled) {
            // 内置播放器先探测再决定形态。全屏视图必须先挂到窗口上，Chromium 才能完整走完之后的退出流程，
            // 否则它会一直认为页面仍在全屏，之后再点全屏不会发出任何请求；探测期间用黑色遮住网页画面，
            // 直链转原生播放器时不会先闪一下网站播放器。
            attachScreen(current, Mode.PENDING)
            probeVideo(current, delayMs = 0L)
        } else {
            attachScreen(current, Mode.SITE)
            probeVideo(current, delayMs = PROBE_DELAY_MS)
        }
        return true
    }

    /** 浏览页内全屏：全屏视图铺满窗口，浏览内容与系统栏隐藏，退出时按进入前的状态恢复。 */
    private fun attachScreen(current: FullscreenSession, mode: Mode) {
        current.mode = mode
        val host = activity.layoutInflater.inflate(R.layout.browser_video_fullscreen, null) as FrameLayout
        val insets = ViewCompat.getRootWindowInsets(activity.window.decorView)
        val bars = listOf(WindowInsetsCompat.Type.statusBars(), WindowInsetsCompat.Type.navigationBars())
            .fold(0) { types, type -> if (insets?.isVisible(type) != false) types or type else types }
        val screen = ScreenState(host, browserContent.visibility, bars, windowController.systemBarsBehavior)
        current.screen = screen
        (current.customView.parent as? ViewGroup)?.removeView(current.customView)
        host.findViewById<FrameLayout>(R.id.web_video_surface).addView(
            current.customView,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
        )
        host.keepScreenOn = true
        when (mode) {
            Mode.BUILT_IN -> bindBuiltInPlayer(current, screen)
            Mode.PENDING -> host.findViewById<View>(R.id.web_video_surface).alpha = 0f
            Mode.SITE -> Unit
        }
        browserContent.visibility = View.GONE
        activity.findViewById<FrameLayout>(android.R.id.content).addView(host,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        host.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            if (session === current) updatePipParams()
        }
        hideSystemBars()
        if (mode != Mode.PENDING && current.probe != null) lockOrientation(current.probe)
        current.customView.requestFocus()
        updatePipParams()
    }

    /** 探测完成后把黑色占位转为最终形态：只揭开画面并按需绑定内置控件，不重建全屏视图。 */
    private fun resolvePending(current: FullscreenSession, mode: Mode) {
        val screen = current.screen ?: return
        current.mode = mode
        screen.host.findViewById<View>(R.id.web_video_surface).alpha = 1f
        if (mode == Mode.BUILT_IN) bindBuiltInPlayer(current, screen)
        if (!activity.isInPictureInPictureMode) lockOrientation(current.probe)
        updatePipParams()
    }

    /**
     * 内置网页播放器：隐藏网站控件后由宿主接管交互。整层接收点击用于显隐控件；
     * 控件避开缺口和系统栏，画面本身仍铺满窗口。
     */
    private fun bindBuiltInPlayer(current: FullscreenSession, screen: ScreenState) {
        val host = screen.host
        host.findViewById<View>(R.id.web_video_player).apply {
            visibility = View.VISIBLE
            setOnClickListener { setChromeVisible(current, visible = !current.chromeVisible) }
        }
        host.findViewById<TextView>(R.id.web_video_title).text =
            current.probe?.title?.ifBlank { null } ?: current.source.title.orEmpty()
        host.findViewById<View>(R.id.web_video_exit).setOnClickListener { hide() }
        host.findViewById<View>(R.id.web_video_pip).apply {
            visibility = if (supportsPip) View.VISIBLE else View.GONE
            setOnClickListener { moveToPipWindow(current) }
        }
        host.findViewById<Button>(R.id.web_video_speed).setOnClickListener { showSpeedMenu(current, it) }
        host.findViewById<View>(R.id.web_video_play_pause).setOnClickListener {
            runPlayback(current, play = !current.playing)
            renderPlayer(current)
            scheduleChromeHide(current)
        }
        host.findViewById<SeekBar>(R.id.web_video_seek).setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar, progress: Int, fromUser: Boolean) {
                if (fromUser) host.findViewById<TextView>(R.id.web_video_position).text = formatTime(seekTarget(current, progress))
            }

            override fun onStartTrackingTouch(seekBar: SeekBar) {
                current.seeking = true
                handler.removeCallbacks(autoHideChrome)
            }

            override fun onStopTrackingTouch(seekBar: SeekBar) {
                current.seeking = false
                current.source.evaluateJavascript(WebVideoScripts.seekTo(seekTarget(current, seekBar.progress)), null)
                scheduleChromeHide(current)
            }
        })
        val chrome = host.findViewById<View>(R.id.web_video_chrome)
        ViewCompat.setOnApplyWindowInsetsListener(chrome) { view, applied ->
            val safe = applied.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom)
            applied
        }
        ViewCompat.requestApplyInsets(chrome)
        current.source.evaluateJavascript(WebVideoScripts.HIDE_PAGE_CONTROLS, null)
        renderPlayer(current)
        setChromeVisible(current, visible = true)
        handler.removeCallbacks(pollProgress)
        handler.post(pollProgress)
    }

    /** 收起浏览页内全屏并恢复浏览界面；全屏视图本身交给调用方处理（结束或移到小窗）。 */
    private fun detachScreen(current: FullscreenSession) {
        val screen = current.screen ?: return
        current.screen = null
        handler.removeCallbacks(pollProgress)
        handler.removeCallbacks(autoHideChrome)
        screen.host.keepScreenOn = false
        (screen.host.parent as? ViewGroup)?.removeView(screen.host)
        screen.host.findViewById<FrameLayout>(R.id.web_video_surface).removeAllViews()
        activity.requestedOrientation = current.requestedOrientation
        browserContent.visibility = screen.contentVisibility
        windowController.systemBarsBehavior = screen.barsBehavior
        windowController.hide(WindowInsetsCompat.Type.systemBars())
        if (screen.visibleBars != 0) windowController.show(screen.visibleBars)
        ViewCompat.requestApplyInsets(browserContent)
        // 旧的自动进入资格必须撤销，普通网页不能沿用上一段视频的 PiP 参数。
        if (supportsPip && Build.VERSION.SDK_INT >= 31) {
            runCatching { activity.setPictureInPictureParams(PictureInPictureParams.Builder().setAutoEnterEnabled(false).build()) }
        }
    }

    /** 页面自行退出时无需再次通知 Chromium；宿主退出先清空会话，允许同步回调重入。 */
    fun hide(notifyPage: Boolean = true, expandPip: Boolean = true): Boolean {
        val previous = session ?: return false
        session = null
        // 网页在整体小窗中结束全屏时回到原浏览器窗口，避免把地址栏压缩在视频小窗里。
        if (expandPip && activity.isInPictureInPictureMode && !activity.isFinishing && !activity.isDestroyed) {
            runCatching {
                activity.startActivity(Intent(activity, activity.javaClass).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }
        }
        detachScreen(previous)
        if (previous.inPipWindow) leavePipWindow(previous, closeWindow = true)
        // 内置网页播放器隐藏过网站控件，结束时恢复，网页内联播放回到网站原样。
        if (previous.mode == Mode.BUILT_IN) previous.source.evaluateJavascript(WebVideoScripts.SHOW_PAGE_CONTROLS, null)
        if (notifyPage) previous.callback.onCustomViewHidden()
        restoreScroll(previous)
        return true
    }

    /**
     * 退出全屏后把网页滚回进入前的位置。转回竖屏、浏览区恢复后网页会再重排，重排时机随旋转动画而定，
     * 因此在下一帧和两个延时点各还原一次；只在退出后的不到 1 秒内生效，不影响之后的正常滚动。
     */
    private fun restoreScroll(previous: FullscreenSession) {
        val source = previous.source
        val targetX = previous.scrollX
        val targetY = previous.scrollY
        if (targetX == 0 && targetY == 0) return
        val restore = Runnable {
            if (session != null || source.parent == null) return@Runnable
            if (source.scrollX != targetX || source.scrollY != targetY) source.scrollTo(targetX, targetY)
        }
        source.post(restore)
        SCROLL_RESTORE_DELAYS_MS.forEach { source.postDelayed(restore, it) }
    }

    /** Tab ID 相同也可能已更换渲染实例，旧实例的迟到 hide 不能关闭新播放器。 */
    fun hideForSource(tabId: String, source: WebView, notifyPage: Boolean = true) {
        if (session?.let { it.tabId == tabId && it.source === source } == true) hide(notifyPage)
    }

    /** 独立小窗中的视频不随标签切换结束，只更新来源页的占位；浏览页内全屏切走即退出。 */
    fun onTabSelected(tabId: String) {
        val current = session ?: return
        if (current.inPipWindow) renderPlaceholder() else if (current.tabId != tabId) hide()
    }

    /**
     * 内置网页播放器的“小窗”：全屏视图移到独立小窗页，浏览窗口恢复。来源 WebView 在浏览器不可见时
     * 仍保持播放，来源页被固定，切换标签不会触发 onPause 或回收。
     */
    private fun moveToPipWindow(current: FullscreenSession) {
        if (!supportsPip || session !== current || current.inPipWindow) return
        detachScreen(current)
        current.inPipWindow = true
        pinSourceTab(current.tabId)
        (current.source as? BackgroundPlayableWebView)?.holdPlaying(this, true)
        renderPlaceholder()
        WebVideoPipBridge.start(activity, object : WebVideoPipBridge.Host {
            override val view: View get() = current.customView
            override val aspectRatio: Rational? get() = current.probe?.let(::aspectRatioOf)
            override fun play() = runPlayback(current, play = true)
            override fun pause() = runPlayback(current, play = false)
            override fun probePlaying(result: (Boolean?) -> Unit) {
                current.source.evaluateJavascript(WebVideoScripts.PROBE) { raw ->
                    result(WebVideoScripts.parseProbe(raw)?.playing)
                }
            }
            override fun onClose() {
                if (session === current) hide(notifyPage = true, expandPip = false)
            }
            override fun onExpand() {
                if (session === current) expandFromPipWindow(current)
            }
        })
    }

    /** 小窗展开或点击占位：回到来源页并恢复浏览页内全屏。 */
    private fun expandFromPipWindow(current: FullscreenSession) {
        leavePipWindow(current, closeWindow = true)
        if (activeTabId() != current.tabId) selectTab(current.tabId)
        if (session !== current) return
        attachScreen(current, current.mode)
        runCatching {
            activity.startActivity(Intent(activity, activity.javaClass).addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
        }
    }

    private fun leavePipWindow(current: FullscreenSession, closeWindow: Boolean) {
        if (!current.inPipWindow) return
        current.inPipWindow = false
        if (closeWindow) WebVideoPipBridge.close()
        pinSourceTab(null)
        (current.source as? BackgroundPlayableWebView)?.holdPlaying(this, false)
        renderPlaceholder()
    }

    /** 占位只覆盖来源页：其他标签照常浏览，回到来源页时提示视频正在小窗中。 */
    private fun renderPlaceholder() {
        val current = session
        placeholder?.visibility =
            if (current != null && current.inPipWindow && activeTabId() == current.tabId) View.VISIBLE else View.GONE
    }

    /** 真正不可见时通知来源 WebView 暂停；进入 PiP 的 onPause 与独立小窗播放都不走此路径。 */
    fun onHostStopped() {
        val current = session ?: return
        if (current.inPipWindow) return
        pausedSource = current.source
        current.source.onPause()
        // 熄屏时 PiP 也会停止可见，保留视图以便亮屏后续播，不把浏览器工具栏塞进小窗。
        if (!activity.isInPictureInPictureMode) hide(expandPip = false)
    }

    /** 只恢复本控制器暂停的来源，不调用全局 resumeTimers 干扰其他 Tab 的自动化。 */
    fun onHostStarted() {
        val source = pausedSource ?: return
        pausedSource = null
        source.onResume()
    }

    /** 回收中的 WebView 不得进入后续恢复回调；失效渲染器只执行本地清理。 */
    fun onWebViewReleased(tabId: String, source: WebView, rendererGone: Boolean) {
        if (pausedSource === source) pausedSource = null
        hideForSource(tabId, source, notifyPage = !rendererGone)
    }

    /** 控制器随 Activity 销毁，暂停实例不跨窗口重建保留。 */
    fun destroy() {
        hide(expandPip = false)
        pausedSource = null
        handler.removeCallbacksAndMessages(null)
        playPause.unregister()
    }

    /** 整体画中画期间只保留画面与系统小窗的播放 / 暂停，返回大窗后恢复内置控件与进度刷新。 */
    fun onPipModeChanged(inPip: Boolean) {
        val current = session ?: return
        val screen = current.screen ?: return
        // 离开画中画时窗口已不可见，说明用户关闭了小窗而不是展开：结束网页全屏，回到应用时显示原网页。
        val visible = (activity as? LifecycleOwner)?.lifecycle?.currentState?.isAtLeast(Lifecycle.State.STARTED) != false
        if (!inPip && !visible) {
            hide(expandPip = false)
            return
        }
        screen.host.keepScreenOn = !inPip
        if (current.mode == Mode.BUILT_IN) {
            screen.host.findViewById<View>(R.id.web_video_player).visibility = if (inPip) View.GONE else View.VISIBLE
            handler.removeCallbacks(pollProgress)
            if (!inPip) {
                handler.post(pollProgress)
                setChromeVisible(current, visible = true)
            }
        }
        if (!inPip) hideSystemBars()
    }

    fun onConfigurationChanged() {
        val screen = session?.screen ?: return
        if (!activity.isInPictureInPictureMode) hideSystemBars()
        screen.host.post { updatePipParams() }
    }

    /** Android 12 以下没有 autoEnter：用户离开应用时由宿主 Activity 转发，按设置整体进入小窗。 */
    fun onUserLeaveHint() {
        val current = session ?: return
        if (Build.VERSION.SDK_INT >= 31 || current.screen == null || !settings().autoPictureInPicture) return
        if (!supportsPip || activity.isFinishing || activity.isInPictureInPictureMode) return
        runCatching { activity.enterPictureInPictureMode(pipParams(current)) }
    }

    /**
     * 读取一次目标视频，据此决定播放器形态与屏幕方向：
     * - 内置播放器开启：直链转交原生播放器；主文档中找到视频则使用内置网页播放器，否则（跨域 iframe）用网站播放器。
     * - 系统关闭自动旋转时，横向视频全屏后仍停留在竖屏、只占屏幕中间一条。竖向视频保持竖屏，
     *   横向或无法读取时按横屏锁定；SENSOR_LANDSCAPE 不受系统旋转锁限制，退出时恢复。
     * 已展示网页全屏时稍后读取：Chromium 在展示全屏视图后才写入 fullscreenElement。
     */
    private fun probeVideo(current: FullscreenSession, delayMs: Long) {
        browserContent.postDelayed({
            if (session !== current) return@postDelayed
            current.source.evaluateJavascript(WebVideoScripts.PROBE) { raw ->
                if (session !== current) return@evaluateJavascript
                val probe = WebVideoScripts.parseProbe(raw)
                current.probe = probe
                probe?.let { current.playing = it.playing }
                val builtIn = settings().builtInPlayerEnabled
                if (probe != null && builtIn && NativePlayableSourcePolicy.isPlayable(probe.src)) {
                    openNativePlayer(current, probe)
                    return@evaluateJavascript
                }
                if (current.mode == Mode.PENDING) {
                    resolvePending(current, if (builtIn && probe != null) Mode.BUILT_IN else Mode.SITE)
                    return@evaluateJavascript
                }
                if (current.screen != null && !activity.isInPictureInPictureMode) lockOrientation(probe)
                updatePipParams()
            }
        }, delayMs)
    }

    private fun lockOrientation(probe: WebVideoProbe?) {
        if (probe?.isPortrait != true) activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    /** 播放中显示片刻后自动隐藏；暂停时保持显示，便于继续操作。 */
    private fun setChromeVisible(current: FullscreenSession, visible: Boolean) {
        val chrome = current.screen?.host?.findViewById<View>(R.id.web_video_chrome) ?: return
        current.chromeVisible = visible
        handler.removeCallbacks(autoHideChrome)
        chrome.animate().cancel()
        if (visible) {
            chrome.visibility = View.VISIBLE
            chrome.animate().alpha(1f).setDuration(CHROME_FADE_MS).start()
            scheduleChromeHide(current)
        } else {
            chrome.animate().alpha(0f).setDuration(CHROME_FADE_MS)
                .withEndAction { if (!current.chromeVisible) chrome.visibility = View.GONE }
                .start()
        }
    }

    private fun scheduleChromeHide(current: FullscreenSession) {
        handler.removeCallbacks(autoHideChrome)
        if (current.chromeVisible && current.playing && !current.seeking) handler.postDelayed(autoHideChrome, CHROME_HIDE_DELAY_MS)
    }

    private fun renderPlayer(current: FullscreenSession) {
        val host = current.screen?.host ?: return
        val probe = current.probe
        host.findViewById<ImageButton>(R.id.web_video_play_pause).apply {
            setImageResource(if (current.playing) R.drawable.ic_pause else R.drawable.ic_play)
            contentDescription = activity.getString(if (current.playing) R.string.web_video_pause else R.string.web_video_play)
        }
        host.findViewById<Button>(R.id.web_video_speed).apply {
            visibility = if (settings().speedControlEnabled) View.VISIBLE else View.GONE
            text = VideoSpeedPolicy.label(VideoSpeedPolicy.nearest(current.speed ?: probe?.speed ?: VideoSpeedPolicy.NORMAL))
        }
        val duration = probe?.durationMs ?: 0L
        host.findViewById<TextView>(R.id.web_video_duration).text = if (duration > 0) formatTime(duration) else "--:--"
        if (current.seeking) return
        val position = probe?.positionMs ?: 0L
        host.findViewById<TextView>(R.id.web_video_position).text = formatTime(position)
        host.findViewById<SeekBar>(R.id.web_video_seek).apply {
            // 直播等无时长的视频不可拖动。
            isEnabled = duration > 0
            progress = if (duration > 0) (position * SEEK_MAX / duration).toInt().coerceIn(0, SEEK_MAX) else 0
        }
    }

    private fun seekTarget(current: FullscreenSession, progress: Int): Long =
        (current.probe?.durationMs ?: 0L) * progress / SEEK_MAX

    /** 倍速档位超过网站自带的 2x；选择后由脚本持续守住，网站改回时自动恢复。 */
    private fun showSpeedMenu(current: FullscreenSession, anchor: View) {
        handler.removeCallbacks(autoHideChrome)
        val selected = VideoSpeedPolicy.nearest(current.speed ?: current.probe?.speed ?: VideoSpeedPolicy.NORMAL)
        PopupMenu(activity, anchor).apply {
            VideoSpeedPolicy.SPEEDS.forEachIndexed { index, speed ->
                menu.add(0, index, index, VideoSpeedPolicy.label(speed)).isChecked = speed == selected
            }
            menu.setGroupCheckable(0, true, true)
            setOnMenuItemClickListener { item ->
                val speed = VideoSpeedPolicy.SPEEDS[item.itemId]
                current.source.evaluateJavascript(WebVideoScripts.setSpeed(speed)) { applied ->
                    if (session !== current) return@evaluateJavascript
                    if (applied == "true") {
                        current.speed = speed
                        renderPlayer(current)
                    } else {
                        Toast.makeText(activity, R.string.video_speed_unavailable, Toast.LENGTH_SHORT).show()
                    }
                }
                true
            }
            setOnDismissListener { scheduleChromeHide(current) }
        }.show()
    }

    /**
     * 转到原生播放器：从网页当前进度与倍速继续。网页视频被暂停并锁住，原生播放器结束时才解锁，
     * 网页与原生播放器不会两路同时播放。启动参数在进程内交接，Cookie 由原生播放器按请求地址读取。
     */
    private fun openNativePlayer(current: FullscreenSession, probe: WebVideoProbe) {
        val source = current.source
        val request = NativeVideoLaunchRequest(
            url = probe.src,
            title = probe.title.ifBlank { source.title.orEmpty() },
            pageUrl = source.url,
            userAgent = source.settings.userAgentString,
            startPositionMs = probe.positionMs,
            speed = VideoSpeedPolicy.nearest(current.speed ?: probe.speed),
            // 网页里已知视频宽高，播放器创建时即可确定方向，不必等首帧解码后再旋转。
            landscape = if (probe.width > 0 && probe.height > 0) !probe.isPortrait else null,
            cookieFor = cookieReader(source),
            onClosed = { runCatching { source.evaluateJavascript(WebVideoScripts.RELEASE_HANDOFF, null) } },
        )
        source.evaluateJavascript(WebVideoScripts.HANDOFF_PAUSE, null)
        hide()
        // 兜底：确保网页文档也退出全屏，之后再点全屏能重新发起请求。
        source.evaluateJavascript(WebVideoScripts.EXIT_FULLSCREEN, null)
        NativeVideoPlayerActivity.start(activity, request)
    }

    private fun runPlayback(current: FullscreenSession, play: Boolean) {
        current.playing = play
        current.source.evaluateJavascript(if (play) WebVideoScripts.PLAY else WebVideoScripts.PAUSE, null)
        updatePipParams()
    }

    private fun hideSystemBars() {
        windowController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        windowController.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun updatePipParams() {
        val current = session ?: return
        if (current.screen == null || !supportsPip) return
        // 小窗自身的屏幕坐标不能覆盖大窗的过渡区域，回到大窗后再重新采样。
        val params = if (!activity.isInPictureInPictureMode) {
            pipParams(current)
        } else {
            PictureInPictureParams.Builder().setActions(playPause.actions(current.playing)).build()
        }
        runCatching { activity.setPictureInPictureParams(params) }
    }

    /** 使用视频（或全屏视口）的比例和可见区域过渡；不从网页提取视频 URL 或跨域 DOM。 */
    private fun pipParams(current: FullscreenSession): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        val host = current.screen?.host
        if (host != null && host.width > 0 && host.height > 0) {
            builder.setAspectRatio(current.probe?.let(::aspectRatioOf) ?: clampAspect(host.width, host.height))
            val bounds = Rect()
            if (host.getGlobalVisibleRect(bounds)) builder.setSourceRectHint(bounds)
        }
        builder.setActions(playPause.actions(current.playing))
        if (Build.VERSION.SDK_INT >= 31) {
            // 浏览页内全屏期间按设置允许离开应用时自动进入小窗；退出全屏时 detachScreen 会撤销。
            builder.setAutoEnterEnabled(settings().autoPictureInPicture)
            // 网站播放器模式的画面可能含网页控件，关闭无缝缩放避免过渡时控件被截断。
            builder.setSeamlessResizeEnabled(false)
        }
        return builder.build()
    }

    private fun aspectRatioOf(probe: WebVideoProbe): Rational? =
        if (probe.width > 0 && probe.height > 0) clampAspect(probe.width, probe.height) else null

    private fun clampAspect(width: Int, height: Int): Rational {
        val ratio = width.toDouble() / height
        return when {
            ratio > MAX_ASPECT_RATIO -> Rational(MAX_ASPECT_NUMERATOR, MAX_ASPECT_DENOMINATOR)
            ratio < MIN_ASPECT_RATIO -> Rational(MAX_ASPECT_DENOMINATOR, MAX_ASPECT_NUMERATOR)
            else -> Rational(width, height)
        }
    }

    private fun formatTime(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val hours = total / 3600
        val minutes = total % 3600 / 60
        val seconds = total % 60
        return if (hours > 0) {
            String.format(Locale.ROOT, "%d:%02d:%02d", hours, minutes, seconds)
        } else {
            String.format(Locale.ROOT, "%02d:%02d", minutes, seconds)
        }
    }

    private class FullscreenSession(
        val tabId: String,
        val source: WebView,
        val customView: View,
        val callback: WebChromeClient.CustomViewCallback,
        val requestedOrientation: Int,
    ) {
        var mode = Mode.SITE
        /** 浏览页内全屏的界面；null 表示视图在独立小窗中、尚未展示或已结束。 */
        var screen: ScreenState? = null
        var inPipWindow = false
        /** 最近一次探测结果；null 表示尚未读取或主文档中找不到视频。 */
        var probe: WebVideoProbe? = null
        /** 用户在宿主菜单中选择的倍速，优先于探测值回显。 */
        var speed: Float? = null
        /** 播放状态：宿主指令先行更新，随后以探测结果校正。 */
        var playing = true
        var chromeVisible = false
        var seeking = false
        /** 进入全屏前网页的滚动位置（像素），退出时还原。 */
        var scrollX = 0
        var scrollY = 0
    }

    private class ScreenState(
        val host: FrameLayout,
        val contentVisibility: Int,
        val visibleBars: Int,
        val barsBehavior: Int,
    )

    private companion object {
        const val TAG = "AIBrowserVideo"
        // Android PiP 的标准宽高比区间为 1:2.39 到 2.39:1。
        const val MAX_ASPECT_NUMERATOR = 239
        const val MAX_ASPECT_DENOMINATOR = 100
        const val MAX_ASPECT_RATIO = MAX_ASPECT_NUMERATOR * 1.0 / MAX_ASPECT_DENOMINATOR
        const val MIN_ASPECT_RATIO = 1.0 / MAX_ASPECT_RATIO
        const val PROBE_DELAY_MS = 200L
        const val PROGRESS_INTERVAL_MS = 500L
        const val CHROME_HIDE_DELAY_MS = 3_000L
        const val CHROME_FADE_MS = 200L
        const val SEEK_MAX = 1000
        val SCROLL_RESTORE_DELAYS_MS = longArrayOf(400L, 900L)
    }
}
