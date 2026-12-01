package com.leapsea.aibrowser.data.download

import com.leapsea.aibrowser.data.download.tasks.DownloadTaskUris
import android.content.Context
import android.os.Bundle
import android.os.Looper
import com.leapsea.aibrowser.domain.download.*
import com.leapsea.aibrowser.domain.download.tasks.DownloadTaskContract

/**
 * UI 进程只通过应用内 Provider 读写设置，避免多个 SharedPreferences 缓存互相覆盖。
 * 沿用原偏好文件；默认进程是唯一所有者，不建立镜像文件或后台同步链路。
 * 同步接口只允许在 I/O 线程使用，Activity/ViewModel 负责生命周期与结果呈现。
 */
class ProviderDownloadSettingsRepository(context: Context) : DownloadSettingsRepository {
    private val resolver = context.applicationContext.contentResolver
    // 复用现有非导出下载入口，不增加 Provider 或额外 Android 权限。
    private val uri = DownloadTaskUris.tasks(context.packageName)

    // 每次读取都访问唯一所有者，不在 :web 维护另一个设置缓存。
    override fun load(): DownloadSettings = DownloadSettingsWire.decode(call(DownloadSettingsWire.LOAD, null))

    // 提交完成才返回；UI 只在获得成功后发布新设置。
    override fun save(settings: DownloadSettings) {
        call(DownloadSettingsWire.SAVE, DownloadSettingsWire.encode(settings))
    }

    private fun call(method: String, extras: Bundle?): Bundle {
        check(Looper.myLooper() != Looper.getMainLooper()) { "下载设置 IPC 必须在后台执行" }
        // 空 Bundle 或失败状态不能解释成默认配置，否则会掩盖服务不可用。
        val result = checkNotNull(resolver.call(uri, method, null, extras)) { "下载设置不可用" }
        // 使用固定错误文案，底层异常和目标目录 URI 不进入 UI 日志。
        check(result.getBoolean(DownloadTaskContract.RESULT_OK)) { "下载设置不可用" }
        return result
    }
}

/** Bundle 编解码属于 Android 边界，领域设置对象不依赖平台序列化类型。 */
internal object DownloadSettingsWire {
    const val LOAD = "load_settings"
    const val SAVE = "save_settings"
    private const val CONNECTIONS = "connections"
    private const val CONCURRENT = "concurrent"
    private const val WIFI = "wifi"
    private const val OVERWRITE = "overwrite"
    private const val TREE = "tree"
    private const val SORT = "sort"

    fun encode(settings: DownloadSettings) = Bundle().apply {
        putInt(CONNECTIONS, DownloadThreadPolicy.requireValid(settings.parallelConnections))
        putInt(CONCURRENT, DownloadConcurrencyPolicy.requireValid(settings.maxConcurrentDownloads))
        putBoolean(WIFI, settings.wifiOnly)
        putBoolean(OVERWRITE, settings.overwriteExisting)
        putString(TREE, settings.destinationTreeUri)
        putString(SORT, settings.activeSortOrder.name)
    }

    // 字段缺失属于 IPC 协议错误，不能悄悄用默认值覆盖用户配置。
    fun decode(bundle: Bundle): DownloadSettings {
        require(listOf(CONNECTIONS, CONCURRENT, WIFI, OVERWRITE, TREE, SORT).all(bundle::containsKey))
        return DownloadSettings(
            parallelConnections = DownloadThreadPolicy.requireValid(bundle.getInt(CONNECTIONS)),
            maxConcurrentDownloads = DownloadConcurrencyPolicy.requireValid(bundle.getInt(CONCURRENT)),
            wifiOnly = bundle.getBoolean(WIFI),
            overwriteExisting = bundle.getBoolean(OVERWRITE),
            destinationTreeUri = bundle.getString(TREE),
            activeSortOrder = DownloadActiveSortOrder.valueOf(requireNotNull(bundle.getString(SORT))),
        )
    }
}
