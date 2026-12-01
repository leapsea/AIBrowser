package com.leapsea.aibrowser.data.networkrequests

import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InMemoryNetworkRequestRepositoryTest {
    @Test
    fun `records are isolated by tab and bounded`() {
        val repository = InMemoryNetworkRequestRepository(maxRequestsPerTab = 2)

        repository.record("a", "https://example.test/one.js", "GET", false)
        repository.record("a", "https://example.test/two.png", "GET", false)
        repository.record("a", "https://example.test/three.mp4", "GET", false)
        repository.record("b", "https://example.test/audio.mp3", "GET", false)

        assertEquals(listOf(NetworkResourceType.IMAGE, NetworkResourceType.VIDEO), repository.list("a").map { it.resourceType })
        assertEquals(1, repository.list("b").size)
    }

    @Test
    fun `new page clears old requests and keeps a main frame entry`() {
        val repository = InMemoryNetworkRequestRepository()
        repository.record("tab", "https://old.test/a.png", "GET", false)

        repository.beginPage("tab", "https://new.test/page")

        val records = repository.list("tab")
        assertEquals(1, records.size)
        assertTrue(records.single().mainFrame)
        assertEquals("https://new.test/page", records.single().url)
    }

    @Test
    fun `ignores non http requests`() {
        val repository = InMemoryNetworkRequestRepository()
        repository.record("tab", "data:image/png;base64,AA", "GET", false)
        repository.record("tab", "file:///tmp/a.png", "GET", false)

        assertTrue(repository.list("tab").isEmpty())
    }

    @Test
    fun `keeps encoded query parameters in recorded url`() {
        val repository = InMemoryNetworkRequestRepository()

        repository.record(
            "tab",
            "https://cdn.test/app.js?a=b&name=a%20b&a=c#client-section",
            "GET",
            false,
        )

        assertEquals(
            "https://cdn.test/app.js?a=b&name=a%20b&a=c",
            repository.list("tab").single().url,
        )
    }
}
