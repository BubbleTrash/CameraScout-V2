package com.example.core.firebase

import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.example.CameraScoutApplication
import com.example.core.clock.FakeMonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.util.AppCheckInitializer
import com.example.util.configureAppCheck
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class FirebaseBootstrapTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearFirebaseApps()
        AppCheckInitializer.resetForTesting()
        (context as? CameraScoutApplication)?.resetTestOverrides()
    }

    @After
    fun tearDown() {
        clearFirebaseApps()
        AppCheckInitializer.resetForTesting()
        (context as? CameraScoutApplication)?.resetTestOverrides()
    }

    private fun clearFirebaseApps() {
        FirebaseApp.getApps(context).toList().forEach { app ->
            runCatching { app.delete() }
        }
    }

    @Test
    fun unconfiguredBuild_returnsFalseAndNullWithoutThrowing() {
        assertFalse(FirebaseBootstrap.isConfigured(context))
        assertNull(FirebaseBootstrap.resolveWebClientId(context))
        assertNull(FirebaseBootstrap.safeAuth())
        assertNull(FirebaseBootstrap.safeFirestore(context))
        assertNotNull(FirebaseBootstrap.resolveFirestoreDatabaseId(context))
    }

    @Test
    fun cameraScoutApplication_instantiatesAndSupportsContainerAndClockSeams() {
        assertTrue(
            "Expected CameraScoutApplication from manifest, got ${context.javaClass.name}",
            context is CameraScoutApplication
        )
        val app = context as CameraScoutApplication
        assertFalse(app.isFirebaseConfigured)

        var factoryCalls = 0
        val defaultContainer = app.getOrCreateContainer {
            factoryCalls += 1
            "default_container"
        }
        val cachedContainer = app.getOrCreateContainer {
            factoryCalls += 1
            "should_not_be_created"
        }
        assertEquals("default_container", defaultContainer)
        assertEquals("default_container", cachedContainer)
        assertEquals(1, factoryCalls)

        val overrideContainer = "test_override_container"
        app.setContainerOverride(overrideContainer)
        assertSame(overrideContainer, app.getOrCreateContainer { "ignored" })

        app.setContainerFactoryOverride { "factory_override_container" }
        assertEquals("factory_override_container", app.getOrCreateContainer { "ignored" })

        val fakeClock = FakeMonotonicClock(currentUptimeMs = 42_000L)
        app.clock = fakeClock
        assertEquals(42_000L, app.clock.uptimeMs())

        app.resetTestOverrides()
        assertSame(SystemMonotonicClock, app.clock)
        assertSame(DefaultDispatcherProvider, app.dispatchers)
        assertEquals("recreated_default", app.getOrCreateContainer { "recreated_default" })
    }

    @Test
    fun appCheckInitializer_isSafeIdempotentNoOpWithoutGoogleServicesJson() {
        assertFalse(AppCheckInitializer.isInstalled)
        assertFalse(AppCheckInitializer.initialize(context, intent = null))
        configureAppCheck(context, intent = null)
        configureAppCheck(context, intent = null)
        assertFalse(AppCheckInitializer.isInstalled)
    }

    @Test
    fun explicitFirebaseInit_enablesSafeAuthAndSafeFirestoreAndCleansUp() {
        val options = FirebaseOptions.Builder()
            .setApplicationId("1:123456789012:android:camerascouttest")
            .setProjectId("camerascout-unit-test")
            .setApiKey("fake-api-key-for-unit-test")
            .build()
        FirebaseApp.initializeApp(context, options)

        assertTrue(FirebaseBootstrap.isConfigured(context))
        assertNotNull(FirebaseBootstrap.safeAuth())
        assertNotNull(FirebaseBootstrap.safeFirestore(context))
    }

    @Test
    fun systemMonotonicClock_tracksRobolectricElapsedRealtime() {
        ShadowSystemClock.advanceBy(Duration.ofMillis(500L))
        val expected = SystemClock.elapsedRealtime()
        assertTrue("Expected positive Robolectric elapsedRealtime", expected > 0L)
        assertEquals(expected, SystemMonotonicClock.uptimeMs())
    }
}
