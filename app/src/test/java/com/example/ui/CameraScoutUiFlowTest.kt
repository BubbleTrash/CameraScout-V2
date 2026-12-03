package com.example.ui

import android.Manifest
import android.app.Application
import android.content.Context
import android.view.WindowManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.doubleClick
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.click
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.test.core.app.ApplicationProvider
import com.example.CameraScoutApplication
import com.example.MainActivity
import com.example.core.clock.FakeMonotonicClock
import com.example.core.dispatchers.TestDispatcherProvider
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.auth.AuthSessionRepository
import com.example.data.auth.SessionState
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.local.DeviceSignatureRepository
import com.example.data.network.NetworkReconnectSource
import com.example.data.pdf.PdfGenerationService
import com.example.data.preferences.PreferencesRepository
import com.example.data.repository.OfflineFirstDeviceSignatureStore
import com.example.data.repository.OfflineFirstScanLogRepository
import com.example.data.sensors.CameraScoutLifecycleSensorCoordinator
import com.example.data.sensors.MagnetometerSensorManager
import com.example.data.sensors.ProximityLightSensorManager
import com.example.data.sensors.WirelessSpectrumScanner
import com.example.di.AlertFeedbackController
import com.example.di.AppContainer
import com.example.util.MultiModalFusionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w360dp-h640dp-xxhdpi")
class CameraScoutUiFlowTest {

    private lateinit var testContainer: AppContainer
    private lateinit var testDb: CameraScoutSignatureDatabase
    private lateinit var tempDir: File

    @get:Rule(order = 0)
    val containerRule = object : org.junit.rules.ExternalResource() {
        override fun before() {
            tempDir = kotlin.io.path.createTempDirectory("camerascout_ui_test").toFile()
            val app = ApplicationProvider.getApplicationContext<CameraScoutApplication>()
            shadowOf(app).grantPermissions(Manifest.permission.CAMERA)

            val clock = FakeMonotonicClock(currentUptimeMs = 10_000L, currentWallTimeMs = 1_700_000_000_000L)
            testDb = CameraScoutSignatureDatabase.buildInMemory(app)
            val dsFile = File(tempDir, "prefs.preferences_pb")
            val ds = PreferenceDataStoreFactory.create(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                produceFile = { dsFile }
            )
            val prefsRepo = PreferencesRepository(ds)
            val authRepo = FakeAuthRepo()
            val scanLogStore = OfflineFirstScanLogRepository(testDb.scanLogDao(), cloudPort = null, clock = clock)
            val sigStore = OfflineFirstDeviceSignatureStore(
                localRepository = DeviceSignatureRepository(testDb.deviceSignatureDao()),
                cloudPortProvider = { null },
                clock = clock
            )
            val mag = MagnetometerSensorManager(app, clock = clock)
            val rf = WirelessSpectrumScanner(app, clock = clock)
            val sonar = ProximityLightSensorManager(app, clock = clock)
            val coord = CameraScoutLifecycleSensorCoordinator(mag, rf, sonar)
            val reconnect = object : NetworkReconnectSource {
                override fun observeNetworkReconnects(): Flow<Unit> = MutableSharedFlow()
            }

            testContainer = AppContainer(
                appContext = app,
                clock = clock,
                dispatchers = com.example.core.dispatchers.DefaultDispatcherProvider,
                database = testDb,
                preferencesRepository = prefsRepo,
                authSessionRepository = authRepo,
                scanLogStore = scanLogStore,
                deviceSignatureStore = sigStore,
                pdfExporter = PdfGenerationService(app),
                visionAiPort = AiObjectRecognitionService(appContext = null, clock = clock),
                fusionEngine = MultiModalFusionEngine(),
                magnetometerSource = mag,
                wirelessScanner = rf,
                acousticSonar = sonar,
                lifecycleSensorCoordinator = coord,
                networkReconnectSource = reconnect,
                alertFeedback = AlertFeedbackController(app)
            )
            app.setContainerOverride(testContainer)
        }

        override fun after() {
            testContainer.release()
            testDb.close()
            ApplicationProvider.getApplicationContext<CameraScoutApplication>().resetTestOverrides()
            tempDir.deleteRecursively()
        }
    }

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    private class FakeAuthRepo : AuthSessionRepository {
        private val _state = MutableStateFlow<SessionState>(SessionState.LocalGuest)
        override val sessionState: StateFlow<SessionState> = _state.asStateFlow()
        override val isCloudAvailable: Boolean = false
        override suspend fun signInWithGoogle(activityContext: Context): Result<SessionState.Authenticated> =
            Result.failure(IllegalStateException("Offline test mode"))
        override suspend fun signOut(activityContext: Context): Result<Unit> {
            _state.value = SessionState.LocalGuest
            return Result.success(Unit)
        }
    }

