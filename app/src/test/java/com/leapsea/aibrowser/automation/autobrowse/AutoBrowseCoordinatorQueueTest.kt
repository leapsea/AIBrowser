package com.leapsea.aibrowser.automation.autobrowse

import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseMessage
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseQueueItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoBrowseCoordinatorQueueTest {
    @Test
    fun `active queue snapshot preserves execution order and notifies listeners`() {
        val coordinator = AutoBrowseCoordinator()
        val observedSizes = mutableListOf<Int>()
        coordinator.addListener { state -> observedSizes += state.upcomingTopics.size }
        coordinator.start("tab-1", "nodeloc", AutoBrowseMessage.WaitingForListReady)

        coordinator.replaceUpcomingTopics(
            listOf(
                AutoBrowseQueueItem("2", "Second topic"),
                AutoBrowseQueueItem("3", "Third topic"),
            )
        )

        assertEquals(listOf("2", "3"), coordinator.currentState().upcomingTopics.map { it.topicId })
        assertEquals(2, observedSizes.last())
    }

    @Test
    fun `snapshot is bounded and identical update is not published twice`() {
        val coordinator = AutoBrowseCoordinator()
        var callbackCount = 0
        coordinator.addListener { callbackCount += 1 }
        coordinator.start("tab-1", "nodeloc", AutoBrowseMessage.WaitingForListReady)
        val oversized = (1..205).map { AutoBrowseQueueItem(it.toString(), "Topic $it") }

        coordinator.replaceUpcomingTopics(oversized)
        val countAfterFirstUpdate = callbackCount
        coordinator.replaceUpcomingTopics(oversized)

        assertEquals(200, coordinator.currentState().upcomingTopics.size)
        assertEquals(countAfterFirstUpdate, callbackCount)
    }

    @Test
    fun `stopping clears queue and inactive replacement is ignored`() {
        val coordinator = AutoBrowseCoordinator()
        coordinator.start("tab-1", "nodeloc", AutoBrowseMessage.WaitingForListReady)
        coordinator.replaceUpcomingTopics(listOf(AutoBrowseQueueItem("2", "Second topic")))

        coordinator.stop()
        coordinator.replaceUpcomingTopics(listOf(AutoBrowseQueueItem("3", "Third topic")))

        assertTrue(coordinator.currentState().upcomingTopics.isEmpty())
    }
}
