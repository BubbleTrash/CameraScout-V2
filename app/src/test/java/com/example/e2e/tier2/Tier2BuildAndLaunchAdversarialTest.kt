package com.example.e2e.tier2

import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.CameraScoutApplication
import com.example.MainActivity
import com.example.R
import com.example.core.firebase.FirebaseBootstrap
import com.example.data.auth.SessionState
import com.example.data.auth.ownerUserId
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import com.example.data.preferences.ThemeMode
import com.example.di.AppContainer
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.ui.UiTestTags
import com.example.util.AppCheckInitializer
import com.example.util.DetectionWindowRetentionEngine
import com.example.util.configureAppCheck
import com.example.util.formatUs
import com.example.util.uppercaseUs
import com.google.firebase.FirebaseApp
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Tier 2 (Failure, Resilience & Adversarial) E2E tests for:
 * - F01: Reproducible Build, Packaging & Release Security (7 tests)
 * - F02: Crash-Free Cold Launch & Offline-First Local/Guest Mode (7 tests)
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h640dp-xxhdpi")
class Tier2BuildAndLaunchAdversarialTest {

    @get:Rule
    val composeRule = createEmptyComposeRule()

    private fun resolveRepoRoot(): File {
        val cwd = File(".").canonicalFile
        return when {
            File(cwd, "app/build.gradle.kts").exists() -> cwd
            cwd.parentFile != null && File(cwd.parentFile, "app/build.gradle.kts").exists() -> cwd.parentFile!!
            File("/home/antigravity/CameraScout/app/build.gradle.kts").exists() -> File("/home/antigravity/CameraScout")
            else -> error("Unable to locate CameraScout repository root from $cwd")
        }
    }

    private fun withE2eRule(rule: CameraScoutE2eRule, block: (CameraScoutE2eRule) -> Unit) {
        rule.apply(
            object : Statement() {
                override fun evaluate() {
                    block(rule)
                }
            },
            Description.createTestDescription(javaClass, "e2e")
        ).evaluate()
    }

    // =========================================================================
    // F01: Reproducible Build, Packaging & Release Security (7 Adversarial Tests)
    // =========================================================================

    @Test
    fun e2e_t2_f01_01_releaseBuildEnablesR8MinificationShrinkingAndPreservesSigningConfigs() {
        val repoRoot = resolveRepoRoot()
        val appGradle = File(repoRoot, "app/build.gradle.kts").readText()
        val proguard = File(repoRoot, "app/proguard-rules.pro").readText()

        assertTrue("Release build must enable R8 minification", appGradle.contains("isMinifyEnabled = true"))
        assertTrue("Release build must enable resource shrinking", appGradle.contains("isShrinkResources = true"))
        assertTrue("Release build must reference proguard-rules.pro", appGradle.contains("proguard-rules.pro"))
        assertTrue("AI Studio release signingConfig must be preserved", appGradle.contains("create(\"release\")"))
        assertTrue("AI Studio debugConfig signingConfig must be preserved", appGradle.contains("create(\"debugConfig\")"))
        assertTrue(
            "Google Services plugin must warn rather than fail builds missing google-services.json",
            appGradle.contains("MissingGoogleServicesStrategy.WARN")
        )

        listOf(
            "com.example.CameraScoutApplication",
            "com.example.data.model.**",
            "com.itextpdf.**",
            "org.bouncycastle.**",
            "com.google.firebase.**"
        ).forEach { keepRule ->
            assertTrue("Missing R8 keep rule for '$keepRule' in proguard-rules.pro", proguard.contains(keepRule))
        }
    }

