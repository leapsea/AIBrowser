package com.leapsea.aibrowser.data.networkrequests

import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRecord
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestBlock
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRepository
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestUrlPolicy
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceTypeClassifier
import java.util.concurrent.atomic.AtomicLong

/**
 * 仅保留进程内的有界请求历史，不把 Header、Cookie 或正文写入磁盘。
 *
 * 该实现保留给不需要正文的轻量调用方和单元测试；全局审计使用文件缓存实现。
 * 两种实现共用 Repository 查询边界，避免 UI 依赖具体存储类型。
 */
class InMemoryNetworkRequestRepository(
    private val maxRequestsPerTab: Int = DEFAULT_MAX_REQUESTS_PER_TAB,
) : NetworkRequestRepository {
    private val lock = Any()
    private val nextId = AtomicLong()
    private val recordsByTab = mutableMapOf<String, MutableList<NetworkRequestRecord>>()

    init {
        require(maxRequestsPerTab > 0)
    }

    override fun beginPage(tabId: String, url: String) {
        synchronized(lock) {
            recordsByTab.remove(tabId)
            addLocked(tabId, url, "GET", true)
        }
    }

    override fun record(
        tabId: String,
        url: String,
        method: String,
        mainFrame: Boolean,
        mediaTypeHint: String?,
        resourceTypeHint: com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType?,
        requestHeaders: Map<String, String>,
        blockedBy: NetworkRequestBlock?,
    ): Long? = synchronized(lock) {
        addLocked(tabId, url, method, mainFrame, mediaTypeHint, resourceTypeHint, blockedBy)
    }

    override fun list(tabId: String): List<NetworkRequestRecord> = synchronized(lock) {
        recordsByTab[tabId]?.toList().orEmpty()
    }

    override fun find(tabId: String, requestId: Long): NetworkRequestRecord? = synchronized(lock) {
        recordsByTab[tabId]?.firstOrNull { it.id == requestId }
    }

    // 该轻量实现明确不提供正文，调用方必须将 null 视为本地缓存不可用。
    override fun clear(tabId: String) {
        synchronized(lock) { recordsByTab.remove(tabId) }
    }

    private fun addLocked(
        tabId: String,
        url: String,
        method: String,
        mainFrame: Boolean,
        mediaTypeHint: String? = null,
        resourceTypeHint: com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType? = null,
        blockedBy: NetworkRequestBlock? = null,
    ): Long? {
        if (tabId.isBlank()) return null
        val recordedUrl = NetworkRequestUrlPolicy.normalizeForRecord(url) ?: return null
        val records = recordsByTab.getOrPut(tabId) { mutableListOf() }
        val requestId = nextId.incrementAndGet()
        records += NetworkRequestRecord(
            id = requestId,
            url = recordedUrl,
            method = method.trim().uppercase().take(12).ifBlank { "GET" },
            mainFrame = mainFrame,
            capturedAtEpochMs = System.currentTimeMillis(),
            // Accept 只参与即时分类，不进入记录模型，Cookie/Authorization 等 Header 从不读取。
            resourceType = resourceTypeHint ?: if (mainFrame) {
                com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType.DOCUMENT
            } else {
                NetworkResourceTypeClassifier.classify(recordedUrl, mediaTypeHint)
            },
            blockedBy = blockedBy,
        )
        // 只滚动淘汰当前 Tab 的最旧记录，不影响其他 Tab 的审计视图。
        if (records.size > maxRequestsPerTab) {
            records.subList(0, records.size - maxRequestsPerTab).clear()
        }
        return requestId
    }

    companion object {
        const val DEFAULT_MAX_REQUESTS_PER_TAB = 500
    }
}
