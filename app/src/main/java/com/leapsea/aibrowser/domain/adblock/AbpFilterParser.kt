package com.leapsea.aibrowser.domain.adblock

import java.util.Locale

/**
 * Adblock Plus 过滤语法中本应用支持的资源类型位。
 * DOCUMENT / ELEMHIDE / GENERICHIDE 只用于例外规则的页面级放行，不参与普通子资源匹配。
 */
object AbpResourceType {
    const val SCRIPT = 1 shl 0
    const val IMAGE = 1 shl 1
    const val STYLESHEET = 1 shl 2
    const val OBJECT = 1 shl 3
    const val XMLHTTPREQUEST = 1 shl 4
    const val SUBDOCUMENT = 1 shl 5
    const val MEDIA = 1 shl 6
    const val FONT = 1 shl 7
    const val OTHER = 1 shl 8
    const val WEBSOCKET = 1 shl 9
    const val PING = 1 shl 10
    const val DOCUMENT = 1 shl 11
    const val ELEMHIDE = 1 shl 12
    const val GENERICHIDE = 1 shl 13

    /** 未写类型选项时的默认范围：所有子资源类型，不含页面级标志。 */
    const val DEFAULT_TYPES = SCRIPT or IMAGE or STYLESHEET or OBJECT or XMLHTTPREQUEST or SUBDOCUMENT or
        MEDIA or FONT or OTHER or WEBSOCKET or PING

    const val PAGE_LEVEL = DOCUMENT or ELEMHIDE or GENERICHIDE
}

/**
 * 编译后的 URL 模式。
 *
 * [hostAnchor] 非空表示 `||host^...` 形式：请求主机必须等于或是其子域，[glob] 从主机结尾处开始匹配；
 * [domainAnchored] 表示 `||` 后的域名部分未以分隔符结束，需在主机的每个标签起点尝试匹配；
 * 其余模式在整个 URL 上匹配，未写 `|` 起始锚点时可从任意位置开始。
 * glob 中 `*` 匹配任意串，`^` 匹配一个分隔符或 URL 结尾。
 */
class AbpPattern(
    val hostAnchor: String?,
    val domainAnchored: Boolean,
    val glob: String,
    val startAnchor: Boolean,
    val endAnchor: Boolean,
)

/** 一条网络规则；[sourceIndex] 指向编译时的订阅序号，用于审计显示命中来源。 */
class AbpNetworkRule(
    val text: String,
    val exception: Boolean,
    val pattern: AbpPattern,
    val typeMask: Int,
    val thirdParty: Boolean?,
    val includeDomains: List<String>,
    val excludeDomains: List<String>,
    val important: Boolean,
    val matchCase: Boolean,
    val sourceIndex: Int,
)

/** 元素隐藏规则；无 include 域名即为通用规则。 */
class AbpCosmeticRule(
    val selector: String,
    val includeDomains: List<String>,
    val excludeDomains: List<String>,
    val exception: Boolean,
)

/** 过滤列表头部元数据；Expires 统一换算为小时。 */
data class AbpListMetadata(
    val title: String? = null,
    val expiresHours: Int? = null,
)

class AbpParseResult(
    val metadata: AbpListMetadata,
    val networkRules: List<AbpNetworkRule>,
    val cosmeticRules: List<AbpCosmeticRule>,
    val skippedRules: Int,
)

/**
 * Adblock Plus / EasyList 过滤列表解析器（纯 Kotlin，无 Android 依赖）。
 *
 * 支持：`||` 域名锚点、`|` 起止锚点、`*`、`^`、`@@` 例外、资源类型及其否定、`third-party`、
 * `domain=`、`match-case`、`important`、页面级 `document/elemhide/generichide` 例外，
 * 以及 `##` / `#@#` 元素隐藏。
 * 不支持的语义（正则规则、`$csp`、`$redirect`、`$removeparam`、扩展 CSS、脚本注入等）整条跳过，
 * 失败开放：宁可少拦，也不把带限定条件的规则误当成全局拦截。
 */
