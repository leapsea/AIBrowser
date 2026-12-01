package com.leapsea.aibrowser.domain.network

enum class NetworkAvailability {
    UNKNOWN,
    AVAILABLE,
    UNAVAILABLE,
}

fun interface NetworkAvailabilityListener {
    fun onNetworkAvailabilityChanged(availability: NetworkAvailability)
}

interface NetworkMonitor {
    val availability: NetworkAvailability

    /** 启动一个与进程同生命周期的监听器；实现必须保证可重复调用。 */
    fun start()

    /** 注册后立即发出当前快照。 */
    fun addListener(listener: NetworkAvailabilityListener)

    fun removeListener(listener: NetworkAvailabilityListener)
}

/**
 * Android 默认网络回调的纯状态机。
 *
 * 新的默认网络在其能力信息到达前不替换最后已知状态，避免正常的 Wi-Fi/移动网络切换产生虚假的离线跳变。
 */
class DefaultNetworkAvailabilityTracker<N : Any>(
    private val onChanged: (NetworkAvailability) -> Unit,
) {
    var availability: NetworkAvailability = NetworkAvailability.UNKNOWN
        private set

    private var network: N? = null
    private var hasInternet = false
    private var validated = false
    private var blocked = false

    fun initialize(
        network: N?,
        hasInternet: Boolean,
        validated: Boolean,
        blocked: Boolean = false,
    ) {
        this.network = network
        this.hasInternet = hasInternet
        this.validated = validated
        this.blocked = blocked
        publish(if (network == null) NetworkAvailability.UNAVAILABLE else resolvedAvailability())
    }

    fun onAvailable(network: N) {
        this.network = network
        hasInternet = false
        validated = false
        blocked = false
        // API 26+ 保证紧随其后会有 capabilities 回调；在这段短暂切换期间保留之前的状态，而不是上报一次人为的断开。
    }

    fun onCapabilitiesChanged(network: N, hasInternet: Boolean, validated: Boolean) {
        if (network != this.network) return
        this.hasInternet = hasInternet
        this.validated = validated
        publish(resolvedAvailability())
    }

    fun onBlockedStatusChanged(network: N, blocked: Boolean) {
        if (network != this.network) return
        this.blocked = blocked
        publish(resolvedAvailability())
    }

    fun onLost(network: N) {
        if (network != this.network) return
        this.network = null
        hasInternet = false
        validated = false
        blocked = false
        publish(NetworkAvailability.UNAVAILABLE)
    }

    private fun resolvedAvailability(): NetworkAvailability =
        if (hasInternet && validated && !blocked) {
            NetworkAvailability.AVAILABLE
        } else {
            NetworkAvailability.UNAVAILABLE
        }

    private fun publish(next: NetworkAvailability) {
        if (next == availability) return
        availability = next
        onChanged(next)
    }
}
