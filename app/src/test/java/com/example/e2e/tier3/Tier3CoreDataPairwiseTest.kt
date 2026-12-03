package com.example.e2e.tier3

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import com.example.BuildConfig
import com.example.MainActivity
import com.example.core.firebase.FirebaseBootstrap
import com.example.data.auth.SessionState
import com.example.data.auth.ownerUserId
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.DeviceSignatureEntity
import com.example.data.network.NetworkReconnectMonitor
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ScannerFilterMode
import com.example.data.model.ThreatLevel
import com.example.data.pdf.PdfPassphrasePolicy
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.data.repository.PrivacyPostureCalculator
import com.example.data.repository.SignatureCloudSyncState
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2ePdfOracle
import com.example.ui.reports.ReportsViewModel
import com.example.ui.scanner.ScannerViewModel
import com.example.util.AppCheckInitializer
import com.example.util.DeviceSignatureMatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowNetwork
import org.robolectric.shadows.ShadowNetworkCapabilities

/**
 * Tier 3 Pairwise Cross-Feature E2E Suite — Core, Auth, Data, Sync & PDF (`E2E-T3-01` .. `E2E-T3-14`).
 *
 * Covers 14 strictly unique cross-feature combinations defined in `TEST_INFRA.md § Tier 3 Canonical Pairwise Index`.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Tier3CoreDataPairwiseTest {

    private fun runWithE2eEnv(
        testName: String,
        grantAllPermissionsOnStart: Boolean = true,
        completeOnboardingOnStart: Boolean = true,
        corruptPrefsBeforeLaunch: Boolean = false,
        initialSession: SessionState = SessionState.LocalGuest,
        cloudAvailable: Boolean = false,
        usePersistentDbFile: Boolean = false,
        block: suspend (CameraScoutE2eRule) -> Unit
    ) {
        val env = CameraScoutE2eRule(
            grantAllPermissionsOnStart = grantAllPermissionsOnStart,
            completeOnboardingOnStart = completeOnboardingOnStart,
            corruptPrefsBeforeLaunch = corruptPrefsBeforeLaunch,
            initialSession = initialSession,
            cloudAvailable = cloudAvailable,
            usePersistentDbFile = usePersistentDbFile
        )
        val statement = env.apply(
            object : Statement() {
                override fun evaluate() {
                    runBlocking {
                        block(env)
                    }
                }
            },
            Description.createTestDescription(Tier3CoreDataPairwiseTest::class.java, testName)
        )
        statement.evaluate()
    }

    private suspend fun waitUntilCondition(
        timeoutMs: Long = 5_000L,
        message: String = "Condition was not satisfied within timeout",
        condition: suspend () -> Boolean
    ) {
        val deadlineNs = System.nanoTime() + timeoutMs * 1_000_000L
        while (System.nanoTime() < deadlineNs) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
            delay(15L)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(message, condition())
    }

    private fun buildCustomSignature(
        id: String,
        name: String,
        category: DeviceSignatureCategory,
        ownerUserId: String,
        threatLevel: ThreatLevel = ThreatLevel.HIGH,
        emitsNearIr: Boolean = true,
        wirelessHint: String = "CustomRF_${id}"
    ): DeviceSignatureEntity = DeviceSignatureEntity(
        id = id,
        name = name,
        category = category.code,
        threatLevel = threatLevel.name,
        cameraAppearance = "Custom forensic profile for $name (${category.label})",
        irCameraLook = "850nm/940nm near-IR emitter signature",
        glintCameraLook = "Circular retro-reflective pinhole lens glint",
        shapeGeometry = "COMPACT_RECT_BLOCK",
        aspectRatioMin = 0.6f,
        aspectRatioMax = 1.8f,
        hasDarkApertureCore = true,
        emitsNearIr = emitsNearIr,
        hasRetroReflectiveGlint = true,
        expectedMagneticMinUt = 55f,
        expectedMagneticMaxUt = 185f,
        acRippleExpected = true,
        wirelessSignatureHint = wirelessHint,
        commonConcealmentHosts = "Ceiling bezel, wall adapter",
        inspectionChecklist = "Inspect lens aperture and isolate power source.",
        isActiveInDetector = true,
        isCustomUserEntry = true,
        ownerUserId = ownerUserId
    )

    private inline fun <reified VM : ViewModel> createScopedViewModel(
        store: ViewModelStore,
        crossinline creator: () -> VM
    ): VM {
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : ViewModel> create(modelClass: Class<T>): T = creator() as T
        }
        return ViewModelProvider(store, factory)[VM::class.java]
    }

    /**
     * E2E-T3-01 (`F2×F4`): Offline LocalGuest cold launch + Room scan logs + Privacy Posture.
     */
    @Test
    fun e2e_t3_01() = runWithE2eEnv(
        testName = "e2e_t3_01",
        grantAllPermissionsOnStart = false,
        completeOnboardingOnStart = true,
        cloudAvailable = false,
        initialSession = SessionState.LocalGuest
    ) { env ->
        assertFalse("Offline build must report Firebase unconfigured", FirebaseBootstrap.isConfigured(env.app))
        assertEquals(SessionState.LocalGuest, env.authRepo.sessionState.value)
        assertEquals(SessionState.LOCAL_GUEST_OWNER_ID, env.authRepo.sessionState.value.ownerUserId)

        // Cold-launch MainActivity offline in LocalGuest mode without crashing
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Lifecycle.State.RESUMED, scenario.state)

            val guestOwner = SessionState.LOCAL_GUEST_OWNER_ID
            assertEquals(100, PrivacyPostureCalculator.calculateScore(env.scanLogStore.observeLogs(guestOwner).first()))

            // Persist multi-modality offline Room scan logs (strictly nullable telemetry)
            val irLog = env.scanLogStore.createLog(
                guestOwner,
                ScanLog.create(
                    id = "guest_ir_01",
                    userId = guestOwner,
                    title = "850nm Smoke Alarm Emitter",
                    detectionType = DetectionType.OPTICAL_IR,
                    threatLevel = ThreatLevel.HIGH,
                    roomLocation = "Bedroom 2",
                    peakMagnitudeUt = null,
                    signalStrengthDbm = null,
                    macOrBssid = null
                )
            ).getOrThrow()
            assertNull(irLog.resolvedPeakMagnitudeUt)
            assertNull(irLog.resolvedSignalStrengthDbm)
            assertNull(irLog.resolvedMacOrBssid)

            env.scanLogStore.createLog(
                guestOwner,
                ScanLog.create(
                    id = "guest_mag_02",
                    userId = guestOwner,
                    title = "Hidden Buck Converter Flux",
                    detectionType = DetectionType.MAGNETIC_EMF,
                    threatLevel = ThreatLevel.CRITICAL,
                    roomLocation = "Bedroom 2",
                    peakMagnitudeUt = 114.6,
                    signalStrengthDbm = null,
                    macOrBssid = null
                )
            ).getOrThrow()

            val activeLogs = env.scanLogStore.observeLogs(guestOwner).first()
            assertEquals(2, activeLogs.size)
            assertEquals(54, PrivacyPostureCalculator.calculateScore(activeLogs)) // 100 - 18 (HIGH) - 28 (CRITICAL)

            // Resolve CRITICAL -> 82; mark HIGH FALSE_POSITIVE -> 100
            env.scanLogStore.updateLog(
                ownerUserId = guestOwner,
                logId = "guest_mag_02",
                status = ScanLogStatus.RESOLVED,
                threatLevel = ThreatLevel.CRITICAL,
                notes = "Removed covert adapter"
            ).getOrThrow()
            assertEquals(82, PrivacyPostureCalculator.calculateScore(env.scanLogStore.observeLogs(guestOwner).first()))

            env.scanLogStore.updateLog(
                ownerUserId = guestOwner,
                logId = "guest_ir_01",
                status = ScanLogStatus.FALSE_POSITIVE,
                threatLevel = ThreatLevel.HIGH,
                notes = "Confirmed smoke detector status LED"
            ).getOrThrow()
            assertEquals(100, PrivacyPostureCalculator.calculateScore(env.scanLogStore.observeLogs(guestOwner).first()))
        }
    }

    /**
     * E2E-T3-02 (`F3×F7`): Multi-account sign-in/sign-out isolation on custom signature cloud sync
     * (Alice -> LocalGuest -> Bob).
     */
    @Test
    fun e2e_t3_02() = runWithE2eEnv(
        testName = "e2e_t3_02",
        cloudAvailable = true,
        initialSession = SessionState.LocalGuest
    ) { env ->
        env.deviceSignatureStore.seedBuiltInCatalogIfNeeded()
        assertEquals(0, env.signatureCloudPort.activeSubscriptions.get())

        // 1. Alice signs in, goes offline, and saves a private custom signature
        val alice = SessionState.Authenticated("alice_123", "alice@camerascout.test", "Alice")
        env.authRepo.setSession(alice)
        waitUntilCondition(message = "Alice signature cloud sync observer did not subscribe") {
            env.signatureCloudPort.activeSubscriptions.get() >= 1
        }

        env.signatureCloudPort.failWrites = true
        val aliceSig = buildCustomSignature(
            id = "custom_alice_private_cam",
            name = "Alice Private Smoke Cam",
            category = DeviceSignatureCategory.HIDDEN_CAMERA,
            ownerUserId = "alice_123",
            threatLevel = ThreatLevel.CRITICAL
        )
        env.deviceSignatureStore.upsertCustom("alice_123", aliceSig).getOrThrow()

        val aliceVisibleCustom = env.deviceSignatureStore.observeAll("alice_123").first().filter { it.isCustomUserEntry }
        assertEquals(listOf("custom_alice_private_cam"), aliceVisibleCustom.map { it.id })

        // 2. Alice signs out -> returns to LocalGuest, active subscriptions drop to 0, 0 Alice leakage
        env.authRepo.signOut(env.app).getOrThrow()
        assertEquals(SessionState.LocalGuest, env.authRepo.sessionState.value)
        waitUntilCondition(message = "Signature cloud observer did not stop on sign-out") {
            env.signatureCloudPort.activeSubscriptions.get() == 0
        }
        val guestCustom = env.deviceSignatureStore.observeAll(SessionState.LOCAL_GUEST_OWNER_ID).first()
            .filter { it.isCustomUserEntry }
        assertTrue("LocalGuest must see 0 of Alice's custom signatures", guestCustom.isEmpty())

        // 3. Bob signs in online -> reconciles his own vault without seeing or uploading Alice's entries
        env.signatureCloudPort.failWrites = false
        val bob = SessionState.Authenticated("bob_456", "bob@camerascout.test", "Bob")
        env.authRepo.setSession(bob)
        waitUntilCondition(message = "Bob signature cloud sync observer did not settle initial sync") {
            env.signatureCloudPort.activeSubscriptions.get() >= 1 &&
                env.deviceSignatureStore.syncState.value is SignatureCloudSyncState.Synced
        }

        val bobSig = buildCustomSignature(
            id = "custom_bob_rf_tracker",
            name = "Bob Vehicle Tracker",
            category = DeviceSignatureCategory.TRACKER_RF_BUG,
            ownerUserId = "bob_456"
        )
        env.deviceSignatureStore.upsertCustom("bob_456", bobSig).getOrThrow()
        env.deviceSignatureStore.retrySync("bob_456")

        val bobCustom = env.deviceSignatureStore.observeAll("bob_456").first().filter { it.isCustomUserEntry }
        assertEquals(listOf("custom_bob_rf_tracker"), bobCustom.map { it.id })
        assertTrue(
            "Bob's cloud uploads must never include Alice's custom signature",
            env.signatureCloudPort.uploadedByUser["bob_456"].orEmpty().none { it.id == "custom_alice_private_cam" }
        )
        assertTrue(
            "Bob's own custom signature must upload to Bob's cloud collection",
            env.signatureCloudPort.uploadedByUser["bob_456"].orEmpty().any { it.id == "custom_bob_rf_tracker" }
        )
        assertTrue(
            "Alice's failed offline signature must never have leaked to cloud",
            env.signatureCloudPort.uploadedByUser["alice_123"].isNullOrEmpty()
        )
    }

    /**
     * E2E-T3-03 (`F4×F9`): Multi-modality nullable scan logs -> AES-256 PDF export
     * (zero `-50 dBm` fabrication, real iText7 decrypt).
     */
    @Test
    fun e2e_t3_03() = runWithE2eEnv(
        testName = "e2e_t3_03",
        cloudAvailable = false
    ) { env ->
        val owner = SessionState.LOCAL_GUEST_OWNER_ID
        val multiModalLogs = listOf(
            ScanLog.create(
                id = "mm_opt_1",
                userId = owner,
                title = "850nm Vent Pinhole IR",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Suite 702",
                sensorSummary = "850nm halo confirmed",
                peakMagnitudeUt = null,
                signalStrengthDbm = null,
                macOrBssid = null
            ),
            ScanLog.create(
                id = "mm_mag_2",
                userId = owner,
                title = "AC/DC Buck Converter Flux",
                detectionType = DetectionType.MAGNETIC_EMF,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Suite 702",
                sensorSummary = "Stationary 60 Hz hum",
                peakMagnitudeUt = 118.6,
                signalStrengthDbm = null,
                macOrBssid = null
            ),
            ScanLog.create(
                id = "mm_rf_3",
                userId = owner,
                title = "Hikvision IP Stream",
                detectionType = DetectionType.RF_WIRELESS,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Suite 702",
                sensorSummary = "Wi-Fi 2.4GHz camera OUI",
                peakMagnitudeUt = null,
                signalStrengthDbm = -43,
                macOrBssid = "C0:56:E3:AA:BB:CC"
            ),
            ScanLog.create(
                id = "mm_sonar_4",
                userId = owner,
                title = "Hollow Cavity Acoustic Lock",
                detectionType = DetectionType.PROXIMITY_SONAR,
                threatLevel = ThreatLevel.MEDIUM,
                roomLocation = "Suite 702",
                sensorSummary = "CLEAN ultrasonic echo 32.0 cm",
                peakMagnitudeUt = null,
                signalStrengthDbm = null,
                macOrBssid = null
            )
        )
        multiModalLogs.forEach { env.scanLogStore.createLog(owner, it).getOrThrow() }

        val stored = env.scanLogStore.getVisibleLogsOnce(owner)
        assertEquals(4, stored.size)
        val byId = stored.associateBy { it.id }
        assertNull(byId.getValue("mm_opt_1").resolvedSignalStrengthDbm)
        assertNull(byId.getValue("mm_opt_1").resolvedPeakMagnitudeUt)
        assertEquals(118.6, byId.getValue("mm_mag_2").resolvedPeakMagnitudeUt!!, 0.01)
        assertNull(byId.getValue("mm_mag_2").resolvedSignalStrengthDbm)
        assertEquals(-43, byId.getValue("mm_rf_3").resolvedSignalStrengthDbm)
        assertEquals("C0:56:E3:AA:BB:CC", byId.getValue("mm_rf_3").resolvedMacOrBssid)
        assertNull(byId.getValue("mm_sonar_4").resolvedSignalStrengthDbm)

        // Export real AES-256 PDF and verify with real iText7 PdfReader
        val reportA = env.container.pdfExporter.exportAuditPdf(
            logs = stored,
            roomName = "Executive Suite 702",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("AuditPair#303!"),
            auditorLabel = "Local Guest Inspector"
        ).getOrThrow()

        E2ePdfOracle.assertJcaPriority1NotHijacked()
        assertTrue(reportA.isEncrypted)
        assertEquals(4, reportA.logCount)
        E2ePdfOracle.assertAllLegacyAndWrongPasswordsRejected(reportA.pdfFile)

        val decrypted = E2ePdfOracle.extractPdfText(reportA.pdfFile, "AuditPair#303!")
        E2ePdfOracle.assertNoFabricatedTelemetry(decrypted)
        assertFalse("Must never fabricate 0.0 µT for non-magnetic findings", decrypted.contains("0.0 µT"))
        assertTrue("PDF must contain measured magnetic reading", decrypted.contains("118.6"))
        assertTrue("PDF must contain measured RF RSSI", decrypted.contains("-43 dBm"))
        assertTrue("PDF must contain measured MAC", decrypted.contains("C0:56:E3:AA:BB:CC"))
        assertTrue("PDF must contain sonar summary", decrypted.contains("32.0 cm"))

        // SHA-256 attestation must be passphrase-independent (zero offline password oracle)
        val reportB = env.container.pdfExporter.exportAuditPdf(
            logs = stored,
            roomName = "Executive Suite 702",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("DifferentPass#999!"),
            auditorLabel = "Local Guest Inspector"
        ).getOrThrow()
        assertEquals(reportA.sha256Fingerprint, reportB.sha256Fingerprint)
    }

    /**
     * E2E-T3-04 (`F6×F7`): Local 7-category custom signature CRUD + durable outbox/tombstone sync
     * reconciliation surviving full process restart.
     */
    @Test
    fun e2e_t3_04() = runWithE2eEnv(
        testName = "e2e_t3_04",
        cloudAvailable = true,
        usePersistentDbFile = true,
        initialSession = SessionState.Authenticated("alice_123", "alice@camerascout.test", "Alice")
    ) { env ->
        env.deviceSignatureStore.seedBuiltInCatalogIfNeeded()
        waitUntilCondition(message = "Alice initial signature observer did not subscribe") {
            env.signatureCloudPort.activeSubscriptions.get() >= 1 &&
                env.deviceSignatureStore.syncState.value is SignatureCloudSyncState.Synced
        }

        // Create 1 custom signature in EVERY one of the 7 assignable categories while online
        val allSevenCategories = DeviceSignatureCategory.assignableCategories
        assertEquals(7, allSevenCategories.size)
        for (cat in allSevenCategories) {
            val sig = buildCustomSignature(
                id = "custom_cat_${cat.code.lowercase()}",
                name = "Custom ${cat.label}",
                category = cat,
                ownerUserId = "alice_123"
            )
            env.deviceSignatureStore.upsertCustom("alice_123", sig).getOrThrow()
        }

        val syncedSeven = env.database.deviceSignatureDao().getCustomForOwnerOnce("alice_123")
        assertEquals(7, syncedSeven.size)
        assertEquals(allSevenCategories.map { it.code }.toSet(), syncedSeven.map { it.category }.toSet())
        // Mirror cloud state before going offline
        env.signatureCloudPort.snapshotFlowFor("alice_123").value = syncedSeven

        // Go offline: delete NETWORK_INFRASTRUCTURE (tombstone) & add SMART_HOME_SENSOR (outbox)
        env.signatureCloudPort.failWrites = true
        val deletedId = syncedSeven.first { it.category == DeviceSignatureCategory.NETWORK_INFRASTRUCTURE.code }.id
        env.deviceSignatureStore.deleteCustom("alice_123", deletedId).getOrThrow()

        val offlineAdded = buildCustomSignature(
            id = "custom_offline_smart_sensor",
            name = "Offline Smart Hub Sensor",
            category = DeviceSignatureCategory.SMART_HOME_SENSOR,
            ownerUserId = "alice_123"
        )
        env.deviceSignatureStore.upsertCustom("alice_123", offlineAdded).getOrThrow()

        val visiblePreRestart = env.deviceSignatureStore.observeAll("alice_123").first().filter { it.isCustomUserEntry }
        assertTrue(visiblePreRestart.none { it.id == deletedId })
        assertTrue(visiblePreRestart.any { it.id == offlineAdded.id })

        // Simulate FULL PROCESS RESTART while cloud snapshot is STILL STALE (contains deletedId!)
        env.simulateProcessRestart()
        waitUntilCondition(message = "Restarted coordinator did not attach and process stale cloud snapshot") {
            env.signatureCloudPort.activeSubscriptions.get() >= 1 &&
                env.deviceSignatureStore.syncState.value is SignatureCloudSyncState.Offline
        }

        val visiblePostRestart = env.deviceSignatureStore.observeAll("alice_123").first().filter { it.isCustomUserEntry }
        assertTrue(
            "Persisted Room tombstone must block deleted signature from resurrecting after restart",
            visiblePostRestart.none { it.id == deletedId }
        )
        assertTrue(
            "Persisted Room PENDING_UPSERT must survive restart and stale cloud snapshot",
            visiblePostRestart.any { it.id == offlineAdded.id }
        )
        assertEquals(7, visiblePostRestart.size) // 6 remaining + 1 offline added

        // Reconnect and flush outbox + tombstones cleanly
        env.signatureCloudPort.failWrites = false
        env.deviceSignatureStore.retrySync("alice_123")
        assertTrue("Deleted signature tombstone must flush to cloud", env.signatureCloudPort.deletedIds.contains(deletedId))
        assertTrue(
            "Offline signature outbox must upload to cloud",
            env.signatureCloudPort.uploadedByUser["alice_123"].orEmpty().any { it.id == offlineAdded.id }
        )
        assertTrue(env.database.deviceSignatureDao().getPendingDeletesForOwner("alice_123").isEmpty())
        assertTrue(env.database.deviceSignatureDao().getPendingUpsertsForOwner("alice_123").isEmpty())
        assertEquals(SignatureCloudSyncState.Synced(7), env.deviceSignatureStore.syncState.value)
    }

    /**
     * E2E-T3-05 (`F8×F4`): Validated room name & preferences applied cleanly to new Room scan logs.
     */
    @Test
    fun e2e_t3_05() = runWithE2eEnv(
        testName = "e2e_t3_05",
        cloudAvailable = false
    ) { env ->
        assertTrue(env.preferencesRepository.setDefaultRoomName("  Conference Room B-404  "))
        assertFalse("Blank room name must be rejected", env.preferencesRepository.setDefaultRoomName("   "))
        env.preferencesRepository.setMagneticThreshold(110f)
        env.preferencesRepository.setIrSensitivity(0.72f)

        val prefs = env.preferencesRepository.preferencesFlow.first()
        assertEquals("Conference Room B-404", prefs.defaultRoomName)
        assertEquals(110f, prefs.magneticAlertThresholdUt, 0.01f)
        assertEquals(0.72f, prefs.irSensitivity, 0.01f)

        val vmStore = ViewModelStore()
        try {
            val reportsVm = createScopedViewModel(vmStore) { ReportsViewModel(env.container) }
            waitUntilCondition(message = "ReportsViewModel did not collect validated defaultRoomName") {
                reportsVm.uiState.value.defaultRoomName == "Conference Room B-404"
            }

            // Passing empty roomLocation falls back cleanly to the validated persisted room preference
            reportsVm.saveLogFromEditor(
                title = "HVAC Louver Specular Glint",
                roomLocation = "",
                detectionType = DetectionType.LENS_GLINT,
                threatLevel = ThreatLevel.HIGH,
                status = ScanLogStatus.ACTIVE,
                notes = "Verified under differential strobe"
            )

            waitUntilCondition(message = "New Room scan log was not persisted") {
                env.scanLogStore.getVisibleLogsOnce(SessionState.LOCAL_GUEST_OWNER_ID).size == 1
            }
            val saved = env.scanLogStore.getVisibleLogsOnce(SessionState.LOCAL_GUEST_OWNER_ID).single()
            assertEquals("Conference Room B-404", saved.roomLocation)
            assertEquals(DetectionType.LENS_GLINT, saved.detectionTypeEnum)
            assertEquals(ThreatLevel.HIGH, saved.threatLevelEnum)
            assertNull(saved.resolvedSignalStrengthDbm)
            assertNull(saved.resolvedPeakMagnitudeUt)
        } finally {
            vmStore.clear()
        }
    }

    /**
     * E2E-T3-06 (`F5×F3`): Cloud scan log sync listener starts on sign-in and stops completely on sign-out.
     */
    @Test
    fun e2e_t3_06() = runWithE2eEnv(
        testName = "e2e_t3_06",
        cloudAvailable = true,
        initialSession = SessionState.LocalGuest
    ) { env ->
        assertEquals("LocalGuest must never start cloud scan log listener", 0, env.scanLogCloudPort.activeSubscriptions.get())

        // Sign in as Alice -> listener subscribes and reconciles incoming cloud logs
        env.authRepo.setSession(SessionState.Authenticated("alice_123", "alice@camerascout.test", "Alice"))
        waitUntilCondition(message = "Scan log cloud sync listener did not start on sign-in") {
            env.scanLogCloudPort.activeSubscriptions.get() == 1
        }

        val cloudLog1 = ScanLog.create(
            id = "cloud_sync_1",
            userId = "alice_123",
            title = "Hallway Dome Camera",
            detectionType = DetectionType.AI_VISION,
            threatLevel = ThreatLevel.HIGH,
            roomLocation = "Hallway"
        )
        env.scanLogCloudPort.snapshotFlowFor("alice_123").value = listOf(cloudLog1)
        waitUntilCondition(message = "Cloud snapshot was not reconciled into Alice's Room table") {
            env.scanLogStore.getVisibleLogsOnce("alice_123").any { it.id == "cloud_sync_1" }
        }

        // Sign out -> listener cancels completely (activeSubscriptions == 0)
        env.authRepo.signOut(env.app).getOrThrow()
        waitUntilCondition(message = "Scan log cloud listener did not stop completely on sign-out") {
            env.scanLogCloudPort.activeSubscriptions.get() == 0
        }

        // Subsequent cloud emissions after sign-out must NOT be collected into Room
        val postSignOutLog = ScanLog.create(
            id = "cloud_after_signout_2",
            userId = "alice_123",
            title = "Should Not Reconcile While Signed Out",
            detectionType = DetectionType.OPTICAL_IR
        )
        env.scanLogCloudPort.snapshotFlowFor("alice_123").value = listOf(cloudLog1, postSignOutLog)
        delay(120L)
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(
            "Stopped listener must not ingest cloud updates after sign-out",
            env.scanLogStore.getVisibleLogsOnce("alice_123").any { it.id == "cloud_after_signout_2" }
        )
    }

    /**
     * E2E-T3-07 (`F8×F9`): Corrupted prefs recovery + updated room name flows into AES-256 PDF facility header.
     */
    @Test
    fun e2e_t3_07() = runWithE2eEnv(
        testName = "e2e_t3_07",
        corruptPrefsBeforeLaunch = true,
        cloudAvailable = false
    ) { env ->
        assertTrue("Corrupted prefs file must exist before recovery", env.prefsFile.exists())

        // Recover cleanly to safe defaults without crashing
        val recovered = env.preferencesRepository.preferencesFlow.first()
        assertEquals(PreferencesRepository.DEFAULT_ROOM_NAME, recovered.defaultRoomName)
        assertEquals(85.0f, recovered.magneticAlertThresholdUt, 0.01f)
        assertEquals(ThemeMode.TACTICAL_DARK, recovered.themeMode)

        // Update with Unicode facility room name and verify blank rejection
        assertTrue(env.preferencesRepository.setDefaultRoomName("Penthouse Suite München 12A"))
        assertFalse(env.preferencesRepository.setDefaultRoomName("   "))
        val updatedRoom = env.preferencesRepository.preferencesFlow.first().defaultRoomName
        assertEquals("Penthouse Suite München 12A", updatedRoom)

        val log = env.scanLogStore.createLog(
            SessionState.LOCAL_GUEST_OWNER_ID,
            ScanLog.create(
                id = "corrupt_rec_log_1",
                userId = SessionState.LOCAL_GUEST_OWNER_ID,
                title = "Bedside Clock Pinhole",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = updatedRoom
            )
        ).getOrThrow()

        val report = env.container.pdfExporter.exportAuditPdf(
            logs = listOf(log),
            roomName = updatedRoom,
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("CorruptRecovery#07!"),
            auditorLabel = "Local Guest Inspector"
        ).getOrThrow()

        E2ePdfOracle.assertAllLegacyAndWrongPasswordsRejected(report.pdfFile)
        val text = E2ePdfOracle.extractPdfText(report.pdfFile, "CorruptRecovery#07!")
        assertTrue("PDF facility header must render recovered Unicode room name", text.contains("Penthouse Suite München 12A"))
        assertTrue("PDF body must include logged finding", text.contains("Bedside Clock Pinhole"))
        E2ePdfOracle.assertNoFabricatedTelemetry(text)
    }

    /**
     * E2E-T3-08 (`F2×F9`): Offline LocalGuest without `google-services.json` exports & shares
     * `FileProvider` `content://` PDF.
     */
    @Test
    fun e2e_t3_08() = runWithE2eEnv(
        testName = "e2e_t3_08",
        cloudAvailable = false,
        initialSession = SessionState.LocalGuest
    ) { env ->
        assertFalse(FirebaseBootstrap.isConfigured(env.app))
        assertNull(FirebaseBootstrap.safeFirestore(env.app))
        assertEquals(SessionState.LocalGuest, env.authRepo.sessionState.value)

        val log = env.scanLogStore.createLog(
            SessionState.LOCAL_GUEST_OWNER_ID,
            ScanLog.create(
                id = "offline_pdf_1",
                userId = SessionState.LOCAL_GUEST_OWNER_ID,
                title = "Offline Smoke Detector Glint",
                detectionType = DetectionType.LENS_GLINT,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Hotel Room 305"
            )
        ).getOrThrow()

        val report = env.container.pdfExporter.exportAuditPdf(
            logs = listOf(log),
            roomName = "Hotel Room 305",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("GuestOffline#08!"),
            auditorLabel = "Local Guest Inspector"
        ).getOrThrow()

        assertTrue(report.pdfFile.exists() && report.pdfFile.length() > 500L)
        assertEquals("content", report.pdfUri.scheme)
        assertEquals("${env.app.packageName}.fileprovider", report.pdfUri.authority)

        val chooserIntent = env.container.pdfExporter.createShareIntent(report)
        assertEquals(Intent.ACTION_CHOOSER, chooserIntent.action)
        assertTrue((chooserIntent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
        assertNotNull("Chooser intent must carry ClipData for URI permission propagation", chooserIntent.clipData)

        @Suppress("DEPRECATION")
        val sendIntent = chooserIntent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT)
        assertNotNull("Chooser must wrap ACTION_SEND intent", sendIntent)
        E2ePdfOracle.assertSafeFileProviderShareIntent(sendIntent!!, expectedPackagePrefix = env.app.packageName)
        E2ePdfOracle.assertJcaPriority1NotHijacked()

        val text = E2ePdfOracle.extractPdfText(report.pdfFile, "GuestOffline#08!")
        assertTrue(text.contains("Offline Smoke Detector Glint"))
        E2ePdfOracle.assertNoFabricatedTelemetry(text)
    }

    /**
     * E2E-T3-09 (`F6×F4`): Custom signature vault item leads to logged finding with accurate
     * category/modality in Room.
     */
    @Test
    fun e2e_t3_09() = runWithE2eEnv(
        testName = "e2e_t3_09",
        cloudAvailable = false,
        initialSession = SessionState.LocalGuest
    ) { env ->
        val owner = SessionState.LOCAL_GUEST_OWNER_ID
        env.deviceSignatureStore.seedBuiltInCatalogIfNeeded()

        val customSig = buildCustomSignature(
            id = "custom_rogue_poe_cam",
            name = "Rogue PoE Tap Cam",
            category = DeviceSignatureCategory.NETWORK_INFRASTRUCTURE,
            ownerUserId = owner,
            threatLevel = ThreatLevel.CRITICAL,
            emitsNearIr = true,
            wirelessHint = "RoguePoE_AP"
        )
        env.deviceSignatureStore.upsertCustom(owner, customSig).getOrThrow()

        val activeCatalog = env.deviceSignatureStore.observeActive(owner).first()
        assertTrue(activeCatalog.any { it.id == "custom_rogue_poe_cam" && it.category == "NETWORK_INFRASTRUCTURE" })

        val vmStore = ViewModelStore()
        try {
            val scannerVm = createScopedViewModel(vmStore) { ScannerViewModel(env.container) }
            env.container.setFocusedScanSignature(customSig)
            waitUntilCondition(message = "ScannerViewModel did not focus on custom signature and arm IR filter") {
                scannerVm.uiState.value.focusedSignature?.id == "custom_rogue_poe_cam" &&
                    scannerVm.uiState.value.filterMode == ScannerFilterMode.IR_THERMAL
            }

            val rawTarget = AiRecognizedDevice(
                objectName = "Rogue PoE Tap Cam",
                concealmentHost = "Ceiling patch panel",
                threatLevel = "CRITICAL",
                confidence = 91,
                explanation = "850nm IR dot inside network tap bezel",
                mitigationStep = "",
                irSignalStatus = "Active 850/940nm IR Locked",
                deviceCategory = "CONSUMER_ELECTRONICS"
            )
            val hydrated = DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(rawTarget, activeCatalog)
            assertEquals("custom_rogue_poe_cam", hydrated.matchedSignatureId)
            assertEquals("NETWORK_INFRASTRUCTURE", hydrated.deviceCategory)

            scannerVm.saveCurrentFinding(hydrated)
            waitUntilCondition(message = "Logged finding from custom signature did not persist to Room") {
                env.scanLogStore.getVisibleLogsOnce(owner).size == 1
            }

            val savedLog = env.scanLogStore.getVisibleLogsOnce(owner).single()
            assertEquals("Rogue PoE Tap Cam", savedLog.title)
            assertEquals(DetectionType.OPTICAL_IR, savedLog.detectionTypeEnum)
            assertEquals(ThreatLevel.CRITICAL, savedLog.threatLevelEnum)
            assertNull(savedLog.resolvedSignalStrengthDbm)
            assertNull(savedLog.resolvedMacOrBssid)
        } finally {
            vmStore.clear()
        }
    }

    /**
     * E2E-T3-10 (`F5×F9`): Cloud-reconciled scan logs (excluding tombstoned deletes) export
     * accurately to AES-256 PDF.
     */
    @Test
    fun e2e_t3_10() = runWithE2eEnv(
        testName = "e2e_t3_10",
        cloudAvailable = true,
        initialSession = SessionState.Authenticated("alice_123", "alice@camerascout.test", "Alice")
    ) { env ->
        waitUntilCondition(message = "Alice scan log cloud listener did not attach") {
            env.scanLogCloudPort.activeSubscriptions.get() >= 1
        }

        val keepLog1 = ScanLog.create(
            id = "cloud_keep_1",
            userId = "alice_123",
            title = "Ceiling Dome IR Emitter",
            detectionType = DetectionType.OPTICAL_IR,
            threatLevel = ThreatLevel.HIGH,
            roomLocation = "Boardroom"
        )
        val deletedLog = ScanLog.create(
            id = "cloud_tombstone_2",
            userId = "alice_123",
            title = "Stale Deleted False Alarm",
            detectionType = DetectionType.MANUAL_INSPECTION,
            threatLevel = ThreatLevel.LOW,
            roomLocation = "Boardroom"
        )
        val keepLog3 = ScanLog.create(
            id = "cloud_keep_3",
            userId = "alice_123",
            title = "Under-Table Magnetic Mount",
            detectionType = DetectionType.MAGNETIC_EMF,
            threatLevel = ThreatLevel.CRITICAL,
            roomLocation = "Boardroom",
            peakMagnitudeUt = 109.2
        )

        // Initial cloud snapshot delivers keepLog1 + deletedLog
        env.scanLogCloudPort.snapshotFlowFor("alice_123").value = listOf(keepLog1, deletedLog)
        waitUntilCondition(message = "Initial 2 cloud logs did not reconcile into Room") {
            env.scanLogStore.getVisibleLogsOnce("alice_123").size == 2
        }

        // Go offline and delete deletedLog -> persists PENDING_DELETE tombstone
        env.scanLogCloudPort.failWrites = true
        env.scanLogStore.deleteLog("alice_123", deletedLog.id).getOrThrow()

        // Stale cloud snapshot arrives still containing deletedLog alongside new keepLog3
        env.scanLogCloudPort.snapshotFlowFor("alice_123").value = listOf(keepLog1, deletedLog, keepLog3)
        waitUntilCondition(message = "keepLog3 did not reconcile from snapshot") {
            env.scanLogStore.getVisibleLogsOnce("alice_123").any { it.id == "cloud_keep_3" }
        }

        val visibleForExport = env.scanLogStore.getVisibleLogsOnce("alice_123")
        assertEquals(setOf("cloud_keep_1", "cloud_keep_3"), visibleForExport.map { it.id }.toSet())

        val report = env.container.pdfExporter.exportAuditPdf(
            logs = visibleForExport,
            roomName = "Boardroom",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted("CloudReconciled#10!"),
            auditorLabel = "alice@camerascout.test"
        ).getOrThrow()

        assertEquals(2, report.logCount)
        val text = E2ePdfOracle.extractPdfText(report.pdfFile, "CloudReconciled#10!")
        assertTrue(text.contains("Ceiling Dome IR Emitter"))
        assertTrue(text.contains("Under-Table Magnetic Mount"))
        assertTrue(text.contains("109.2"))
        assertFalse("Tombstoned deleted log must never appear in exported PDF", text.contains("Stale Deleted False Alarm"))
        E2ePdfOracle.assertNoFabricatedTelemetry(text)
    }

    /**
     * E2E-T3-11 (`F1×F2`): BuildConfig/Manifest offline-safe AppCheck + zero-crash LocalGuest cold start.
     */
    @Test
    fun e2e_t3_11() = runWithE2eEnv(
        testName = "e2e_t3_11",
        grantAllPermissionsOnStart = false,
        completeOnboardingOnStart = true,
        cloudAvailable = false,
        initialSession = SessionState.LocalGuest
    ) { env ->
        assertEquals("com.aistudio.camerascout.vbxkqz", BuildConfig.APPLICATION_ID)
        assertTrue("Expected versionCode >= 15", BuildConfig.VERSION_CODE >= 15)

        @Suppress("DEPRECATION")
        val pkgInfo = env.app.packageManager.getPackageInfo(
            env.app.packageName,
            PackageManager.GET_PERMISSIONS or PackageManager.GET_PROVIDERS
        )
        val perms = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertTrue(perms.contains(Manifest.permission.CAMERA))
        assertTrue(perms.contains(Manifest.permission.RECORD_AUDIO))
        assertTrue(perms.contains(Manifest.permission.ACCESS_FINE_LOCATION))
        assertTrue(perms.contains(Manifest.permission.BLUETOOTH_SCAN))
        assertTrue(perms.contains(Manifest.permission.BLUETOOTH_CONNECT))

        // Verify BLUETOOTH_SCAN does NOT carry neverForLocation so BLE tracker discovery works on API 31+
        val btScanIdx = perms.indexOf(Manifest.permission.BLUETOOTH_SCAN)
        val btScanFlags = pkgInfo.requestedPermissionsFlags?.getOrNull(btScanIdx) ?: 0
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            assertEquals(
                "BLUETOOTH_SCAN must not declare neverForLocation",
                0,
                btScanFlags and PackageInfo.REQUESTED_PERMISSION_NEVER_FOR_LOCATION
            )
        }

        // Verify FileProvider authority is declared non-exported with grantUriPermissions=true
        val fileProvider = pkgInfo.providers?.firstOrNull { it.authority == "${env.app.packageName}.fileprovider" }
        assertNotNull("Manifest must declare app FileProvider", fileProvider)
        assertFalse("FileProvider must not be exported", fileProvider!!.exported)
        assertTrue("FileProvider must allow grantUriPermissions", fileProvider.grantUriPermissions)

        // Offline AppCheck & FirebaseBootstrap are crash-free no-ops
        assertFalse(FirebaseBootstrap.isConfigured(env.app))
        assertFalse(AppCheckInitializer.initialize(env.app, intent = null))
        assertFalse(AppCheckInitializer.isInstalled)

        // Zero-crash LocalGuest cold start
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(Lifecycle.State.RESUMED, scenario.state)
            assertEquals(SessionState.LocalGuest, env.authRepo.sessionState.value)
        }
    }

    /**
     * E2E-T3-12 (`F3×F4`): Auth session switch isolates Alice, Bob, and LocalGuest scan logs in Room.
     */
    @Test
    fun e2e_t3_12() = runWithE2eEnv(
        testName = "e2e_t3_12",
        cloudAvailable = true,
        initialSession = SessionState.LocalGuest
    ) { env ->
        // 1. LocalGuest records baseline log
        env.scanLogStore.createLog(
            SessionState.LOCAL_GUEST_OWNER_ID,
            ScanLog.create(id = "guest_log_1", title = "Guest Baseline Finding", detectionType = DetectionType.OPTICAL_IR)
        ).getOrThrow()

        // 2. Alice signs in offline and records private finding
        env.scanLogCloudPort.failWrites = true
        env.authRepo.setSession(SessionState.Authenticated("alice_123", "alice@camerascout.test", "Alice"))
        waitUntilCondition { env.scanLogCloudPort.activeSubscriptions.get() >= 1 }
        env.scanLogStore.createLog(
            "alice_123",
            ScanLog.create(
                id = "alice_private_1",
                title = "Alice Confidential Finding",
                detectionType = DetectionType.MAGNETIC_EMF,
                peakMagnitudeUt = 102.0
            )
        ).getOrThrow()

        // 3. Sign out -> LocalGuest sees ONLY guest_log_1
        env.authRepo.signOut(env.app).getOrThrow()
        waitUntilCondition { env.scanLogCloudPort.activeSubscriptions.get() == 0 }
        assertEquals(
            listOf("guest_log_1"),
            env.scanLogStore.observeLogs(SessionState.LOCAL_GUEST_OWNER_ID).first().map { it.id }
        )

        // 4. Bob signs in -> creates bob_private_1 while offline, then reconnects & flushes -> ZERO cross-account leakage
        env.scanLogCloudPort.failWrites = true
        env.authRepo.setSession(SessionState.Authenticated("bob_456", "bob@camerascout.test", "Bob"))
        waitUntilCondition { env.scanLogCloudPort.activeSubscriptions.get() >= 1 }
        env.scanLogStore.createLog(
            "bob_456",
            ScanLog.create(
                id = "bob_private_1",
                title = "Bob Audit Finding",
                detectionType = DetectionType.RF_WIRELESS,
                signalStrengthDbm = -45,
                macOrBssid = "C0:56:E3:11:22:33"
            )
        ).getOrThrow()

        env.scanLogCloudPort.failWrites = false
        val flushedCount = env.scanLogStore.syncPending("bob_456").getOrThrow()
        assertEquals("Only Bob's single pending log should flush", 1, flushedCount)

        assertEquals(listOf("bob_private_1"), env.scanLogStore.observeLogs("bob_456").first().map { it.id })
        assertEquals(listOf("alice_private_1"), env.scanLogStore.observeLogs("alice_123").first().map { it.id })
        assertEquals(
            listOf("guest_log_1"),
            env.scanLogStore.observeLogs(SessionState.LOCAL_GUEST_OWNER_ID).first().map { it.id }
        )
        assertEquals(
            listOf("bob_private_1"),
            env.scanLogCloudPort.upsertedByUser["bob_456"]?.map { it.id }
        )
        assertNull(
            "Alice's offline logs must never upload during Bob's sync",
            env.scanLogCloudPort.upsertedByUser["alice_123"]
        )
    }

    /**
     * E2E-T3-13 (`F3×F8`): Preferences (thresholds/theme/room) persist safely across sign-in
     * and sign-out transitions.
     */
    @Test
    fun e2e_t3_13() = runWithE2eEnv(
        testName = "e2e_t3_13",
        cloudAvailable = true,
        initialSession = SessionState.LocalGuest
    ) { env ->
        // Configure preferences in LocalGuest
        env.preferencesRepository.setThemeMode(ThemeMode.DAYLIGHT_AUDIT)
        env.preferencesRepository.setMagneticThreshold(132f)
        env.preferencesRepository.setDefaultRoomName("Boardroom North")
        env.preferencesRepository.setAudioGeigerEnabled(false)
        env.preferencesRepository.setCovertBrightness(0.05f)

        waitUntilCondition(message = "AppContainer did not sync Daylight Audit preference") {
            env.container.covertRuntimeState.value.themeMode == ThemeMode.DAYLIGHT_AUDIT
        }

        // Sign in as Alice
        env.authRepo.setSession(SessionState.Authenticated("alice_123", "alice@camerascout.test", "Alice"))
        waitUntilCondition { env.scanLogCloudPort.activeSubscriptions.get() >= 1 }
        val prefsAlice = env.preferencesRepository.preferencesFlow.first()
        assertEquals(ThemeMode.DAYLIGHT_AUDIT, prefsAlice.themeMode)
        assertEquals(132f, prefsAlice.magneticAlertThresholdUt, 0.01f)
        assertEquals("Boardroom North", prefsAlice.defaultRoomName)
        assertFalse(prefsAlice.audioGeigerEnabled)
        assertEquals(0.05f, prefsAlice.covertBrightness, 0.005f)

        // Sign out back to LocalGuest
        env.container.onSessionSignedOutCleanup()
        env.authRepo.signOut(env.app).getOrThrow()
        waitUntilCondition { env.scanLogCloudPort.activeSubscriptions.get() == 0 }
        val prefsAfterSignOut = env.preferencesRepository.preferencesFlow.first()
        assertEquals(ThemeMode.DAYLIGHT_AUDIT, prefsAfterSignOut.themeMode)
        assertEquals(132f, prefsAfterSignOut.magneticAlertThresholdUt, 0.01f)
        assertEquals("Boardroom North", prefsAfterSignOut.defaultRoomName)
        assertFalse(prefsAfterSignOut.audioGeigerEnabled)
        assertEquals(0.05f, prefsAfterSignOut.covertBrightness, 0.005f)

        // Sign in as Bob -> user preferences still intact
        env.authRepo.setSession(SessionState.Authenticated("bob_456", "bob@camerascout.test", "Bob"))
        waitUntilCondition { env.scanLogCloudPort.activeSubscriptions.get() >= 1 }
        val prefsBob = env.preferencesRepository.preferencesFlow.first()
        assertEquals("Boardroom North", prefsBob.defaultRoomName)
        assertEquals(132f, prefsBob.magneticAlertThresholdUt, 0.01f)
        assertEquals(ThemeMode.DAYLIGHT_AUDIT, prefsBob.themeMode)
    }

    /**
     * E2E-T3-14 (`F5×F7`): Network reconnect monitor flushes BOTH pending scan logs AND pending
     * custom signatures cleanly (while deduplicating noisy capability bursts).
     */
    @Test
    fun e2e_t3_14() {
        // Part 1: Verify real NetworkReconnectMonitor suppresses 10x noisy capability ticks to 1 emission
        runTest {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
            val shadowCm = shadowOf(cm)
            val monitor = NetworkReconnectMonitor(context)
            val emissions = mutableListOf<Unit>()
            val job = launch(UnconfinedTestDispatcher(testScheduler)) {
                monitor.observeNetworkReconnects().take(2).collect { emissions.add(it) }
            }
            val cb = shadowCm.networkCallbacks.single()
            val net: Network = cm.activeNetwork ?: ShadowNetwork.newInstance(7)
            val validated = ShadowNetworkCapabilities.newInstance().also { caps ->
                shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                shadowOf(caps).addCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
            }
            repeat(10) { cb.onCapabilitiesChanged(net, validated) }
            assertEquals("10x validated capability ticks must coalesce into 1 reconnect emission", 1, emissions.size)
            cb.onLost(net)
            cb.onCapabilitiesChanged(net, validated)
            assertEquals("Loss + re-validation must emit 2nd reconnect", 2, emissions.size)
            job.cancel()
        }

        // Part 2: Verify AppContainer reconnect signal flushes BOTH pending scan logs AND custom signatures
        runWithE2eEnv(
            testName = "e2e_t3_14_flush",
            cloudAvailable = true,
            initialSession = SessionState.Authenticated("alice_123", "alice@camerascout.test", "Alice")
        ) { env ->
            waitUntilCondition(message = "Cloud observers did not subscribe for Alice") {
                env.scanLogCloudPort.activeSubscriptions.get() >= 1 &&
                    env.signatureCloudPort.activeSubscriptions.get() >= 1 &&
                    env.deviceSignatureStore.syncState.value is SignatureCloudSyncState.Synced
            }

            // Simulate offline drop across BOTH cloud ports
            env.scanLogCloudPort.failWrites = true
            env.signatureCloudPort.failWrites = true

            env.scanLogStore.createLog(
                "alice_123",
                ScanLog.create(
                    id = "alice_offline_log_14",
                    userId = "alice_123",
                    title = "Queued Offline RF Alert",
                    detectionType = DetectionType.RF_WIRELESS,
                    threatLevel = ThreatLevel.HIGH,
                    signalStrengthDbm = -44,
                    macOrBssid = "C0:56:E3:44:55:66"
                )
            ).getOrThrow()

            val offlineSig = buildCustomSignature(
                id = "custom_alice_offline_sig_14",
                name = "Queued Offline Pinhole Profile",
                category = DeviceSignatureCategory.HIDDEN_CAMERA,
                ownerUserId = "alice_123"
            )
            env.deviceSignatureStore.upsertCustom("alice_123", offlineSig).getOrThrow()

            assertEquals(1, env.database.scanLogDao().getPendingUpserts("alice_123").size)
            assertEquals(1, env.database.deviceSignatureDao().getPendingUpsertsForOwner("alice_123").size)
            assertTrue(env.scanLogCloudPort.upsertedByUser["alice_123"].isNullOrEmpty())
            assertTrue(env.signatureCloudPort.uploadedByUser["alice_123"].isNullOrEmpty())

            // Connectivity returns -> single reconnect signal flushes BOTH outboxes cleanly
            env.scanLogCloudPort.failWrites = false
            env.signatureCloudPort.failWrites = false
            env.networkReconnectSource.emitReconnect()

            waitUntilCondition(
                timeoutMs = 5_000L,
                message = "Reconnect did not flush both pending scan log and custom signature outboxes"
            ) {
                env.scanLogCloudPort.upsertedByUser["alice_123"].orEmpty().any { it.id == "alice_offline_log_14" } &&
                    env.signatureCloudPort.uploadedByUser["alice_123"].orEmpty().any { it.id == "custom_alice_offline_sig_14" } &&
                    env.database.scanLogDao().getPendingUpserts("alice_123").isEmpty() &&
                    env.database.deviceSignatureDao().getPendingUpsertsForOwner("alice_123").isEmpty()
            }
        }
    }
}
