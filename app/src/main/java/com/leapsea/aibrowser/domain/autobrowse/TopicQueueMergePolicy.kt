package com.leapsea.aibrowser.domain.autobrowse

import java.net.URI

/** 将已通过模型硬约束的候选有界追加到队尾，并对 ID 与规范 URL 双重去重。 */
class TopicQueueMergePolicy {
    fun selectForAppend(
        rankedTopics: List<RankedTopic>,
        queuedTopics: Collection<TopicCandidate>,
        blockedTopicIds: Set<String>,
        maxAppends: Int,
        maxQueueSize: Int,
    ): List<TopicCandidate> {
        require(maxAppends > 0)
        require(maxQueueSize > 0)
        val capacity = (maxQueueSize - queuedTopics.size).coerceAtLeast(0)
        val limit = minOf(maxAppends, capacity)
        if (limit == 0) return emptyList()

        val seenIds = linkedSetOf<String>().apply {
            addAll(blockedTopicIds)
            queuedTopics.mapTo(this) { it.id }
        }
        val seenUrls = queuedTopics.mapNotNullTo(linkedSetOf(), ::canonicalTopicUrl)
        val selected = ArrayList<TopicCandidate>(limit)
        for (ranked in rankedTopics) {
            val topic = ranked.topic
            val canonicalUrl = canonicalTopicUrl(topic) ?: continue
            if (!seenIds.add(topic.id) || !seenUrls.add(canonicalUrl)) continue
            selected += topic
            if (selected.size == limit) break
        }
        return selected
    }

    private fun canonicalTopicUrl(topic: TopicCandidate): String? = runCatching {
        val uri = URI(topic.url)
        val scheme = uri.scheme?.lowercase() ?: return@runCatching null
        val host = uri.host?.lowercase() ?: return@runCatching null
        val pathSegments = uri.path.orEmpty().split('/').filter(String::isNotBlank).toMutableList()
        // Discourse 楼层 URL 会在主题 ID 后附加楼层号；去掉它才能与主题根 URL 去重。
        if (pathSegments.firstOrNull() == "t" &&
            pathSegments.size >= 3 &&
            pathSegments.last().all(Char::isDigit) &&
            pathSegments[pathSegments.lastIndex - 1].all(Char::isDigit)
        ) {
            pathSegments.removeAt(pathSegments.lastIndex)
        }
        val path = pathSegments.joinToString(separator = "/", prefix = "/").ifEmpty { "/" }
        val port = uri.port.takeIf { it >= 0 }?.let { ":$it" }.orEmpty()
        "$scheme://$host$port$path"
    }.getOrNull()
}
