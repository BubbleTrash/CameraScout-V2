package com.example.e2e.tier2

import android.content.Context
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.NoCredentialException
import androidx.test.core.app.ApplicationProvider
import com.example.data.auth.AuthConfigurationException
import com.example.data.auth.AuthSignInCancelledException
import com.example.data.auth.FirebaseAuthSessionRepository
import com.example.data.auth.GoogleCredentialGateway
import com.example.data.auth.SessionState
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.local.SyncStatus
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import com.example.data.model.UltrasonicSonarMode
import com.example.data.repository.OfflineFirstScanLogRepository
import com.example.data.repository.PrivacyPostureCalculator
import com.example.data.repository.ScanLogCloudSyncPort
import com.example.data.repository.ScanLogRepository
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eHardwareShadows
import com.example.e2e.harness.FakeMonotonicClock
import com.example.ui.reports.ReportsViewModel
import com.example.ui.scanner.ScannerViewModel
import com.example.ui.sensors.SensorRadarViewModel
import com.example.ui.settings.SettingsViewModel
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.auth.FirebaseAuth
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.Description
import org.junit.runner.RunWith
import org.junit.runners.model.Statement
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

/**
 * Tier 2 (Failure, Resilience & Adversarial) E2E tests for:
 * - F03: Optional Google Sign-In & Clean Session Lifecycle (7 tests)
 * - F04: Offline-First Scan Log Persistence & Privacy Posture (7 tests)
 * - F05: Cloud Scan Log Sync & Firestore Security Rules (7 tests)
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier2AuthLogsRulesAdversarialTest {

    private class FakeCredentialGateway(
        var tokenAction: () -> String = { "stub-id-token" },
        var clearAction: () -> Unit = {}
    ) : GoogleCredentialGateway {
        var clearCalls: Int = 0
        override suspend fun requestGoogleIdToken(activityContext: Context, serverClientId: String): String =
            tokenAction()

        override suspend fun clearCredentials(activityContext: Context) {
            clearCalls++
            clearAction()
        }
    }

    private fun resolveRepoRoot(): File {
        val cwd = File(".").canonicalFile
        return when {
            File(cwd, "firestore.rules").exists() -> cwd
            cwd.parentFile != null && File(cwd.parentFile, "firestore.rules").exists() -> cwd.parentFile!!
            File("/home/antigravity/CameraScout/firestore.rules").exists() -> File("/home/antigravity/CameraScout")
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

    private fun withTemporaryFirebaseAuth(context: Context, block: (FirebaseAuth) -> Unit) {
        val options = FirebaseOptions.Builder()
            .setApplicationId("1:123456789012:android:tier2authtest")
            .setProjectId("camerascout-tier2-auth-test")
            .setApiKey("fake-api-key-tier2")
            .build()
        val app = FirebaseApp.getApps(context).firstOrNull()
            ?: FirebaseApp.initializeApp(context, options)
        try {
            block(FirebaseAuth.getInstance(app))
        } finally {
            runCatching { app.delete() }
        }
    }

    // =========================================================================
    // F03: Optional Google Sign-In & Clean Session Lifecycle (7 Tests)
    // =========================================================================

    @Test
    fun e2e_t2_f03_01_authCancellationReturnsCleanCancelWithoutPlayStorePublishingError() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = FakeCredentialGateway(
            tokenAction = { throw GetCredentialCancellationException("User dismissed bottom sheet") }
        )

        withTemporaryFirebaseAuth(context) { auth ->
            val repo = FirebaseAuthSessionRepository(
                context = context,
                firebaseAuthProvider = { auth },
                webClientIdProvider = { "test-client-id.apps.googleusercontent.com" },
                firebaseConfiguredProvider = { true },
                credentialGateway = gateway
            )
            try {
                val res = runBlocking { repo.signInWithGoogle(context) }
                assertTrue(res.isFailure)
                val err = res.exceptionOrNull()
                assertTrue("Expected AuthSignInCancelledException, got $err", err is AuthSignInCancelledException)
                val msg = err?.message.orEmpty()
                assertFalse("Must never show bogus Google Play publishing error on cancel", msg.contains("Google Play", ignoreCase = true))
                assertFalse("Must never mention Play Store on cancel", msg.contains("Play Store", ignoreCase = true))
                assertEquals(SessionState.LocalGuest, repo.sessionState.value)
            } finally {
                repo.release()
            }
        }
    }

    @Test
    fun e2e_t2_f03_02_noCredentialExceptionGuidesUserToLocalGuestWithoutCrash() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = FakeCredentialGateway(
            tokenAction = { throw NoCredentialException("No Google account signed in on device") }
        )

        withTemporaryFirebaseAuth(context) { auth ->
            val repo = FirebaseAuthSessionRepository(
                context = context,
                firebaseAuthProvider = { auth },
                webClientIdProvider = { "test-client-id.apps.googleusercontent.com" },
                firebaseConfiguredProvider = { true },
                credentialGateway = gateway
            )
            try {
                val res = runBlocking { repo.signInWithGoogle(context) }
                assertTrue(res.isFailure)
                val msg = res.exceptionOrNull()?.message.orEmpty()
                assertTrue("NoCredentialException must guide user to Local Guest mode, got: $msg", msg.contains("Local Guest", ignoreCase = true))
                assertFalse("Must never show Play Store error", msg.contains("Play Store", ignoreCase = true))
                assertEquals(SessionState.LocalGuest, repo.sessionState.value)
            } finally {
                repo.release()
            }
        }
    }

    @Test
    fun e2e_t2_f03_03_cloudUnavailableSignInFailsGracefullyWithConfigurationExceptionAndUiStatus() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val repo = FirebaseAuthSessionRepository(
            context = context,
            firebaseAuthProvider = { null },
            webClientIdProvider = { null },
            firebaseConfiguredProvider = { false }
        )
        try {
            assertFalse(repo.isCloudAvailable)
            val result = runBlocking { repo.signInWithGoogle(context) }
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull() is AuthConfigurationException)
            assertEquals(SessionState.LocalGuest, repo.sessionState.value)
        } finally {
            repo.release()
        }

        withE2eRule(CameraScoutE2eRule(cloudAvailable = false)) { e2e ->
            val vm = SettingsViewModel(e2e.container)
            vm.signInWithGoogle(e2e.app)
            val deadline = System.nanoTime() + 2_000_000_000L
            while (vm.uiState.value.isAuthBusy && System.nanoTime() < deadline) {
                Thread.yield()
            }
            assertFalse(vm.uiState.value.isAuthBusy)
            assertEquals(SessionState.LocalGuest, e2e.authRepo.sessionState.value)
            assertNotNull("Unavailable cloud sign-in should post an offline-mode status notice", e2e.container.statusMessage.value)
        }
    }

    @Test
    fun e2e_t2_f03_04_uiSignInCancellationSuppressesErrorSnackbarAndStaysLocalGuest() {
        withE2eRule(CameraScoutE2eRule(cloudAvailable = true)) { e2e ->
            e2e.authRepo.simulateCancelOnSignIn = true
            val vm = SettingsViewModel(e2e.container)
            vm.signInWithGoogle(e2e.app)

            val deadline = System.nanoTime() + 2_000_000_000L
            while (vm.uiState.value.isAuthBusy && System.nanoTime() < deadline) {
                Thread.yield()
            }
            assertFalse(vm.uiState.value.isAuthBusy)
            assertEquals(SessionState.LocalGuest, e2e.authRepo.sessionState.value)
            assertNull(
                "User-initiated cancellation must NOT post an error snackbar (was '${e2e.container.statusMessage.value}')",
                e2e.container.statusMessage.value
            )
        }
    }

    @Test
    fun e2e_t2_f03_05_signOutTearsDownCloudListenersActiveSensorsSonarAndFocusedTarget() {
        val alice = SessionState.Authenticated("alice_123", "alice@camerascout.test", "Alice")
        withE2eRule(
            CameraScoutE2eRule(
                initialSession = alice,
                cloudAvailable = true,
                useFakeSonarPort = true
            )
        ) { e2e ->
            val syncScope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
            try {
                e2e.scanLogStore.startCloudSync("alice_123", syncScope)
                e2e.deviceSignatureStore.attachSession("alice_123", syncScope)
                e2e.fakeSonar!!.setMode(UltrasonicSonarMode.ACTIVE_CHIRP)
                e2e.container.setFocusedScanSignature(DeviceSignatureCatalog.defaultSignatures.first())

                val attachDeadline = System.nanoTime() + 3_000_000_000L
                while (
                    (e2e.scanLogCloudPort.activeSubscriptions.get() < 1 ||
                        e2e.signatureCloudPort.activeSubscriptions.get() < 1) &&
                    System.nanoTime() < attachDeadline
                ) {
                    Thread.yield()
                }
                assertTrue("Expected active scan log subscription before sign-out", e2e.scanLogCloudPort.activeSubscriptions.get() >= 1)
                assertTrue("Expected active signature subscription before sign-out", e2e.signatureCloudPort.activeSubscriptions.get() >= 1)
                assertEquals(UltrasonicSonarMode.ACTIVE_CHIRP, e2e.fakeSonar!!.sonarMode.value)

                val vm = SettingsViewModel(e2e.container)
                vm.confirmSignOut(e2e.app)
                val deadline = System.nanoTime() + 3_000_000_000L
                while (
                    (e2e.authRepo.sessionState.value != SessionState.LocalGuest ||
                        e2e.scanLogCloudPort.activeSubscriptions.get() != 0 ||
                        e2e.signatureCloudPort.activeSubscriptions.get() != 0) &&
                    System.nanoTime() < deadline
                ) {
                    Thread.yield()
                }

                assertEquals(SessionState.LocalGuest, e2e.authRepo.sessionState.value)
                assertEquals(UltrasonicSonarMode.STANDBY, e2e.fakeSonar!!.sonarMode.value)
                assertTrue("Sign-out must stop active sonar hardware", e2e.fakeSonar!!.pauseOrStopCalls >= 1)
                assertNull("Sign-out must clear focusedScanSignature", e2e.container.focusedScanSignature.value)
                assertEquals("Zero Alice scan log cloud listeners may survive sign-out", 0, e2e.scanLogCloudPort.activeSubscriptions.get())
                assertEquals("Zero Alice signature cloud listeners may survive sign-out", 0, e2e.signatureCloudPort.activeSubscriptions.get())
            } finally {
                syncScope.cancel()
            }
        }
    }

    @Test
    fun e2e_t2_f03_06_repeatedSignOutCallsAreIdempotentAndNeverCrashWhenCredentialClearFails() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = FakeCredentialGateway(
            clearAction = { throw RuntimeException("Simulated CredentialManager IPC timeout") }
        )
        var cleanupCalls = 0
        val repo = FirebaseAuthSessionRepository(
            context = context,
            firebaseAuthProvider = { null },
            webClientIdProvider = { null },
            firebaseConfiguredProvider = { false },
            credentialGateway = gateway,
            onSessionCleared = { cleanupCalls++ }
        )
        try {
            repeat(3) {
                val res = repo.signOut(context)
                assertTrue("Sign-out must succeed cleanly even if CredentialManager throws", res.isSuccess)
                assertEquals(SessionState.LocalGuest, repo.sessionState.value)
            }
            assertEquals(3, gateway.clearCalls)
            assertEquals(3, cleanupCalls)
        } finally {
            repo.release()
        }
    }

    @Test
    fun e2e_t2_f03_07_unexpectedCredentialExceptionPropagatesCleanFailureWithoutCorruptingSession() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val gateway = FakeCredentialGateway(
            tokenAction = { throw IllegalStateException("Unexpected credential type received: passkey") }
        )

        withTemporaryFirebaseAuth(context) { auth ->
            val repo = FirebaseAuthSessionRepository(
                context = context,
                firebaseAuthProvider = { auth },
                webClientIdProvider = { "test-client-id.apps.googleusercontent.com" },
                firebaseConfiguredProvider = { true },
                credentialGateway = gateway
            )
            try {
                val res = runBlocking { repo.signInWithGoogle(context) }
                assertTrue(res.isFailure)
                assertTrue(res.exceptionOrNull()?.message.orEmpty().contains("Unexpected credential type"))
                assertEquals(SessionState.LocalGuest, repo.sessionState.value)
                assertTrue(runBlocking { repo.signOut(context) }.isSuccess)
            } finally {
                repo.release()
            }
        }
    }

    // =========================================================================
    // F04: Offline-First Scan Log Persistence & Privacy Posture (7 Tests)
    // =========================================================================

    @Test
    fun e2e_t2_f04_01_opticalMagneticAndSonarLogsNeverFabricateNegative50DbmOrPlaceholderMac() {
        withE2eRule(CameraScoutE2eRule(cloudAvailable = false)) { e2e ->
            val scannerVm = ScannerViewModel(e2e.container)
            val sensorVm = SensorRadarViewModel(e2e.container)

            scannerVm.saveCurrentFinding(null)
            sensorVm.logMagneticAnomaly()
            sensorVm.logProximitySonarAnomaly()

            val deadline = System.nanoTime() + 3_000_000_000L
            while (runBlocking { e2e.database.scanLogDao().getVisibleLogsOnce(SessionState.LOCAL_GUEST_OWNER_ID).size } < 3 &&
                System.nanoTime() < deadline
            ) {
                Thread.yield()
            }

            val entities = runBlocking { e2e.database.scanLogDao().getVisibleLogsOnce(SessionState.LOCAL_GUEST_OWNER_ID) }
            assertEquals(3, entities.size)
            for (entity in entities) {
                assertNull("Non-RF log '${entity.title}' must NEVER fabricate signalStrengthDbm (was ${entity.signalStrengthDbm})", entity.signalStrengthDbm)
                assertNull("Non-RF log '${entity.title}' must NEVER fabricate macOrBssid (was ${entity.macOrBssid})", entity.macOrBssid)
                val domain = entity.toDomain()
                assertNull(domain.resolvedSignalStrengthDbm)
                assertNull(domain.resolvedMacOrBssid)
            }
        }
    }

    @Test
    fun e2e_t2_f04_02_blankAndWhitespaceOnlyTitleRejectedByReportsEditorWithoutPersisting() {
        withE2eRule(CameraScoutE2eRule(cloudAvailable = false)) { e2e ->
            val vm = ReportsViewModel(e2e.container)
            vm.openAddManualDialog()

            vm.saveLogFromEditor("", "Master Suite", DetectionType.MANUAL_INSPECTION, ThreatLevel.HIGH, ScanLogStatus.ACTIVE, "Note")
            vm.saveLogFromEditor("   \t\n  ", "Master Suite", DetectionType.OPTICAL_IR, ThreatLevel.CRITICAL, ScanLogStatus.ACTIVE, "Note")

            val stored = runBlocking { e2e.scanLogStore.getVisibleLogsOnce(SessionState.LOCAL_GUEST_OWNER_ID) }
            assertTrue("Blank/whitespace titles must NEVER persist to Room", stored.isEmpty())
            assertEquals(100, PrivacyPostureCalculator.calculateScore(stored))
            assertTrue(
                "Status message must inform user that title cannot be empty",
                e2e.container.statusMessage.value.orEmpty().contains("empty", ignoreCase = true)
            )
        }
    }

    @Test
    fun e2e_t2_f04_03_crossAccountRoomIsolationBlocksAliceBobAndGuestLogLeakage() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        try {
            val repo = OfflineFirstScanLogRepository(
                scanLogDao = db.scanLogDao(),
                cloudPort = null,
                clock = FakeMonotonicClock(),
                ioDispatcher = UnconfinedTestDispatcher(testScheduler)
            )

            repo.createLog(SessionState.LOCAL_GUEST_OWNER_ID, ScanLog.create(id = "guest_1", title = "Guest Optical", detectionType = DetectionType.OPTICAL_IR)).getOrThrow()
            repo.createLog("alice_123", ScanLog.create(id = "alice_1", title = "Alice Secret Bug", detectionType = DetectionType.MAGNETIC_EMF, peakMagnitudeUt = 109.0)).getOrThrow()
            repo.createLog("bob_456", ScanLog.create(id = "bob_1", title = "Bob RF Beacon", detectionType = DetectionType.RF_WIRELESS, signalStrengthDbm = -45)).getOrThrow()

            assertEquals(listOf("guest_1"), repo.observeLogs(SessionState.LOCAL_GUEST_OWNER_ID).first().map { it.id })
            assertEquals(listOf("alice_1"), repo.observeLogs("alice_123").first().map { it.id })
            assertEquals(listOf("bob_1"), repo.observeLogs("bob_456").first().map { it.id })

            // Cross-tenant mutation attempt: Bob trying to overwrite Alice's log MUST fail
            val crossUpdate = repo.updateLog("bob_456", "alice_1", ScanLogStatus.RESOLVED, ThreatLevel.LOW, "Tampered by Bob")
            assertTrue("Cross-account update must fail", crossUpdate.isFailure)
            assertTrue(crossUpdate.exceptionOrNull() is NoSuchElementException)

            val aliceIntact = repo.getVisibleLogsOnce("alice_123").single()
            assertEquals(ScanLogStatus.ACTIVE, aliceIntact.statusEnum)
            assertEquals("Alice Secret Bug", aliceIntact.title)
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f04_04_corruptUnknownAndLegacyDetectionTypeCodesParseSafelyWithoutCrash() {
        // Legacy wire strings map cleanly to canonical V2 enum values
        assertEquals(DetectionType.LENS_GLINT, DetectionType.fromCodeOrNull("LENS_REFLECTION"))
        assertEquals(DetectionType.MAGNETIC_EMF, DetectionType.fromCodeOrNull("MAGNETIC_RF"))
        assertEquals(DetectionType.RF_WIRELESS, DetectionType.fromCodeOrNull("NETWORK_SIGNAL"))
        assertEquals(DetectionType.AI_VISION, DetectionType.fromCodeOrNull("AI_OBJECT"))

        // Corrupt / unknown / null / blank codes return null for *OrNull and safe default for fromCode
        listOf("GHOST_LASER_9000", "", "   ", null, "DROP TABLE scan_logs;").forEach { hostile ->
            assertNull(DetectionType.fromCodeOrNull(hostile))
            assertEquals(DetectionType.MANUAL_INSPECTION, DetectionType.fromCode(hostile))
            assertNull(ThreatLevel.fromCodeOrNull(hostile))
            assertEquals(ThreatLevel.MEDIUM, ThreatLevel.fromCode(hostile))
            assertNull(ScanLogStatus.fromCodeOrNull(hostile))
            assertEquals(ScanLogStatus.ACTIVE, ScanLogStatus.fromCode(hostile))
        }

        // Turkish locale invariance for legacy and canonical codes
        E2eHardwareShadows.withDefaultLocale("tr-TR") {
            assertEquals(DetectionType.OPTICAL_IR, DetectionType.fromCodeOrNull("optical_ir"))
            assertEquals(DetectionType.AI_VISION, DetectionType.fromCodeOrNull("ai_object"))
            assertEquals(ThreatLevel.CRITICAL, ThreatLevel.fromCodeOrNull("critical"))
            assertEquals(ScanLogStatus.FALSE_POSITIVE, ScanLogStatus.fromCodeOrNull("false_positive"))
        }
    }

    @Test
    fun e2e_t2_f04_05_privacyPostureFloorsAtZeroUnderExtremeCriticalFloodAndRecoversOnResolve() {
        val criticalFlood = (1..6).map { idx ->
            ScanLog.create(
                id = "crit_$idx",
                title = "Critical Threat #$idx",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.CRITICAL,
                status = ScanLogStatus.ACTIVE
            )
        }
        assertEquals("6 CRITICAL logs (168 deduction) must clamp to 0, never negative", 0, PrivacyPostureCalculator.calculateScore(criticalFlood))

        val resolvedAll = criticalFlood.mapIndexed { idx, log ->
            log.copy(status = if (idx % 2 == 0) ScanLogStatus.RESOLVED.name else ScanLogStatus.FALSE_POSITIVE.name)
        }
        assertEquals("Resolving/marking false-positive on all findings must restore score to 100", 100, PrivacyPostureCalculator.calculateScore(resolvedAll))
    }

    @Test
    fun e2e_t2_f04_06_updatingAlreadyDeletedOrNonExistentLogFailsCleanlyWithoutResurrecting() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        try {
            val cloud = CameraScoutE2eRule.FakeScanLogCloudPort(failWrites = true)
            val repo = OfflineFirstScanLogRepository(
                scanLogDao = db.scanLogDao(),
                cloudPort = cloud,
                clock = FakeMonotonicClock(),
                ioDispatcher = UnconfinedTestDispatcher(testScheduler)
            )

            repo.createLog("alice_123", ScanLog.create(id = "tomb_1", title = "To Delete", detectionType = DetectionType.OPTICAL_IR)).getOrThrow()
            repo.deleteLog("alice_123", "tomb_1").getOrThrow()
            assertEquals(SyncStatus.PENDING_DELETE, db.scanLogDao().getById("alice_123", "tomb_1")?.syncState)

            val updateTombstoned = repo.updateLog("alice_123", "tomb_1", ScanLogStatus.ACTIVE, ThreatLevel.HIGH, "Trying to resurrect")
            assertTrue("Updating a tombstoned log must fail cleanly", updateTombstoned.isFailure)
            assertTrue(updateTombstoned.exceptionOrNull() is IllegalStateException)
            assertTrue("Tombstoned log must stay invisible", repo.getVisibleLogsOnce("alice_123").isEmpty())

            val updateMissing = repo.updateLog("alice_123", "non_existent_999", ScanLogStatus.RESOLVED, ThreatLevel.LOW, "Missing")
            assertTrue(updateMissing.isFailure)
            assertTrue(updateMissing.exceptionOrNull() is NoSuchElementException)
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f04_07_extremeFieldLengthsAndOutOfRangeConfidenceAreBoundedSafely() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        try {
            val repo = OfflineFirstScanLogRepository(
                scanLogDao = db.scanLogDao(),
                cloudPort = null,
                clock = FakeMonotonicClock(),
                ioDispatcher = UnconfinedTestDispatcher(testScheduler)
            )
            val hugeHigh = ScanLog.create(
                id = "bounds_hi",
                title = "T".repeat(400),
                detectionType = DetectionType.AI_VISION,
                confidenceScore = 999,
                roomLocation = "R".repeat(300),
                notes = "N".repeat(5000)
            )
            val hugeLow = ScanLog.create(
                id = "bounds_lo",
                title = "Low Confidence Clamped",
                detectionType = DetectionType.MANUAL_INSPECTION,
                confidenceScore = -42
            )
            assertEquals(100L, hugeHigh.confidenceScore)
            assertEquals(0L, hugeLow.confidenceScore)

            repo.createLog(SessionState.LOCAL_GUEST_OWNER_ID, hugeHigh).getOrThrow()
            repo.updateLog(
                ownerUserId = SessionState.LOCAL_GUEST_OWNER_ID,
                logId = "bounds_hi",
                status = ScanLogStatus.ACTIVE,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Z".repeat(300),
                notes = "M".repeat(5000)
            ).getOrThrow()

            val stored = repo.getVisibleLogsOnce(SessionState.LOCAL_GUEST_OWNER_ID).single()
            assertTrue("Room location must be bounded to <= 120 chars", stored.roomLocation.length <= 120)
            assertTrue("Notes must be bounded to <= 2000 chars", stored.notes.length <= 2000)
        } finally {
            db.close()
        }
    }

    // =========================================================================
    // F05: Cloud Scan Log Sync & Firestore Security Rules (7 Tests)
    // =========================================================================

    @Test
    fun e2e_t2_f05_01_hangingOfflineCloudPortNeverHangsLocalCreateUpdateOrDelete() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = CameraScoutSignatureDatabase.buildInMemory(context)
        val hangingPort = object : ScanLogCloudSyncPort {
            override fun observeScanLogs(userId: String): Flow<List<ScanLog>> = MutableStateFlow(emptyList())
            override suspend fun upsertScanLog(userId: String, log: ScanLog): Result<Unit> {
                delay(60_000L)
                return Result.success(Unit)
            }
            override suspend fun updateScanLogFields(
                userId: String,
                logId: String,
                status: ScanLogStatus,
                threatLevel: ThreatLevel,
                roomLocation: String,
                notes: String
            ): Result<Unit> {
                delay(60_000L)
                return Result.success(Unit)
            }
            override suspend fun deleteScanLog(userId: String, logId: String): Result<Unit> {
                delay(60_000L)
                return Result.success(Unit)
            }
        }

        try {
            val repo = OfflineFirstScanLogRepository(
                scanLogDao = db.scanLogDao(),
                cloudPort = hangingPort,
                clock = FakeMonotonicClock(),
                ioDispatcher = UnconfinedTestDispatcher(testScheduler),
                cloudWriteTimeoutMs = 150L
            )

            val created = repo.createLog("alice_123", ScanLog.create(id = "hang_1", title = "Offline IR", detectionType = DetectionType.OPTICAL_IR))
            assertTrue("Local createLog must succeed despite hung cloud socket", created.isSuccess)
            assertEquals(SyncStatus.PENDING_UPSERT, db.scanLogDao().getById("alice_123", "hang_1")?.syncState)

            val updated = repo.updateLog("alice_123", "hang_1", ScanLogStatus.RESOLVED, ThreatLevel.HIGH, "Updated offline")
            assertTrue("Local updateLog must succeed despite hung cloud socket", updated.isSuccess)
            assertEquals(SyncStatus.PENDING_UPSERT, db.scanLogDao().getById("alice_123", "hang_1")?.syncState)

            val deleted = repo.deleteLog("alice_123", "hang_1")
            assertTrue("Local deleteLog must succeed despite hung cloud socket", deleted.isSuccess)
            assertEquals(SyncStatus.PENDING_DELETE, db.scanLogDao().getById("alice_123", "hang_1")?.syncState)
            assertTrue("Deleted log must disappear immediately from UI query", repo.getVisibleLogsOnce("alice_123").isEmpty())

            val syncRes = repo.syncPending("alice_123")
            assertTrue("Timed-out syncPending must return clean Result.failure instead of hanging", syncRes.isFailure)
        } finally {
            db.close()
        }
    }

    @Test
    fun e2e_t2_f05_02_scanLogTombstoneSurvivesProcessRestartAndBlocksStaleCloudResurrection() {
        withE2eRule(
            CameraScoutE2eRule(
                cloudAvailable = true,
                usePersistentDbFile = true
            )
        ) { e2e ->
            val aliceLog = ScanLog.create(
                id = "alice_restart_tombstone",
                title = "Hidden Outlet Camera",
                detectionType = DetectionType.LENS_GLINT,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Suite 901"
            )
            runBlocking {
                e2e.scanLogStore.createLog("alice_123", aliceLog).getOrThrow()
                e2e.scanLogCloudPort.failWrites = true
                e2e.scanLogStore.deleteLog("alice_123", aliceLog.id).getOrThrow()
                assertTrue(e2e.scanLogStore.getVisibleLogsOnce("alice_123").isEmpty())
            }

            // Full process restart reopening exact SQLite database file
            e2e.simulateProcessRestart()

            runBlocking {
                // Inject stale cloud snapshot that STILL contains the deleted row
                e2e.scanLogStore.handleCloudSnapshot("alice_123", listOf(aliceLog))
                assertTrue(
                    "Persisted Room tombstone MUST block stale cloud snapshot from resurrecting deleted log",
                    e2e.scanLogStore.getVisibleLogsOnce("alice_123").isEmpty()
                )

                // Link recovers -> syncPending flushes tombstone cleanly
                e2e.scanLogCloudPort.failWrites = false
                val flushed = e2e.scanLogStore.syncPending("alice_123").getOrThrow()
                assertEquals(1, flushed)
                assertEquals(listOf(aliceLog.id), e2e.scanLogCloudPort.deletedByUser["alice_123"])
            }
        }
    }

    @Test
    fun e2e_t2_f05_03_scanLogRepositoryRejectsNullFirestoreOrSignedOutOrMismatchedUid() = runTest {
        val offlineRepo = ScanLogRepository(db = null, auth = null)
        assertTrue(offlineRepo.observeScanLogs("alice_123").first().isEmpty())
        assertTrue(offlineRepo.getScanLogs("alice_123").isFailure)
        assertTrue(offlineRepo.getScanLogById("alice_123", "log_1").isFailure)
        assertTrue(offlineRepo.createScanLog(ScanLog.create(title = "Test", detectionType = DetectionType.OPTICAL_IR)).isFailure)
        assertTrue(offlineRepo.upsertScanLog("alice_123", ScanLog.create(id = "l1", title = "Test", detectionType = DetectionType.OPTICAL_IR)).isFailure)
        assertTrue(offlineRepo.updateScanLogFields("alice_123", "l1", ScanLogStatus.RESOLVED, ThreatLevel.LOW, "Room", "Notes").isFailure)
        assertTrue(offlineRepo.deleteScanLog("alice_123", "l1").isFailure)
        assertTrue(offlineRepo.deleteScanLog("l1").isFailure)
    }

    @Test
    fun e2e_t2_f05_04_firestoreRulesEnforceDefaultDenyAndRejectSpoofedUidAndCrossTenantAccess() {
        val rules = File(resolveRepoRoot(), "firestore.rules").readText()

        assertTrue("Global default-deny catch-all must exist", rules.contains("match /{document=**}"))
        assertTrue("Global default-deny must deny read, write", rules.contains("allow read, write: if false;"))
        assertTrue("Rules must enforce request.auth.uid == userId", rules.contains("request.auth.uid == userId"))
        assertTrue("Rules must reject spoofed body userId != request.auth.uid", rules.contains("data.userId == request.auth.uid"))
        assertTrue("Rules must validate document IDs against strict allowlist regex", rules.contains("^[a-zA-Z0-9_\\\\-]+$"))
        assertTrue("Rules must enforce immutable userId on update", rules.contains("incoming().userId == existing().userId"))
        assertTrue("Rules must enforce immutable createdAt on update", rules.contains("incoming().createdAt == existing().createdAt"))
        assertTrue("Rules must enforce immutable detectionType on scan_logs update", rules.contains("incoming().detectionType == existing().detectionType"))
        assertTrue("Rules must verify existing owner on delete", rules.contains("existing().userId == request.auth.uid"))
    }

    @Test
    fun e2e_t2_f05_05_firestoreRulesAndBlueprintParityMatchAllCanonicalDetectionTypesAndRejectLegacyCodes() {
        val repoRoot = resolveRepoRoot()
        val rules = File(repoRoot, "firestore.rules").readText()
        val blueprint = JSONObject(File(repoRoot, "firebase-blueprint.json").readText())

        val canonicalKotlinTypes = DetectionType.entries.map { it.name }.toSet()
        val blueprintEnumJson = blueprint
            .getJSONObject("entities")
            .getJSONObject("ScanLog")
            .getJSONObject("properties")
            .getJSONObject("detectionType")
            .getJSONArray("enum")
        val blueprintTypes = (0 until blueprintEnumJson.length()).map { blueprintEnumJson.getString(it) }.toSet()

        assertEquals("firebase-blueprint.json ScanLog.detectionType enum must match Kotlin DetectionType 1:1", canonicalKotlinTypes, blueprintTypes)

        val rulesBlock = rules.substringAfter("function isValidDetectionType(val)").substringBefore("}")
        for (canonical in canonicalKotlinTypes) {
            assertTrue("firestore.rules isValidDetectionType must allow '$canonical'", rulesBlock.contains("'$canonical'"))
        }

        // Legacy detection strings must be rejected by both firestore.rules and firebase-blueprint.json
        listOf("LENS_REFLECTION", "MAGNETIC_RF", "NETWORK_SIGNAL", "AI_OBJECT").forEach { legacy ->
            assertFalse("firestore.rules must NOT permit legacy detectionType '$legacy'", rulesBlock.contains("'$legacy'"))
            assertFalse("firebase-blueprint.json must NOT permit legacy detectionType '$legacy'", legacy in blueprintTypes)
        }
    }

    @Test
    fun e2e_t2_f05_06_firestoreRulesAndBlueprintPermitNullableTelemetryWithStrictNumericBounds() {
        val repoRoot = resolveRepoRoot()
        val rules = File(repoRoot, "firestore.rules").readText()
        val blueprint = JSONObject(File(repoRoot, "firebase-blueprint.json").readText())

        val scanLogEntity = blueprint.getJSONObject("entities").getJSONObject("ScanLog")
        val props = scanLogEntity.getJSONObject("properties")
        val requiredArr = scanLogEntity.getJSONArray("required")
        val requiredFields = (0 until requiredArr.length()).map { requiredArr.getString(it) }.toSet()

        listOf("peakMagnitudeUt", "signalStrengthDbm", "macOrBssid").forEach { optionalField ->
            assertFalse("Optional modality field '$optionalField' must NOT be required in blueprint", optionalField in requiredFields)
            val typeArr = props.getJSONObject(optionalField).getJSONArray("type")
            val types = (0 until typeArr.length()).map { typeArr.getString(it) }.toSet()
            assertTrue("Blueprint field '$optionalField' must explicitly allow null", "null" in types)
        }

        // Verify strict numeric bounds & extra-key blocking in firestore.rules
        assertTrue(rules.contains("data.peakMagnitudeUt >= 0 && data.peakMagnitudeUt <= 100000"))
        assertTrue(rules.contains("data.signalStrengthDbm >= -150 && data.signalStrengthDbm <= 50"))
        assertTrue(rules.contains("data.confidenceScore >= 0 && data.confidenceScore <= 100"))
        assertTrue(rules.contains("data.createdAt <= request.time"))
        assertTrue(rules.contains("incoming().keys().hasOnly(["))
    }

    @Test
    fun e2e_t2_f05_07_firestoreRulesAndBlueprintParityForCustomSignatureCategoriesAndRanges() {
        val repoRoot = resolveRepoRoot()
        val rules = File(repoRoot, "firestore.rules").readText()
        val blueprint = JSONObject(File(repoRoot, "firebase-blueprint.json").readText())

        val kotlinCategories = DeviceSignatureCategory.assignableCategories.map { it.code }.toSet()
        val bpCatArr = blueprint
            .getJSONObject("entities")
            .getJSONObject("CustomDeviceSignature")
            .getJSONObject("properties")
            .getJSONObject("category")
            .getJSONArray("enum")
        val blueprintCategories = (0 until bpCatArr.length()).map { bpCatArr.getString(it) }.toSet()

        assertEquals("CustomDeviceSignature categories in blueprint must match Kotlin assignableCategories 1:1", kotlinCategories, blueprintCategories)

        val rulesCatBlock = rules.substringAfter("function isValidSignatureCategory(val)").substringBefore("}")
        for (cat in kotlinCategories) {
            assertTrue("firestore.rules must allow signature category '$cat'", rulesCatBlock.contains("'$cat'"))
        }

        // Verify inverted/out-of-bounds min/max range guards exist in firestore.rules
        assertTrue(rules.contains("data.aspectRatioMin >= 0.1 && data.aspectRatioMin <= 10.0"))
        assertTrue(rules.contains("data.aspectRatioMax >= data.aspectRatioMin && data.aspectRatioMax <= 10.0"))
        assertTrue(rules.contains("data.expectedMagneticMinUt >= 0 && data.expectedMagneticMinUt <= 5000"))
        assertTrue(rules.contains("data.expectedMagneticMaxUt >= data.expectedMagneticMinUt && data.expectedMagneticMaxUt <= 5000"))
    }
}
