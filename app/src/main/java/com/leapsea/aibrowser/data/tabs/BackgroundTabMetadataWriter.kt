package com.leapsea.aibrowser.data.tabs

import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.tabs.BrowserTabPageMetadata
import com.leapsea.aibrowser.domain.tabs.BrowserTabRepository
import java.util.concurrent.Executor

/**
 * 把页面标题/网址的高频变化移出主线程：同一 Tab 的未写入更新只保留最新一条，
 * 由单一串行执行器按序写库。SPA 的 pushState、无限滚动等场景因此不会在主线程频繁写 SQLite。
 *
 * 只有这类可合并的元数据走异步；选择、关闭、移动等结构性命令仍同步执行，失败时调用方可立即回滚 UI。
 * 旧写入不会覆盖新状态：仓储以 updated_at 守卫，整行保存总是携带更晚的时间戳。
 */
class BackgroundTabMetadataWriter(
    private val repository: BrowserTabRepository,
    private val executor: Executor,
) {
    private val lock = Any()
    private val pending = LinkedHashMap<String, BrowserTabPageMetadata>()
    private var drainScheduled = false

    fun enqueue(metadata: BrowserTabPageMetadata) {
        val schedule = synchronized(lock) {
            pending[metadata.tabId] = metadata
            (!drainScheduled).also { drainScheduled = true }
        }
        if (schedule) executor.execute(::drain)
    }

    /** 一次取走全部待写项，写入期间新到达的更新会触发下一轮。 */
    private fun drain() {
        while (true) {
            val batch = synchronized(lock) {
                if (pending.isEmpty()) {
                    drainScheduled = false
                    return
                }
                pending.values.toList().also { pending.clear() }
            }
            batch.forEach { metadata ->
                // 单条失败（例如 Tab 已被关闭删除）只记录诊断，不影响后续写入。
                runCatching { repository.updatePageMetadata(metadata) }
                    .onFailure { AppLogger.error("Unable to persist tab page metadata", it) }
            }
        }
    }
}
