package com.example.e2e.tier1

import android.content.Context
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import com.example.data.auth.AuthConfigurationException
import com.example.data.auth.AuthSignInCancelledException
import com.example.data.auth.FirebaseAuthSessionRepository
import com.example.data.auth.GoogleCredentialGateway
import com.example.data.auth.SessionState
import com.example.data.auth.ownerUserId
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.SyncStatus
import com.example.data.local.toEntity
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import com.example.data.model.UltrasonicSonarMode
import com.example.data.preferences.ThemeMode
import com.example.data.repository.PrivacyPostureCalculator
import com.example.data.repository.ScanLogRepository
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.ui.reports.ReportsViewModel
import com.example.ui.settings.SettingsViewModel
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Tier 1 Functional & Boundary (Category-Partitioning + BVA) E2E Suite:
 * - F03: Optional Google Auth & Clean Session Lifecycle (`e2e_t1_f03_01`..`07`)
 * - F04: Offline-First Scan Log Persistence & Privacy Posture (`e2e_t1_f04_01`..`07`)
 * - F05: Cloud Scan Log Sync & Firestore Rules Schema Parity (`e2e_t1_f05_01`..`07`)
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier1AuthAndLogsTest {

    @get:Rule
    val e2e = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = true,
        cloudAvailable = true,
        usePersistentDbFile = false,
        useFakeSonarPort = true
    )

    @After
    fun cleanFirebaseApps() {
        FirebaseApp.getApps(e2e.app).toList().forEach { runCatching { it.delete() } }
    }

    private class FakeCredentialGateway(
        var tokenProvider: () -> String = { "fake-google-id-token" },
        var throwOnClear: Boolean = false
    ) : GoogleCredentialGateway {
        var clearCalls: Int = 0
        override suspend fun requestGoogleIdToken(activityContext: Context, serverClientId: String): String =
            tokenProvider()

        override suspend fun clearCredentials(activityContext: Context) {
            clearCalls++
            if (throwOnClear) throw IllegalStateException("Simulated credential clear error")
        }
    }

    private suspend fun awaitUntil(timeoutMs: Long = 5_000L, predicate: () -> Boolean) {
        withTimeout(timeoutMs) {
            while (!predicate()) {
                delay(10L)
            }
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
    // F03: Optional Google Sign-In & Clean Session Lifecycle (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f03_01_firebaseAuthRepoStartsInLocalGuestWithCloudUnavailableWhenUnconfigured() = runBlocking {
        val repo = FirebaseAuthSessionRepository(
            context = e2e.app,
            firebaseAuthProvider = { null },
            webClientIdProvider = { null },
            firebaseConfiguredProvider = { false }
        )
        try {
            assertEquals(SessionState.LocalGuest, repo.sessionState.value)
            assertEquals("local_guest", repo.sessionState.value.ownerUserId)
            assertFalse(repo.isCloudAvailable)

            val result = repo.signInWithGoogle(e2e.app)
            assertTrue(result.isFailure)
            assertTrue(
                "Expected AuthConfigurationException, got ${result.exceptionOrNull()}",
                result.exceptionOrNull() is AuthConfigurationException
            )
        } finally {
            repo.release()
        }
    }

    @Test
    fun e2e_t1_f03_02_googleSignInCancellationReturnsCancelledExceptionWithoutFalsePlayStoreError() = runBlocking {
        val options = FirebaseOptions.Builder()
            .setApplicationId("1:123456789012:android:tier1authcancel")
            .setProjectId("camerascout-tier1-auth")
            .setApiKey("fake-api-key")
            .build()
        val firebaseApp = FirebaseApp.initializeApp(e2e.app, options)
        val auth = FirebaseAuth.getInstance(firebaseApp)
        val gateway = FakeCredentialGateway(
            tokenProvider = { throw GetCredentialCancellationException("User cancelled sheet") }
        )
        val repo = FirebaseAuthSessionRepository(
            context = e2e.app,
            firebaseAuthProvider = { auth },
            webClientIdProvider = { "web-client-id.apps.googleusercontent.com" },
            firebaseConfiguredProvider = { true },
            credentialGateway = gateway
        )
        try {
            val res = repo.signInWithGoogle(e2e.app)
            assertTrue(res.isFailure)
            val err = res.exceptionOrNull()
            assertTrue("Expected AuthSignInCancelledException, got $err", err is AuthSignInCancelledException)
            assertFalse(
                "Cancellation must NEVER show misleading Play Store publishing warning",
                err?.message.orEmpty().contains("Play Store", ignoreCase = true)
            )
            assertEquals(SessionState.LocalGuest, repo.sessionState.value)
        } finally {
            repo.release()
            runCatching { firebaseApp.delete() }
        }

        // Also verify SettingsViewModel suppresses error snackbar on cancellation
        Dispatchers.setMain(Dispatchers.Default)
        try {
            e2e.authRepo.simulateCancelOnSignIn = true
            e2e.container.clearStatusMessage()
            val vm = SettingsViewModel(e2e.container)
            vm.signInWithGoogle(e2e.app)
            awaitUntil { !vm.uiState.value.isAuthBusy }
            assertEquals(SessionState.LocalGuest, vm.uiState.value.sessionState)
            assertNull("User cancellation must not emit an error status snackbar", e2e.container.statusMessage.value)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun e2e_t1_f03_03_noCredentialExceptionReturnsActionableLocalGuestGuidanceWithoutCrash() = runBlocking {
        val options = FirebaseOptions.Builder()
            .setApplicationId("1:123456789012:android:tier1nocred")
            .setProjectId("camerascout-tier1-nocred")
            .setApiKey("fake-api-key")
            .build()
        val firebaseApp = FirebaseApp.initializeApp(e2e.app, options)
        val auth = FirebaseAuth.getInstance(firebaseApp)
        val gateway = FakeCredentialGateway(
            tokenProvider = { throw NoCredentialException("No saved credentials") }
        )
        val repo = FirebaseAuthSessionRepository(
            context = e2e.app,
            firebaseAuthProvider = { auth },
            webClientIdProvider = { "web-client-id.apps.googleusercontent.com" },
            firebaseConfiguredProvider = { true },
            credentialGateway = gateway
        )
        try {
            val res = repo.signInWithGoogle(e2e.app)
            assertTrue(res.isFailure)
            val msg = res.exceptionOrNull()?.message.orEmpty()
            assertTrue("Expected guidance mentioning Local Guest mode, got: $msg", msg.contains("Local Guest", ignoreCase = true))
            assertEquals(SessionState.LocalGuest, repo.sessionState.value)
        } finally {
            repo.release()
            runCatching { firebaseApp.delete() }
        }
    }

    @Test
    fun e2e_t1_f03_04_signOutClearsCredentialsInvokesCallbackAndRevertsToLocalGuestEvenOnClearError() = runBlocking {
        val gateway = FakeCredentialGateway(throwOnClear = true)
        var clearedCallbacks = 0
        val repo = FirebaseAuthSessionRepository(
            context = e2e.app,
            firebaseAuthProvider = { null },
            webClientIdProvider = { null },
            firebaseConfiguredProvider = { false },
            credentialGateway = gateway,
            onSessionCleared = { clearedCallbacks++ }
        )
        try {
            val res = repo.signOut(e2e.app)
            assertTrue("signOut must succeed even if CredentialManager clear throws", res.isSuccess)
            assertEquals(1, gateway.clearCalls)
            assertEquals(1, clearedCallbacks)
            assertEquals(SessionState.LocalGuest, repo.sessionState.value)
        } finally {
            repo.release()
        }
    }

    @Test
    fun e2e_t1_f03_05_settingsViewModelSignOutConfirmationFlowAndHardwareCleanup() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        try {
            val alice = SessionState.Authenticated("alice_123", "alice@test.io", "Alice")
            e2e.authRepo.nextSignInUser = alice
            e2e.authRepo.signInWithGoogle(e2e.app)

            val fakeSonar = e2e.fakeSonar!!
            fakeSonar.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
            e2e.container.setFocusedScanSignature(DeviceSignatureCatalog.defaultSignatures.first())
            e2e.container.setThemeModeImmediate(ThemeMode.COVERT_STEALTH)
            e2e.container.setBlackoutVeilActive(true)

            val vm = SettingsViewModel(e2e.container)
            awaitUntil { vm.uiState.value.sessionState == alice }

            // Cancel confirmation leaves user signed in
            vm.requestSignOut()
            assertTrue(vm.uiState.value.showSignOutConfirm)
            vm.cancelSignOut()
            assertFalse(vm.uiState.value.showSignOutConfirm)
            assertEquals(alice, vm.uiState.value.sessionState)

            // Confirm sign-out tears down hardware, blackout veil, focused signature, and session
            val pausesBefore = fakeSonar.pauseOrStopCalls
            vm.requestSignOut()
            vm.confirmSignOut(e2e.app)
            awaitUntil { vm.uiState.value.sessionState == SessionState.LocalGuest && !vm.uiState.value.isAuthBusy }

            assertTrue("Sign-out must pause active acoustic sonar", fakeSonar.pauseOrStopCalls > pausesBefore)
            assertEquals(UltrasonicSonarMode.STANDBY, fakeSonar.sonarMode.value)
            assertNull("Sign-out must clear focused scan signature", e2e.container.focusedScanSignature.value)
            assertFalse("Sign-out must disengage blackout veil", e2e.container.covertRuntimeState.value.blackoutVeilActive)
            awaitUntil { e2e.scanLogCloudPort.activeSubscriptions.get() == 0 }
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun e2e_t1_f03_06_isCloudAvailableBoundaryTruthTableAcrossConfigAuthAndWebClientId() {
        val options = FirebaseOptions.Builder()
            .setApplicationId("1:123456789012:android:tier1cloudavail")
            .setProjectId("camerascout-tier1-avail")
            .setApiKey("fake-api-key")
            .build()
        val firebaseApp = FirebaseApp.initializeApp(e2e.app, options)
        val realAuth = FirebaseAuth.getInstance(firebaseApp)

        try {
            val cases = listOf(
                Triple(false, realAuth, "client-123") to false,
                Triple(true, null, "client-123") to false,
                Triple(true, realAuth, null) to false,
                Triple(true, realAuth, "") to false,
                Triple(true, realAuth, "   ") to false,
                Triple(true, realAuth, "valid-web-client-id") to true
            )
            for ((inputs, expected) in cases) {
                val (configured, auth, webClientId) = inputs
                val repo = FirebaseAuthSessionRepository(
                    context = e2e.app,
                    firebaseAuthProvider = { auth },
                    webClientIdProvider = { webClientId },
                    firebaseConfiguredProvider = { configured }
                )
                try {
                    assertEquals(
                        "Failed cloud availability truth-table entry for configured=$configured, hasAuth=${auth != null}, webClientId='$webClientId'",
                        expected,
                        repo.isCloudAvailable
                    )
                } finally {
                    repo.release()
                }
            }
        } finally {
            runCatching { firebaseApp.delete() }
        }
    }

    @Test
    fun e2e_t1_f03_07_accountSwitchTearsDownPriorCloudListenersAndReattachesNewOwnerCleanly() = runBlocking {
        val alice = SessionState.Authenticated("alice_123", "alice@test.io", "Alice")
        val bob = SessionState.Authenticated("bob_456", "bob@test.io", "Bob")

        assertEquals(0, e2e.scanLogCloudPort.activeSubscriptions.get())
        assertEquals(0, e2e.signatureCloudPort.activeSubscriptions.get())

        e2e.authRepo.setSession(alice)
        awaitUntil {
            e2e.scanLogCloudPort.activeSubscriptions.get() == 1 &&
                e2e.signatureCloudPort.activeSubscriptions.get() == 1
        }

        // Switch Alice -> Bob: old listeners torn down so active count remains 1 (never 2!)
        e2e.authRepo.setSession(bob)
        awaitUntil {
            e2e.scanLogCloudPort.activeSubscriptions.get() == 1 &&
                e2e.signatureCloudPort.activeSubscriptions.get() == 1
        }

        // Sign out to LocalGuest: zero active cloud listeners remain
        e2e.authRepo.setSession(SessionState.LocalGuest)
        awaitUntil {
            e2e.scanLogCloudPort.activeSubscriptions.get() == 0 &&
                e2e.signatureCloudPort.activeSubscriptions.get() == 0
        }
    }

    // =========================================================================
    // F04: Offline-First Scan Log Persistence & Privacy Posture (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f04_01_detectionTypeThreatLevelAndStatusCanonicalAndLegacyCodeParsing() {
        assertEquals(7, DetectionType.entries.size)
        for (type in DetectionType.entries) {
            assertEquals(type, DetectionType.fromCodeOrNull(type.name))
            assertEquals(type, DetectionType.fromCode("  ${type.name.lowercase()}  "))
            assertEquals(type, DetectionType.fromCodeOrNull(type.legacyCode))
        }
        assertEquals(DetectionType.LENS_GLINT, DetectionType.fromCodeOrNull("LENS_REFLECTION"))
        assertEquals(DetectionType.MAGNETIC_EMF, DetectionType.fromCodeOrNull("MAGNETIC_RF"))
        assertEquals(DetectionType.RF_WIRELESS, DetectionType.fromCodeOrNull("NETWORK_SIGNAL"))
        assertEquals(DetectionType.AI_VISION, DetectionType.fromCodeOrNull("AI_OBJECT"))
        assertNull(DetectionType.fromCodeOrNull("UNKNOWN_MODALITY"))
        assertEquals(DetectionType.MANUAL_INSPECTION, DetectionType.fromCode("UNKNOWN_MODALITY"))

        assertEquals(listOf(0, 1, 2, 3), ThreatLevel.entries.map { it.severityRank })
        assertNull(ThreatLevel.fromCodeOrNull("EXTREME"))
        assertEquals(ThreatLevel.MEDIUM, ThreatLevel.fromCode("EXTREME"))

        assertEquals(3, ScanLogStatus.entries.size)
        assertNull(ScanLogStatus.fromCodeOrNull("ARCHIVED"))
        assertEquals(ScanLogStatus.ACTIVE, ScanLogStatus.fromCode("ARCHIVED"))
    }

    @Test
    fun e2e_t1_f04_02_nullableModalityTelemetryNeverFabricatesRfOrMagneticValuesInRoom() = runBlocking {
        val owner = SessionState.LOCAL_GUEST_OWNER_ID
        val irLog = ScanLog.create(
            id = "log_ir_1",
            title = "850nm Pinhole LED",
            detectionType = DetectionType.OPTICAL_IR,
            threatLevel = ThreatLevel.HIGH,
            peakMagnitudeUt = null,
            signalStrengthDbm = null,
            macOrBssid = null
        )
        val sonarLog = ScanLog.create(
            id = "log_sonar_1",
            title = "Hollow Cavity Echo",
            detectionType = DetectionType.PROXIMITY_SONAR,
            threatLevel = ThreatLevel.MEDIUM,
            peakMagnitudeUt = null,
            signalStrengthDbm = null,
            macOrBssid = null
        )
        val magLog = ScanLog.create(
            id = "log_mag_1",
            title = "Neodymium Tracker Mount",
            detectionType = DetectionType.MAGNETIC_EMF,
            threatLevel = ThreatLevel.HIGH,
            peakMagnitudeUt = 104.2,
            signalStrengthDbm = null,
            macOrBssid = null
        )
        val rfLog = ScanLog.create(
            id = "log_rf_1",
            title = "Hikvision IP Cam",
            detectionType = DetectionType.RF_WIRELESS,
            threatLevel = ThreatLevel.CRITICAL,
            peakMagnitudeUt = null,
            signalStrengthDbm = -44,
            macOrBssid = "C0:56:E3:11:22:33"
        )

        listOf(irLog, sonarLog, magLog, rfLog).forEach {
            assertTrue(e2e.scanLogStore.createLog(owner, it).isSuccess)
        }

        val storedIr = e2e.database.scanLogDao().getById(owner, "log_ir_1")!!
        assertNull("Optical IR must store null peakMagnitudeUt", storedIr.peakMagnitudeUt)
        assertNull("Optical IR must NEVER fabricate signalStrengthDbm", storedIr.signalStrengthDbm)
        assertNull("Optical IR must store null macOrBssid", storedIr.macOrBssid)
        assertNull(storedIr.toDomain().resolvedSignalStrengthDbm)

        val storedSonar = e2e.database.scanLogDao().getById(owner, "log_sonar_1")!!
        assertNull(storedSonar.signalStrengthDbm)
        assertNull(storedSonar.peakMagnitudeUt)

        val storedMag = e2e.database.scanLogDao().getById(owner, "log_mag_1")!!
        assertEquals(104.2, storedMag.peakMagnitudeUt!!, 0.001)
        assertNull(storedMag.signalStrengthDbm)

        val storedRf = e2e.database.scanLogDao().getById(owner, "log_rf_1")!!
        assertNull(storedRf.peakMagnitudeUt)
        assertEquals(-44, storedRf.signalStrengthDbm)
        assertEquals("C0:56:E3:11:22:33", storedRf.macOrBssid)
    }

    @Test
    fun e2e_t1_f04_03_scanLogEntityBoundaryFieldClampingAndPlaceholderMacStripping() {
        val overlong = ScanLog(
            id = "log_bva_1",
            title = "   ",
            detectionType = "LENS_REFLECTION",
            threatLevel = "critical",
            status = "active",
            roomLocation = "R".repeat(180),
            sensorSummary = "S".repeat(600),
            aiAnalysis = "A".repeat(3000),
            confidenceScore = 150L,
            peakMagnitudeUt = 150_000.0,
            signalStrengthDbm = -200L,
            macOrBssid = "OPTICAL-AI-FRAME",
            notes = "N".repeat(2400)
        )
        val entity = overlong.toEntity(ownerUserId = "local_guest", nowEpochMs = 1_735_000_000_000L)

        assertEquals("Detected Anomaly", entity.title)
        assertEquals(DetectionType.LENS_GLINT.name, entity.detectionType)
        assertEquals(ThreatLevel.CRITICAL.name, entity.threatLevel)
        assertEquals(120, entity.roomLocation.length)
        assertEquals(500, entity.sensorSummary.length)
        assertEquals(2500, entity.aiAnalysis.length)
        assertEquals(100L, entity.confidenceScore)
        assertEquals(100_000.0, entity.peakMagnitudeUt!!, 0.001)
        assertEquals(-150, entity.signalStrengthDbm)
        assertNull("Placeholder 'OPTICAL-AI-FRAME' must normalize to null", entity.macOrBssid)
        assertEquals(2000, entity.notes.length)

        val lowerBound = ScanLog(
            id = "log_bva_2",
            title = "T".repeat(200),
            confidenceScore = -25L,
            measuredSignalStrengthDbm = 99,
            macOrBssid = "N/A"
        ).toEntity(ownerUserId = "local_guest", nowEpochMs = 1_735_000_000_000L)
        assertEquals(160, lowerBound.title.length)
        assertEquals(0L, lowerBound.confidenceScore)
        assertEquals(50, lowerBound.signalStrengthDbm)
        assertNull("Placeholder 'N/A' must normalize to null", lowerBound.macOrBssid)
    }

    @Test
    fun e2e_t1_f04_04_fullLocalGuestCrudLifecycleInRoomSingleSourceOfTruth() = runBlocking {
        val owner = SessionState.LOCAL_GUEST_OWNER_ID
        val log1 = ScanLog.create(
            id = "guest_log_1",
            title = "Bedside Clock IR",
            detectionType = DetectionType.OPTICAL_IR,
            threatLevel = ThreatLevel.HIGH,
            roomLocation = "Bedroom",
            notes = "Initial observation",
            createdAtEpochMs = 1_000L
        )
        val log2 = ScanLog.create(
            id = "guest_log_2",
            title = "Vent Lens Glint",
            detectionType = DetectionType.LENS_GLINT,
            threatLevel = ThreatLevel.MEDIUM,
            roomLocation = "Bathroom",
            createdAtEpochMs = 2_000L
        )

        e2e.scanLogStore.createLog(owner, log1).getOrThrow()
        e2e.scanLogStore.createLog(owner, log2).getOrThrow()

        // Ordered newest first (createdAtEpochMs DESC)
        val initial = e2e.scanLogStore.observeLogs(owner).first()
        assertEquals(listOf("guest_log_2", "guest_log_1"), initial.map { it.id })

        // Update status, threat, room, and notes
        val updateRes = e2e.scanLogStore.updateLog(
            ownerUserId = owner,
            logId = "guest_log_1",
            status = ScanLogStatus.RESOLVED,
            threatLevel = ThreatLevel.CRITICAL,
            roomLocation = "Master Bedroom",
            notes = "Device unplugged and photographed"
        )
        assertTrue(updateRes.isSuccess)
        val updated = e2e.scanLogStore.observeLogs(owner).first().first { it.id == "guest_log_1" }
        assertEquals(ScanLogStatus.RESOLVED, updated.statusEnum)
        assertEquals(ThreatLevel.CRITICAL, updated.threatLevelEnum)
        assertEquals("Master Bedroom", updated.roomLocation)
        assertEquals("Device unplugged and photographed", updated.notes)

        // Delete removes row permanently for LocalGuest
        assertTrue(e2e.scanLogStore.deleteLog(owner, "guest_log_2").isSuccess)
        val afterDelete = e2e.scanLogStore.observeLogs(owner).first()
        assertEquals(listOf("guest_log_1"), afterDelete.map { it.id })
        assertNull(e2e.database.scanLogDao().getById(owner, "guest_log_2"))
    }

    @Test
    fun e2e_t1_f04_05_privacyPostureCalculatorBoundaryScoresAndStatusExclusions() {
        assertEquals(100, PrivacyPostureCalculator.calculateScore(emptyList()))

        fun mk(threat: ThreatLevel, status: ScanLogStatus = ScanLogStatus.ACTIVE) = ScanLog.create(
            title = "t_${threat.name}",
            detectionType = DetectionType.MANUAL_INSPECTION,
            threatLevel = threat,
            status = status
        )

        assertEquals(96, PrivacyPostureCalculator.calculateScore(listOf(mk(ThreatLevel.LOW))))
        assertEquals(90, PrivacyPostureCalculator.calculateScore(listOf(mk(ThreatLevel.MEDIUM))))
        assertEquals(82, PrivacyPostureCalculator.calculateScore(listOf(mk(ThreatLevel.HIGH))))
        assertEquals(72, PrivacyPostureCalculator.calculateScore(listOf(mk(ThreatLevel.CRITICAL))))

        // Resolved & False Positive entries contribute 0 deduction
        assertEquals(
            100,
            PrivacyPostureCalculator.calculateScore(
                listOf(
                    mk(ThreatLevel.CRITICAL, ScanLogStatus.RESOLVED),
                    mk(ThreatLevel.HIGH, ScanLogStatus.FALSE_POSITIVE)
                )
            )
        )

        // Floor clamp at 0 (4 * 28 = 112 -> 0, never negative)
        assertEquals(
            0,
            PrivacyPostureCalculator.calculateScore(List(4) { mk(ThreatLevel.CRITICAL) })
        )
    }

    @Test
    fun e2e_t1_f04_06_reportsViewModelFiltersByModalityStatusThreatAndComputesLivePosture() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        try {
            val owner = SessionState.LOCAL_GUEST_OWNER_ID
            e2e.scanLogStore.createLog(
                owner,
                ScanLog.create(id = "f1", title = "IR 1", detectionType = DetectionType.OPTICAL_IR, threatLevel = ThreatLevel.CRITICAL, status = ScanLogStatus.ACTIVE)
            )
            e2e.scanLogStore.createLog(
                owner,
                ScanLog.create(id = "f2", title = "Sonar 1", detectionType = DetectionType.PROXIMITY_SONAR, threatLevel = ThreatLevel.HIGH, status = ScanLogStatus.ACTIVE)
            )
            e2e.scanLogStore.createLog(
                owner,
                ScanLog.create(id = "f3", title = "RF 1", detectionType = DetectionType.RF_WIRELESS, threatLevel = ThreatLevel.MEDIUM, status = ScanLogStatus.RESOLVED)
            )
            e2e.scanLogStore.createLog(
                owner,
                ScanLog.create(id = "f4", title = "Mag 1", detectionType = DetectionType.MAGNETIC_EMF, threatLevel = ThreatLevel.LOW, status = ScanLogStatus.FALSE_POSITIVE)
            )

            val vm = ReportsViewModel(e2e.container)
            awaitUntil { vm.uiState.value.allLogs.size == 4 }

            // Active deductions: CRITICAL (28) + HIGH (18) = 46 -> score = 54
            assertEquals(54, vm.uiState.value.privacyPostureScore)

            vm.selectFilter("ACTIVE")
            assertEquals(setOf("f1", "f2"), vm.uiState.value.filteredLogs.map { it.id }.toSet())

            vm.selectFilter("RESOLVED")
            assertEquals(listOf("f3"), vm.uiState.value.filteredLogs.map { it.id })

            vm.selectFilter("FALSE_POSITIVE")
            assertEquals(listOf("f4"), vm.uiState.value.filteredLogs.map { it.id })

            vm.selectFilter("CRITICAL")
            assertEquals(listOf("f1"), vm.uiState.value.filteredLogs.map { it.id })

            vm.selectFilter("PROXIMITY_SONAR")
            assertEquals(listOf("f2"), vm.uiState.value.filteredLogs.map { it.id })

            vm.selectFilter("all")
            assertEquals(4, vm.uiState.value.filteredLogs.size)
        } finally {
            Dispatchers.resetMain()
        }
    }

    @Test
    fun e2e_t1_f04_07_multiOwnerScanLogPartitioningPreventsCrossUserLeakageInRoom() = runBlocking {
        val sharedId = "colliding_log_id_01"
        e2e.scanLogStore.createLog("local_guest", ScanLog.create(id = sharedId, title = "Guest Only", detectionType = DetectionType.OPTICAL_IR))
        e2e.scanLogStore.createLog("alice_123", ScanLog.create(id = sharedId, title = "Alice Private", detectionType = DetectionType.MAGNETIC_EMF))
        e2e.scanLogStore.createLog("bob_456", ScanLog.create(id = sharedId, title = "Bob Private", detectionType = DetectionType.RF_WIRELESS))

        val guestLogs = e2e.scanLogStore.observeLogs("local_guest").first()
        val aliceLogs = e2e.scanLogStore.observeLogs("alice_123").first()
        val bobLogs = e2e.scanLogStore.observeLogs("bob_456").first()

        assertEquals(listOf("Guest Only"), guestLogs.map { it.title })
        assertEquals(listOf("Alice Private"), aliceLogs.map { it.title })
        assertEquals(listOf("Bob Private"), bobLogs.map { it.title })
    }

    // =========================================================================
    // F05: Cloud Scan Log Sync & Firestore Rules Schema Parity (7 tests)
    // =========================================================================

    @Test
    fun e2e_t1_f05_01_authenticatedOnlineCreateAndDeleteImmediatelySyncAndClearOutbox() = runBlocking {
        e2e.scanLogCloudPort.failWrites = false
        val uid = "alice_123"
        val log = ScanLog.create(
            id = "cloud_sync_1",
            title = "Ceiling Dome Cam",
            detectionType = DetectionType.AI_VISION,
            threatLevel = ThreatLevel.HIGH
        )

        val created = e2e.scanLogStore.createLog(uid, log)
        assertTrue(created.isSuccess)
        val stored = e2e.database.scanLogDao().getById(uid, "cloud_sync_1")
        assertNotNull(stored)
        assertEquals(SyncStatus.SYNCED, stored!!.syncState)
        assertTrue(e2e.scanLogCloudPort.upsertedByUser[uid].orEmpty().any { it.id == "cloud_sync_1" })

        val deleted = e2e.scanLogStore.deleteLog(uid, "cloud_sync_1")
        assertTrue(deleted.isSuccess)
        assertNull("Online delete must hard-delete after cloud acknowledgement", e2e.database.scanLogDao().getById(uid, "cloud_sync_1"))
        assertTrue(e2e.scanLogCloudPort.deletedByUser[uid].orEmpty().contains("cloud_sync_1"))
    }

    @Test
    fun e2e_t1_f05_02_offlineCreateUpdateDeleteQueueDurableOutboxAndTombstonesWithoutHanging() = runBlocking {
        val uid = "alice_123"
        e2e.scanLogCloudPort.failWrites = true

        val res1 = e2e.scanLogStore.createLog(uid, ScanLog.create(id = "off_1", title = "Offline Log 1", detectionType = DetectionType.OPTICAL_IR))
        val res2 = e2e.scanLogStore.createLog(uid, ScanLog.create(id = "off_2", title = "Offline Log 2", detectionType = DetectionType.LENS_GLINT))
        assertTrue(res1.isSuccess)
        assertTrue(res2.isSuccess)

        assertTrue(
            e2e.scanLogStore.updateLog(uid, "off_1", ScanLogStatus.RESOLVED, ThreatLevel.LOW, "Suite 2", "Cleared").isSuccess
        )
        assertTrue(e2e.scanLogStore.deleteLog(uid, "off_2").isSuccess)

        val visible = e2e.scanLogStore.observeLogs(uid).first()
        assertEquals(listOf("off_1"), visible.map { it.id })
        assertEquals(listOf("off_1"), e2e.database.scanLogDao().getPendingUpserts(uid).map { it.id })
        assertEquals(listOf("off_2"), e2e.database.scanLogDao().getPendingDeletes(uid).map { it.id })
    }

    @Test
    fun e2e_t1_f05_03_syncPendingFlushesPendingDeletesAndUpsertsWithExactFlushedCount() = runBlocking {
        val uid = "alice_123"
        e2e.scanLogCloudPort.failWrites = true
        e2e.scanLogStore.createLog(uid, ScanLog.create(id = "flush_up", title = "Queued Upsert", detectionType = DetectionType.MAGNETIC_EMF, peakMagnitudeUt = 95.0))
        e2e.scanLogStore.createLog(uid, ScanLog.create(id = "flush_del", title = "Queued Delete", detectionType = DetectionType.OPTICAL_IR))
        e2e.scanLogStore.deleteLog(uid, "flush_del")

        assertEquals(1, e2e.database.scanLogDao().getPendingUpserts(uid).size)
        assertEquals(1, e2e.database.scanLogDao().getPendingDeletes(uid).size)

        // Restore connectivity and flush outbox
        e2e.scanLogCloudPort.failWrites = false
        val syncResult = e2e.scanLogStore.syncPending(uid)
        assertTrue("syncPending should succeed once cloud is reachable", syncResult.isSuccess)
        assertEquals("Expected 2 flushed mutations (1 delete + 1 upsert)", 2, syncResult.getOrThrow())

        assertTrue(e2e.database.scanLogDao().getPendingUpserts(uid).isEmpty())
        assertTrue(e2e.database.scanLogDao().getPendingDeletes(uid).isEmpty())
        assertEquals(SyncStatus.SYNCED, e2e.database.scanLogDao().getById(uid, "flush_up")?.syncState)
        assertNull(e2e.database.scanLogDao().getById(uid, "flush_del"))
    }

    @Test
    fun e2e_t1_f05_04_reconcileCloudSnapshotProtectsPendingUpsertsAndBlocksTombstoneResurrection() = runBlocking {
        val uid = "alice_123"
        e2e.scanLogCloudPort.failWrites = true

        e2e.scanLogStore.createLog(uid, ScanLog.create(id = "local_pending", title = "Local Unsynced", detectionType = DetectionType.OPTICAL_IR))
        e2e.scanLogStore.createLog(uid, ScanLog.create(id = "deleted_tombstone", title = "Deleted Offline", detectionType = DetectionType.LENS_GLINT))
        e2e.scanLogStore.deleteLog(uid, "deleted_tombstone")

        val staleCloudSnapshot = listOf(
            ScanLog.create(id = "deleted_tombstone", title = "Stale Resurrection Attempt", detectionType = DetectionType.LENS_GLINT),
            ScanLog.create(id = "cloud_remote", title = "Synced From Tablet", detectionType = DetectionType.RF_WIRELESS, signalStrengthDbm = -52)
        ).map { it.toEntity(ownerUserId = uid, syncState = SyncStatus.SYNCED, nowEpochMs = e2e.clock.wallTimeMs()) }

        e2e.database.scanLogDao().reconcileCloudSnapshot(uid, staleCloudSnapshot)

        val visibleIds = e2e.scanLogStore.observeLogs(uid).first().map { it.id }.toSet()
        assertEquals(setOf("local_pending", "cloud_remote"), visibleIds)
        assertFalse("Tombstoned log must NEVER resurrect from stale cloud snapshot", "deleted_tombstone" in visibleIds)
        assertEquals(SyncStatus.PENDING_DELETE, e2e.database.scanLogDao().getById(uid, "deleted_tombstone")?.syncState)
    }

    @Test
    fun e2e_t1_f05_05_localGuestOwnerNeverSyncsToCloudPortAndSyncPendingReturnsZero() = runBlocking {
        e2e.scanLogCloudPort.failWrites = false
        val guest = SessionState.LOCAL_GUEST_OWNER_ID
        e2e.scanLogStore.createLog(guest, ScanLog.create(id = "guest_only_1", title = "Private Offline Sweep", detectionType = DetectionType.MANUAL_INSPECTION))
        e2e.scanLogStore.updateLog(guest, "guest_only_1", ScanLogStatus.RESOLVED, ThreatLevel.LOW, "Closed")

        val syncRes = e2e.scanLogStore.syncPending(guest)
        assertTrue(syncRes.isSuccess)
        assertEquals(0, syncRes.getOrThrow())
        assertTrue(e2e.scanLogCloudPort.upsertedByUser[guest].isNullOrEmpty())
        assertTrue(e2e.scanLogCloudPort.deletedByUser[guest].isNullOrEmpty())
    }

    @Test
    fun e2e_t1_f05_06_scanLogRepositoryOfflineNullFirestoreReturnsSafeResultFailuresNeverThrows() = runBlocking {
        val repo = ScanLogRepository(db = null, auth = null)
        assertEquals(emptyList<ScanLog>(), repo.observeScanLogs("alice_123").first())
        assertTrue(repo.getScanLogs("alice_123").isFailure)
        assertTrue(repo.getScanLogById("alice_123", "log_1").isFailure)
        assertTrue(repo.createScanLog(ScanLog.create(title = "Test", detectionType = DetectionType.OPTICAL_IR)).isFailure)
        assertTrue(repo.upsertScanLog("alice_123", ScanLog.create(id = "log_1", title = "Test", detectionType = DetectionType.OPTICAL_IR)).isFailure)
        assertTrue(repo.updateScanLogFields("alice_123", "log_1", ScanLogStatus.RESOLVED, ThreatLevel.LOW, "Room", "Notes").isFailure)
        assertTrue(repo.deleteScanLog("alice_123", "log_1").isFailure)
    }

    @Test
    fun e2e_t1_f05_07_firestoreRulesBlueprintAndEmulatorConfigParityWithCanonicalSchema() {
        val root = locateProjectRoot()
        val rules = File(root, "firestore.rules").readText()
        val blueprint = JSONObject(File(root, "firebase-blueprint.json").readText())
        val firebaseJson = JSONObject(File(root, "firebase.json").readText())

        // Global default-deny safety net
        assertTrue(rules.contains("match /{document=**}") && rules.contains("allow read, write: if false;"))

        // All 7 canonical DetectionType names must exist in both firestore.rules and firebase-blueprint.json
        val scanLogProps = blueprint.getJSONObject("entities").getJSONObject("ScanLog").getJSONObject("properties")
        val blueprintDetTypes = scanLogProps.getJSONObject("detectionType").getJSONArray("enum")
        val blueprintDetSet = (0 until blueprintDetTypes.length()).map { blueprintDetTypes.getString(it) }.toSet()
        val canonicalDetSet = DetectionType.entries.map { it.name }.toSet()
        assertEquals(canonicalDetSet, blueprintDetSet)
        for (detName in canonicalDetSet) {
            assertTrue("firestore.rules missing DetectionType '$detName'", rules.contains("'$detName'"))
        }

        // Nullable optional telemetry in both blueprint & rules
        listOf("peakMagnitudeUt", "signalStrengthDbm", "macOrBssid").forEach { field ->
            val typesArr = scanLogProps.getJSONObject(field).getJSONArray("type")
            val types = (0 until typesArr.length()).map { typesArr.getString(it) }
            assertTrue("Blueprint field '$field' must allow null", "null" in types)
            assertTrue("firestore.rules must explicitly allow null for '$field'", rules.contains("data.$field == null"))
        }

        // All 7 assignable DeviceSignatureCategory codes in rules + blueprint
        val sigProps = blueprint.getJSONObject("entities").getJSONObject("CustomDeviceSignature").getJSONObject("properties")
        val bpCats = sigProps.getJSONObject("category").getJSONArray("enum")
        val bpCatSet = (0 until bpCats.length()).map { bpCats.getString(it) }.toSet()
        val expectedCatSet = DeviceSignatureCategory.assignableCategories.map { it.code }.toSet()
        assertEquals(expectedCatSet, bpCatSet)
        for (cat in expectedCatSet) {
            assertTrue("firestore.rules missing signature category '$cat'", rules.contains("'$cat'"))
        }

        // Auth (9099) + Firestore (8085) emulator ports configured in firebase.json
        val emulators = firebaseJson.getJSONObject("emulators")
        assertEquals(9099, emulators.getJSONObject("auth").getInt("port"))
        assertEquals(8085, emulators.getJSONObject("firestore").getInt("port"))
    }
}
