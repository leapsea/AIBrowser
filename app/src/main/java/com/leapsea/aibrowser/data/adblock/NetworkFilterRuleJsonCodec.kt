package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.adblock.NetworkFilterAction
import org.json.JSONArray
import org.json.JSONObject

data class NetworkFilterRuleDefinition(
    val id: String,
    val action: NetworkFilterAction,
    val requestHostSuffix: String,
)

object NetworkFilterRuleJsonCodec {
    private const val MAX_RULES = 10_000

    fun decode(json: String): List<NetworkFilterRuleDefinition> {
        val root = runCatching { JSONObject(json) }
            .getOrElse { throw invalid("网络过滤规则 JSON 无效") }
        root.requireOnlyKeys("网络过滤规则", ROOT_FIELDS)
        if (root.requireInt("schemaVersion") != 1) throw invalid("不支持的网络过滤规则版本")
        val array = root.requireArray("rules")
        if (array.length() > MAX_RULES) throw invalid("网络过滤规则数量超出限制")
        val rules = List(array.length()) { index -> decodeRule(array, index) }
        if (rules.map { it.id }.toSet().size != rules.size) throw invalid("网络过滤规则 id 重复")
        return rules
    }

    private fun decodeRule(array: JSONArray, index: Int): NetworkFilterRuleDefinition {
        val item = runCatching { array.getJSONObject(index) }
            .getOrElse { throw invalid("网络过滤规则第 ${index + 1} 项无效") }
        item.requireOnlyKeys("网络过滤规则第 ${index + 1} 项", RULE_FIELDS)
        val action = when (item.requireString("action")) {
            "allow" -> NetworkFilterAction.ALLOW
            "block" -> NetworkFilterAction.BLOCK
            else -> throw invalid("网络过滤动作无效")
        }
        return NetworkFilterRuleDefinition(
            id = item.requireString("id", RULE_ID_PATTERN),
            action = action,
            requestHostSuffix = item.requireString("requestHostSuffix", HOST_PATTERN).lowercase(),
        )
    }

    private fun JSONObject.requireOnlyKeys(description: String, expected: Set<String>) {
        if (keys().asSequence().toSet() != expected) throw invalid("$description 字段不受支持")
    }

    private fun JSONObject.requireString(name: String, pattern: Regex? = null): String {
        val value = opt(name)
        if (value !is String || value.isBlank() || (pattern != null && !pattern.matches(value))) {
            throw invalid("$name 字段无效")
        }
        return value
    }

    private fun JSONObject.requireInt(name: String): Int =
        opt(name) as? Int ?: throw invalid("$name 必须是整数")

    private fun JSONObject.requireArray(name: String): JSONArray =
        opt(name) as? JSONArray ?: throw invalid("$name 必须是数组")

    private fun invalid(message: String) = AppError.InvalidInput(message)

    private val ROOT_FIELDS = setOf("schemaVersion", "rules")
    private val RULE_FIELDS = setOf("id", "action", "requestHostSuffix")
    private val RULE_ID_PATTERN = Regex("[a-z][a-z0-9_-]{0,63}")
    private val HOST_PATTERN = Regex(
        "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+" +
            "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?",
        RegexOption.IGNORE_CASE,
    )
}
