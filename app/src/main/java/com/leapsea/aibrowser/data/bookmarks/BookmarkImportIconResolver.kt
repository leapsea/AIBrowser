package com.leapsea.aibrowser.data.bookmarks

import com.leapsea.aibrowser.domain.bookmarks.BookmarkDraft
import com.leapsea.aibrowser.domain.bookmarks.BookmarkEntryDraft
import com.leapsea.aibrowser.domain.bookmarks.BookmarkFaviconClient
import com.leapsea.aibrowser.domain.bookmarks.BookmarkIconStore
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeDraft
import com.leapsea.aibrowser.domain.bookmarks.FolderDraft
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ExecutorService
import java.util.concurrent.atomic.AtomicInteger

/**
 * 导入解析阶段的图标补全器。相同主机只请求一次 /favicon.ico，
 * 并发工作者通过原子索引拉取任务，避免为极端导入文件创建数万个 Future。
 * 网络拉取在数据库合并之前完成，因此新节点第一次写入就携带图标路径。
 * 任一主机超时、解码失败或本地文件失败均只影响该主机的装饰图标。
 * 本类不持有 Activity，不将导入结果或网络响应持久化为独立任务。
 */
class BookmarkImportIconResolver(
    private val client: BookmarkFaviconClient,
    private val iconStore: BookmarkIconStore,
    private val executor: ExecutorService,
    private val maxWorkers: Int = DEFAULT_WORKERS,
) {
    fun resolve(draft: BookmarkTreeDraft): BookmarkTreeDraft {
        val representativeByHost = linkedMapOf<String, String>()
        fun collect(entries: List<BookmarkEntryDraft>) {
            // 草稿深度已在 Codec/Policy 边界限制，这里只负责保留既有树顺序。
            entries.forEach { entry ->
                when (entry) {
                    is FolderDraft -> collect(entry.children)
                    is BookmarkDraft -> if (entry.iconPath == null) {
                        host(entry.url)?.let { representativeByHost.putIfAbsent(it, entry.url) }
                    }
                }
            }
        }
        collect(draft.children)
        if (representativeByHost.isEmpty()) return draft

        val hosts = representativeByHost.entries.toList()
        val iconPaths = ConcurrentHashMap<String, String>()
        val next = AtomicInteger()
        val workers = minOf(maxWorkers.coerceAtLeast(1), hosts.size)
        val futures = runCatching {
            // 固定数量工作者共享索引，空闲线程可以继续处理较快的后续主机。
            List(workers) {
                executor.submit {
                    while (true) {
                        val index = next.getAndIncrement()
                        if (index >= hosts.size) return@submit
                        val (host, pageUrl) = hosts[index]
                        val png = runCatching { client.fetch(pageUrl) }.getOrNull() ?: continue
                        runCatching { iconStore.save(pageUrl, png) }
                            .getOrNull()
                            ?.let { path -> iconPaths[host] = path }
                    }
                }
            }
        }.getOrElse { return draft }
        futures.forEach { future -> runCatching { future.get() } }

        // 使用 copy 生成新草稿，不让并发结果反向篡改 Codec 返回的不可变快照。
        fun attach(entries: List<BookmarkEntryDraft>): List<BookmarkEntryDraft> = entries.map { entry ->
            when (entry) {
                is FolderDraft -> entry.copy(children = attach(entry.children))
                is BookmarkDraft -> entry.copy(iconPath = entry.iconPath ?: host(entry.url)?.let(iconPaths::get))
            }
        }
        return BookmarkTreeDraft(attach(draft.children))
    }

    private fun host(url: String): String? = runCatching { URI(url).host.lowercase() }.getOrNull()

    companion object {
        private const val DEFAULT_WORKERS = 4
    }
}