object AbpFilterParser {
    private const val MAX_SELECTOR_LENGTH = 1_000
    private const val MAX_RULE_LENGTH = 4_096
    private val optionsPattern = Regex("^[A-Za-z0-9_~,=|.\\-*:/]+$")
    private val optionLikePrefix = Regex("^~?[A-Za-z0-9-]+(=|,|$)")
    private val cosmeticDomainPattern = Regex("^[A-Za-z0-9.,~*\\-]*$")
    private val expiresPattern = Regex("(?i)^!\\s*Expires:\\s*(\\d+)\\s*(hours?|days?|h|d)?")
    private val titlePattern = Regex("(?i)^!\\s*Title:\\s*(.+)$")

    // 扩展伪类与 AdGuard/uBO 专有语法无法以纯 CSS 表达，一律跳过以免整条 CSS 规则失效。
    private val unsupportedSelectorMarkers = listOf(
        ":-abp-", ":has-text(", ":contains(", ":xpath(", ":upward(", ":remove(", ":style(",
        ":matches-css", ":watch-attr(", ":min-text-length(", ":matches-path(", ":others(",
        ":nth-ancestor(", ":matches-attr(", ":matches-prop(", ":remove-attr(", ":remove-class(",
    )

    private val typeOptions = mapOf(
        "script" to AbpResourceType.SCRIPT,
        "image" to AbpResourceType.IMAGE,
        "stylesheet" to AbpResourceType.STYLESHEET,
        "css" to AbpResourceType.STYLESHEET,
        "object" to AbpResourceType.OBJECT,
        "xmlhttprequest" to AbpResourceType.XMLHTTPREQUEST,
        "xhr" to AbpResourceType.XMLHTTPREQUEST,
        "subdocument" to AbpResourceType.SUBDOCUMENT,
        "frame" to AbpResourceType.SUBDOCUMENT,
        "media" to AbpResourceType.MEDIA,
        "font" to AbpResourceType.FONT,
        "other" to AbpResourceType.OTHER,
        "websocket" to AbpResourceType.WEBSOCKET,
        "ping" to AbpResourceType.PING,
        "beacon" to AbpResourceType.PING,
        "document" to AbpResourceType.DOCUMENT,
        "doc" to AbpResourceType.DOCUMENT,
        "elemhide" to AbpResourceType.ELEMHIDE,
        "ehide" to AbpResourceType.ELEMHIDE,
        "generichide" to AbpResourceType.GENERICHIDE,
        "ghide" to AbpResourceType.GENERICHIDE,
    )

