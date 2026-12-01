package com.leapsea.aibrowser.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import com.leapsea.aibrowser.core.AppLogger
import com.leapsea.aibrowser.domain.network.DefaultNetworkAvailabilityTracker
import com.leapsea.aibrowser.domain.network.NetworkAvailability
import com.leapsea.aibrowser.domain.network.NetworkAvailabilityListener
import com.leapsea.aibrowser.domain.network.NetworkMonitor
import java.util.concurrent.CopyOnWriteArraySet

class AndroidNetworkMonitor(context: Context) : NetworkMonitor {
    private val connectivityManager = context.applicationContext
        .getSystemService(ConnectivityManager::class.java)
    private val listeners = CopyOnWriteArraySet<NetworkAvailabilityListener>()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val tracker = DefaultNetworkAvailabilityTracker<Network>(::publish)

    @Volatile
    override var availability: NetworkAvailability = NetworkAvailability.UNKNOWN
        private set

    @Volatile
    private var started = false

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            tracker.onAvailable(network)
        }

        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            tracker.onCapabilitiesChanged(
                network = network,
                hasInternet = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET),
                validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            )
        }

        override fun onBlockedStatusChanged(network: Network, blocked: Boolean) {
            tracker.onBlockedStatusChanged(network, blocked)
        }

        override fun onLost(network: Network) {
            tracker.onLost(network)
        }
    }

    @Synchronized
    override fun start() {
        if (started) return
        started = true

        val activeNetwork = connectivityManager.activeNetwork
        val capabilities = activeNetwork?.let(connectivityManager::getNetworkCapabilities)
        tracker.initialize(
            network = activeNetwork,
            hasInternet = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true,
            validated = capabilities?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true,
        )
        runCatching {
            connectivityManager.registerDefaultNetworkCallback(callback, mainHandler)
        }.onFailure { error ->
            AppLogger.error("Unable to register network availability callback", error)
            tracker.initialize(null, hasInternet = false, validated = false)
        }
    }

    override fun addListener(listener: NetworkAvailabilityListener) {
        listeners += listener
        listener.onNetworkAvailabilityChanged(availability)
    }

    override fun removeListener(listener: NetworkAvailabilityListener) {
        listeners -= listener
    }

    private fun publish(next: NetworkAvailability) {
        availability = next
        listeners.forEach { it.onNetworkAvailabilityChanged(next) }
    }
}
