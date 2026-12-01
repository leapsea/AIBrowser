package com.leapsea.aibrowser.domain.miniwindow

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PictureInPictureKeepScreenOnPolicyTest {
    @Test
    fun `keeps screen on only for enabled visible started PiP`() {
        assertTrue(
            PictureInPictureKeepScreenOnPolicy.shouldKeepScreenOn(
                enabled = true,
                inPictureInPicture = true,
                started = true,
            ),
        )
    }

    @Test
    fun `disables screen on before PiP while stopped or when setting is off`() {
        assertFalse(PictureInPictureKeepScreenOnPolicy.shouldKeepScreenOn(true, false, true))
        assertFalse(PictureInPictureKeepScreenOnPolicy.shouldKeepScreenOn(true, true, false))
        assertFalse(PictureInPictureKeepScreenOnPolicy.shouldKeepScreenOn(false, true, true))
    }
}
