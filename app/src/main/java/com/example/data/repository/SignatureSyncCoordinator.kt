package com.example.data.repository

import android.util.Log
import com.example.core.clock.MonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.data.auth.SessionState
import com.example.data.local.DeviceSignatureCategory
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
import com.example.data.local.DeviceSignatureStore
import com.example.data.local.SignatureIdNormalizer
import com.example.data.local.SyncStatus
import com.example.data.network.NetworkReconnectSource
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Abstraction for cloud custom signature synchronization so [SignatureSyncCoordinator]
 * remains cleanly decoupled and deterministically unit-testable.
 */
interface CustomSignatureCloudSyncPort {
    fun observeCustomSignatures(userId: String): Flow<List<DeviceSignatureEntity>>
    suspend fun upsertCustomSignature(signature: DeviceSignatureEntity): Result<Unit>
    suspend fun updateCustomSignatureActiveState(signatureId: String, isActive: Boolean): Result<Unit>
    suspend fun deleteCustomSignature(signatureId: String): Result<Unit>
}

sealed interface SignatureCloudSyncState {
    data object LocalOnly : SignatureCloudSyncState
    data object Syncing : SignatureCloudSyncState
    data class Synced(val syncedCustomCount: Int) : SignatureCloudSyncState
    data class Offline(val reason: String, val pendingCount: Int = 0) : SignatureCloudSyncState
}

typealias SignatureSyncUiState = SignatureCloudSyncState

/**
 * Coordinates local Room seeding and multi-tenant, durable bidirectional Firestore sync for
 * user-authored custom device signatures.
 *
 * Key V2 invariants:
 * - Strict [currentUserId] scoping: User A's custom signatures never appear in User B's vault and
 *   are NEVER uploaded to User B's Firestore path.
 * - Persistent Room `syncState` outbox (`PENDING_UPSERT`) and tombstones (`PENDING_DELETE`) survive
 *   full process restarts so deleted entries never resurrect from stale cloud snapshots.
 * - Atomic `@Transaction` reconciliation via [DeviceSignatureRepository.reconcileCloudCustomSignaturesForOwner].
 * - Explicit [stop] tears down both Firestore snapshot and network reconnect observers on sign-out.
 */
