package com.leapsea.aibrowser.provider

import com.leapsea.aibrowser.data.download.tasks.DownloadTaskUris
import com.leapsea.aibrowser.data.download.DownloadSettingsWire
import com.leapsea.aibrowser.data.download.SharedPreferencesDownloadSettingsRepository
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.provider.DocumentsContract
import com.leapsea.aibrowser.data.download.tasks.DownloadTaskRuntime
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.data.download.tasks.DownloadTaskScheduler
import com.leapsea.aibrowser.data.download.tasks.PublicHttpsPolicy
import com.leapsea.aibrowser.data.download.tasks.ResolvedOutput
import com.leapsea.aibrowser.data.download.tasks.DownloadTaskSideEffectLocks
import com.leapsea.aibrowser.data.download.tasks.DownloadTaskStatePolicy
import com.leapsea.aibrowser.data.download.tasks.DestinationAlreadyTrackedException
import com.leapsea.aibrowser.data.download.tasks.ExistingDownloadTaskException
import com.leapsea.aibrowser.data.download.tasks.DownloadQueueFullException
import com.leapsea.aibrowser.data.download.tasks.DownloadTreeDocumentLookup
import com.leapsea.aibrowser.data.download.tasks.DownloadDisplayNamePolicy
import com.leapsea.aibrowser.domain.download.tasks.CreateDownloadTask
import com.leapsea.aibrowser.domain.download.tasks.DownloadFailureCode
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskContract
import com.leapsea.aibrowser.domain.download.tasks.DownloadRequestHeaderPolicy
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskSummary
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus
import com.leapsea.aibrowser.domain.download.tasks.DownloadDestinationMode
import com.leapsea.aibrowser.domain.download.DownloadThreadPolicy
import com.leapsea.aibrowser.domain.download.DownloadDisplayPathPolicy
import com.leapsea.aibrowser.data.download.tasks.DownloadRuntimeProgress

/**
 * :web 与默认进程之间的唯一下载入口。Provider 不导出并再次验证 UID、URL、SAF 持久授权；
 * query 只返回非敏感摘要，只有用户点击“打开”时 resolve_output 才瞬态返回目标 URI。
 */
class DownloadTaskProvider : ContentProvider() {
    private val appContext get() = requireNotNull(context).applicationContext
    private val repository by lazy { DownloadTaskRuntime.repository(appContext) }
    private val settings by lazy { SharedPreferencesDownloadSettingsRepository(appContext) }
    private val scheduler by lazy { DownloadTaskScheduler(appContext) }
    private val matcher by lazy {
        UriMatcher(UriMatcher.NO_MATCH).apply {
            addURI(authority, DownloadTaskContract.PATH_TASKS, MATCH_TASKS)
            addURI(authority, "${DownloadTaskContract.PATH_TASKS}/*", MATCH_TASK)
        }
    }

    private val authority get() = appContext.packageName + DownloadTaskContract.AUTHORITY_SUFFIX

    // authority 从实际包名派生并与清单 placeholder 一致，避免变体访问到另一个应用 Provider。

