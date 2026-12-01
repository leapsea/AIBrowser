package com.leapsea.aibrowser.data.autobrowse

import android.content.Context
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.domain.autobrowse.AutoBrowseTiming
import com.leapsea.aibrowser.domain.autobrowse.RedEnvelopeReplyConfig
import com.leapsea.aibrowser.domain.autobrowse.RelatedTopicDiscoveryConfig
import com.leapsea.aibrowser.domain.autobrowse.SiteAutoBrowseConfig
import com.leapsea.aibrowser.domain.autobrowse.SiteAutoBrowseConfigProvider
import com.leapsea.aibrowser.domain.autobrowse.TopicConstraints
import com.leapsea.aibrowser.domain.autobrowse.TopicRankerConfig
import com.leapsea.aibrowser.domain.autobrowse.TopicSelectors
import org.json.JSONArray
import org.json.JSONObject

/** 本地兜底提供者；未来带签名的云端提供者可在失败时回退到这里。 */
class AssetSiteAutoBrowseConfigProvider(
    context: Context,
    private val assetPath: String = "automation/nodeloc_auto_browse_v1.json",
) : SiteAutoBrowseConfigProvider {
    private val config: SiteAutoBrowseConfig = parse(
        runCatching { context.assets.open(assetPath).bufferedReader().use { it.readText() } }
            .getOrElse { throw AppError.InvalidInput("无法加载内置自动浏览配置") }
    )

    override fun load(siteId: String): SiteAutoBrowseConfig {
        if (siteId != config.siteId) throw AppError.InvalidInput("没有站点 $siteId 的自动浏览配置")
        return config
    }

    internal fun parse(json: String): SiteAutoBrowseConfig {
        val root = runCatching { JSONObject(json) }
            .getOrElse { throw AppError.InvalidInput("自动浏览配置 JSON 无效") }
        val schemaVersion = root.optInt("schemaVersion", -1)
        if (schemaVersion != 1) throw AppError.InvalidInput("不支持的自动浏览配置版本")
        val selectors = root.getJSONObject("selectors")
        val constraints = root.getJSONObject("constraints")
        val timing = root.getJSONObject("timing")
        val redEnvelopeReply = root.getJSONObject("redEnvelopeReply")
        val relatedTopics = root.getJSONObject("relatedTopics")
        val model = root.getJSONObject("model")
        val weights = model.getJSONObject("weights")
        return SiteAutoBrowseConfig(
            schemaVersion = schemaVersion,
            siteId = root.getString("siteId"),
            listUrl = root.getString("listUrl"),
            selectors = TopicSelectors(
                row = selectors.getString("row"),
                link = selectors.getString("link"),
                title = selectors.getString("title"),
                excerpt = selectors.getString("excerpt"),
                category = selectors.getString("category"),
                replies = selectors.getString("replies"),
                topicIdAttribute = selectors.getString("topicIdAttribute"),
                unseenClass = selectors.getString("unseenClass"),
                restrictedRowSelectors = selectors.getJSONArray("restrictedRowSelectors").toStringList(),
            ),
            constraints = TopicConstraints(
                allowedHosts = constraints.getJSONArray("allowedHosts").toStringSet(),
                topicUrlRegex = constraints.getString("topicUrlRegex"),
                minTitleLength = constraints.getInt("minTitleLength"),
                excludedTitleRegexes = constraints.getJSONArray("excludedTitleRegexes").toStringList(),
                excludedCategorySlugs = constraints.getJSONArray("excludedCategorySlugs").toStringSet(),
                restrictedPageTextRegexes =
                    constraints.getJSONArray("restrictedPageTextRegexes").toStringList(),
            ),
            timing = AutoBrowseTiming(
                totalDwellTimeMs = timing.getLong("totalDwellTimeMs"),
                dwellTimeJitterMs = timing.getLong("dwellTimeJitterMs"),
                scrollIntervalMs = timing.getLong("scrollIntervalMs"),
                scrollIntervalJitterMs = timing.getLong("scrollIntervalJitterMs"),
                scrollViewportRatio = timing.getDouble("scrollViewportRatio"),
                listReloadIntervalMs = timing.getLong("listReloadIntervalMs"),
                listReadyDelayMs = timing.getLong("listReadyDelayMs"),
                topicReadyDelayMs = timing.getLong("topicReadyDelayMs"),
                restrictedExitDelayMs = timing.getLong("restrictedExitDelayMs"),
                maxCandidates = timing.getInt("maxCandidates"),
                maxTopicsPerCycle = timing.getInt("maxTopicsPerCycle"),
            ),
            redEnvelopeReply = RedEnvelopeReplyConfig(
                enabled = redEnvelopeReply.getBoolean("enabled"),
                envelopeSelector = redEnvelopeReply.getString("envelopeSelector"),
                exhaustedClass = redEnvelopeReply.getString("exhaustedClass"),
                remainingValueSelector = redEnvelopeReply.getString("remainingValueSelector"),
                postEndpoint = redEnvelopeReply.getString("postEndpoint"),
                neutralComments = redEnvelopeReply.getJSONArray("neutralComments").toStringList(),
                requestTimeoutMs = redEnvelopeReply.getLong("requestTimeoutMs"),
                submitSettleDelayMs = redEnvelopeReply.getLong("submitSettleDelayMs"),
            ),
            relatedTopics = RelatedTopicDiscoveryConfig(
                enabled = relatedTopics.getBoolean("enabled"),
                containerSelector = relatedTopics.getString("containerSelector"),
                listSelector = relatedTopics.getString("listSelector"),
                rowSelector = relatedTopics.getString("rowSelector"),
                headingSelector = relatedTopics.getString("headingSelector"),
                headingTextRegexes = relatedTopics.getJSONArray("headingTextRegexes").toStringList(),
                maxCandidates = relatedTopics.getInt("maxCandidates"),
                maxAppendsPerTopic = relatedTopics.getInt("maxAppendsPerTopic"),
                maxQueueSize = relatedTopics.getInt("maxQueueSize"),
                selectionPrompt = relatedTopics.getString("selectionPrompt"),
            ),
            model = TopicRankerConfig(
                modelType = model.getString("type"),
                version = model.getInt("version"),
                selectionPrompt = model.getString("selectionPrompt"),
                postPrompt = model.getString("postPrompt"),
                bias = model.optDouble("bias", 0.0),
                weights = buildMap {
                    weights.keys().forEach { name -> put(name, weights.getDouble(name)) }
                },
            ),
        ).also(::validate)
    }

    private fun validate(config: SiteAutoBrowseConfig) {
        if (config.model.modelType != "linear-topic-ranker" || config.model.version != 1) {
            throw AppError.InvalidInput("不支持的帖子抽取模型")
        }
        if (config.selectors.restrictedRowSelectors.isEmpty() ||
            config.selectors.restrictedRowSelectors.any(String::isBlank)
        ) {
            throw AppError.InvalidInput("受限主题列表选择器不能为空")
        }
        if (config.timing.totalDwellTimeMs !in 15_000L..600_000L) {
            throw AppError.InvalidInput("帖子停留时间必须在 15 秒到 10 分钟之间")
        }
        if (
            config.timing.dwellTimeJitterMs !in 0L..120_000L ||
            config.timing.totalDwellTimeMs - config.timing.dwellTimeJitterMs < 15_000L ||
            config.timing.totalDwellTimeMs + config.timing.dwellTimeJitterMs > 600_000L
        ) {
            throw AppError.InvalidInput("帖子停留抖动必须保证实际阅读窗口在 15 秒到 10 分钟之间")
        }
        if (config.timing.scrollIntervalMs !in 2_000L..60_000L) {
            throw AppError.InvalidInput("滚动间隔必须在 2 到 60 秒之间")
        }
        if (
            config.timing.scrollIntervalJitterMs !in 0L..30_000L ||
            config.timing.scrollIntervalMs - config.timing.scrollIntervalJitterMs < 1_000L
        ) {
            throw AppError.InvalidInput("滚动抖动必须保证最短间隔不少于 1 秒")
        }
        if (config.timing.scrollViewportRatio !in 0.1..1.0) {
            throw AppError.InvalidInput("滚动比例必须在 0.1 到 1.0 之间")
        }
        if (config.timing.maxCandidates !in 1..100 || config.timing.maxTopicsPerCycle !in 1..50) {
            throw AppError.InvalidInput("候选帖子数量超出允许范围")
        }
        val replyConfig = config.redEnvelopeReply
        val replySelectors = listOf(
            replyConfig.envelopeSelector,
            replyConfig.remainingValueSelector,
        )
        if (replySelectors.any { it.isBlank() || it.length > 300 } ||
            replyConfig.exhaustedClass.isBlank() || replyConfig.exhaustedClass.length > 80
        ) {
            throw AppError.InvalidInput("Red Envelope 选择器配置无效")
        }
        if (replyConfig.neutralComments.isEmpty() || replyConfig.neutralComments.size > 12 ||
            replyConfig.neutralComments.any { it.isBlank() || it.length > 24 || '\n' in it || '\r' in it }
        ) {
            throw AppError.InvalidInput("Red Envelope 中性评论配置无效")
        }
        // 自动回复端点不接受绝对 URL 或可配置跨域路径，页面 Cookie 只能发回当前 Discourse。
        if (replyConfig.postEndpoint != "/posts") {
            throw AppError.InvalidInput("Red Envelope 回复端点无效")
        }
        if (replyConfig.requestTimeoutMs !in 3_000L..30_000L ||
            replyConfig.submitSettleDelayMs !in 1_000L..30_000L
        ) {
            throw AppError.InvalidInput("Red Envelope 回复等待时间无效")
        }
        config.constraints.restrictedPageTextRegexes.forEach {
            runCatching { Regex(it, RegexOption.IGNORE_CASE) }
                .getOrElse { throw AppError.InvalidInput("受限页面正则无效") }
        }
        val relatedConfig = config.relatedTopics
        val relatedSelectors = listOf(
            relatedConfig.containerSelector,
            relatedConfig.listSelector,
            relatedConfig.rowSelector,
            relatedConfig.headingSelector,
        )
        if (relatedSelectors.any { it.isBlank() || it.length > 300 }) {
            throw AppError.InvalidInput("页尾主题选择器配置无效")
        }
        if (relatedConfig.headingTextRegexes.isEmpty() || relatedConfig.headingTextRegexes.size > 8) {
            throw AppError.InvalidInput("页尾主题标题规则配置无效")
        }
        if (relatedConfig.maxCandidates !in 1..50 ||
            relatedConfig.maxAppendsPerTopic !in 1..20 ||
            relatedConfig.maxQueueSize !in 8..200 ||
            relatedConfig.maxAppendsPerTopic > relatedConfig.maxQueueSize
        ) {
            throw AppError.InvalidInput("页尾主题队列数量配置无效")
        }
        if (relatedConfig.selectionPrompt.isBlank() || relatedConfig.selectionPrompt.length > 2_000) {
            throw AppError.InvalidInput("页尾主题模型提示词配置无效")
        }
        relatedConfig.headingTextRegexes.forEach {
            runCatching { Regex(it, RegexOption.IGNORE_CASE) }
                .getOrElse { throw AppError.InvalidInput("页尾主题标题正则无效") }
        }
    }

    private fun JSONArray.toStringList(): List<String> =
        List(length()) { index -> getString(index) }

    private fun JSONArray.toStringSet(): Set<String> = toStringList().map(String::lowercase).toSet()
}
