package com.leapsea.aibrowser.domain.ordering

/**
 * 平台拖放以“进入某项”为插入信号；稳定 ID 让 View 重建后仍能定位同一业务对象。
 * 纯列表策略不依赖 Android View，可同时服务搜索引擎和收藏树的拖动交互。
 */
object StableIdDragOrderPolicy {
    fun moveAtTarget(ids: List<String>, sourceId: String, targetId: String): List<String> {
        val sourceIndex = ids.indexOf(sourceId)
        val targetIndex = ids.indexOf(targetId)
        if (sourceIndex == -1 || targetIndex == -1 || sourceIndex == targetIndex) return ids
        // 删除前的目标下标同时表达向下落在目标后、向上落在目标前的自然拖放语义。
        return ids.toMutableList().apply {
            removeAt(sourceIndex)
            add(targetIndex, sourceId)
        }
    }
}

/** 边缘自动滚动只计算单步位移，滚动容器和时钟状态仍由各页面自行管理。 */
object DragEdgeAutoScrollPolicy {
    fun delta(
        pointerPosition: Int,
        containerStart: Int,
        containerEnd: Int,
        thresholdPx: Int,
        stepPx: Int,
        nowMs: Long,
        lastScrollMs: Long,
        cooldownMs: Long,
    ): Int {
        if (nowMs - lastScrollMs < cooldownMs || containerEnd <= containerStart) return 0
        return when {
            pointerPosition < containerStart + thresholdPx -> -stepPx
            pointerPosition > containerEnd - thresholdPx -> stepPx
            else -> 0
        }
    }
}
