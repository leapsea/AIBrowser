package com.leapsea.aibrowser.data.model

import java.net.URI
import java.util.Locale

/**
 * [AssetModelCatalogProvider] 接受的两个 URL 的显式重定向白名单。
 *
 * Hugging Face 通过 Xet 桥与旧 CDN 域名提供不可变文件，这些 HTTPS 主机在此逐一列出；重定向到仿冒域名、子域通配、HTTP、带凭据或非默认端口的地址一律拒绝。ModelScope 只允许同主机。
 */
internal object ModelDownloadRedirectPolicy {
    private const val HUGGING_FACE = "huggingface.co"
    private const val MODELSCOPE = "www.modelscope.cn"
    private val HUGGING_FACE_DELIVERY_HOSTS = setOf(
        HUGGING_FACE,
        "cdn-lfs.huggingface.co",
        "cdn-lfs-us-1.hf.co",
        "cas-bridge.xethub.hf.co",
    )

    fun resolve(originalUrl: URI, currentUrl: URI, location: String): URI {
        val target = runCatching { currentUrl.resolve(location) }
            .getOrElse { throw RedirectPolicyException("重定向地址无效") }
        validateTarget(originalUrl, target)
        return target
    }

    fun validateInitial(sourceUrl: URI) {
        val host = sourceUrl.host?.lowercase(Locale.ROOT)
        if (!isStrictHttps(sourceUrl) || host !in setOf(HUGGING_FACE, MODELSCOPE)) {
            throw RedirectPolicyException("模型源不在受信任目录范围内")
        }
    }

    private fun validateTarget(originalUrl: URI, target: URI) {
        if (!isStrictHttps(target)) throw RedirectPolicyException("已拒绝非 HTTPS 或不安全的重定向")
        val originHost = originalUrl.host.lowercase(Locale.ROOT)
        val targetHost = target.host.lowercase(Locale.ROOT)
        val allowed = when (originHost) {
            HUGGING_FACE -> targetHost in HUGGING_FACE_DELIVERY_HOSTS
            MODELSCOPE -> targetHost == MODELSCOPE
            else -> false
        }
        if (!allowed) throw RedirectPolicyException("重定向目标主机不受信任")
    }

    private fun isStrictHttps(uri: URI): Boolean =
        uri.scheme.equals("https", ignoreCase = true) &&
            !uri.host.isNullOrBlank() &&
            uri.port == -1 &&
            uri.userInfo == null &&
            uri.fragment == null
}

internal class RedirectPolicyException(message: String) : IllegalArgumentException(message)
