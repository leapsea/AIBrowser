package com.leapsea.aibrowser.data.taskstatus

import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskOverview
import com.leapsea.aibrowser.domain.taskstatus.AutomationTaskStatusRepository
import java.util.concurrent.atomic.AtomicReference

/**
 * 仅保存当前应用进程的自动化展示状态。
 *
 * 自动化任务不能在进程被系统回收后恢复；新的进程必须从空快照开始，避免通知、PiP
 * 或桌面组件把已经终止的任务误展示为仍在执行。
 */
open class InMemoryAutomationTaskStatusRepository : AutomationTaskStatusRepository {
    private val overview = AtomicReference(AutomationTaskOverview())

    override fun readOverview(): AutomationTaskOverview = overview.get()

    override fun saveOverview(overview: AutomationTaskOverview) {
        // AtomicReference 保证 UI、Service 与 Widget 同进程并发读取时只会观察到完整快照。
        this.overview.set(overview)
    }
}
