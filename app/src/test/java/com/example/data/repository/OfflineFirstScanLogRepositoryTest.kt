package com.example.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.core.clock.FakeMonotonicClock
import com.example.data.auth.SessionState
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class OfflineFirstScanLogRepositoryTest {

    private lateinit var db: CameraScoutSignatureDatabase

    private class FakeScanLogCloudPort(
        var failWrites: Boolean = false,
        var hangForever: Boolean = false
    ) : ScanLogCloudSyncPort {
        val upsertedByUser = mutableMapOf<String, MutableList<ScanLog>>()
        val deletedByUser = mutableMapOf<String, MutableList<String>>()
        val cloudFlows = mutableMapOf<String, MutableStateFlow<List<ScanLog>>>()

        override fun observeScanLogs(userId: String): Flow<List<ScanLog>> =
            cloudFlows.getOrPut(userId) { MutableStateFlow(emptyList()) }

        override suspend fun upsertScanLog(userId: String, log: ScanLog): Result<Unit> {
            if (hangForever) delay(60_000L)
            if (failWrites) return Result.failure(IllegalStateException("Offline"))
            upsertedByUser.getOrPut(userId) { mutableListOf() }.add(log)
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
            if (failWrites) return Result.failure(IllegalStateException("Offline"))
            return Result.success(Unit)
        }

        override suspend fun deleteScanLog(userId: String, logId: String): Result<Unit> {
            if (failWrites) return Result.failure(IllegalStateException("Offline"))
            deletedByUser.getOrPut(userId) { mutableListOf() }.add(logId)
            return Result.success(Unit)
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = CameraScoutSignatureDatabase.buildInMemory(context)
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun localGuestCrudWorks100PercentOfflineWithNullableTelemetryAndPrivacyPosture() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val clock = FakeMonotonicClock()
        val repo = OfflineFirstScanLogRepository(
            scanLogDao = db.scanLogDao(),
            cloudPort = null,
            clock = clock,
            ioDispatcher = dispatcher
        )

        val created = repo.createLog(
            ownerUserId = SessionState.LOCAL_GUEST_OWNER_ID,
            log = ScanLog.create(
                id = "opt_1",
                title = "850nm Smoke Detector IR",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Bedroom 2",
                peakMagnitudeUt = null,
                signalStrengthDbm = null,
                macOrBssid = null
            )
        ).getOrThrow()

        assertNull("Optical log must never fabricate RF dBm", created.resolvedSignalStrengthDbm)
        assertNull("Optical log must never fabricate magnetic µT", created.resolvedPeakMagnitudeUt)
        assertNull("Optical log must never fabricate MAC", created.resolvedMacOrBssid)

        val logsAfterCreate = repo.observeLogs(SessionState.LOCAL_GUEST_OWNER_ID).first()
        assertEquals(1, logsAfterCreate.size)
        assertEquals(82, PrivacyPostureCalculator.calculateScore(logsAfterCreate))

        // Escalate to CRITICAL, then mark RESOLVED -> Privacy Posture returns to 100
        assertTrue(
            repo.updateLog(
                ownerUserId = SessionState.LOCAL_GUEST_OWNER_ID,
                logId = "opt_1",
                status = ScanLogStatus.ACTIVE,
                threatLevel = ThreatLevel.CRITICAL,
                notes = "Confirmed lens behind louver"
            ).isSuccess
        )
        assertEquals(72, PrivacyPostureCalculator.calculateScore(repo.observeLogs(SessionState.LOCAL_GUEST_OWNER_ID).first()))

        assertTrue(
            repo.updateLog(
                ownerUserId = SessionState.LOCAL_GUEST_OWNER_ID,
                logId = "opt_1",
                status = ScanLogStatus.RESOLVED,
                threatLevel = ThreatLevel.CRITICAL,
                notes = "Covered and reported"
            ).isSuccess
        )
        assertEquals(100, PrivacyPostureCalculator.calculateScore(repo.observeLogs(SessionState.LOCAL_GUEST_OWNER_ID).first()))

        assertTrue(repo.deleteLog(SessionState.LOCAL_GUEST_OWNER_ID, "opt_1").isSuccess)
        assertTrue(repo.observeLogs(SessionState.LOCAL_GUEST_OWNER_ID).first().isEmpty())
    }

    @Test
    fun offlineDeletesPersistTombstonesAcrossRestartAndPreventResurrectionFromStaleCloudSnapshot() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val clock = FakeMonotonicClock()
        val cloud = FakeScanLogCloudPort(failWrites = false)

        // Session 1: Alice creates a log while online, then goes offline and deletes it
        val session1Repo = OfflineFirstScanLogRepository(
            scanLogDao = db.scanLogDao(),
            cloudPort = cloud,
            clock = clock,
            ioDispatcher = dispatcher,
            cloudWriteTimeoutMs = 200L
        )
        val aliceLog = ScanLog.create(
            id = "alice_secret_1",
            title = "Hidden Clock Lens",
            detectionType = DetectionType.LENS_GLINT,
            threatLevel = ThreatLevel.CRITICAL,
            roomLocation = "VIP Suite 901"
        )
        session1Repo.createLog("alice_123", aliceLog).getOrThrow()

        // Go offline: delete alice_secret_1 and create alice_offline_2
        cloud.failWrites = true
        session1Repo.deleteLog("alice_123", "alice_secret_1").getOrThrow()
        val offlineCreate = ScanLog.create(
            id = "alice_offline_2",
            title = "Magnetic Tracker Under Desk",
            detectionType = DetectionType.MAGNETIC_EMF,
            threatLevel = ThreatLevel.HIGH,
            peakMagnitudeUt = 115.0
        )
        session1Repo.createLog("alice_123", offlineCreate).getOrThrow()
        assertEquals(listOf("alice_offline_2"), session1Repo.getVisibleLogsOnce("alice_123").map { it.id })

        // Simulate FULL PROCESS RESTART: brand new repository instance over same Room DB
        val restartedRepo = OfflineFirstScanLogRepository(
            scanLogDao = db.scanLogDao(),
            cloudPort = cloud,
            clock = clock,
            ioDispatcher = dispatcher,
            cloudWriteTimeoutMs = 200L
        )
        // Stale cloud snapshot still contains deleted alice_secret_1 -> tombstone MUST block resurrection!
        restartedRepo.handleCloudSnapshot("alice_123", listOf(aliceLog))
        val visibleAfterStale = restartedRepo.getVisibleLogsOnce("alice_123")
        assertEquals(listOf("alice_offline_2"), visibleAfterStale.map { it.id })

        // Reconnect and flush outbox: both delete and upload flush cleanly
        cloud.failWrites = false
        val flushed = restartedRepo.syncPending("alice_123").getOrThrow()
        assertEquals(2, flushed)
        assertEquals(listOf("alice_secret_1"), cloud.deletedByUser["alice_123"])
        assertTrue(cloud.upsertedByUser["alice_123"]!!.any { it.id == "alice_offline_2" })
    }

    @Test
    fun strictlyIsolatesAliceBobAndLocalGuestLogsLocallyAndDuringSync() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val cloud = FakeScanLogCloudPort(failWrites = true)
        val repo = OfflineFirstScanLogRepository(
            scanLogDao = db.scanLogDao(),
            cloudPort = cloud,
            ioDispatcher = dispatcher
        )

        repo.createLog(SessionState.LOCAL_GUEST_OWNER_ID, ScanLog.create(id = "g1", title = "Guest", detectionType = DetectionType.OPTICAL_IR))
        repo.createLog("alice_123", ScanLog.create(id = "a1", title = "Alice Private", detectionType = DetectionType.MAGNETIC_EMF, peakMagnitudeUt = 95.0))
        repo.createLog("bob_456", ScanLog.create(id = "b1", title = "Bob Private", detectionType = DetectionType.RF_WIRELESS, signalStrengthDbm = -44))

        assertEquals(listOf("g1"), repo.getVisibleLogsOnce(SessionState.LOCAL_GUEST_OWNER_ID).map { it.id })
        assertEquals(listOf("a1"), repo.getVisibleLogsOnce("alice_123").map { it.id })
        assertEquals(listOf("b1"), repo.getVisibleLogsOnce("bob_456").map { it.id })

        // Bob comes online and syncs -> ZERO Alice or Guest rows uploaded to Bob's cloud collection!
        cloud.failWrites = false
        repo.syncPending("bob_456").getOrThrow()
        assertEquals(listOf("b1"), cloud.upsertedByUser["bob_456"]?.map { it.id })
        assertNull(cloud.upsertedByUser["alice_123"])
    }
}
