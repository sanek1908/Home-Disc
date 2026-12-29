package com.example.data.smb

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.net.Inet4Address
import java.util.concurrent.atomic.AtomicReference

data class NetworkStatus(
    val isConnected: Boolean = false,
    val isWifi: Boolean = false,
    val localIpAddress: String? = null
)

class NetworkStatusMonitor(private val context: Context) {

    companion object { const val LOCAL_PERMISSION = "android.permission.ACCESS_LOCAL_NETWORK" }

    fun hasLocalPermission() = android.os.Build.VERSION.SDK_INT < 37 ||
        context.checkSelfPermission(LOCAL_PERMISSION) == android.content.pm.PackageManager.PERMISSION_GRANTED

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val trackedWifiNetwork = AtomicReference<Network?>(null)

    /**
     * Returns the connected Wi-Fi (or Ethernet) [Network] even when mobile data is active
     * or the Wi-Fi network has no internet connectivity.
     */
    @Suppress("DEPRECATION")
    fun findWifiNetwork(): Network? {
        val tracked = trackedWifiNetwork.get()
        if (tracked != null) {
            val caps = connectivityManager.getNetworkCapabilities(tracked)
            if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            ) {
                return tracked
            }
        }

        val active = connectivityManager.activeNetwork
        if (active != null) {
            val caps = connectivityManager.getNetworkCapabilities(active)
            if (caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            ) {
                return active
            }
        }

        return runCatching {
            connectivityManager.allNetworks.firstOrNull { net ->
                val caps = connectivityManager.getNetworkCapabilities(net)
                caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                    caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET))
            }
        }.getOrNull()
    }

    fun getLocalIpv4ForNetwork(network: Network?): String? {
        if (network == null) return null
        return runCatching {
            connectivityManager.getLinkProperties(network)
                ?.linkAddresses
                ?.map { it.address }
                ?.filterIsInstance<Inet4Address>()
                ?.firstOrNull { !it.isLoopbackAddress }
                ?.hostAddress
        }.getOrNull()
    }

    fun currentStatus(): NetworkStatus {
        val wifiNet = findWifiNetwork()
        if (wifiNet != null) {
            return NetworkStatus(
                isConnected = true,
                isWifi = true,
                localIpAddress = getLocalIpv4ForNetwork(wifiNet)
            )
        }
        val activeNetwork = connectivityManager.activeNetwork ?: return NetworkStatus()
        val caps = connectivityManager.getNetworkCapabilities(activeNetwork) ?: return NetworkStatus()
        val hasConn = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) ||
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
        return NetworkStatus(
            isConnected = hasConn,
            isWifi = false,
            localIpAddress = getLocalIpv4ForNetwork(activeNetwork)
        )
    }

    fun observeStatus(): Flow<NetworkStatus> = callbackFlow {
        trySend(currentStatus())
        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = connectivityManager.getNetworkCapabilities(network)
                if (caps?.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) == true) {
                    trackedWifiNetwork.set(network)
                }
                trySend(currentStatus())
            }

            override fun onLost(network: Network) {
                trackedWifiNetwork.compareAndSet(network, null)
                trySend(currentStatus())
            }

            override fun onLinkPropertiesChanged(network: Network, properties: android.net.LinkProperties) {
                trySend(currentStatus())
            }

            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                    trackedWifiNetwork.set(network)
                }
                trySend(currentStatus())
            }
        }
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        runCatching { connectivityManager.registerNetworkCallback(request, callback) }
        awaitClose {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        }
    }.distinctUntilChanged()
}
