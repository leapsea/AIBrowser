package com.leapsea.aibrowser.domain.autobrowse

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TopicQueueMergePolicyTest {
    private val policy = TopicQueueMergePolicy()

    @Test
    fun `append keeps model order and removes queued blocked batch and url duplicates`() {
        val queued = listOf(topic("1", "https://www.nodeloc.com/t/topic/1"))
        val ranked = listOf(
            ranked("1", "https://www.nodeloc.com/t/topic/1"),
            ranked("2", "https://www.nodeloc.com/t/topic/2"),
            ranked("different-id", "https://www.nodeloc.com/t/topic/1/9?sort=top#reply"),
            ranked("3", "https://www.nodeloc.com/t/topic/3"),
            ranked("3", "https://www.nodeloc.com/t/topic/3/9"),
            ranked("4", "https://www.nodeloc.com/t/topic/4"),
        )

        val appended = policy.selectForAppend(
            rankedTopics = ranked,
            queuedTopics = queued,
            blockedTopicIds = setOf("2"),
            maxAppends = 6,
            maxQueueSize = 64,
        )

        assertEquals(listOf("3", "4"), appended.map { it.id })
    }

    @Test
    fun `queue capacity truncates new candidates without changing existing queue`() {
        val queued = listOf(
            topic("1", "https://www.nodeloc.com/t/topic/1"),
            topic("2", "https://www.nodeloc.com/t/topic/2"),
        )

        val appended = policy.selectForAppend(
            rankedTopics = listOf(
                ranked("3", "https://www.nodeloc.com/t/topic/3"),
                ranked("4", "https://www.nodeloc.com/t/topic/4"),
            ),
            queuedTopics = queued,
            blockedTopicIds = emptySet(),
            maxAppends = 6,
            maxQueueSize = 3,
        )

        assertEquals(listOf("3"), appended.map { it.id })
        assertEquals(listOf("1", "2"), queued.map { it.id })
    }

    @Test
    fun `full queue and invalid candidate url add nothing`() {
        val queued = listOf(topic("1", "https://www.nodeloc.com/t/topic/1"))
        assertTrue(
            policy.selectForAppend(
                rankedTopics = listOf(ranked("2", "not a url")),
                queuedTopics = queued,
                blockedTopicIds = emptySet(),
                maxAppends = 1,
                maxQueueSize = 1,
            ).isEmpty()
        )
    }

    private fun ranked(id: String, url: String) = RankedTopic(topic(id, url), score = 1.0)

    private fun topic(id: String, url: String) = TopicCandidate(
        id = id,
        title = "Topic $id",
        url = url,
        excerpt = "",
        categorySlug = "general",
        replyCount = 0,
        unseen = true,
        sourceIndex = 0,
    )
}