class SignatureSyncCoordinator(
    private val localRepository: DeviceSignatureRepository,
    private val cloudPort: CustomSignatureCloudSyncPort?,
    private val currentUserId: String,
    private val networkReconnectSource: NetworkReconnectSource? = null,
    private val reconnectDebounceMs: Long = 1_500L,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: MonotonicClock = SystemMonotonicClock,
    private val cloudWriteTimeoutMs: Long = 2_500L
) {
    private val isCloudAccount: Boolean =
        cloudPort != null &&
            currentUserId.isNotBlank() &&
            currentUserId != SessionState.LOCAL_GUEST_OWNER_ID

    private val effectiveOwnerId: String =
        currentUserId.ifBlank { SessionState.LOCAL_GUEST_OWNER_ID }

    private val _syncState = MutableStateFlow<SignatureCloudSyncState>(
        if (isCloudAccount) SignatureCloudSyncState.Syncing else SignatureCloudSyncState.LocalOnly
    )
    val syncState: StateFlow<SignatureCloudSyncState> = _syncState.asStateFlow()

    private val isRetrying = AtomicBoolean(false)
    private var hasCompletedInitialPush = false

    private var activeScope: CoroutineScope? = null
    private var observerJob: Job? = null
    private var reconnectJob: Job? = null

    fun start(scope: CoroutineScope) {
        activeScope = scope
        scope.launch(ioDispatcher) {
            try {
                localRepository.ensureSeeded()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                logError("Failed seeding device signature database", e)
            }
        }

        if (!isCloudAccount) {
            _syncState.value = SignatureCloudSyncState.LocalOnly
            return
        }

        startCloudObserver(scope)
        startNetworkReconnectObserver(scope)
    }

    fun stop() {
        observerJob?.cancel()
        observerJob = null
        reconnectJob?.cancel()
        reconnectJob = null
        activeScope = null
    }

    @OptIn(FlowPreview::class)
    private fun startNetworkReconnectObserver(scope: CoroutineScope) {
        val reconnectSource = networkReconnectSource ?: return
        reconnectJob?.cancel()
        reconnectJob = scope.launch(ioDispatcher) {
            reconnectSource.observeNetworkReconnects()
                .debounce(reconnectDebounceMs.coerceAtLeast(0L))
                .catch { error ->
                    if (error is CancellationException) throw error
                    logWarn("Network reconnect observer stopped: ${error.localizedMessage}")
                }
                .collect {
                    try {
                        if (hasPendingCloudWorkOrOffline()) {
                            retryPendingCloudUploads()
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logWarn("Network reconnect flush skipped: ${e.localizedMessage}")
                    }
                }
        }
    }

    private suspend fun hasPendingCloudWorkOrOffline(): Boolean {
        return _syncState.value is SignatureCloudSyncState.Offline || currentPendingCount() > 0
    }

    private fun startCloudObserver(scope: CoroutineScope, showSyncingState: Boolean = true) {
        if (!isCloudAccount || cloudPort == null) return
        observerJob?.cancel()
        observerJob = scope.launch(ioDispatcher) {
            if (showSyncingState) {
                _syncState.value = SignatureCloudSyncState.Syncing
            }
            cloudPort.observeCustomSignatures(effectiveOwnerId)
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val reason = (firestoreError ?: error).localizedMessage ?: "Cloud sync paused"
                    logWarn("Custom signature cloud sync paused: $reason")
                    _syncState.value = SignatureCloudSyncState.Offline(
                        reason = reason,
                        pendingCount = currentPendingCount()
                    )
                }
                .collect { cloudSignatures ->
                    try {
                        handleCloudSnapshot(cloudSignatures)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        logError("Failed reconciling cloud custom signatures", e)
                        _syncState.value = SignatureCloudSyncState.Offline(
                            reason = e.localizedMessage ?: "Local cache active",
                            pendingCount = currentPendingCount()
                        )
                    }
                }
        }
    }

    /**
     * Reconciles a single incoming Firestore snapshot against Room custom signatures scoped strictly
     * to [effectiveOwnerId].
     *
     * - Persistent Room `PENDING_DELETE` tombstones ALWAYS override stale cloud snapshots (surviving restarts).
     * - On initial snapshot, local-only rows for [effectiveOwnerId] (created offline before first sync)
     *   are uploaded rather than pruned.
     * - On subsequent snapshots, atomic Room `@Transaction` reconciliation prunes multi-device cloud
     *   deletions while protecting local `PENDING_UPSERT` rows and tombstones.
     */
    internal suspend fun handleCloudSnapshot(cloudSignatures: List<DeviceSignatureEntity>) {
        if (!isCloudAccount) {
            _syncState.value = SignatureCloudSyncState.LocalOnly
            return
        }
        val scopedCloud = cloudSignatures.map {
            it.copy(
                id = SignatureIdNormalizer.canonicalId(it.id, prefix = "custom"),
                isCustomUserEntry = true,
                ownerUserId = effectiveOwnerId,
                syncState = SyncStatus.SYNCED
            )
        }
        // Read durable Room tombstones and pending upserts (survives full app restart!).
        // Keep PENDING_DELETE tombstones durable until cloudPort.deleteCustomSignature() succeeds
        // so an initial empty snapshot after restart cannot drop the tombstone before a stale snapshot arrives.
        val persistedDeletes = localRepository.getPendingDeletesForOwner(effectiveOwnerId)
        val pendingDeleteIds = persistedDeletes.map { it.id }.toSet()

        val effectiveCloudSignatures = scopedCloud.filter { it.id !in pendingDeleteIds }
        val effectiveCloudIds = effectiveCloudSignatures.map { it.id }.toSet()

        if (!hasCompletedInitialPush) {
            val localCustom = localRepository.getLocalCustomSignaturesForOwner(effectiveOwnerId)
            val pendingUpsertIds = localCustom
                .filter { it.syncState == SyncStatus.PENDING_UPSERT }
                .map { it.id }
                .toSet()

            // Upsert cloud signatures that don't collide with newer pending local upserts or tombstones
            val cloudToUpsert = effectiveCloudSignatures.filter { it.id !in pendingUpsertIds }
            localRepository.upsertCloudCustomSignatures(cloudToUpsert, ownerUserId = effectiveOwnerId)

            // Upload local-only entries for THIS user (never another user's entries!) + any persisted pending upserts
            val toUpload = localCustom.filter {
                it.id !in pendingDeleteIds && (it.id !in effectiveCloudIds || it.syncState == SyncStatus.PENDING_UPSERT)
            }

            var anyUploadFailed = false
            var lastFailureMessage = ""
            for (localSig in toUpload) {
                localRepository.addCustomSignature(
                    signature = localSig,
                    ownerUserId = effectiveOwnerId,
                    syncState = SyncStatus.PENDING_UPSERT,
                    nowEpochMs = clock.wallTimeMs()
                )
                val res = withTimeoutOrNull(cloudWriteTimeoutMs) {
                    cloudPort?.upsertCustomSignature(localSig)
                }
                if (res != null && res.isSuccess) {
                    localRepository.markCustomSynced(effectiveOwnerId, localSig.id, clock.wallTimeMs())
                } else {
                    anyUploadFailed = true
                    lastFailureMessage = res?.exceptionOrNull()?.localizedMessage ?: "Pending cloud retry"
                }
            }

            // Also attempt to flush any persisted tombstones from prior session
            val remainingDeletes = localRepository.getPendingDeletesForOwner(effectiveOwnerId)
            for (tombstone in remainingDeletes) {
                val res = withTimeoutOrNull(cloudWriteTimeoutMs) {
                    cloudPort?.deleteCustomSignature(tombstone.id)
                }
                if (res != null && res.isSuccess) {
                    localRepository.hardDeleteCustomForOwner(effectiveOwnerId, tombstone.id)
                } else {
                    anyUploadFailed = true
                    lastFailureMessage = res?.exceptionOrNull()?.localizedMessage ?: "Pending cloud delete retry"
                }
            }

            hasCompletedInitialPush = true
            val remainingPending = currentPendingCount()
            _syncState.value = if (anyUploadFailed || remainingPending > 0) {
                SignatureCloudSyncState.Offline(
                    reason = lastFailureMessage.ifBlank { "Pending offline changes" },
                    pendingCount = remainingPending
                )
            } else {
                val visibleCount = localRepository.getLocalCustomSignaturesForOwner(effectiveOwnerId).size
                SignatureCloudSyncState.Synced(syncedCustomCount = visibleCount)
            }
        } else {
            // Atomic @Transaction reconciliation in Room
            localRepository.reconcileCloudCustomSignaturesForOwner(
                ownerUserId = effectiveOwnerId,
                cloudSignatures = effectiveCloudSignatures
            )
            val remainingPending = currentPendingCount()
            _syncState.value = if (remainingPending > 0) {
                SignatureCloudSyncState.Offline(
                    reason = "Pending offline changes",
                    pendingCount = remainingPending
                )
            } else {
                SignatureCloudSyncState.Synced(syncedCustomCount = effectiveCloudSignatures.size)
            }
        }
    }

    /**
     * One-tap retry action: flushes persisted Room `PENDING_DELETE` tombstones and `PENDING_UPSERT`
     * rows to Firestore and restarts the real-time cloud observer if it previously stopped.
     */
    suspend fun retryPendingCloudUploads(): Result<Int> {
        if (!isCloudAccount || cloudPort == null) {
            _syncState.value = SignatureCloudSyncState.LocalOnly
            return Result.success(0)
        }
        if (!isRetrying.compareAndSet(false, true)) {
            return Result.success(0)
        }

        return try {
            _syncState.value = SignatureCloudSyncState.Syncing

            val deletesToRetry = localRepository.getPendingDeletesForOwner(effectiveOwnerId)
            val uploadsToRetry = localRepository.getPendingUpsertsForOwner(effectiveOwnerId)

            var flushedCount = 0
            var lastError: Throwable? = null

            // 1. Flush pending deletions first
            for (tombstone in deletesToRetry) {
                val res = withTimeoutOrNull(cloudWriteTimeoutMs) {
                    cloudPort.deleteCustomSignature(tombstone.id)
                } ?: Result.failure(IllegalStateException("Cloud delete timed out"))
                if (res.isSuccess) {
                    localRepository.hardDeleteCustomForOwner(effectiveOwnerId, tombstone.id)
                    flushedCount += 1
                } else {
                    lastError = res.exceptionOrNull()
                }
            }

            // 2. Flush pending uploads
            for (entity in uploadsToRetry) {
                val res = withTimeoutOrNull(cloudWriteTimeoutMs) {
                    cloudPort.upsertCustomSignature(entity)
                } ?: Result.failure(IllegalStateException("Cloud upload timed out"))
                if (res.isSuccess) {
                    localRepository.markCustomSynced(effectiveOwnerId, entity.id, clock.wallTimeMs())
                    flushedCount += 1
                } else {
                    lastError = res.exceptionOrNull()
                }
            }

            val err = lastError
            val remainingPending = currentPendingCount()
            val result = if (err != null || remainingPending > 0) {
                val msg = err?.localizedMessage ?: "Cloud retry failed"
                logWarn("Retry sync incomplete: $msg")
                _syncState.value = SignatureCloudSyncState.Offline(
                    reason = msg,
                    pendingCount = remainingPending
                )
                Result.failure(err ?: IllegalStateException(msg))
            } else {
                val finalLocalCount = localRepository.getLocalCustomSignaturesForOwner(effectiveOwnerId).size
                _syncState.value = SignatureCloudSyncState.Synced(syncedCustomCount = finalLocalCount)
                Result.success(flushedCount)
            }

            // 3. Restart the live cloud observer silently if it stopped after an earlier network error
            val scope = activeScope
            if (scope != null && observerJob?.isActive != true) {
                startCloudObserver(scope, showSyncingState = false)
            }

            result
        } finally {
            isRetrying.set(false)
        }
    }

    suspend fun toggleSignatureActive(
        id: String,
        isActive: Boolean,
        isCustomEntry: Boolean
    ) {
        val nowMs = clock.wallTimeMs()
        localRepository.setSignatureActiveForOwner(
            ownerUserId = effectiveOwnerId,
            id = id,
            isActive = isActive,
            nowEpochMs = nowMs,
            markPendingUpsert = isCustomEntry && isCloudAccount
        )
        if (isCustomEntry && isCloudAccount && cloudPort != null) {
            val res = withTimeoutOrNull(cloudWriteTimeoutMs) {
                cloudPort.updateCustomSignatureActiveState(id, isActive)
            }
            if (res != null && res.isSuccess) {
                localRepository.markCustomSynced(effectiveOwnerId, id, clock.wallTimeMs())
            } else {
                _syncState.value = SignatureCloudSyncState.Offline(
                    reason = res?.exceptionOrNull()?.localizedMessage ?: "Sync deferred",
                    pendingCount = currentPendingCount()
                )
            }
        }
    }

    suspend fun setCategoryActive(
        category: String,
        isActive: Boolean,
        customEntriesInCategory: List<DeviceSignatureEntity>
    ) {
        val nowMs = clock.wallTimeMs()
        localRepository.setCategoryActiveForOwner(
            ownerUserId = effectiveOwnerId,
            category = category,
            isActive = isActive,
            nowEpochMs = nowMs,
            markPendingUpsert = isCloudAccount
        )
        if (isCloudAccount && cloudPort != null) {
            var anyFailed = false
            for (sig in customEntriesInCategory) {
                val res = withTimeoutOrNull(cloudWriteTimeoutMs) {
                    cloudPort.updateCustomSignatureActiveState(sig.id, isActive)
                }
                if (res != null && res.isSuccess) {
                    localRepository.markCustomSynced(effectiveOwnerId, sig.id, clock.wallTimeMs())
                } else {
                    anyFailed = true
                }
            }
            if (anyFailed) {
                _syncState.value = SignatureCloudSyncState.Offline(
                    reason = "Category sync deferred",
                    pendingCount = currentPendingCount()
                )
            }
        }
    }

    suspend fun saveCustomSignature(signature: DeviceSignatureEntity): DeviceSignatureEntity {
        val initialSync = if (isCloudAccount) SyncStatus.PENDING_UPSERT else SyncStatus.SYNCED
        val saved = localRepository.addCustomSignature(
            signature = signature,
            ownerUserId = effectiveOwnerId,
            syncState = initialSync,
            nowEpochMs = clock.wallTimeMs()
        )

        if (!isCloudAccount || cloudPort == null) {
            _syncState.value = SignatureCloudSyncState.LocalOnly
            return saved
        }

        val res = withTimeoutOrNull(cloudWriteTimeoutMs) {
            cloudPort.upsertCustomSignature(saved)
        }
        if (res != null && res.isSuccess) {
            localRepository.markCustomSynced(effectiveOwnerId, saved.id, clock.wallTimeMs())
        } else {
            val msg = res?.exceptionOrNull()?.localizedMessage ?: "Cloud upload deferred"
            logWarn("Cloud sync deferred for ${saved.name}: $msg")
            _syncState.value = SignatureCloudSyncState.Offline(
                reason = msg,
                pendingCount = currentPendingCount()
            )
        }
        return saved
    }

    suspend fun deleteCustomSignature(id: String) {
        if (!isCloudAccount || cloudPort == null) {
            localRepository.hardDeleteCustomForOwner(effectiveOwnerId, id)
            _syncState.value = SignatureCloudSyncState.LocalOnly
            return
        }

        // Persist tombstone in Room FIRST so deletion survives process restart
        localRepository.markCustomPendingDelete(effectiveOwnerId, id, clock.wallTimeMs())

        val res = withTimeoutOrNull(cloudWriteTimeoutMs) {
            cloudPort.deleteCustomSignature(id)
        }
        if (res != null && res.isSuccess) {
            localRepository.hardDeleteCustomForOwner(effectiveOwnerId, id)
        } else {
            _syncState.value = SignatureCloudSyncState.Offline(
                reason = res?.exceptionOrNull()?.localizedMessage ?: "Cloud delete deferred",
                pendingCount = currentPendingCount()
            )
        }
    }

    private suspend fun currentPendingCount(): Int {
        val upserts = localRepository.getPendingUpsertsForOwner(effectiveOwnerId).size
        val deletes = localRepository.getPendingDeletesForOwner(effectiveOwnerId).size
        return upserts + deletes
    }

    private fun logWarn(message: String) {
        runCatching { Log.w(TAG, message) }
    }

    private fun logError(message: String, error: Throwable) {
        runCatching { Log.e(TAG, message, error) }
    }

    private companion object {
        const val TAG = "SignatureSyncCoord"
    }
}

