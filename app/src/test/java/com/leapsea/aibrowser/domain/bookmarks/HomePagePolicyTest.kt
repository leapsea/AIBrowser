package com.leapsea.aibrowser.domain.bookmarks

import com.leapsea.aibrowser.core.AppError
import org.junit.Assert.assertEquals
import org.junit.Test

class HomePagePolicyTest {
    @Test
    fun `custom homepage adds https when scheme is omitted`() {
        assertEquals(
            "https://example.com/path",
            HomePagePolicy.customUrl("example.com/path").url,
        )
    }

    @Test
    fun `custom homepage keeps valid http url`() {
        assertEquals(
            "http://localhost:8080/home",
            HomePagePolicy.customUrl("http://localhost:8080/home").url,
        )
    }

    @Test
    fun `custom homepage trims whitespace before detecting explicit scheme`() {
        assertEquals(
            "https://example.com/start",
            HomePagePolicy.customUrl("  https://example.com/start  ").url,
        )
    }

    @Test(expected = AppError.InvalidInput::class)
    fun `custom homepage rejects invalid url`() {
        HomePagePolicy.customUrl("https://")
    }
}
