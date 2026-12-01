package com.leapsea.aibrowser.domain.autobrowse

import org.junit.Assert.assertEquals
import org.junit.Test

class RelatedTopicQueuePlannerTest {
    @Test
    fun `planner passes bounded candidates and every excluded id to model then preserves model order`() {
        val model = RecordingModel()
        val planner = RelatedTopicQueuePlanner(model)
        val config = config()
        val candidates = listOf(topic("5"), topic("6"), topic("7"))

        val additions = planner.plan(
            config = config,
            candidates = candidates,
            queuedTopics = listOf(topic("4")),
            visitedTopicIds = setOf("1"),
            restrictedTopicIds = setOf("2"),
            currentTopicId = "3",
        )

        assertEquals(config.relatedTopics.selectionPrompt, model.request?.prompt)
        assertEquals(candidates, model.request?.candidates)
        assertEquals(setOf("1", "2", "3", "4"), model.request?.visitedTopicIds)
        assertEquals(listOf("7", "6", "5"), additions.map { it.id })
    }

    @Test
    fun `planner removes a model result that is already queued`() {
        val model = RecordingModel(extraRankedTopic = topic("4"))
        val planner = RelatedTopicQueuePlanner(model)

        val additions = planner.plan(
            config = config(),
            candidates = listOf(topic("5")),
            queuedTopics = listOf(topic("4")),
            visitedTopicIds = emptySet(),
            restrictedTopicIds = emptySet(),
            currentTopicId = "3",
        )

        assertEquals(listOf("5"), additions.map { it.id })
    }

    @Test
    fun `planner bounds model input even when caller supplies too many candidates`() {
        val model = RecordingModel()
        val planner = RelatedTopicQueuePlanner(model)
        val config = config()

        planner.plan(
            config = config,
            candidates = (1..25).map { topic(it.toString()) },
            queuedTopics = emptyList(),
            visitedTopicIds = emptySet(),
            restrictedTopicIds = emptySet(),
            currentTopicId = "current",
        )

        assertEquals(config.relatedTopics.maxCandidates, model.request?.candidates?.size)
        assertEquals("20", model.request?.candidates?.last()?.id)
    }

    private class RecordingModel(
        private val extraRankedTopic: TopicCandidate? = null,
    ) : TopicExtractionModel {
        var request: TopicExtractionRequest? = null

        override fun rank(request: TopicExtractionRequest): List<RankedTopic> {
            this.request = request
            return buildList {
                extraRankedTopic?.let { add(RankedTopic(it, 99.0)) }
                request.candidates.asReversed().forEachIndexed { index, topic ->
                    add(RankedTopic(topic, 10.0 - index))
                }
            }
        }
    }

    private fun topic(id: String) = TopicCandidate(
        id = id,
        title = "Topic $id",
        url = "https://www.nodeloc.com/t/topic/$id",
        excerpt = "",
        categorySlug = "general",
        replyCount = 0,
        unseen = true,
        sourceIndex = 0,
    )

    private fun config(): SiteAutoBrowseConfig {
        return TestSiteAutoBrowseConfigFactory.create()
    }
}
