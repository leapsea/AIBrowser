package com.leapsea.aibrowser.data.autobrowse

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证进程级 URL 去重的成功、失败和归一化语义。
 * 测试直接新建内存实现，不提供 Android Context 或任何持久化依赖。
 */
class InMemoryTopicReplyHistoryTest {
    private val history = InMemoryTopicReplyHistory()

    @Test
    fun `successful topic URL remains blocked for current process`() {
        val url = "https://www.nodeloc.com/t/topic/106281"

        assertTrue(history.tryBegin(url))
        assertFalse(history.tryBegin(url))
        history.markReplied(url)
        assertFalse(history.tryBegin(url))
    }

    @Test
    fun `confirmed failure releases URL for retry`() {
        val url = "https://www.nodeloc.com/t/topic/106281"

        assertTrue(history.tryBegin(url))
        history.markFailed(url)
        assertTrue(history.tryBegin(url))
    }

    @Test
    fun `query fragment and trailing slash do not bypass duplicate protection`() {
        assertTrue(history.tryBegin("https://WWW.NODELOC.COM/t/topic/106281/?from=list#post_1"))
        history.markReplied("https://www.nodeloc.com/t/topic/106281")

        assertFalse(history.tryBegin("https://www.nodeloc.com/t/topic/106281?ref=home"))
    }
}
