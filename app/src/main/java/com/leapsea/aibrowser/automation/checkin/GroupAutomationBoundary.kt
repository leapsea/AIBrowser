package com.leapsea.aibrowser.automation.checkin

import java.util.LinkedHashMap
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 按 group 协调“不可中断段”与一次性外部动作。该类不依赖站点、签到或 WebView，
 * 因此自动浏览只需交出安全边界，不会被任何特定外部任务反向耦合。
 * 同 group 动作串行化，不同 group 因不共享 Profile 可独立执行。
 * 释放边界时把原续作交给动作 completion，从结构上保证先动作后继续。
 */
class GroupAutomationBoundary {
    enum class Submission {
        STARTED,
        QUEUED,
        DUPLICATE,
    }

    private data class PendingAction(
        val actionId: String,
        val groupId: String,
        val action: (() -> Unit) -> Unit,
    )

    private data class PendingExclusiveEntry(
        // exclusive entry 只保存进入许可，不预先执行导航等副作用。
        val groupId: String,
        val ownerId: String,
        val onEntered: () -> Unit,
    )

    private data class ActionHandoff(
        val exclusiveEntry: PendingExclusiveEntry? = null,
        val nextAction: PendingAction? = null,
    )

    private val busyOwners = mutableMapOf<String, String>()
    // pendingActions 保持提交顺序，actionId 则同时承担一次请求的去重身份。
    private val pendingActions = LinkedHashMap<String, PendingAction>()
    private val pendingExclusiveEntries = mutableMapOf<String, PendingExclusiveEntry>()
    // runningGroupActionIds 是 action-first 互斥依据，不能只依赖自动浏览的 busyOwners。
    private val runningActionIds = mutableSetOf<String>()
    private val runningGroupActionIds = mutableMapOf<String, String>()

    /**
     * 请求进入不可中断段。若同 group 外部动作已先开始，则延迟 [onEntered]；
     * 调用方只能在该回调中导航或开始帖子，不得把 false 当作授权。
     */
    fun enterExclusiveSection(groupId: String, ownerId: String, onEntered: () -> Unit): Boolean {
        val enteredNow = synchronized(this) {
            require(groupId !in busyOwners) { "GROUP_ALREADY_BUSY" }
            require(groupId !in pendingExclusiveEntries) { "GROUP_ENTRY_ALREADY_PENDING" }
            if (groupId in runningGroupActionIds) {
                // action-first 顺序的核心：帖子入口排队，不能与同 Profile WebView 并发。
                pendingExclusiveEntries[groupId] = PendingExclusiveEntry(groupId, ownerId, onEntered)
                false
            } else {
                // 先登记所有权再回调，回调内同步提交的动作才能观察到 group 已忙。
                busyOwners[groupId] = ownerId
                true
            }
        }
        if (enteredNow) onEntered()
        return enteredNow
    }

    fun submitOnce(
        actionId: String,
        groupId: String,
        action: (() -> Unit) -> Unit,
    ): Submission {
        val startNow = synchronized(this) {
            // actionId 在排队和执行两个集合中都要去重，保证一次性调用不被重入。
            if (actionId in pendingActions || actionId in runningActionIds) return Submission.DUPLICATE
            if (groupId in busyOwners || groupId in runningGroupActionIds) {
                // 同 group 必须排队；不同 group 没有共享 Profile，可直接并行。
                pendingActions[actionId] = PendingAction(actionId, groupId, action)
                false
            } else {
                // running 状态必须在调用外部 action 前登记，防止同步重入绕过去重门禁。
                runningActionIds += actionId
                runningGroupActionIds[groupId] = actionId
                true
            }
        }
        if (startNow) startAction(PendingAction(actionId, groupId, action)) {}
        return if (startNow) Submission.STARTED else Submission.QUEUED
    }