    override fun onCreate(): Boolean {
        // 延迟对象图避免安装/启动阶段无下载需求时打开任务数据库。
        return true
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        // query 不接受 selection/sort SQL 片段，调用方只能按稳定 URI 和列白名单读取。
        // 每次读取顺带修复孤儿 QUEUED，避免进程在绑定/入队窗口崩溃后永久卡住。
        // MatrixCursor 物化的是最多百级活动加历史摘要，不读取 URL、目标或授权头。
        enforceSameUid()
        reconcileQueued()
        require(selection == null && selectionArgs == null && sortOrder == null) { "不支持自定义查询表达式" }
        val columns = (projection ?: DownloadTaskContract.QUERY_COLUMNS).also { requested ->
            require(requested.all { it in DownloadTaskContract.QUERY_COLUMNS }) { "查询列无效" }
        }
        val taskId = when (matcher.match(uri)) {
            MATCH_TASKS -> null
            MATCH_TASK -> uri.lastPathSegment?.also(::requireTaskId)
            else -> throw IllegalArgumentException("下载任务 URI 无效")
        }
        return MatrixCursor(columns).apply {
            repository.summaries(taskId).forEach { summary ->
                addRow(columns.map { column -> summary.value(column) })
            }
            setNotificationUri(appContext.contentResolver, DownloadTaskUris.tasks(appContext.packageName))
        }
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        // 所有命令共享 UID 门和孤儿修复；arg 被忽略，参数只能来自命名 Bundle key。
        // 统一异常映射禁止 SQLite 与文档 Provider 原文跨进程泄漏。
        // 未知 method 返回结构化失败而不是落入 ContentProvider 默认行为。
        enforceSameUid()
        return try {
            // 设置读写不启动数据库修复或 WorkManager；同一 UID 门仍覆盖所有入口。
            when (method) {
                // 仅默认进程持有偏好对象，返回的是本次读取值而非 UI 缓存。
                DownloadSettingsWire.LOAD -> return DownloadSettingsWire.encode(settings.load()).apply {
                    putBoolean(DownloadTaskContract.RESULT_OK, true)
                }
                // 与任务命令复用同一 UID 校验，不向外部应用开放目录配置。
                DownloadSettingsWire.SAVE -> {
                    // 编解码先验证字段完整性与范围，避免缺失字段覆盖为默认值。
                    settings.save(DownloadSettingsWire.decode(requireNotNull(extras)))
                    return Bundle().apply { putBoolean(DownloadTaskContract.RESULT_OK, true) }
                }
            }
            // 取消直接改变任务代际；孤儿队列修复可能等待 WorkInfo，不能挡在停止命令前。
            if (method != DownloadTaskContract.METHOD_CANCEL) reconcileQueued()
            when (method) {
                DownloadTaskContract.METHOD_CREATE -> createTask(requireNotNull(extras))
                DownloadTaskContract.METHOD_CANCEL -> cancelTask(requireTask(extras))
                DownloadTaskContract.METHOD_RETRY -> retryTask(requireTask(extras))
                DownloadTaskContract.METHOD_REDOWNLOAD -> redownloadTask(requireTask(extras))
                DownloadTaskContract.METHOD_DELETE_RECORD -> deleteRecord(requireTask(extras))
                DownloadTaskContract.METHOD_DELETE_FILE_AND_RECORD -> deleteFileAndRecord(requireTask(extras))
                DownloadTaskContract.METHOD_RESOLVE_OUTPUT -> resolveOutput(requireTask(extras))
                else -> failure(DownloadFailureCode.INVALID_REQUEST, "未知下载操作")
            }
        } catch (_: SecurityException) {
            failure(DownloadFailureCode.DESTINATION_PERMISSION, "目标文件授权无效")
        } catch (error: IllegalArgumentException) {
            failure(DownloadFailureCode.INVALID_REQUEST, error.message ?: "下载请求无效")
        } catch (error: DestinationAlreadyTrackedException) {
            failure(DownloadFailureCode.INVALID_REQUEST, error.message ?: "目标文件已被占用")
        } catch (error: ExistingDownloadTaskException) {
            createConflict(error.status, existingFile = false)
        } catch (error: DownloadQueueFullException) {
            failure(DownloadFailureCode.QUEUE_FULL, error.message ?: "下载队列已满")
        } catch (error: IllegalStateException) {
            failure(DownloadFailureCode.INTERNAL, error.message ?: "下载任务状态无效")
        } catch (_: Exception) {
            // 不返回底层异常文本，避免 Provider/数据库/路径细节泄漏到界面进程。
            failure(DownloadFailureCode.INTERNAL, "下载操作失败")
        }
    }

