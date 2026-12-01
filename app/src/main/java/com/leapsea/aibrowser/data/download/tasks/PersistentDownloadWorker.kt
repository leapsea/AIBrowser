package com.leapsea.aibrowser.data.download.tasks

import android.content.Context
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.leapsea.aibrowser.domain.download.tasks.DownloadFailureCode
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus
import com.leapsea.aibrowser.domain.download.tasks.DownloadDestinationMode
import com.leapsea.aibrowser.domain.download.tasks.DownloadDestinationPayload
import com.leapsea.aibrowser.data.download.SharedPreferencesDownloadSettingsRepository
import java.io.File
import java.io.FileInputStream
import java.util.UUID

/**
 * 普通、非前台 Worker。系统可能延迟或停止它；generation/runToken CAS 保证旧运行不会
 * 覆盖取消或重试结果。进程内信号量把全局活动下载限制为 2，低于硬上限 4。
 */
internal class PersistentDownloadWorker(
    appContext: Context,
    params: WorkerParameters,
) : Worker(appContext, params) {
    private val contentResolver get() = applicationContext.contentResolver
    @Volatile private var activeTaskId: String? = null
    @Volatile private var activeGeneration: Long? = null
    @Volatile private var activeRunToken: String? = null
    @Volatile private var activeEngine: PersistentDownloadEngine? = null
    // 运行身份和引擎仅供 onStopped 取消或恢复，不承载 URL、URI 或显示元数据。
    // 字段在 finally 清空，已经结束的 Worker 不会被迟到 onStopped 重新回队。

    /**
     * Work Data 只读取 taskId，generation 与任务载荷都从已绑定 workId 的仓储取得。
     * 全局信号量限制并发任务为 2，任务锁防止同一 SAF 目标的两代 Worker 并写。
     * 网络瞬态错误最多运行 3 次，永久策略/大小/权限错误立即进入 FAILED。
     * 任务载荷读取失败按 workId 转内部失败，不能留下占队列的 RUNNING 行。
     * finally 始终清理本代 part、锁与信号量，提前 return 也不会泄漏许可。
     */
    override fun doWork(): Result {
        val taskId = inputData.getString(INPUT_TASK_ID) ?: return Result.failure()
        val settings = SharedPreferencesDownloadSettingsRepository(applicationContext).load()
        val concurrencyLease = DownloadConcurrencyGate(applicationContext)
            .tryAcquire(settings.maxConcurrentDownloads) ?: return Result.retry()
        val sideEffectLock = DownloadTaskSideEffectLocks.tryAcquire(taskId, 30)
            ?: run { concurrencyLease.close(); return Result.retry() }
        val repository = DownloadTaskRuntime.repository(applicationContext)
        val runToken = UUID.randomUUID().toString()
        var claimedGeneration: Long? = null
        var claimedEngine: PersistentDownloadEngine? = null
        // 终态通知只需要用户可见文件名；claim 前失败时没有名称，也就不发通知。
        var claimedDisplayName: String? = null
        return try {
            val payload = try { repository.claim(taskId, id.toString(), runToken) } catch (_: Exception) {
                repository.failQueuedWork(taskId, id.toString(), DownloadFailureCode.INTERNAL)
                notifyChanged()
                null
            } ?: return Result.success()
            val generation = payload.generation
            claimedGeneration = generation
            claimedDisplayName = payload.displayName
            activeTaskId = taskId
            activeGeneration = generation
            activeRunToken = runToken
            val part = partFile(taskId, generation)
            val engine = PersistentDownloadEngine(
                configuredConnections = payload.parallelConnections,
            )
            claimedEngine = engine
            activeEngine = engine
            DownloadTaskRuntime.registerActive(taskId, engine)
            // 取消可能发生在 claim 与注册之间；复验代际后才允许启动网络请求。
            if (!repository.isCurrentWorker(taskId, generation, runToken, DownloadTaskStatus.RUNNING)) engine.cancel()
            val result = engine.download(
                rawUrl = payload.canonicalUrl,
                destination = part,
                isCancelled = { isStopped },
                requestHeaders = payload.requestHeaders,
                onProgress = { bytes, total -> repository.progress(taskId, generation, runToken, bytes, total) },
                onDetailedProgress = { progress ->
                    DownloadRuntimeProgress.publish(taskId, progress)
                    notifyChanged()
                },
            )
            if (!repository.beginCopy(taskId, generation, runToken, result.bytes)) return Result.success()
            when (payload.destination.mode) {
                DownloadDestinationMode.DOCUMENT -> copyVerifiedPart(
                    part,
                    Uri.parse(payload.destination.grantUri),
                    repository,
                    taskId,
                    generation,
                    runToken,
                )
                DownloadDestinationMode.TREE -> {
                    val output = copyVerifiedPartToTree(
                        part = part,
                        destination = payload.destination,
                        displayName = payload.displayName,
                        mimeType = payload.mimeType,
                        overwrite = payload.overwriteExisting,
                        repository = repository,
                        taskId = taskId,
                        generation = generation,
                        runToken = runToken,
                    )
                    if (!repository.recordTreeOutput(taskId, generation, runToken, output)) {
                        // 取消可能落在 rename 与 URI 落库之间；此时精确删除刚提交的子文档，
                        // 避免目录中留下任务记录无法再定位的孤儿文件。
                        output.outputUri?.let { uri ->
                            runCatching { DocumentsContract.deleteDocument(contentResolver, Uri.parse(uri)) }
                        }
                        return Result.success()
                    }
                }
            }
            if (!repository.complete(taskId, generation, runToken, result.bytes)) return Result.success()
            part.delete()
            notifyChanged()
            DownloadResultNotifier.notifyCompleted(applicationContext, taskId, payload.displayName)
            Result.success()
        } catch (_: DownloadStoppedException) {
            retryStopped(repository, taskId, claimedGeneration, runToken)
        } catch (error: PersistentDownloadException) {
            val generation = claimedGeneration ?: return Result.success()
            if (isStopped) retryStopped(repository, taskId, claimedGeneration, runToken) else if (error.retryable && canRetry()) {
                if (repository.requeue(taskId, generation, runToken)) Result.retry() else Result.success()
            } else {
                // 失败写入被取消/重试的 CAS 拒绝时不发通知，避免提示一个已不存在的失败。
                val failed = repository.fail(taskId, generation, runToken, error.failureCode, isCopying(taskId))
                notifyChanged()
                if (failed) claimedDisplayName?.let { DownloadResultNotifier.notifyFailed(applicationContext, taskId, it) }
                Result.failure()
            }
        } catch (_: SecurityException) {
            val generation = claimedGeneration ?: return Result.success()
            if (isStopped) retryStopped(repository, taskId, claimedGeneration, runToken) else {
                // 失败写入被取消/重试的 CAS 拒绝时不发通知，避免提示一个已不存在的失败。
                val failed = repository.fail(taskId, generation, runToken, DownloadFailureCode.DESTINATION_PERMISSION, true)
                notifyChanged()
                if (failed) claimedDisplayName?.let { DownloadResultNotifier.notifyFailed(applicationContext, taskId, it) }
                Result.failure()
            }
        } catch (_: Exception) {
            val generation = claimedGeneration ?: return Result.success()
            if (isStopped) retryStopped(repository, taskId, claimedGeneration, runToken) else {
                // 未分类的复制错误同样不得删除 SAF URI；COPYING 已先标记 PARTIAL_POSSIBLE。
                // 失败写入被取消/重试的 CAS 拒绝时不发通知，避免提示一个已不存在的失败。
                val failed = repository.fail(taskId, generation, runToken, DownloadFailureCode.DESTINATION_WRITE, true)
                notifyChanged()
                if (failed) claimedDisplayName?.let { DownloadResultNotifier.notifyFailed(applicationContext, taskId, it) }
                Result.failure()
            }
        } finally {
            claimedEngine?.let { DownloadTaskRuntime.unregisterActive(taskId, it) }
            activeEngine = null
            claimedGeneration?.let { partFile(taskId, it).delete() }
            activeTaskId = null
            activeGeneration = null
            activeRunToken = null
            DownloadRuntimeProgress.clear(taskId)
            DownloadTaskSideEffectLocks.release(sideEffectLock)
            concurrencyLease.close()
        }
    }

    override fun onStopped() {
        // 阻塞中的网络/Provider 可能来不及回到 doWork catch；此处保证系统停止不会留下 RUNNING。
        activeEngine?.cancel()
        // 三个 volatile 字段在 claim 后一起发布，空值表示尚未产生可恢复的业务运行。
        // 达到上限后失败仍使用 token CAS，用户已取消的新 generation 不受影响。
        val taskId = activeTaskId
        val generation = activeGeneration
        val token = activeRunToken
        if (taskId != null && generation != null && token != null) {
            val repository = DownloadTaskRuntime.repository(applicationContext)
            if (runAttemptCount + 1 < MAX_ATTEMPTS) {
                repository.requeue(taskId, generation, token)
            } else {
                repository.fail(taskId, generation, token, DownloadFailureCode.INTERNAL, isCopying(taskId))
            }
            notifyChanged()
        }
        super.onStopped()
    }

    /**
     * SAF 写入只发生在私有 part 已校验完整之后，并使用 rwt 明确截断旧内容。
     * 打开前和每块写入前都复验 generation/runToken；取消后不继续副作用。
     * flush + fsync 成功后才允许仓储转换为 COMPLETED。
     * 目标 Provider 若不支持明确截断模式会失败关闭，不降级为语义不确定的 w。
     * 本方法从不删除 URI；部分写入由仓储标记并交给用户显式决定。
     */
    private fun copyVerifiedPart(
        part: File,
        destination: Uri,
        repository: SQLiteDownloadTaskRepository,
        taskId: String,
        generation: Long,
        runToken: String,
    ) {
        if (!repository.isCurrentWorker(taskId, generation, runToken, DownloadTaskStatus.COPYING)) throw DownloadStoppedException()
        // "rwt" 明确要求截断，避免较短重试留下旧文件尾部；不支持该模式即安全失败。
        val descriptor = applicationContext.contentResolver.openFileDescriptor(destination, "rwt")
            ?: throw java.io.IOException("目标文档不可写")
        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
            FileInputStream(part).use { input ->
                val buffer = ByteArray(COPY_BUFFER_SIZE)
                while (true) {
                    if (isStopped || !repository.isCurrentWorker(taskId, generation, runToken, DownloadTaskStatus.COPYING)) {
                        throw DownloadStoppedException()
                    }
                    val count = input.read(buffer)
                    if (count < 0) break
                    output.write(buffer, 0, count)
                }
            }
            output.flush()
            output.fd.sync()
        }
    }

    /**
     * 目录授权下先写隐藏式临时文档，再按覆盖/自动编号策略提交最终名称。任务库只在
     * 完成写入后记录最终子文档 URI，取消和失败不会把目录本身误当成可打开文件。
     */
    private fun copyVerifiedPartToTree(
        part: File,
        destination: DownloadDestinationPayload,
        displayName: String,
        mimeType: String?,
        overwrite: Boolean,
        repository: SQLiteDownloadTaskRepository,
        taskId: String,
        generation: Long,
        runToken: String,
    ): DownloadDestinationPayload {
        val tree = Uri.parse(destination.grantUri)
        val rootId = DocumentsContract.getTreeDocumentId(tree)
        val root = DocumentsContract.buildDocumentUriUsingTree(tree, rootId)
        val safeName = DownloadDisplayNamePolicy.requireSafe(displayName)
        // 目录只枚举一次，同名判断、临时文件清理与新名称选择共用同一份快照。
        val children = DownloadTreeDocumentLookup.listChildren(contentResolver, tree, rootId)
        val existing = children[safeName]
        val finalName = if (existing == null || overwrite) {
            safeName
        } else {
            DownloadTreeDocumentLookup.uniqueName(children.keys, safeName)
        }
        val temporaryName = ".aibrowser-$taskId.partial"
        children[temporaryName]?.let { runCatching { DocumentsContract.deleteDocument(contentResolver, it) } }
        val temporary = DocumentsContract.createDocument(
            contentResolver,
            root,
            mimeType ?: "application/octet-stream",
            temporaryName,
        ) ?: throw java.io.IOException("无法在下载目录创建临时文件")
        try {
            copyVerifiedPart(part, temporary, repository, taskId, generation, runToken)
            if (overwrite && existing != null &&
                !DocumentsContract.deleteDocument(contentResolver, existing)
            ) throw java.io.IOException("无法覆盖同名文件")
            val renamed = DocumentsContract.renameDocument(contentResolver, temporary, finalName)
                ?: throw java.io.IOException("无法提交下载文件")
            return destination.copy(outputUri = renamed.toString())
        } catch (error: Throwable) {
            runCatching { DocumentsContract.deleteDocument(contentResolver, temporary) }
            throw error
        }
    }

    /**
     * 错误分类需要知道是否已经打开过 SAF；只有 COPYING 才标记 partialPossible。
     * 查询只读取摘要状态，不读取 URL 或目标 URI。
     * 取消已提升 generation 时可能读到 CANCELLED，后续 fail CAS 会自然失败。
     */
    private fun isCopying(taskId: String): Boolean = DownloadTaskRuntime.repository(applicationContext)
        .summaries(taskId)
        .firstOrNull()
        ?.status == DownloadTaskStatus.COPYING

    /**
     * 系统停止在同代下回队，用户取消因 generation 已提升而自然失败关闭。
     * 达到尝试上限后转永久失败，防止系统约束反复造成无限业务重试。
     * 回队保留同一 workId，WorkManager 的同一个请求可在退避后重新 claim。
     */
    private fun retryStopped(
        repository: SQLiteDownloadTaskRepository,
        taskId: String,
        generation: Long?,
        runToken: String,
    ): Result {
        generation ?: return Result.success()
        // 仅同代系统停止可回队；用户取消已提升 generation，旧 CAS 会失败且不再重试。
        val requeued = repository.requeue(taskId, generation, runToken)
        notifyChanged()
        if (!requeued) return Result.success()
        if (canRetry()) return Result.retry()
        repository.failQueuedWork(taskId, id.toString(), DownloadFailureCode.INTERNAL)
        return Result.failure()
    }

    /** runAttemptCount 从零开始，因此第三次运行不再返回 Result.retry。 */
    private fun canRetry(): Boolean = runAttemptCount + 1 < MAX_ATTEMPTS

    /**
     * part 路径只含应用 cache 目录、UUID taskId 和正 generation。
     * 用户 URL、文件名和目标 URI 不参与文件系统路径，也不会残留在目录项。
     * 不使用外部缓存或共享存储，其他应用无法观察下载中的内容。
     */
    private fun partFile(taskId: String, generation: Long): File {
        val root = File(applicationContext.cacheDir, "persistent_download_parts")
        root.mkdirs()
        // taskId 来源为 UUID，generation 为正整数，不包含用户可控路径片段。
        return File(root, "$taskId-$generation.part")
    }

    /** ContentObserver 只收到固定集合 URI，不暴露任务内容。 */
    private fun notifyChanged() {
        applicationContext.contentResolver.notifyChange(
            DownloadTaskUris.tasks(applicationContext.packageName),
            null,
        )
    }

    companion object {
        const val INPUT_TASK_ID = "task_id"
        private const val MAX_ATTEMPTS = 3
        private const val COPY_BUFFER_SIZE = 64 * 1024
    }
}