    /**
     * 安全边界将原续作为外部动作的 completion。AtomicBoolean 保证即使异步宿主
     * 重复回调，自动浏览也只会继续一次。
     */
    fun leaveAtSafeBoundary(groupId: String, ownerId: String, continuation: () -> Unit) {
        val pending = synchronized(this) {
            val busyOwner = busyOwners[groupId]
            // 迟到的非所有者回调不得释放别人的临界区或续作。
            if (busyOwner != null && busyOwner != ownerId) return
            if (busyOwner == ownerId) busyOwners.remove(groupId)
            // LinkedHashMap 保证同 group 的一次性动作按提交顺序取得安全边界。
            pendingActions.values.firstOrNull { it.groupId == groupId }?.also {
                pendingActions.remove(it.actionId)
                runningActionIds += it.actionId
                runningGroupActionIds[groupId] = it.actionId
            }
        }
        if (pending == null) continuation() else startAction(pending, continuation)
    }

    /** 所有者停止时释放 group，已排队动作可立即执行，但不会恢复已停止的所有者。 */
    fun abandonExclusiveSection(groupId: String, ownerId: String) {
        val pending = synchronized(this) {
            val waitingEntry = pendingExclusiveEntries[groupId]
            if (waitingEntry?.ownerId == ownerId) {
                // 停止发生在 action-first 等待期间：只取消帖子入口，不中断独立动作。
                pendingExclusiveEntries.remove(groupId)
                return
            }
            if (busyOwners[groupId] != ownerId) return
            // 非所有者 stop 是迟到事件，不能释放新会话已经取得的同 group 所有权。
            // 停止自动浏览只放弃它自身续作，不应连带取消独立签到。
            busyOwners.remove(groupId)
            pendingActions.values.firstOrNull { it.groupId == groupId }?.also {
                pendingActions.remove(it.actionId)
                runningActionIds += it.actionId
                runningGroupActionIds[groupId] = it.actionId
            }
        }
        // action 在锁外启动，避免同步 completion 重入时持有调度器监视器过久。
        pending?.let { startAction(it) {} }
    }

    /** 取消只会移除尚未开始的动作；运行中动作由自身执行器中止并调用 completion。 */
    @Synchronized
    fun cancelPending(actionId: String): Boolean = pendingActions.remove(actionId) != null

    // 该查询只表示帖子不可中断段；运行中的外部动作由内部 action map 单独表示。
    @Synchronized
    fun isGroupBusy(groupId: String): Boolean = groupId in busyOwners

    private fun startAction(pending: PendingAction, continuation: () -> Unit) {
        val completed = AtomicBoolean(false)
        val complete = {
            if (completed.compareAndSet(false, true)) {
                val handoff = synchronized(this) {
                    // 继续之前排空同 group 动作，避免后来请求与自动浏览下一帖竞争。
                    runningActionIds.remove(pending.actionId)
                    if (runningGroupActionIds[pending.groupId] == pending.actionId) {
                        runningGroupActionIds.remove(pending.groupId)
                    }
                    val exclusiveEntry = pendingExclusiveEntries.remove(pending.groupId)
                    if (exclusiveEntry != null) {
                        // 先原子地转交 busy 所有权，再回调，其他同 group 动作只能排队。
                        busyOwners[pending.groupId] = exclusiveEntry.ownerId
                        ActionHandoff(exclusiveEntry = exclusiveEntry)
                    } else {
                        // 没有帖子等待时才串行启动下一动作，避免同 Profile 的两个临时 WebView 重叠。
                        val nextAction = pendingActions.values.firstOrNull { it.groupId == pending.groupId }
                        nextAction?.also {
                            pendingActions.remove(it.actionId)
                            runningActionIds += it.actionId
                            runningGroupActionIds[it.groupId] = it.actionId
                        }
                        ActionHandoff(nextAction = nextAction)
                    }
                }
                when {
                    handoff.exclusiveEntry != null -> {
                        // direct action 的 continuation 为空；safe-boundary 场景仍先归还原续作所有权。
                        continuation()
                        handoff.exclusiveEntry.onEntered()
                    }
                    handoff.nextAction != null -> startAction(handoff.nextAction, continuation)
                    else -> continuation()
                }
            }
        }
        runCatching { pending.action(complete) }.onFailure { complete() }
    }
}
