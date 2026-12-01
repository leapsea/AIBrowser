package com.leapsea.aibrowser.data.autobrowse

import com.leapsea.aibrowser.domain.autobrowse.TopicReplyHistory
import java.net.URI

/**
 * 进程级红包回复历史：不使用 SharedPreferences、数据库或文件。
 *
 * repliedUrls 只包含服务端已确认成功的主题；inFlightUrls 阻止异步 POST 期间
 * 同一 URL 被并发提交。不确定结果保留占位，直到进程结束，优先避免重复回帖。
 */
class InMemoryTopicReplyHistory : TopicReplyHistory {
    private val lock = Any()
    private val repliedUrls = linkedSetOf<String>()
    private val inFlightUrls = linkedSetOf<String>()

    override fun tryBegin(topicUrl: String): Boolean = synchronized(lock) {
        val key = normalizedTopicUrl(topicUrl) ?: return@synchronized false
        if (key in repliedUrls || key in inFlightUrls) return@synchronized false
        inFlightUrls += key
        true
    }

    override fun markReplied(topicUrl: String) = synchronized(lock) {
        val key = normalizedTopicUrl(topicUrl) ?: return@synchronized
        inFlightUrls -= key
        repliedUrls += key
    }

    override fun markFailed(topicUrl: String) = synchronized(lock) {
        normalizedTopicUrl(topicUrl)?.let(inFlightUrls::remove)
        Unit
    }

    /** 主题 URL 的 query/fragment 不参与身份，避免追踪参数导致重复回复。 */
    private fun normalizedTopicUrl(rawUrl: String): String? = runCatching {
        val uri = URI(rawUrl.trim())
        val scheme = uri.scheme?.lowercase().orEmpty()
        val host = uri.host?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val normalizedPath = uri.path.orEmpty().trimEnd('/').ifEmpty { "/" }
        URI(scheme, null, host, uri.port, normalizedPath, null, null).toASCIIString()
    }.getOrNull()
}
