package com.leapsea.aibrowser.domain.bookmarks

import com.leapsea.aibrowser.core.AppError
import java.net.URI

data class Bookmark(
    val id: String,
    val url: String,
    val title: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val iconPath: String? = null,
    val parentId: String? = null,
    val position: Int = 0,
)

/** 类型值与 SQLite kind=0/1 的映射由 Repository 集中管理，不向 Codec 泄漏数字。 */
enum class BookmarkNodeKind { FOLDER, BOOKMARK }

/**
 * 树节点是持久化层与界面之间的稳定契约。根目录不落库，parentId=null 表示根层。
 * position 在同一父目录内统一排序文件夹和收藏，以保留 Chrome 的混排顺序。
 */
data class BookmarkNode(
    val id: String,
    val kind: BookmarkNodeKind,
    val parentId: String?,
    val title: String,
    val url: String?,
    val iconPath: String?,
    val position: Int,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
) {
    fun asBookmark(): Bookmark? = if (kind == BookmarkNodeKind.BOOKMARK && url != null) {
        Bookmark(id, url, title, createdAtEpochMs, updatedAtEpochMs, iconPath, parentId, position)
    } else {
        null
    }
}

/** Chrome HTML 解析器的纯 Kotlin 交接结构，不携带 Android/SAF 类型。 */
data class BookmarkTreeDraft(val children: List<BookmarkEntryDraft> = emptyList())

/** 密封节点使 Codec 和合并层处理新类型时必须显式更新穷举分支。 */
sealed interface BookmarkEntryDraft

data class FolderDraft(
    val title: String,
    val children: List<BookmarkEntryDraft> = emptyList(),
    val createdAtEpochMs: Long? = null,
    val updatedAtEpochMs: Long? = null,
) : BookmarkEntryDraft

data class BookmarkDraft(
    val url: String,
    val title: String,
    val createdAtEpochMs: Long? = null,
    val updatedAtEpochMs: Long? = null,
    val iconPath: String? = null,
) : BookmarkEntryDraft

/** 快照按深度优先顺序展开，parentId 仍保留精确层级，便于无损导出。 */
data class BookmarkTreeSnapshot(val nodes: List<BookmarkNode>)

/** 递归删除的结果用分类计数向确认交互披露实际影响范围。 */
data class BookmarkDeleteResult(
    val deletedFolders: Int,
    val deletedBookmarks: Int,
)

data class ImportResult(
    // imported* 仅计算新写入节点，复用目录和跳过条目分开报告。
    val importedFolders: Int,
    val importedBookmarks: Int,
    val reusedFolders: Int,
    val skippedDuplicateUrls: Int,
    val skippedInvalidEntries: Int,
)

interface BookmarkRepository {
    /** 为首页保留的兼容视图：返回整棵树中按深度优先排列的所有收藏。 */
    fun listBookmarks(): List<Bookmark>
    fun findByUrl(url: String): Bookmark?
    fun save(url: String, title: String, iconPath: String? = null): Bookmark
    /** 管理页手动创建时显式指定目录；与兼容 save 的根目录更新语义分离。 */
    fun createBookmark(parentId: String?, url: String, title: String, iconPath: String? = null): Bookmark
    fun update(id: String, url: String, title: String, iconPath: String? = null): Bookmark
    fun deleteByUrl(url: String)

    // 树 API 始终以节点 ID 作为更新和删除身份，标题与 URL 都是可编辑属性。
    fun listChildren(parentId: String? = null): List<BookmarkNode>
    fun getNode(id: String): BookmarkNode?
    fun createFolder(parentId: String?, title: String): BookmarkNode
    fun updateFolder(id: String, title: String): BookmarkNode
    fun deleteBookmark(id: String)
    fun deleteFolderRecursively(id: String): BookmarkDeleteResult
    fun moveNode(id: String, targetParentId: String?)
    /** 同一父目录内必须提交完整 ID 集，仓储据此原子生成连续 position。 */
    fun reorderChildren(parentId: String?, idsInDisplayOrder: List<String>)
    fun snapshotTree(): BookmarkTreeSnapshot

    /** 合并必须是单一写事务；重复 URL 保留已有节点并统计跳过数。 */
    fun mergeTree(parentId: String?, draft: BookmarkTreeDraft): ImportResult
}

/** 拖动排序只接受当前目录的完整排列，拒绝重复、遗漏或跨目录注入的节点 ID。 */
object BookmarkSiblingOrderPolicy {
    fun orderedIds(current: List<BookmarkNode>, idsInDisplayOrder: List<String>): List<String> {
        val currentIds = current.map(BookmarkNode::id)
        if (currentIds.size != idsInDisplayOrder.size || idsInDisplayOrder.distinct().size != idsInDisplayOrder.size) {
            throw AppError.InvalidInput("BOOKMARK_ORDER_INVALID")
        }
        if (currentIds.toSet() != idsInDisplayOrder.toSet()) {
            throw AppError.InvalidInput("BOOKMARK_ORDER_INCOMPLETE")
        }
        return idsInDisplayOrder
    }
}

