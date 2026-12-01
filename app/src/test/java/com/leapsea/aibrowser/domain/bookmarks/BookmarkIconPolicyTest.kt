package com.leapsea.aibrowser.domain.bookmarks

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BookmarkIconPolicyTest {
    @Test
    fun `recognizes the same host across paths and scheme case`() {
        assertTrue(
            BookmarkIconPolicy.isSameSite(
                "HTTPS://Example.com/topic/1",
                "https://example.com/latest",
            ),
        )
        assertFalse(BookmarkIconPolicy.isSameSite("https://www.example.com", "https://example.com"))
    }

    @Test
    fun `keeps existing icon path only when edited url stays on the same host`() {
        val bookmark = Bookmark(
            id = "id",
            url = "https://example.com/old",
            title = "Example",
            createdAtEpochMs = 1,
            updatedAtEpochMs = 2,
            iconPath = "bookmark_icons/example.png",
        )

        assertEquals(
            "bookmark_icons/example.png",
            BookmarkIconPolicy.existingPathFor("https://example.com/new", bookmark),
        )
        assertNull(BookmarkIconPolicy.existingPathFor("https://other.test", bookmark))
    }
}
