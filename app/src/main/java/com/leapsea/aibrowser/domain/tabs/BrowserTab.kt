package com.leapsea.aibrowser.domain.tabs

data class BrowserTabRecord(
    val id: String,
    val groupId: String,
    val url: String,
    val title: String,
    val position: Int,
    val active: Boolean,
    val desktopMode: Boolean,
    val updatedAtEpochMs: Long,
)

/** 导航刚开始时只确认目标 URL，其他会话元数据须等待后续完整页面信息再更新。 */
fun BrowserTabRecord.withStartedNavigationUrl(url: String, updatedAtEpochMs: Long): BrowserTabRecord = copy(
    url = url,
    updatedAtEpochMs = updatedAtEpochMs,
)

/**
 * 页面级元数据（网址与标题）的增量更新；title 为 null 表示保留原标题（导航刚开始时尚无标题）。
 * 与整行保存不同，它只改这两列，并以 [updatedAtEpochMs] 防止较旧的异步写入覆盖较新的整行保存。
 */
data class BrowserTabPageMetadata(
    val tabId: String,
    val url: String,
    val title: String?,
    val updatedAtEpochMs: Long,
)

data class BrowserTabGroupRecord(
    val id: String,
    val name: String,
    val position: Int,
    val updatedAtEpochMs: Long,
)

interface BrowserTabRepository {
    fun listGroups(): List<BrowserTabGroupRecord>
    fun listTabs(): List<BrowserTabRecord>
    fun saveGroup(group: BrowserTabGroupRecord)
    fun saveTab(tab: BrowserTabRecord)
    /** 只更新网址与标题；记录不存在或已有更新时间更晚的写入时返回 false，不补建行。 */
    fun updatePageMetadata(metadata: BrowserTabPageMetadata): Boolean
    /** 受影响各组必须完整提交，任一记录或父组失效时整批回滚。 */
    fun applyTabOrder(tabs: List<BrowserTabRecord>)
    fun setActiveTab(tabId: String)
    /** 关闭、同组补位和下一当前项一次提交，之后才允许释放 WebView/Profile。 */
    fun closeTabRecord(tabId: String, nextActiveTabId: String?)
    fun deleteTab(tabId: String)
    fun deleteGroup(groupId: String)
}

interface TabMoveWarningSettingsRepository {
    fun shouldShowWarning(): Boolean
    fun suppressFutureWarnings()
    fun restoreWarnings()
}

/** 应用级实时页面上限；自动化固定页面和当前页面均消费该配额。 */
data class TabWebViewPoolSettings(
    val maxLiveWebViews: Int = TabWebViewPoolPolicy.DEFAULT_SIZE,
)

/**
 * 配额是应用级资源策略，不随 Tab 或隔离 Profile 复制。
 * 存储层只接受预设范围，避免非法值进入运行时。
 */
interface TabWebViewPoolSettingsRepository {
    fun load(): TabWebViewPoolSettings
    fun save(settings: TabWebViewPoolSettings)
}

/** 离散范围避免用户将太多后台 WebView 重新引入渲染链路。 */
object TabWebViewPoolPolicy {
    const val MIN_SIZE = 3
    const val BALANCED_SIZE = 4
    const val MAX_SIZE = 5
    const val DEFAULT_SIZE = MIN_SIZE

    /** UI 与运行时共用同一边界，不允许隐藏选项绕过限制。 */
    fun requireSelectable(size: Int): Int {
        require(size in MIN_SIZE..MAX_SIZE) { "实时页面数量必须在 3 到 5 之间" }
        return size
    }

    /** 旧版或损坏偏好不得阻断启动，读取时收敛到最近有效值。 */
    fun normalizeStored(size: Int): Int = size.coerceIn(MIN_SIZE, MAX_SIZE)

    /** 只在超额时选择最久未使用的普通后台页，固定页不受配额收缩影响。 */
    fun evictionCandidate(entries: Collection<TabWebViewPoolEntry>, limit: Int): String? {
        requireSelectable(limit)
        if (entries.size <= limit) return null
        return entries
            .asSequence()
            .filterNot { it.active || it.automationPinned }
            .minWithOrNull(compareBy(TabWebViewPoolEntry::lastAccessOrder, TabWebViewPoolEntry::tabId))
            ?.tabId
    }
}

data class TabWebViewPoolEntry(
    val tabId: String,
    val lastAccessOrder: Long,
    val active: Boolean,
    val automationPinned: Boolean,
)

object TabGroupMovePolicy {
    fun requiresWarning(sourceGroupId: String, targetGroupId: String, warningEnabled: Boolean): Boolean =
        sourceGroupId != targetGroupId && warningEnabled

    fun shouldDeleteSourceGroup(sourceGroupId: String, remainingTabGroupIds: Collection<String>): Boolean =
        sourceGroupId !in remainingTabGroupIds
}
