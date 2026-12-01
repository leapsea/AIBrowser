package com.leapsea.aibrowser.domain.autobrowse

/** 把页尾 DOM 候选交给模型排序，再以统一队列策略生成可追加项。 */
class RelatedTopicQueuePlanner(
    private val extractionModel: TopicExtractionModel,
    private val mergePolicy: TopicQueueMergePolicy = TopicQueueMergePolicy(),
) {
    fun plan(
        config: SiteAutoBrowseConfig,
        candidates: List<TopicCandidate>,
        queuedTopics: Collection<TopicCandidate>,
        visitedTopicIds: Set<String>,
        restrictedTopicIds: Set<String>,
        currentTopicId: String,
    ): List<TopicCandidate> {
        val queuedIds = queuedTopics.mapTo(linkedSetOf()) { it.id }
        val blockedIds = visitedTopicIds + restrictedTopicIds + queuedIds + currentTopicId
        val ranked = extractionModel.rank(
            TopicExtractionRequest(
                prompt = config.relatedTopics.selectionPrompt,
                config = config,
                candidates = candidates.take(config.relatedTopics.maxCandidates),
                visitedTopicIds = blockedIds,
            )
        )
        return mergePolicy.selectForAppend(
            rankedTopics = ranked,
            queuedTopics = queuedTopics,
            blockedTopicIds = blockedIds,
            maxAppends = config.relatedTopics.maxAppendsPerTopic,
            maxQueueSize = config.relatedTopics.maxQueueSize,
        )
    }
}