    private fun createTask(extras: Bundle): Bundle {
        // destination 先解析，后续任一入库前失败才能准确释放 UI 已持久化的 grant。
        // repository 接管成功后，即使调度失败也保留 grant 与 FAILED 记录供用户重试。
        // 重复目标例外不释放共享 grant，因为既有任务已持有同一系统授权。
        val destination = requireNotNull(extras.getString(DownloadTaskContract.EXTRA_DESTINATION_URI)) { "缺少目标文件" }
            .let(Uri::parse)
        val mutation = try {
            // UI 已先取得 grant，因此 URL/名称/目标校验也必须纳入“未接管则释放”边界。
            validateDestination(destination, extras.getInt(DownloadTaskContract.EXTRA_RESULT_FLAGS, 0))
            val rawUrl = requireNotNull(extras.getString(DownloadTaskContract.EXTRA_URL)) { "缺少下载链接" }
            val canonicalUrl = PublicHttpsPolicy.canonicalize(rawUrl)
            val destinationMode = DownloadDestinationMode.valueOf(
                extras.getString(DownloadTaskContract.EXTRA_DESTINATION_MODE)
                    ?: DownloadDestinationMode.DOCUMENT.name,
            )
            require((destinationMode == DownloadDestinationMode.TREE) == DocumentsContract.isTreeUri(destination)) {
                "目标类型与 URI 不匹配"
            }
            val displayName = sanitizeDisplayName(extras.getString(DownloadTaskContract.EXTRA_DISPLAY_NAME))
            val existingTask = repository.matchingTaskStatus(canonicalUrl, destination.toString())
            val existingFile = destinationMode == DownloadDestinationMode.TREE &&
                DownloadTreeDocumentLookup.findChild(
                    appContext.contentResolver,
                    destination,
                    DocumentsContract.getTreeDocumentId(destination),
                    displayName,
                ) != null
            val allowExistingTask = extras.getBoolean(DownloadTaskContract.EXTRA_ALLOW_EXISTING_TASK, false)
            val fileConflictConfirmed = extras.getBoolean(DownloadTaskContract.EXTRA_FILE_CONFLICT_CONFIRMED, false)
            if ((existingTask != null && (existingTask in DownloadTaskStatePolicy.active || !allowExistingTask)) ||
                (existingFile && !fileConflictConfirmed)
            ) {
                return createConflict(existingTask, existingFile)
            }
            repository.create(
                CreateDownloadTask(
                    canonicalUrl = canonicalUrl,
                    destinationUri = destination.toString(),
                    displayName = displayName,
                    mimeType = sanitizeMime(extras.getString(DownloadTaskContract.EXTRA_MIME_TYPE)),
                    destinationMode = destinationMode,
                    parallelConnections = DownloadThreadPolicy.requireValid(
                        extras.getInt(
                            DownloadTaskContract.EXTRA_PARALLEL_CONNECTIONS,
                            DownloadThreadPolicy.DEFAULT_CONNECTIONS,
                        ),
                    ),
                    wifiOnly = extras.getBoolean(DownloadTaskContract.EXTRA_WIFI_ONLY, false),
                    // 覆盖只接受本次冲突确认；全局设置仅作为界面提示的默认选项。
                    overwriteExisting = fileConflictConfirmed &&
                        extras.getBoolean(DownloadTaskContract.EXTRA_OVERWRITE_EXISTING, false),
                    requestHeaders = requestHeaders(extras),
                ),
                allowExistingTask = allowExistingTask,
            )
        } catch (error: DestinationAlreadyTrackedException) {
            // 相同 URI 已由既有任务持有同一份系统授权，释放会破坏其后续打开/写入能力。
            throw error
        } catch (error: ExistingDownloadTaskException) {
            // 另一创建可能在预检与入库间提交；同一目录授权仍被既有任务使用。
            throw error
        } catch (error: Exception) {
            // 仓储未接管任务时释放 UI 刚持久化的授权，但绝不删除已由 SAF 创建的空文档。
            if (!DocumentsContract.isTreeUri(destination)) releaseGrant(destination)
            throw error
        }
        return try {
            check(scheduleBound(mutation.taskId, mutation.generation, expectedWorkId = null)) {
                "下载任务调度锁繁忙"
            }
            notifyChanged()
            success(mutation.taskId, mutation.generation)
        } catch (_: Exception) {
            notifyChanged()
            failure(DownloadFailureCode.INTERNAL, "下载任务调度失败")
        }
    }

