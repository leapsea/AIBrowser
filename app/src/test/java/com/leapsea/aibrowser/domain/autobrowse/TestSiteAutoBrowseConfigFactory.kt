package com.leapsea.aibrowser.domain.autobrowse

internal object TestSiteAutoBrowseConfigFactory {
    fun create() = SiteAutoBrowseConfig(
        schemaVersion = 1,
        siteId = "nodeloc",
        listUrl = "https://www.nodeloc.com/latest",
        selectors = TopicSelectors(
            row = "tr.topic-list-item",
            link = "a.title",
            title = "a.title",
            excerpt = ".excerpt",
            category = ".category",
            replies = ".replies",
            topicIdAttribute = "data-topic-id",
            unseenClass = "unseen-topic",
            restrictedRowSelectors = listOf(".read-permission-blocked"),
        ),
        constraints = TopicConstraints(
            allowedHosts = setOf("www.nodeloc.com"),
            topicUrlRegex = "^/t/(?:topic/)?[0-9]+(?:/[0-9]+)?/?$",
            minTitleLength = 2,
            excludedTitleRegexes = emptyList(),
            excludedCategorySlugs = emptySet(),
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
            selectionPrompt = "rank related topics",
        ),
        model = TopicRankerConfig(
            modelType = "linear-topic-ranker",
            version = 1,
            selectionPrompt = "rank list topics",
            postPrompt = "read topic",
            bias = 0.0,
            weights = emptyMap(),
        ),
    )
}
