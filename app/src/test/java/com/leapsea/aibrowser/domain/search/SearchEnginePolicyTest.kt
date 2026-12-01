package com.leapsea.aibrowser.domain.search

import com.leapsea.aibrowser.core.AppError
import org.junit.Assert.assertEquals
import org.junit.Test

class SearchEnginePolicyTest {
    @Test
    fun `default search engine catalog is ordered and valid`() {
        assertEquals(
            listOf("Baidu", "Bing", "Google", "DuckDuckGo", "Brave", "GitHub", "Yandex"),
            DefaultSearchEngines.all.map { it.name },
        )
        DefaultSearchEngines.all.forEachIndexed { index, engine ->
            assertEquals(index, engine.position)
            assertEquals(
                engine.searchUrlTemplate,
                SearchEnginePolicy.validate(engine.name, engine.searchUrlTemplate).searchUrlTemplate,
            )
        }
        assertEquals(
            "https://yandex.com/search/?text={query}",
            DefaultSearchEngines.all.last().searchUrlTemplate,
        )
    }

    @Test
    fun `validates and trims a search engine`() {
        val validated = SearchEnginePolicy.validate(
            "  Example  ",
            "  https://example.com/search?q={query}  ",
        )

        assertEquals("Example", validated.name)
        assertEquals("https://example.com/search?q={query}", validated.searchUrlTemplate)
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects template without query placeholder`() {
        SearchEnginePolicy.validate("Example", "https://example.com/search")
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects non http search template`() {
        SearchEnginePolicy.validate("Example", "javascript:alert({query})")
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `rejects embedded credentials`() {
        SearchEnginePolicy.validate("Example", "https://user:pass@example.com/?q={query}")
    }
}
