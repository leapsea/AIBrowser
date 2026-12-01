package com.leapsea.aibrowser.domain.theme

import org.junit.Assert.assertEquals
import org.junit.Test

class ThemePaletteTest {
    @Test
    fun `stable storage keys restore every palette`() {
        ThemePalette.entries.forEach { palette ->
            assertEquals(palette, ThemePalette.fromStorageKey(palette.storageKey))
        }
    }

    @Test
    fun `missing or unknown palette falls back to indigo`() {
        assertEquals(ThemePalette.INDIGO, ThemePalette.fromStorageKey(null))
        assertEquals(ThemePalette.INDIGO, ThemePalette.fromStorageKey("removed-palette"))
    }
}
