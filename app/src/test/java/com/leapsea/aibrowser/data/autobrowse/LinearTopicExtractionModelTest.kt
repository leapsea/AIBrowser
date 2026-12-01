package com.leapsea.aibrowser.data.autobrowse

import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseTiming
import com.leapsea.aibrowser.domain.autobrowse.RedEnvelopeReplyConfig
import com.leapsea.aibrowser.domain.autobrowse.RelatedTopicDiscoveryConfig
import com.leapsea.aibrowser.domain.autobrowse.SiteAutoBrowseConfig
import com.leapsea.aibrowser.domain.autobrowse.TopicCandidate
import com.leapsea.aibrowser.domain.autobrowse.TopicConstraints
import com.leapsea.aibrowser.domain.autobrowse.TopicExtractionRequest
import com.leapsea.aibrowser.domain.autobrowse.TopicRankerConfig
import com.leapsea.aibrowser.domain.autobrowse.TopicSelectors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LinearTopicExtractionModelTest {
    private val model = LinearTopicExtractionModel()

    @Test
    fun rejectsVisitedForeignAndConfiguredTopics() {
        val config = config(
            excludedTitleRegexes = listOf("抽奖"),
            excludedCategorySlugs = setOf("blocked"),
        )
        val candidates = listOf(
            topic("1", "普通主题", "https://www.nodeloc.com/t/topic/1"),
            topic("2", "抽奖主题", "https://www.nodeloc.com/t/topic/2"),
            topic("3", "外站主题", "https://example.com/t/topic/3"),
            topic("4", "受限分类", "https://www.nodeloc.com/t/topic/4", category = "blocked"),
        )

        val ranked = model.rank(request(config, candidates, visited = setOf("1")))

        assertTrue(ranked.isEmpty())
    }

    @Test
    fun rejectsTopicMarkedAccessRestrictedByListDom() {
        val candidates = listOf(
            topic(
                "103744",
                "这个价格不对劲啊",
                "https://www.nodeloc.com/t/topic/103744",
                accessRestricted = true,
            ),
            topic("103745", "普通可读主题", "https://www.nodeloc.com/t/topic/103745"),
        )

        val ranked = model.rank(request(config(), candidates))

        assertEquals(listOf("103745"), ranked.map { it.topic.id })
    }

    @Test
    fun prioritizesUnseenFreshTopic() {
        val candidates = listOf(
            topic("1", "较旧主题", "https://www.nodeloc.com/t/topic/1", index = 8),
            topic("2", "最新未读主题", "https://www.nodeloc.com/t/topic/2", unseen = true, index = 0),
        )

        val ranked = model.rank(request(config(), candidates))

        assertEquals("2", ranked.first().topic.id)
        assertTrue(ranked.first().score > ranked.last().score)
    }

    @Test
    fun acceptsOnlyConfiguredHttpsTopicPath() {
        val candidates = listOf(
            topic("1", "安全主题", "https://www.nodeloc.com/t/topic/1"),
            topic("2", "HTTP 主题", "http://www.nodeloc.com/t/topic/2"),
            topic("3", "非主题页面", "https://www.nodeloc.com/latest"),
        )

        val ranked = model.rank(request(config(), candidates))

        assertEquals(listOf("1"), ranked.map { it.topic.id })
    }

    private fun request(
        config: SiteAutoBrowseConfig,
        candidates: List<TopicCandidate>,
        visited: Set<String> = emptySet(),
    ) = TopicExtractionRequest("test prompt", config, candidates, visited)

    private fun topic(
        id: String,
        title: String,
        url: String,
        category: String = "general",
        unseen: Boolean = false,
        index: Int = 0,
        accessRestricted: Boolean = false,
    ) = TopicCandidate(id, title, url, "摘要", category, 3, unseen, index, accessRestricted)

    private fun config(
        excludedTitleRegexes: List<String> = emptyList(),
        excludedCategorySlugs: Set<String> = emptySet(),
    ) = SiteAutoBrowseConfig(
        schemaVersion = 1,
        siteId = "nodeloc",
        listUrl = "https://www.nodeloc.com/latest",
        selectors = TopicSelectors(
            "row",
            "link",
            "title",
            "excerpt",
            "category",
            "replies",
            "id",
            "unseen",
            listOf(".read-permission-blocked"),
        ),
        constraints = TopicConstraints(
            allowedHosts = setOf("www.nodeloc.com"),
            topicUrlRegex = "^/t/(?:topic/)?[0-9]+(?:/[0-9]+)?/?$",
            minTitleLength = 2,
            excludedTitleRegexes = excludedTitleRegexes,
            excludedCategorySlugs = excludedCategorySlugs,
            restrictedPageTextRegexes = emptyList(),
        ),
        timing = AutoBrowseTiming(270_000, 60_000, 13_750, 4_250, 0.58, 300_000, 2_500, 2_200, 800, 40, 12),
        redEnvelopeReply = RedEnvelopeReplyConfig(
            enabled = true,
            envelopeSelector = ".red-envelope-display",
            exhaustedClass = "exhausted",
            remainingValueSelector = ".stat-value",
            postEndpoint = "/posts",
            neutralComments = listOf("支持"),
            requestTimeoutMs = 15_000,
            submitSettleDelayMs = 3_000,
        ),
        relatedTopics = RelatedTopicDiscoveryConfig(
            enabled = true,
            containerSelector = ".more-topics__container",
            listSelector = ".more-topics__list",
            rowSelector = ".topic-list-item",
            headingSelector = ".more-topics__list-title",
            headingTextRegexes = listOf("new and unread topics"),
            maxCandidates = 20,
            maxAppendsPerTopic = 6,
            maxQueueSize = 64,
            selectionPrompt = "test related topics",
        ),
        model = TopicRankerConfig(
            modelType = "linear-topic-ranker",
            version = 1,
            selectionPrompt = "test",
            postPrompt = "test",
            bias = 0.0,
            weights = mapOf("unseen" to 3.0, "freshPosition" to 1.5),
        ),
    )
}
