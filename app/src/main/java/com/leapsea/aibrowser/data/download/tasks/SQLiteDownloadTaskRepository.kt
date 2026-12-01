package com.leapsea.aibrowser.data.download.tasks

import android.content.ContentValues
import android.database.Cursor
import com.leapsea.aibrowser.domain.download.tasks.CreateDownloadTask
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskPayload
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskSummary
import com.leapsea.aibrowser.domain.download.tasks.DownloadDestinationMode
import com.leapsea.aibrowser.domain.download.tasks.DownloadDestinationPayload
import com.leapsea.aibrowser.domain.download.tasks.DownloadRequestHeaderPolicy
import com.leapsea.aibrowser.domain.download.tasks.DownloadFailureCode
import java.util.UUID

internal data class TaskMutation(val taskId: String, val generation: Long, val workId: String?)

// TaskMutation 只在 Provider 默认进程使用，workId 不进入公开 Cursor 或 Bundle。

/** 仓储内部的完整任务规格，与 v1 基线的普通字段一一对应。 */
internal data class StoredDownloadSpec(
    val url: String,
    val parallelConnections: Int,
    val wifiOnly: Boolean,
    val overwriteExisting: Boolean,
    val requestHeaders: Map<String, String> = emptyMap(),
)

internal data class ResolvedOutput(
    /** 目录任务在最终子文档创建前可以为空；任何情况下都不能用 tree grant 代替文件 URI。 */
    val destinationUri: String?,
    val grantUri: String,
    val mimeType: String?,
    val destinationMode: DownloadDestinationMode,
)

internal class DestinationAlreadyTrackedException : IllegalStateException("目标文件已被其他下载任务使用")
internal class ExistingDownloadTaskException(val status: DownloadTaskStatus) : IllegalStateException("相同链接已有下载任务")
// 队列容量用独立类型表达，Provider 不再依赖异常文案判断错误码。
internal class DownloadQueueFullException : IllegalStateException("下载队列已满")

/**
 * 所有 Worker 写入都带 generation + runToken 的 SQL 条件更新。取消、重试或删除后，即使
 * 旧 Worker 晚到，也无法覆盖当前状态。仓储只在 Worker/Provider 所在默认进程实例化。
 */
