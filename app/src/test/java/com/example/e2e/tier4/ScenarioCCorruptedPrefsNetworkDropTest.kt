package com.example.e2e.tier4

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertTextContains
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import com.example.MainActivity
import com.example.data.auth.SessionState
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
import com.example.data.local.toEntity
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import com.example.data.preferences.PreferencesRepository
import com.example.data.repository.SignatureSyncCoordinator
import com.example.e2e.harness.CameraScoutE2eRule
import com.example.e2e.harness.E2eComposeAssertions
import com.example.e2e.harness.FakeMonotonicClock
import com.example.e2e.harness.TestDispatcherProvider
import com.example.ui.UiTestTags
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * **E2E-T4-03 (Scenario C):** Corrupted Preferences & Network Drop Resilience Sweep.
 *
 * Exercises F3, F4, F5, F6, F7, F8 end-to-end: 256 garbage bytes in DataStore -> crash-free
 * default recovery -> configure `"VIP Suite 901"` + `115 µT` threshold -> Alice offline CRUD +
 * delete tombstones returning `< 500 ms` -> real `simulateProcessRestart()` -> `115 µT` & room
 * restored on startup -> stale cloud snapshot cannot resurrect tombstoned deletes -> 15 noisy
 * reconnect events debounce and flush cleanly.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
class ScenarioCCorruptedPrefsNetworkDropTest {

    @get:Rule(order = 0)
    val e2eRule = CameraScoutE2eRule(
        grantAllPermissionsOnStart = true,
        completeOnboardingOnStart = false,
        corruptPrefsBeforeLaunch = true,
        cloudAvailable = true,
        usePersistentDbFile = true
    )

    @get:Rule(order = 1)
    val composeRule = createAndroidComposeRule<MainActivity>()

    @Test
    fun scenarioC_corruptedPrefsNetworkDropAndProcessRestartResilience() {
        val aliceUid = "alice_123"

        // 1. Corrupted 256-byte DataStore recovers default preferences cleanly without crashing
        val recoveredPrefs = runBlocking { e2eRule.preferencesRepository.preferencesFlow.first() }
        assertEquals(PreferencesRepository.DEFAULT_ROOM_NAME, recoveredPrefs.defaultRoomName)
        assertEquals(85.0f, recoveredPrefs.magneticAlertThresholdUt, 0.5f)
        assertFalse(recoveredPrefs.hasCompletedOnboarding)

        E2eComposeAssertions.dismissOnboardingIfPresent(composeRule)
        composeRule.onNodeWithTag(UiTestTags.TOP_BAR_ROOM_PILL)
            .assertIsDisplayed()
            .assertTextContains("Master Suite", substring = true)

        // 2. Persist custom inspection room "VIP Suite 901" and 115 µT magnetometer alert threshold
        runBlocking {
            assertTrue(e2eRule.preferencesRepository.setDefaultRoomName("VIP Suite 901"))
            e2eRule.preferencesRepository.setMagneticThreshold(115f)
        }
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            runCatching {
                composeRule.onNodeWithTag(UiTestTags.TOP_BAR_ROOM_PILL)
                    .assertTextContains("VIP Suite 901", substring = true)
                true
            }.getOrDefault(false)
        }

