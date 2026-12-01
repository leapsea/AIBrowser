package com.leapsea.aibrowser.domain.automation

import com.leapsea.aibrowser.core.AppError
import org.junit.Assert.assertEquals
import org.junit.Test

class RuleValidatorTest {
    @Test
    fun acceptsHttpsUrl() {
        assertEquals("example.com", RuleValidator.requireHttpUrl("https://example.com/path").host)
    }

    @Test(expected = AppError.InvalidInput::class)
    fun rejectsJavascriptUrl() {
        RuleValidator.requireHttpUrl("javascript:alert(1)")
    }

    @Test(expected = AppError.InvalidInput::class)
    fun rejectsUnknownHostPatternCharacters() {
        RuleValidator.validateRule(
            AutomationRule(
                id = "bad",
                name = "bad",
                version = 1,
                enabled = true,
                sourceUrl = null,
                hostPattern = "https://example.com",
                intent = null,
                steps = listOf(RuleStep.Wait(1)),
            )
        )
    }
}
