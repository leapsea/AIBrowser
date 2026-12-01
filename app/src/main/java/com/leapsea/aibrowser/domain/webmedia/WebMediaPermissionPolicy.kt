package com.leapsea.aibrowser.domain.webmedia

import java.net.URI
import java.util.Locale

/** 网页可申请的媒体输入类型；平台权限名集中在此处，UI 不自行拼接授权集合。 */
enum class WebMediaResource(
    val webViewResourceName: String,
    val androidPermissionName: String,
) {
    CAMERA(
        webViewResourceName = "android.webkit.resource.VIDEO_CAPTURE",
        androidPermissionName = "android.permission.CAMERA",
    ),
    MICROPHONE(
        webViewResourceName = "android.webkit.resource.AUDIO_CAPTURE",
        androidPermissionName = "android.permission.RECORD_AUDIO",
    ),
}

/**
 * 将 WebView 资源请求转换成最小 Android 权限集合。
 *
 * WebView 未来可能新增受保护资源；只要请求中混入未知项就拒绝整单，避免把新版资源
 * 误当作摄像头或麦克风一并授权。策略保持纯 Kotlin，JVM 测试无需加载 Android 桩类。
 */
object WebMediaPermissionPolicy {
    fun supportedResourcesOrNull(requestedNames: Array<String>): LinkedHashSet<WebMediaResource>? {
        if (requestedNames.isEmpty()) return null
        val resources = linkedSetOf<WebMediaResource>()
        requestedNames.forEach { requestedName ->
            val resource = WebMediaResource.entries.firstOrNull {
                it.webViewResourceName == requestedName
            } ?: return null
            resources += resource
        }
        return resources.takeIf(Set<WebMediaResource>::isNotEmpty)
    }

    fun androidPermissionNames(resources: Set<WebMediaResource>): LinkedHashSet<String> =
        resources.mapTo(linkedSetOf(), WebMediaResource::androidPermissionName)

    fun webViewResourceNames(resources: Set<WebMediaResource>): Array<String> =
        resources.map(WebMediaResource::webViewResourceName).toTypedArray()

    /** file、content 与应用内伪协议不具备网页来源语义，不能取得真实采集设备。 */
    fun isAllowedWebOrigin(rawOrigin: String): Boolean = runCatching {
        val origin = URI(rawOrigin)
        origin.scheme?.lowercase(Locale.ROOT) in setOf("http", "https") &&
            !origin.host.isNullOrBlank() && origin.userInfo == null
    }.getOrDefault(false)
}
