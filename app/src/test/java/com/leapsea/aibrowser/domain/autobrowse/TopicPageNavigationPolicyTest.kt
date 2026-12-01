package com.leapsea.aibrowser.domain.autobrowse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证路径解析对手动与自动主题路径的边界定义。
 */
class TopicPageNavigationPolicyTest {
    @Test
    /**
     * 同一主题且带 post-number 时应保持自动归属，不将其重置为手动选题。
     */
    fun `same topic and post-number navigation preserve automatic ownership`() {
        val observation = TopicPageNavigationPolicy.observe("/t/topic/123/4", "123")

        assertEquals("123", observation?.topicId)
        assertFalse(requireNotNull(observation).userSelected)
    }

    @Test
    /**
     * 与当前主题不同则判定为用户手选，触发手动分支约束。
     */
    fun `different topic is classified as user selected`() {
        val observation = TopicPageNavigationPolicy.observe("/t/topic/456", "123")

        assertEquals("456", observation?.topicId)
        assertTrue(requireNotNull(observation).userSelected)
    }

    @Test
    /**
     * 标准 Discourse 与非主题路径的分流行为需互不干扰。
     */
    fun `supports configured and standard discourse paths but rejects non topics`() {
        assertEquals("123", TopicPageNavigationPolicy.observe("/t/123", null)?.topicId)
        assertEquals("456", TopicPageNavigationPolicy.observe("/t/a-title/456/2", null)?.topicId)
        assertNull(TopicPageNavigationPolicy.observe("/latest", "123"))
        assertNull(TopicPageNavigationPolicy.observe("/t/topic/not-a-number", "123"))
    }
}
