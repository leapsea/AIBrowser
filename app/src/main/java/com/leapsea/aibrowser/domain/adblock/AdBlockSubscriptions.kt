package com.leapsea.aibrowser.domain.adblock

import java.net.URI
import java.net.URLDecoder
import java.util.Locale

/** 最近一次更新失败的受控原因，界面据此选择文案。 */
enum class AdBlockSubscriptionError {
    NETWORK,
    HTTP,
    TOO_LARGE,
    NOT_A_FILTER_LIST,
    STORAGE,
}

/**
 * 订阅源元数据。规则正文不在此模型中，由仓储按 [id] 存放在独立文件里，
 * 列表、开关和排序操作因此不需要读写数 MB 的规则文本。
 */
data class AdBlockSubscription(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean,
    val lastSuccessfulUpdateEpochMs: Long? = null,
    val lastAttemptEpochMs: Long? = null,
    val lastError: AdBlockSubscriptionError? = null,
    val networkRuleCount: Int = 0,
    val cosmeticRuleCount: Int = 0,
    val expiresHours: Int? = null,
)

/** 常用的 Adblock Plus 兼容订阅源；均为 HTTPS 官方地址。 */
data class AdBlockSubscriptionPreset(
    val id: String,
    val name: String,
    val url: String,
    val recommended: Boolean,
    /** 主地址不可达或被拒绝时依次尝试的镜像，内容与主地址相同。 */
    val mirrors: List<String> = emptyList(),
)

object AdBlockSubscriptionPresets {
    val all = listOf(
        AdBlockSubscriptionPreset("easylist", "EasyList", "https://easylist.to/easylist/easylist.txt", recommended = true),
        AdBlockSubscriptionPreset(
            "easylist-china",
            "EasyList China",
            "https://easylist-downloads.adblockplus.org/easylistchina.txt",
            recommended = true,
        ),
        AdBlockSubscriptionPreset("easyprivacy", "EasyPrivacy", "https://easylist.to/easylist/easyprivacy.txt", recommended = false),
        AdBlockSubscriptionPreset(
            "abp-anti-adblock",
            "Adblock Warning Removal List",
            "https://easylist-downloads.adblockplus.org/antiadblockfilters.txt",
            recommended = false,
        ),
        AdBlockSubscriptionPreset(
            "fanboy-annoyance",
            "Fanboy's Annoyance List",
            "https://secure.fanboy.co.nz/fanboy-annoyance.txt",
            recommended = false,
        ),
        AdBlockSubscriptionPreset(
            "adguard-chinese",
            "AdGuard Chinese",
            "https://filters.adtidy.org/extension/ublock/filters/224.txt",
            recommended = false,
            // filters.adtidy.org 由 Qrator CDN 防护，会对非浏览器客户端返回 403 或长时间不响应，GitHub 仓库为官方同步源。
            mirrors = listOf(
                "https://raw.githubusercontent.com/AdguardTeam/FiltersRegistry/master/filters/filter_224_Chinese/filter.txt",
            ),
        ),
    )

    /** 按规范化 URL 查找预设镜像；自定义订阅没有镜像。 */
    fun mirrorsFor(url: String): List<String> {
        val normalized = runCatching { AdBlockSubscriptionPolicy.normalizeUrl(url) }.getOrNull() ?: return emptyList()
        return all.firstOrNull { runCatching { AdBlockSubscriptionPolicy.normalizeUrl(it.url) }.getOrNull() == normalized }
            ?.mirrors
            .orEmpty()
    }
}

/** `abp:subscribe?location=...&title=...` 链接中携带的订阅信息。 */
data class AdBlockSubscribeLink(val url: String, val title: String?)

object AdBlockSubscriptionPolicy {
    /** 未声明 Expires 时的默认更新周期。 */
    const val DEFAULT_EXPIRES_HOURS = 96
    private const val MIN_EXPIRES_HOURS = 12
    private const val MAX_EXPIRES_HOURS = 14 * 24
    private const val MILLIS_PER_HOUR = 3_600_000L
    private const val FAILURE_BACKOFF_MS = 6 * MILLIS_PER_HOUR
    const val MAX_NAME_LENGTH = 80