    /** 解析整份列表；[sourceIndex] 写入每条网络规则，供引擎回报命中订阅。 */
    fun parse(content: String, sourceIndex: Int = 0): AbpParseResult {
        val network = ArrayList<AbpNetworkRule>()
        val cosmetic = ArrayList<AbpCosmeticRule>()
        var skipped = 0
        var title: String? = null
        var expiresHours: Int? = null
        // 逐行流式处理，不为整份列表建立中间行数组。
        content.lineSequence().forEach { rawLine ->
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("[")) return@forEach
            if (line.startsWith("!")) {
                titlePattern.find(line)?.let { title = it.groupValues[1].trim().take(MAX_TITLE_LENGTH) }
                expiresPattern.find(line)?.let { match ->
                    val amount = match.groupValues[1].toIntOrNull() ?: return@let
                    val unit = match.groupValues[2].lowercase(Locale.ROOT)
                    expiresHours = if (unit.startsWith("h")) amount else amount * HOURS_PER_DAY
                }
                return@forEach
            }
            // 异常超长的行通常是损坏数据，计入跳过数。
            if (line.length > MAX_RULE_LENGTH) {
                skipped++
                return@forEach
            }
            when (val parsed = parseLine(line, sourceIndex)) {
                is AbpNetworkRule -> network += parsed
                is AbpCosmeticRule -> cosmetic += parsed
                else -> skipped++
            }
        }
        return AbpParseResult(AbpListMetadata(title, expiresHours), network, cosmetic, skipped)
    }

    /** 单行解析；返回 null 表示跳过（注释已在外层处理）。 */
    fun parseLine(line: String, sourceIndex: Int = 0): Any? {
        // 先识别元素隐藏语法；只有分隔符前是合法域名列表时才按元素隐藏处理。
        cosmeticMarker(line)?.let { (index, marker) -> return parseCosmetic(line, index, marker) }
        return parseNetwork(line, sourceIndex)
    }

    /** 找到元素隐藏分隔符；分隔符前必须是合法的域名列表，否则按网络规则处理。 */
    private fun cosmeticMarker(line: String): Pair<Int, String>? {
        var index = line.indexOf('#')
        while (index >= 0) {
            val marker = COSMETIC_MARKERS.firstOrNull { line.startsWith(it, index) }
            if (marker != null && cosmeticDomainPattern.matches(line.substring(0, index))) return index to marker
            index = line.indexOf('#', index + 1)
        }
        return null
    }

    private fun parseCosmetic(line: String, index: Int, marker: String): AbpCosmeticRule? {
        // 只有标准元素隐藏与其例外可表达为 CSS；扩展、脚本与 HTML 过滤全部跳过。
        if (marker != "##" && marker != "#@#") return null
        val selector = line.substring(index + marker.length).trim()
        if (!isSupportedSelector(selector)) return null
        val (include, exclude) = parseDomainList(line.substring(0, index), separator = ',')
        return AbpCosmeticRule(selector, include, exclude, exception = marker == "#@#")
    }

    /** 选择器不能跳出 CSS 规则块，也不能包含浏览器无法解析的扩展伪类。 */
    fun isSupportedSelector(selector: String): Boolean {
        if (selector.isEmpty() || selector.length > MAX_SELECTOR_LENGTH) return false
        if (selector.startsWith("^") || selector.startsWith("+js") || selector.startsWith("%")) return false
        if (selector.any { it == '{' || it == '}' || it == '\n' || it == '\r' } || "/*" in selector) return false
        val lower = selector.lowercase(Locale.ROOT)
        return unsupportedSelectorMarkers.none { it in lower }
    }

    private fun parseNetwork(line: String, sourceIndex: Int): AbpNetworkRule? {
        // `@@` 前缀表示例外规则，其余语法与拦截规则相同。
        var body = line
        val exception = body.startsWith("@@")
        if (exception) body = body.substring(2)
        var optionsText: String? = null
        val dollar = body.lastIndexOf('$')
        if (dollar >= 0) {
            val candidate = body.substring(dollar + 1)
            if (candidate.isNotEmpty() && (optionsPattern.matches(candidate) || optionLikePrefix.containsMatchIn(candidate))) {
                // 形似选项但含空格、引号等字符（如 `$csp=...`）的规则无法安全解析，整条跳过。
                if (!optionsPattern.matches(candidate)) return null
                optionsText = candidate
                body = body.substring(0, dollar)
            }
        }
        // 正则规则编译与匹配成本高，且大多依赖 uBO 扩展，直接跳过。
        // 以 / 包围的是正则规则。
        if (body.length > 2 && body.startsWith("/") && body.endsWith("/")) return null
        // 选项解析失败即整条跳过（返回 null），不退化为无选项规则。
        val options = optionsText?.let { parseOptions(it, exception) ?: return null } ?: ParsedOptions()
        var typeMask = options.typeMask
        if (!exception) {
            // 主页面始终放行：拦截规则去掉 document 位；只剩页面级位的拦截规则没有意义。
            typeMask = typeMask and AbpResourceType.PAGE_LEVEL.inv()
            if (typeMask == 0) return null
        }
        val pattern = compilePattern(body, options.matchCase) ?: return null
        // 无任何约束的全匹配模式会屏蔽整页资源，视为损坏规则跳过。
        if (pattern.hostAnchor == null && pattern.glob.all { it == '*' } && options.includeDomains.isEmpty()) return null
        return AbpNetworkRule(
            text = line,
            exception = exception,
            pattern = pattern,
            typeMask = typeMask,
            thirdParty = options.thirdParty,
            includeDomains = options.includeDomains,
            excludeDomains = options.excludeDomains,
            important = options.important,
            matchCase = options.matchCase,
            sourceIndex = sourceIndex,
        )
    }

    private class ParsedOptions(
        val typeMask: Int = AbpResourceType.DEFAULT_TYPES,
        val thirdParty: Boolean? = null,
        val includeDomains: List<String> = emptyList(),
        val excludeDomains: List<String> = emptyList(),
        val important: Boolean = false,
        val matchCase: Boolean = false,
    )

    /** 任何未识别或会改变响应语义的选项都让整条规则被跳过（返回 null）。 */
    private fun parseOptions(text: String, exception: Boolean): ParsedOptions? {
        var included = 0
        var excluded = 0
        var thirdParty: Boolean? = null
        var include = emptyList<String>()
        var exclude = emptyList<String>()
        var important = false
        var matchCase = false
        // 选项名大小写不敏感；domain= 的值保留原文交给域名解析。
        text.split(',').forEach { raw ->
            val option = raw.trim().lowercase(Locale.ROOT)
            if (option.isEmpty()) return@forEach
            val negated = option.startsWith("~")
            val name = option.removePrefix("~")
            when {
                name == "third-party" || name == "3p" -> thirdParty = !negated
                name == "first-party" || name == "1p" -> thirdParty = negated
                name == "important" -> important = true
                name == "match-case" -> matchCase = true
                name == "all" -> included = included or AbpResourceType.DEFAULT_TYPES
                name == "popup" -> if (!negated) return@forEach
                name.startsWith("domain=") || name.startsWith("from=") -> {
                    val (inc, exc) = parseDomainList(raw.trim().substringAfter('='), separator = '|')
                    include = inc
                    exclude = exc
                }
                name in typeOptions -> {
                    val bit = typeOptions.getValue(name)
                    if (negated) excluded = excluded or bit else included = included or bit
                }
                else -> return null
            }
        }
        // 只写了 popup 的拦截规则：本浏览器禁止网页新开窗口，整条规则无意义。
        if (included == 0 && excluded == 0 && text.split(',').all { it.trim().lowercase(Locale.ROOT) == "popup" }) {
            return null
        }
        // 只写否定类型（如 ~image）时，以默认类型集合为基础再扣除。
        val base = if (included == 0) AbpResourceType.DEFAULT_TYPES else included
        val mask = base and excluded.inv()
        if (mask == 0 && !exception) return null
        return ParsedOptions(mask, thirdParty, include, exclude, important, matchCase)
    }

    /** `a.com|~b.com` 或 `a.com,~b.com`；`*` 通配与空项忽略。 */
    private fun parseDomainList(text: String, separator: Char): Pair<List<String>, List<String>> {
        val include = ArrayList<String>()
        val exclude = ArrayList<String>()
        text.split(separator).forEach { raw ->
            val value = raw.trim().lowercase(Locale.ROOT)
            if (value.isEmpty() || value == "*" || value == "~") return@forEach
            if (value.startsWith("~")) exclude += value.substring(1) else include += value
        }
        return include to exclude
    }

    /** 把 ABP 模式拆成主机锚点与 glob；连续 `*` 合并，大小写按 match-case 处理。 */
    fun compilePattern(rawBody: String, matchCase: Boolean): AbpPattern? {
        // 非 match-case 模式统一小写，匹配时与小写 URL 比较。
        var body = if (matchCase) rawBody else rawBody.lowercase(Locale.ROOT)
        var startAnchor = false
        var endAnchor = false
        var hostAnchor: String? = null
        var domainAnchored = false
        if (body.endsWith("|") && !body.endsWith("||")) {
            endAnchor = true
            body = body.dropLast(1)
        }
        when {
            // 主机部分必须以分隔符、路径或端口结束，才能安全地按主机后缀索引。
            body.startsWith("||") -> {
                body = body.substring(2)
                val hostEnd = body.indexOfFirst { it == '^' || it == '/' || it == '*' || it == ':' || it == '?' || it == '|' }
                val hostPart = if (hostEnd < 0) body else body.substring(0, hostEnd)
                val terminated = hostEnd < 0 || body[hostEnd] != '*'
                if (hostPart.isNotEmpty() && terminated && hostPart.all(::isHostChar)) {
                    hostAnchor = hostPart.lowercase(Locale.ROOT).trimEnd('.')
                    body = if (hostEnd < 0) "" else body.substring(hostEnd)
                } else {
                    domainAnchored = true
                }
            }
            body.startsWith("|") -> {
                startAnchor = true
                body = body.substring(1)
            }
        }
        // 连续星号等价于单个星号，合并后减少回溯。
        val glob = body.replace(Regex("\\*+"), "*")
        if (hostAnchor == null && glob.isEmpty()) return null
        return AbpPattern(hostAnchor, domainAnchored, glob, startAnchor, endAnchor)
    }

    private fun isHostChar(char: Char): Boolean = char.isLetterOrDigit() || char == '.' || char == '-' || char == '_'

    private val COSMETIC_MARKERS = listOf("#@?#", "#@$#", "#@%#", "#@#", "#?#", "#$#", "#%#", "##")
    private const val HOURS_PER_DAY = 24
    private const val MAX_TITLE_LENGTH = 120
}
