package com.leapsea.aibrowser.data.resourcesniff

import com.leapsea.aibrowser.domain.resourcesniff.SniffFormatCategory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 锁定嗅探仓库的默认关闭、Tab 隔离、URL 去重、数量上限与下载头的按需 Cookie 语义。 */
class InMemoryResourceSniffRepositoryTest {
    @Test
    fun `sniffing is off by default and records nothing`() {
        // 需求要求默认关闭：未开启的 Tab 即使收到资源也不记录。
        val repository = InMemoryResourceSniffRepository()
        assertFalse(repository.isEnabled("tab-a"))
        repository.record("tab-a", "https://cdn.test/a.mp3", SniffFormatCategory.AUDIO)
        assertTrue(repository.list("tab-a").isEmpty())
    }

    @Test
    fun `enabling one tab does not affect another`() {
        // 开关只对开启它的 Tab 生效。
        val repository = InMemoryResourceSniffRepository()
        repository.setEnabled("tab-a", true)
        repository.record("tab-a", "https://cdn.test/a.mp3", SniffFormatCategory.AUDIO)
        repository.record("tab-b", "https://cdn.test/b.mp3", SniffFormatCategory.AUDIO)

        assertEquals(listOf("https://cdn.test/a.mp3"), repository.list("tab-a").map { it.url })
        assertTrue(repository.list("tab-b").isEmpty())
        assertFalse(repository.isEnabled("tab-b"))
    }

    @Test
    fun `repeated range requests for the same url are recorded once`() {
        // 视频播放会对同一地址发起多次 Range 请求，列表只应出现一次。
        val repository = InMemoryResourceSniffRepository()
        repository.setEnabled("tab", true)
        repeat(3) { repository.record("tab", "https://cdn.test/v.mp4#t=$it", SniffFormatCategory.VIDEO) }

        val resources = repository.list("tab")
        assertEquals(1, resources.size)
        // fragment 不发往服务器，去重前已移除。
        assertEquals("https://cdn.test/v.mp4", resources.single().url)
        assertEquals("mp4", resources.single().extension)
    }

    @Test
    fun `oldest resources are evicted beyond the limit`() {
        // 上限保护长时间开启嗅探的页面，淘汰顺序为最早发现优先。
        val repository = InMemoryResourceSniffRepository(maxResourcesPerTab = 2)
        repository.setEnabled("tab", true)
        listOf("a", "b", "c").forEach { repository.record("tab", "https://cdn.test/$it.pdf", SniffFormatCategory.PDF) }

        assertEquals(listOf("https://cdn.test/b.pdf", "https://cdn.test/c.pdf"), repository.list("tab").map { it.url })
    }

    @Test
    fun `download headers combine snapshot with cookie read on demand`() {
        // Cookie 来源按 URL 返回不同值，验证读取的是资源自身 URL 而不是页面 URL。
        val repository = InMemoryResourceSniffRepository()
        var cookieReads = 0
        repository.setCookieSource("tab") { url ->
            cookieReads++
            if (url == "https://cdn.test/a.mp3") "sid=1" else null
        }
        repository.setEnabled("tab", true)
        repository.record(
            tabId = "tab",
            url = "https://cdn.test/a.mp3",
            category = SniffFormatCategory.AUDIO,
            requestHeaders = mapOf("Referer" to "https://site.test/", "Range" to "bytes=0-"),
        )
        // 记录阶段不读取 Cookie。
        assertEquals(0, cookieReads)

        val headers = repository.requestHeadersForDownload("tab", repository.list("tab").single().id)
        assertEquals("https://site.test/", headers["Referer"])
        assertEquals("sid=1", headers["Cookie"])
        // Range 由下载引擎管理，不能沿用页面请求的值。
        assertNull(headers["Range"])
        assertEquals(1, cookieReads)
    }

    @Test
    fun `release tab revokes switch records and cookie source`() {
        // Tab 关闭后不能再借旧 ID 读取 Cookie 或继续嗅探。
        val repository = InMemoryResourceSniffRepository()
        repository.setCookieSource("tab") { "sid=1" }
        repository.setEnabled("tab", true)
        repository.record("tab", "https://cdn.test/a.mp3", SniffFormatCategory.AUDIO)
        val id = repository.list("tab").single().id

        repository.releaseTab("tab")

        assertFalse(repository.isEnabled("tab"))
        assertTrue(repository.list("tab").isEmpty())
        assertTrue(repository.requestHeadersForDownload("tab", id).isEmpty())
    }

    @Test
    fun `clear keeps the switch on`() {
        // 清空列表与关闭嗅探是两个独立操作。
        val repository = InMemoryResourceSniffRepository()
        repository.setEnabled("tab", true)
        repository.record("tab", "https://cdn.test/a.mp3", SniffFormatCategory.AUDIO)
        repository.clear("tab")

        assertTrue(repository.list("tab").isEmpty())
        assertTrue(repository.isEnabled("tab"))
    }
}
