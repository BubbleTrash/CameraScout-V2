package com.example.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow

/**
 * Abstraction for observing network availability transitions so cloud sync coordinators can
 * automatically flush queued offline changes without coupling directly to Android framework APIs.
 */
interface NetworkReconnectSource {
    fun observeNetworkReconnects(): Flow<Unit>
}

/**
 * Lightweight, lifecycle-safe [ConnectivityManager.NetworkCallback] observer (API 24+) that emits
 * a signal whenever a validated/internet-capable default network becomes available.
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

        val callback = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                trySend(Unit)
            }

            override fun onCapabilitiesChanged(
                network: Network,
                networkCapabilities: NetworkCapabilities
            ) {
                val hasInternet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (hasInternet) {
                    trySend(Unit)
                }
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
}
