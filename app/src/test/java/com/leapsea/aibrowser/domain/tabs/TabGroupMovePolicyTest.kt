package com.leapsea.aibrowser.domain.tabs

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TabGroupMovePolicyTest {
    @Test
    fun `same-group reorder never requires a warning`() {
        assertFalse(TabGroupMovePolicy.requiresWarning("a", "a", warningEnabled = true))
    }

    @Test
    fun `cross-group move warns unless the user suppressed it`() {
        assertTrue(TabGroupMovePolicy.requiresWarning("a", "b", warningEnabled = true))
        assertFalse(TabGroupMovePolicy.requiresWarning("a", "b", warningEnabled = false))
    }

    @Test
    fun `source group is deleted only after its last tab leaves`() {
        assertFalse(TabGroupMovePolicy.shouldDeleteSourceGroup("a", listOf("a", "b")))
        assertTrue(TabGroupMovePolicy.shouldDeleteSourceGroup("a", listOf("b")))
    }
}
