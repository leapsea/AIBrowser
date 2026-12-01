package com.leapsea.aibrowser.data.download.tasks

import android.content.ComponentName
import android.content.pm.PackageManager
import android.os.Build
import androidx.test.platform.app.InstrumentationRegistry
import com.leapsea.aibrowser.domain.download.tasks.CreateDownloadTask
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskStatus
import com.leapsea.aibrowser.domain.download.tasks.DownloadDestinationMode
import com.leapsea.aibrowser.provider.DownloadTaskProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.UUID

class SQLiteDownloadTaskRepositoryInstrumentationTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val databaseName = "download_tasks_test_${UUID.randomUUID()}.db"
    private val helper = DownloadTaskDatabase(context, databaseName)
    private val repository = SQLiteDownloadTaskRepository(helper, clock = { 1_000L })

    @After
    fun cleanup() {
        helper.close()
        context.deleteDatabase(databaseName)
    }

    @Test
    fun createsCompleteVersionOneTaskSchema() {
        // UUID 临时库名保证测试不打开真实 download_tasks.db。
        val db = helper.writableDatabase
        assertEquals(1, db.version)

        val columns = db.rawQuery("PRAGMA table_info(download_tasks)", null).use { cursor ->
            buildMap {
                val nameIndex = cursor.getColumnIndexOrThrow("name")
                val notNullIndex = cursor.getColumnIndexOrThrow("notnull")
                while (cursor.moveToNext()) put(cursor.getString(nameIndex), cursor.getInt(notNullIndex) == 1)
            }
        }
        assertEquals(
            setOf(
                "task_id", "url", "destination_uri", "output_uri", "destination_mode", "request_headers",
                "parallel_connections", "wifi_only", "overwrite_existing", "display_name", "mime_type",
                "status", "bytes_downloaded", "total_bytes", "created_at", "updated_at", "failure_code",
                "partial_possible", "generation", "run_token", "work_id",
            ),
            columns.keys,
        )
        assertEquals(true, columns.getValue("url"))
        assertEquals(true, columns.getValue("destination_uri"))

        // 读取实际连接配置，防止 PRAGMA 只通过编译却在 Android 运行时失效。
        assertEquals("wal", db.rawQuery("PRAGMA journal_mode", null).use { it.moveToFirst(); it.getString(0).lowercase() })
        assertEquals(1, db.rawQuery("PRAGMA synchronous", null).use { it.moveToFirst(); it.getInt(0) })
        val busyTimeout = db.rawQuery("PRAGMA busy_timeout", null).use { it.moveToFirst(); it.getInt(0) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) assertEquals(5_000, busyTimeout) else assertTrue(busyTimeout > 0)
    }

    @Test
    fun newTasksPersistCompletePlainPayload() {
        val urlMarker = "https://example.com/private-marker-${UUID.randomUUID()}?token=secret"
        val destinationMarker = "content://documents/private-marker-${UUID.randomUUID()}"
        val created = repository.create(command(urlMarker, destinationMarker))

        helper.readableDatabase.query(
            "download_tasks",
            arrayOf("url", "destination_uri"),
            "task_id=?",
            arrayOf(created.taskId),
            null,
            null,
            null,
        ).use { cursor ->
            assertTrue(cursor.moveToFirst())
            assertEquals(urlMarker, cursor.getString(0))
            assertEquals(destinationMarker, cursor.getString(1))
        }
    }

    @Test
    fun generationAndRunTokenRejectLateWorkerWrite() {
        // Work UUID 先绑定再 claim，模拟 Provider 的 prepare→bind→enqueue 顺序。
        val created = repository.create(command("https://example.com/file", "content://documents/output"))
        val workId = UUID.randomUUID().toString()
        assertTrue(repository.bindWork(created.taskId, created.generation, expectedWorkId = null, newWorkId = workId))
        assertNotNull(repository.claim(created.taskId, workId, "old-run"))
        assertTrue(repository.progress(created.taskId, created.generation, "old-run", 10L, 100L))

        val cancelled = requireNotNull(repository.cancel(created.taskId))
        assertEquals(created.generation + 1L, cancelled.generation)
        assertFalse(repository.progress(created.taskId, created.generation, "old-run", 50L, 100L))
        assertFalse(repository.fail(created.taskId, created.generation, "old-run", "HTTP", false))
        // 两种旧写路径都带 generation+token，不能只保护进度而遗漏终态。

        val summary = repository.summaries(created.taskId).single()
        assertEquals(DownloadTaskStatus.CANCELLED, summary.status)
        assertEquals(cancelled.generation, summary.generation)
        // 旧 progress/fail 均失败后，终态和新 generation 必须保持不变。
    }

    @Test
    fun workBindingUsesExpectedIdCompareAndSet() {
        val created = repository.create(command("https://example.com/cas", "content://documents/cas"))
        val first = UUID.randomUUID().toString()
        val second = UUID.randomUUID().toString()
        val third = UUID.randomUUID().toString()

        // 两个未绑定调度者只有第一个成功；替换又必须明确携带当前旧 workId。
        assertTrue(repository.bindWork(created.taskId, created.generation, null, first))
        assertFalse(repository.bindWork(created.taskId, created.generation, null, second))
        assertFalse(repository.bindWork(created.taskId, created.generation, second, third))
        assertTrue(repository.bindWork(created.taskId, created.generation, first, third))
        // 最终只有绑定胜者 UUID 能 claim，失败调度者不能凭 taskId 运行。
        assertNotNull(repository.claim(created.taskId, third, "winner"))
    }

    @Test
    fun engineParametersAndHeadersRoundTripInsidePlainTaskColumns() {
        // Header 与线程参数必须随同一 taskId 从基线列读取。
        val created = repository.create(
            CreateDownloadTask(
                canonicalUrl = "https://example.com/engine.bin",
                destinationUri = "content://documents/tree-downloads",
                displayName = "engine.bin",
                mimeType = "application/octet-stream",
                destinationMode = DownloadDestinationMode.TREE,
                parallelConnections = 8,
                wifiOnly = true,
                overwriteExisting = true,
                requestHeaders = mapOf("Cookie" to "session=one", "Authorization" to "Bearer one"),
            ),
        )
        val workId = UUID.randomUUID().toString()
        assertTrue(repository.bindWork(created.taskId, created.generation, null, workId))
        val payload = requireNotNull(repository.claim(created.taskId, workId, "engine-run"))

        assertEquals(8, payload.parallelConnections)
        assertTrue(payload.wifiOnly)
        assertTrue(payload.overwriteExisting)
        assertEquals("session=one", payload.requestHeaders["Cookie"])
        assertEquals("Bearer one", payload.requestHeaders["Authorization"])
        assertEquals(DownloadDestinationMode.TREE, payload.destination.mode)
        assertEquals("content://documents/tree-downloads", payload.destination.grantUri)
        assertEquals(null, payload.destination.outputUri)
        assertEquals(1, helper.readableDatabase.version)
    }

    @Test
    fun processRestartRequeuesPrivateDownloadButDoesNotReplayExternalCopy() {
        // RUNNING 只写私有临时内容，重启允许从头重新下载。
        val running = repository.create(command("https://example.com/running", "content://documents/running"))
        // COPYING 表示可能已经打开并截断外部文档，不能自动重放。
        val copying = repository.create(command("https://example.com/copying", "content://documents/copying"))
        // 未开始任务作为对照，恢复过程不能改变正常排队项。
        val queued = repository.create(command("https://example.com/queued", "content://documents/queued"))
        // 绑定真实 workId 后取得运行令牌，覆盖仓储真实 CAS 路径。
        for (task in listOf(running, copying)) {
            assertTrue(repository.bindWork(task.taskId, task.generation, null, task.taskId))
            assertNotNull(repository.claim(task.taskId, task.taskId, "previous-process"))
        }
        assertTrue(repository.beginCopy(copying.taskId, copying.generation, "previous-process", 100L))
        // 重开同一临时库模拟进程内存丢失，不触碰用户的真实任务和文档。
        helper.close()
        DownloadTaskDatabase(context, databaseName).use { reopened ->
            val restored = SQLiteDownloadTaskRepository(reopened)
            // 恢复仅在仓储发布前执行；测试没有与新 Worker 并发调用它。
            restored.recoverInterruptedRuns()
            assertEquals(DownloadTaskStatus.QUEUED, restored.summaries(running.taskId).single().status)
            assertEquals(DownloadTaskStatus.QUEUED, restored.summaries(queued.taskId).single().status)
            // 写文档中断按失败展示，同时保留部分文件风险信息。
            val interruptedCopy = restored.summaries(copying.taskId).single()
            assertEquals(DownloadTaskStatus.FAILED, interruptedCopy.status)
            assertTrue(interruptedCopy.partialPossible)
            // 上个进程的成功回调不能覆盖当前失败状态。
            assertFalse(restored.complete(copying.taskId, copying.generation, "previous-process", 100L))
            // 同一 WorkManager UUID 可以取得新租约，但旧 runToken 必须永久失效。
            assertNotNull(restored.claim(running.taskId, running.taskId, "new-process"))
            assertFalse(restored.progress(running.taskId, running.generation, "previous-process", 1L, 100L))
        }
    }

    @Test
    fun providerIsNonExportedAndRunsInDefaultProcess() {
        // 从安装后的 PackageManager 读取合并清单，而不是只断言源码 XML 文本。
        val info = context.packageManager.getProviderInfo(
            ComponentName(context, DownloadTaskProvider::class.java),
            PackageManager.ComponentInfoFlags.of(0),
        )

        assertFalse(info.exported)
        // 默认进程由 application package 标识，不能落到承载 WebView 的 :web 进程。
        assertEquals(context.packageName, info.processName)
        assertEquals(context.packageName + ".download-tasks", info.authority)
        // authority 含实际 applicationId，debug/release 变体不会依赖硬编码包名。
    }

    private fun command(url: String, destination: String) = CreateDownloadTask(
        // 测试辅助命令只向仓储传入已规范化的 HTTPS 与受控 content URI。
        canonicalUrl = url,
        destinationUri = destination,
        displayName = "test.bin",
        mimeType = "application/octet-stream",
    )

}
