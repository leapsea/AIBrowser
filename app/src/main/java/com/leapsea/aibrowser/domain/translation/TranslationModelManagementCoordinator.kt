package com.leapsea.aibrowser.domain.translation

import java.util.concurrent.CopyOnWriteArraySet

/** 模型管理页可观察的稳定状态；SDK Task 和 Activity 生命周期不直接互相持有。 */
data class TranslationModelManagementState(
    val initialized: Boolean = false,
    val refreshing: Boolean = false,
    val downloadedLanguageTags: Set<String> = emptySet(),
    val downloadingLanguageTags: Set<String> = emptySet(),
    val deletingLanguageTags: Set<String> = emptySet(),
    val error: TranslationModelManagementError? = null,
)

data class TranslationModelManagementError(
    val operation: TranslationModelOperation,
    val languageTag: String? = null,
)

enum class TranslationModelOperation {
    REFRESH,
    DOWNLOAD,
    DELETE,
}

/**
 * 进程级模型操作协调器。
 *
 * 下载和删除可以跨设置页重建继续投影；刷新期间禁止启动写操作，避免一个较早的模型清单
 * 覆盖刚完成的下载结果。ML Kit 不公开字节级进度，因此下载中只表达 Task 仍在执行。
 */
class TranslationModelManagementCoordinator(
    private val modelManager: TranslationModelManager,
) {
    fun interface Listener {
        fun onStateChanged(state: TranslationModelManagementState)
    }

    private val lock = Any()
    // 监听器可从 Activity 主线程增删，也可能在 ML Kit 回调线程被遍历。
    private val listeners = CopyOnWriteArraySet<Listener>()
    // 所有状态读写均经过 lock，回调发布则在锁外进行，避免 UI 重入锁。
    private var state = TranslationModelManagementState()

    /** 返回不可变快照，不向界面暴露内部同步原语。 */
    fun currentState(): TranslationModelManagementState = synchronized(lock) { state }

    fun addListener(listener: Listener) {
        listeners += listener
        // 新页面立即获得下载中的现状，旋转后不会短暂回退为等待下载。
        listener.onStateChanged(currentState())
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    fun refresh() {
        // 允许在下载或删除进行时刷新清单，以便 UI 更新其他模型的状态。
        val shouldRefresh = synchronized(lock) {
            if (state.refreshing) {
                false
            } else {
                state = state.copy(refreshing = true, error = null)
                true
            }
        }
        if (!shouldRefresh) return
        // 先发布刷新态，避免 Binder 较慢时页面看似无响应。
        publish()
        modelManager.downloadedLanguageTags { result ->
            update { current ->
                result.fold(
                    onSuccess = { downloaded ->
                        current.copy(
                            initialized = true,
                            refreshing = false,
                            downloadedLanguageTags = downloaded,
                            error = null,
                        )
                    },
                    onFailure = {
                        current.copy(
                            initialized = true,
                            refreshing = false,
                            error = TranslationModelManagementError(TranslationModelOperation.REFRESH),
                        )
                    },
                )
            }
        }
    }

    fun download(languageTag: String, wifiOnly: Boolean) {
        // 允许在刷新期间启动下载。同一语种只允许一个写任务，已下载模型的重复点击保持幂等。
        val shouldDownload = synchronized(lock) {
            val busy = (languageTag in state.downloadingLanguageTags) ||
                (languageTag in state.deletingLanguageTags)
            if (busy || (languageTag in state.downloadedLanguageTags)) {
                false
            } else {
                state = state.copy(
                    initialized = true,
                    downloadingLanguageTags = state.downloadingLanguageTags + languageTag,
                    error = null,
                )
                true
            }
        }
        if (!shouldDownload) return
        // 下载完成前先从等待组移动到下载中组。
        publish()
        modelManager.download(languageTag, wifiOnly) { result ->
            update { current ->
                val downloading = current.downloadingLanguageTags - languageTag
                result.fold(
                    onSuccess = {
                        current.copy(
                            downloadedLanguageTags = current.downloadedLanguageTags + languageTag,
                            downloadingLanguageTags = downloading,
                            error = null,
                        )
                    },
                    onFailure = {
                        current.copy(
                            downloadingLanguageTags = downloading,
                            error = TranslationModelManagementError(
                                TranslationModelOperation.DOWNLOAD,
                                languageTag,
                            ),
                        )
                    },
                )
            }
        }
    }

    /** 将长期未回调的 SDK 下载恢复为可重试失败态。 */
    fun expireDownload(languageTag: String) {
        val expired = synchronized(lock) {
            if (languageTag !in state.downloadingLanguageTags) {
                false
            } else {
                state = state.copy(
                    downloadingLanguageTags = state.downloadingLanguageTags - languageTag,
                    error = TranslationModelManagementError(
                        TranslationModelOperation.DOWNLOAD,
                        languageTag,
                    ),
                )
                true
            }
        }
        if (expired) publish()
    }

    fun delete(languageTag: String) {
        // 允许在刷新期间启动删除。未下载语种不能发出删除；删除中仍保留在已下载组并显示忙碌态。
        val shouldDelete = synchronized(lock) {
            val busy = (languageTag in state.downloadingLanguageTags) ||
                (languageTag in state.deletingLanguageTags)
            if (busy || (languageTag !in state.downloadedLanguageTags)) {
                false
            } else {
                state = state.copy(
                    deletingLanguageTags = state.deletingLanguageTags + languageTag,
                    error = null,
                )
                true
            }
        }
        if (!shouldDelete) return
        // 删除结果返回前保持模型可识别，失败时无需猜测恢复位置。
        publish()
        modelManager.delete(languageTag) { result ->
            update { current ->
                val deleting = current.deletingLanguageTags - languageTag
                result.fold(
                    onSuccess = {
                        current.copy(
                            downloadedLanguageTags = current.downloadedLanguageTags - languageTag,
                            deletingLanguageTags = deleting,
                            error = null,
                        )
                    },
                    onFailure = {
                        current.copy(
                            deletingLanguageTags = deleting,
                            error = TranslationModelManagementError(
                                TranslationModelOperation.DELETE,
                                languageTag,
                            ),
                        )
                    },
                )
            }
        }
    }

    private fun update(transform: (TranslationModelManagementState) -> TranslationModelManagementState) {
        // 状态替换与通知分离，监听器回调不能阻塞后续状态读取。
        synchronized(lock) { state = transform(state) }
        publish()
    }

    private fun publish() {
        // 每次通知复用同一快照，所有观察者看到一致的集合组合。
        val snapshot = currentState()
        listeners.forEach { it.onStateChanged(snapshot) }
    }
}
