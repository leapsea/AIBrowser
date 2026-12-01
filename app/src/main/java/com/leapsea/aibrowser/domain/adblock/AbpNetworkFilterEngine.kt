package com.leapsea.aibrowser.domain.adblock

import com.leapsea.aibrowser.domain.network.RegistrableDomainPolicy
import com.leapsea.aibrowser.domain.networkrequests.NetworkResourceType
import java.util.Locale

/** 一次子资源匹配所需的上下文；第三方由可注册域近似计算。 */
data class AbpRequest(
    val url: String,
    val host: String,
    val topFrameHost: String?,
    val type: Int,
    val topFrameUrl: String? = null,
) {
    val thirdParty: Boolean = !RegistrableDomainPolicy.isSameSite(host, topFrameHost)

    companion object {
        /** 把网络日志的资源分类映射到 ABP 类型位；无法判断时归入 other。 */
        fun typeOf(resourceType: NetworkResourceType?, mainFrame: Boolean): Int = when (resourceType) {
            NetworkResourceType.DOCUMENT -> if (mainFrame) AbpResourceType.DOCUMENT else AbpResourceType.SUBDOCUMENT
            NetworkResourceType.SCRIPT -> AbpResourceType.SCRIPT
            NetworkResourceType.STYLESHEET -> AbpResourceType.STYLESHEET
            NetworkResourceType.IMAGE -> AbpResourceType.IMAGE
            NetworkResourceType.FONT -> AbpResourceType.FONT
            NetworkResourceType.AUDIO, NetworkResourceType.VIDEO -> AbpResourceType.MEDIA
            NetworkResourceType.XHR -> AbpResourceType.XMLHTTPREQUEST
            NetworkResourceType.PLAYLIST, NetworkResourceType.OTHER, null -> AbpResourceType.OTHER
        }
    }
}

sealed interface AbpDecision {
    data object None : AbpDecision
    data class Block(val rule: AbpNetworkRule) : AbpDecision
    data class Allow(val rule: AbpNetworkRule) : AbpDecision
}

/**
 * 订阅规则的不可变匹配器，构建后可被 WebView 请求线程无锁并发读取。
 *
 * 索引：`||host^` 规则按主机后缀分桶；其余规则按模式中最长的完整 token 分桶；
 * 取不到 token 的少量规则进入兜底列表。请求只扫描其 URL token 与主机后缀命中的桶。
 * 判定顺序与 Adblock Plus 一致：页面级 `$document` 例外 → important 拦截 → 普通拦截被例外覆盖。
 */
class AbpNetworkFilterEngine(rules: List<AbpNetworkRule>) {
    // 拦截、子资源例外与页面级例外分三套索引，查询时互不干扰。
    private val blocking = RuleIndex(rules.filter { !it.exception && it.typeMask != 0 })
    private val exceptions = RuleIndex(rules.filter { it.exception && it.typeMask and AbpResourceType.PAGE_LEVEL.inv() != 0 })
    private val pageExceptions = RuleIndex(rules.filter { it.exception && it.typeMask and AbpResourceType.PAGE_LEVEL != 0 })

    // 规则总数用于判断订阅是否为空，以及界面统计。
    val size: Int = rules.size

    fun isEmpty(): Boolean = size == 0

    fun evaluate(request: AbpRequest): AbpDecision {
        // 没有任何拦截规则时直接放行，省去页面级例外查询。
        if (blocking.isEmpty()) return AbpDecision.None
        // 页面整体放行（`@@||site^$document`）时子资源一律不拦截。
        if (pageFlags(request.topFrameUrl, request.topFrameHost) and AbpResourceType.DOCUMENT != 0) {
            return AbpDecision.None
        }
        // 非 match-case 规则在小写 URL 上匹配，token 也取自小写 URL。
        val lowerUrl = request.url.lowercase(Locale.ROOT)
        val host = request.host.lowercase(Locale.ROOT)
        val tokens = tokenize(lowerUrl)
        // 先找拦截规则；命中 important 立即结束，否则记录第一条命中并继续寻找 important。
        var block: AbpNetworkRule? = null
        blocking.forEachCandidate(host, tokens) { rule ->
            if (matches(rule, request, lowerUrl, host)) {
                if (rule.important) {
                    block = rule
                    return@forEachCandidate false
                }
                if (block == null) block = rule
            }
            true
        }
        // 没有拦截规则命中时不必再查例外。
        val matched = block ?: return AbpDecision.None
        if (matched.important) return AbpDecision.Block(matched)
        // 普通拦截可被任一匹配的例外规则撤销。
        var allow: AbpNetworkRule? = null
        exceptions.forEachCandidate(host, tokens) { rule ->
            if (matches(rule, request, lowerUrl, host)) {
                allow = rule
                false
            } else {
                true
            }
        }
        return allow?.let { AbpDecision.Allow(it) } ?: AbpDecision.Block(matched)
    }

