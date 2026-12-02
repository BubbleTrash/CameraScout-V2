package com.example.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class NetworkReconnectMonitorTest {

    @Test
    fun emitsOncePerValidatedTransitionSuppressesDuplicateCapabilityTicksAndReEmitsAfterLoss() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val shadowCm = shadowOf(cm)
        val monitor = NetworkReconnectMonitor(context)

        val emissions = mutableListOf<Unit>()
        val collectJob = launch(UnconfinedTestDispatcher(testScheduler)) {
            monitor.observeNetworkReconnects().take(2).collect { emissions.add(it) }
        }

        val callback = shadowCm.networkCallbacks.single()
        val activeNetwork: Network = cm.activeNetwork ?: ShadowNetwork.newInstance(1)
        val validatedCaps = ShadowNetworkCapabilities.newInstance().also { caps ->
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }

        // Burst of 10 validated capability ticks while already connected -> ONLY 1 emission!
        repeat(10) {
            callback.onCapabilitiesChanged(activeNetwork, validatedCaps)
        }
        assertEquals(1, emissions.size)

        // Network lost then re-validated -> emits 2nd reconnect signal!
        callback.onLost(activeNetwork)
        callback.onCapabilitiesChanged(activeNetwork, validatedCaps)
        assertEquals(2, emissions.size)

        collectJob.cancel()
    }
}
