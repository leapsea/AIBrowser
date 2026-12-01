package com.leapsea.aibrowser.data.download.tasks

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.core.AppLogger

/**
 * 下载终态通知：任务完成或失败时提醒一次，点按回到下载管理页的对应分类。
 *
 * 只展示用户可见的文件名，不携带 URL、目标 URI 或错误原文；
 * Worker 位于数据层，因此以类名字符串指向下载页，避免反向依赖 UI 包。
 */
internal object DownloadResultNotifier {
    // 独立渠道：用户可在系统设置中单独关闭下载提醒，而不影响自动化托管通知。
    private const val CHANNEL_ID = "download_results"
    // 与 DownloadManagementActivity.EXTRA_INITIAL_FILTER 保持一致，契约测试锁定两端取值。
    const val EXTRA_INITIAL_FILTER = "download_initial_filter"
    const val DOWNLOAD_ACTIVITY_CLASS = "com.leapsea.aibrowser.ui.downloads.DownloadManagementActivity"
    // 取值即 DownloadFilter 枚举名；下载页对无效值回退默认分类，不会崩溃。
    private const val FILTER_COMPLETED = "COMPLETED"
    private const val FILTER_FAILED = "FAILED"

    /** 完成通知点击进入“已完成”分类，用户可直接打开或分享文件。 */
    fun notifyCompleted(context: Context, taskId: String, displayName: String) =
        post(context, taskId, R.string.download_notification_completed_title, displayName, FILTER_COMPLETED)

    /** 失败通知点击进入“失败”分类，原因与重试入口都在列表行内。 */
    fun notifyFailed(context: Context, taskId: String, displayName: String) =
        post(context, taskId, R.string.download_notification_failed_title, displayName, FILTER_FAILED)

    /** 未授权通知或系统服务异常都只记录日志，不能影响下载终态的落库结果。 */
    private fun post(context: Context, taskId: String, titleRes: Int, displayName: String, filter: String) {
        runCatching {
            // Android 13 以下无需运行时授权；13+ 未授权时直接跳过，不触发系统拦截日志。
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
            ) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            ensureChannel(context, manager)
            val open = Intent().setClassName(context, DOWNLOAD_ACTIVITY_CLASS)
                .putExtra(EXTRA_INITIAL_FILTER, filter)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            // 每个任务独立 requestCode，多个通知的点击目标互不覆盖。
            val pending = PendingIntent.getActivity(
                context,
                taskId.hashCode(),
                open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            // 标题表达结果，正文只放文件名；副标题提示点击去向。
            val notification = Notification.Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_download)
                .setContentTitle(context.getString(titleRes))
                .setContentText(displayName)
                .setSubText(context.getString(R.string.download_notification_open_hint))
                .setContentIntent(pending)
                .setAutoCancel(true)
                .setCategory(Notification.CATEGORY_STATUS)
                .build()
            manager.notify(taskId.hashCode(), notification)
        }.onFailure { AppLogger.info("Download result notification skipped: ${it.javaClass.simpleName}") }
    }

    /** 渠道已存在时不重复创建，保留用户在系统设置中调整过的重要性。 */
    private fun ensureChannel(context: Context, manager: NotificationManager) {
        if (manager.getNotificationChannel(CHANNEL_ID) != null) return
        manager.createNotificationChannel(
            NotificationChannel(
                CHANNEL_ID,
                context.getString(R.string.download_notification_channel_name),
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply { description = context.getString(R.string.download_notification_channel_description) },
        )
    }
}
