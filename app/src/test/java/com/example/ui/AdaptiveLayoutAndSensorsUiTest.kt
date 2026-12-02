package com.example.ui

import android.Manifest
import android.content.Context
import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ApplicationProvider
import com.example.CameraScoutApplication
import com.example.MainActivity
import com.example.core.clock.FakeMonotonicClock
import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.auth.AuthSessionRepository
import com.example.data.auth.SessionState
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.local.DeviceSignatureRepository
import com.example.data.model.ProximityDetectionState
import com.example.data.model.UltrasonicSonarMode
import com.example.data.network.NetworkReconnectSource
import com.example.data.pdf.PdfGenerationService
import com.example.data.preferences.PreferencesRepository
import com.example.data.repository.OfflineFirstDeviceSignatureStore
import com.example.data.repository.OfflineFirstScanLogRepository
import com.example.data.sensors.AcousticSonarPort
import com.example.data.sensors.CameraScoutLifecycleSensorCoordinator
import com.example.data.sensors.MagnetometerSensorManager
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
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w840dp-h1280dp-xhdpi")
class AdaptiveLayoutAndSensorsUiTest {

    private lateinit var testContainer: AppContainer
    private lateinit var testDb: CameraScoutSignatureDatabase
    private lateinit var tempDir: File
    private lateinit var fakeSonar: FakeSonarPort

    private class FakeSonarPort : AcousticSonarPort {
        override val proximityState = MutableStateFlow(ProximityDetectionState())
        override val anomalyEvents = MutableStateFlow<List<com.example.data.model.ProximityAnomalyEvent>>(emptyList())
        override val sonarMode = MutableStateFlow(UltrasonicSonarMode.STANDBY)
        override val routingWarning = MutableStateFlow<String?>("Wired/Bluetooth headset connected; active chirp disabled.")
        override fun setMode(mode: UltrasonicSonarMode) { sonarMode.value = mode }
        override fun setSensitivity(value: Float) {}
        override fun zeroBaseline() {}
        override fun clearHistory() { anomalyEvents.value = emptyList() }
        override fun onPauseOrStop() {}
        override fun release() {}
    }

    private class FakeAuthRepo : AuthSessionRepository {
        private val _state = MutableStateFlow<SessionState>(SessionState.LocalGuest)
        override val sessionState: StateFlow<SessionState> = _state.asStateFlow()
        override val isCloudAvailable: Boolean = false
        override suspend fun signInWithGoogle(activityContext: Context): Result<SessionState.Authenticated> =
            Result.failure(IllegalStateException("Offline test mode"))
        override suspend fun signOut(activityContext: Context): Result<Unit> = Result.success(Unit)
    }

