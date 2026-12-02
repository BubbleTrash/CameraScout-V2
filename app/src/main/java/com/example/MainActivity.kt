package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.core.firebase.FirebaseBootstrap
import com.example.di.AppContainer
import com.example.ui.navigation.CameraScoutNavShell
import com.example.util.configureAppCheck

/**
 * Single Activity entry point for CameraScout V2.
 *
 * Launches directly into offline-first [CameraScoutNavShell] without a blocking auth gate,
 * initializes Firebase App Check conditionally only when Firebase is configured, and binds
 * [AppContainer.lifecycleSensorCoordinator] to the Activity lifecycle so sensors, sonar, and
 * wireless sweeps stop immediately on `ON_STOP`.
 */
class MainActivity : ComponentActivity() {

    private var attachedContainer: AppContainer? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // Safe conditional App Check configuration (no-op when google-services.json is absent)
        if (FirebaseBootstrap.isConfigured(this)) {
            configureAppCheck(this, intent)
        }

        enableEdgeToEdge()

        val app = application as CameraScoutApplication
        val container = app.getOrCreateContainer { AppContainer.createDefault(it) }
        attachedContainer = container
        lifecycle.addObserver(container.lifecycleSensorCoordinator)

        setContent {
            CameraScoutNavShell(container = container)
        }
    }

    override fun onDestroy() {
        attachedContainer?.let { lifecycle.removeObserver(it.lifecycleSensorCoordinator) }
        attachedContainer = null
        super.onDestroy()
    }
}