internal class SQLiteDownloadTaskRepository(
    private val database: DownloadTaskDatabase,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /**
     * 只在默认进程首次发布仓储之前调用；此时没有本进程 Worker 持有有效租约。
     * RUNNING 仅写私有临时文件，可以重新排队；COPYING 可能截断外部文档，必须提示失败。
     * 保留 generation/workId 让系统重调度继续认领，清空 token 拒绝上次运行的任何晚到写入。
     */
    @Synchronized
    fun recoverInterruptedRuns() {
        database.writableDatabase.inTransaction { db ->
            // 临时内容不作为跨运行的可信进度，新租约从零重新取得响应。
            db.update(TABLE, ContentValues().apply {
                put("status", DownloadTaskStatus.QUEUED.name)
                putNull("run_token")
                putNull("failure_code")
                put("bytes_downloaded", 0L)
                putNull("total_bytes")
                put("partial_possible", 0)
                put("updated_at", clock())
            }, "status=?", arrayOf(DownloadTaskStatus.RUNNING.name))
            // 同一事务一次完成所有遗留租约处置，其他访问者看不到恢复一半的队列。
            // 外部文件写入不可回滚，冷启动绝不自动重放这一段副作用。
            db.update(TABLE, ContentValues().apply {
                put("status", DownloadTaskStatus.FAILED.name)
                putNull("run_token")
                put("failure_code", DownloadFailureCode.DESTINATION_WRITE)
                put("partial_possible", 1)
                put("updated_at", clock())
            }, "status=?", arrayOf(DownloadTaskStatus.COPYING.name))
        }
    }

    @Synchronized
    /**
     * 创建在单个事务中检查活动队列上限并插入普通任务载荷。
     * Header 校验与重复目标检查先于事务，失败不会产生半初始化任务。
     * 返回值只含随机标识和 generation，不返回 URL、目标或授权头。
     * 任务时间来自注入 clock，instrumentation 可稳定验证排序与状态更新时间。
     */
    fun create(command: CreateDownloadTask, allowExistingTask: Boolean = false): TaskMutation {
        // 相同来源与目录的已有记录在同一仓储临界区内判断，两个并发创建不能都绕过提示。
        matchingTaskStatus(command.canonicalUrl, command.destinationUri)?.let { status ->
            if (status in DownloadTaskStatePolicy.active || !allowExistingTask) throw ExistingDownloadTaskException(status)
        }
        // 持久化 URI 授权没有引用计数；禁止重复目标，避免删除一条记录撤销另一条任务的授权。
        if (command.destinationMode == DownloadDestinationMode.DOCUMENT &&
            hasDestination(command.destinationUri, excludingTaskId = null)
        ) throw DestinationAlreadyTrackedException()
        val now = clock()
        val taskId = UUID.randomUUID().toString()
        val requestHeaders = DownloadRequestHeaderPolicy.normalize(null, command.requestHeaders)
        database.writableDatabase.inTransaction { db ->
            val activeCount = db.rawQuery(
                "SELECT COUNT(*) FROM download_tasks WHERE status IN (?, ?, ?)",
                arrayOf("QUEUED", "RUNNING", "COPYING"),
            ).use { cursor -> cursor.moveToFirst(); cursor.getInt(0) }
            if (activeCount >= MAX_QUEUED_TASKS) throw DownloadQueueFullException()
            val values = ContentValues().apply {
                put("task_id", taskId)
                put("url", command.canonicalUrl)
                put("destination_uri", command.destinationUri)
                putNullable(
                    "output_uri",
                    command.destinationUri.takeIf { command.destinationMode == DownloadDestinationMode.DOCUMENT },
                )
                put("destination_mode", command.destinationMode.name)
                put("request_headers", DownloadRequestHeadersJsonCodec.encode(requestHeaders))
                put("parallel_connections", command.parallelConnections)
                put("wifi_only", if (command.wifiOnly) 1 else 0)
                put("overwrite_existing", if (command.overwriteExisting) 1 else 0)
                put("display_name", command.displayName)
                putNullable("mime_type", command.mimeType)
                put("status", DownloadTaskStatus.QUEUED.name)
                put("created_at", now)
                put("updated_at", now)
                put("generation", INITIAL_GENERATION)
            }
            check(db.insertOrThrow(TABLE, null, values) != -1L)
        }
        return TaskMutation(taskId, INITIAL_GENERATION, null)
    }

    @Synchronized
    /**
     * Work UUID 必须在 enqueue 前绑定，Worker 才有资格 claim。
     * 条件更新限制在同 generation 的 QUEUED，终态或重试代际不会被覆盖。
     */
    fun bindWork(taskId: String, generation: Long, expectedWorkId: String?, newWorkId: String): Boolean {
        val values = ContentValues().apply { put("work_id", newWorkId); put("updated_at", clock()) }
        // expectedWorkId 是调度所有权 CAS；两个 reconcile 最多一个能替换同一旧绑定。
        val selection = if (expectedWorkId == null) {
            "task_id=? AND generation=? AND status=? AND work_id IS NULL"
        } else {
            "task_id=? AND generation=? AND status=? AND work_id=?"
        }
        val args = arrayOf(taskId, generation.toString(), DownloadTaskStatus.QUEUED.name) +
            listOfNotNull(expectedWorkId)
        return update(values, selection, args) == 1
    }

    @Synchronized
    /**
     * claim 只信任 Worker 自身 UUID，不接收外部 generation。
     * 任务字段在变更状态前完整读取，损坏载荷不会留下 RUNNING。
     * runToken 隔离同一 Work 被系统重复执行的实例。
     * 读取与 CAS 位于 synchronized 临界区，本进程其他命令不能插入取消窗口。
     */
    fun claim(taskId: String, workId: String, runToken: String): DownloadTaskPayload? {
        // 先读取完整载荷，再 CAS 到 RUNNING；解码失败时仍保持 QUEUED，可明确转 FAILED。
        val payload = queuedPayload(taskId, workId) ?: return null
        val generation = payload.generation
        val changed = update(
            ContentValues().apply {
                put("status", DownloadTaskStatus.RUNNING.name)
                put("run_token", runToken)
                putNull("failure_code")
                put("partial_possible", 0)
                put("updated_at", clock())
            },
            "task_id=? AND generation=? AND work_id=? AND status=?",
            arrayOf(taskId, generation.toString(), workId, DownloadTaskStatus.QUEUED.name),
        )
        if (changed != 1) return null
        return payload
    }

    @Synchronized
    /**
     * 进度仅允许当前 RUNNING token 写入，字节值永不为负。
     * total 为 null 表示未知长度；已知时数据库 CHECK 保证 total 不小于进度。
     * 节流在引擎完成，仓储仍保持幂等以允许最终强制进度事件。
     */
    fun progress(taskId: String, generation: Long, runToken: String, downloaded: Long, total: Long?): Boolean {
        val values = ContentValues().apply {
            put("bytes_downloaded", downloaded.coerceAtLeast(0L))
            putNullable("total_bytes", total)
            put("updated_at", clock())
        }
        return updateWorker(values, taskId, generation, runToken, DownloadTaskStatus.RUNNING) == 1
    }

    @Synchronized
    /**
     * 进入 COPY 前一次性固定可信总长并预置 partialPossible。
     * 此标记必须先于打开 SAF FD，覆盖 Provider 在 open 时立即截断的副作用。
     * 若 CAS 失败，Worker 不得打开目标文档，私有 part 随 finally 清理。
     */
    fun beginCopy(taskId: String, generation: Long, runToken: String, total: Long): Boolean {
        val values = ContentValues().apply {
            put("status", DownloadTaskStatus.COPYING.name)
            put("bytes_downloaded", total)
            put("total_bytes", total)
            // 打开 SAF 输出流可能先截断目标，之后的任何失败都必须显式提示部分文件风险。
            put("partial_possible", 1)
            put("updated_at", clock())
        }
        return updateWorker(values, taskId, generation, runToken, DownloadTaskStatus.RUNNING) == 1
    }

    @Synchronized
    /**
     * 只有 COPYING 同代 token 可以完成；取消后的旧 Worker 即使复制结束也无法回写。
     * 成功后清除 partial 与失败码，但保留目标供用户打开或显式删除。
     * workId 保留用于历史诊断，但不会通过 query 合同返回界面。
     */
    fun complete(taskId: String, generation: Long, runToken: String, total: Long): Boolean {
        val values = ContentValues().apply {
            put("status", DownloadTaskStatus.COMPLETED.name)
            put("bytes_downloaded", total)
            put("total_bytes", total)
            put("partial_possible", 0)
            putNull("failure_code")
            putNull("run_token")
            put("updated_at", clock())
        }
        return updateWorker(values, taskId, generation, runToken, DownloadTaskStatus.COPYING) == 1
    }

    /**
     * 目录任务在私有 part 完整落盘后才记录最终子文档；同代 token 条件阻止
     * 取消后的 Worker 改写输出位置。
     */
    @Synchronized
    fun recordTreeOutput(
        taskId: String,
        generation: Long,
        runToken: String,
        destination: DownloadDestinationPayload,
    ): Boolean {
        require(destination.mode == DownloadDestinationMode.TREE && !destination.outputUri.isNullOrBlank())
        return updateWorker(
            ContentValues().apply {
                put("destination_uri", destination.grantUri)
                put("output_uri", destination.outputUri)
                put("destination_mode", destination.mode.name)
                put("updated_at", clock())
            },
            taskId,
            generation,
            runToken,
            DownloadTaskStatus.COPYING,
        ) == 1
    }

    @Synchronized
    /**
     * 失败分类使用稳定错误码，不持久化异常文本。
     * RUNNING 与 COPYING 共用入口，但调用方必须准确传递是否可能改写 SAF。
     * 失败不会改动或删除目标 URI，partial 标记承担后续用户决策提示。
     */
    fun fail(
        taskId: String,
        generation: Long,
        runToken: String,
        failureCode: String,
        partialPossible: Boolean,
    ): Boolean {
        val values = ContentValues().apply {
            put("status", DownloadTaskStatus.FAILED.name)
            put("failure_code", failureCode)
            put("partial_possible", if (partialPossible) 1 else 0)
            putNull("run_token")
            put("updated_at", clock())
        }
        return update(
            values,
            "task_id=? AND generation=? AND run_token=? AND status IN (?, ?)",
            arrayOf(taskId, generation.toString(), runToken, "RUNNING", "COPYING"),
        ) == 1
    }

    /** 系统停止 Worker 时恢复同代 QUEUED；用户取消已提升 generation，因此该 CAS 不会复活任务。 */
    @Synchronized
    /**
     * 系统停止只恢复同 generation/token 的活动任务。
     * 保留 partialPossible，使曾进入 COPY 的重试仍向用户提示旧目标可能不完整。
     * workId 不清空，因为 WorkManager 会用同一请求执行有限退避重试。
     */
    fun requeue(taskId: String, generation: Long, runToken: String): Boolean {
        val values = ContentValues().apply {
            put("status", DownloadTaskStatus.QUEUED.name)
            putNull("run_token")
            put("updated_at", clock())
        }
        return update(
            values,
            "task_id=? AND generation=? AND run_token=? AND status IN (?, ?)",
            arrayOf(taskId, generation.toString(), runToken, "RUNNING", "COPYING"),
        ) == 1
    }

    @Synchronized
    /** 调度前失败只影响尚未 claim 的同代 QUEUED，不能覆盖新一轮重试。 */
    fun failQueued(taskId: String, generation: Long, failureCode: String): Boolean = update(
        ContentValues().apply {
            put("status", DownloadTaskStatus.FAILED.name)
            put("failure_code", failureCode)
            put("updated_at", clock())
        },
        "task_id=? AND generation=? AND status=?",
        arrayOf(taskId, generation.toString(), DownloadTaskStatus.QUEUED.name),
    ) == 1

    @Synchronized
    /** 任务载荷读取失败按绑定 workId 终止，防止另一个 reconcile Work 被误标失败。 */
    fun failQueuedWork(taskId: String, workId: String, failureCode: String): Boolean = update(
        ContentValues().apply {
            put("status", DownloadTaskStatus.FAILED.name)
            put("failure_code", failureCode)
            put("updated_at", clock())
        },
        "task_id=? AND work_id=? AND status=?",
        arrayOf(taskId, workId, DownloadTaskStatus.QUEUED.name),
    ) == 1

    /** SAF 每个写块前复验代际与 token，取消后旧 Worker 最多完成当前缓冲块。 */
    @Synchronized
    /** 每个 SAF 写块用只读 SELECT 复验 token，将取消后的副作用窗口限制到当前块。 */
    fun isCurrentWorker(taskId: String, generation: Long, runToken: String, status: DownloadTaskStatus): Boolean =
        database.readableDatabase.rawQuery(
            "SELECT 1 FROM download_tasks WHERE task_id=? AND generation=? AND run_token=? AND status=?",
            arrayOf(taskId, generation.toString(), runToken, status.name),
        ).use { it.moveToFirst() }

    @Synchronized
    /**
     * 取消通过提升 generation 使所有旧 Worker CAS 立即失效。
     * 已是终态时保持幂等，不额外提升，避免重复按钮造成无意义代际增长。
     * partialPossible 原值保留，取消 COPY 不能虚假声称目标文件完整。
     */
    fun cancel(taskId: String): TaskMutation? = mutateGeneration(taskId, DownloadTaskStatus.CANCELLED)

    @Synchronized
    /**
     * 只有 FAILED/CANCELLED 可重试，且必须从零清理进度与调度绑定。
     * destination grant 和 URL 保留，用户不需再次选择同一目标。
     * retry 本身不入队，由 Provider 在同一 task 副作用锁内完成 work 绑定。
     */
    fun retry(taskId: String): TaskMutation? {
        val db = database.writableDatabase
        return db.inTransactionWithResult {
            val row = mutationRow(db.queryTask(taskId)) ?: return@inTransactionWithResult null
            if (row.status !in setOf(DownloadTaskStatus.FAILED, DownloadTaskStatus.CANCELLED)) {
                return@inTransactionWithResult null
            }
            val next = DownloadTaskStatePolicy.retryGeneration(row.generation)
            val values = ContentValues().apply {
                put("status", DownloadTaskStatus.QUEUED.name)
                put("generation", next)
                put("bytes_downloaded", 0)
                putNull("total_bytes")
                putNull("failure_code")
                put("partial_possible", 0)
                putNull("run_token")
                putNull("work_id")
                put("updated_at", clock())
            }
            check(db.update(TABLE, values, "task_id=? AND generation=?", arrayOf(taskId, row.generation.toString())) == 1)
            TaskMutation(taskId, next, row.workId)
        }
    }

    /** 已完成任务使用原任务规格重新排队，每任务 Header 仍不会注入其他任务。 */
    @Synchronized
    fun redownload(taskId: String): TaskMutation? {
        val stored = database.readableDatabase.query(
            TABLE,
            SPEC_COLUMNS + arrayOf("generation", "work_id"),
            "task_id=? AND status=?",
            arrayOf(taskId, DownloadTaskStatus.COMPLETED.name),
            null,
            null,
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return null
            StoredTaskSpecRow(
                spec = cursor.readStoredSpec(),
                generation = cursor.getLong(SPEC_COLUMNS.size),
                workId = cursor.nullableString(SPEC_COLUMNS.size + 1),
            )
        }
        val next = DownloadTaskStatePolicy.retryGeneration(stored.generation)
        val changed = database.writableDatabase.update(
            TABLE,
            ContentValues().apply {
                put("url", stored.spec.url)
                put("request_headers", DownloadRequestHeadersJsonCodec.encode(stored.spec.requestHeaders))
                put("parallel_connections", stored.spec.parallelConnections)
                put("wifi_only", if (stored.spec.wifiOnly) 1 else 0)
                put("overwrite_existing", 1)
                put("status", DownloadTaskStatus.QUEUED.name)
                put("generation", next)
                put("bytes_downloaded", 0)
                putNull("total_bytes")
                putNull("failure_code")
                put("partial_possible", 0)
                putNull("run_token")
                putNull("work_id")
                put("updated_at", clock())
            },
            "task_id=? AND generation=? AND status=?",
            arrayOf(taskId, stored.generation.toString(), DownloadTaskStatus.COMPLETED.name),
        )
        return if (changed == 1) TaskMutation(taskId, next, stored.workId) else null
    }

    @Synchronized
    /**
     * 打开能力只解析 COMPLETED 目标；Provider 还会复验当前读授权。
     * MIME 是用户创建时的有界提示，不从不可信响应头更新。
     */
    fun resolveCompletedOutput(taskId: String): ResolvedOutput? {
        return database.readableDatabase.query(
            TABLE,
            DESTINATION_COLUMNS + arrayOf("mime_type"),
            "task_id=? AND status=?",
            arrayOf(taskId, DownloadTaskStatus.COMPLETED.name),
            null,
            null,
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val destination = cursor.readDestination()
            val output = destination.outputUri ?: return@use null
            ResolvedOutput(output, destination.grantUri, cursor.nullableString(DESTINATION_COLUMNS.size), destination.mode)
        }
    }

    @Synchronized
    /** 删除流程可解析任意终态目标，但是否允许破坏由 Provider 状态门决定。 */
    fun resolveDestinationForDeletion(taskId: String): ResolvedOutput? {
        return database.readableDatabase.query(
            TABLE,
            DESTINATION_COLUMNS + arrayOf("mime_type"),
            "task_id=?",
            arrayOf(taskId),
            null,
            null,
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val destination = cursor.readDestination()
            val output = destination.outputUri
                ?: destination.grantUri.takeIf { destination.mode == DownloadDestinationMode.DOCUMENT }
            ResolvedOutput(output, destination.grantUri, cursor.nullableString(DESTINATION_COLUMNS.size), destination.mode)
        }
    }

    @Synchronized
    /**
     * 持久化 URI grant 没有应用级引用计数，因此释放前必须排除其他任务引用。
     * 比较直接使用任务行中的目标字符串，但不新增额外索引。
     * 新建任务已禁止重复，本检查仍防御旧测试数据或未来版本异常。
     */
    fun hasOtherDestination(taskId: String, grantUri: String): Boolean =
        hasDestination(grantUri, excludingTaskId = taskId)

    @Synchronized
    /**
     * 仓储仅硬删终态；活动任务必须先经单独 cancel 命令并等待副作用锁释放。
     * 文件删除与 grant 释放由 Provider 在本方法之前完成。
     * 删除条件再次读取状态，抵御 Provider 初次检查后的并发状态变化。
     */
    fun deleteTerminalRecord(taskId: String): TaskMutation? {
        val mutation = currentMutation(taskId) ?: return null
        if (summaries(taskId).firstOrNull()?.status in DownloadTaskStatePolicy.active) return null
        if (database.writableDatabase.delete(TABLE, "task_id=?", arrayOf(taskId)) != 1) return null
        return mutation
    }

    /** Provider reconcile 只读取任务规格以恢复非计费网络约束，不返回 URL。 */
    @Synchronized
    fun queuedMutations(): List<TaskMutation> = database.readableDatabase.query(
        TABLE, arrayOf("task_id", "generation", "work_id"), "status=?",
        arrayOf(DownloadTaskStatus.QUEUED.name), null, null, "created_at ASC",
    ).use { cursor -> buildList {
        while (cursor.moveToNext()) add(TaskMutation(cursor.getString(0), cursor.getLong(1), cursor.nullableString(2)))
    } }

    /** 调度器只取得当前任务的网络约束。 */
    @Synchronized
    fun wifiOnly(taskId: String): Boolean = database.readableDatabase.query(
        TABLE,
        SPEC_COLUMNS,
        "task_id=?",
        arrayOf(taskId),
        null,
        null,
        null,
    ).use { cursor ->
        if (!cursor.moveToFirst()) return@use false
        cursor.readStoredSpec().wifiOnly
    }

    @Synchronized
    /** 摘要列显式排除 URL、目标、授权头、runToken 与 workId，作为 query 的数据边界。 */
    fun summaries(taskId: String? = null): List<DownloadTaskSummary> {
        val selection = taskId?.let { "task_id=?" }
        val args = taskId?.let { arrayOf(it) }
        return database.readableDatabase.query(
            TABLE,
            SUMMARY_COLUMNS,
            selection,
            args,
            null,
            null,
            "created_at DESC",
        ).use { cursor -> buildList { while (cursor.moveToNext()) add(cursor.toSummary()) } }
    }

    /** 只读取与当前绑定 Work 对应的完整基线载荷。 */
    private fun queuedPayload(taskId: String, workId: String): DownloadTaskPayload? {
        return database.readableDatabase.query(
            TABLE,
            arrayOf("generation") + SPEC_COLUMNS + DESTINATION_COLUMNS + arrayOf("display_name", "mime_type"),
            "task_id=? AND work_id=? AND status=?",
            arrayOf(taskId, workId, DownloadTaskStatus.QUEUED.name),
            null,
            null,
            null,
        ).use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val storedSpec = cursor.readStoredSpec(offset = 1)
            val destinationOffset = 1 + SPEC_COLUMNS.size
            val destination = cursor.readDestination(destinationOffset)
            val displayOffset = destinationOffset + DESTINATION_COLUMNS.size
            DownloadTaskPayload(
                taskId = taskId,
                generation = cursor.getLong(0),
                canonicalUrl = storedSpec.url,
                destination = destination,
                displayName = cursor.getString(displayOffset),
                mimeType = cursor.nullableString(displayOffset + 1),
                parallelConnections = storedSpec.parallelConnections,
                wifiOnly = storedSpec.wifiOnly,
                overwriteExisting = storedSpec.overwriteExisting,
                requestHeaders = storedSpec.requestHeaders,
            )
        }
    }

    /**
     * 代际变更和状态更新在同一 SQLite 事务内完成。
     * workId 只作为取消调度参考，旧 Worker 的实际隔离依赖 generation/token。
     * Math.addExact 防止极端代际回绕重新接受历史 Worker。
     */
    private fun mutateGeneration(taskId: String, target: DownloadTaskStatus): TaskMutation? {
        val db = database.writableDatabase
        return db.inTransactionWithResult {
            val row = mutationRow(db.queryTask(taskId)) ?: return@inTransactionWithResult null
            if (row.status !in DownloadTaskStatePolicy.active) return@inTransactionWithResult TaskMutation(taskId, row.generation, row.workId)
            val next = DownloadTaskStatePolicy.retryGeneration(row.generation)
            val values = ContentValues().apply {
                put("status", target.name)
                put("generation", next)
                putNull("run_token")
                put("updated_at", clock())
            }
            check(db.update(TABLE, values, "task_id=? AND generation=?", arrayOf(taskId, row.generation.toString())) == 1)
            TaskMutation(taskId, next, row.workId)
        }
    }

    /**
     * 目标 URI 去重必须在 synchronized create 内执行，避免并发插入相同 SAF 文档。
     */
    private fun hasDestination(destinationUri: String, excludingTaskId: String?): Boolean {
        return database.readableDatabase.query(
            TABLE, DESTINATION_COLUMNS,
            excludingTaskId?.let { "task_id<>?" }, excludingTaskId?.let { arrayOf(it) },
            null, null, null,
        ).use { cursor ->
            while (cursor.moveToNext()) {
                val stored = cursor.readDestination()
                if (stored.grantUri == destinationUri) return@use true
            }
            false
        }
    }

    /** URL 与保存目录共同定义同一下载意图；改显示名不应绕过已有任务提示。 */
    @Synchronized
    fun matchingTaskStatus(canonicalUrl: String, destinationUri: String): DownloadTaskStatus? =
        database.readableDatabase.rawQuery(
            "SELECT status FROM download_tasks WHERE url=? AND destination_uri=? " +
                "ORDER BY CASE WHEN status IN ('QUEUED', 'RUNNING', 'COPYING') THEN 0 ELSE 1 END, created_at DESC LIMIT 1",
            arrayOf(canonicalUrl, destinationUri),
        ).use { cursor ->
            if (cursor.moveToFirst()) DownloadTaskStatus.valueOf(cursor.getString(0)) else null
        }

    /** 列序与 SPEC_COLUMNS 固定绑定，基线必填字段不做静默回退。 */
    private fun Cursor.readStoredSpec(offset: Int = 0): StoredDownloadSpec {
        val decodedHeaders = DownloadRequestHeadersJsonCodec.decode(getString(offset + 1))
        return StoredDownloadSpec(
            url = getString(offset),
            parallelConnections = getInt(offset + 2),
            wifiOnly = getInt(offset + 3) != 0,
            overwriteExisting = getInt(offset + 4) != 0,
            requestHeaders = DownloadRequestHeaderPolicy.normalize(null, decodedHeaders),
        )
    }

    /** 目标模式是受控枚举；非法持久值应当显式失败，避免写错 SAF 位置。 */
    private fun Cursor.readDestination(offset: Int = 0) = DownloadDestinationPayload(
        mode = DownloadDestinationMode.valueOf(getString(offset + 2)),
        grantUri = getString(offset),
        outputUri = nullableString(offset + 1),
    )

    /** 当前 mutation 只用于调度取消和终态删除，不向 UI 暴露 workId。 */
    private fun currentMutation(taskId: String): TaskMutation? = database.readableDatabase.queryTask(taskId).use {
        mutationRow(it)?.let { row -> TaskMutation(taskId, row.generation, row.workId) }
    }

    /** Cursor 到内部状态的映射集中处理 nullable workId，避免列序在调用处漂移。 */
    private fun mutationRow(cursor: Cursor): MutationRow? {
        if (!cursor.moveToFirst()) return null
        return MutationRow(
            DownloadTaskStatus.valueOf(cursor.getString(0)),
            cursor.getLong(1),
            cursor.nullableString(2),
        )
    }

    /** Worker 单状态 CAS 的公共模板确保四元条件不被某个写路径漏掉。 */
    private fun updateWorker(
        values: ContentValues,
        taskId: String,
        generation: Long,
        runToken: String,
        status: DownloadTaskStatus,
    ): Int = update(
        values,
        "task_id=? AND generation=? AND run_token=? AND status=?",
        arrayOf(taskId, generation.toString(), runToken, status.name),
    )

    private fun update(values: ContentValues, selection: String, args: Array<String>): Int =
        // 所有动态值使用 selectionArgs，状态码也不通过字符串拼接进入 SQL。
        database.writableDatabase.update(TABLE, values, selection, args)

    private data class StoredTaskSpecRow(
        val spec: StoredDownloadSpec,
        val generation: Long,
        val workId: String?,
    )

    private data class MutationRow(val status: DownloadTaskStatus, val generation: Long, val workId: String?)

    private companion object {
        const val TABLE = "download_tasks"
        const val INITIAL_GENERATION = 1L
        const val MAX_QUEUED_TASKS = 100
        val SPEC_COLUMNS = arrayOf(
            "url", "request_headers", "parallel_connections", "wifi_only", "overwrite_existing",
        )
        val DESTINATION_COLUMNS = arrayOf(
            "destination_uri", "output_uri", "destination_mode",
        )
        val SUMMARY_COLUMNS = arrayOf(
            "task_id", "status", "display_name", "mime_type", "bytes_downloaded", "total_bytes",
            "created_at", "updated_at", "failure_code", "partial_possible", "generation",
        )
    }
}