    fun normalizeUrl(value: String): String {
        val input = value.trim()
        val parsed = runCatching { URI(input) }
            .getOrElse { throw IllegalArgumentException("Invalid subscription URL", it) }
        require(parsed.scheme.equals("https", ignoreCase = true)) {
            "Subscription URL must use HTTPS"
        }
        require(!parsed.host.isNullOrBlank() && parsed.userInfo == null) {
            "Invalid subscription URL"
        }
        // 去掉 ./ 与 ../ 段，使等价路径得到同一规范形式。
        val normalizedPath = URI(null, null, parsed.path.ifBlank { "/" }, null).normalize().path
        return URI(
            "https",
            null,
            parsed.host.lowercase(Locale.ROOT),
            if (parsed.port == 443) -1 else parsed.port,
            normalizedPath,
            parsed.query,
            null,
        ).toASCIIString()
    }

    fun isDuplicateUrl(existing: List<AdBlockSubscription>, candidateUrl: String): Boolean {
        val normalizedCandidate = normalizeUrl(candidateUrl)
        return existing.any { runCatching { normalizeUrl(it.url) }.getOrNull() == normalizedCandidate }
    }

    /** 由 URL 派生稳定 ID，只含安全文件名字符，重复添加同一源得到同一 ID。 */
    fun idFor(url: String): String {
        val normalized = normalizeUrl(url)
        // 可读前缀来自主机名，哈希后缀区分同一主机下的不同列表。
        val slug = URI(normalized).host.replace(Regex("[^a-z0-9]+"), "-").trim('-').take(SLUG_LENGTH)
        val hash = normalized.hashCode().toUInt().toString(HEX_RADIX)
        return "$slug-$hash"
    }

    /** 名称为空时回退到列表标题或主机名。 */
    fun displayName(requested: String?, url: String): String =
        requested?.trim()?.takeIf(String::isNotEmpty)?.take(MAX_NAME_LENGTH)
            ?: runCatching { URI(url).host }.getOrNull().orEmpty().ifEmpty { url }.take(MAX_NAME_LENGTH)

    /** 是否到期需要自动更新：从未成功或超过列表声明的有效期（限定在 12 小时到 14 天）。 */
    fun isStale(subscription: AdBlockSubscription, nowEpochMs: Long): Boolean {
        // 最近一次失败后退避一段时间，避免每次打开浏览器都重复请求不可用的源。
        val lastAttempt = subscription.lastAttemptEpochMs
        if (subscription.lastError != null && lastAttempt != null && nowEpochMs - lastAttempt < FAILURE_BACKOFF_MS) return false
        val last = subscription.lastSuccessfulUpdateEpochMs ?: return true
        val hours = (subscription.expiresHours ?: DEFAULT_EXPIRES_HOURS).coerceIn(MIN_EXPIRES_HOURS, MAX_EXPIRES_HOURS)
        return nowEpochMs - last >= hours * MILLIS_PER_HOUR
    }

    /** 解析 Adblock Plus 订阅链接；只接受 HTTPS location。 */
    fun parseSubscribeLink(raw: String): AdBlockSubscribeLink? {
        val value = raw.trim()
        if (!value.startsWith("abp:subscribe", ignoreCase = true)) return null
        val query = value.substringAfter('?', "")
        // 参数解码失败的项直接忽略，location 缺失时整体返回 null。
        val params = query.split('&').mapNotNull { pair ->
            val key = pair.substringBefore('=').lowercase(Locale.ROOT)
            val decoded = runCatching { URLDecoder.decode(pair.substringAfter('=', ""), Charsets.UTF_8.name()) }.getOrNull()
            decoded?.let { key to it }
        }.toMap()
        val location = params["location"] ?: return null
        val url = runCatching { normalizeUrl(location) }.getOrNull() ?: return null
        return AdBlockSubscribeLink(url, params["title"]?.trim()?.takeIf(String::isNotEmpty)?.take(MAX_NAME_LENGTH))
    }

    private const val SLUG_LENGTH = 32
    private const val HEX_RADIX = 16
}

/**
 * 订阅源仓储：元数据与规则正文分开存放。实现必须保证写入原子性，
 * 中途失败不能留下半份规则文件或与元数据不一致的状态。
 */
interface AdBlockSubscriptionRepository {
    fun all(): List<AdBlockSubscription>

    /** 已存在相同（规范化后）URL 时返回 false。 */
    fun add(subscription: AdBlockSubscription): Boolean

    fun update(subscription: AdBlockSubscription): Boolean

    fun setEnabled(id: String, enabled: Boolean): Boolean

    fun delete(id: String): Boolean

    /** 读取规则正文；未下载过返回 null。 */
    fun readRules(id: String): String?

    /** 原子替换规则正文并更新元数据。 */
    fun storeRules(subscription: AdBlockSubscription, content: String)

    /** 元数据与规则集合的修订号，任何写入都会改变它；供引擎缓存判断是否需要重编译。 */
    fun revision(): Long
}
