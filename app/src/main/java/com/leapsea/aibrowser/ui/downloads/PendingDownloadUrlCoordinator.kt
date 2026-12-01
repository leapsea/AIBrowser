package com.leapsea.aibrowser.ui.downloads

import android.content.Context
import android.content.Intent
import android.widget.Toast
import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.download.DownloadFileNamePolicy
import com.leapsea.aibrowser.domain.download.DownloadUrlPolicy
import com.leapsea.aibrowser.domain.download.DownloadUse
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap

/**
 * WebView 与下载页同属 :web 进程，令牌避免把 URL 和响应文件名放进 Intent。
 * 消费操作是一次性的；进程重启后自然失效，下载页会显示空输入框。
 */
object PendingDownloadUrlCoordinator {
    private val values = ConcurrentHashMap<String, PendingDownloadDraft>()
    private val random = SecureRandom()

    fun put(
        url: String,
        displayName: String? = null,
        requestHeaders: Map<String, String> = emptyMap(),
    ): String {
        // 18 字节随机值避免可预测令牌把其他待提交 URL 错配给当前页面。
        val bytes = ByteArray(18).also(random::nextBytes)
        val token = bytes.joinToString("") { "%02x".format(it) }
        values[token] = PendingDownloadDraft(url, displayName.orEmpty(), requestHeaders.toMap())
        return token
    }

    fun consume(token: String?): PendingDownloadDraft? = token?.let(values::remove)

    /**
     * 浏览器内各工具（网络日志、资源嗅探）把一个资源交给下载器的统一入口：
     * 校验应用内下载的 URL 约束、生成建议文件名，再以一次性令牌打开下载管理页。
     * URL 不满足约束时提示并返回 false，不打开下载页。
     */
    fun launch(context: Context, url: String, requestHeaders: Map<String, String>): Boolean {
        val uri = runCatching { DownloadUrlPolicy.requireFor(DownloadUse.IN_APP, url) }.getOrElse {
            Toast.makeText(context, R.string.download_invalid_link, Toast.LENGTH_SHORT).show()
            return false
        }
        val token = put(
            url = uri.toString(),
            displayName = DownloadFileNamePolicy.suggest(null, uri, null),
            requestHeaders = requestHeaders,
        )
        context.startActivity(
            Intent(context, DownloadManagementActivity::class.java)
                .putExtra(DownloadManagementActivity.EXTRA_PENDING_URL_TOKEN, token),
        )
        return true
    }
}

/** 文件名只是可编辑建议，最终仍需由下载页进行长度与路径边界校验。 */
data class PendingDownloadDraft(
    val url: String,
    val displayName: String,
    /** 只在 :web 进程的一次性草稿中流转，Intent 始终只携带随机令牌。 */
    val requestHeaders: Map<String, String> = emptyMap(),
)