    /** 冲突只传状态与布尔值，不向界面进程泄漏下载 URL 或目录子文档 URI。 */
    private fun createConflict(existingTask: DownloadTaskStatus?, existingFile: Boolean): Bundle = Bundle().apply {
        putBoolean(DownloadTaskContract.RESULT_OK, false)
        putString(DownloadTaskContract.RESULT_ERROR_CODE, DownloadFailureCode.CONFLICT)
        putString(DownloadTaskContract.RESULT_EXISTING_TASK_STATUS, existingTask?.name)
        putBoolean(DownloadTaskContract.RESULT_EXISTING_FILE, existingFile)
    }

    /**
     * Header 名和值用并行数组作为跨进程 ABI，长度不一致必须拒绝而不能静默丢失授权。
     * Cookie 提供单独参数便于 WebView 调用方直接传递当前 URL 的会话快照。
     */
    private fun requestHeaders(extras: Bundle): Map<String, String> {
        val names = extras.getStringArrayList(DownloadTaskContract.EXTRA_REQUEST_HEADER_NAMES).orEmpty()
        val values = extras.getStringArrayList(DownloadTaskContract.EXTRA_REQUEST_HEADER_VALUES).orEmpty()
        require(names.size == values.size) { "请求头参数不完整" }
        return DownloadRequestHeaderPolicy.normalize(
            cookie = extras.getString(DownloadTaskContract.EXTRA_COOKIE),
            headers = names.indices.associate { index -> names[index] to values[index] },
        )
    }

    private fun cancelTask(taskId: String): Bundle {
        // 先提升数据库 generation，再取消 Work，保证调度取消晚到时旧写入已被 CAS 隔离。
        val mutation = repository.cancel(taskId) ?: return failure(DownloadFailureCode.INVALID_REQUEST, "下载任务不存在")
        // WorkManager 的停止信号是异步的；同进程运行中的 HTTP 调用需立即主动关闭。
        DownloadTaskRuntime.cancelActive(taskId)
        runCatching { scheduler.cancel(taskId) }
            .onFailure { AppLogger.error("DOWNLOAD_CANCEL_SCHEDULER_FAILED", it) }
        notifyChanged()
        return success(taskId, mutation.generation)
    }

    private fun retryTask(taskId: String): Bundle {
        // 重试使用新 generation、新 Work UUID 与零进度，不复用任何私有 part。
        // prepare/bind/enqueue 顺序保证 Worker 不能在数据库知道其身份前运行。
        val lock = DownloadTaskSideEffectLocks.tryAcquire(taskId, 0)
            ?: return failure(DownloadFailureCode.INVALID_REQUEST, "任务仍在停止，请稍后重试")
        try {
            val mutation = repository.retry(taskId)
                ?: return failure(DownloadFailureCode.INVALID_REQUEST, "当前任务不可重试")
            try {
                check(scheduleBound(taskId, mutation.generation, expectedWorkId = null)) { "下载任务调度锁繁忙" }
            } catch (_: Exception) {
                notifyChanged()
                return failure(DownloadFailureCode.INTERNAL, "下载任务调度失败")
            }
            notifyChanged()
            return success(taskId, mutation.generation)
        } finally {
            DownloadTaskSideEffectLocks.release(lock)
        }
    }

    private fun redownloadTask(taskId: String): Bundle {
        val lock = DownloadTaskSideEffectLocks.tryAcquire(taskId, 0)
            ?: return failure(DownloadFailureCode.INVALID_REQUEST, "任务仍在处理，请稍后重试")
        try {
            val mutation = repository.redownload(taskId)
                ?: return failure(DownloadFailureCode.INVALID_REQUEST, "仅已完成任务可以覆盖重新下载")
            return try {
                check(scheduleBoundWhileLocked(taskId, mutation.generation, expectedWorkId = null))
                notifyChanged()
                success(taskId, mutation.generation)
            } catch (_: Exception) {
                notifyChanged()
                failure(DownloadFailureCode.INTERNAL, "下载任务调度失败")
            }
        } finally {
            DownloadTaskSideEffectLocks.release(lock)
        }
    }

