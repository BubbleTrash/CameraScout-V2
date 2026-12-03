package com.example.e2e.tier1

import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import com.example.CameraScoutApplication
import com.example.MainActivity
import com.example.core.clock.SystemMonotonicClock
import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.core.firebase.FirebaseBootstrap
import com.example.data.auth.SessionState
import com.example.data.auth.ownerUserId
import com.example.data.model.UltrasonicSonarMode
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.FakeMonotonicClock
import com.example.e2e.harness.TestDispatcherProvider
import com.example.util.AppCheckInitializer
import com.example.util.configureAppCheck
import com.example.util.formatHexUs
import com.example.util.formatUs
import com.example.util.lowercaseUs
import com.example.util.uppercaseUs
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Tier 1 Functional & Boundary (Category-Partitioning + BVA) E2E Suite:
 * - F01: Reproducible Build, Packaging & Release Security (`e2e_t1_f01_01`..`07`)
 * - F02: Crash-Free Cold Launch & Offline-First Local/Guest Mode (`e2e_t1_f02_01`..`07`)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier1BuildAndLaunchTest {

    @get:Rule
    val e2e = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        cloudAvailable = false,
        useFakeSonarPort = true
    )

    @Before
    fun clearFirebaseStateBefore() {
        clearFirebaseApps()
        AppCheckInitializer.resetForTesting()
    }

    @After
    fun clearFirebaseStateAfter() {
        clearFirebaseApps()
        AppCheckInitializer.resetForTesting()
    }

    private fun clearFirebaseApps() {
        FirebaseApp.getApps(e2e.app).toList().forEach { app ->
            runCatching { app.delete() }
        }
    }

    private fun locateProjectRoot(): File {
        val cwd = File(System.getProperty("user.dir") ?: ".").absoluteFile
        return when {
            File(cwd, "settings.gradle.kts").exists() -> cwd
            cwd.parentFile != null && File(cwd.parentFile, "settings.gradle.kts").exists() -> cwd.parentFile!!
            else -> File("/home/antigravity/CameraScout")
        }
    }

    // =========================================================================
    // F01: Reproducible Build, Packaging & Release Security (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f01_01_gradleWrapperAndBuildConfigPinSdk36AndPreserveAiStudioSigningConfigs() {
        val root = locateProjectRoot()
        val wrapperProps = File(root, "gradle/wrapper/gradle-wrapper.properties").readText()
        val appBuild = File(root, "app/build.gradle.kts").readText()
        val gradleProps = File(root, "gradle.properties").readText()
        val gitignore = File(root, ".gitignore").readText()

        assertTrue(
            "Gradle wrapper must pin Gradle 9.3.1",
            wrapperProps.contains("gradle-9.3.1-bin.zip")
        )
        assertTrue(
            "app/build.gradle.kts must target Android SDK 36.1",
            appBuild.contains("release(36)") && appBuild.contains("minorApiLevel = 1")
        )
        assertTrue("minSdk must remain 24", appBuild.contains("minSdk = 24"))
        assertTrue("targetSdk must be 36", appBuild.contains("targetSdk = 36"))
        assertTrue(
            "AI Studio release and debugConfig signingConfigs must be preserved",
            appBuild.contains("create(\"release\")") && appBuild.contains("create(\"debugConfig\")")
        )
        assertTrue(
            "Release buildType must enable R8 minification and resource shrinking",
            appBuild.contains("isMinifyEnabled = true") && appBuild.contains("isShrinkResources = true")
        )
        assertTrue(
            "gradle.properties must keep googleServices.missing.passthrough=true",
            gradleProps.contains("googleServices.missing.passthrough=true")
        )
        assertTrue(
            ".gitignore must exclude local debug.keystore",
            gitignore.lines().any { it.trim() == "debug.keystore" }
        )
    }

    @Test
    fun e2e_t1_f01_02_appCheckDebugDependencyIsScopedToDebugImplementationAndReleaseUsesRecaptcha() {
        val root = locateProjectRoot()
        val appBuild = File(root, "app/build.gradle.kts").readText()
        val debugInstaller = File(
            root,
            "app/src/debug/java/com/example/util/AppCheckPlatformInstaller.kt"
        ).readText()
        val releaseInstaller = File(
            root,
            "app/src/release/java/com/example/util/AppCheckPlatformInstaller.kt"
        ).readText()

        assertTrue(
            "firebase-appcheck-debug must be scoped strictly to debugImplementation",
            appBuild.contains("debugImplementation(libs.firebase.appcheck.debug)")
        )
        assertFalse(
            "firebase-appcheck-debug must NEVER be included via implementation(...)",
            appBuild.contains("implementation(libs.firebase.appcheck.debug)")
        )
        assertTrue(
            "releaseImplementation must wire firebase-appcheck-recaptcha",
            appBuild.contains("releaseImplementation(libs.firebase.appcheck.recaptcha)")
        )
        assertTrue(
            "Debug installer must use DebugAppCheckProviderFactory with non-blocking apply()",
            debugInstaller.contains("DebugAppCheckProviderFactory") && debugInstaller.contains(".apply()")
        )
        assertFalse(
            "Debug installer must never call blocking SharedPreferences.commit()",
            debugInstaller.contains(".commit()")
        )
        assertTrue(
            "Release installer must use RecaptchaAppCheckProviderFactory and never reference debug factory",
            releaseInstaller.contains("RecaptchaAppCheckProviderFactory") &&
                !releaseInstaller.contains("DebugAppCheckProviderFactory")
        )
    }

    @Test
    fun e2e_t1_f01_03_proguardRulesKeepDomainModelsRoomCameraXAndIText7() {
        val root = locateProjectRoot()
        val proguard = File(root, "app/proguard-rules.pro").readText()

        val requiredDirectives = listOf(
            "-keep class com.example.CameraScoutApplication",
            "-keep class com.example.data.model.**",
            "-keep class com.example.data.local.**",
            "-keep class com.example.data.preferences.**",
            "-keep class * extends androidx.room.RoomDatabase",
            "-keep class androidx.camera.camera2.Camera2Config\$DefaultProvider",
            "-keep class com.itextpdf.**",
            "-keep class org.bouncycastle.**"
        )
        for (directive in requiredDirectives) {
            assertTrue("Missing mandatory ProGuard rule: $directive", proguard.contains(directive))
        }
    }

    @Test
    fun e2e_t1_f01_04_roomExportedSchemasExistForVersions1And2WithCompositeKeys() {
        val root = locateProjectRoot()
        val schemaDir = File(root, "app/schemas/com.example.data.local.CameraScoutSignatureDatabase")
        val v1File = File(schemaDir, "1.json")
        val v2File = File(schemaDir, "2.json")

        assertTrue("Room schema 1.json must be exported for MIGRATION_1_2", v1File.exists())
        assertTrue("Room schema 2.json must be exported", v2File.exists())

        val v1Json = JSONObject(v1File.readText())
        val v2Json = JSONObject(v2File.readText())
        assertEquals(1, v1Json.getJSONObject("database").getInt("version"))
        assertEquals(2, v2Json.getJSONObject("database").getInt("version"))

        val v2Entities = v2Json.getJSONObject("database").getJSONArray("entities")
        val tableNames = mutableSetOf<String>()
        val pkByTable = mutableMapOf<String, List<String>>()
        for (i in 0 until v2Entities.length()) {
            val entity = v2Entities.getJSONObject(i)
            val tableName = entity.getString("tableName")
            tableNames.add(tableName)
            val pkCols = entity.getJSONObject("primaryKey").getJSONArray("columnNames")
            pkByTable[tableName] = List(pkCols.length()) { idx -> pkCols.getString(idx) }
        }
        assertEquals(setOf("device_signatures", "scan_logs"), tableNames)
        assertEquals(listOf("id", "ownerUserId"), pkByTable["device_signatures"])
        assertEquals(listOf("id", "ownerUserId"), pkByTable["scan_logs"])
    }

    @Test
    fun e2e_t1_f01_05_androidManifestDeclaresApplicationFileProviderAndCleanPermissions() {
        val root = locateProjectRoot()
        val manifestText = File(root, "app/src/main/AndroidManifest.xml").readText()

        assertEquals(
            "Application must be CameraScoutApplication",
            CameraScoutApplication::class.java,
            e2e.app.javaClass
        )
        assertTrue(
            "Manifest must declare .CameraScoutApplication",
            manifestText.contains("android:name=\".CameraScoutApplication\"")
        )
        assertTrue(
            "Manifest must declare exported MainActivity launcher",
            manifestText.contains("android:name=\".MainActivity\"") &&
                manifestText.contains("android.intent.action.MAIN") &&
                manifestText.contains("android.intent.category.LAUNCHER")
        )
        assertTrue(
            "Manifest must register non-exported FileProvider with grantUriPermissions=true",
            manifestText.contains("androidx.core.content.FileProvider") &&
                manifestText.contains("android:exported=\"false\"") &&
                manifestText.contains("android:grantUriPermissions=\"true\"")
        )
        assertFalse(
            "BLUETOOTH_SCAN must NOT declare neverForLocation so BLE trackers are never filtered by OS",
            manifestText.contains("neverForLocation")
        )
        assertTrue(
            "Legacy BLUETOOTH permissions must cap maxSdkVersion=30",
            manifestText.contains("android:maxSdkVersion=\"30\"")
        )

        val pm = e2e.app.packageManager
        val pkgInfo = pm.getPackageInfo(e2e.app.packageName, PackageManager.GET_PROVIDERS)
        val fileProvider = pkgInfo.providers?.firstOrNull {
            it.authority == "${e2e.app.packageName}.fileprovider"
        }
        assertNotNull("FileProvider authority must resolve via PackageManager", fileProvider)
        assertFalse("FileProvider must never be exported", fileProvider!!.exported)
    }

    @Test
    fun e2e_t1_f01_06_fileProviderPathsXmlRestrictsSharingStrictlyToAuditReportsCacheDir() {
        val root = locateProjectRoot()
        val filePathsXml = File(root, "app/src/main/res/xml/file_paths.xml").readText()

        assertTrue(
            "file_paths.xml must expose cache-path audit_reports/",
            filePathsXml.contains("<cache-path") && filePathsXml.contains("path=\"audit_reports/\"")
        )
        assertFalse("file_paths.xml must not expose root-path", filePathsXml.contains("root-path"))
        assertFalse("file_paths.xml must not expose external-path", filePathsXml.contains("external-path"))
        assertFalse("file_paths.xml must not expose files-path", filePathsXml.contains("files-path"))
    }

    @Test
    fun e2e_t1_f01_07_localeFormattersEnforceDotDecimalAndAsciiCaseAcrossBoundaryLocales() {
        val locales = listOf("en-US", "de-DE", "fr-FR", "tr-TR", "az-AZ")
        for (tag in locales) {
            E2eHardwareShadows.withDefaultLocale(tag) {
                assertEquals("Dot decimal required under $tag", "104.7", 104.7f.formatUs(1))
                assertEquals("Two decimals required under $tag", "0.00", 0.0.formatUs(2))
                assertEquals("Negative float formatting under $tag", "-48.5", (-48.5f).formatUs(1))
                assertEquals("Hex min byte under $tag", "00", 0x00.toByte().formatHexUs())
                assertEquals("Hex max byte under $tag", "FF", 0xFF.toByte().formatHexUs())
                assertEquals("ASCII uppercase under $tag", "INFRARED_IR", "infrared_ir".uppercaseUs())
                assertEquals("ASCII lowercase under $tag", "ir_thermal", "IR_THERMAL".lowercaseUs())
                assertFalse("No Turkish dotless-i leak under $tag", "IR_THERMAL".lowercaseUs().contains('\u0131'))
            }
        }
    }

    // =========================================================================
    // F02: Crash-Free Cold Launch & Offline-First Local/Guest Mode (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f02_01_firebaseBootstrapReturnsOfflineSafeDefaultsWithoutGoogleServicesJson() {
        assertFalse(FirebaseBootstrap.isConfigured(e2e.app))
        assertFalse(e2e.app.isFirebaseConfigured)
        assertNull(FirebaseBootstrap.resolveWebClientId(e2e.app))
        assertNull(FirebaseBootstrap.safeAuth())
        assertNull(FirebaseBootstrap.safeFirestore(e2e.app))
        assertNotNull(
            "firebase_applet_config.xml should supply firestore_database_id",
            FirebaseBootstrap.resolveFirestoreDatabaseId(e2e.app)
        )
    }

    @Test
    fun e2e_t1_f02_02_appCheckInitializerIsIdempotentNoOpWhenFirebaseUnconfigured() {
        assertFalse(AppCheckInitializer.isInstalled)
        assertFalse(AppCheckInitializer.initialize(e2e.app, intent = null))
        assertFalse(AppCheckInitializer.initialize(e2e.app, intent = Intent()))
        configureAppCheck(e2e.app, intent = null)
        assertFalse(AppCheckInitializer.isInstalled)
    }

    @Test
    fun e2e_t1_f02_03_firebaseBootstrapTransitionsCleanlyWhenExplicitlyInitializedAndDeleted() {
        val options = FirebaseOptions.Builder()
            .setApplicationId("1:123456789012:android:camerascouttier1")
            .setProjectId("camerascout-tier1-test")
            .setApiKey("test-only-api-key")
            .build()
        val firebaseApp = FirebaseApp.initializeApp(e2e.app, options)
        assertNotNull(firebaseApp)

        assertTrue(FirebaseBootstrap.isConfigured(e2e.app))
        assertNotNull(FirebaseBootstrap.safeAuth())
        assertNotNull(FirebaseBootstrap.safeFirestore(e2e.app))

        firebaseApp.delete()
        assertFalse(FirebaseBootstrap.isConfigured(e2e.app))
        assertNull(FirebaseBootstrap.safeAuth())
        assertNull(FirebaseBootstrap.safeFirestore(e2e.app))
    }

    @Test
    fun e2e_t1_f02_04_applicationContainerAndClockOverrideSeamsPreserveSingletonSemantics() {
        val originalContainer = e2e.container
        try {
            e2e.app.resetTestOverrides()
            var invocations = 0
            val first = e2e.app.getOrCreateContainer {
                invocations++
                "singleton_value"
            }
            val second = e2e.app.getOrCreateContainer {
                invocations++
                "second_ignored"
            }
            assertEquals("singleton_value", first)
            assertEquals("singleton_value", second)
            assertEquals(1, invocations)

            e2e.app.setContainerFactoryOverride { "factory_override" }
            assertEquals("factory_override", e2e.app.getOrCreateContainer { "ignored" })

            val customClock = FakeMonotonicClock(initialUptimeMs = 77_000L)
            val customDispatchers = TestDispatcherProvider()
            e2e.app.clock = customClock
            e2e.app.dispatchers = customDispatchers
            assertEquals(77_000L, e2e.app.clock.uptimeMs())
            assertSame(customDispatchers, e2e.app.dispatchers)

            e2e.app.resetTestOverrides()
            assertSame(SystemMonotonicClock, e2e.app.clock)
            assertSame(DefaultDispatcherProvider, e2e.app.dispatchers)
            assertTrue(SystemMonotonicClock.uptimeMs() <= SystemClock.elapsedRealtime() + 50L)
        } finally {
            e2e.app.setContainerOverride(originalContainer)
        }
    }

    @Test
    fun e2e_t1_f02_05_sessionStateLocalGuestAndAuthenticatedOwnerUserIdContract() {
        val guest: SessionState = SessionState.LocalGuest
        assertEquals("local_guest", SessionState.LOCAL_GUEST_OWNER_ID)
        assertEquals("local_guest", guest.ownerUserId)

        val authFull: SessionState = SessionState.Authenticated(
            uid = "uid_alpha_99",
            email = "auditor@example.com",
            displayName = "Field Auditor"
        )
        assertEquals("uid_alpha_99", authFull.ownerUserId)

        val authMinimal: SessionState = SessionState.Authenticated(
            uid = "uid_min_01",
            email = null,
            displayName = null
        )
        assertEquals("uid_min_01", authMinimal.ownerUserId)
    }

    @Test
    fun e2e_t1_f02_06_coldLaunchMainActivityOfflineWithoutGoogleServicesEntersLocalGuestWithoutCrash() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            assertEquals(SessionState.LocalGuest, e2e.authRepo.sessionState.value)
            assertFalse(e2e.authRepo.isCloudAvailable)
            scenario.onActivity { activity ->
                assertFalse("MainActivity must remain active after offline cold launch", activity.isFinishing)
                assertNotNull("Window decorView must be attached", activity.window?.decorView)
            }
        }
    }

    @Test
    fun e2e_t1_f02_07_coldLaunchMainActivityBindsLifecycleSensorCoordinatorAndCleansUpOnStop() {
        val fakeSonar = e2e.fakeSonar!!
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            e2e.container.lifecycleSensorCoordinator.setActiveSensorSurface(true)
            fakeSonar.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
            assertEquals(UltrasonicSonarMode.ACTIVE_CHIRP, fakeSonar.sonarMode.value)

            val callsBeforeStop = fakeSonar.pauseOrStopCalls
            scenario.moveToState(Lifecycle.State.CREATED) // Dispatches ON_PAUSE -> ON_STOP

            assertTrue(
                "MainActivity ON_STOP must invoke LifecycleSensorCoordinator -> acousticSonar.onPauseOrStop()",
                fakeSonar.pauseOrStopCalls > callsBeforeStop
            )
            assertEquals(
                "Sonar must drop to STANDBY on MainActivity ON_STOP",
                UltrasonicSonarMode.STANDBY,
                fakeSonar.sonarMode.value
            )
        }
    }
}
