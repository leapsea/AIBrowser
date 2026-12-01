package com.leapsea.aibrowser.ui.downloads

import androidx.lifecycle.LiveData
import androidx.lifecycle.MutableLiveData
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import androidx.lifecycle.ViewModel
import com.leapsea.aibrowser.domain.download.DownloadSettings
import com.leapsea.aibrowser.domain.download.DownloadSettingsRepository

/** 下载引擎与 UI 共享的活动状态集，避免筛选、行操作和详情文案各自维护。 */
internal val ACTIVE_DOWNLOAD_STATUSES = setOf("QUEUED", "RUNNING", "COPYING")

enum class DownloadFilter {
    ACTIVE,
    COMPLETED,
    FAILED;

    fun matches(row: DownloadTaskRow): Boolean = when (this) {
        ACTIVE -> row.status in ACTIVE_DOWNLOAD_STATUSES
        COMPLETED -> row.status == "COMPLETED"
        FAILED -> row.status == "FAILED" || row.status == "CANCELLED"
    }
}

data class DownloadManagementState(
    val allRows: List<DownloadTaskRow> = emptyList(),
    val visibleRows: List<DownloadTaskRow> = emptyList(),
    val filter: DownloadFilter = DownloadFilter.ACTIVE,
    val settings: DownloadSettings = DownloadSettings(),
    val settingsReady: Boolean = false,
)

/**
 * 一次性的“任务刚结束”事件；屏幕重建后 LiveData 重放同一实例，已处理标记阻止重复提示。
 */
class DownloadFinishedEvent(val rows: List<DownloadTaskRow>) {
    private var handled = false

    /** 只有首次读取返回内容，后续观察者拿到空列表。 */
    fun consume(): List<DownloadTaskRow> = if (handled) emptyList() else rows.also { handled = true }
}

/**
 * 下载管理页的列表投影、筛选和全局引擎设置状态。
 * Provider 命令仍是 Android 交互边界，ViewModel 不持有 Activity 或 SAF URI 授权流程。
 */
class DownloadManagementViewModel(
    private val settingsRepository: DownloadSettingsRepository,
) : ViewModel() {
    private val mutableState = MutableLiveData(DownloadManagementState())
    // 读取与保存共用顺序，旧读取不能覆盖随后已提交的新设置。
    private val settingsMutex = Mutex()
    val state: LiveData<DownloadManagementState> = mutableState
    private val mutableFinished = MutableLiveData<DownloadFinishedEvent>()
    // 结束事件与列表状态分开发布，进度刷新不会重复触发提示。
    val finished: LiveData<DownloadFinishedEvent> = mutableFinished
    // 上一份 Provider 快照只用于识别状态跃迁；首个快照之前为 null。
    private var previousRows: List<DownloadTaskRow>? = null

    // 默认值只是启动占位；读取失败时不伪造一个已保存的设置快照。
    val currentState: DownloadManagementState
        get() = mutableState.value ?: DownloadManagementState()

    fun submitRows(rows: List<DownloadTaskRow>) {
        val finishedRows = DownloadTransitionPolicy.finishedSince(previousRows, rows)
        previousRows = rows
        publish(rows, currentState.filter, currentState.settings)
        if (finishedRows.isNotEmpty()) mutableFinished.value = DownloadFinishedEvent(finishedRows)
    }

    fun selectFilter(filter: DownloadFilter) = publish(currentState.allRows, filter, currentState.settings)

    /** 操作归 ViewModel 所有，旋转屏幕后提交仍能完成；UI 只等待结果，不被任务捕获。 */
    fun reloadSettings() = viewModelScope.async {
        // Mutex 只序列化本页面设置操作；真正存储仍由 Provider 所有。
        settingsMutex.withLock {
            val result = withContext(Dispatchers.IO) { runCatching { settingsRepository.load() } }
            // 占位默认值不代表已读取，只有成功响应才允许 UI 创建下载。
            result.onSuccess {
                mutableState.value = currentState.copy(settingsReady = true)
                publish(currentState.allRows, currentState.filter, it)
            }
            // 调用方可显示错误或重试，失败不经由空列表隐式传达。
            result
        }
    }

    /** 设置串行落盘，成功后才发布新值；失败时保留当前列表和上次已确认的设置。 */
    // Deferred 属于 ViewModel，Activity 等待被取消不会撤销已经发出的持久化提交。
    fun saveSettings(settings: DownloadSettings) = viewModelScope.async {
        settingsMutex.withLock {
            // 阻塞 Binder/commit 移到 I/O；异常作为结果返回，不清空已有任务。
            val result = withContext(Dispatchers.IO) { runCatching { settingsRepository.save(settings) } }
            result.onSuccess {
                mutableState.value = currentState.copy(settingsReady = true)
                publish(currentState.allRows, currentState.filter, settings)
            }
            result
        }
    }

    private fun publish(rows: List<DownloadTaskRow>, filter: DownloadFilter, settings: DownloadSettings) {
        // 活动任务使用不受进度刷新影响的稳定键，其他分类才按最近变更排序。
        val visible = rows.filter(filter::matches).let { filtered ->
            if (filter == DownloadFilter.ACTIVE) {
                DownloadTaskOrderingPolicy.sortActive(filtered, settings.activeSortOrder)
            } else {
                filtered.sortedByDescending(DownloadTaskRow::updatedAt)
            }
        }
        // 列表刷新只改变投影字段，保留设置是否就绪，避免进度通知重新锁住创建入口。
        mutableState.value = currentState.copy(allRows = rows, visibleRows = visible, filter = filter, settings = settings)
    }
}
