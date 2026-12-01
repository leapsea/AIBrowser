package com.leapsea.aibrowser.domain.video

import java.net.URI
import java.util.Locale

/**
 * 视频播放的应用级偏好；不随 Tab、分组或站点 Profile 复制。
 *
 * 熄屏 / 后台播放默认关闭：开启后会占用前台服务与常驻媒体通知，必须由用户明确选择；
 * 内置播放器默认关闭：它会替换网站自己的播放器，同样由用户选择。
 */
data class VideoPlaybackSettings(
    /**
     * 使用内置播放器替换网站自带的播放器：直链视频用原生播放器，其他视频用内置网页播放器（隐藏网站控件、
     * 由应用提供统一界面）。关闭时全屏完全使用网站播放器，画面上不叠加任何宿主控件。默认关闭。
     */
    val builtInPlayerEnabled: Boolean = false,
    /** 内置播放器中显示倍速按钮；仅在内置播放器开启时生效。 */
    val speedControlEnabled: Boolean = true,
    /** 离开应用（回桌面、切换应用）时，全屏视频自动转为系统画中画。 */
    val autoPictureInPicture: Boolean = true,
    /** 熄屏或切到后台时继续播放，并显示媒体通知。 */
    val backgroundPlayback: Boolean = false,
)

interface VideoPlaybackSettingsRepository {
    fun load(): VideoPlaybackSettings
    fun save(settings: VideoPlaybackSettings)
}

/** 网页与内置播放器共用的倍速档位；超过 2x 是多数网站播放器不提供的部分。 */
object VideoSpeedPolicy {
    val SPEEDS: List<Float> = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f, 2.5f, 3f, 4f)
    const val NORMAL = 1f

    /** 去掉无意义的尾零：1.0 → 1x，1.25 → 1.25x。 */
    fun label(speed: Float): String {
        val text = String.format(Locale.ROOT, "%.2f", speed).trimEnd('0').trimEnd('.')
        return "${text}x"
    }

    /** 网页可能把倍速改成任意值，回显时取最接近的档位。 */
    fun nearest(speed: Float): Float = SPEEDS.minBy { kotlin.math.abs(it - speed) }
}

/**
 * 判断网页视频地址能否交给内置播放器。
 *
 * blob:/mediastream: 由网页脚本（MSE）在内存中拼接，脱离网页无法播放；data: 体积不可控。
 * 只接受 http(s) 直链，HLS 由 ExoPlayer 的 HLS 模块处理。
 */
object NativePlayableSourcePolicy {
    fun isPlayable(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val scheme = runCatching { URI(url).scheme }.getOrNull()?.lowercase(Locale.ROOT) ?: return false
        return scheme == "http" || scheme == "https"
    }
}

/**
 * 内置播放器请求媒体时的 Referer，按浏览器默认的 strict-origin-when-cross-origin 计算：
 * 同源发送完整页面地址，跨源只发送来源（scheme://host[:port]/），HTTPS 页面不向 HTTP 资源发送。
 * Cookie 不在这里决定：由播放器按每个请求的目标地址单独读取，避免把 A 站 Cookie 发给 CDN。
 */
object MediaRefererPolicy {
    fun refererFor(pageUrl: String?, requestUrl: String): String? {
        if (pageUrl == null) return null
        val page = runCatching { URI(pageUrl) }.getOrNull() ?: return null
        val request = runCatching { URI(requestUrl) }.getOrNull() ?: return null
        val pageScheme = page.scheme?.lowercase(Locale.ROOT) ?: return null
        val requestScheme = request.scheme?.lowercase(Locale.ROOT) ?: return null
        if (pageScheme != "http" && pageScheme != "https") return null
        if (pageScheme == "https" && requestScheme == "http") return null
        val sameOrigin = pageScheme == requestScheme &&
            page.host.equals(request.host, ignoreCase = true) && page.port == request.port
        // 片段标识从不随请求发送。
        if (sameOrigin) return pageUrl.substringBefore('#')
        val port = if (page.port == -1) "" else ":${page.port}"
        return "${page.scheme}://${page.host}$port/"
    }
}
