package com.leapsea.aibrowser.data.download.tasks

import android.net.Uri
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskContract

/**
 * 下载 Provider 的 content URI 构造。
 * 合同常量留在 domain，Android Uri 类型只出现在数据层与界面层，保持 domain 为纯 Kotlin。
 */
object DownloadTaskUris {
    fun tasks(packageName: String): Uri = Uri.Builder()
        .scheme("content")
        .authority(DownloadTaskContract.authority(packageName))
        .appendPath(DownloadTaskContract.PATH_TASKS)
        .build()
}
