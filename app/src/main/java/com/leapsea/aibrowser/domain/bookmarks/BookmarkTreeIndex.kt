package com.leapsea.aibrowser.domain.bookmarks

/**
 * 一次快照只建一次索引；目录列表、面包屑和搜索都使用同一版本的树。
 * 父节点查找由全表扫描改为哈希查找，路径缓存按目录共享，不为每个书签复制祖先链。
 */
class BookmarkTreeIndex(nodes: List<BookmarkNode>) {
    val nodes: List<BookmarkNode> = nodes.toList()
    private val byId = this.nodes.associateBy { it.id }
    // 每个目录预排一次混合 position，浏览目录不再全表过滤并排序。
    private val byParent = this.nodes.groupBy { it.parentId }.mapValues { (_, siblings) -> siblings.sortedBy { it.position } }
    // 只缓存文件夹路径，众多同父书签共享同一祖先结果。
    private val paths = this.nodes.filter { it.kind == BookmarkNodeKind.FOLDER }.associate { folder ->
        folder.id to buildPath(folder.id)
    }

    fun node(id: String): BookmarkNode? = byId[id]
    fun children(parentId: String?): List<BookmarkNode> = byParent[parentId].orEmpty()
    fun path(parentId: String?, separator: String): String = paths[parentId].orEmpty().joinToString(separator)

    /** 调用方在后台执行全树过滤；每个目录路径每次搜索最多比较一次。 */
    fun search(query: String, separator: String): List<BookmarkNode> {
        // 先算路径命中的目录集合，过滤书签时只作集合查询。
        val matchedParents = paths.filterValues { it.joinToString(separator).contains(query, ignoreCase = true) }.keys
        return nodes.filter { node ->
            node.title.contains(query, ignoreCase = true) || node.url?.contains(query, ignoreCase = true) == true ||
                node.parentId in matchedParents
        }.sortedWith(compareBy<BookmarkNode> { it.kind != BookmarkNodeKind.FOLDER }.thenBy { it.position })
    }

    private fun buildPath(parentId: String): List<String> {
        val names = mutableListOf<String>()
        val visited = hashSetOf<String>()
        var current: String? = parentId
        // 损坏数据也必须终止；上游写入校验并不是读取侧无界递归的理由。
        while (current != null && names.size <= BookmarkTreePolicy.MAX_DEPTH && visited.add(current)) {
            val node = byId[current] ?: break
            names.add(node.title)
            current = node.parentId
        }
        return names.asReversed().toList()
    }
}
