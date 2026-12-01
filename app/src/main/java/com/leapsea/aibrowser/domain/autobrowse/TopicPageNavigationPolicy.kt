package com.leapsea.aibrowser.domain.autobrowse

/**
 * 从站点主题页路径提取稳定 ID，并区分自动化预期主题与用户手动打开的主题。
 *
 * 该策略不依赖 WebView。页面是否属于允许站点、是否满足站点配置的主题 URL 规则，
 * 仍由自动浏览引擎在调用前校验。
 */
object TopicPageNavigationPolicy {
    data class Observation(
        val topicId: String,
        val userSelected: Boolean,
    )

    fun observe(path: String, expectedTopicId: String?): Observation? {
        val topicId = extractTopicId(path) ?: return null
        return Observation(
            topicId = topicId,
            userSelected = expectedTopicId != topicId,
        )
    }

    private fun extractTopicId(path: String): String? {
        val segments = path.trim('/').split('/').filter(String::isNotBlank)
        if (segments.firstOrNull() != "t") return null
        val topicSegments = segments.drop(1)
        val candidate = when {
            topicSegments.firstOrNull() == "topic" -> topicSegments.getOrNull(1)
            topicSegments.firstOrNull()?.all(Char::isDigit) == true -> topicSegments.first()
            // 兼容标准 Discourse 的 /t/<slug>/<topicId> 路径；站点配置仍决定是否允许该页面。
            else -> topicSegments.getOrNull(1)
        }
        return candidate?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
    }
}