    private fun deleteRecord(taskId: String): Bundle {
        // 默认删除只移除记录并释放授权，用户选择的目标文件保持原样。
        return deleteTerminal(taskId, deleteFile = false)
    }

    private fun deleteFileAndRecord(taskId: String): Bundle {
        // 只有该显式命令允许调用 DocumentsContract.deleteDocument，且只作用于精确 URI。
        return deleteTerminal(taskId, deleteFile = true)
    }

    private fun deleteTerminal(taskId: String, deleteFile: Boolean): Bundle {
        // 活动任务第一次删除仅转为取消；用户再次操作前 Worker 必须完全退出副作用区。
        // 终态顺序固定为可选文件删除、grant 释放、记录硬删，任一步失败均保留记录。
        // 取得任务锁后重读状态，retry 不能在外部文件副作用中间切换成 QUEUED。
        val summary = repository.summaries(taskId).firstOrNull()
            ?: return failure(DownloadFailureCode.INVALID_REQUEST, "下载任务不存在")
        if (summary.status in setOf(
                com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus.QUEUED,
                com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus.RUNNING,
                com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus.COPYING,
            )
        ) {
            cancelTask(taskId)
            return failure(DownloadFailureCode.INVALID_REQUEST, "活动任务已取消，请在停止后再次删除")
        }
        val lock = DownloadTaskSideEffectLocks.tryAcquire(taskId, 0)
            ?: return failure(DownloadFailureCode.INVALID_REQUEST, "任务仍在停止，请稍后重试")
        try {
            // 取得锁后重读终态，封闭与并发 retry 的 TOCTOU 窗口。
            if (repository.summaries(taskId).firstOrNull()?.status in setOf(
                    com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus.QUEUED,
                    com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus.RUNNING,
                    com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus.COPYING,
                )
            ) return failure(DownloadFailureCode.INVALID_REQUEST, "当前任务不可删除")
            val output = repository.resolveDestinationForDeletion(taskId)
                ?: return failure(DownloadFailureCode.INVALID_REQUEST, "下载任务不存在")
            val destination = output.destinationUri?.let(Uri::parse)
            // 删除文件是唯一允许的破坏性路径；失败时授权和记录都保持，便于用户再次处理。
            // 目录任务若尚未产生最终子文档，必须只删记录，绝不能把 tree grant 当作文件删除。
            if (deleteFile && destination != null &&
                !DocumentsContract.deleteDocument(appContext.contentResolver, destination)
            ) {
                return failure(DownloadFailureCode.DESTINATION_WRITE, "目标文件未被删除，记录已保留")
            }
            val sharedDestination = repository.hasOtherDestination(taskId, output.grantUri)
            if (output.destinationMode == DownloadDestinationMode.DOCUMENT &&
                !sharedDestination && !releaseGrant(Uri.parse(output.grantUri))
            ) {
                return failure(DownloadFailureCode.DESTINATION_PERMISSION, "目标授权未释放，记录已保留")
            }
            val mutation = repository.deleteTerminalRecord(taskId)
                ?: return failure(DownloadFailureCode.INVALID_REQUEST, "当前任务不可删除")
            notifyChanged()
            return success(taskId, mutation.generation)
        } finally {
            DownloadTaskSideEffectLocks.release(lock)
        }
    }

