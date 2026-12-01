package com.leapsea.aibrowser.ui.video

import android.app.Activity
import android.app.PendingIntent
import android.app.RemoteAction
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.drawable.Icon
import androidx.core.content.ContextCompat
import com.leapsea.aibrowser.R

/**
 * 画中画小窗中唯一的宿主动作：播放 / 暂停。
 *
 * 系统小窗按 [RemoteAction] 绘制按钮，点击经本应用内的非导出广播回到宿主页面；
 * 广播 action 带页面类名，同一进程中的多个小窗页面互不串扰。
 */
internal class PipPlayPauseActions(
    private val activity: Activity,
    private val onPlay: () -> Unit,
    private val onPause: () -> Unit,
) {
    private val action = "${activity.packageName}.pip.${activity.javaClass.simpleName}"
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.getBooleanExtra(EXTRA_PLAY, false)) onPlay() else onPause()
        }
    }

    fun register() {
        if (registered) return
        ContextCompat.registerReceiver(activity, receiver, IntentFilter(action), ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
    }

    fun unregister() {
        if (!registered) return
        runCatching { activity.unregisterReceiver(receiver) }
        registered = false
    }

    /** 正在播放时显示“暂停”，否则显示“播放”。 */
    fun actions(playing: Boolean): List<RemoteAction> {
        val title = activity.getString(if (playing) R.string.video_pip_pause else R.string.video_pip_play)
        val intent = Intent(action).setPackage(activity.packageName).putExtra(EXTRA_PLAY, !playing)
        val pending = PendingIntent.getBroadcast(
            activity,
            if (playing) REQUEST_PAUSE else REQUEST_PLAY,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val icon = Icon.createWithResource(activity, if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        return listOf(RemoteAction(icon, title, title, pending))
    }

    private companion object {
        const val EXTRA_PLAY = "play"
        const val REQUEST_PLAY = 1
        const val REQUEST_PAUSE = 2
    }
}