    @Test
    fun e2e_t2_f01_02_releaseBuildExcludesAppCheckDebugProviderAndUsesRecaptcha() {
        val repoRoot = resolveRepoRoot()
        val appGradle = File(repoRoot, "app/build.gradle.kts").readText()
        val releaseInstallerFile = File(repoRoot, "app/src/release/java/com/example/util/AppCheckPlatformInstaller.kt")

        assertTrue("Release AppCheckPlatformInstaller.kt must exist", releaseInstallerFile.exists())
        val releaseInstaller = releaseInstallerFile.readText()

        assertTrue(
            "AppCheck debug provider must be scoped strictly to debugImplementation",
            appGradle.contains("debugImplementation(libs.firebase.appcheck.debug)")
        )
        assertFalse(
            "AppCheck debug provider must NEVER be added via implementation()",
            appGradle.contains("implementation(libs.firebase.appcheck.debug)")
        )
        assertFalse(
            "AppCheck debug provider must NEVER be added via releaseImplementation()",
            appGradle.contains("releaseImplementation(libs.firebase.appcheck.debug)")
        )
        assertTrue(
            "Release build must wire RecaptchaAppCheckProviderFactory via releaseImplementation",
            appGradle.contains("releaseImplementation(libs.firebase.appcheck.recaptcha)")
        )
        assertTrue(
            "Release AppCheckPlatformInstaller must install RecaptchaAppCheckProviderFactory",
            releaseInstaller.contains("RecaptchaAppCheckProviderFactory")
        )
        assertFalse(
            "Release AppCheckPlatformInstaller must NEVER reference DebugAppCheckProviderFactory",
            releaseInstaller.contains("DebugAppCheckProviderFactory")
        )
        assertTrue(
            "Release applyDebugTokenIfPresent must hard-return false",
            releaseInstaller.contains("Boolean = false")
        )
    }

    @Test
    fun e2e_t2_f01_03_keepXmlProtectsDynamicallyResolvedStringResourcesFromShrinking() {
        val repoRoot = resolveRepoRoot()
        val keepXmlFile = File(repoRoot, "app/src/main/res/raw/keep.xml")
        assertTrue("res/raw/keep.xml must exist to guard dynamically resolved string IDs under R8", keepXmlFile.exists())

        val keepXml = keepXmlFile.readText()
        listOf(
            "@string/recaptcha_site_key",
            "@string/firestore_database_id",
            "@string/default_web_client_id"
        ).forEach { keptResource ->
            assertTrue("keep.xml must protect '$keptResource' from resource shrinking", keepXml.contains(keptResource))
        }
    }

    @Test
    fun e2e_t2_f01_04_manifestOmitsNeverForLocationFlagAndProtectsFileProvider() {
        val repoRoot = resolveRepoRoot()
        val manifest = File(repoRoot, "app/src/main/AndroidManifest.xml").readText()
        val filePaths = File(repoRoot, "app/src/main/res/xml/file_paths.xml").readText()

        assertFalse(
            "AndroidManifest must NOT set neverForLocation on BLUETOOTH_SCAN (would strip AirTag/Tile tracker beacons)",
            manifest.contains("neverForLocation")
        )
        assertTrue("Manifest must register CameraScoutApplication", manifest.contains("android:name=\".CameraScoutApplication\""))
        assertTrue("Manifest must restrict FileProvider exported=false", manifest.contains("android:exported=\"false\""))
        assertTrue("Manifest must enable grantUriPermissions on FileProvider", manifest.contains("android:grantUriPermissions=\"true\""))
        assertTrue("file_paths.xml must scope FileProvider to audit_reports/", filePaths.contains("audit_reports/"))

        val context = ApplicationProvider.getApplicationContext<Context>()
        assertTrue("Runtime Application must be CameraScoutApplication", context is CameraScoutApplication)
        val providerInfo = context.packageManager.resolveContentProvider("${context.packageName}.fileprovider", 0)
        assertNotNull("FileProvider must be registered for ${context.packageName}.fileprovider", providerInfo)
        assertFalse("FileProvider must never be exported", providerInfo!!.exported)
        assertTrue("FileProvider must grant temporary URI permissions", providerInfo.grantUriPermissions)
    }

    @Test
    fun e2e_t2_f01_05_legacyMultiMegabyteGibberishJpegAssetsAreRemovedAndVectorIconsLoad() {
        val repoRoot = resolveRepoRoot()
        val resDir = File(repoRoot, "app/src/main/res")
        val legacyJpegs = resDir.walkTopDown()
            .filter { it.isFile && (it.extension.equals("jpg", ignoreCase = true) || it.extension.equals("jpeg", ignoreCase = true)) }
            .toList()

        assertTrue(
            "Zero legacy JPEG assets may remain under app/src/main/res (found: ${legacyJpegs.map { it.name }})",
            legacyJpegs.isEmpty()
        )

        val app = ApplicationProvider.getApplicationContext<Context>()
        assertNotNull("Vector ic_launcher_background must load", ContextCompat.getDrawable(app, R.drawable.ic_launcher_background))
        assertNotNull("Vector ic_launcher_foreground must load", ContextCompat.getDrawable(app, R.drawable.ic_launcher_foreground))
        assertNotNull("Vector ic_launcher_monochrome must load", ContextCompat.getDrawable(app, R.drawable.ic_launcher_monochrome))
    }

