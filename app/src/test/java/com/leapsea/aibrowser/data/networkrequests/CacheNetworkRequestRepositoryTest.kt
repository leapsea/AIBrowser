package com.leapsea.aibrowser.data.networkrequests

import com.leapsea.aibrowser.domain.networkrequests.NetworkRequestBlock
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import java.io.File
import java.nio.file.Files
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test

/** 测试锁定请求侧元数据、Tab 隔离、数量上限与下载头的按需 Cookie 语义。 */
class CacheNetworkRequestRepositoryTest {
    // 每个测试实例独占根目录，清理操作不可跨测试泄漏文件。
    private val temporaryRoot = Files.createTempDirectory("network-audit-test").toFile()

    @After
    fun cleanTemporaryFiles() {
        // 目标是本测试创建的独立临时目录，不使用工作区或环境变量路径。
        temporaryRoot.deleteRecursively()
    }

    @Test
    fun `records request side metadata per tab`() {
        val repository = CacheNetworkRequestRepository(temporaryRoot)
        val requestId = requireNotNull(repository.record(
            tabId = "tab-a",
            url = "https://cdn.test/app.css?v=1#section",
            method = "get",
            mainFrame = false,
            resourceTypeHint = NetworkResourceType.STYLESHEET,
        ))
        val record = requireNotNull(repository.find("tab-a", requestId))
        // 片段不发往服务器，不进入记录；方法统一为大写。
        assertEquals("https://cdn.test/app.css?v=1", record.url)
        assertEquals("GET", record.method)
        assertEquals(NetworkResourceType.STYLESHEET, record.resourceType)
        // 其他 Tab 看不到这条记录。
        assertNull(repository.find("tab-b", requestId))
    }

    @Test
    fun `legacy response cache directory is removed on startup`() {
        // 旧版本“记录响应”留下的正文文件在升级后首次创建仓库时清除。
        val legacy = File(temporaryRoot, "network_resource_audit/tab").apply { mkdirs() }
        File(legacy, "1.body").writeText("body")
        CacheNetworkRequestRepository(temporaryRoot)
        assertFalse(File(temporaryRoot, "network_resource_audit").exists())
    }

    @Test
    fun `oldest records are evicted beyond the per tab limit`() {
        // 上限按 Tab 计数，超出后从最早的记录开始淘汰。
        val repository = CacheNetworkRequestRepository(temporaryRoot, maxRequestsPerTab = 2)
        listOf("a", "b", "c").forEach { repository.record("tab", "https://cdn.test/$it.js", "GET", false) }
        // 只保留最近两条。
        assertEquals(listOf("https://cdn.test/b.js", "https://cdn.test/c.js"), repository.list("tab").map { it.url })
    }

    @Test
    fun `detail redacts credentials while download headers read cookie lazily`() {
        val repository = CacheNetworkRequestRepository(temporaryRoot)
        var cookieReads = 0
        repository.setCookieSource("tab") { url ->
            cookieReads++
            if (url.startsWith("https://cdn.test/")) "sid=secret" else null
        }
        val requestId = requireNotNull(repository.record(
            tabId = "tab",
            url = "https://cdn.test/file.zip?a=1&b=%E4%B8%AD&a=2",
            method = "GET",
            mainFrame = false,
            requestHeaders = mapOf("Accept" to "*/*", "Authorization" to "Bearer abc"),
        ))
        // 记录阶段不读取 Cookie，避免每个子资源都访问 CookieManager。
        assertEquals(0, cookieReads)

        val detail = requireNotNull(repository.detail("tab", requestId))
        assertEquals(listOf("a" to "1", "b" to "中", "a" to "2"), detail.queryParameters)
        assertEquals("Accept" to "*/*", detail.requestHeaders.first())
        assertEquals("Authorization" to "••• 10", detail.requestHeaders.last())

        val download = repository.requestHeadersForDownload("tab", requestId)
        assertEquals(1, cookieReads)
        assertEquals("sid=secret", download["Cookie"])
        assertEquals("Bearer abc", download["Authorization"])
    }

    @Test
    fun `clearing and releasing a tab removes records and cookie source`() {
        // clear 是关闭 Tab 和用户手动清理共用的强语义边界。
        val repository = CacheNetworkRequestRepository(temporaryRoot)
        repository.setCookieSource("tab") { "sid=1" }
        val requestId = requireNotNull(repository.record("tab", "https://cdn.test/app.js", "GET", false))
        repository.clear("tab")
        assertEquals(emptyList<Any>(), repository.list("tab"))
        // Tab 关闭后即使再记录同一 Tab ID，也不能读到旧 Cookie 来源。
        repository.releaseTab("tab")
        val next = requireNotNull(repository.record("tab", "https://cdn.test/app.js", "GET", false))
        assertNull(repository.requestHeadersForDownload("tab", next)["Cookie"])
        assertNull(repository.find("tab", requestId))
    }

    @Test
    fun `blocked resource keeps its rule source`() {
        // 命中过滤规则时不会获得响应流，但请求和命中来源必须仍可查。
        val repository = CacheNetworkRequestRepository(temporaryRoot)
        val blockedBy = NetworkRequestBlock("org.test.adblock", "banner-rule")
        val requestId = requireNotNull(
            repository.record(
                "tab",
                "https://ads.test/banner.js?slot=1",
                "GET",
                false,
                resourceTypeHint = NetworkResourceType.SCRIPT,
                blockedBy = blockedBy,
            ),
        )

        val record = requireNotNull(repository.find("tab", requestId))
        assertEquals(blockedBy, record.blockedBy)
    }
}
