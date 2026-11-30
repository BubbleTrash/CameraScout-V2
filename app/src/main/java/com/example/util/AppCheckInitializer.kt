package com.example.util

import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.annotation.VisibleForTesting
import com.example.core.firebase.FirebaseBootstrap
import com.google.firebase.FirebaseApp
import java.util.concurrent.atomic.AtomicBoolean

object AppCheckInitializer {
    private const val TAG = "AppCheckInit"
    private val installed = AtomicBoolean(false)

    val isInstalled: Boolean
        get() = installed.get()

    /**
     * Safely initializes Firebase App Check once per process.
     * Returns true if App Check is installed, false if Firebase is unconfigured (offline/guest mode)
     * or initialization could not be completed.
     */
    fun initialize(context: Context, intent: Intent? = null): Boolean {
        val appContext = context.applicationContext ?: context
        val firebaseApp = resolveOrInitializeFirebaseApp(appContext) ?: return false

        if (installed.compareAndSet(false, true)) {
            return try {
                val ok = AppCheckPlatformInstaller.install(appContext, firebaseApp, intent)
                if (!ok) {
                    installed.set(false)
                }
                ok
            } catch (e: Exception) {
                installed.set(false)
                Log.w(TAG, "Failed to install Firebase App Check provider", e)
                false
            }
        }

        // Already initialized: in debug builds, honor a launch-intent token if newly supplied.
        return try {
            if (AppCheckPlatformInstaller.applyDebugTokenIfPresent(appContext, firebaseApp, intent)) {
                AppCheckPlatformInstaller.install(appContext, firebaseApp, intent)
            }
            true
        } catch (e: Exception) {
            Log.w(TAG, "Failed to apply late App Check debug token", e)
            true
        }
    }

    private fun resolveOrInitializeFirebaseApp(appContext: Context): FirebaseApp? {
        if (!FirebaseBootstrap.isConfigured(appContext)) {
            return null
        }
        return try {
            FirebaseApp.getApps(appContext).firstOrNull()
                ?: FirebaseApp.getInstance()
        } catch (e: Exception) {
            Log.i(TAG, "Firebase not configured; running in offline-first mode: ${e.message}")
            null
        }
    }

    @VisibleForTesting
    internal fun resetForTesting() {
        installed.set(false)
    }
}

/**
 * Backward-compatible entrypoint invoked by MainActivity.onCreate().
 * Safe and idempotent after CameraScoutApplication.onCreate().
 */
fun configureAppCheck(context: Context, intent: Intent? = null) {
    AppCheckInitializer.initialize(context, intent)
}
