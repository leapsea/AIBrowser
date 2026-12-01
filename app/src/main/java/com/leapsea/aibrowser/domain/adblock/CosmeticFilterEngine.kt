package com.leapsea.aibrowser.domain.adblock

import java.net.URI
import java.util.Locale

data class CompiledCosmeticFilterRule(
    val pluginId: String,
    val ruleId: String,
    val topFrameHostSuffix: String,
    val selector: String,
    val priority: Int,
    val sourceOrder: Int,
)

data class CosmeticFilterStyle(
    val id: String,
    val topFrameHostSuffix: String,
    val selectors: List<String>,
) {
    val allowedOriginRules: Set<String> = setOf(
        "https://$topFrameHostSuffix",
        "https://*.$topFrameHostSuffix",
    )

    val css: String = selectors.joinToString(",\n", postfix = " { display: none !important; }")
}

/**
 * 为 WebView 提供只读的站点外观规则快照。规则已在数据层限制为单一 class selector，
 * 因此此处可以安全地合并为 CSS，而不允许插件注入任意脚本或 CSS 声明。
 */
class CosmeticFilterEngine(rules: List<CompiledCosmeticFilterRule>) {
    private val styles: List<CosmeticFilterStyle> = rules
        .sortedWith(
            compareByDescending<CompiledCosmeticFilterRule> { it.priority }
                .thenBy { it.pluginId }
                .thenBy { it.sourceOrder },
        )
        .groupBy(CompiledCosmeticFilterRule::topFrameHostSuffix)
        .map { (hostSuffix, matchingRules) ->
            CosmeticFilterStyle(
                id = "aibrowser-cosmetic-${hostSuffix.replace('.', '-')}",
                topFrameHostSuffix = hostSuffix,
                selectors = matchingRules.map(CompiledCosmeticFilterRule::selector).distinct(),
            )
        }

    fun allStyles(): List<CosmeticFilterStyle> = styles

    fun stylesFor(pageUrl: String?): List<CosmeticFilterStyle> {
        val host = pageUrl.toSafeHttpsHost() ?: return emptyList()
        return styles.filter { host.matchesSuffix(it.topFrameHostSuffix) }
    }

    fun isEmpty(): Boolean = styles.isEmpty()

    private fun String?.toSafeHttpsHost(): String? {
        val uri = runCatching { URI(this) }.getOrNull() ?: return null
        return uri.host
            ?.takeIf { uri.scheme.equals("https", ignoreCase = true) && uri.userInfo == null }
            ?.lowercase(Locale.ROOT)
    }

    private fun String.matchesSuffix(suffix: String): Boolean = this == suffix || endsWith(".$suffix")

    companion object {
        fun disabled(): CosmeticFilterEngine = CosmeticFilterEngine(emptyList())
    }
}
