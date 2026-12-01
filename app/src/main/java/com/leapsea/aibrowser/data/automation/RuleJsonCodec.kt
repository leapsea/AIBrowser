package com.leapsea.aibrowser.data.automation

import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.automation.AutomationRule
import com.leapsea.aibrowser.domain.automation.RuleStep
import com.leapsea.aibrowser.domain.automation.RuleValidator
import org.json.JSONArray
import org.json.JSONObject

object RuleJsonCodec {
    fun decodeFeed(json: String, sourceUrl: String): List<AutomationRule> {
        val root = parseObject(json)
        if (root.optInt("schemaVersion", -1) != 1) {
            throw AppError.InvalidInput("不支持的规则 schemaVersion")
        }
        val rulesArray = root.optJSONArray("rules")
            ?: throw AppError.InvalidInput("订阅缺少 rules")
        val rules = buildList {
            for (index in 0 until rulesArray.length()) {
                add(decodeRule(rulesArray.getJSONObject(index), sourceUrl))
            }
        }
        RuleValidator.validateFeed(rules)
        return rules
    }

    fun encodeSteps(steps: List<RuleStep>): String {
        val array = JSONArray()
        steps.forEach { step ->
            val item = JSONObject()
            when (step) {
                is RuleStep.Wait -> item.put("type", "wait").put("millis", step.millis)
                is RuleStep.Click -> item.put("type", "click").put("selector", step.selector)
                is RuleStep.Input -> item.put("type", "input").put("selector", step.selector).put("value", step.value)
                is RuleStep.Navigate -> item.put("type", "navigate").put("url", step.url)
                is RuleStep.ExtractText -> item.put("type", "extractText").put("selector", step.selector).put("key", step.key)
            }
            array.put(item)
        }
        return array.toString()
    }

    fun decodeSteps(json: String): List<RuleStep> {
        val array = runCatching { JSONArray(json) }
            .getOrElse { throw AppError.InvalidInput("规则步骤 JSON 无效") }
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.getJSONObject(index)
                add(
                    when (item.getString("type")) {
                        "wait" -> RuleStep.Wait(item.getLong("millis"))
                        "click" -> RuleStep.Click(item.getString("selector"))
                        "input" -> RuleStep.Input(item.getString("selector"), item.getString("value"))
                        "navigate" -> RuleStep.Navigate(item.getString("url"))
                        "extractText" -> RuleStep.ExtractText(item.getString("selector"), item.getString("key"))
                        else -> throw AppError.InvalidInput("规则包含未知动作")
                    }
                )
            }
        }
    }

    private fun decodeRule(item: JSONObject, sourceUrl: String) = AutomationRule(
        id = item.getString("id"),
        name = item.getString("name"),
        version = item.getInt("version"),
        enabled = item.optBoolean("enabled", true),
        sourceUrl = sourceUrl,
        hostPattern = item.getString("hostPattern"),
        intent = item.optString("intent").takeIf { it.isNotBlank() },
        steps = decodeSteps(item.getJSONArray("steps").toString()),
    )

    private fun parseObject(json: String): JSONObject = runCatching { JSONObject(json) }
        .getOrElse { throw AppError.InvalidInput("订阅 payload 不是有效 JSON") }
}

