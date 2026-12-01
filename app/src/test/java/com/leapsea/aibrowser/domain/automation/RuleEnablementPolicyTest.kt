package com.leapsea.aibrowser.domain.automation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleEnablementPolicyTest {
    @Test
    fun `subscription refresh preserves explicit local switch`() {
        val previous = rule(id = "rule-a", version = 1, enabled = false, name = "Old")
        val incoming = rule(id = "rule-a", version = 2, enabled = true, name = "New")

        val merged = RuleEnablementPolicy.merge(previous, incoming)

        assertEquals(2, merged.version)
        assertEquals("New", merged.name)
        assertFalse(merged.enabled)
    }

    @Test
    fun `new rule uses subscription default`() {
        assertTrue(RuleEnablementPolicy.merge(null, rule(enabled = true)).enabled)
        assertFalse(RuleEnablementPolicy.merge(null, rule(enabled = false)).enabled)
    }

    @Test
    fun `older subscription version cannot replace local rule`() {
        val previous = rule(version = 3, enabled = false, name = "Current")

        val merged = RuleEnablementPolicy.merge(previous, rule(version = 2, enabled = true, name = "Old"))

        assertEquals(previous, merged)
    }

    @Test
    fun `rules are grouped by normalized website and sorted by name`() {
        val grouped = RuleSiteGrouping.group(
            listOf(
                rule(id = "2", host = "Example.com", name = "Zulu"),
                rule(id = "3", host = "b.example", name = "Beta"),
                rule(id = "1", host = "example.COM", name = "Alpha"),
            )
        )

        assertEquals(listOf("b.example", "example.com"), grouped.map { it.hostPattern })
        assertEquals(listOf("Alpha", "Zulu"), grouped.last().rules.map { it.name })
    }

    private fun rule(
        id: String = "rule",
        version: Int = 1,
        enabled: Boolean = true,
        host: String = "example.com",
        name: String = "Rule",
    ) = AutomationRule(
        id = id,
        name = name,
        version = version,
        enabled = enabled,
        sourceUrl = "https://rules.example/feed",
        hostPattern = host,
        intent = null,
        steps = listOf(RuleStep.Wait(1_000)),
    )
}
