package com.leapsea.aibrowser.domain.translation

import org.junit.Assert.assertEquals
import org.junit.Test

class TranslationTextPolicyTest {
    @Test
    fun `translation keeps DOM boundary whitespace`() {
        assertEquals("  你好世界\n", TranslationTextPolicy.restoreBoundaryWhitespace("  Hello world\n", "你好世界"))
        assertEquals("Hello world", TranslationTextPolicy.translatableCore("\tHello world  "))
    }

    @Test
    fun `whitespace only node remains unchanged`() {
        assertEquals(" \n\t", TranslationTextPolicy.restoreBoundaryWhitespace(" \n\t", "ignored"))
    }
}