object BookmarkTreePolicy {
    // 32 层足以表达实际书签目录，同时限制恶意 HTML 的递归成本。
    const val MAX_DEPTH = 32
    // 节点上限与 Chrome Codec/UI 共享，必须在进入数据库事务前拒绝超限草稿。
    const val MAX_IMPORT_NODES = 50_000

    /** maxDepth 包含目标目录已有的 baseDepth，可直接与全局上限比较。 */
    data class DraftStats(val nodeCount: Int, val maxDepth: Int)

    /**
     * 资源上限在打开 SQLite 写事务前验证，避免超大 HTML 长时间阻塞同库其他写入。
     * baseDepth 是合并目标目录的深度，根目录为 0。
     */
    fun validateDraft(draft: BookmarkTreeDraft, baseDepth: Int): DraftStats {
        require(baseDepth in 0..MAX_DEPTH) { "BOOKMARK_DEPTH_LIMIT" }
        var count = 0
        var deepest = baseDepth

        // 访问器只统计结构；收藏是目录内容，不会在父目录之上再增加一层。
        fun visit(entries: List<BookmarkEntryDraft>, parentDepth: Int) {
            entries.forEach { entry ->
                count += 1
                require(count <= MAX_IMPORT_NODES) { "BOOKMARK_IMPORT_NODE_LIMIT" }
                if (entry is FolderDraft) {
                    val folderDepth = parentDepth + 1
                    require(folderDepth <= MAX_DEPTH) { "BOOKMARK_DEPTH_LIMIT" }
                    deepest = maxOf(deepest, folderDepth)
                    visit(entry.children, folderDepth)
                }
            }
        }

        visit(draft.children, baseDepth)
        return DraftStats(count, deepest)
    }

    /**
     * movedFolderHeight 只计算被移动子树中的文件夹层数；单个收藏的高度为 0。
     * 返回移动后最深目录层级，便于 Repository 使用同一契约。
     */
    fun validateMoveDepth(targetFolderDepth: Int, movedFolderHeight: Int): Int {
        require(targetFolderDepth in 0..MAX_DEPTH) { "BOOKMARK_DEPTH_LIMIT" }
        require(movedFolderHeight in 0..MAX_DEPTH) { "BOOKMARK_DEPTH_LIMIT" }
        val deepestFolder = targetFolderDepth + movedFolderHeight
        require(deepestFolder <= MAX_DEPTH) { "BOOKMARK_DEPTH_LIMIT" }
        return deepestFolder
    }
}

/**
 * 收藏 URL 的最终存储防线，即使 UI 或 Chrome Codec 被绕过也不放行非网页地址。
 * 策略不补默认协议、不改写大小写或转义，避免存储层静默改变用户导入内容。
 */
object BookmarkUrlPolicy {
    /** 返回仅移除首尾空白的 URL；任一安全或结构约束失败时返回 null。 */
    fun normalize(raw: String): String? {
        // 保留 trim 后的字符串很重要：全局 URL 唯一索引必须与用户实际保存的文本使用同一身份。
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        // 显式拒绝原始 ASCII 控制字符，不依赖 URI 实现的容错差异。
        // 先 trim 允许表单常见的首尾空白，剩余任何控制字符都视为地址内容。
        if (trimmed.any { it.code in 0x00..0x1F || it.code == 0x7F }) return null

        val uri = runCatching { URI(trimmed) }.getOrNull() ?: return null
        // 只允许带主机的绝对 HTTP(S) URL；相对路径和 file/javascript 不应进入可导航收藏。
        if (!uri.isAbsolute || uri.scheme?.lowercase() !in setOf("http", "https")) return null
        // URI 可以是绝对但没有网络主机；此类地址不符合浏览器收藏的可导航语义。
        if (uri.host.isNullOrBlank()) return null
        // userInfo 可隐藏凭据或用“可信文本@evil.host”混淆主机，存储边界一律拒绝。
        // 使用 rawUserInfo 可在解码前识别转义凭据，避免百分号编码绕过检查。
        if (uri.rawUserInfo != null) return null
        // 返回 URI 重建字符串会改变转义或大小写，因此验证通过后仍返回 trimmed。
        return trimmed
    }
}

object BookmarkIconPolicy {
    fun isSameSite(firstUrl: String, secondUrl: String): Boolean {
        val firstHost = host(firstUrl) ?: return false
        return firstHost.equals(host(secondUrl), ignoreCase = true)
    }

    fun existingPathFor(targetUrl: String, existing: Bookmark?): String? =
        existing?.iconPath?.takeIf { isSameSite(targetUrl, existing.url) }

    private fun host(url: String): String? = runCatching { URI(url).host }
        .getOrNull()
        ?.takeIf { it.isNotBlank() }
}

interface BookmarkIconStore {
    fun save(pageUrl: String, png: ByteArray): String
    fun read(relativePath: String): ByteArray?
}

/** 导入流程只依赖“网页 URL -> 规范化 PNG”契约，不感知具体 HTTP 实现。 */
fun interface BookmarkFaviconClient {
    /** 失败返回 null；图标是装饰数据，不得使导入收藏整体失败。 */
    fun fetch(pageUrl: String): ByteArray?
}
