package com.example.util

import android.content.Context
import android.content.Intent
import android.util.Log
import com.google.firebase.FirebaseApp
import com.google.firebase.appcheck.FirebaseAppCheck
import com.google.firebase.appcheck.recaptcha.RecaptchaAppCheckProviderFactory

internal object AppCheckPlatformInstaller {
    private const val TAG = "AppCheckInit"
    private const val RECAPTCHA_SITE_KEY_RES = "recaptcha_site_key"

    fun install(context: Context, firebaseApp: FirebaseApp, intent: Intent?): Boolean {
        val appContext = context.applicationContext ?: context
        val resId = appContext.resources.getIdentifier(
            RECAPTCHA_SITE_KEY_RES,
            "string",
            appContext.packageName
        )
        if (resId == 0) {
            Log.w(TAG, "recaptcha_site_key string resource not found; skipping release App Check.")
            return false
        }
        val siteKey = appContext.getString(resId)
        if (siteKey.isBlank()) {
            Log.w(TAG, "recaptcha_site_key string resource is blank; skipping release App Check.")
            return false
        }
        FirebaseAppCheck.getInstance(firebaseApp).installAppCheckProviderFactory(
            RecaptchaAppCheckProviderFactory.getInstance(siteKey)
        )
        Log.d(TAG, "RecaptchaAppCheckProviderFactory installed.")
        return true
    }

    fun applyDebugTokenIfPresent(context: Context, firebaseApp: FirebaseApp, intent: Intent?): Boolean = false
}
