package com.leapsea.aibrowser.data.bookmarks

import android.content.ContentValues
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import com.leapsea.aibrowser.core.AppError
import com.leapsea.aibrowser.data.automation.BrowserDatabaseHelper
import com.leapsea.aibrowser.domain.bookmarks.Bookmark
import com.leapsea.aibrowser.domain.bookmarks.BookmarkDeleteResult
import com.leapsea.aibrowser.domain.bookmarks.BookmarkDraft
import com.leapsea.aibrowser.domain.bookmarks.BookmarkEntryDraft
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNode
import com.leapsea.aibrowser.domain.bookmarks.BookmarkNodeKind
import com.leapsea.aibrowser.domain.bookmarks.BookmarkRepository
import com.leapsea.aibrowser.domain.bookmarks.BookmarkSiblingOrderPolicy
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeDraft
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreePolicy
import com.leapsea.aibrowser.domain.bookmarks.BookmarkTreeSnapshot
import com.leapsea.aibrowser.domain.bookmarks.BookmarkUrlPolicy
import com.leapsea.aibrowser.domain.bookmarks.FolderDraft
import com.leapsea.aibrowser.domain.bookmarks.ImportResult
import java.util.UUID

class SQLiteBookmarkRepository(
    private val databaseHelper: BrowserDatabaseHelper,
) : BookmarkRepository {
    /**
     * 首页仍消费平面 Bookmark 列表，但列表顺序已改为树的深度优先顺序。
     * 文件夹本身不映射为 Bookmark，因此旧首页无需理解新节点类型。
     */
    override fun listBookmarks(): List<Bookmark> = wrapStorage {
        // 全树只查询一次再做内存 DFS，避免逐目录查询在并发写入下读到不同快照。
        depthFirst(queryAllNodes(databaseHelper.readableDatabase)).mapNotNull(BookmarkNode::asBookmark)
    }

    override fun findByUrl(url: String): Bookmark? = wrapStorage {
        // URL 由条件唯一索引保证至多一条，因此旧单值 API 仍有确定语义。
        // 该结论依赖查询和索引共用 kind=BOOKMARK 条件；文件夹的 NULL URL 不在唯一域内。
        findBookmarkNodeByUrl(databaseHelper.readableDatabase, url)?.asBookmark()
    }

    /**
     * 兼容旧入口：新 URL 追加到根目录；已有 URL 仅更新内容，不会隐式移动目录。
     * 读取与写入必须共用同一事务，使全局 URL 唯一不依赖竞态时序。
     */
    override fun save(url: String, title: String, iconPath: String?): Bookmark = wrapStorage {
        writeTransaction { db ->
            val normalizedUrl = requireUrl(url)
            val previous = findBookmarkNodeByUrl(db, normalizedUrl)
            // 不使用 SQLite REPLACE，因为它的“先删后插”会改变节点 ID 并可触发子树级联删除。
            val now = System.currentTimeMillis()
            val node = if (previous == null) {
                insertBookmark(
                    db = db,
                    parentId = null,
                    url = normalizedUrl,
                    title = normalizedTitle(title, normalizedUrl),
                    iconPath = iconPath,
                    createdAt = now,
                    updatedAt = now,
                )
            } else {
                updateBookmarkNode(
                    db,
                    previous,
                    normalizedUrl,
                    normalizedTitle(title, normalizedUrl),
                    iconPath,
                    now,
                )
            }
            requireNotNull(node.asBookmark())
        }
    }

    /**
     * 手动新建收藏不会复用 save 的“已存在即更新”行为，否则用户可能在不知情时改写旧收藏。
     * 父目录验证、全局 URL 去重与末尾位置分配都在同一写事务内完成。
     */
    override fun createBookmark(parentId: String?, url: String, title: String, iconPath: String?): Bookmark = wrapStorage {
        writeTransaction { db ->
            if (parentId != null) requireNode(db, parentId, BookmarkNodeKind.FOLDER)
            val normalizedUrl = requireUrl(url)
            if (findBookmarkNodeByUrl(db, normalizedUrl) != null) {
                throw AppError.InvalidInput("BOOKMARK_URL_ALREADY_SAVED")
            }
            val now = System.currentTimeMillis()
            requireNotNull(
                insertBookmark(
                    db = db,
                    parentId = parentId,
                    url = normalizedUrl,
                    title = normalizedTitle(title, normalizedUrl),
                    iconPath = iconPath,
                    createdAt = now,
                    updatedAt = now,
                ).asBookmark(),
            )
        }
    }

    override fun update(id: String, url: String, title: String, iconPath: String?): Bookmark = wrapStorage {
        writeTransaction { db ->
            val current = requireNode(db, id, BookmarkNodeKind.BOOKMARK)
            val normalizedUrl = requireUrl(url)
            val duplicate = findBookmarkNodeByUrl(db, normalizedUrl)
            // 预检提供可识别业务错误，条件唯一索引则防止并发写入穿透预检。
            if (duplicate != null && duplicate.id != id) throw AppError.InvalidInput("BOOKMARK_URL_ALREADY_SAVED")
            val updated = updateBookmarkNode(
                db,
                current,
                normalizedUrl,
                normalizedTitle(title, normalizedUrl),
                iconPath,
                System.currentTimeMillis(),
            )
            requireNotNull(updated.asBookmark())
        }
    }

    override fun deleteByUrl(url: String) = wrapStorage {
        // 兼容删除也必须压紧原目录顺序，不能只做一条 SQL delete。
        writeTransaction { db ->
            val node = findBookmarkNodeByUrl(db, url) ?: return@writeTransaction Unit
            deleteBookmarkInTransaction(db, node)
        }
    }

    override fun listChildren(parentId: String?): List<BookmarkNode> = wrapStorage {
        val db = databaseHelper.readableDatabase
        // 无效父 ID 不应被伪装成空目录，否则 UI 会无法区分丢失与真正空态。
        if (parentId != null) requireNode(db, parentId, BookmarkNodeKind.FOLDER)
        queryChildren(db, parentId)
    }

    override fun getNode(id: String): BookmarkNode? = wrapStorage {
        // get 保留可空语义，便于 Activity 恢复时安全处理已删除节点。
        findNodeById(databaseHelper.readableDatabase, id)
    }

    override fun createFolder(parentId: String?, title: String): BookmarkNode = wrapStorage {
        writeTransaction { db ->
            // 父链、重名检查和末尾 position 分配必须与插入串行。
            // 否则两个并发创建可能同时观察到“未重名”或分配到相同末尾位置。
            ensureCreationDepth(db, parentId)
            val normalizedTitle = requireFolderTitle(title)
            if (findFolder(db, parentId, normalizedTitle) != null) {
                throw AppError.InvalidInput("BOOKMARK_FOLDER_ALREADY_EXISTS")
            }
            insertFolder(db, parentId, normalizedTitle, System.currentTimeMillis())
        }
    }

    override fun updateFolder(id: String, title: String): BookmarkNode = wrapStorage {
        writeTransaction { db ->
            // 文件夹更名不改变 parent/position，避免编辑文案导致节点跳动。
            val current = requireNode(db, id, BookmarkNodeKind.FOLDER)
            val normalizedTitle = requireFolderTitle(title)
            val duplicate = findFolder(db, current.parentId, normalizedTitle)
            // 预检用于返回预期错误码，同父目录条件唯一索引仍是最终一致性保障。
            if (duplicate != null && duplicate.id != id) {
                throw AppError.InvalidInput("BOOKMARK_FOLDER_ALREADY_EXISTS")
            }
            val now = System.currentTimeMillis()
            val affected = db.update(
                TABLE,
                ContentValues().apply {
                    put("title", normalizedTitle)
                    put("updated_at", now)
                },
                "id = ?",
                arrayOf(id),
            )
            if (affected != 1) throw AppError.Storage("BOOKMARK_FOLDER_UPDATE_FAILED")
            current.copy(title = normalizedTitle, updatedAtEpochMs = now)
        }
    }

    override fun deleteBookmark(id: String) = wrapStorage {
        // ID 是删除的真正身份边界，避免以可编辑 URL 误命中其他节点。
        // 删除后兄弟 position 必须在同一事务内压紧，否则下次追加会持续放大稀疏序号。
        writeTransaction { db ->
            deleteBookmarkInTransaction(db, requireNode(db, id, BookmarkNodeKind.BOOKMARK))
        }
    }

    /** 这是唯一的目录删除 API；命名显式揭示整棵子树会在同一事务内级联删除。 */
    override fun deleteFolderRecursively(id: String): BookmarkDeleteResult = wrapStorage {
        writeTransaction { db ->
            val folder = requireNode(db, id, BookmarkNodeKind.FOLDER)
            val subtree = subtreeNodes(queryAllNodes(db), id)
            // 计数在删除前的同一写快照中计算，不会与并发变更错位。
            // 返回计数包含目标文件夹本身；只有整棵级联删除成功后才提交这个结果。
            val result = BookmarkDeleteResult(
                deletedFolders = subtree.count { it.kind == BookmarkNodeKind.FOLDER },
                deletedBookmarks = subtree.count { it.kind == BookmarkNodeKind.BOOKMARK },
            )
            // 没有数据库 CASCADE；子孙到父节点的显式删除就是业务语义本身。
            subtree.asReversed().forEach { node ->
                val affected = db.delete(TABLE, "id = ?", arrayOf(node.id))
                if (affected != 1) throw AppError.Storage("BOOKMARK_FOLDER_DELETE_FAILED")
            }
            compactChildren(db, folder.parentId)
            result
        }
    }

    /**
     * 移动默认追加到目标目录末尾。先用临时负位置移出源顺序，再压紧源目录，
     * 避免立即生效的 parent+position 唯一索引在调整中间态误报冲突。
     */
    override fun moveNode(id: String, targetParentId: String?) = wrapStorage {
        writeTransaction { db ->
            val current = requireNode(db, id)
            val allNodes = queryAllNodes(db)
            // 深度检查必须同时纳入目标祖先链和当前整棵子树高度。
            val targetDepth = parentDepth(allNodes, targetParentId, movingNodeId = id)
            val folderHeight = subtreeFolderHeight(allNodes, id)
            validateMoveDepth(targetDepth, folderHeight)
            if (current.kind == BookmarkNodeKind.FOLDER) {
                // 移动后的同父目录仍需满足文件夹精确名称唯一。
                val duplicate = findFolder(db, targetParentId, current.title)
                if (duplicate != null && duplicate.id != id) {
                    throw AppError.InvalidInput("BOOKMARK_FOLDER_ALREADY_EXISTS")
                }
            }

            val parked = db.update(
                TABLE,
                ContentValues().apply { put("position", TEMP_POSITION) },
                "id = ?",
                arrayOf(id),
            )
            if (parked != 1) throw AppError.Storage("BOOKMARK_MOVE_FAILED")
            // 停泊负位置和最终 parent/position 更新属于同一事务，中途失败不会泄漏负值。
            compactChildren(db, current.parentId, excludedId = id)
            // 即使原目录与目标目录相同，在压紧后重算也会稳定得到末尾位置。
            val targetPosition = nextPosition(db, targetParentId, excludedId = id)
            val moved = db.update(
                TABLE,
                ContentValues().apply {
                    putNullable("parent_id", targetParentId)
                    put("position", targetPosition)
                    put("updated_at", System.currentTimeMillis())
                },
                "id = ?",
                arrayOf(id),
            )
            if (moved != 1) throw AppError.Storage("BOOKMARK_MOVE_FAILED")
        }
    }

    override fun reorderChildren(parentId: String?, idsInDisplayOrder: List<String>) = wrapStorage {
        writeTransaction { db ->
            if (parentId != null) requireNode(db, parentId, BookmarkNodeKind.FOLDER)
            // 校验和两阶段位置写入必须共享事务快照，防止并发增删形成部分排序。
            val current = queryChildren(db, parentId)
            val orderedIds = BookmarkSiblingOrderPolicy.orderedIds(current, idsInDisplayOrder)
            current.forEachIndexed { index, node ->
                val affected = db.update(
                    TABLE,
                    ContentValues().apply { put("position", TEMP_POSITION + index) },
                    "id = ?",
                    arrayOf(node.id),
                )
                if (affected != 1) throw AppError.Storage("BOOKMARK_ORDER_UPDATE_FAILED")
            }
            // 全部兄弟先停泊到互不冲突的负值，交换位置不会撞上 parent+position 唯一索引。
            orderedIds.forEachIndexed { position, id ->
                val affected = db.update(
                    TABLE,
                    ContentValues().apply { put("position", position) },
                    "id = ?",
                    arrayOf(id),
                )
                if (affected != 1) throw AppError.Storage("BOOKMARK_ORDER_UPDATE_FAILED")
            }
        }
    }

    override fun snapshotTree(): BookmarkTreeSnapshot = wrapStorage {
        // 导出快照是单次查询后的内存投影，不在编码过程中持有数据库锁。
        // 父子关系和混合顺序来自同一查询快照，不会把两次并发状态拼成一棵树。
        BookmarkTreeSnapshot(depthFirst(queryAllNodes(databaseHelper.readableDatabase)))
    }

    /**
     * Chrome 树在单一写事务中合并：同父同名文件夹复用，新节点追加，重复 URL 跳过。
     * 任一 SQLite 写入失败都不会返回 ImportResult，finally 将回滚已写入的完整批次。
     */
    override fun mergeTree(parentId: String?, draft: BookmarkTreeDraft): ImportResult = wrapStorage {
        // 节点数和相对深度先在事务外检查，目标目录则必须在写锁内重新确认。
        // 事务外检查只做资源限流，不作为持久化正确性依据，避免产生 TOCTOU 窗口。
        validateDraft(draft, baseDepth = 0)
        writeTransaction { db ->
            val targetDepth = parentDepth(queryAllNodes(db), parentId)
            // 相对草稿可能合法，但挂到深目录后仍可超限，因此在锁内二次校验。
            // 锁内校验失败发生在首条 INSERT 之前，无需靠事后清理修复半棵树。
            validateDraft(draft, targetDepth)
            val result = ImportAccumulator()
            // 累计器只存在于本事务调用栈；SQLite 失败时异常越过返回点，不会误报部分成功。
            mergeEntries(db, parentId, draft.children, result)
            result.toResult()
        }
    }

    private fun mergeEntries(
        db: SQLiteDatabase,
        parentId: String?,
        entries: List<BookmarkEntryDraft>,
        result: ImportAccumulator,
    ) {
        // 深度优先写入保证父文件夹总在子节点之前存在，与 Repository 父子约束一致。
        entries.forEach { entry ->
            when (entry) {
                is FolderDraft -> {
                    val title = entry.title.trim()
                    if (title.isEmpty()) {
                        // 无名目录不能被扁平化；整个子树跳过才不会改变原层级语义。
                        result.skippedInvalidEntries += countDraftNodes(entry)
                        return@forEach
                    }
                    val existing = findFolder(db, parentId, title)
                    // 只复用同父且精确同名的目录，不跨层搜索以免合并到错误分支。
                    val folder = existing ?: insertFolder(
                        db,
                        parentId,
                        title,
                        entry.createdAtEpochMs ?: System.currentTimeMillis(),
                        entry.updatedAtEpochMs,
                    )
                    if (existing == null) result.importedFolders += 1 else result.reusedFolders += 1
                    mergeEntries(db, folder.id, entry.children, result)
                }
                is BookmarkDraft -> {
                    val url = BookmarkUrlPolicy.normalize(entry.url)
                    if (url == null) {
                        // 合并 API 可被直接调用，因此不能依赖 Codec 已过滤协议、userinfo 或控制字符。
                        result.skippedInvalidEntries += 1
                    } else if (findBookmarkNodeByUrl(db, url) != null) {
                        // 全局 URL 唯一要求批内也只保留首次；前一次插入对后续查询立即可见。
                        // 跳过不更新已有节点的标题、目录或时间，所以“合并”不会静默覆盖本地收藏。
                        result.skippedDuplicateUrls += 1
                    } else {
                        val createdAt = entry.createdAtEpochMs ?: System.currentTimeMillis()
                        insertBookmark(
                            db,
                            parentId,
                            url,
                            normalizedTitle(entry.title, url),
                            entry.iconPath,
                            createdAt,
                            entry.updatedAtEpochMs ?: createdAt,
                        )
                        result.importedBookmarks += 1
                    }
                }
            }
        }
    }

    /**
     * 目录时间来自 Chrome 草稿或本地时钟，无论来源如何都不参与排序。
     * 显示顺序的唯一事实源是 position，避免导入时间改变 Chrome 结构。
     */
    private fun insertFolder(
        db: SQLiteDatabase,
        parentId: String?,
        title: String,
        createdAt: Long,
        updatedAt: Long? = null,
    ): BookmarkNode {
        // UUID 与父内 position 都在事务中产生，返回的节点与已插入行完全一致。
        val node = BookmarkNode(
            UUID.randomUUID().toString(),
            BookmarkNodeKind.FOLDER,
            parentId,
            title,
            null,
            null,
            nextPosition(db, parentId),
            createdAt,
            updatedAt ?: createdAt,
        )
        db.insertOrThrow(TABLE, null, values(node))
        return node
    }

    /**
     * iconPath 只接收已由上层图标存储管理的相对路径，Repository 不执行文件 I/O。
     * 这使 SQLite 回滚语义不会被无法原子回滚的文件系统写入破坏。
     */
    private fun insertBookmark(
        db: SQLiteDatabase,
        parentId: String?,
        url: String,
        title: String,
        iconPath: String?,
        createdAt: Long,
        updatedAt: Long,
    ): BookmarkNode {
        // 不使用 REPLACE：唯一 URL 冲突应让整批回滚，不能先删掉旧节点。
        val node = BookmarkNode(
            UUID.randomUUID().toString(),
            BookmarkNodeKind.BOOKMARK,
            parentId,
            title,
            url,
            iconPath,
            nextPosition(db, parentId),
            createdAt,
            updatedAt,
        )
        db.insertOrThrow(TABLE, null, values(node))
        return node
    }

    /**
     * 调用方已在同事务内完成 URL 重复检查，唯一索引仍是并发保护底线。
     * 影响行数不为 1 时整个操作失败，不返回与数据库不一致的复制对象。
     */
    private fun updateBookmarkNode(
        db: SQLiteDatabase,
        current: BookmarkNode,
        url: String,
        title: String,
        iconPath: String?,
        updatedAt: Long,
    ): BookmarkNode {
        // 更新只改变书签内容列，不修改 created_at、parent_id 或 position。
        val values = ContentValues().apply {
            put("url", url)
            put("title", title)
            put("updated_at", updatedAt)
            putNullable("icon_path", iconPath)
        }
        val affected = db.update(TABLE, values, "id = ?", arrayOf(current.id))
        if (affected != 1) throw AppError.Storage("BOOKMARK_UPDATE_FAILED")
        return current.copy(title = title, url = url, iconPath = iconPath, updatedAtEpochMs = updatedAt)
    }

    private fun deleteBookmarkInTransaction(db: SQLiteDatabase, node: BookmarkNode) {
        // 删除和兄弟顺序压紧是同一不可分割的持久化操作。
        val affected = db.delete(TABLE, "id = ?", arrayOf(node.id))
        if (affected != 1) throw AppError.Storage("BOOKMARK_DELETE_FAILED")
        compactChildren(db, node.parentId)
    }

    private fun ensureCreationDepth(db: SQLiteDatabase, parentId: String?) {
        // 新节点比父目录深一层，根目录的基准深度为 0。
        if (parentDepth(queryAllNodes(db), parentId) + 1 > BookmarkTreePolicy.MAX_DEPTH) {
            throw AppError.InvalidInput("BOOKMARK_DEPTH_LIMIT")
        }
    }

    /** 沿父链计算目标深度，同时在移动时拒绝把目录挂到自身或后代下。 */
    private fun parentDepth(
        nodes: List<BookmarkNode>,
        parentId: String?,
        movingNodeId: String? = null,
    ): Int {
        val byId = nodes.associateBy(BookmarkNode::id)
        var currentId = parentId
        var depth = 0
        val visited = mutableSetOf<String>()
        // visited 不仅防循环，也让数据损坏以可观测错误失败，而不是无限循环。
        // 移动时若父链遇到 movingNodeId，目标必为自身或后代，必须在任何写入前拒绝。
        while (currentId != null) {
            if (currentId == movingNodeId) throw AppError.InvalidInput("BOOKMARK_CYCLE")
            if (!visited.add(currentId)) throw AppError.Storage("BOOKMARK_TREE_CORRUPTED")
            val current = byId[currentId] ?: throw AppError.InvalidInput("BOOKMARK_PARENT_NOT_FOUND")
            if (current.kind != BookmarkNodeKind.FOLDER) throw AppError.InvalidInput("BOOKMARK_PARENT_NOT_FOLDER")
            depth += 1
            if (depth > BookmarkTreePolicy.MAX_DEPTH) throw AppError.InvalidInput("BOOKMARK_DEPTH_LIMIT")
            currentId = current.parentId
        }
        return depth
    }

    private fun subtreeFolderHeight(nodes: List<BookmarkNode>, rootId: String): Int {
        // 收藏是目录内容而非子目录：移动收藏时高度为 0，可放入第 32 层目录。
        // 移动文件夹时则计算其最深子文件夹，防止根节点合法但后代超过上限。
        val byId = nodes.associateBy(BookmarkNode::id)
        val root = byId[rootId] ?: throw AppError.InvalidInput("BOOKMARK_NODE_NOT_FOUND")
        if (root.kind == BookmarkNodeKind.BOOKMARK) return 0
        val children = nodes.groupBy(BookmarkNode::parentId)
        fun height(id: String, path: MutableSet<String>): Int {
            if (!path.add(id)) throw AppError.Storage("BOOKMARK_TREE_CORRUPTED")
            // 只有子文件夹会增加目录高度，书签叶子在此处必须被过滤。
            val childHeight = children[id].orEmpty()
                .filter { it.kind == BookmarkNodeKind.FOLDER }
                .maxOfOrNull { height(it.id, path) }
                ?: 0
            path.remove(id)
            return childHeight + 1
        }
        return height(rootId, mutableSetOf())
    }

    private fun subtreeNodes(nodes: List<BookmarkNode>, rootId: String): List<BookmarkNode> {
        // 返回前序列，删除时反转即可保证每个子孙都早于父节点。
        val byId = nodes.associateBy(BookmarkNode::id)
        val children = nodes.groupBy(BookmarkNode::parentId)
        val result = mutableListOf<BookmarkNode>()
        val visited = mutableSetOf<String>()
        fun visit(id: String) {
            if (!visited.add(id)) throw AppError.Storage("BOOKMARK_TREE_CORRUPTED")
            byId[id]?.let(result::add)
            children[id].orEmpty().forEach { visit(it.id) }
        }
        visit(rootId)
        return result
    }

    private fun depthFirst(nodes: List<BookmarkNode>): List<BookmarkNode> {
        // 先文件夹节点后其子树，同父内严格遵循混合 position，符合 Chrome 导出顺序。
        val children = nodes.groupBy(BookmarkNode::parentId)
        val result = mutableListOf<BookmarkNode>()
        val visited = mutableSetOf<String>()
        fun visit(parentId: String?) {
            children[parentId].orEmpty().sortedBy(BookmarkNode::position).forEach { node ->
                if (!visited.add(node.id)) throw AppError.Storage("BOOKMARK_TREE_CORRUPTED")
                result += node
                if (node.kind == BookmarkNodeKind.FOLDER) visit(node.id)
            }
        }
        visit(null)
        // 历史损坏数据可能形成与根断开的环，快照不得静默遗漏这些节点。
        if (visited.size != nodes.size) throw AppError.Storage("BOOKMARK_TREE_CORRUPTED")
        return result
    }

    /**
     * 压紧时按当前 position/id 稳定读取，仅向缺口左侧移动，不会撞上未移动兄弟的唯一键。
     * excludedId 用于已停泊在负 position 的移动节点，它不应重新参与源目录排序。
     */
    private fun compactChildren(db: SQLiteDatabase, parentId: String?, excludedId: String? = null) {
        // 只压紧受影响父目录，不对全树重排，以缩短 SQLite 写锁持有时间。
        // 节点按旧 position 升序仅向左移：写入 index 时，该位置的旧占用者已删除或先行移走。
        // 因此逐行更新不会瞬时冲突 parent+position 唯一索引，无需暂时关闭约束。
        queryChildren(db, parentId).filterNot { it.id == excludedId }.forEachIndexed { index, child ->
            if (child.position == index) return@forEachIndexed
            val affected = db.update(
                TABLE,
                ContentValues().apply { put("position", index) },
                "id = ?",
                arrayOf(child.id),
            )
            if (affected != 1) throw AppError.Storage("BOOKMARK_ORDER_UPDATE_FAILED")
        }
    }

    private fun nextPosition(db: SQLiteDatabase, parentId: String?, excludedId: String? = null): Int {
        // MAX+1 在同一写事务内分配，SQLite 单写者模型阻止并发追加拿到同值。
        // excludedId 防止移动节点的临时负值参与 MAX，目标位置始终基于已稳定兄弟。
        val parent = parentSelection(parentId)
        val exclusion = if (excludedId == null) "" else " AND id <> ?"
        val args = if (excludedId == null) parent.second else parent.second + excludedId
        return db.rawQuery(
            "SELECT COALESCE(MAX(position), -1) + 1 FROM $TABLE WHERE ${parent.first}$exclusion",
            args,
        ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
    }

    private fun queryChildren(db: SQLiteDatabase, parentId: String?): List<BookmarkNode> {
        // 根目录使用 IS NULL，普通目录使用绑定参数，不把 "NULL" 当成真实 ID。
        val parent = parentSelection(parentId)
        return queryNodes(db, parent.first, parent.second, "position ASC, id ASC")
    }

    private fun queryAllNodes(db: SQLiteDatabase): List<BookmarkNode> =
        // 单次全树读取使循环、深度和快照计算共享同一 SQLite 快照。
        queryNodes(db, null, emptyArray(), "parent_id ASC, position ASC, id ASC")

    /**
     * 所有节点查询都经过这一列集与映射函数，schema 变更时不会出现局部下标漂移。
     * orderBy 只由 Repository 内部常量构造，不接收用户输入或 Chrome 文本。
     */
    private fun queryNodes(
        db: SQLiteDatabase,
        selection: String?,
        args: Array<String>,
        orderBy: String,
    ): List<BookmarkNode> = db.query(TABLE, COLUMNS, selection, args, null, null, orderBy).use { cursor ->
        // Cursor 在方法边界内关闭，Domain 对象不持有 Android 资源。
        buildList { while (cursor.moveToNext()) add(cursor.toNode()) }
    }

    private fun findNodeById(db: SQLiteDatabase, id: String): BookmarkNode? =
        // 主键查询的空值语义由调用方决定；写操作使用 requireNode 转换为业务错误。
        queryNodes(db, "id = ?", arrayOf(id), "position ASC").firstOrNull()

    private fun findBookmarkNodeByUrl(db: SQLiteDatabase, url: String): BookmarkNode? =
        // kind 条件与部分唯一索引的 where 条件一致，便于 SQLite 命中索引。
        queryNodes(db, "kind = ? AND url = ?", arrayOf(KIND_BOOKMARK.toString(), url), "id ASC").firstOrNull()

    private fun findFolder(db: SQLiteDatabase, parentId: String?, title: String): BookmarkNode? {
        // 文件夹合并只使用 SQLite 默认 BINARY 精确比较，大小写不同的名称不合并。
        // 查询比较规则必须与 folder_name 条件唯一索引一致，否则预检和插入会对同名产生分歧。
        val parent = parentSelection(parentId)
        return queryNodes(
            db,
            "kind = ? AND ${parent.first} AND title = ?",
            arrayOf(KIND_FOLDER.toString()) + parent.second + title,
            "id ASC",
        ).firstOrNull()
    }

    private fun requireNode(
        db: SQLiteDatabase,
        id: String,
        expectedKind: BookmarkNodeKind? = null,
    ): BookmarkNode {
        // 错误码稳定且不携带用户书签内容，上层可安全做本地化映射。
        val node = findNodeById(db, id) ?: throw AppError.InvalidInput("BOOKMARK_NODE_NOT_FOUND")
        if (expectedKind != null && node.kind != expectedKind) {
            throw AppError.InvalidInput("BOOKMARK_NODE_KIND_MISMATCH")
        }
        return node
    }

    private fun Cursor.toNode(): BookmarkNode = BookmarkNode(
        // 列顺序由唯一 COLUMNS 常量固定，避免 schema 扩展改变 SELECT * 下标。
        id = getString(0),
        kind = if (getInt(1) == KIND_FOLDER) BookmarkNodeKind.FOLDER else BookmarkNodeKind.BOOKMARK,
        parentId = stringOrNull(2),
        title = getString(3),
        url = stringOrNull(4),
        iconPath = stringOrNull(5),
        position = getInt(6),
        createdAtEpochMs = getLong(7),
        updatedAtEpochMs = getLong(8),
    )

    private fun values(node: BookmarkNode) = ContentValues().apply {
        // nullable 列显式 putNull，防止更新时漏写导致旧值残留。
        put("id", node.id)
        put("kind", if (node.kind == BookmarkNodeKind.FOLDER) KIND_FOLDER else KIND_BOOKMARK)
        putNullable("parent_id", node.parentId)
        put("title", node.title)
        putNullable("url", node.url)
        putNullable("icon_path", node.iconPath)
        put("position", node.position)
        put("created_at", node.createdAtEpochMs)
        put("updated_at", node.updatedAtEpochMs)
    }

    private fun parentSelection(parentId: String?): Pair<String, Array<String>> = if (parentId == null) {
        // 虚拟根没有伪 ID，避免与导入数据中的真实字符串冲突。
        "parent_id IS NULL" to emptyArray()
    } else {
        "parent_id = ?" to arrayOf(parentId)
    }

    private fun countDraftNodes(entry: BookmarkEntryDraft): Int = when (entry) {
        // 无效文件夹的跳过计数包含它的全部后代，与实际未写入数一致。
        is BookmarkDraft -> 1
        is FolderDraft -> 1 + entry.children.sumOf(::countDraftNodes)
    }

    private fun validateDraft(draft: BookmarkTreeDraft, baseDepth: Int): BookmarkTreePolicy.DraftStats = try {
        // Domain require 在持久化边界统一转成 AppError，避免 UI 依赖 IllegalArgumentException。
        BookmarkTreePolicy.validateDraft(draft, baseDepth)
    } catch (error: IllegalArgumentException) {
        throw AppError.InvalidInput(error.message ?: "BOOKMARK_IMPORT_INVALID")
    }

    private fun validateMoveDepth(targetFolderDepth: Int, movedFolderHeight: Int) {
        try {
            BookmarkTreePolicy.validateMoveDepth(targetFolderDepth, movedFolderHeight)
        } catch (error: IllegalArgumentException) {
            // Domain 策略不依赖 AppError，数据边界转换后才能与其他 Repository 校验统一呈现。
            throw AppError.InvalidInput(error.message ?: "BOOKMARK_DEPTH_LIMIT")
        }
    }

    private fun requireUrl(url: String): String = BookmarkUrlPolicy.normalize(url)
        // Repository 是 Codec/UI 之后的最终存储边界，不能仅信任上游已做协议校验。
        ?: throw AppError.InvalidInput("BOOKMARK_URL_INVALID")

    private fun requireFolderTitle(title: String): String = title.trim().takeIf(String::isNotEmpty)
        // 空白标题无法稳定寻址或合并，因此不使用自动生成名隐藏输入问题。
        ?: throw AppError.InvalidInput("BOOKMARK_FOLDER_TITLE_REQUIRED")

    private fun normalizedTitle(title: String, fallback: String): String = title.trim().ifBlank { fallback }
    // 收藏标题允许输入空白，回退 URL 可保证列表仍有可见文案。

    private fun Cursor.stringOrNull(index: Int): String? = if (isNull(index)) null else getString(index)
    // Cursor 的 NULL 必须保留，空字符串在 URL/title 契约中具有不同语义。

    private fun ContentValues.putNullable(key: String, value: String?) {
        // ContentValues.put(String, String?) 的重载选择容易含混，集中封装可确保真正写入 SQL NULL。
        if (value == null) putNull(key) else put(key, value)
    }

    /** 事务返回值只在成功标记后暴露，任一异常都由 finally 发起整批回滚。 */
    private inline fun <T> writeTransaction(block: (SQLiteDatabase) -> T): T {
        val db = databaseHelper.writableDatabase
        // WAL 下 non-exclusive 事务允许读者继续使用旧快照，但 SQLite 仍会串行化所有写者。
        db.beginTransactionNonExclusive()
        return try {
            val result = block(db)
            // 只在块完整返回后标记成功；约束、深度或磁盘异常都保持事务未标记状态。
            db.setTransactionSuccessful()
            result
        } finally {
            // endTransaction 在未标记成功时回滚全部写入，包括排序临时值和已插入的部分导入树。
            db.endTransaction()
        }
    }

    /**
     * 不把 SQLiteException 的 SQL/约束细节直接暴露给 UI，避免未本地化信息和内部结构泄漏。
     * AppError 已是预期边界错误，必须原样传递以保留可识别错误码。
     */
    private inline fun <T> wrapStorage(block: () -> T): T = try {
        // 业务错误保留可识别错误码，未预期 SQLite/映射异常统一隐藏实现细节。
        block()
    } catch (error: AppError) {
        throw error
    } catch (error: Exception) {
        throw AppError.Storage("收藏数据操作失败", error)
    }

    private data class ImportAccumulator(
        var importedFolders: Int = 0,
        var importedBookmarks: Int = 0,
        var reusedFolders: Int = 0,
        var skippedDuplicateUrls: Int = 0,
        var skippedInvalidEntries: Int = 0,
    ) {
        // 只在事务成功路径生成不可变 DTO，失败批次不会泄漏中间计数。
        fun toResult() = ImportResult(
            importedFolders,
            importedBookmarks,
            reusedFolders,
            skippedDuplicateUrls,
            skippedInvalidEntries,
        )
    }

    companion object {
        // kind 数字仅存在于数据层，Domain 一律使用可穷举枚举。
        private const val TABLE = "bookmark_nodes"
        private const val KIND_FOLDER = 0
        private const val KIND_BOOKMARK = 1
        private const val TEMP_POSITION = Int.MIN_VALUE
        // 临时负值只在未提交写事务中出现，读者和崩溃恢复后都不可见。
        private val COLUMNS = arrayOf(
            "id", "kind", "parent_id", "title", "url", "icon_path", "position", "created_at", "updated_at",
        )
    }
}
