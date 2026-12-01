package com.leapsea.aibrowser.domain.download

import org.junit.Assert.assertEquals
import org.junit.Test

/** SAF 展示地址只负责拼接，不将字符串地址当作文件 I/O 路径。 */
class DownloadDisplayPathPolicyTest {
    @Test
    fun `primary working directory becomes a complete display address`() {
        // primary 是 ExternalStorageProvider 对内部共享存储的稳定卷标。
        assertEquals(
            "/storage/emulated/0/Download/Apps/browser.apk",
            DownloadDisplayPathPolicy.fromWorkingDirectory(
                "com.android.externalstorage.documents",
                "primary:Download/Apps",
                "browser.apk",
            ),
        )
    }

    @Test
    fun `removable volume and provider logical directory remain distinguishable`() {
        // 可移除卷需要保留卷 ID，避免复制路径后误指向内部存储。
        assertEquals(
            "/storage/19F2-1A0B/Backup/archive.zip",
            DownloadDisplayPathPolicy.fromWorkingDirectory(
                "com.android.externalstorage.documents",
                "19F2-1A0B:Backup",
                "archive.zip",
            ),
        )
        // 非系统文档 Provider 没有可承诺的 Linux 挂载点，只展示其逻辑目录。
        assertEquals(
            "cloud-folder/report.pdf",
            DownloadDisplayPathPolicy.fromWorkingDirectory(
                "com.example.cloud.documents",
                "cloud-folder",
                "report.pdf",
            ),
        )
    }
}