    /**
     * 页面级例外标志：DOCUMENT 关闭全部拦截，ELEMHIDE 关闭全部元素隐藏，GENERICHIDE 只关闭通用隐藏。
     * [topFrameUrl] 为空时返回 0。
     */
    fun pageFlags(topFrameUrl: String?, topFrameHost: String?): Int {
        if (pageExceptions.isEmpty() || topFrameUrl == null || topFrameHost.isNullOrBlank()) return 0
        val lowerUrl = topFrameUrl.lowercase(Locale.ROOT)
        val host = topFrameHost.lowercase(Locale.ROOT)
        // 页面级判断把顶层页面自身当作请求，第三方属性恒为 false。
        val request = AbpRequest(topFrameUrl, host, host, AbpResourceType.PAGE_LEVEL)
        var flags = 0
        pageExceptions.forEachCandidate(host, tokenize(lowerUrl)) { rule ->
            if (matchesPattern(rule, request.url, lowerUrl, host) && domainAllowed(rule, host)) {
                flags = flags or (rule.typeMask and AbpResourceType.PAGE_LEVEL)
            }
            true
        }
        return flags
    }

    private fun matches(rule: AbpNetworkRule, request: AbpRequest, lowerUrl: String, host: String): Boolean {
        // 按代价从低到高检查：类型位、第三方、域名限定，最后才做模式匹配。
        if (rule.typeMask and request.type == 0) return false
        rule.thirdParty?.let { if (it != request.thirdParty) return false }
        if (!domainAllowed(rule, request.topFrameHost?.lowercase(Locale.ROOT))) return false
        return matchesPattern(rule, request.url, lowerUrl, host)
    }

    /** domain= 限定按顶层页面主机后缀判断；排除优先于包含。 */
    private fun domainAllowed(rule: AbpNetworkRule, topHost: String?): Boolean {
        if (rule.includeDomains.isEmpty() && rule.excludeDomains.isEmpty()) return true
        if (topHost.isNullOrEmpty()) return rule.includeDomains.isEmpty()
        if (rule.excludeDomains.any { topHost.matchesDomain(it) }) return false
        return rule.includeDomains.isEmpty() || rule.includeDomains.any { topHost.matchesDomain(it) }
    }

    private fun matchesPattern(rule: AbpNetworkRule, url: String, lowerUrl: String, host: String): Boolean {
        val pattern = rule.pattern
        // match-case 规则的模式保留原始大小写，必须对原始 URL 匹配。
        val subject = if (rule.matchCase) url else lowerUrl
        pattern.hostAnchor?.let { anchor ->
            // 主机后缀不符直接排除，避免对整串 URL 做通配匹配。
            if (!host.matchesDomain(anchor)) return false
            if (pattern.glob.isEmpty()) return true
            val hostEnd = hostEndIndex(subject) ?: return false
            return globMatch(pattern.glob, subject, hostEnd, pattern.endAnchor)
        }
        if (pattern.domainAnchored) {
            // 在主机起点和每个标签起点尝试，相当于 ABP 的“域名边界”锚定。
            val hostStart = subject.indexOf("://").takeIf { it >= 0 }?.plus(3) ?: return false
            val hostEnd = hostEndIndex(subject) ?: return false
            var start = hostStart
            while (start < hostEnd) {
                if (globMatch(pattern.glob, subject, start, pattern.endAnchor)) return true
                val dot = subject.indexOf('.', start)
                if (dot < 0 || dot >= hostEnd) break
                start = dot + 1
            }
            return false
        }
        return if (pattern.startAnchor) {
            globMatch(pattern.glob, subject, 0, pattern.endAnchor)
        } else {
            globMatch("*" + pattern.glob, subject, 0, pattern.endAnchor)
        }
    }

    /** 已建立的分桶索引，桶内保留规则原始顺序。 */
    private class RuleIndex(rules: List<AbpNetworkRule>) {
        // `||host^` 规则约占订阅的大半，按主机后缀分桶后单次查询只需几次哈希查找。
        private val byHost = HashMap<String, MutableList<AbpNetworkRule>>()
        private val byToken = HashMap<String, MutableList<AbpNetworkRule>>()
        // 取不到 token 的规则数量很少，但每个请求都要检查，应保持精简。
        private val fallback = ArrayList<AbpNetworkRule>()
        private val empty = rules.isEmpty()

        init {
            rules.forEach { rule ->
                val anchor = rule.pattern.hostAnchor
                when {
                    anchor != null -> byHost.getOrPut(anchor) { ArrayList(1) } += rule
                    else -> bestToken(rule.pattern)?.let { byToken.getOrPut(it) { ArrayList(1) } += rule }
                        ?: fallback.add(rule)
                }
            }
        }

        fun isEmpty(): Boolean = empty

