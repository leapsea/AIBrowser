package com.leapsea.aibrowser.ui.bookmarks

import java.util.concurrent.Executors

/**
 * 进程内保存一次收藏传输的状态，使收藏页重建后能恢复按钮状态并显示一次最终反馈。
 * 不持久化 URI、HTML 或历史任务；进程结束后自然回到空闲，符合一次性 SAF 授权边界。
 */
object BookmarkTransferCoordinator {
    // Coordinator 只协调同进程的单次传输，绝不把 SAF URI 或内容提升为可跨进程恢复的数据。
    enum class Operation { IMPORT, EXPORT }

    fun interface ImportListener {
        fun onImportSucceeded(revision: Long)
    }

    fun interface StateListener {
        fun onTransferChanged()
    }

    enum class FailureKind {
        IMPORT_GENERIC,
        INPUT_TOO_LARGE,
        NODE_LIMIT,
        DEPTH_LIMIT,
        EXPORT_GENERIC,
        EXPORT_INCOMPLETE,
    }

    sealed interface Result {
        // 导入统计保留目录与链接两个维度，Settings 才能准确解释树合并而不是只报告 URL。
        data class Imported(
            val importedFolders: Int,
            val reusedFolders: Int,
            val importedBookmarks: Int,
            val skippedDuplicates: Int,
            val skippedInvalid: Int,
        ) : Result

        data class Exported(val bookmarks: Int, val folders: Int) : Result
        data class Failed(val kind: FailureKind) : Result
    }

    data class Snapshot(val working: Operation?, val result: Result?, val bookmarkRevision: Long)

    // 同一时刻只允许一个工作项，避免导入事务与导出快照交错产生用户无法解释的摘要。
    private var working: Operation? = null
    private var result: Result? = null
    private var bookmarkRevision = 0L
    private val importListeners = linkedSetOf<ImportListener>()
    private val stateListeners = linkedSetOf<StateListener>()
    // DocumentProvider 的慢流只占用专用串行线程，不能长期堵塞设置同步或诊断共享执行器。
    private val transferExecutor = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "bookmark-transfer").apply { isDaemon = true }
    }

    @Synchronized
    fun begin(operation: Operation): Boolean {
        if (working != null) return false
        // 新请求开始即移除旧摘要，重建页面只会看到当前进度，避免把历史成功误认为本次结果。
        result = null
        working = operation
        return true
    }

    fun finish(result: Result) {
        val notification = synchronized(this) {
            working = null
            this.result = result
            // 仅导入改变收藏树；导出不触发首页重载，避免无数据变化时重建内部页。
            val importedRevision = if (result is Result.Imported) {
                bookmarkRevision += 1
                bookmarkRevision
            } else null
            FinishNotification(importedRevision, importListeners.toList(), stateListeners.toList())
        }
        // 回调必须在锁外执行，Activity 刷新或其他监听器不能反向阻塞下一次传输状态更新。
        notification.importedRevision?.let { revision ->
            notification.importListeners.forEach { listener -> runCatching { listener.onImportSucceeded(revision) } }
        }
        notification.stateListeners.forEach { listener -> runCatching { listener.onTransferChanged() } }
    }

    @Synchronized
    fun addImportListener(listener: ImportListener) {
        // Set 去重允许同一页面在异常重入 onStart 时安全注册，避免一次导入触发多次首页重载。
        importListeners += listener
    }

    @Synchronized
    fun removeImportListener(listener: ImportListener) {
        // 只移除回调引用，不影响已经提交的 revision；下次可见时仍能靠快照补偿刷新。
        importListeners -= listener
    }

    @Synchronized
    fun addStateListener(listener: StateListener) {
        stateListeners += listener
    }

    @Synchronized
    fun removeStateListener(listener: StateListener) {
        stateListeners -= listener
    }

    // 传输只允许串行提交；执行器归 Coordinator 所有，避免 SettingsActivity 生命周期持有后台工作队列。
    fun execute(block: () -> Unit) {
        transferExecutor.execute(block)
    }

    @Synchronized
    // 返回值复制当前状态，调用方不能拿到可写集合或通过旧 Activity 改写共享传输结果。
    fun snapshot(): Snapshot = Snapshot(working, result, bookmarkRevision)

    /**
     * Toast 属于一次性界面事件；读取后立即清空，避免 onResume 或配置重建重复显示历史结果。
     * 收藏 revision 单独保留，因此消费反馈不会影响 Browser 对导入数据的补偿刷新。
     */
    @Synchronized
    fun consumeResult(): Result? = result.also { result = null }

    private data class FinishNotification(
        val importedRevision: Long?,
        val importListeners: List<ImportListener>,
        val stateListeners: List<StateListener>,
    )
}
