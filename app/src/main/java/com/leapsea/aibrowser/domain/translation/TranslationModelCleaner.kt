package com.leapsea.aibrowser.domain.translation

/**
 * 删除全部已下载的离线翻译模型（清除数据时由用户显式勾选触发）。
 *
 * 先向翻译进程查询已下载语种，再逐个顺序删除，避免并发 Binder 调用；单个失败不中断其余删除。
 * 结果为成功删除的数量；查询失败或任一删除失败时返回失败。
 */
class TranslationModelCleaner(private val modelManager: TranslationModelManager) {
    fun deleteAll(onComplete: (Result<Int>) -> Unit) {
        modelManager.downloadedLanguageTags { listed ->
            listed.fold(
                onSuccess = { tags -> deleteSequentially(tags.sorted(), deleted = 0, failed = false, onComplete) },
                onFailure = { onComplete(Result.failure(it)) },
            )
        }
    }

    private fun deleteSequentially(remaining: List<String>, deleted: Int, failed: Boolean, onComplete: (Result<Int>) -> Unit) {
        if (remaining.isEmpty()) {
            onComplete(if (failed) Result.failure(IllegalStateException("部分翻译模型删除失败")) else Result.success(deleted))
            return
        }
        modelManager.delete(remaining.first()) { result ->
            deleteSequentially(
                remaining.drop(1),
                deleted = if (result.isSuccess) deleted + 1 else deleted,
                failed = failed || result.isFailure,
                onComplete = onComplete,
            )
        }
    }
}
