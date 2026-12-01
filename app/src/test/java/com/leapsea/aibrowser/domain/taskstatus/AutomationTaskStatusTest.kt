package com.leapsea.aibrowser.domain.taskstatus

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class AutomationTaskStatusTest {
    @Test
    fun `overview exposes size independent projections`() {
        val tasks = listOf(task("first"), task("second"), task("third"))
        val overview = AutomationTaskOverview(tasks = tasks, updatedAtEpochMs = 3)

        assertEquals(3, overview.activeTaskCount)
        assertEquals("first", overview.primaryTask()?.taskId)
        assertEquals(listOf("first", "second"), overview.tasksForCapacity(2).map { it.taskId })
        assertEquals(emptyList<AutomationTaskSnapshot>(), overview.tasksForCapacity(0))
    }

    @Test
    fun `snapshot rejects labels unsafe for compact surfaces`() {
        assertThrows(IllegalArgumentException::class.java) {
            task("unsafe", label = "line one\nline two")
        }
    }

    @Test
    fun `overview rejects duplicate task ids`() {
        assertThrows(IllegalArgumentException::class.java) {
            AutomationTaskOverview(
                tasks = listOf(task("duplicate"), task("duplicate")),
                updatedAtEpochMs = 1,
            )
        }
    }

    private fun task(id: String, label: String = "Automation") = AutomationTaskSnapshot(
        taskId = id,
        tabId = "tab-$id",
        kind = AutomationTaskKind.STRUCTURED_RULE,
        phase = AutomationTaskPhase.RUNNING,
        sourceId = "source-$id",
        displayLabel = label,
        progress = AutomationTaskProgress(1, 3, 0),
        updatedAtEpochMs = 1,
    )
}
