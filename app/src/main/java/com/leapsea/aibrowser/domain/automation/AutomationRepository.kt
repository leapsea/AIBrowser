package com.leapsea.aibrowser.domain.automation

/**
 * 规则及订阅的持久化边界。
 * 自动化会话故意不在此接口中定义，避免进程重启后恢复依赖旧网页上下文的执行任务。
 */
interface AutomationRepository {
    fun listRules(): List<AutomationRule>
    fun findRule(id: String): AutomationRule?
    fun findMatchingRule(url: String, intent: String?): AutomationRule?
    fun setRuleEnabled(id: String, enabled: Boolean)
    fun replaceRulesFromSource(sourceUrl: String, rules: List<AutomationRule>)

    fun addSubscription(url: String, publicKeyPem: String): Long
    fun listSubscriptions(): List<RuleSubscription>
    fun markSubscriptionSynced(id: Long, epochMs: Long)
}
