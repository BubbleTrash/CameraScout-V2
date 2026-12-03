package com.example.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Abstraction for observing network availability transitions so cloud sync coordinators can
 * automatically flush queued offline changes without coupling directly to Android framework APIs.
 */
interface NetworkReconnectSource {
    fun observeNetworkReconnects(): Flow<Unit>
}

/**
 * Lightweight, lifecycle-safe [ConnectivityManager.NetworkCallback] observer (API 24+) that emits
 * a reconnect signal only when a validated internet-capable default network transitions into
 * availability (suppressing noisy redundant `onCapabilitiesChanged` RSSI/bandwidth ticks while
 * already connected).
 */
class NetworkReconnectMonitor(
    context: Context
) : NetworkReconnectSource {
    private val appContext = context.applicationContext

    override fun observeNetworkReconnects(): Flow<Unit> = callbackFlow {
        val connectivityManager =
            appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        if (connectivityManager == null) {
            close()
            return@callbackFlow
        }

        val isValidatedConnected = AtomicBoolean(false)

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                val caps = runCatching { connectivityManager.getNetworkCapabilities(network) }.getOrNull()
                if (caps == null || isInternetValidated(caps)) {
                    if (isValidatedConnected.compareAndSet(false, true)) {
                        trySend(Unit)
                    }
                }
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                if (isInternetValidated(networkCapabilities)) {
                    if (isValidatedConnected.compareAndSet(false, true)) {
                        trySend(Unit)
                    }
                } else {
                    isValidatedConnected.set(false)
                }
            }

            override fun onLost(network: Network) {
                isValidatedConnected.set(false)
            }
        }

        val registered = try {
            connectivityManager.registerDefaultNetworkCallback(callback)
            true
        } catch (_: Exception) {
            false
        }

        if (!registered) {
            close()
            return@callbackFlow
        }

        awaitClose {
            runCatching { connectivityManager.unregisterNetworkCallback(callback) }
        }
    }

    private fun isInternetValidated(capabilities: NetworkCapabilities): Boolean {
        return capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
    }
}
