package com.example.data.repository

import com.example.data.local.DeviceSignatureDao
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
import com.example.data.network.NetworkReconnectSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SignatureSyncCoordinatorTest {

    private class FakeSignatureDao : DeviceSignatureDao {
        private val items = MutableStateFlow<List<DeviceSignatureEntity>>(emptyList())

        override fun observeAllSignatures(): Flow<List<DeviceSignatureEntity>> = items
        override fun observeActiveSignatures(): Flow<List<DeviceSignatureEntity>> =
            items.map { list -> list.filter { it.isActiveInDetector } }
        override suspend fun getCount(): Int = items.value.size
        override suspend fun insertAllIgnoreExisting(items: List<DeviceSignatureEntity>) {
            val existingIds = this.items.value.map { it.id }.toSet()
            this.items.value = this.items.value + items.filter { it.id !in existingIds }
        }
        override suspend fun getCustomSignaturesOnce(): List<DeviceSignatureEntity> =
            items.value.filter { it.isCustomUserEntry }
        override suspend fun upsertSignature(item: DeviceSignatureEntity) {
            items.value = items.value.filterNot { it.id == item.id } + item
        }
        override suspend fun upsertSignatures(items: List<DeviceSignatureEntity>) {
            val incomingIds = items.map { it.id }.toSet()
            this.items.value = this.items.value.filterNot { it.id in incomingIds } + items
        }
        override suspend fun updateActiveState(id: String, isActive: Boolean) {
            items.value = items.value.map { if (it.id == id) it.copy(isActiveInDetector = isActive) else it }
        }
        override suspend fun updateCategoryActiveState(category: String, isActive: Boolean) {
            items.value = items.value.map { if (it.category == category) it.copy(isActiveInDetector = isActive) else it }
        }
        override suspend fun deleteCustomSignature(id: String) {
            items.value = items.value.filterNot { it.id == id && it.isCustomUserEntry }
        }
        override suspend fun deleteCustomSignaturesNotIn(keepIds: List<String>) {
            val keep = keepIds.toSet()
            items.value = items.value.filterNot { it.isCustomUserEntry && it.id !in keep }
        }
        override suspend fun deleteAllCustomSignatures() {
            items.value = items.value.filterNot { it.isCustomUserEntry }
        }
    }

    private class FakeCloudPort(
        var failUpserts: Boolean = false,
        var failDeletes: Boolean = false
    ) : CustomSignatureCloudSyncPort {
        val uploaded = mutableListOf<DeviceSignatureEntity>()
        val deletedIds = mutableListOf<String>()
        val cloudFlow = MutableStateFlow<List<DeviceSignatureEntity>>(emptyList())

        override fun observeCustomSignatures(userId: String): Flow<List<DeviceSignatureEntity>> = cloudFlow

        override suspend fun upsertCustomSignature(signature: DeviceSignatureEntity): Result<Unit> {
            if (failUpserts) return Result.failure(IllegalStateException("Network offline"))
            uploaded.add(signature)
            return Result.success(Unit)
        }

        override suspend fun updateCustomSignatureActiveState(signatureId: String, isActive: Boolean): Result<Unit> =
            Result.success(Unit)

        override suspend fun deleteCustomSignature(signatureId: String): Result<Unit> {
            if (failDeletes) return Result.failure(IllegalStateException("Network offline"))
            deletedIds.add(signatureId)
            return Result.success(Unit)
        }
    }

    private fun customSig(id: String, name: String) = DeviceSignatureEntity(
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
        isCustomUserEntry = true
    )

    @Test
    fun initialSnapshotUploadsLocalOnlyWithoutPruningAndSubsequentSnapshotReconcilesMultiDeviceDeletions() = runTest {
        val dao = FakeSignatureDao()
        val repo = DeviceSignatureRepository(dao)
        val cloud = FakeCloudPort()
        val coordinator = SignatureSyncCoordinator(repo, cloud, currentUserId = "user_1")

        // Pre-existing local custom profile created before first cloud snapshot
        val localCreated = customSig("local_1", "Local Wall Bug")
        val cloudExisting = customSig("cloud_1", "Cloud Smoke Cam")
        repo.addCustomSignature(localCreated)

        // Phase 1: Initial snapshot contains only cloud_1 -> local_1 must be uploaded, NOT pruned
        coordinator.handleCloudSnapshot(listOf(cloudExisting))
        assertEquals(listOf("local_1"), cloud.uploaded.map { it.id })
        assertEquals(setOf("local_1", "cloud_1"), repo.getLocalCustomSignatures().map { it.id }.toSet())
        assertEquals(SignatureCloudSyncState.Synced(2), coordinator.syncState.value)

        // Cloud confirms both profiles
        coordinator.handleCloudSnapshot(listOf(cloudExisting, localCreated))
        assertEquals(setOf("local_1", "cloud_1"), repo.getLocalCustomSignatures().map { it.id }.toSet())

        // Phase 2: Another device deletes cloud_1 -> authoritative snapshot only has local_1
        coordinator.handleCloudSnapshot(listOf(localCreated))
        assertEquals(listOf("local_1"), repo.getLocalCustomSignatures().map { it.id })
        assertEquals(SignatureCloudSyncState.Synced(1), coordinator.syncState.value)

        // Phase 3: Another device deletes the last remaining custom profile -> empty cloud snapshot prunes all custom entries
        coordinator.handleCloudSnapshot(emptyList())
        assertTrue(repo.getLocalCustomSignatures().isEmpty())
        assertEquals(SignatureCloudSyncState.Synced(0), coordinator.syncState.value)
    }

    @Test
    fun preservesOfflinePendingLocalUploadWhenAuthoritativeCloudSnapshotArrives() = runTest {
        val dao = FakeSignatureDao()
        val repo = DeviceSignatureRepository(dao)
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
        assertEquals(setOf("cloud_a", "offline_new"), repo.getLocalCustomSignatures().map { it.id }.toSet())
    }

    @Test
    fun retryPendingCloudUploadsFlushesOfflineUploadsAndDeletesAndRestoresSyncedState() = runTest {
        val dao = FakeSignatureDao()
        val repo = DeviceSignatureRepository(dao)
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

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun networkReconnectAutomaticallyFlushesPendingOfflineChanges() = runTest {
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val dao = FakeSignatureDao()
        val repo = DeviceSignatureRepository(dao)
        val cloud = FakeCloudPort(failUpserts = false, failDeletes = false)
        val reconnectEvents = MutableSharedFlow<Unit>(extraBufferCapacity = 4)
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

        // Rapid Wi-Fi / 5G handoff burst: must wait 1,500ms debounce before flushing once
        cloud.failUpserts = false
        reconnectEvents.tryEmit(Unit)
        advanceTimeBy(400L)
        reconnectEvents.tryEmit(Unit)
        advanceTimeBy(400L)
        reconnectEvents.tryEmit(Unit)
        runCurrent()
        assertTrue("Expected debounce to defer flush during rapid handoff", cloud.uploaded.isEmpty())

        // Once link stays stable for 1,500ms -> single coalesced auto-flush runs
        advanceTimeBy(1_550L)
        runCurrent()
        assertEquals(listOf("auto_retry_1"), cloud.uploaded.map { it.id })
        assertEquals(SignatureCloudSyncState.Synced(1), coordinator.syncState.value)
    }
}
