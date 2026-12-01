package com.leapsea.aibrowser.data.adblock

import com.leapsea.aibrowser.core.AppError
import org.json.JSONArray
import org.json.JSONObject

data class CosmeticFilterRuleDefinition(
    val id: String,
    val topFrameHostSuffix: String,
    val selector: String,
)

/** 只接受单一 class selector，避免规则资源逃逸到 CSS 声明或可执行上下文。 */
object CosmeticFilterRuleJsonCodec {
    private const val MAX_RULES = 2_000

    fun decode(json: String): List<CosmeticFilterRuleDefinition> {
        val root = runCatching { JSONObject(json) }
            .getOrElse { throw invalid("外观过滤规则 JSON 无效") }
        root.requireOnlyKeys("外观过滤规则", ROOT_FIELDS)
        if (root.requireInt("schemaVersion") != 1) throw invalid("不支持的外观过滤规则版本")
        val array = root.requireArray("rules")
        if (array.length() > MAX_RULES) throw invalid("外观过滤规则数量超出限制")
        val rules = List(array.length()) { index -> decodeRule(array, index) }
        if (rules.map { it.id }.toSet().size != rules.size) throw invalid("外观过滤规则 id 重复")
        return rules
    }

    private fun decodeRule(array: JSONArray, index: Int): CosmeticFilterRuleDefinition {
        val item = runCatching { array.getJSONObject(index) }
            .getOrElse { throw invalid("外观过滤规则第 ${index + 1} 项无效") }
        item.requireOnlyKeys("外观过滤规则第 ${index + 1} 项", RULE_FIELDS)
        return CosmeticFilterRuleDefinition(
            id = item.requireString("id", RULE_ID_PATTERN),
            topFrameHostSuffix = item.requireString("topFrameHostSuffix", HOST_PATTERN).lowercase(),
            selector = item.requireString("selector", CLASS_SELECTOR_PATTERN),
        )
    }

    private fun JSONObject.requireOnlyKeys(description: String, expected: Set<String>) {
        if (keys().asSequence().toSet() != expected) throw invalid("$description 字段不受支持")
    }

    private fun JSONObject.requireString(name: String, pattern: Regex): String {
        val value = opt(name)
        if (value !is String || !pattern.matches(value)) throw invalid("$name 字段无效")
        return value
    }

    private fun JSONObject.requireInt(name: String): Int =
        opt(name) as? Int ?: throw invalid("$name 必须是整数")

    private fun JSONObject.requireArray(name: String): JSONArray =
        opt(name) as? JSONArray ?: throw invalid("$name 必须是数组")

    private fun invalid(message: String) = AppError.InvalidInput(message)

    private val ROOT_FIELDS = setOf("schemaVersion", "rules")
    private val RULE_FIELDS = setOf("id", "topFrameHostSuffix", "selector")
    private val RULE_ID_PATTERN = Regex("[a-z][a-z0-9_-]{0,63}")
    private val CLASS_SELECTOR_PATTERN = Regex("\\.[A-Za-z_][A-Za-z0-9_-]{0,127}")
    private val HOST_PATTERN = Regex(
        "(?:[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?\\.)+" +
            "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?",
        RegexOption.IGNORE_CASE,
    )
}
