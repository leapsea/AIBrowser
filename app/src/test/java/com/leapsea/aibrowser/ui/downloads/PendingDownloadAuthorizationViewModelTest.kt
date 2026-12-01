package com.leapsea.aibrowser.ui.downloads

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 来源页带来的认证参数只属于那一个链接，同站的其他任务不能借用。 */
class PendingDownloadAuthorizationViewModelTest {
    private val headers = mapOf("Cookie" to "sid=1", "Referer" to "https://site.test/page")

    @Test
    fun `headers follow the exact source url`() {
        val viewModel = PendingDownloadAuthorizationViewModel()
        viewModel.set("https://site.test/files/a.zip?token=1#part", headers)
        // 协议与主机大小写、默认端口与片段不影响同一链接的判断。
        assertEquals(headers, viewModel.headersFor("HTTPS://Site.test:443/files/a.zip?token=1"))
    }

    @Test
    fun `another url on the same site gets no headers`() {
        val viewModel = PendingDownloadAuthorizationViewModel()
        viewModel.set("https://site.test/files/a.zip", headers)
        // 同站不同文件、同文件不同参数、不同站点都视为新任务。
        assertTrue(viewModel.headersFor("https://site.test/files/b.zip").isEmpty())
        assertTrue(viewModel.headersFor("https://site.test/files/a.zip?token=2").isEmpty())
        assertTrue(viewModel.headersFor("https://other.test/files/a.zip").isEmpty())
    }

    @Test
    fun `cleared draft no longer authorizes any url`() {
        val viewModel = PendingDownloadAuthorizationViewModel()
        viewModel.set("https://site.test/files/a.zip", headers)
        // 对话被取消或手动新建时调用 clear。
        viewModel.clear()
        assertTrue(viewModel.headersFor("https://site.test/files/a.zip").isEmpty())
    }

    @Test
    fun `returned headers are a copy`() {
        val source = mutableMapOf("Cookie" to "sid=1")
        val viewModel = PendingDownloadAuthorizationViewModel()
        viewModel.set("https://site.test/a.zip", source)
        // 调用方之后修改原 map 不能改写已保存的快照。
        source["Cookie"] = "sid=2"
        assertEquals("sid=1", viewModel.headersFor("https://site.test/a.zip")["Cookie"])
    }
}
