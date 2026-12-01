package com.leapsea.aibrowser.domain.tabs

/** 将原列表中的可视边界换算为移除源 Tab 后的实际插入索引。 */
object TabDropPositionPolicy {
    fun insertionIndex(
        sourceGroupId: String,
        targetGroupId: String,
        sourceIndex: Int,
        targetBoundaryIndex: Int,
    ): Int {
        require(sourceIndex >= 0) { "INVALID_SOURCE_INDEX" }
        require(targetBoundaryIndex >= 0) { "INVALID_TARGET_BOUNDARY_INDEX" }
        // 同组向下移动时，源项移除会让其后的每个可视边界前移一位。
        return if (sourceGroupId == targetGroupId && targetBoundaryIndex > sourceIndex) {
            targetBoundaryIndex - 1
        } else {
            targetBoundaryIndex
        }
    }
}