    private fun resolveOutput(taskId: String): Bundle {
        // 目标 URI 仅在用户点击打开后瞬态返回，且 COMPLETED 与读授权缺一不可。
        // Bundle 不进入 Intent 持久 extras；界面负责立即构造只读 ACTION_VIEW。
        // Provider 不主动 grant 给外部应用，实际 FLAG_GRANT_READ_URI_PERMISSION 由 UI 添加。
        val output = repository.resolveCompletedOutput(taskId)
            ?: return failure(DownloadFailureCode.INVALID_REQUEST, "仅已完成任务可以打开")
        val destination = Uri.parse(requireNotNull(output.destinationUri))
        if (!hasPersistedGrant(Uri.parse(output.grantUri), requireRead = true)) {
            return failure(DownloadFailureCode.DESTINATION_PERMISSION, "目标文件读取授权已失效")
        }
        val summary = repository.summaries(taskId).first()
        return success(taskId, summary.generation).apply {
            putString(DownloadTaskContract.RESULT_DESTINATION_URI, output.destinationUri)
            putString(
                DownloadTaskContract.RESULT_DIRECTORY_URI,
                output.grantUri.takeIf { output.destinationMode == DownloadDestinationMode.TREE },
            )
            putString(
                DownloadTaskContract.RESULT_DISPLAY_PATH,
                output.displayPath(summary.displayName),
            )
            putString(DownloadTaskContract.RESULT_MIME_TYPE, output.mimeType)
        }
    }

    /** 目录任务使用当时选择的工作目录拼接文件名，单文档任务直接解析文档标识。 */
    private fun ResolvedOutput.displayPath(displayName: String): String = runCatching {
        if (destinationMode == DownloadDestinationMode.TREE) {
            val directory = Uri.parse(grantUri)
            DownloadDisplayPathPolicy.fromWorkingDirectory(
                directory.authority,
                DocumentsContract.getTreeDocumentId(directory),
                displayName,
            )
        } else {
            DownloadDisplayPathPolicy.fromDocument(
                destinationUri?.let(Uri::parse)?.authority,
                DocumentsContract.getDocumentId(Uri.parse(requireNotNull(destinationUri))),
                displayName,
            )
        }
    }.getOrDefault(displayName)

