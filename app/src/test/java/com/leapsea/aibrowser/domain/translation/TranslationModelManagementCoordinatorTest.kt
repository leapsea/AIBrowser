package com.leapsea.aibrowser.domain.translation

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 验证模型列表的纯领域状态转换。
 *
 * 测试不加载 Android 或 ML Kit；Fake 只保留回调，以覆盖异步操作的中间状态与失败恢复。
 * 真机仍需负责 SDK 下载、网络约束和进程重建验收。
 */
class TranslationModelManagementCoordinatorTest {
    @Test
    fun `refresh reads one complete model snapshot`() {
        val manager = FakeModelManager(downloaded = setOf("zh", "de"))
        val coordinator = TranslationModelManagementCoordinator(manager)

        // 一次刷新必须读取完整快照，不能按候选语种放大 Binder 调用。
        coordinator.refresh()

        assertEquals(1, manager.listCalls)
        assertTrue(coordinator.currentState().initialized)
        assertEquals(setOf("zh", "de"), coordinator.currentState().downloadedLanguageTags)
    }

    @Test
    fun `download moves language through downloading to downloaded`() {
        val manager = FakeModelManager(downloaded = emptySet(), deferDownload = true)
        val coordinator = TranslationModelManagementCoordinator(manager)

        // 延迟完成使测试能观察用户真正会看到的“下载中”分组。
        coordinator.download("zh", wifiOnly = true)
        assertEquals(setOf("zh"), coordinator.currentState().downloadingLanguageTags)
        assertTrue(manager.lastWifiOnly)

        // 成功后同一语种原子地离开下载中并进入已下载。
        manager.completeDownload(Result.success(Unit))
        assertFalse("zh" in coordinator.currentState().downloadingLanguageTags)
        assertTrue("zh" in coordinator.currentState().downloadedLanguageTags)
    }

    @Test
    fun `failed download returns language to waiting set with an explicit error`() {
        val manager = FakeModelManager(downloaded = emptySet(), deferDownload = true)
        val coordinator = TranslationModelManagementCoordinator(manager)

        // 失败不得把尚未落盘的模型误标为已下载。
        coordinator.download("ja", wifiOnly = false)
        manager.completeDownload(Result.failure(IllegalStateException("network")))

        assertFalse("ja" in coordinator.currentState().downloadingLanguageTags)
        assertEquals(TranslationModelOperation.DOWNLOAD, coordinator.currentState().error?.operation)
        assertEquals("ja", coordinator.currentState().error?.languageTag)
    }

    @Test
    fun `stalled download can be expired instead of remaining busy forever`() {
        val manager = FakeModelManager(downloaded = emptySet(), deferDownload = true)
        val coordinator = TranslationModelManagementCoordinator(manager)

        coordinator.download("ru", wifiOnly = false)
        assertTrue("ru" in coordinator.currentState().downloadingLanguageTags)

        coordinator.expireDownload("ru")

        assertFalse("ru" in coordinator.currentState().downloadingLanguageTags)
        assertEquals(TranslationModelOperation.DOWNLOAD, coordinator.currentState().error?.operation)
        assertEquals("ru", coordinator.currentState().error?.languageTag)
    }

    @Test
    fun `delete keeps model visible until the sdk confirms removal`() {
        val manager = FakeModelManager(downloaded = setOf("zh"), deferDelete = true)
        val coordinator = TranslationModelManagementCoordinator(manager)
        coordinator.refresh()

        // 删除中仍属于已下载集合，界面只叠加忙碌态而不会提前声称已清理。
        coordinator.delete("zh")
        assertTrue("zh" in coordinator.currentState().downloadedLanguageTags)
        assertTrue("zh" in coordinator.currentState().deletingLanguageTags)

        manager.completeDelete(Result.success(Unit))
        assertFalse("zh" in coordinator.currentState().downloadedLanguageTags)
        assertFalse("zh" in coordinator.currentState().deletingLanguageTags)
    }

    @Test
    fun `download is permitted while refresh is in progress`() {
        val manager = FakeModelManager(downloaded = emptySet(), deferRefresh = true, deferDownload = true)
        val coordinator = TranslationModelManagementCoordinator(manager)

        // 刷新期间用户依然可以发起下载。
        coordinator.refresh()
        assertTrue(coordinator.currentState().refreshing)

        coordinator.download("zh", wifiOnly = true)
        assertTrue("zh" in coordinator.currentState().downloadingLanguageTags)

        // 下载完成先于刷新返回。
        manager.completeDownload(Result.success(Unit))
        assertTrue("zh" in coordinator.currentState().downloadedLanguageTags)
        assertFalse("zh" in coordinator.currentState().downloadingLanguageTags)
        assertTrue(coordinator.currentState().refreshing)

        // 刷新最终返回，此时应保留下载成功的最新状态。
        manager.completeRefresh(Result.success(setOf("zh")))
        assertFalse(coordinator.currentState().refreshing)
        assertTrue("zh" in coordinator.currentState().downloadedLanguageTags)
    }

    private class FakeModelManager(
        private val downloaded: Set<String>,
        private val deferRefresh: Boolean = false,
        private val deferDownload: Boolean = false,
        private val deferDelete: Boolean = false,
    ) : TranslationModelManager {
        var listCalls = 0
        var lastWifiOnly = false
        private var pendingRefresh: ((Result<Set<String>>) -> Unit)? = null
        private var pendingDownload: ((Result<Unit>) -> Unit)? = null
        private var pendingDelete: ((Result<Unit>) -> Unit)? = null

        override fun downloadedLanguageTags(callback: (Result<Set<String>>) -> Unit) {
            listCalls++
            if (deferRefresh) pendingRefresh = callback else callback(Result.success(downloaded))
        }

        override fun isDownloaded(languageTag: String, callback: (Result<Boolean>) -> Unit) {
            callback(Result.success(languageTag in downloaded))
        }

        override fun download(
            languageTag: String,
            wifiOnly: Boolean,
            callback: (Result<Unit>) -> Unit,
        ) {
            lastWifiOnly = wifiOnly
            if (deferDownload) pendingDownload = callback else callback(Result.success(Unit))
        }

        override fun delete(languageTag: String, callback: (Result<Unit>) -> Unit) {
            if (deferDelete) pendingDelete = callback else callback(Result.success(Unit))
        }

        fun completeRefresh(result: Result<Set<String>>) {
            requireNotNull(pendingRefresh).invoke(result)
            pendingRefresh = null
        }

        fun completeDownload(result: Result<Unit>) {
            requireNotNull(pendingDownload).invoke(result)
            pendingDownload = null
        }

        fun completeDelete(result: Result<Unit>) {
            requireNotNull(pendingDelete).invoke(result)
            pendingDelete = null
        }
    }
}
