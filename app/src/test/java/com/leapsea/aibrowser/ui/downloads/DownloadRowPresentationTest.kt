package com.leapsea.aibrowser.ui.downloads

import com.leapsea.aibrowser.R
import com.leapsea.aibrowser.domain.download.tasks.DownloadFailureCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

/** 下载行展示策略：文件类别、单位格式化、结束事件识别与失败原因映射。 */
class DownloadRowPresentationTest {
    @Test
    fun `file type prefers extension and falls back to mime`() {
        // 扩展名大小写不敏感，APK 优先级最高，确保安装包始终使用专属图标。
        assertEquals(DownloadFileType.APK, DownloadFileType.classify("app.APK", null))
        assertEquals(DownloadFileType.IMAGE, DownloadFileType.classify("photo.webp", "application/octet-stream"))
        assertEquals(DownloadFileType.ARCHIVE, DownloadFileType.classify("bundle.tar.gz", null))
        assertEquals(DownloadFileType.DOCUMENT, DownloadFileType.classify("report.pdf", null))
        // 扩展名缺失时才使用 MIME 判断。
        assertEquals(DownloadFileType.VIDEO, DownloadFileType.classify("stream", "video/mp4"))
        assertEquals(DownloadFileType.AUDIO, DownloadFileType.classify("track", "audio/mpeg"))
        // 无法识别的二进制文件归入通用类别，不做内容嗅探。
        assertEquals(DownloadFileType.OTHER, DownloadFileType.classify("100Mb.dat", "application/octet-stream"))
    }

    @Test
    fun `bytes and percent formatting`() {
        // 固定 Locale.US，避免逗号小数点的系统语言让断言失真。
        assertEquals("512 B", DownloadDisplayFormatter.formatBytes(512, Locale.US))
        assertEquals("1.5 KB", DownloadDisplayFormatter.formatBytes(1536, Locale.US))
        assertEquals("100.0 MB", DownloadDisplayFormatter.formatBytes(100L * 1024 * 1024, Locale.US))
        assertEquals("0 B", DownloadDisplayFormatter.formatBytes(-1, Locale.US))
        // 总大小未知时不显示百分比；超过总量按 100% 截断。
        assertNull(DownloadDisplayFormatter.percent(10, 0))
        assertEquals(45, DownloadDisplayFormatter.percent(45, 100))
        assertEquals(100, DownloadDisplayFormatter.percent(150, 100))
    }

    @Test
    fun `finished events only come from active to terminal transitions`() {
        val before = listOf(row("a", "RUNNING"), row("b", "QUEUED"), row("c", "COMPLETED"), row("d", "RUNNING"))
        val after = listOf(row("a", "COMPLETED"), row("b", "FAILED"), row("c", "COMPLETED"), row("d", "CANCELLED"))
        // 首个快照没有基线，历史完成记录不产生提示。
        assertTrue(DownloadTransitionPolicy.finishedSince(null, after).isEmpty())
        // 用户主动取消不算“结束提示”，已完成记录保持不变也不重复提示。
        assertEquals(listOf("a", "b"), DownloadTransitionPolicy.finishedSince(before, after).map(DownloadTaskRow::taskId))
    }

    @Test
    fun `failure reasons map terminal codes and ignore missing codes`() {
        // 网络/HTTP 类终态码使用专属原因文案。
        assertEquals(R.string.download_reason_network, DownloadFailureMessages.reasonFor(DownloadFailureCode.NETWORK))
        assertEquals(R.string.download_reason_http, DownloadFailureMessages.reasonFor(DownloadFailureCode.HTTP))
        // 创建阶段已有文案的错误码复用同一字符串，避免两套说法。
        assertEquals(
            R.string.download_error_destination_write,
            DownloadFailureMessages.reasonFor(DownloadFailureCode.DESTINATION_WRITE),
        )
        assertEquals(R.string.download_reason_internal, DownloadFailureMessages.reasonFor("UNKNOWN_CODE"))
        assertNull(DownloadFailureMessages.reasonFor(null))
    }

    @Test
    fun `finished event is consumed once`() {
        // 屏幕重建后 LiveData 重放同一事件实例，第二次读取必须为空。
        val event = DownloadFinishedEvent(listOf(row("a", "COMPLETED")))
        assertEquals(1, event.consume().size)
        assertTrue(event.consume().isEmpty())
    }

    /** 只有 ID 与状态参与判断，其余字段使用中性默认值。 */
    private fun row(id: String, status: String) = DownloadTaskRow(
        taskId = id, status = status, displayName = "$id.bin", mimeType = null,
        bytesDownloaded = 0, totalBytes = 0, partialPossible = false, bytesPerSecond = 0, etaSeconds = -1,
        segmentBytes = LongArray(0), activeConnections = 0, downloadMode = null, createdAt = 0, updatedAt = 0,
    )

    @Test
    fun `status label is hidden only when it repeats the current tab`() {
        // 与标签页同义的状态隐藏，补充信息的状态保留。
        assertEquals(false, DownloadStatusLabelPolicy.showsStatus("COMPLETED", DownloadFilter.COMPLETED))
        assertEquals(false, DownloadStatusLabelPolicy.showsStatus("RUNNING", DownloadFilter.ACTIVE))
        assertEquals(false, DownloadStatusLabelPolicy.showsStatus("FAILED", DownloadFilter.FAILED))
        assertTrue(DownloadStatusLabelPolicy.showsStatus("QUEUED", DownloadFilter.ACTIVE))
        assertTrue(DownloadStatusLabelPolicy.showsStatus("COPYING", DownloadFilter.ACTIVE))
        assertTrue(DownloadStatusLabelPolicy.showsStatus("CANCELLED", DownloadFilter.FAILED))
    }
}
