package com.leapsea.aibrowser.data.networkrequests

import com.leapsea.aibrowser.domain.download.tasks.DownloadRequestHeaderPolicy
import com.leapsea.aibrowser.domain.networkrequests.NetworkHeaderDisplayPolicy
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestDetail
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestQueryPolicy
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRecord
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestBlock
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestRepository
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestUrlPolicy
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceTypeClassifier
import java.io.File
import java.util.concurrent.atomic.AtomicLong

/**
 * 网络日志仓库：每个请求只记录 URL、请求方式、资源类型、拦截标记与请求头，全部留在进程内存中，
 * 不接管、不缓存任何响应。按 Tab 数量上限滚动淘汰旧记录。
 * Cookie 不随每个请求读取：Tab 注册的 [cookieSources] 只在用户点击下载时按需取值，
 * 避免 WebView IO 线程为每个子资源同步访问 CookieManager。
 */
class CacheNetworkRequestRepository(
    cacheDir: File,
    private val maxRequestsPerTab: Int = DEFAULT_MAX_REQUESTS_PER_TAB,
) : NetworkRequestRepository {
    private val lock = Any()
    private val nextId = AtomicLong()
    private val recordsByTab = mutableMapOf<String, MutableList<CachedRecord>>()
    // Cookie 来源只属于当前进程，Tab 关闭时由 releaseTab 移除。
    private val cookieSources = mutableMapOf<String, (String) -> String?>()

    init {
        require(maxRequestsPerTab > 0)
        // 旧版本“记录响应”会把正文写入此目录；功能已移除，升级后清掉遗留文件。
        File(cacheDir, LEGACY_CACHE_DIRECTORY).deleteRecursively()
    }

    /** 导航不清空 Tab 历史，由数量和字节上限滚动淘汰旧记录。 */
    override fun beginPage(tabId: String, url: String) = Unit

    /**
     * 注册 Tab 所属 Profile 的 Cookie 读取函数；函数只捕获 CookieManager，不得捕获 Activity 或 WebView。
     */
    fun setCookieSource(tabId: String, source: (String) -> String?) {
        if (safeTabId(tabId) == null) return
        synchronized(lock) { cookieSources[tabId] = source }
    }

    /** Tab 关闭：清空记录并撤销 Cookie 来源。 */
    override fun releaseTab(tabId: String) {
        synchronized(lock) { cookieSources -= tabId }
        clear(tabId)
    }

    /**
     * URL 在进入锁前完成校验；query 原样进入快照，分类器只读取其中的 path。
     */
    override fun record(
        tabId: String,
        url: String,
        method: String,
        mainFrame: Boolean,
        mediaTypeHint: String?,
        resourceTypeHint: NetworkResourceType?,
        requestHeaders: Map<String, String>,
        blockedBy: NetworkRequestBlock?,
    ): Long? {
        if (safeTabId(tabId) == null) return null
        val recordedUrl = NetworkRequestUrlPolicy.normalizeForRecord(url) ?: return null
        return synchronized(lock) {
            val id = nextId.incrementAndGet()
            val records = recordsByTab.getOrPut(tabId) { mutableListOf() }
            records += CachedRecord(
                snapshot = NetworkRequestRecord(
                    id = id,
                    url = recordedUrl,
                    method = method.trim().uppercase().take(12).ifBlank { "GET" },
                    mainFrame = mainFrame,
                    capturedAtEpochMs = System.currentTimeMillis(),
                    resourceType = resourceTypeHint ?: if (mainFrame) {
                        NetworkResourceType.DOCUMENT
                    } else {
                        NetworkResourceTypeClassifier.classify(recordedUrl, mediaTypeHint)
                    },
                    blockedBy = blockedBy,
                ),
                requestHeaders = requestHeaders.toMap(),
            )
            // 超过数量上限时从最旧的记录开始淘汰。
            while (records.size > maxRequestsPerTab) records.removeFirstOrNull()
            id
        }
    }

    /**
     * 对外只返回不可变快照，调用方无法改写锁内记录。
     * Tab 不存在时返回空集合，避免列表层推断仓库生命周期。
     */
    override fun list(tabId: String): List<NetworkRequestRecord> = synchronized(lock) {
        recordsByTab[tabId]?.map(CachedRecord::snapshot).orEmpty()
    }

    override fun find(tabId: String, requestId: Long): NetworkRequestRecord? = synchronized(lock) {
        recordsByTab[tabId]?.firstOrNull { it.snapshot.id == requestId }?.snapshot
    }

    /**
     * Header 只存在当前进程内存，不写入磁盘或 UI 快照。
     * Cookie 在用户点击下载的这一刻才向 Tab 的 Profile 读取，并经过下载头策略再次校验。
     */
    override fun requestHeadersForDownload(tabId: String, requestId: Long): Map<String, String> {
        val (record, source) = synchronized(lock) {
            recordsByTab[tabId]?.firstOrNull { it.snapshot.id == requestId } to cookieSources[tabId]
        }
        record ?: return emptyMap()
        val cookie = source?.let { runCatching { it(record.snapshot.url) }.getOrNull() }
        return DownloadRequestHeaderPolicy.forDownload(record.requestHeaders, cookie)
    }

    override fun detail(tabId: String, requestId: Long): NetworkRequestDetail? {
        val cached = synchronized(lock) {
            recordsByTab[tabId]?.firstOrNull { it.snapshot.id == requestId }
        } ?: return null
        return NetworkRequestDetail(
            record = cached.snapshot,
            queryParameters = NetworkRequestQueryPolicy.parameters(cached.snapshot.url),
            requestHeaders = NetworkHeaderDisplayPolicy.redact(cached.requestHeaders),
        )
    }

    override fun clear(tabId: String) {
        synchronized(lock) { recordsByTab.remove(tabId) }
    }

    private fun safeTabId(tabId: String): String? = tabId.takeIf { it.matches(SAFE_TAB_ID) }

    private data class CachedRecord(
        val snapshot: NetworkRequestRecord,
        val requestHeaders: Map<String, String> = emptyMap(),
    )

    companion object {
        private const val LEGACY_CACHE_DIRECTORY = "network_resource_audit"
        private const val DEFAULT_MAX_REQUESTS_PER_TAB = 500
        private val SAFE_TAB_ID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}
