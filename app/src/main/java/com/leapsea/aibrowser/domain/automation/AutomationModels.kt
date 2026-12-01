package com.leapsea.aibrowser.domain.automation

data class AutomationRule(
    val id: String,
    val name: String,
    val version: Int,
    val enabled: Boolean,
    val sourceUrl: String?,
    val hostPattern: String,
    val intent: String?,
    val steps: List<RuleStep>,
)

sealed interface RuleStep {
    data class Wait(val millis: Long) : RuleStep
    data class Click(val selector: String) : RuleStep
    data class Input(val selector: String, val value: String) : RuleStep
    data class Navigate(val url: String) : RuleStep
    data class ExtractText(val selector: String, val key: String) : RuleStep
}

enum class SessionStatus {
    RUNNING,
    WAITING_FOR_BROWSER,
    PAUSED,
    COMPLETED,
    FAILED,
}

data class AutomationSession(
    val tabId: String,
    val active: Boolean,
    val ruleId: String,
    val nextStepIndex: Int,
    val currentUrl: String,
    val status: SessionStatus,
    val updatedAtEpochMs: Long,
    val lastMessage: String? = null,
)

data class RuleSubscription(
    val id: Long = 0,
    val url: String,
    val publicKeyPem: String,
    val enabled: Boolean = true,
    val lastSyncEpochMs: Long? = null,
)