    @Test
    fun offlineColdLaunchFieldGuideCovertInterlockAndNavigationWorkEndToEnd() {
        // 1. Fresh install launches straight into offline LocalGuest + 3-step FieldGuideSheet
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag("onboarding_scrim").assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 1 of 3")

        // Step 1 Try-It preset applies WITHOUT abandoning Steps 2 & 3!
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_PRESET_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_SHEET).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 1 of 3")

        // Step 1 -> Step 2 -> Step 3 -> Done
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_NEXT_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 2 of 3")
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_NEXT_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_STEP_INDICATOR).assertTextContains("Step 3 of 3")
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_DONE_BTN).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isEmpty()
        }

        // 2. Unified Scanner is displayed with 4-tab navigation bar (no blocking AuthScreen)
        composeRule.onNodeWithTag(UiTestTags.SCANNER_VIEWPORT).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SCAN).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SIGNATURES).assertIsDisplayed()

        // 3. Covert Mode toggle dims window brightness, blocks torch without override, and Blackout Veil requires double-tap
        composeRule.activityRule.scenario.onActivity { act ->
            val lp = act.window.attributes
            lp.screenBrightness = 0.75f
            act.window.attributes = lp
        }
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()

        var covertBrightness = 1f
        composeRule.activityRule.scenario.onActivity { act ->
            covertBrightness = act.window.attributes.screenBrightness
        }
        assertTrue("Expected Covert brightness <= 0.15f, was $covertBrightness", covertBrightness in 0.01f..0.15f)

        // Torch tap in Covert Mode opens emission interlock confirmation dialog
        composeRule.onNodeWithTag(UiTestTags.SCANNER_TORCH_TOGGLE).performClick()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.CONFIRM_DIALOG_CANCEL).performClick()

        // Engage Blackout Veil: single tap stays veiled, double tap wakes!
        composeRule.onNodeWithTag(UiTestTags.SCANNER_COVERT_VEIL_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).performTouchInput { click() }
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).performTouchInput { doubleClick() }
        composeRule.waitUntil(timeoutMillis = 3_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.COVERT_BLACKOUT_VEIL).fetchSemanticsNodes().isEmpty()
        }

        // Exit Covert Mode -> restores original 0.75f brightness
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_COVERT_TOGGLE).performClick()
        composeRule.waitForIdle()
        var restoredBrightness = 0f
        composeRule.activityRule.scenario.onActivity { act ->
            restoredBrightness = act.window.attributes.screenBrightness
        }
        assertEquals(
            "Expected brightness restored to 0.75f (runtimeState=${testContainer.covertRuntimeState.value})",
            0.75f,
            restoredBrightness,
            0.02f
        )

        // 4. Reports tab: Manual Log CRUD + Privacy Posture + Neutral Safety Locator
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertTextContains("100/100")
        composeRule.onNodeWithTag(UiTestTags.REPORTS_ADD_MANUAL_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_TITLE_INPUT).performTextInput("Smoke Alarm Pinhole")
        composeRule.onNodeWithTag(UiTestTags.reportsEditorThreat("CRITICAL")).performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EDITOR_SAVE_BTN).performClick()

        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.REPORTS_EMPTY_STATE).fetchSemanticsNodes().isEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.REPORTS_PRIVACY_SCORE).assertTextContains("72/100")

        // Verify Safety Locator has NO hardcoded San Francisco default
        composeRule.onNodeWithTag(UiTestTags.REPORTS_LOG_LIST)
            .performScrollToNode(hasTestTag(UiTestTags.REPORTS_LOCATOR_INPUT))
        val locatorText = composeRule.onNodeWithTag(UiTestTags.REPORTS_LOCATOR_INPUT).fetchSemanticsNode()
            .config.toString()
        assertFalse("Safety Locator must never hardcode San Francisco", locatorText.contains("San Francisco", ignoreCase = true))

        // 5. Signatures Vault: add custom NETWORK_INFRASTRUCTURE signature & deep-link Scan For This
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SIGNATURES).performClick()
        composeRule.onNodeWithTag(UiTestTags.SIG_ADD_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.SIG_NAME_INPUT).performTextInput("Rogue PoE Switch")
        composeRule.onNodeWithTag(UiTestTags.sigEditorCategory("NETWORK_INFRASTRUCTURE")).performClick()
        composeRule.onNodeWithTag(UiTestTags.SIG_SAVE_BTN).performClick()

        composeRule.onNodeWithTag(UiTestTags.SIG_SEARCH_INPUT).performTextInput("Rogue PoE")
        composeRule.onNodeWithTag(UiTestTags.SIG_SEARCH_CLEAR).assertIsDisplayed().performClick()

        // 6. Settings: blank room rejection & Daylight theme switch
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_SETTINGS).performClick()
        composeRule.onNodeWithTag(UiTestTags.settingsTheme("DAYLIGHT_AUDIT")).performClick()
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_ROOM_INPUT).performScrollTo().performTextClearance()
        composeRule.onNodeWithTag(UiTestTags.SETTINGS_ROOM_INPUT).performTextInput("   ")
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_BACK).performClick()
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_ROOM_PILL).assertTextContains("Master Suite")
    }
}
