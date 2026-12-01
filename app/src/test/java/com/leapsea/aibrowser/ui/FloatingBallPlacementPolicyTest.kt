package com.leapsea.aibrowser.ui

import com.leapsea.aibrowser.ui.browser.FloatingBallPlacementPolicy

import org.junit.Assert.assertEquals
import org.junit.Test

class FloatingBallPlacementPolicyTest {
    @Test
    fun `ball bottom stays eight pixels above panel top`() {
        val top = FloatingBallPlacementPolicy.topAbovePanel(
            panelTop = 500f,
            ballHeight = 58,
            gap = 8,
            containerHeight = 800,
        )

        assertEquals(434f, top)
        assertEquals(8f, 500f - (top + 58f))
    }

    @Test
    fun `placement remains inside short containers`() {
        assertEquals(
            0f,
            FloatingBallPlacementPolicy.topAbovePanel(
                panelTop = 40f,
                ballHeight = 58,
                gap = 8,
                containerHeight = 100,
            ),
        )
    }
}
