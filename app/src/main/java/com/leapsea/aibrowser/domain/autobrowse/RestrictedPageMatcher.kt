package com.leapsea.aibrowser.domain.autobrowse

/** 匹配明确的“无权访问”提示文案，而不是可读帖子里偶然出现的信任等级字样。 */
class RestrictedPageMatcher(patterns: List<String>) {
    private val regexes = patterns.map { Regex(it, RegexOption.IGNORE_CASE) }

    fun isRestricted(pageText: String): Boolean = regexes.any { it.containsMatchIn(pageText) }
}
