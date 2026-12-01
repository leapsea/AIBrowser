package com.leapsea.aibrowser.domain.browsingdata

/** 类别刻意限定为浏览器自身的数据；应用设置与已保存的内容不在清理范围内。 */
enum class BrowsingDataCategory {
    COOKIES,
    CACHE,
    SITE_STORAGE,
    HISTORY,
    // 已下载的离线翻译模型：不属于网页浏览数据，只在“选择要清除的数据”中出现且默认不勾选，
    // “全部清除”不包含它，删除后需重新下载。由 TranslationModelCleaner 处理，不经浏览器网关。
    TRANSLATION_MODELS,
    ;

    companion object {
        /** 由浏览器网关清理的网页数据类别，也是“全部清除”的范围。 */
        val browserData: Set<BrowsingDataCategory> = setOf(COOKIES, CACHE, SITE_STORAGE, HISTORY)
    }
}

data class BrowsingDataClearRequest(val categories: Set<BrowsingDataCategory>) {
    val isEmpty: Boolean get() = categories.isEmpty()

    companion object {
        val All = BrowsingDataClearRequest(BrowsingDataCategory.browserData)
    }
}

/** 平台端口。历史清理是单个操作，因为必须同时重置所有保留的 Tab。 */
interface BrowsingDataClearGateway {
    fun clearCookies(onComplete: () -> Unit)
    fun clearCache()
    fun clearSiteStorage()
    fun clearHistoryAndResetTabsToHome()
}

/** 只按确定的顺序执行用户请求的浏览数据清理操作。 */
class BrowsingDataClearCoordinator(
    private val gateway: BrowsingDataClearGateway,
) {
    /** 只处理 [BrowsingDataCategory.browserData] 中的类别；翻译模型由调用方另行删除。 */
    fun clear(request: BrowsingDataClearRequest, onComplete: () -> Unit) {
        if (request.categories.none { it in BrowsingDataCategory.browserData }) return onComplete()
        if (BrowsingDataCategory.COOKIES in request.categories) {
            gateway.clearCookies { clearRemaining(request, onComplete) }
        } else {
            clearRemaining(request, onComplete)
        }
    }

    private fun clearRemaining(request: BrowsingDataClearRequest, onComplete: () -> Unit) {
        if (BrowsingDataCategory.CACHE in request.categories) gateway.clearCache()
        if (BrowsingDataCategory.SITE_STORAGE in request.categories) gateway.clearSiteStorage()
        if (BrowsingDataCategory.HISTORY in request.categories) gateway.clearHistoryAndResetTabsToHome()
        onComplete()
    }
}
