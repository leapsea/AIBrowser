package com.leapsea.aibrowser.domain.tabs

/**
 * 先计算受影响两组的完整最终顺序，再交给仓储一次提交。
 * 规划只复制元数据，不接触 WebView/Cookie；调用方在提交成功后才能释放源会话。
 */
object TabOrderPlanner {
    fun move(records: List<BrowserTabRecord>, tabId: String, targetGroupId: String, targetIndex: Int): List<BrowserTabRecord> {
        // 重复 ID 会令目标位置和仓储更新歧义，必须在规划入口拒绝。
        require(records.map { it.id }.distinct().size == records.size) { "DUPLICATE_TAB" }
        val source = requireNotNull(records.find { it.id == tabId }) { "UNKNOWN_TAB" }
        val target = records.filter { it.groupId == targetGroupId && it.id != tabId }
            .sortedBy { it.position }.toMutableList()
        target.add(targetIndex.coerceIn(0, target.size), source.copy(groupId = targetGroupId))
        // 同组只需一份结果；跨组同时填补源位置，不能留下重复或跳号。
        val remaining = if (source.groupId == targetGroupId) emptyList() else {
            records.filter { it.groupId == source.groupId && it.id != tabId }
                .sortedBy { it.position }.mapIndexed { index, tab -> tab.copy(position = index) }
        }
        return remaining + target.mapIndexed { index, tab -> tab.copy(position = index) }
    }
}
