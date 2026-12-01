package com.leapsea.aibrowser.data.resourcesniff

import com.leapsea.aibrowser.domain.download.tasks.DownloadRequestHeaderPolicy
import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestUrlPolicy
import com.leapsea.aibrowser.domain.resourcesniff.ResourceSniffClassifier
import com.leapsea.aibrowser.domain.resourcesniff.ResourceSniffRepository
import com.leapsea.aibrowser.domain.resourcesniff.SniffFormatCategory
import com.leapsea.aibrowser.domain.resourcesniff.SniffedResource
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicLong

/**
 * 进程内存中的嗅探仓库：开关、资源与请求头都不落盘。
 * 开关集合使用并发 Set，WebView 网络线程在未开启的 Tab 上只做一次哈希查询即返回；
 * 资源列表与 Cookie 来源由同一把锁保护，Tab 关闭时一起撤销。
 */
class InMemoryResourceSniffRepository(
    private val maxResourcesPerTab: Int = DEFAULT_MAX_RESOURCES_PER_TAB,
    private val clock: () -> Long = System::currentTimeMillis,
) : ResourceSniffRepository {
    private val enabledTabs = ConcurrentHashMap.newKeySet<String>()
    private val lock = Any()
    private val nextId = AtomicLong()
    private val resourcesByTab = mutableMapOf<String, LinkedHashMap<String, Entry>>()
    // 只捕获 Profile CookieManager 的读取函数，不得捕获 Activity 或 WebView。
    private val cookieSources = mutableMapOf<String, (String) -> String?>()

    init {
        require(maxResourcesPerTab > 0)
    }

    override fun isEnabled(tabId: String): Boolean = tabId in enabledTabs

    override fun setEnabled(tabId: String, enabled: Boolean) {
        if (!tabId.matches(SAFE_TAB_ID)) return
        if (enabled) enabledTabs += tabId else enabledTabs -= tabId
    }

    /** 与网络日志相同：Cookie 只在下载时按需读取，避免网络线程为每个资源访问 CookieManager。 */
    fun setCookieSource(tabId: String, source: (String) -> String?) {
        if (!tabId.matches(SAFE_TAB_ID)) return
        synchronized(lock) { cookieSources[tabId] = source }
    }

    override fun record(
        tabId: String,
        url: String,
        category: SniffFormatCategory,
        requestHeaders: Map<String, String>,
    ) {
        if (tabId !in enabledTabs) return
        val recordedUrl = NetworkRequestUrlPolicy.normalizeForRecord(url) ?: return
        synchronized(lock) {
            val resources = resourcesByTab.getOrPut(tabId) { LinkedHashMap() }
            if (recordedUrl in resources) return
            resources[recordedUrl] = Entry(
                snapshot = SniffedResource(
                    id = nextId.incrementAndGet(),
                    url = recordedUrl,
                    category = category,
                    extension = ResourceSniffClassifier.extensionOf(recordedUrl),
                    capturedAtEpochMs = clock(),
                ),
                requestHeaders = requestHeaders.toMap(),
            )
            // 超过上限时淘汰最早发现的资源，LinkedHashMap 保持插入顺序。
            while (resources.size > maxResourcesPerTab) {
                resources.remove(resources.keys.first())
            }
        }
    }

    override fun list(tabId: String): List<SniffedResource> = synchronized(lock) {
        resourcesByTab[tabId]?.values?.map(Entry::snapshot).orEmpty()
    }

    override fun requestHeadersForDownload(tabId: String, resourceId: Long): Map<String, String> {
        val (entry, source) = synchronized(lock) {
            resourcesByTab[tabId]?.values?.firstOrNull { it.snapshot.id == resourceId } to cookieSources[tabId]
        }
        entry ?: return emptyMap()
        // Cookie 读取可能触及 CookieManager 的磁盘状态，放在锁外执行。
        val cookie = source?.let { runCatching { it(entry.snapshot.url) }.getOrNull() }
        return DownloadRequestHeaderPolicy.forDownload(entry.requestHeaders, cookie)
    }

    override fun clear(tabId: String) {
        synchronized(lock) { resourcesByTab.remove(tabId) }
    }

    override fun releaseTab(tabId: String) {
        enabledTabs -= tabId
        synchronized(lock) {
            resourcesByTab.remove(tabId)
            cookieSources.remove(tabId)
        }
    }

    private data class Entry(
        val snapshot: SniffedResource,
        val requestHeaders: Map<String, String>,
    )

    private companion object {
        const val DEFAULT_MAX_RESOURCES_PER_TAB = 300
        // 与网络日志仓库一致的 Tab ID 约束，拒绝异常键进入进程级 Map。
        val SAFE_TAB_ID = Regex("[A-Za-z0-9_-]{1,128}")
    }
}
