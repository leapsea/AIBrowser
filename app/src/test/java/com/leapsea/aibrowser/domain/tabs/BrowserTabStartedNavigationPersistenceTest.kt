package com.leapsea.aibrowser.domain.tabs

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserTabStartedNavigationPersistenceTest {
    @Test
    fun `started navigation updates only URL and persistence time`() {
        val original = BrowserTabRecord(
            id = "tab-1",
            groupId = "group-1",
            url = "https://old.invalid",
            title = "已加载页面标题",
            position = 2,
            active = true,
            desktopMode = true,
            updatedAtEpochMs = 10L,
        )

        val updated = original.withStartedNavigationUrl(
            url = "https://unreachable.example",
            updatedAtEpochMs = 20L,
        )

        assertEquals("https://unreachable.example", updated.url)
        assertEquals("已加载页面标题", updated.title)
        assertEquals("group-1", updated.groupId)
        assertEquals(2, updated.position)
        assertEquals(true, updated.active)
        assertEquals(true, updated.desktopMode)
        assertEquals(20L, updated.updatedAtEpochMs)
    }
}