/**
 * Multi-tenant [DeviceSignatureStore] implementation backed by Room v2 and per-user
 * [SignatureSyncCoordinator] lifecycle management.
 */
class OfflineFirstDeviceSignatureStore(
    private val localRepository: DeviceSignatureRepository,
    private val cloudPortProvider: (ownerUserId: String) -> CustomSignatureCloudSyncPort? = { null },
    private val networkReconnectSource: NetworkReconnectSource? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: MonotonicClock = SystemMonotonicClock
) : DeviceSignatureStore {

    private val _syncState = MutableStateFlow<SignatureSyncUiState>(SignatureCloudSyncState.LocalOnly)
    override val syncState: StateFlow<SignatureSyncUiState> = _syncState.asStateFlow()

    private val lock = Any()
    private var activeOwnerId: String? = null
    private var activeCoordinator: SignatureSyncCoordinator? = null
    private var syncStateForwardJob: Job? = null

    fun attachSession(ownerUserId: String, scope: CoroutineScope) {
        synchronized(lock) {
            detachSessionLocked()
            val coordinator = SignatureSyncCoordinator(
                localRepository = localRepository,
                cloudPort = if (ownerUserId == SessionState.LOCAL_GUEST_OWNER_ID) null else cloudPortProvider(ownerUserId),
                currentUserId = ownerUserId,
                networkReconnectSource = networkReconnectSource,
                ioDispatcher = ioDispatcher,
                clock = clock
            )
            activeOwnerId = ownerUserId
            activeCoordinator = coordinator
            coordinator.start(scope)
            syncStateForwardJob = scope.launch(ioDispatcher) {
                coordinator.syncState.collect { state -> _syncState.value = state }
            }
        }
    }

    fun detachSession() {
        synchronized(lock) {
            detachSessionLocked()
        }
    }

    private fun detachSessionLocked() {
        syncStateForwardJob?.cancel()
        syncStateForwardJob = null
        activeCoordinator?.stop()
        activeCoordinator = null
        activeOwnerId = null
        _syncState.value = SignatureCloudSyncState.LocalOnly
    }

    private fun coordinatorFor(ownerUserId: String): SignatureSyncCoordinator {
        synchronized(lock) {
            if (activeOwnerId == ownerUserId && activeCoordinator != null) {
                return activeCoordinator!!
            }
        }
        return SignatureSyncCoordinator(
            localRepository = localRepository,
            cloudPort = if (ownerUserId == SessionState.LOCAL_GUEST_OWNER_ID) null else cloudPortProvider(ownerUserId),
            currentUserId = ownerUserId,
            networkReconnectSource = networkReconnectSource,
            ioDispatcher = ioDispatcher,
            clock = clock
        )
    }

    override fun observeAll(ownerUserId: String): Flow<List<DeviceSignatureEntity>> =
        localRepository.observeAllForOwner(ownerUserId)

    override fun observeActive(ownerUserId: String): Flow<List<DeviceSignatureEntity>> =
        localRepository.observeActiveForOwner(ownerUserId)

    override suspend fun seedBuiltInCatalogIfNeeded() = withContext(ioDispatcher) {
        localRepository.ensureSeeded()
    }

    override suspend fun upsertCustom(
        ownerUserId: String,
        entity: DeviceSignatureEntity
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            coordinatorFor(ownerUserId).saveCustomSignature(entity)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun toggleActive(
        ownerUserId: String,
        signatureId: String,
        isActive: Boolean
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            val existing = localRepository.getByIdForOwner(signatureId, ownerUserId)
            val isCustom = existing?.isCustomUserEntry == true
            coordinatorFor(ownerUserId).toggleSignatureActive(signatureId, isActive, isCustom)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun bulkSetCategoryActive(
        ownerUserId: String,
        category: DeviceSignatureCategory,
        isActive: Boolean
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            val customInCat = localRepository.getLocalCustomSignaturesForOwner(ownerUserId)
                .filter { it.category.equals(category.code, ignoreCase = true) }
            coordinatorFor(ownerUserId).setCategoryActive(category.code, isActive, customInCat)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun deleteCustom(
        ownerUserId: String,
        signatureId: String
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            coordinatorFor(ownerUserId).deleteCustomSignature(signatureId)
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun retrySync(ownerUserId: String) {
        withContext(ioDispatcher) {
            val coord = coordinatorFor(ownerUserId)
            coord.retryPendingCloudUploads()
            _syncState.value = coord.syncState.value
        }
    }
}
