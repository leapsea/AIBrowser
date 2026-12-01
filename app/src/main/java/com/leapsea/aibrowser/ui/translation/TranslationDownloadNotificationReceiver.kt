package com.leapsea.aibrowser.ui.translation

import android.app.DownloadManager
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.ui.settings.SettingsActivity

/**
 * 将系统下载通知的用户点击交给翻译模型管理页。
 *
 * 普通文件走应用内下载器，只有 ML Kit 模型委托系统下载管理器。
 * Manifest 的系统签名权限校验发送方；本接收器不发起、重试或取消下载。
 */
class TranslationDownloadNotificationReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != DownloadManager.ACTION_NOTIFICATION_CLICKED) return
        val downloadIds = intent.getLongArrayExtra(DownloadManager.EXTRA_NOTIFICATION_CLICK_DOWNLOAD_IDS)
            ?: return
        if (downloadIds.isEmpty() || downloadIds.any { it <= 0L }) return

        // 在系统点击广播的处理窗口内直接导航，不经服务或异步回调延迟页面启动。
        val destination = SettingsActivity.translationSettingsIntent(context).addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT,
        )
        try {
            context.startActivity(destination)
            AppLogger.info("已请求打开翻译模型下载页面")
        } catch (error: ActivityNotFoundException) {
            AppLogger.error("翻译模型下载页面不可用", error)
        } catch (error: SecurityException) {
            AppLogger.error("系统拒绝打开翻译模型下载页面", error)
        }
    }
}
