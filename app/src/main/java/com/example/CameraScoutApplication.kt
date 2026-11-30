package com.example

import android.app.Application
import com.example.core.clock.MonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.core.dispatchers.DispatcherProvider
import com.example.core.firebase.FirebaseBootstrap
import com.example.util.AppCheckInitializer

/**
 * Application entry point for CameraScout.
 *
 * Initializes Firebase App Check safely once when Firebase is configured (complete no-op when
 * `google-services.json` is absent so offline-first local/guest mode and Robolectric tests run
 * cleanly) and exposes a replaceable dependency-container seam for M5's `AppContainer` and E2E tests
 * without creating files inside M5-owned `com.example.di`.
 */
open class CameraScoutApplication : Application() {

    @Volatile
    var clock: MonotonicClock = SystemMonotonicClock

    @Volatile
    var dispatchers: DispatcherProvider = DefaultDispatcherProvider

    @Volatile
    private var containerInstance: Any? = null

    @Volatile
    private var containerFactory: ((CameraScoutApplication) -> Any)? = null

    /**
     * Indicates whether Firebase is configured for this process (`false` in offline/guest builds
     * where `google-services.json` is absent).
     */
    val isFirebaseConfigured: Boolean
        get() = FirebaseBootstrap.isConfigured(this)

    override fun onCreate() {
        super.onCreate()
        bootstrapFirebaseAndAppCheck()
    }

    protected open fun bootstrapFirebaseAndAppCheck() {
        if (FirebaseBootstrap.isConfigured(this)) {
            AppCheckInitializer.initialize(this, intent = null)
        }
    }

    @Suppress("UNCHECKED_CAST")
    fun <T : Any> getOrCreateContainer(defaultFactory: (CameraScoutApplication) -> T): T {
        containerInstance?.let { return it as T }
        return synchronized(this) {
            (containerInstance as? T) ?: run {
                val created = (containerFactory?.invoke(this) as? T) ?: defaultFactory(this)
                containerInstance = created
                created
            }
        }
    }

    fun setContainerOverride(container: Any?) {
        synchronized(this) {
            containerInstance = container
        }
    }

    fun setContainerFactoryOverride(factory: ((CameraScoutApplication) -> Any)?) {
        synchronized(this) {
            containerFactory = factory
            containerInstance = null
        }
    }

    fun resetTestOverrides() {
        synchronized(this) {
            containerInstance = null
            containerFactory = null
            clock = SystemMonotonicClock
            dispatchers = DefaultDispatcherProvider
        }
    }
}