    @Test
    fun e2e_t2_f01_06_supersededLegacyMonolithScreensAndGodViewModelAreEliminated() {
        val repoRoot = resolveRepoRoot()
        val mainJavaDir = File(repoRoot, "app/src/main/java")
        val legacyFileNames = listOf(
            "OpticalScannerScreen.kt",
            "AiObjectDetectionCameraScreen.kt",
            "AuthScreen.kt",
            "FirstScanOnboardingOverlay.kt",
            "CovertSettingsScreen.kt",
            "PrivacyDashboardScreen.kt",
            "MultiSensorRadarScreen.kt",
            "DeviceSignatureDatabaseScreen.kt",
            "CameraScoutViewModel.kt"
        )
        val existingSourceNames = mainJavaDir.walkTopDown().filter { it.isFile }.map { it.name }.toSet()
        for (legacy in legacyFileNames) {
            assertFalse("Superseded legacy source file '$legacy' must not exist", legacy in existingSourceNames)
        }

        val legacyClasses = listOf(
            "com.example.ui.screens.OpticalScannerScreenKt",
            "com.example.ui.screens.AiObjectDetectionCameraScreenKt",
            "com.example.ui.screens.AuthScreenKt",
            "com.example.ui.screens.PrivacyDashboardScreenKt",
            "com.example.ui.screens.MultiSensorRadarScreenKt",
            "com.example.ui.viewmodel.CameraScoutViewModel"
        )
        for (fqcn in legacyClasses) {
            try {
                Class.forName(fqcn)
                fail("Superseded legacy class '$fqcn' must not be present on classpath")
            } catch (_: ClassNotFoundException) {
                // Expected removal
            }
        }
    }

    @Test
    fun e2e_t2_f01_07_roomV2SchemaArtifactsExportedAndGradleWrapperConfigured() {
        val repoRoot = resolveRepoRoot()
        val schemaDir = File(repoRoot, "app/schemas/com.example.data.local.CameraScoutSignatureDatabase")
        val v1Schema = File(schemaDir, "1.json")
        val v2Schema = File(schemaDir, "2.json")

        assertTrue("Room v1 exported schema 1.json must exist", v1Schema.exists())
        assertTrue("Room v2 exported schema 2.json must exist", v2Schema.exists())

        val v2Json = JSONObject(v2Schema.readText())
        val dbObj = v2Json.getJSONObject("database")
        assertEquals(2, dbObj.getInt("version"))
        val entities = dbObj.getJSONArray("entities")
        val tableNames = (0 until entities.length()).map { entities.getJSONObject(it).getString("tableName") }.toSet()
        assertTrue("v2 schema must contain device_signatures", "device_signatures" in tableNames)
        assertTrue("v2 schema must contain scan_logs", "scan_logs" in tableNames)

        val wrapperProps = File(repoRoot, "gradle/wrapper/gradle-wrapper.properties").readText()
        assertTrue("Gradle wrapper must pin reproducible Gradle 9.3.1", wrapperProps.contains("gradle-9.3.1"))
    }

    // =========================================================================
    // F02: Crash-Free Cold Launch & Offline-First Local/Guest Mode (7 Tests)
    // =========================================================================

    @Test
    fun e2e_t2_f02_01_missingGoogleServicesJsonNeverCrashesBootstrapOrAppCheck() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        FirebaseApp.getApps(context).toList().forEach { runCatching { it.delete() } }
        AppCheckInitializer.resetForTesting()

        assertFalse("Unconfigured build must report FirebaseBootstrap.isConfigured == false", FirebaseBootstrap.isConfigured(context))
        assertNull("Unconfigured build must resolve null default_web_client_id", FirebaseBootstrap.resolveWebClientId(context))
        assertNull("Unconfigured build must return null safeAuth()", FirebaseBootstrap.safeAuth())
        assertNull("Unconfigured build must return null safeFirestore()", FirebaseBootstrap.safeFirestore(context))

