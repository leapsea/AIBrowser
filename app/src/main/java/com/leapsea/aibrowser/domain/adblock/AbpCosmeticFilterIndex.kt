package com.leapsea.aibrowser.domain.adblock

import java.util.Locale

/**
 * 订阅元素隐藏规则的不可变索引，按页面主机给出需要隐藏的 CSS 选择器。
 *
 * - 通用规则（`##sel`）对所有站点生效，`~site##sel` 形式的排除域在查询时剔除；
 * - 站点规则（`site##sel`）按主机后缀分桶；
 * - 例外（`site#@#sel`）只撤销同一选择器，不带域名的例外在构建时直接从通用集合移除；
 * - 页面级 `$elemhide` / `$generichide` 例外由调用方以标志位传入。
 * 每个主机的查询结果缓存在有界 LRU 中，同一站点的多次导航不重复计算。
 */
class AbpCosmeticFilterIndex(rules: List<AbpCosmeticRule>) {
    private val genericSelectors: List<String>
    private val genericExclusions = HashMap<String, MutableList<String>>()
    private val specificByHost = HashMap<String, MutableList<String>>()
    private val exceptionsByHost = HashMap<String, MutableSet<String>>()
    private val cache = object : LinkedHashMap<String, List<String>>(CACHE_SIZE, LOAD_FACTOR, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean = size > CACHE_SIZE
    }

    val size: Int = rules.size

    init {
        // 不带域名的例外对所有站点生效，构建期直接从通用集合中剔除。
        val globalExceptions = rules.filter { it.exception && it.includeDomains.isEmpty() }
            .mapTo(HashSet()) { it.selector }
        val generic = LinkedHashSet<String>()
        rules.forEach { rule ->
            when {
                rule.exception -> rule.includeDomains.forEach { domain ->
                    exceptionsByHost.getOrPut(domain) { HashSet() } += rule.selector
                }
                rule.includeDomains.isEmpty() -> if (rule.selector !in globalExceptions) {
                    generic += rule.selector
                    if (rule.excludeDomains.isNotEmpty()) {
                        genericExclusions.getOrPut(rule.selector) { ArrayList() } += rule.excludeDomains
                    }
                }
                else -> rule.includeDomains.forEach { domain ->
                    // 站点规则的排除域（`a.com,~b.a.com##sel`）以例外表达，保持查询逻辑单一。
                    specificByHost.getOrPut(domain) { ArrayList() } += rule.selector
                    rule.excludeDomains.forEach { excluded ->
                        exceptionsByHost.getOrPut(excluded) { HashSet() } += rule.selector
                    }
                }
            }
        }
        genericSelectors = generic.toList()
    }

    fun isEmpty(): Boolean = size == 0

    /** 返回页面应隐藏的选择器；[pageFlags] 来自网络引擎的页面级例外。 */
    fun selectorsFor(rawHost: String?, pageFlags: Int = 0): List<String> {
        val host = rawHost?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return emptyList()
        if (host.isEmpty() || pageFlags and AbpResourceType.ELEMHIDE != 0) return emptyList()
        val includeGeneric = pageFlags and AbpResourceType.GENERICHIDE == 0
        val key = if (includeGeneric) host else "$host#specific"
        synchronized(cache) { cache[key]?.let { return it } }
        val suffixes = hostSuffixes(host)
        val exceptions = HashSet<String>()
        suffixes.forEach { suffix -> exceptionsByHost[suffix]?.let(exceptions::addAll) }
        val result = LinkedHashSet<String>()
        suffixes.forEach { suffix ->
            specificByHost[suffix]?.forEach { if (it !in exceptions) result += it }
        }
        if (includeGeneric) {
            genericSelectors.forEach { selector ->
                if (selector in exceptions) return@forEach
                val excluded = genericExclusions[selector]
                if (excluded != null && excluded.any { host == it || host.endsWith(".$it") }) return@forEach
                result += selector
            }
        }
        val selectors = result.toList()
        synchronized(cache) { cache[key] = selectors }
        return selectors
    }

    companion object {
        private const val CACHE_SIZE = 32
        private const val LOAD_FACTOR = 0.75f
        private const val SELECTORS_PER_RULE = 200

        fun disabled(): AbpCosmeticFilterIndex = AbpCosmeticFilterIndex(emptyList())

        /**
         * 生成隐藏样式；按块拆分规则，避免某个浏览器不认识的选择器让整份选择器列表失效。
         */
        fun css(selectors: List<String>): String = selectors.chunked(SELECTORS_PER_RULE)
            .joinToString("\n") { chunk -> chunk.joinToString(",\n", postfix = " { display: none !important; }") }

        private fun hostSuffixes(host: String): List<String> {
            val result = ArrayList<String>()
            var offset = 0
            while (offset < host.length) {
                result += host.substring(offset)
                val dot = host.indexOf('.', offset)
                if (dot < 0) break
                offset = dot + 1
            }
            return result
        }
    }
}