    @get:Rule(order = 0)
    val containerRule = object : ExternalResource() {
        override fun before() {
            runCatching {
                val cacheField = androidx.core.content.FileProvider::class.java.getDeclaredField("sCache")
                cacheField.isAccessible = true
                (cacheField.get(null) as? MutableMap<*, *>)?.clear()
            }
            tempDir = kotlin.io.path.createTempDirectory("camerascout_tablet_ui_test").toFile()
            val app = ApplicationProvider.getApplicationContext<CameraScoutApplication>()
            // Deliberately deny ALL runtime permissions on startup to verify gates + ON_RESUME recovery
            shadowOf(app).denyPermissions(
                Manifest.permission.CAMERA,
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.RECORD_AUDIO
            )

            val clock = FakeMonotonicClock(currentUptimeMs = 20_000L, currentWallTimeMs = 1_700_000_000_000L)
            testDb = CameraScoutSignatureDatabase.buildInMemory(app)
            val ds = PreferenceDataStoreFactory.create(
                scope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
                produceFile = { File(tempDir, "tablet_prefs.preferences_pb") }
            )
            val prefsRepo = PreferencesRepository(ds)
            val authRepo = FakeAuthRepo()
            val scanLogStore = OfflineFirstScanLogRepository(testDb.scanLogDao(), cloudPort = null, clock = clock)
            val sigStore = OfflineFirstDeviceSignatureStore(
                localRepository = DeviceSignatureRepository(testDb.deviceSignatureDao()),
                cloudPortProvider = { null },
                clock = clock
            )
            // Robolectric default SensorManager has no hardware magnetometer -> surfaces MAG_UNAVAILABLE_BANNER
            val mag = MagnetometerSensorManager(app, clock = clock)
            val rf = WirelessSpectrumScanner(app, clock = clock)
            fakeSonar = FakeSonarPort()
            val coord = CameraScoutLifecycleSensorCoordinator(mag, rf, fakeSonar)
            val reconnect = object : NetworkReconnectSource {
                override fun observeNetworkReconnects(): Flow<Unit> = MutableSharedFlow()
            }

            testContainer = AppContainer(
                appContext = app,
                clock = clock,
                dispatchers = DefaultDispatcherProvider,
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
                acousticSonar = fakeSonar,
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

    @Test
    fun tabletNavigationRailPermissionRecoverySensorsWarningsAndPdfExportWork() {
        val app = ApplicationProvider.getApplicationContext<CameraScoutApplication>()

        // 1. Complete onboarding sheet first
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.ONBOARDING_SKIP_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.ONBOARDING_SHEET).fetchSemanticsNodes().isEmpty()
        }

        // 2. Verify tablet width (>= 600dp) renders leading vertical NavigationRail
        val scanBounds = composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SCAN).getUnclippedBoundsInRoot()
        val sensorsBounds = composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected vertical NavigationRail on w840dp tablet (sensors.top=${sensorsBounds.top} > scan.top=${scanBounds.top})",
            sensorsBounds.top > scanBounds.top
        )
        assertTrue(
            "Expected leading left NavigationRail (scan.left=${scanBounds.left})",
            scanBounds.left.value < 120f
        )

        // 3. Camera permission gate shown, recovers cleanly on ON_RESUME after grant
        composeRule.onNodeWithTag(UiTestTags.SCANNER_PERMISSION_GATE).assertIsDisplayed()
        shadowOf(app).grantPermissions(Manifest.permission.CAMERA)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.SCANNER_PERMISSION_GATE).fetchSemanticsNodes().isEmpty()
        }

        // 4. Sensors tab: Magnetometer unavailable banner, Sonar mic gate + routing warning, RF gate + ON_RESUME recovery
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_SENSORS).performClick()
        composeRule.onNodeWithTag(UiTestTags.MAG_UNAVAILABLE_BANNER).assertIsDisplayed()

        composeRule.onNodeWithTag(UiTestTags.SENSORS_TAB_PROXIMITY).performClick()
        composeRule.onNodeWithTag(UiTestTags.SONAR_PERMISSION_GATE).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.SONAR_ROUTING_WARNING).assertIsDisplayed()

        composeRule.onNodeWithTag(UiTestTags.SENSORS_TAB_WIRELESS).performClick()
        composeRule.onNodeWithTag(UiTestTags.RF_PERMISSION_GATE).assertIsDisplayed()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.STARTED)
        composeRule.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.RF_PERMISSION_GATE).fetchSemanticsNodes().isEmpty()
        }

        // 5. Reports PDF export: rejects blank passphrase, then succeeds with explicit AES-256 passphrase
        composeRule.onNodeWithTag(UiTestTags.NAV_TAB_REPORTS).performClick()
        composeRule.onNodeWithTag(UiTestTags.REPORTS_EXPORT_PDF_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.PDF_EXPORT_DIALOG).assertIsDisplayed()
        composeRule.onNodeWithTag(UiTestTags.PDF_CONFIRM_BTN).performClick()
        composeRule.onNodeWithTag(UiTestTags.PDF_EXPORT_ERROR).assertIsDisplayed()

        composeRule.onNodeWithTag(UiTestTags.PDF_PASSPHRASE_INPUT).performTextInput("FieldAudit#2026")
        composeRule.onNodeWithTag(UiTestTags.PDF_RETRY_BTN).performClick()
        composeRule.waitUntil(timeoutMillis = 10_000L) {
            composeRule.onAllNodesWithTag(UiTestTags.PDF_EXPORT_READY).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithTag(UiTestTags.PDF_SHARE_BTN).assertIsDisplayed()
    }
}