        // Repeated AppCheck calls without google-services.json must be clean idempotent no-ops
        assertFalse(AppCheckInitializer.initialize(context, intent = null))
        configureAppCheck(context, intent = null)
        configureAppCheck(context, intent = null)
        assertFalse("AppCheckInitializer must remain uninstalled when Firebase is unconfigured", AppCheckInitializer.isInstalled)
    }

    @Test
    fun e2e_t2_f02_02_offlineColdLaunchEntersLocalGuestScannerWithoutAuthBlocker() {
        withE2eRule(
            CameraScoutE2eRule(
                grantAllPermissionsOnStart = true,
                completeOnboardingOnStart = true,
                cloudAvailable = false
            )
        ) { e2e ->
            ActivityScenario.launch(MainActivity::class.java).use {
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    composeRule.onAllNodesWithTag(UiTestTags.SCANNER_VIEWPORT).fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()
                composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SCAN).assertIsDisplayed()
                composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).assertIsDisplayed()
                composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).assertIsDisplayed()
                composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SIGNATURES).assertIsDisplayed()

                assertEquals(SessionState.LocalGuest, e2e.authRepo.sessionState.value)
                assertEquals(SessionState.LOCAL_GUEST_OWNER_ID, e2e.authRepo.sessionState.value.ownerUserId)
                assertTrue(
                    "Cold launch must NOT block entry behind a sign-in button on scanner launch",
                    composeRule.onAllNodesWithTag(UiTestTags.SETTINGS_SIGN_IN_BTN).fetchSemanticsNodes().isEmpty()
                )
            }
        }
    }

    @Test
    fun e2e_t2_f02_03_offlineGuestCanTraverseAllFourTabsAndSettingsWithoutNetworkOrFirebase() {
        withE2eRule(
            CameraScoutE2eRule(
                grantAllPermissionsOnStart = true,
                completeOnboardingOnStart = true,
                cloudAvailable = false
            )
        ) { _ ->
            ActivityScenario.launch(MainActivity::class.java).use {
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    composeRule.onAllNodesWithTag(UiTestTags.SCANNER_VIEWPORT).fetchSemanticsNodes().isNotEmpty()
                }

                composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).performClick()
                composeRule.onNodeWithTag(UiTestTags.MAG_LIVE_VALUE).assertIsDisplayed()

                composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
                composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertIsDisplayed()

                composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SIGNATURES).performClick()
                composeRule.onNodeWithTag(UiTestTags.SIG_LIST).assertIsDisplayed()

                composeRule.onNodeWithTag(UiTestTags.TOP_BAR_SETTINGS).performClick()
                composeRule.onNodeWithTag(UiTestTags.SETTINGS_ACCOUNT_CARD).performScrollTo().assertIsDisplayed()
                composeRule.onNodeWithTag(UiTestTags.TOP_BAR_BACK).performClick()

                composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SCAN).performClick()
                composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()
            }
        }
    }

    @Test
    fun e2e_t2_f02_04_coldLaunchUnderTurkishLocaleNeverCorruptsEnumsOrTags() {
        E2eHardwareShadows.withDefaultLocale("tr-TR") {
            assertEquals("OPTICAL_IR", "optical_ir".uppercaseUs())
            assertEquals(DetectionType.OPTICAL_IR, DetectionType.fromCode("optical_ir"))
            assertEquals(DetectionType.AI_VISION, DetectionType.fromCode("ai_vision"))
            assertEquals(ThreatLevel.CRITICAL, ThreatLevel.fromCode("critical"))
            assertEquals(ScanLogStatus.ACTIVE, ScanLogStatus.fromCode("active"))
            assertFalse(UiTestTags.scannerMode("IR_THERMAL").contains('\u0131'))

            withE2eRule(
                CameraScoutE2eRule(
                    grantAllPermissionsOnStart = true,
                    completeOnboardingOnStart = true,
                    cloudAvailable = false
                )
            ) { e2e ->
                ActivityScenario.launch(MainActivity::class.java).use {
                    composeRule.waitUntil(timeoutMillis = 5_000L) {
                        composeRule.onAllNodesWithTag(UiTestTags.SCANNER_VIEWPORT).fetchSemanticsNodes().isNotEmpty()
                    }
                    composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
                    composeRule.waitForIdle()
                    assertEquals(ThemeMode.COVERT_STEALTH, e2e.container.covertRuntimeState.value.themeMode)

                    composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
                    composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertIsDisplayed()
                }
            }
        }
    }

    @Test
    fun e2e_t2_f02_05_coldLaunchUnderGermanCommaDecimalLocaleFormatsTelemetryWithDotDecimal() {
        E2eHardwareShadows.withDefaultLocale("de-DE") {
            assertEquals("114.6", 114.6.formatUs(1))
            val presets = DetectionWindowRetentionEngine.buildHardwareZoomPresets(3.5f)
            assertTrue("Zoom labels under de-DE must use dot-decimal", presets.any { it.second == "3.5x" })
            assertTrue("Zoom labels must never emit comma-decimal", presets.none { it.second.contains(',') })

            withE2eRule(
                CameraScoutE2eRule(
                    grantAllPermissionsOnStart = true,
                    completeOnboardingOnStart = true,
                    cloudAvailable = false
                )
            ) { e2e ->
                runBlocking {
                    e2e.scanLogStore.createLog(
                        SessionState.LOCAL_GUEST_OWNER_ID,
                        ScanLog.create(
                            id = "de_mag_1",
                            title = "Transformer Spike DE",
                            detectionType = DetectionType.MAGNETIC_EMF,
                            threatLevel = ThreatLevel.HIGH,
                            peakMagnitudeUt = 114.6,
                            createdAtEpochMs = e2e.clock.wallTimeMs()
                        )
                    ).getOrThrow()
                }

                ActivityScenario.launch(MainActivity::class.java).use {
                    composeRule.waitUntil(timeoutMillis = 5_000L) {
                        composeRule.onAllNodesWithTag(UiTestTags.NAV_TAB_REPORTS).fetchSemanticsNodes().isNotEmpty()
                    }
                    composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
                    composeRule.waitUntil(timeoutMillis = 5_000L) {
                        composeRule.onAllNodesWithText("114.6", substring = true).fetchSemanticsNodes().isNotEmpty()
                    }
                    composeRule.onNodeWithText("114.6", substring = true).assertIsDisplayed()
                    assertTrue(
                        "Telemetry must never render German comma-decimal '114,6'",
                        composeRule.onAllNodesWithText("114,6", substring = true).fetchSemanticsNodes().isEmpty()
                    )
                }
            }
        }
    }

    @Test
    fun e2e_t2_f02_06_activityRecreationPreservesOfflineGuestStateWithoutCrash() {
        withE2eRule(
            CameraScoutE2eRule(
                grantAllPermissionsOnStart = true,
                completeOnboardingOnStart = true,
                cloudAvailable = false
            )
        ) { e2e ->
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    composeRule.onAllNodesWithTag(UiTestTags.NAV_TAB_REPORTS).fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
                composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertIsDisplayed()

                scenario.recreate()

                composeRule.waitUntil(timeoutMillis = 5_000L) {
                    composeRule.onAllNodesWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).fetchSemanticsNodes().isNotEmpty()
                }
                composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertIsDisplayed()
                assertEquals(SessionState.LocalGuest, e2e.authRepo.sessionState.value)
            }
        }
    }

    @Test
    fun e2e_t2_f02_07_defaultContainerBootstrapWithoutTestOverrideWorksOffline() {
        val app = ApplicationProvider.getApplicationContext<CameraScoutApplication>()
        FirebaseApp.getApps(app).toList().forEach { runCatching { it.delete() } }
        app.resetTestOverrides()

        val defaultContainer = AppContainer.createDefault(app)
        try {
            assertEquals(SessionState.LocalGuest, defaultContainer.authSessionRepository.sessionState.value)
            assertFalse("Default container offline must report isCloudAvailable == false", defaultContainer.authSessionRepository.isCloudAvailable)
            assertFalse("Default container offline must report visionAiPort.isCloudConfigured == false", defaultContainer.visionAiPort.isCloudConfigured)
        } finally {
            defaultContainer.release()
            app.resetTestOverrides()
        }
    }
}
