package com.leapsea.aibrowser.domain.search

import java.net.URI

/** 候选条切换只接受搜索词草稿，避免把用户正在输入的绝对 URL 错当成 query。 */
object SearchCandidateSwitchPolicy {
    fun queryForSwitch(input: String, committedQuery: String): String? {
        // 空草稿并非导航意图，保持当前已提交 query 才能让候选切换可预测。
        val draft = input.trim()
        // 绝对 URL 已由地址栏 Go 规则处理，不能被本组件二次解释。
        if (isAbsoluteHttpUrl(draft)) return null
        return draft.ifBlank { committedQuery }
    }

    private fun isAbsoluteHttpUrl(value: String): Boolean {
        // 仅接受具备 host 的 HTTP(S)，避免把无效 scheme 当作可导航页面。
        val uri = runCatching { URI(value) }.getOrNull() ?: return false
        return uri.scheme?.lowercase() in setOf("http", "https") && !uri.host.isNullOrBlank()
    }
}
