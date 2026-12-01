package com.leapsea.aibrowser.domain.search

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SearchPageResolverTest {
    private val shortPrefix = SearchEngine(
        id = "short",
        name = "Short",
        searchUrlTemplate = "https://search.test/?q={query}",
        position = 0,
    )
    private val longPrefix = SearchEngine(
        id = "long",
        name = "Long",
        searchUrlTemplate = "https://search.test/?q=site%3Aexample.com%20{query}",
        position = 1,
    )

    @Test
    fun `resolves the longest matching prefix and decodes its query`() {
        val context = SearchPageResolver.resolve(
            "https://search.test/?q=site%3Aexample.com%20android%20webview&source=home",
            listOf(shortPrefix, longPrefix),
        )

        assertEquals("long", context?.engine?.id)
        assertEquals("android webview", context?.query)
    }

    @Test
    fun `resolves query before appended search parameters`() {
        val context = SearchPageResolver.resolve(
            "https://search.test/?q=hello%20world&source=browser#result",
            listOf(shortPrefix),
        )

        assertEquals("hello world", context?.query)
    }

    @Test
    fun `supports a literal suffix after the query placeholder`() {
        val engine = SearchEngine("path", "Path", "https://search.test/q/{query}/answers", 0)

        val context = SearchPageResolver.resolve(
            "https://search.test/q/kotlin%20webview/answers",
            listOf(engine),
        )

        assertEquals("kotlin webview", context?.query)
    }

    @Test
    fun `rejects a non search url and malformed encoding`() {
        assertNull(SearchPageResolver.resolve("https://search.test/", listOf(shortPrefix)))
        assertNull(SearchPageResolver.resolve("https://search.test/?q=%ZZ", listOf(shortPrefix)))
    }

    @Test
    fun `builds target url with an encoded query`() {
        assertEquals(
            "https://search.test/?q=Android%20WebView%20%26%20Kotlin",
            SearchPageResolver.buildUrl(shortPrefix, "Android WebView & Kotlin"),
        )
    }
}
