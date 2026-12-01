package com.leapsea.aibrowser.domain.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class PageAutomationRuleResolverTest {
    @Test
    fun `NodeLoc site rule takes priority over a structured rule`() {
        val result = PageAutomationRuleResolver.resolve(
            "https://www.nodeloc.com/latest",
            rule("fallback"),
        )

        assertEquals(AvailablePageAutomation.NodeLocAutoBrowse, result)
    }

    @Test
    fun `enabled repository match is used for other sites`() {
        val rule = rule("example")

        val result = PageAutomationRuleResolver.resolve("https://example.com/page", rule)

        assertTrue(result is AvailablePageAutomation.StructuredRule)
        assertSame(rule, (result as AvailablePageAutomation.StructuredRule).rule)
    }

    @Test
    fun `page without a match has no available automation`() {
        assertNull(PageAutomationRuleResolver.resolve("https://example.net", null))
    }

    @Test
    fun `lookalike and insecure NodeLoc hosts are rejected`() {
        assertNull(PageAutomationRuleResolver.resolve("https://nodeloc.com.example.org/latest", null))
        assertNull(PageAutomationRuleResolver.resolve("http://www.nodeloc.com/latest", null))
    }

    private fun rule(id: String) = AutomationRule(
        id = id,
        name = id,
        version = 1,
        enabled = true,
        sourceUrl = null,
        hostPattern = "example.com",
        intent = null,
        steps = listOf(RuleStep.Wait(1_000)),
    )
}
