package com.leapsea.aibrowser.data.autobrowse

import com.leapsea.aibrowser.domain.autobrowse.RankedTopic
import com.leapsea.aibrowser.domain.autobrowse.TopicCandidate
import com.leapsea.aibrowser.domain.autobrowse.TopicExtractionModel
import com.leapsea.aibrowser.domain.autobrowse.TopicExtractionRequest
import java.net.URI
import kotlin.math.min

/** 小型、确定性的本地排序器；硬约束先于线性打分执行。 */
class LinearTopicExtractionModel : TopicExtractionModel {
    override fun rank(request: TopicExtractionRequest): List<RankedTopic> {
        val config = request.config
        val constraints = config.constraints
        val topicRegex = Regex(constraints.topicUrlRegex)
        val excludedTitles = constraints.excludedTitleRegexes.map { Regex(it, RegexOption.IGNORE_CASE) }

        return request.candidates.asSequence()
            .filterNot { it.accessRestricted }
            .filter { it.id.isNotBlank() && it.id !in request.visitedTopicIds }
            .filter { it.title.trim().length >= constraints.minTitleLength }
            .filter { candidate -> excludedTitles.none { it.containsMatchIn(candidate.title) } }
            .filter { it.categorySlug !in constraints.excludedCategorySlugs }
            .filter { candidate ->
                val uri = runCatching { URI(candidate.url) }.getOrNull() ?: return@filter false
                uri.scheme == "https" &&
                    uri.host?.lowercase() in constraints.allowedHosts &&
                    topicRegex.matches(uri.path.orEmpty())
            }
            .map { RankedTopic(it, score(it, request)) }
            .sortedWith(compareByDescending<RankedTopic> { it.score }.thenBy { it.topic.sourceIndex })
            .toList()
    }

    private fun score(candidate: TopicCandidate, request: TopicExtractionRequest): Double {
        val weights = request.config.model.weights
        val count = request.candidates.size.coerceAtLeast(1)
        val features = mapOf(
            "unseen" to if (candidate.unseen) 1.0 else 0.0,
            "hasExcerpt" to if (candidate.excerpt.isNotBlank()) 1.0 else 0.0,
            "hasCategory" to if (candidate.categorySlug.isNotBlank()) 1.0 else 0.0,
            "replyCountNormalized" to min(candidate.replyCount / 50.0, 1.0),
            "titleLengthNormalized" to min(candidate.title.length / 60.0, 1.0),
            "freshPosition" to (1.0 - candidate.sourceIndex.toDouble() / count).coerceIn(0.0, 1.0),
        )
        return request.config.model.bias + features.entries.sumOf { (name, value) ->
            (weights[name] ?: 0.0) * value
        }
    }
}
