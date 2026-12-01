package com.leapsea.aibrowser.domain.automation

import java.net.URI

sealed interface AvailablePageAutomation {
    data object NodeLocAutoBrowse : AvailablePageAutomation
    data class StructuredRule(val rule: AutomationRule) : AvailablePageAutomation
}

/** 为当前页面选出悬浮球菜单中显示的唯一动作。 */
object PageAutomationRuleResolver {
    private val nodeLocHosts = setOf("nodeloc.com", "www.nodeloc.com")

    fun resolve(url: String?, matchedRule: AutomationRule?): AvailablePageAutomation? {
        if (isNodeLocPage(url)) return AvailablePageAutomation.NodeLocAutoBrowse
        return matchedRule?.let(AvailablePageAutomation::StructuredRule)
    }

    fun isNodeLocPage(url: String?): Boolean {
        val uri = runCatching { URI(url.orEmpty()) }.getOrNull() ?: return false
        return uri.scheme.equals("https", ignoreCase = true) &&
            uri.host?.lowercase() in nodeLocHosts
    }
}
