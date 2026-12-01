package com.leapsea.aibrowser.domain.automation

/** 签名订阅刷新规则内容时，保留用户在本地显式设置的开关选择。 */
object RuleEnablementPolicy {
    fun merge(previous: AutomationRule?, incoming: AutomationRule): AutomationRule {
        if (previous != null && previous.version > incoming.version) return previous
        return incoming.copy(enabled = previous?.enabled ?: incoming.enabled)
    }
}

data class RuleSiteGroup(
    val hostPattern: String,
    val rules: List<AutomationRule>,
)

object RuleSiteGrouping {
    fun group(rules: List<AutomationRule>): List<RuleSiteGroup> = rules
        .groupBy { it.hostPattern.lowercase() }
        .toSortedMap()
        .map { (host, siteRules) ->
            RuleSiteGroup(
                hostPattern = host,
                rules = siteRules.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name }),
            )
        }
}
