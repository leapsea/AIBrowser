package com.leapsea.aibrowser.domain.download

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.URI

/** 服务端建议、URL 路径和手工输入最终必须收敛到同一安全文件名边界。 */
class DownloadFileNamePolicyTest {
    @Test
    fun `uses GitHub release asset path as the default file name`() {
        // 查询与主机都不参与命名，最后一个有效 URL 路径段应原样保留 APK 扩展名。
        assertEquals(
            "FlClash-0.8.96-android-arm64-v8a.apk",
            DownloadFileNamePolicy.suggest(
                null,
                URI("https://github.com/chen08209/FlClash/releases/download/v0.8.96/FlClash-0.8.96-android-arm64-v8a.apk"),
                null,
            ),
        )
    }

    @Test
    fun `prefers RFC 5987 content disposition filename`() {
        // UTF-8 服务端文件名的优先级高于 URL 路径段。
        assertEquals(
            "季度报告.pdf",
            DownloadFileNamePolicy.suggest(
                "attachment; filename*=UTF-8''%E5%AD%A3%E5%BA%A6%E6%8A%A5%E5%91%8A.pdf",
                URI("https://files.example.test/download"),
                "application/pdf",
            ),
        )
    }

    @Test
    fun `recovers file name from a GitHub release CDN query`() {
        // WebView 若未透传响应头，CDN 签名参数仍可作为次级命名依据。
        assertEquals(
            "cmfa-2.11.33-meta-arm64-v8a-release.apk",
            DownloadFileNamePolicy.suggest(
                null,
                URI(
                    "https://release-assets.githubusercontent.com/github-production-release-asset/500719319/a65cf787" +
                        "?rscd=attachment%3B+filename%3Dcmfa-2.11.33-meta-arm64-v8a-release.apk" +
                        "&response-content-disposition=attachment%3B%20filename%3Dcmfa-2.11.33-meta-arm64-v8a-release.apk"
                ),
                "application/vnd.android.package-archive",
            ),
        )
    }

    @Test
    fun `sanitizes control characters and path traversal from server metadata`() {
        // 服务端元数据只是名称建议，绝不能赋予路径语义。
        assertEquals(
            "_.._invoice.pdf",
            DownloadFileNamePolicy.suggest(
                "attachment; filename=../../invoice\r\n.pdf",
                URI("https://files.example.test/download"),
                "application/pdf",
            ),
        )
    }

    @Test
    fun `falls back to URL and MIME extension for unsafe or empty names`() {
        // 无效 header 回落到 URL，必要时根据已知 MIME 补全扩展名。
        assertEquals(
            "download.png",
            DownloadFileNamePolicy.suggest(
                "attachment; filename=...",
                URI("https://files.example.test/"),
                "image/png",
            ),
        )
        assertEquals(
            "report.txt",
            DownloadFileNamePolicy.suggest(null, URI("https://files.example.test/report"), "text/plain"),
        )
        // URL 路径中的加号不是表单空格，需保持原意。
        assertEquals(
            "report+final.txt",
            DownloadFileNamePolicy.suggest(null, URI("https://files.example.test/report+final.txt"), null),
        )
    }

    @Test
    fun `normalizes a user provided name without treating it as a path`() {
        // 新建任务的手工名称与服务端建议共用同一安全边界。
        assertEquals("_.._report_.pdf", DownloadFileNamePolicy.normalizeUserProvided(" ../../report?.pdf "))
        // 清理后为空时使用稳定的通用名，不创建无名文档。
        assertEquals("download", DownloadFileNamePolicy.normalizeUserProvided("..."))
        assertEquals("budget.csv", DownloadFileNamePolicy.normalizeUserProvided("budget.csv"))
    }
}