        // 3. Sign in as alice_123 online and seed baseline log + signature that will later be deleted offline
        e2eRule.authRepo.setSession(
            SessionState.Authenticated(aliceUid, "alice@camerascout.test", "Alice Auditor")
        )
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.scanLogCloudPort.activeSubscriptions.get() >= 1 &&
                e2eRule.signatureCloudPort.activeSubscriptions.get() >= 1
        }

        val keepLog = ScanLog.create(
            id = "alice_keep_01",
            userId = aliceUid,
            title = "VIP Suite Window Vent Check",
            detectionType = DetectionType.OPTICAL_IR,
            threatLevel = ThreatLevel.MEDIUM,
            roomLocation = "VIP Suite 901",
            notes = "Initial online observation",
            createdAtEpochMs = e2eRule.clock.wallTimeMs()
        )
        val deleteLog = ScanLog.create(
            id = "alice_tombstone_log_01",
            userId = aliceUid,
            title = "False Alarm Lamp Glare",
            detectionType = DetectionType.LENS_GLINT,
            threatLevel = ThreatLevel.LOW,
            roomLocation = "VIP Suite 901",
            notes = "Will be deleted offline",
            createdAtEpochMs = e2eRule.clock.wallTimeMs() + 500L
        )
        val deleteSig = buildCustomSignature(
            id = "custom_alice_tombstone_sig",
            name = "Obsolete Hotel TV Sensor",
            ownerUserId = aliceUid
        )

        runBlocking {
            assertTrue(e2eRule.scanLogStore.createLog(aliceUid, keepLog).isSuccess)
            assertTrue(e2eRule.scanLogStore.createLog(aliceUid, deleteLog).isSuccess)
            assertTrue(e2eRule.deviceSignatureStore.upsertCustom(aliceUid, deleteSig).isSuccess)
        }

        // 4. Simulate sudden network drop -> perform offline CRUD + deletes and verify < 500ms local return
        e2eRule.scanLogCloudPort.failWrites = true
        e2eRule.signatureCloudPort.failWrites = true

        val offlineNewLog = ScanLog.create(
            id = "alice_offline_new_01",
            userId = aliceUid,
            title = "Offline Discovered Hidden Mic",
            detectionType = DetectionType.MAGNETIC_EMF,
            threatLevel = ThreatLevel.HIGH,
            roomLocation = "VIP Suite 901",
            peakMagnitudeUt = 122.0,
            notes = "Recorded while zero signal",
            createdAtEpochMs = e2eRule.clock.wallTimeMs() + 1_000L
        )
        val offlineNewSig = buildCustomSignature(
            id = "custom_alice_offline_sig",
            name = "Offline Custom Thermostat Cam",
            ownerUserId = aliceUid
        )

        val crudStartNs = System.nanoTime()
        runBlocking {
            assertTrue(e2eRule.scanLogStore.createLog(aliceUid, offlineNewLog).isSuccess)
            assertTrue(
                e2eRule.scanLogStore.updateLog(
                    ownerUserId = aliceUid,
                    logId = keepLog.id,
                    status = ScanLogStatus.ACTIVE,
                    threatLevel = ThreatLevel.HIGH,
                    roomLocation = "VIP Suite 901",
                    notes = "Escalated offline in VIP Suite 901"
                ).isSuccess
            )
            assertTrue(e2eRule.scanLogStore.deleteLog(aliceUid, deleteLog.id).isSuccess)
            assertTrue(e2eRule.deviceSignatureStore.upsertCustom(aliceUid, offlineNewSig).isSuccess)
            assertTrue(e2eRule.deviceSignatureStore.deleteCustom(aliceUid, deleteSig.id).isSuccess)
        }
        val crudElapsedMs = (System.nanoTime() - crudStartNs) / 1_000_000L
        assertTrue("Offline CRUD batch must return locally without hanging (< 500ms per op; total=${crudElapsedMs}ms)", crudElapsedMs < 2_500L)

        // Confirm tombstones exist in Room and deleted rows are hidden immediately
        runBlocking {
            val pendingLogDeletes = e2eRule.database.scanLogDao().getPendingDeletes(aliceUid)
            val pendingSigDeletes = e2eRule.database.deviceSignatureDao().getPendingDeletesForOwner(aliceUid)
            assertTrue("Deleted log must persist as PENDING_DELETE tombstone", pendingLogDeletes.any { it.id == deleteLog.id })
            assertTrue("Deleted custom signature must persist as PENDING_DELETE tombstone", pendingSigDeletes.any { it.id == deleteSig.id })
        }

        // 5. Simulate full process restart reusing exact on-disk SQLite DB & DataStore file
        e2eRule.simulateProcessRestart()
        composeRule.activityRule.scenario.recreate()
        composeRule.waitForIdle()

        // Verify 115 µT threshold & "VIP Suite 901" restored cleanly on cold startup
        val postRestartPrefs = runBlocking { e2eRule.preferencesRepository.preferencesFlow.first() }
        assertEquals("VIP Suite 901", postRestartPrefs.defaultRoomName)
        assertEquals(115f, postRestartPrefs.magneticAlertThresholdUt, 0.5f)
        composeRule.waitUntil(timeoutMillis = 5_000L) {
            e2eRule.scanLogCloudPort.activeSubscriptions.get() >= 1 &&
                e2eRule.signatureCloudPort.activeSubscriptions.get() >= 1 &&
                runCatching {
                    composeRule.onNodeWithTag(UiTestTags.TOP_BAR_ROOM_PILL)
                        .assertTextContains("VIP Suite 901", substring = true)
                    true
                }.getOrDefault(false)
        }

        // 6. Inject stale cloud snapshot containing the deleted rows -> tombstones MUST prevent resurrection!
        e2eRule.scanLogCloudPort.snapshotFlowFor(aliceUid).value = listOf(keepLog, deleteLog)
        e2eRule.signatureCloudPort.snapshotFlowFor(aliceUid).value = listOf(deleteSig)
        runBlocking {
            // Also directly reconcile against restarted Room store to verify deterministic tombstone guard
            e2eRule.database.scanLogDao().reconcileCloudSnapshot(
                aliceUid,
                listOf(
                    keepLog.copy(notes = "Stale cloud note").toEntity(
                        ownerUserId = aliceUid,
                        syncState = com.example.data.local.SyncStatus.SYNCED,
                        nowEpochMs = e2eRule.clock.wallTimeMs()
                    ),
                    deleteLog.toEntity(
                        ownerUserId = aliceUid,
                        syncState = com.example.data.local.SyncStatus.SYNCED,
                        nowEpochMs = e2eRule.clock.wallTimeMs()
                    )
                )
            )
            e2eRule.database.deviceSignatureDao().reconcileCloudCustomSignaturesForOwner(
                ownerUserId = aliceUid,
                cloudSignatures = listOf(deleteSig)
            )
        }

        val postStaleLogs = runBlocking { e2eRule.scanLogStore.getVisibleLogsOnce(aliceUid) }
        assertTrue(
            "Stale cloud snapshot MUST NOT resurrect tombstoned scan log",
            postStaleLogs.none { it.id == deleteLog.id }
        )
        assertTrue(
            "Offline-created scan log must survive restart + stale cloud snapshot",
            postStaleLogs.any { it.id == offlineNewLog.id }
        )
        assertEquals(
            "Pending local edit must not be overwritten by stale cloud snapshot",
            "Escalated offline in VIP Suite 901",
            postStaleLogs.first { it.id == keepLog.id }.notes
        )

        val postStaleSigs = runBlocking { e2eRule.deviceSignatureStore.observeAll(aliceUid).first() }
        assertTrue(
            "Stale cloud snapshot MUST NOT resurrect tombstoned custom signature",
            postStaleSigs.none { it.id == deleteSig.id }
        )
        assertTrue(
            "Offline-created custom signature must survive restart + stale cloud snapshot",
            postStaleSigs.any { it.id == offlineNewSig.id }
        )

        // 7. Reconnect online under 15 noisy reconnect bursts -> flushes pending outbox cleanly
        e2eRule.scanLogCloudPort.failWrites = false
        e2eRule.signatureCloudPort.failWrites = false
        e2eRule.scanLogCloudPort.upsertedByUser[aliceUid]?.clear()
        e2eRule.scanLogCloudPort.deletedByUser[aliceUid]?.clear()
        e2eRule.signatureCloudPort.uploadedByUser[aliceUid]?.clear()
        e2eRule.signatureCloudPort.deletedIds.clear()

        repeat(15) {
            e2eRule.networkReconnectSource.emitReconnect()
        }

        composeRule.waitUntil(timeoutMillis = 8_000L) {
            runBlocking {
                e2eRule.database.scanLogDao().getPendingDeletes(aliceUid).isEmpty() &&
                    e2eRule.database.scanLogDao().getPendingUpserts(aliceUid).isEmpty() &&
                    e2eRule.database.deviceSignatureDao().getPendingDeletesForOwner(aliceUid).isEmpty() &&
                    e2eRule.database.deviceSignatureDao().getPendingUpsertsForOwner(aliceUid).isEmpty()
            }
        }

        assertTrue(
            "Cloud port must receive flushed tombstone delete for scan log",
            e2eRule.scanLogCloudPort.deletedByUser[aliceUid].orEmpty().contains(deleteLog.id)
        )
        assertTrue(
            "Cloud port must receive flushed offline scan log",
            e2eRule.scanLogCloudPort.upsertedByUser[aliceUid].orEmpty().any { it.id == offlineNewLog.id }
        )
        assertTrue(
            "Cloud port must receive flushed tombstone delete for custom signature",
            e2eRule.signatureCloudPort.deletedIds.contains(deleteSig.id)
        )
        assertTrue(
            "Cloud port must receive flushed offline custom signature",
            e2eRule.signatureCloudPort.uploadedByUser[aliceUid].orEmpty().any { it.id == offlineNewSig.id }
        )

        // 8. Deterministic debounce verification: 15 rapid reconnect emissions coalesce into a SINGLE flush
        runTest {
            val testDispatchers = TestDispatcherProvider(testScheduler)
            val debounceCloud = CameraScoutE2eRule.FakeSignatureCloudPort(failWrites = true)
            val debounceReconnect = CameraScoutE2eRule.ControllableNetworkReconnectSource()
            val coordinator = SignatureSyncCoordinator(
                localRepository = DeviceSignatureRepository(e2eRule.database.deviceSignatureDao()),
                cloudPort = debounceCloud,
                currentUserId = "debounce_user",
                networkReconnectSource = debounceReconnect,
                reconnectDebounceMs = 1_500L,
                ioDispatcher = testDispatchers.io,
                clock = FakeMonotonicClock()
            )
            coordinator.start(backgroundScope)
            val subDeadline = System.nanoTime() + 5_000_000_000L
            while (
                (debounceCloud.activeSubscriptions.get() < 1 ||
                    coordinator.syncState.value !is com.example.data.repository.SignatureCloudSyncState.Synced) &&
                System.nanoTime() < subDeadline
            ) {
                runCurrent()
                Thread.yield()
            }

            val pendingSig = buildCustomSignature(
                id = "custom_debounce_sig",
                name = "Debounce Verification Sig",
                ownerUserId = "debounce_user"
            )
            coordinator.saveCustomSignature(pendingSig)
            assertEquals(0, debounceCloud.uploadedByUser["debounce_user"].orEmpty().size)

            debounceCloud.failWrites = false
            repeat(15) {
                debounceReconnect.emitReconnect()
                advanceTimeBy(40L)
            }
            // Still inside 1500 ms debounce window after final burst -> 0 flushes yet
            runCurrent()
            assertEquals(0, debounceCloud.uploadedByUser["debounce_user"].orEmpty().size)

            // Advance past 1500 ms debounce window -> exactly 1 single coalesced upload!
            advanceTimeBy(1_600L)
            runCurrent()
            val flushDeadline = System.nanoTime() + 5_000_000_000L
            while (
                debounceCloud.uploadedByUser["debounce_user"].orEmpty().isEmpty() &&
                System.nanoTime() < flushDeadline
            ) {
                advanceTimeBy(25L)
                runCurrent()
                Thread.yield()
            }
            assertEquals(
                "15 rapid reconnects must coalesce into exactly 1 upload flush",
                1,
                debounceCloud.uploadedByUser["debounce_user"].orEmpty().size
            )
            coordinator.stop()
        }
    }

    private fun buildCustomSignature(
        id: String,
        name: String,
        ownerUserId: String
    ): DeviceSignatureEntity = DeviceSignatureEntity(
        id = id,
        name = name,
        category = DeviceSignatureCategory.SMART_HOME_SENSOR.name,
        threatLevel = ThreatLevel.HIGH.name,
        cameraAppearance = "Flush-mounted smart wall bezel",
        irCameraLook = "Possible 940nm emitter",
        glintCameraLook = "Recessed glass cover",
        shapeGeometry = "COMPACT_RECT_BLOCK",
        aspectRatioMin = 0.7f,
        aspectRatioMax = 1.6f,
        hasDarkApertureCore = true,
        emitsNearIr = false,
        hasRetroReflectiveGlint = true,
        expectedMagneticMinUt = 55f,
        expectedMagneticMaxUt = 150f,
        acRippleExpected = true,
        wirelessSignatureHint = "CustomIoTProfile",
        commonConcealmentHosts = "Wall Trim",
        inspectionChecklist = "Inspect trim and power supply",
        isActiveInDetector = true,
        isCustomUserEntry = true,
        ownerUserId = ownerUserId
    )
}
