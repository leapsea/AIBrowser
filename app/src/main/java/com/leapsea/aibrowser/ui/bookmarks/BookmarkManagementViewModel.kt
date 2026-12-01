package com.leapsea.aibrowser.ui.bookmarks

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeIndex
import androidx.lifecycle.ViewModel
import com.leapsea.aibrowser.domain.bookmarks.Bookmark
import com.leapsea.aibrowser.domain.bookmarks.BookmarkIconStore
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.bookmarks.BookmarkRepository
import java.util.concurrent.atomic.AtomicInteger

data class BookmarkManagementState(
    val treeNodes: List<BookmarkNode> = emptyList(),
    val currentNodes: List<BookmarkNode> = emptyList(),
    val currentParentId: String? = null,
    val changed: Boolean = false,
    val loading: Boolean = false,
    val loadFailed: Boolean = false,
    val index: BookmarkTreeIndex = BookmarkTreeIndex(treeNodes),
)

/**
 * 收藏树快照、目录导航与写操作的 ViewModel 边界。
 * 单次后台读取同时生成整树和当前子项，世代号阻止迟到结果覆盖新目录。
 */
data class BookmarkRowsProjection(val query: String, val parentId: String?, val index: BookmarkTreeIndex, val rows: List<BookmarkNode>)

