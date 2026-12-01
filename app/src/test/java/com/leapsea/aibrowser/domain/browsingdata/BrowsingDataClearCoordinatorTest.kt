package com.leapsea.aibrowser.domain.browsingdata

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowsingDataClearCoordinatorTest {
    @Test
    fun `clears only selected categories after cookie completion`() {
        val gateway = RecordingGateway()
        var completed = false

        BrowsingDataClearCoordinator(gateway).clear(
            BrowsingDataClearRequest(
                setOf(BrowsingDataCategory.COOKIES, BrowsingDataCategory.SITE_STORAGE),
            ),
        ) { completed = true }

        assertEquals(listOf("cookies"), gateway.operations)
        assertFalse(completed)

        gateway.finishCookieClear()

        assertEquals(listOf("cookies", "siteStorage"), gateway.operations)
        assertTrue(completed)
    }

    @Test
    fun `history operation is explicitly coupled to resetting every tab home`() {
        val gateway = RecordingGateway()

        BrowsingDataClearCoordinator(gateway).clear(
            BrowsingDataClearRequest(setOf(BrowsingDataCategory.HISTORY)),
        ) {}

        assertEquals(listOf("historyAndResetTabsToHome"), gateway.operations)
    }

    @Test
    fun `all request covers browser data but not translation packs`() {
        // “全部清除”不能连带删除需要重新下载的翻译语言包。
        assertEquals(BrowsingDataCategory.browserData, BrowsingDataClearRequest.All.categories)
        assertEquals(false, BrowsingDataCategory.TRANSLATION_MODELS in BrowsingDataClearRequest.All.categories)
    }

    @Test
    fun `translation only request does not touch the browser gateway`() {
        val gateway = RecordingGateway()
        var completed = false
        // 翻译语言包由调用方另行删除，网关不应收到任何操作。
        BrowsingDataClearCoordinator(gateway).clear(
            BrowsingDataClearRequest(setOf(BrowsingDataCategory.TRANSLATION_MODELS)),
        ) { completed = true }
        assertEquals(emptyList<String>(), gateway.operations)
        assertEquals(true, completed)
    }
}

// 记录网关收到的操作顺序；Cookie 清理的完成回调可延后触发，用于验证后续步骤的等待顺序。
private class RecordingGateway : BrowsingDataClearGateway {
    val operations = mutableListOf<String>()
    private var cookieCompletion: (() -> Unit)? = null

    override fun clearCookies(onComplete: () -> Unit) {
        operations += "cookies"
        cookieCompletion = onComplete
    }

    override fun clearCache() {
        operations += "cache"
    }

    override fun clearSiteStorage() {
        operations += "siteStorage"
    }

    override fun clearHistoryAndResetTabsToHome() {
        operations += "historyAndResetTabsToHome"
    }

    fun finishCookieClear() {
        requireNotNull(cookieCompletion).invoke()
    }
}
