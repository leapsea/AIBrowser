package com.leapsea.aibrowser.core

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** 诊断日志存储：追加、轮转上限与多进程分文件。 */
class RollingDiagnosticLogStoreTest {
    @Test
    // 同一进程的多次追加写入同一个活动文件。
    fun `appends more than one entry to active file`() {
        val directory = Files.createTempDirectory("diagnostic-log-test").toFile()
        try {
            // 每个用例使用独立临时目录，结束时删除。
            val store = RollingDiagnosticLogStore(directory)
            store.append("INFO", "first entry")
            store.append("INFO", "second entry")

            // 未达到轮转阈值时只有一个文件。
            val activeContent = store.snapshot().single().content.toString(Charsets.UTF_8)
            assertTrue(activeContent.contains("first entry"))
            assertTrue(activeContent.contains("second entry"))
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `each process writes its own files and snapshot collects all`() {
        // 进程内锁无法跨进程互斥，因此各进程独立轮转，导出时统一汇总。
        val directory = Files.createTempDirectory("diagnostic-log-process-test").toFile()
        try {
            // 主进程使用旧文件名 app.log，升级后旧日志仍可导出。
            val main = RollingDiagnosticLogStore(directory)
            val web = RollingDiagnosticLogStore(directory, ":web")
            main.append("INFO", "from main")
            web.append("INFO", "from web")
            // 任一进程导出时都能看到所有进程的文件，按文件名排序。
            val names = main.snapshot().map { it.name }
            assertEquals(listOf("app-web.log", "app.log"), names)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun `keeps file count and each file size bounded after rotation`() {
        val directory = Files.createTempDirectory("diagnostic-log-rotation-test").toFile()
        try {
            val store = RollingDiagnosticLogStore(directory)
            // 约 840 KB 的写入会触发多次轮转，验证文件数与单文件大小上限。
            repeat(210) { store.append("INFO", "x".repeat(4_096)) }

            // 最多保留 3 个文件，每个不超过 256 KB。
            val files = store.snapshot()
            assertEquals(3, files.size)
            assertTrue(files.all { it.content.size <= 256 * 1024 })
        } finally {
            directory.deleteRecursively()
        }
    }
}
