package com.leapsea.aibrowser.domain.search

import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

data class SearchPageContext(
    val engine: SearchEngine,
    val query: String,
)

object SearchPageResolver {
    fun resolve(url: String, engines: List<SearchEngine>): SearchPageContext? = engines
        .asSequence()
        .mapNotNull { engine -> resolve(url, engine) }
        .maxByOrNull { it.engine.searchUrlTemplate.substringBefore(SearchEnginePolicy.QUERY_PLACEHOLDER).length }

    fun buildUrl(engine: SearchEngine, query: String): String = engine.searchUrlTemplate.replace(
        SearchEnginePolicy.QUERY_PLACEHOLDER,
        URLEncoder.encode(query, StandardCharsets.UTF_8.name()).replace("+", "%20"),
    )

    private fun resolve(url: String, engine: SearchEngine): SearchPageContext? {
        val template = engine.searchUrlTemplate
        val placeholder = SearchEnginePolicy.QUERY_PLACEHOLDER
        val placeholderIndex = template.indexOf(placeholder)
        if (placeholderIndex < 0) return null
        val prefix = template.substring(0, placeholderIndex)
        if (!url.startsWith(prefix)) return null

        val suffix = template.substring(placeholderIndex + placeholder.length)
        val remainder = url.substring(prefix.length)
        val encodedQuery = if (suffix.isEmpty()) {
            remainder.substringBefore('&').substringBefore('#')
        } else {
            val suffixIndex = remainder.indexOf(suffix)
            if (suffixIndex < 0) return null
            remainder.substring(0, suffixIndex)
        }
        if (encodedQuery.isBlank()) return null
        val query = runCatching {
            URLDecoder.decode(encodedQuery, StandardCharsets.UTF_8.name())
        }.getOrNull()?.trim().orEmpty()
        if (query.isEmpty()) return null
        return SearchPageContext(engine, query)
    }
}
