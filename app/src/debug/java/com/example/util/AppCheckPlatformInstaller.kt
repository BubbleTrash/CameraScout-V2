package com.example.util

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.debug.DebugAppCheckProviderFactory

internal object AppCheckPlatformInstaller {
    private const val TAG = "AppCheckInit"
    private const val DEBUG_TOKEN_EXTRA = "FIREBASE_APPCHECK_DEBUG_TOKEN"
    private const val DEBUG_STORE_PREFIX = "com.google.firebase.appcheck.debug.store."
    private const val DEBUG_SECRET_KEY = "com.google.firebase.appcheck.debug.DEBUG_SECRET"

    fun install(context: Context, firebaseApp: FirebaseApp, intent: Intent?): Boolean {
        applyDebugTokenIfPresent(context, firebaseApp, intent)
        FirebaseAppCheck.getInstance(firebaseApp).installAppCheckProviderFactory(
            DebugAppCheckProviderFactory.getInstance()
        )
        Log.d(TAG, "DebugAppCheckProviderFactory installed.")
        return true
    }

    /**
     * Persists a debug token supplied via launch Intent using asynchronous `.apply()`
     * (in-memory value is visible immediately to DebugAppCheckProvider without blocking main thread).
     * Returns true if a new token value was written.
     */
    fun applyDebugTokenIfPresent(context: Context, firebaseApp: FirebaseApp, intent: Intent?): Boolean {
        val debugToken = intent?.getStringExtra(DEBUG_TOKEN_EXTRA)?.takeIf { it.isNotBlank() }
            ?: return false
        val appContext = context.applicationContext ?: context
        val prefs = appContext.getSharedPreferences(
            "$DEBUG_STORE_PREFIX${firebaseApp.persistenceKey}",
            Context.MODE_PRIVATE
        )
        if (prefs.getString(DEBUG_SECRET_KEY, null) == debugToken) {
            return false
        }
        prefs.edit()
            .putString(DEBUG_SECRET_KEY, debugToken)
            .apply()
        Log.d(TAG, "App Check debug secret applied asynchronously.")
        return true
    }
}