private fun Cursor.toSummary(): DownloadTaskSummary = DownloadTaskSummary(
    // 列序与 SUMMARY_COLUMNS 同处本文件，新增字段必须同时更新两端与 Provider 合同。
    taskId = getString(0),
    status = DownloadTaskStatus.valueOf(getString(1)),
    displayName = getString(2),
    mimeType = nullableString(3),
    bytesDownloaded = getLong(4),
    totalBytes = if (isNull(5)) null else getLong(5),
    createdAt = getLong(6),
    updatedAt = getLong(7),
    failureCode = nullableString(8),
    partialPossible = getInt(9) != 0,
    generation = getLong(10),
)

private fun Cursor.nullableString(index: Int): String? = if (isNull(index)) null else getString(index)

private fun ContentValues.putNullable(key: String, value: String?) = if (value == null) putNull(key) else put(key, value)

private fun ContentValues.putNullable(key: String, value: Long?) = if (value == null) putNull(key) else put(key, value)

private fun android.database.sqlite.SQLiteDatabase.queryTask(taskId: String): Cursor = query(
    // mutation 查询只取状态、代际与 workId，不读取 URL、目标或授权头。
    "download_tasks",
    arrayOf("status", "generation", "work_id"),
    "task_id=?",
    arrayOf(taskId),
    null,
    null,
    null,
)

private inline fun android.database.sqlite.SQLiteDatabase.inTransaction(block: (android.database.sqlite.SQLiteDatabase) -> Unit) {
    // 成功标记只在 block 正常返回后设置，异常自动回滚插入或代际变化。
    beginTransaction()
    try { block(this); setTransactionSuccessful() } finally { endTransaction() }
}

private inline fun <T> android.database.sqlite.SQLiteDatabase.inTransactionWithResult(
    block: (android.database.sqlite.SQLiteDatabase) -> T,
): T {
    // 返回值事务与 Unit 事务共享相同回滚语义，避免 mutation 先返回后提交失败。
    beginTransaction()
    return try { block(this).also { setTransactionSuccessful() } } finally { endTransaction() }
}
