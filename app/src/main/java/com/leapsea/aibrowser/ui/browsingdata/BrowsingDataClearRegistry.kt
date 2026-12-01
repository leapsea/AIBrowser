package com.leapsea.aibrowser.ui.browsingdata

import com.leapsea.aibrowser.domain.browsingdata.BrowsingDataClearGateway
import java.lang.ref.WeakReference

/** 让设置页在不持有 Activity 的前提下访问 BrowserActivity 持有的 WebView。 */
object BrowsingDataClearRegistry {
    @Volatile
    private var gatewayReference: WeakReference<BrowsingDataClearGateway>? = null

    fun register(gateway: BrowsingDataClearGateway) {
        gatewayReference = WeakReference(gateway)
    }

    fun unregister(gateway: BrowsingDataClearGateway) {
        if (gatewayReference?.get() === gateway) gatewayReference = null
    }

    fun current(): BrowsingDataClearGateway? = gatewayReference?.get()
}