class BookmarkManagementViewModel(
    private val repository: BookmarkRepository,
    private val iconStore: BookmarkIconStore,
) : ViewModel() {
    private val generation = AtomicInteger()
    private var searchGeneration = 0L
    private var searchJob: Job? = null
    private val mutableProjection = MutableLiveData<BookmarkRowsProjection>()
    val projection: LiveData<BookmarkRowsProjection> = mutableProjection
    private val mutableState = MutableLiveData(BookmarkManagementState())
    val state: LiveData<BookmarkManagementState> = mutableState

    val currentState: BookmarkManagementState
        get() = mutableState.value ?: BookmarkManagementState()

    fun restore(parentId: String?, changed: Boolean) {
        // 已有快照表示 ViewModel 跨越了重建，不再用 Bundle 回退它。
        if (currentState.treeNodes.isNotEmpty() || currentState.loading) return
        mutableState.value = currentState.copy(currentParentId = parentId, changed = changed)
    }

    fun load(parentId: String? = currentState.currentParentId) {
        val requestGeneration = generation.incrementAndGet()
        mutableState.value = currentState.copy(loading = true, loadFailed = false)
        // 在主线程固定导航与 changed 基线，后台不读取可变 LiveData。
        val previous = currentState
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    // 当前目录由同一整树快照推导，不再第二次查询混入另一个提交版本。
                    val snapshot = repository.snapshotTree().nodes
                    // 哈希索引与路径缓存也在后台构建，节点上限不会放大首帧开销。
                    val index = BookmarkTreeIndex(snapshot)
                    // 父目录被删除或不再是目录时回到根层，不重建已删除对象。
                    val resolvedParent = parentId?.takeIf { index.node(it)?.kind == BookmarkNodeKind.FOLDER }
                    BookmarkManagementState(
                        treeNodes = snapshot,
                        currentNodes = index.children(resolvedParent),
                        currentParentId = resolvedParent,
                        changed = previous.changed,
                        index = index,
                    )
                }.getOrElse { previous.copy(loading = false, loadFailed = true) }
            }
            // 在主线程交付时再次检查代次，不能只在 postValue 之前检查。
            // changed 可能被本轮加载期间的写入置为 true，交付不能把它退回旧值。
            if (requestGeneration == generation.get()) mutableState.value = result.copy(changed = currentState.changed)
        }
    }

    // 目录切换只投影现有快照；返回页面时的 load 再从数据库更新整树。
    fun navigate(parentId: String?) {
        val current = currentState
        // 尚无可靠快照时仍走读取路径，避免把失败缓存当作空目录。
        if (current.loadFailed || current.loading) { load(parentId); return }
        val resolved = parentId?.takeIf { current.index.node(it)?.kind == BookmarkNodeKind.FOLDER }
        mutableState.value = current.copy(currentParentId = resolved, currentNodes = current.index.children(resolved))
    }

    /** 查询与快照双重校验，快速输入或切换目录时只有最后一次投影可以发布。 */
    fun project(query: String, separator: String) {
        // 输入变化先使旧查询失效；空查询也会取消上一轮全树过滤。
        val request = ++searchGeneration
        searchJob?.cancel()
        val snapshot = currentState
        // 目录浏览直接使用已按 position 排好的子项，不强制文件夹优先。
        if (query.isEmpty()) {
            mutableProjection.value = BookmarkRowsProjection(query, snapshot.currentParentId, snapshot.index, snapshot.currentNodes)
            return
        }
        searchJob = viewModelScope.launch {
            // 合并连续按键，避免对 50k 节点启动多轮已失效的 CPU 过滤。
            delay(120)
            val rows = withContext(Dispatchers.Default) { snapshot.index.search(query, separator) }
            // 数据快照或目录在过滤期间变化时，结果失效，等待新投影。
            if (request == searchGeneration && currentState.index === snapshot.index &&
                currentState.currentParentId == snapshot.currentParentId
            ) mutableProjection.value = BookmarkRowsProjection(query, snapshot.currentParentId, snapshot.index, rows)
        }
    }

    fun cancelPendingLoads() {
        // 只使返回值失效，不强行中断正在执行的 SQLite I/O。
        generation.incrementAndGet()
        searchGeneration++
        // 页面停止后不保留可交付的查询任务，但不打断 SQLite 正在进行的读取。
        searchJob?.cancel()
    }

    fun createFolder(parentId: String?, title: String): Result<BookmarkNode> = write {
        repository.createFolder(parentId, title)
    }

    fun updateFolder(id: String, title: String): Result<BookmarkNode> = write {
        repository.updateFolder(id, title)
    }

    fun moveNode(id: String, targetParentId: String?): Result<Unit> = write {
        repository.moveNode(id, targetParentId)
    }

    fun reorderChildren(parentId: String?, idsInDisplayOrder: List<String>): Boolean = runCatching {
        repository.reorderChildren(parentId, idsInDisplayOrder)
        val current = currentState
        val positions = idsInDisplayOrder.withIndex().associate { it.value to it.index }
        // 同层节点同时更新列表顺序和树内 position，成功后不会等待下一次数据库读取才停止跳动。
        val reorderedChildren = idsInDisplayOrder.mapNotNull { id ->
            current.index.node(id)?.copy(position = positions.getValue(id))
        }
        val reorderedTree = current.treeNodes.map { node ->
            positions[node.id]?.takeIf { node.parentId == parentId }?.let { node.copy(position = it) } ?: node
        }
        mutableState.value = current.copy(
            treeNodes = reorderedTree,
            index = BookmarkTreeIndex(reorderedTree),
            currentNodes = reorderedChildren,
            changed = true,
        )
    }.onFailure {
        // 失败时重新读取事实源，临时拖动顺序不得冒充已经保存。
        load(parentId)
    }.isSuccess

    fun deleteFolder(id: String): Result<Unit> = write {
        repository.deleteFolderRecursively(id)
        Unit
    }

    fun findByUrl(url: String): Result<Bookmark?> = runCatching { repository.findByUrl(url) }

    fun createBookmark(parentId: String?, url: String, title: String): Result<Bookmark> = write {
        // 手动录入不携带 favicon；网页实际访问并重新收藏时仍可由既有图标流程补齐。
        repository.createBookmark(parentId, url, title)
    }

    fun updateBookmark(id: String, url: String, title: String, iconPath: String?): Result<Bookmark> = write {
        repository.update(id, url, title, iconPath)
    }

    fun deleteBookmark(id: String): Result<Unit> = write {
        repository.deleteBookmark(id)
    }

    fun markChanged() {
        // 导入由独立传输线程写库，完成后仍需把首页刷新信号并入本页面结果。
        mutableState.value = currentState.copy(changed = true)
    }

    // 图标损坏只影响装饰投影，不应让收藏行进入整体失败态。
    fun readIcon(relativePath: String): ByteArray? = runCatching { iconStore.read(relativePath) }.getOrNull()

    private fun <T> write(action: () -> T): Result<T> = runCatching(action).onSuccess {
        // changed 只表示浏览器需刷新首页，列表内容仍以下一次仓储读取为准。
        mutableState.value = currentState.copy(changed = true)
    }
}
