package com.example.core.firebase

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore

/**
 * Crash-safe Firebase availability and configuration lookup.
 *
 * Guarantees zero exceptions escape when `google-services.json` is absent (offline-first local
 * builds, CI, Robolectric JVM tests) while seamlessly returning live Firebase instances when
 * configured or initialized by tests (e.g., Firestore emulator test suites).
 */
object FirebaseBootstrap {

    private const val GOOGLE_APP_ID_RES = "google_app_id"
    private const val GOOGLE_API_KEY_RES = "google_api_key"
    private const val DEFAULT_WEB_CLIENT_ID_RES = "default_web_client_id"
    private const val FIRESTORE_DATABASE_ID_RES = "firestore_database_id"

    /**
     * Returns `true` iff a [FirebaseApp] is already initialized OR valid Google Services string
     * resources (`google_app_id` and `google_api_key`) are present and successfully initialize
     * the default [FirebaseApp]. Never throws.
     */
    fun isConfigured(context: Context): Boolean = try {
        val appContext = context.applicationContext ?: context
        if (FirebaseApp.getApps(appContext).isNotEmpty()) {
            true
        } else {
            val hasAppId = resolveStringResource(appContext, GOOGLE_APP_ID_RES) != null
            val hasApiKey = resolveStringResource(appContext, GOOGLE_API_KEY_RES) != null
            if (!hasAppId || !hasApiKey) {
                false
            } else {
                FirebaseApp.initializeApp(appContext) != null ||
                    FirebaseApp.getApps(appContext).isNotEmpty()
            }
        }
    } catch (_: Exception) {
        false
    }

    /**
     * Dynamically resolves `R.string.default_web_client_id` via [android.content.res.Resources.getIdentifier]
     * so compilation succeeds even without `google-services.json`. Returns `null` if absent or blank.
     */
    fun resolveWebClientId(context: Context): String? =
        resolveStringResource(context.applicationContext ?: context, DEFAULT_WEB_CLIENT_ID_RES)

    /**
     * Dynamically resolves `R.string.firestore_database_id` (from `firebase_applet_config.xml`).
     * Returns `null` if absent or blank.
     */
    fun resolveFirestoreDatabaseId(context: Context): String? =
        resolveStringResource(context.applicationContext ?: context, FIRESTORE_DATABASE_ID_RES)

    /**
     * Returns the default [FirebaseAuth] instance if Firebase is initialized, or `null` otherwise.
     * Never throws.
     */
    fun safeAuth(): FirebaseAuth? = try {
        val app = FirebaseApp.getInstance()
        FirebaseAuth.getInstance(app)
    } catch (_: Exception) {
        null
    }

    /**
     * Returns the configured [FirebaseFirestore] instance (targeting `firestore_database_id` if
     * declared, otherwise the default database) when Firebase is configured, or `null` otherwise.
     * Never throws.
     */
    fun safeFirestore(context: Context): FirebaseFirestore? = try {
        val appContext = context.applicationContext ?: context
        if (!isConfigured(appContext)) {
            null
        } else {
            val app = FirebaseApp.getInstance()
            val databaseId = resolveFirestoreDatabaseId(appContext)
            if (databaseId != null) {
                FirebaseFirestore.getInstance(app, databaseId)
            } else {
                FirebaseFirestore.getInstance(app)
            }
        }
    } catch (_: Exception) {
        null
    }

    private fun resolveStringResource(context: Context, resourceName: String): String? = try {
        val resId = context.resources.getIdentifier(resourceName, "string", context.packageName)
        if (resId == 0) {
            null
        } else {
            context.getString(resId).trim().takeIf { it.isNotEmpty() }
        }
    } catch (_: Exception) {
        null
    }
}
