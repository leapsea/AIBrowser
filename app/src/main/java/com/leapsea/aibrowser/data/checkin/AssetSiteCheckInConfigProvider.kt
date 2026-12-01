package com.leapsea.aibrowser.data.checkin

import android.content.Context
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.checkin.SiteCheckInConfig
import com.leapsea.aibrowser.domain.checkin.SiteCheckInConfigProvider
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI

/**
 * 独立签到配置的本地兜底 Provider。
 */
class AssetSiteCheckInConfigProvider private constructor(
    private val config: SiteCheckInConfig,
) : SiteCheckInConfigProvider {
    constructor(
        context: Context,
        assetPath: String = "automation/nodeloc_check_in_v1.json",
    ) : this(loadAssetConfig(context, assetPath))

    /** JVM 契约测试不依赖 Android Context，但仍复用生产解析和校验路径。 */
    internal constructor(json: String) : this(parseAssetConfig(json))

    override fun load(siteId: String): SiteCheckInConfig {
        if (siteId != config.siteId) throw AppError.InvalidInput("没有站点 $siteId 的签到配置")
        return config
    }
}

private fun loadAssetConfig(context: Context, assetPath: String): SiteCheckInConfig {
    val json = runCatching {
        context.assets.open(assetPath).bufferedReader().use { it.readText() }
    }.getOrElse {
        throw AppError.InvalidInput("无法加载内置签到配置")
    }
    return parseAssetConfig(json)
}

private fun parseAssetConfig(json: String): SiteCheckInConfig {
    val root = runCatching { JSONObject(json) }
        .getOrElse { throw AppError.InvalidInput("签到配置 JSON 无效") }
    FORBIDDEN_FIELDS.firstOrNull(root::has)?.let {
        throw AppError.InvalidInput("签到配置禁止定时、开关或重试字段: $it")
    }
    val config = SiteCheckInConfig(
        schemaVersion = root.optInt("schemaVersion", -1),
        siteId = root.getString("siteId"),
        entryUrl = root.getString("entryUrl"),
        allowedHosts = root.getJSONArray("allowedHosts").toStringSet(),
        buttonSelector = root.getString("buttonSelector"),
        checkedInClass = root.getString("checkedInClass"),
        successTextRegexes = root.getJSONArray("successTextRegexes").toStringList(),
        pageReadyDelayMs = root.getLong("pageReadyDelayMs"),
        resultSettleDelayMs = root.getLong("resultSettleDelayMs"),
        executionTimeoutMs = root.getLong("executionTimeoutMs"),
    )
    validateAssetConfig(config)
    return config
}

private fun validateAssetConfig(config: SiteCheckInConfig) {
    if (config.schemaVersion != 1) throw AppError.InvalidInput("不支持的签到配置版本")
    if (config.siteId.isBlank() || config.siteId.length > 80) {
        throw AppError.InvalidInput("签到站点 ID 无效")
    }
    val entryUri = runCatching { URI(config.entryUrl) }.getOrNull()
    if (entryUri?.scheme != "https" || entryUri.host?.lowercase() !in config.allowedHosts) {
        throw AppError.InvalidInput("签到入口必须是允许站点的 HTTPS 地址")
    }
    if (config.allowedHosts.isEmpty() || config.allowedHosts.size > 8 ||
        config.allowedHosts.any { it.isBlank() || it.length > 253 }
    ) {
        throw AppError.InvalidInput("签到允许站点无效")
    }
    if (config.buttonSelector.isBlank() || config.buttonSelector.length > 300 ||
        config.checkedInClass.isBlank() || config.checkedInClass.length > 80
    ) {
        throw AppError.InvalidInput("签到页面选择器无效")
    }
    if (config.successTextRegexes.isEmpty() || config.successTextRegexes.size > 12) {
        throw AppError.InvalidInput("签到成功规则无效")
    }
    config.successTextRegexes.forEach {
        runCatching { Regex(it, RegexOption.IGNORE_CASE) }
            .getOrElse { throw AppError.InvalidInput("签到成功文案正则无效") }
    }
    if (config.pageReadyDelayMs !in 500L..15_000L ||
        config.resultSettleDelayMs !in 500L..15_000L ||
        config.executionTimeoutMs !in 5_000L..60_000L ||
        config.pageReadyDelayMs + config.resultSettleDelayMs >= config.executionTimeoutMs
    ) {
        throw AppError.InvalidInput("签到单次执行等待时间无效")
    }
}

private val FORBIDDEN_FIELDS = setOf(
    "enabled",
    "initialDelayMs",
    "fallbackIntervalMs",
    "retry",
    "retryCount",
    "retryIntervalMs",
)

private fun JSONArray.toStringList(): List<String> = List(length()) { index -> getString(index) }

private fun JSONArray.toStringSet(): Set<String> = toStringList().map(String::lowercase).toSet()
