package com.leapsea.aibrowser.domain.automation

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FloatingBallVisibilityPolicyTest {
    @Test
    fun `hidden on pages without any ai task`() {
        assertFalse(visible(hasPageAutomation = false, currentTabTaskActive = false))
    }

    @Test
    fun `shown on pages with an available ai task`() {
        assertTrue(visible(hasPageAutomation = true, currentTabTaskActive = false))
    }

    @Test
    fun `stays visible while the current tab runs a task`() {
        assertTrue(visible(hasPageAutomation = false, currentTabTaskActive = true))
    }

    @Test
    fun `home page and tab panel always hide the ball`() {
        assertFalse(visible(internalHome = true, hasPageAutomation = true, currentTabTaskActive = true))
        assertFalse(visible(tabPanelVisible = true, hasPageAutomation = true, currentTabTaskActive = true))
    }

    @Test
    fun `only nodeloc https pages provide the built in task`() {
        assertTrue(PageAutomationRuleResolver.resolve("https://www.nodeloc.com/t/1", null) != null)
        assertTrue(PageAutomationRuleResolver.resolve("https://www.bing.com/search?q=a", null) == null)
        assertTrue(PageAutomationRuleResolver.resolve("http://nodeloc.com/", null) == null)
    }

    private fun visible(
        internalHome: Boolean = false,
        tabPanelVisible: Boolean = false,
        hasPageAutomation: Boolean,
        currentTabTaskActive: Boolean,
    ) = FloatingBallVisibilityPolicy.isVisible(internalHome, tabPanelVisible, hasPageAutomation, currentTabTaskActive)
}
