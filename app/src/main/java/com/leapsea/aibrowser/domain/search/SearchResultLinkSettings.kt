package com.leapsea.aibrowser.domain.search

/** 搜索结果直达原网址的应用级开关；缺失键时默认开启。 */
data class SearchResultLinkSettings(
    val directLinks: Boolean = true,
)

interface SearchResultLinkSettingsRepository {
    fun load(): SearchResultLinkSettings

    fun save(settings: SearchResultLinkSettings)
}