        /** [visit] 返回 false 时停止遍历。 */
        fun forEachCandidate(host: String, tokens: Set<String>, visit: (AbpNetworkRule) -> Boolean) {
            for (suffix in hostSuffixes(host)) {
                byHost[suffix]?.forEach { if (!visit(it)) return }
            }
            for (token in tokens) {
                byToken[token]?.forEach { if (!visit(it)) return }
            }
            fallback.forEach { if (!visit(it)) return }
        }
    }

    companion object {
        private const val MIN_TOKEN_LENGTH = 2
        // 几乎出现在每个 URL 中的 token 区分度太低，不用作索引键。
        private val ignoredTokens = setOf("http", "https", "www", "com", "net", "org", "html", "js")

        fun disabled(): AbpNetworkFilterEngine = AbpNetworkFilterEngine(emptyList())

        /** URL 中由 [a-z0-9%] 组成的极大连续段即 token。 */
        // 请求侧 token 与规则侧使用同一字符集，保证索引可命中。
        internal fun tokenize(lowerUrl: String): Set<String> {
            val tokens = HashSet<String>()
            var start = -1
            for (index in 0..lowerUrl.length) {
                val tokenChar = index < lowerUrl.length && isTokenChar(lowerUrl[index])
                if (tokenChar && start < 0) start = index
                if (!tokenChar && start >= 0) {
                    if (index - start >= MIN_TOKEN_LENGTH) tokens += lowerUrl.substring(start, index)
                    start = -1
                }
            }
            return tokens
        }

        /**
         * 选出模式中可安全用于索引的最长 token：两侧不能紧邻 `*`，模式首尾的段只有带锚点或 `^` 时才完整。
         */
        internal fun bestToken(pattern: AbpPattern): String? {
            val glob = pattern.glob.lowercase(Locale.ROOT)
            var best: String? = null
            var start = -1
            for (index in 0..glob.length) {
                val tokenChar = index < glob.length && isTokenChar(glob[index])
                if (tokenChar && start < 0) start = index
                if (!tokenChar && start >= 0) {
                    val before = if (start == 0) null else glob[start - 1]
                    val after = if (index == glob.length) null else glob[index]
                    val leftComplete = when (before) {
                        null -> pattern.startAnchor || pattern.domainAnchored
                        '*' -> false
                        else -> true
                    }
                    val rightComplete = when (after) {
                        null -> pattern.endAnchor
                        '*' -> false
                        else -> true
                    }
                    val candidate = glob.substring(start, index)
                    if (leftComplete && rightComplete && candidate.length >= MIN_TOKEN_LENGTH &&
                        candidate !in ignoredTokens && candidate.length > (best?.length ?: 0)
                    ) {
                        best = candidate
                    }
                    start = -1
                }
            }
            return best
        }

        private fun isTokenChar(char: Char): Boolean = char in 'a'..'z' || char in '0'..'9' || char == '%'

        /** ABP 分隔符：除字母、数字及 `_ - . %` 以外的任意字符。 */
        private fun isSeparator(char: Char): Boolean =
            !(char.isLetterOrDigit() || char == '_' || char == '-' || char == '.' || char == '%')

        /**
         * 迭代式通配匹配：`*` 回溯，`^` 匹配一个分隔符或字符串结尾。
         * [endAnchor] 为 false 时模式耗尽即视为命中（其后可接任意内容）。
         */
        internal fun globMatch(glob: String, subject: String, from: Int, endAnchor: Boolean): Boolean {
            var p = 0
            var s = from
            // starP/starS 记录最近一个 `*` 的位置，失配时回到该处多吞一个字符重试。
            var starP = -1
            var starS = 0
            while (true) {
                if (p < glob.length) {
                    val c = glob[p]
                    if (c == '*') {
                        starP = p
                        starS = s
                        p++
                        continue
                    }
                    if (s < subject.length && (if (c == '^') isSeparator(subject[s]) else c == subject[s])) {
                        p++
                        s++
                        continue
                    }
                    if (c == '^' && s == subject.length) {
                        p++
                        continue
                    }
                } else if (!endAnchor || s == subject.length) {
                    return true
                }
                if (starP >= 0 && starS < subject.length) {
                    starS++
                    s = starS
                    p = starP + 1
                    continue
                }
                return false
            }
        }

        /** 主机在 URL 中的结束位置（端口、路径、查询或结尾之前）。 */
        private fun hostEndIndex(url: String): Int? {
            val schemeEnd = url.indexOf("://").takeIf { it >= 0 } ?: return null
            val hostStart = schemeEnd + 3
            // 端口冒号也视为主机结束，`||host^` 的 `^` 可匹配该冒号。
            val end = url.indexOfAny(charArrayOf('/', '?', '#', ':'), hostStart)
            return if (end < 0) url.length else end
        }

        private fun hostSuffixes(host: String): Sequence<String> = sequence {
            var offset = 0
            while (offset < host.length) {
                yield(host.substring(offset))
                val dot = host.indexOf('.', offset)
                if (dot < 0) break
                offset = dot + 1
            }
        }

        private fun String.matchesDomain(domain: String): Boolean = this == domain || endsWith(".$domain")
    }
}
