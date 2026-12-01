package com.leapsea.aibrowser.domain.taskstatus

const val AUTOMATION_TASK_STATUS_SCHEMA_VERSION = 1
const val MAX_PRESENTED_AUTOMATION_TASKS = 16

enum class AutomationTaskKind {
    AUTO_BROWSE,
    // 独立 kind 避免签到被自动浏览的生命周期、进度和展示分支误处理。
    // kind 只标识任务类别；group/Profile 身份仍使用脱敏快照槽位，不扩展 URL 数据。
    SITE_CHECK_IN,
    STRUCTURED_RULE,
}

enum class AutomationTaskPhase {
    STARTING,
    LOADING,
    EXTRACTING,
    CHECKING,
    RUNNING,
    CHECKING_IN,
    WAITING,
    WAITING_FOR_BROWSER,
}

data class AutomationTaskProgress(
    val completedUnits: Int,
    val totalUnits: Int?,
    val skippedUnits: Int,
) {
    init {
        require(completedUnits >= 0) { "completedUnits 不能为负数" }
        require(totalUnits == null || totalUnits >= 0) { "totalUnits 不能为负数" }
        require(skippedUnits >= 0) { "skippedUnits 不能为负数" }
    }
}

/**
 * 与展示尺寸无关的单任务快照。PiP、通知和未来 App Widget 只能读取这些脱敏字段，
 * 不应通过该契约暴露 URL、Cookie、帖子正文或表单内容。
 */
data class AutomationTaskSnapshot(
    val taskId: String,
    val tabId: String,
    val kind: AutomationTaskKind,
    val phase: AutomationTaskPhase,
    val sourceId: String,
    val displayLabel: String,
    val statusMessage: String? = null,
    val progress: AutomationTaskProgress,
    val updatedAtEpochMs: Long,
    /** AUTO_BROWSE 的进程内单调会话起点；其他任务固定为 null，不能跨进程恢复。 */
    val startedAtMonotonicNanos: Long? = null,
    /** 当前帖子阅读截止点；仅 AUTO_BROWSE + RUNNING 有值，用于 PiP 本地倒计时。 */
    val currentStepDeadlineAtMonotonicNanos: Long? = null,
) {
    init {
        require(taskId.isNotBlank() && taskId.length <= 160) { "taskId 无效" }
        require(tabId.isNotBlank() && tabId.length <= 160) { "tabId 无效" }
        require(sourceId.isNotBlank() && sourceId.length <= 160) { "sourceId 无效" }
        require(displayLabel.isNotBlank() && displayLabel.length <= 80) { "displayLabel 无效" }
        require(displayLabel.none(Char::isISOControl)) { "displayLabel 不能包含控制字符" }
        require(updatedAtEpochMs >= 0) { "updatedAtEpochMs 不能为负数" }
    }
}

/**
 * 统一的任务展示 API。调用方按自身容量裁剪：2×1 Widget 使用 [primaryTask]，
 * 更大的 Widget 可使用 [tasksForCapacity]，而不需要依赖 PiP 的布局或 Android View。
 */
data class AutomationTaskOverview(
    val schemaVersion: Int = AUTOMATION_TASK_STATUS_SCHEMA_VERSION,
    val tasks: List<AutomationTaskSnapshot> = emptyList(),
    val updatedAtEpochMs: Long = 0L,
) {
    init {
        require(schemaVersion == AUTOMATION_TASK_STATUS_SCHEMA_VERSION) { "不支持的任务状态版本" }
        require(tasks.size <= MAX_PRESENTED_AUTOMATION_TASKS) { "任务状态数量超限" }
        require(tasks.map(AutomationTaskSnapshot::taskId).distinct().size == tasks.size) {
            "任务状态 ID 重复"
        }
        require(updatedAtEpochMs >= 0) { "updatedAtEpochMs 不能为负数" }
    }

    val activeTaskCount: Int
        get() = tasks.size

    fun primaryTask(): AutomationTaskSnapshot? = tasks.firstOrNull()

    fun tasksForCapacity(maxItems: Int): List<AutomationTaskSnapshot> {
        require(maxItems >= 0) { "maxItems 不能为负数" }
        return tasks.take(maxItems)
    }
}

fun interface AutomationTaskStatusReader {
    fun readOverview(): AutomationTaskOverview
}

interface AutomationTaskStatusRepository : AutomationTaskStatusReader {
    fun saveOverview(overview: AutomationTaskOverview)
}
