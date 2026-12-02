package com.example.data.repository

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
import com.example.data.network.NetworkReconnectSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SignatureSyncCoordinatorTest {

    private lateinit var db: CameraScoutSignatureDatabase
    private lateinit var repo: DeviceSignatureRepository

    private class FakeCloudPort(
        var failUpserts: Boolean = false,
        var failDeletes: Boolean = false
    ) : CustomSignatureCloudSyncPort {
        val uploaded = mutableListOf<DeviceSignatureEntity>()
        val deletedIds = mutableListOf<String>()
        val cloudFlow = MutableStateFlow<List<DeviceSignatureEntity>>(emptyList())
        var observeSubscriptions: Int = 0

        override fun observeCustomSignatures(userId: String): Flow<List<DeviceSignatureEntity>> {
            observeSubscriptions++
            return cloudFlow
        }

        override suspend fun upsertCustomSignature(signature: DeviceSignatureEntity): Result<Unit> {
            if (failUpserts) return Result.failure(IllegalStateException("Network offline"))
            uploaded.add(signature)
            return Result.success(Unit)
        }

        override suspend fun updateCustomSignatureActiveState(signatureId: String, isActive: Boolean): Result<Unit> {
            if (failUpserts) return Result.failure(IllegalStateException("Network offline"))
            return Result.success(Unit)
        }

        override suspend fun deleteCustomSignature(signatureId: String): Result<Unit> {
            if (failDeletes) return Result.failure(IllegalStateException("Network offline"))
            deletedIds.add(signatureId)
            return Result.success(Unit)
        }
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = CameraScoutSignatureDatabase.buildInMemory(context)
        repo = DeviceSignatureRepository(db.deviceSignatureDao())
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun customSig(id: String, name: String, ownerUserId: String = "user_1") = DeviceSignatureEntity(
        id = id,
        name = name,
        category = "HIDDEN_CAMERA",
        threatLevel = "CRITICAL",
        cameraAppearance = "Custom pinhole lens housing",
        irCameraLook = "Faint 940nm glow",
        glintCameraLook = "Pinpoint circular glint",
        shapeGeometry = "CIRCULAR_APERTURE_DOME",
        aspectRatioMin = 0.8f,
        aspectRatioMax = 1.2f,
        hasDarkApertureCore = true,
        emitsNearIr = true,
        hasRetroReflectiveGlint = true,
        expectedMagneticMinUt = 55f,
        expectedMagneticMaxUt = 160f,
        acRippleExpected = true,
        wirelessSignatureHint = "2.4GHz hidden AP",
        commonConcealmentHosts = "Clock bezel",
        inspectionChecklist = "Inspect lens",
        isActiveInDetector = true,
        isCustomUserEntry = true,
        ownerUserId = ownerUserId
    )

    @Test
    fun initialSnapshotUploadsLocalOnlyWithoutPruningAndSubsequentSnapshotReconcilesMultiDeviceDeletions() = runTest {
        val cloud = FakeCloudPort()
        val coordinator = SignatureSyncCoordinator(repo, cloud, currentUserId = "user_1")

        // Pre-existing local custom profile created for user_1 before first cloud snapshot
        val localCreated = customSig("local_1", "Local Wall Bug", ownerUserId = "user_1")
        val cloudExisting = customSig("cloud_1", "Cloud Smoke Cam", ownerUserId = "user_1")
        repo.addCustomSignature(localCreated, ownerUserId = "user_1")

        // Phase 1: Initial snapshot contains only cloud_1 -> local_1 must be uploaded, NOT pruned
        coordinator.handleCloudSnapshot(listOf(cloudExisting))
        assertEquals(listOf("local_1"), cloud.uploaded.map { it.id })
        assertEquals(setOf("local_1", "cloud_1"), repo.getLocalCustomSignaturesForOwner("user_1").map { it.id }.toSet())
        assertEquals(SignatureCloudSyncState.Synced(2), coordinator.syncState.value)

        // Cloud confirms both profiles
        coordinator.handleCloudSnapshot(listOf(cloudExisting, localCreated))
        assertEquals(setOf("local_1", "cloud_1"), repo.getLocalCustomSignaturesForOwner("user_1").map { it.id }.toSet())

        // Phase 2: Another device deletes cloud_1 -> authoritative snapshot only has local_1
        coordinator.handleCloudSnapshot(listOf(localCreated))
        assertEquals(listOf("local_1"), repo.getLocalCustomSignaturesForOwner("user_1").map { it.id })
        assertEquals(SignatureCloudSyncState.Synced(1), coordinator.syncState.value)

        // Phase 3: Another device deletes the last remaining custom profile -> empty cloud snapshot prunes all custom entries
        coordinator.handleCloudSnapshot(emptyList())
        assertTrue(repo.getLocalCustomSignaturesForOwner("user_1").isEmpty())
        assertEquals(SignatureCloudSyncState.Synced(0), coordinator.syncState.value)
    }

    @Test
    fun preservesOfflinePendingLocalUploadWhenAuthoritativeCloudSnapshotArrives() = runTest {
        val cloud = FakeCloudPort(failUpserts = false)
        val coordinator = SignatureSyncCoordinator(repo, cloud, currentUserId = "user_1")

        val cloudSig = customSig("cloud_a", "Cloud Cam A")
        coordinator.handleCloudSnapshot(listOf(cloudSig))

        // Device goes offline and user adds a new custom profile
        cloud.failUpserts = true
        val offlineSig = customSig("offline_new", "Offline Desk Mic")
        coordinator.saveCustomSignature(offlineSig)
        val offlineState = coordinator.syncState.value as SignatureCloudSyncState.Offline
        assertEquals(1, offlineState.pendingCount)

        // Cached cloud snapshot arrives without offline_new -> must NOT wipe offline_new!
        coordinator.handleCloudSnapshot(listOf(cloudSig))
        assertEquals(setOf("cloud_a", "offline_new"), repo.getLocalCustomSignaturesForOwner("user_1").map { it.id }.toSet())
    }

    @Test
    fun persistedTombstonePreventsDeletedCustomSignatureFromResurrectingAfterProcessRestart() = runTest {
        val cloud = FakeCloudPort(failUpserts = false, failDeletes = false)
        val session1 = SignatureSyncCoordinator(repo, cloud, currentUserId = "alice_123")

        val cloudSig = customSig("alice_old", "Old Alice Cam", ownerUserId = "alice_123")
        session1.handleCloudSnapshot(listOf(cloudSig))
        assertEquals(listOf("alice_old"), repo.getLocalCustomSignaturesForOwner("alice_123").map { it.id })

        // Go offline and delete alice_old -> writes durable Room PENDING_DELETE tombstone
        cloud.failDeletes = true
        session1.deleteCustomSignature("alice_old")
        assertTrue(repo.getLocalCustomSignaturesForOwner("alice_123").isEmpty())

        // Simulate full app restart: brand new SignatureSyncCoordinator instance with empty memory
        val restartedCoordinator = SignatureSyncCoordinator(repo, cloud, currentUserId = "alice_123")
        // Stale cloud snapshot still containing alice_old arrives -> MUST NOT resurrect!
        restartedCoordinator.handleCloudSnapshot(listOf(cloudSig))
        assertTrue(
            "Tombstone in Room must block stale cloud snapshot from resurrecting deleted signature",
            repo.getLocalCustomSignaturesForOwner("alice_123").isEmpty()
        )

        // Connectivity returns -> retry flushes tombstone to cloud and deletes cleanly
        cloud.failDeletes = false
        val flushed = restartedCoordinator.retryPendingCloudUploads().getOrThrow()
        assertEquals(1, flushed)
        assertEquals(listOf("alice_old"), cloud.deletedIds)
        assertEquals(SignatureCloudSyncState.Synced(0), restartedCoordinator.syncState.value)
    }

    @Test
    fun multiAccountIsolationPreventsAliceSignaturesLeakingIntoBobVaultOrCloud() = runTest {
        val aliceCloud = FakeCloudPort(failUpserts = true)
        val aliceCoord = SignatureSyncCoordinator(repo, aliceCloud, currentUserId = "alice_123")
        aliceCoord.saveCustomSignature(customSig("alice_only", "Alice Private Bug", ownerUserId = "alice_123"))
        aliceCoord.stop()

        // Bob signs in online and reconciles against his empty cloud collection
        val bobCloud = FakeCloudPort(failUpserts = false)
        val bobCoord = SignatureSyncCoordinator(repo, bobCloud, currentUserId = "bob_456")
        bobCoord.handleCloudSnapshot(emptyList())

        assertTrue("Bob must see 0 of Alice's custom signatures", repo.getLocalCustomSignaturesForOwner("bob_456").isEmpty())
        assertTrue("Bob's sync must upload 0 of Alice's custom signatures", bobCloud.uploaded.isEmpty())
        assertEquals(listOf("alice_only"), repo.getLocalCustomSignaturesForOwner("alice_123").map { it.id })
        bobCoord.stop()
    }

    @Test
    fun retryPendingCloudUploadsFlushesOfflineUploadsAndDeletesAndRestoresSyncedState() = runTest {
        val cloud = FakeCloudPort(failUpserts = false, failDeletes = false)
        val coordinator = SignatureSyncCoordinator(repo, cloud, currentUserId = "user_1")

        val cloudSig = customSig("cloud_old", "Old Cloud Cam")
        coordinator.handleCloudSnapshot(listOf(cloudSig))

        // Go offline: user creates one profile and deletes another
        cloud.failUpserts = true
        cloud.failDeletes = true
        val newOffline = customSig("offline_add", "Offline Audio Bug")
        coordinator.saveCustomSignature(newOffline)
        coordinator.deleteCustomSignature("cloud_old")

        val offlineState = coordinator.syncState.value as SignatureCloudSyncState.Offline
        assertEquals(2, offlineState.pendingCount)

        // Connectivity returns -> one-tap retry flushes both pending upload and pending delete
        cloud.failUpserts = false
        cloud.failDeletes = false
        val retryResult = coordinator.retryPendingCloudUploads()

        assertTrue(retryResult.isSuccess)
        assertEquals(2, retryResult.getOrThrow())
        assertEquals(listOf("offline_add"), cloud.uploaded.map { it.id })
        assertEquals(listOf("cloud_old"), cloud.deletedIds)
        assertEquals(SignatureCloudSyncState.Synced(1), coordinator.syncState.value)
    }

    @Test
    fun networkReconnectAutomaticallyFlushesPendingOfflineChangesUnderNoisyBurst() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val cloud = FakeCloudPort(failUpserts = false, failDeletes = false)
        val reconnectEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 32)
        val reconnectSource = object : NetworkReconnectSource {
            override fun observeNetworkReconnects(): Flow<Unit> = reconnectEvents
        }

        val coordinator = SignatureSyncCoordinator(
            localRepository = repo,
            cloudPort = cloud,
            currentUserId = "user_1",
            networkReconnectSource = reconnectSource,
            reconnectDebounceMs = 1_500L,
            ioDispatcher = dispatcher
        )
        coordinator.start(backgroundScope)

        // Online baseline: emitting reconnect event while Synced with 0 pending is a clean no-op
        reconnectEvents.tryEmit(Unit)
        advanceTimeBy(1_600L)
        runCurrent()
        assertTrue(cloud.uploaded.isEmpty())

        // Go offline and save a new custom signature
        cloud.failUpserts = true
        val offlineProfile = customSig("auto_retry_1", "Auto-Retry Pinhole")
        coordinator.saveCustomSignature(offlineProfile)
        assertTrue(coordinator.syncState.value is SignatureCloudSyncState.Offline)

        // 15 noisy reconnect ticks -> must coalesce into a single debounced flush
        cloud.failUpserts = false
        repeat(15) {
            reconnectEvents.tryEmit(Unit)
            advanceTimeBy(100L)
        }
        runCurrent()
        assertTrue("Expected debounce to defer flush during rapid handoff", cloud.uploaded.isEmpty())

        // Once link stays stable for 1,500ms -> single coalesced auto-flush runs
        advanceTimeBy(1_550L)
        runCurrent()
        assertEquals(listOf("auto_retry_1"), cloud.uploaded.map { it.id })
        assertEquals(SignatureCloudSyncState.Synced(1), coordinator.syncState.value)
        coordinator.stop()
    }
}