    private fun validateDestination(uri: Uri, resultFlags: Int) {
        // 接受单文档或用户显式选择并长期授权的目录树，不接受 file URI。
        // Intent flags 和系统 persistedUriPermissions 必须同时证明长期写授权。
        // URI 字符长度受限后才进入任务库，避免 Binder/SQLite 接受无界输入。
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank()) { "目标文件 URI 无效" }
        require(uri.toString().length <= MAX_DESTINATION_LENGTH) { "目标文件 URI 过长" }
        val required = Intent.FLAG_GRANT_WRITE_URI_PERMISSION or Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION
        require(resultFlags and required == required) { "目标文件缺少持久写入授权" }
        if (!hasPersistedGrant(uri, requireRead = false)) throw SecurityException("目标文件持久授权不存在")
    }

    private fun hasPersistedGrant(uri: Uri, requireRead: Boolean): Boolean =
        // 目录模式比较 tree grant 本身；最终子文档仍只通过该授权打开。
        appContext.contentResolver.persistedUriPermissions.any { permission ->
            permission.uri == uri && permission.isWritePermission && (!requireRead || permission.isReadPermission)
        }

    private fun releaseGrant(uri: Uri): Boolean {
        // 系统 grant 无引用计数；调用前仓储必须确认没有其他任务引用相同目标。
        // 仅释放实际持有的 read/write 位，空授权视为已完成清理。
        // release 失败不硬删记录，使用户仍可看到并再次处理授权异常。
        val permission = appContext.contentResolver.persistedUriPermissions.firstOrNull { it.uri == uri } ?: return true
        var flags = 0
        if (permission.isReadPermission) flags = flags or Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (permission.isWritePermission) flags = flags or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
        return runCatching { appContext.contentResolver.releasePersistableUriPermission(uri, flags) }.isSuccess
    }

    private fun scheduleBound(taskId: String, generation: Long, expectedWorkId: String?): Boolean {
        // task 锁覆盖 bind→enqueue，防止并发 reconcile 在 WorkManager 看见请求前替换绑定。
        val lock = DownloadTaskSideEffectLocks.tryAcquire(taskId, 2) ?: return false
        try {
            return scheduleBoundWhileLocked(taskId, generation, expectedWorkId)
        } finally {
            DownloadTaskSideEffectLocks.release(lock)
        }
    }

    private fun scheduleBoundWhileLocked(taskId: String, generation: Long, expectedWorkId: String?): Boolean {
        // 调用方已持有 task lease，本方法不得再次查询 WorkInfo 或释放外部锁。
        val prepared = scheduler.prepare(taskId, repository.wifiOnly(taskId))
        if (!repository.bindWork(taskId, generation, expectedWorkId, prepared.workId)) return false
        return try {
            scheduler.enqueue(prepared)
            true
        } catch (error: Exception) {
            // 仅按刚赢得的 workId 失败；另一个调度者已接管时不能按 generation 误伤。
            repository.failQueuedWork(taskId, prepared.workId, DownloadFailureCode.INTERNAL)
            throw error
        }
    }

    private fun reconcileQueued() {
        // 未绑定或 Work 已终结的 QUEUED 被重新准备；查询超时不会误替换活跃 Work。
        // 重调度失败转 FAILED，避免每次 query 形成无界重试风暴。
        // WorkInfo 使用一次批量读取，100 个队列项不会线性累计 Binder 阻塞上限。
        val queued = repository.queuedMutations()
        // 先非阻塞取得各 task 锁，再做一次 WorkInfo 查询；持锁期间 bind→enqueue 不会产生快照竞态。
        val locked = mutableListOf<Pair<com.leapsea.aibrowser.data.download.tasks.TaskMutation, com.leapsea.aibrowser.data.download.tasks.DownloadTaskLockLease>>()
        try {
            // 获取本身也可能被线程中断，放进 finally 边界保证此前已取得的 lease 必定释放。
            queued.forEach { task ->
                DownloadTaskSideEffectLocks.tryAcquire(task.taskId, 0)?.let { locked += task to it }
            }
            val staleWorkIds = scheduler.missingOrFinished(locked.mapNotNull { it.first.workId }.toSet())
            locked.forEach { (task, _) ->
                if (task.workId != null && task.workId !in staleWorkIds) return@forEach
                runCatching { scheduleBoundWhileLocked(task.taskId, task.generation, task.workId) }
            }
        } finally {
            locked.forEach { (_, lease) -> DownloadTaskSideEffectLocks.release(lease) }
        }
    }

    private fun sanitizeDisplayName(raw: String?): String {
        // 展示名可以明文落库，但控制字符和超长 Unicode 输入会破坏 Cursor/UI 合同。
        return DownloadDisplayNamePolicy.requireSafe(raw)
    }

    private fun sanitizeMime(raw: String?): String? {
        // MIME 仅接受受限 token/token 形式，不允许参数、换行或响应头注入。
        val value = raw?.trim()?.takeIf(String::isNotEmpty) ?: return null
        require(value.length <= MAX_MIME_LENGTH && MIME.matches(value)) { "MIME 类型无效" }
        return value
    }

    private fun requireTask(extras: Bundle?): String = requireNotNull(extras?.getString(DownloadTaskContract.EXTRA_TASK_ID)) {
        "缺少任务标识"
    }.also(::requireTaskId)

    private fun requireTaskId(taskId: String) {
        // UUID 语法验证同时保证任务标识不能成为路径、SQL 或 Work 名称注入载体。
        require(runCatching { java.util.UUID.fromString(taskId) }.isSuccess) { "任务标识无效" }
    }

    private fun enforceSameUid() {
        // exported=false 是清单边界；显式 UID 检查为错误合并或未来配置漂移提供第二道门。
        if (Binder.getCallingUid() != appContext.applicationInfo.uid) throw SecurityException("调用方无权访问下载任务")
    }

    private fun notifyChanged() {
        // 通知固定集合 URI，不把 taskId、状态或文件名拼进广播式可观察事件。
        appContext.contentResolver.notifyChange(DownloadTaskUris.tasks(appContext.packageName), null)
    }

    override fun getType(uri: Uri): String = when (matcher.match(uri)) {
        // MIME vendor 类型仅描述集合/单项，不拼接 taskId 或展示字段。
        MATCH_TASKS -> "vnd.android.cursor.dir/vnd.$authority.download-task"
        MATCH_TASK -> "vnd.android.cursor.item/vnd.$authority.download-task"
        else -> throw IllegalArgumentException("下载任务 URI 无效")
    }

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("请使用 call")

    // 标准 CRUD 写入口全部关闭，防止绕过命令级状态机与 SAF 授权检查。
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("请使用 call")

    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int =
        throw UnsupportedOperationException("请使用 call")

    private fun success(taskId: String, generation: Long): Bundle = Bundle().apply {
        // 成功结果只返回非敏感任务身份；resolve_output 是唯一受控例外。
        putBoolean(DownloadTaskContract.RESULT_OK, true)
        putString(DownloadTaskContract.RESULT_TASK_ID, taskId)
        putLong(DownloadTaskContract.RESULT_GENERATION, generation)
    }

    private fun failure(code: String, message: String): Bundle = Bundle().apply {
        // message 是本地固定文案，不得替换为捕获异常的 toString/message。
        putBoolean(DownloadTaskContract.RESULT_OK, false)
        putString(DownloadTaskContract.RESULT_ERROR_CODE, code)
        putString(DownloadTaskContract.RESULT_ERROR_MESSAGE, message)
    }

    private fun DownloadTaskSummary.value(column: String): Any? = when (column) {
        // MatrixCursor 映射集中维护列 ABI，未知列必须失败而不是返回敏感字段。
        DownloadTaskContract.COLUMN_TASK_ID -> taskId
        DownloadTaskContract.COLUMN_STATUS -> status.name
        DownloadTaskContract.COLUMN_DISPLAY_NAME -> displayName
        DownloadTaskContract.COLUMN_MIME_TYPE -> mimeType
        DownloadTaskContract.COLUMN_BYTES_DOWNLOADED -> bytesDownloaded
        DownloadTaskContract.COLUMN_TOTAL_BYTES -> totalBytes
        DownloadTaskContract.COLUMN_CREATED_AT -> createdAt
        DownloadTaskContract.COLUMN_UPDATED_AT -> updatedAt
        DownloadTaskContract.COLUMN_FAILURE_CODE -> failureCode
        DownloadTaskContract.COLUMN_PARTIAL_POSSIBLE -> if (partialPossible) 1 else 0
        DownloadTaskContract.COLUMN_GENERATION -> generation
        DownloadTaskContract.COLUMN_BYTES_PER_SECOND -> DownloadRuntimeProgress.snapshot(taskId)?.bytesPerSecond ?: 0L
        DownloadTaskContract.COLUMN_ETA_SECONDS -> DownloadRuntimeProgress.snapshot(taskId)?.etaSeconds ?: -1L
        DownloadTaskContract.COLUMN_SEGMENT_BYTES -> DownloadRuntimeProgress.snapshot(taskId)?.segmentBytes
            ?.joinToString(",").orEmpty()
        DownloadTaskContract.COLUMN_ACTIVE_CONNECTIONS -> DownloadRuntimeProgress.snapshot(taskId)?.activeConnections ?: 0
        DownloadTaskContract.COLUMN_DOWNLOAD_MODE -> DownloadRuntimeProgress.snapshot(taskId)?.mode
        else -> throw IllegalArgumentException("查询列无效")
    }

    private companion object {
        // UriMatcher 数值仅进程内使用，不属于跨进程合同。
        const val MATCH_TASKS = 1
        const val MATCH_TASK = 2
        const val MAX_DESTINATION_LENGTH = 8_192
        const val MAX_MIME_LENGTH = 256
        val MIME = Regex("[A-Za-z0-9!#$&^_.+-]+/[A-Za-z0-9!#$&^_.+-]+")
        // MIME 正则排除分号参数与空白，避免 ACTION_VIEW 类型被文本注入混淆。
    }
}
