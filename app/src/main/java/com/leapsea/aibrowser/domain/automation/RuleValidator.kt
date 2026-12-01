package com.leapsea.aibrowser.domain.automation

import com.leapsea.aibrowser.core.AppError
import java.net.URI

object RuleValidator {
    private const val MAX_RULES_PER_FEED = 1_000
    private const val MAX_STEPS = 100
    private const val MAX_TEXT_LENGTH = 4_096
    private const val MAX_WAIT_MS = 60_000L

    fun validateFeed(rules: List<AutomationRule>) {
        if (rules.size > MAX_RULES_PER_FEED) {
            throw AppError.InvalidInput("单个订阅最多包含 $MAX_RULES_PER_FEED 条规则")
        }
        rules.forEach(::validateRule)
        if (rules.map { it.id }.toSet().size != rules.size) {
            throw AppError.InvalidInput("订阅中存在重复规则 ID")
        }
    }

    fun validateRule(rule: AutomationRule) {
        requireText(rule.id, "规则 ID")
        requireText(rule.name, "规则名称")
        requireText(rule.hostPattern, "域名模式")
        if (rule.version < 1) throw AppError.InvalidInput("规则版本必须大于 0")
        if (rule.steps.isEmpty() || rule.steps.size > MAX_STEPS) {
            throw AppError.InvalidInput("规则步骤数量必须在 1..$MAX_STEPS 之间")
        }
        if (!rule.hostPattern.matches(Regex("^[A-Za-z0-9.*-]+$"))) {
            throw AppError.InvalidInput("域名模式包含非法字符")
        }
        rule.steps.forEach { step ->
            when (step) {
                is RuleStep.Wait -> if (step.millis !in 0..MAX_WAIT_MS) {
                    throw AppError.InvalidInput("等待时间必须在 0..$MAX_WAIT_MS ms")
                }
                is RuleStep.Click -> requireText(step.selector, "CSS selector")
                is RuleStep.Input -> {
                    requireText(step.selector, "CSS selector")
                    requireText(step.value, "输入值")
                }
                is RuleStep.Navigate -> requireHttpUrl(step.url)
                is RuleStep.ExtractText -> {
                    requireText(step.selector, "CSS selector")
                    requireText(step.key, "提取字段名")
                }
            }
        }
    }

    fun requireHttpUrl(value: String): URI {
        val uri = runCatching { URI(value) }
            .getOrElse { throw AppError.InvalidInput("无效网址") }
        if (uri.scheme !in setOf("http", "https") || uri.host.isNullOrBlank()) {
            throw AppError.InvalidInput("只允许有效的 HTTP(S) 网址")
        }
        return uri
    }

    private fun requireText(value: String, field: String) {
        if (value.isBlank() || value.length > MAX_TEXT_LENGTH) {
            throw AppError.InvalidInput("$field 不能为空且长度不能超过 $MAX_TEXT_LENGTH")
        }
    }
}

