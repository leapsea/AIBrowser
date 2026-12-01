package com.leapsea.aibrowser.domain.model

import java.net.URI
import java.util.Locale

/**
 * 纯路由策略。国家识别刻意放在本类之外，只能由未来显式的下载操作调用，而不是在应用启动时调用。
 */
object ModelDownloadSourceSelector {
    fun select(model: DownloadableModel, countryCode: String?): URI {
        val normalizedCountryCode = countryCode?.trim()?.uppercase(Locale.ROOT)
        return if (normalizedCountryCode == "CN") model.cnFallbackUrl ?: model.defaultUrl else model.defaultUrl
    }
}
