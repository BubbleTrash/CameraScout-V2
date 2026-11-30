package com.example.data.repository

import android.util.Log
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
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

/**
 * Coordinates local Room seeding and bidirectional Firestore sync for user-authored custom
 * device signatures, including safe multi-device deletion reconciliation, offline queue
 * tracking, and one-tap cloud retry that flushes pending uploads/deletions and restarts
 * the real-time listener if it previously disconnected.
 */
class SignatureSyncCoordinator(
    private val localRepository: DeviceSignatureRepository,
    private val cloudPort: CustomSignatureCloudSyncPort?,
    private val currentUserId: String,
    private val networkReconnectSource: NetworkReconnectSource? = null,
    private val reconnectDebounceMs: Long = 1_500L,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val _syncState = MutableStateFlow<SignatureCloudSyncState>(
        if (cloudPort != null && currentUserId.isNotBlank()) {
            SignatureCloudSyncState.Syncing
        } else {
            SignatureCloudSyncState.LocalOnly
        }
    )
    val syncState: StateFlow<SignatureCloudSyncState> = _syncState.asStateFlow()

    private val pendingLock = Any()
    private val pendingUploadIds = mutableSetOf<String>()
    private val pendingDeleteIds = mutableSetOf<String>()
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

        if (cloudPort == null || currentUserId.isBlank()) {
            _syncState.value = SignatureCloudSyncState.LocalOnly
            return
        }

        startCloudObserver(scope)
        startNetworkReconnectObserver(scope)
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
                    if (hasPendingCloudWorkOrOffline()) {
                        retryPendingCloudUploads()
                    }
                }
        }
    }

    private fun hasPendingCloudWorkOrOffline(): Boolean {
        return _syncState.value is SignatureCloudSyncState.Offline || currentPendingCount() > 0
    }

    private fun startCloudObserver(scope: CoroutineScope) {
        if (cloudPort == null || currentUserId.isBlank()) return
        observerJob?.cancel()
        observerJob = scope.launch(ioDispatcher) {
            _syncState.value = SignatureCloudSyncState.Syncing
            cloudPort.observeCustomSignatures(currentUserId)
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
     * Reconciles a single incoming Firestore snapshot against local Room custom signatures.
     * On the initial snapshot, local-only custom entries are uploaded rather than pruned.
     * On subsequent snapshots, Firestore acts as the authoritative source of truth for
     * multi-device deletions while protecting any IDs still in [pendingUploadIds].
     */
    internal suspend fun handleCloudSnapshot(cloudSignatures: List<DeviceSignatureEntity>) {
        val pendingDeletesSnapshot = synchronized(pendingLock) { pendingDeleteIds.toSet() }
        // Ignore cloud entries that the user already deleted offline pending cloud deletion
        val effectiveCloudSignatures = cloudSignatures.filter { it.id !in pendingDeletesSnapshot }
        val cloudIds = effectiveCloudSignatures.map { it.id }.toSet()

        synchronized(pendingLock) {
            pendingUploadIds.removeAll(cloudIds)
            // If cloud no longer has an ID that was pending deletion, clear it from pendingDeleteIds
            val rawCloudIds = cloudSignatures.map { it.id }.toSet()
            pendingDeleteIds.removeAll { it !in rawCloudIds }
        }

        if (!hasCompletedInitialPush) {
            localRepository.upsertCloudCustomSignatures(effectiveCloudSignatures)
            val localOnly = localRepository.getLocalCustomSignatures()
                .filter { it.id !in cloudIds && it.id !in pendingDeletesSnapshot }

            if (localOnly.isNotEmpty()) {
                synchronized(pendingLock) {
                    pendingUploadIds.addAll(localOnly.map { it.id })
                }
            }

            var anyUploadFailed = false
            var lastFailureMessage = ""
            for (localSig in localOnly) {
                val res = cloudPort?.upsertCustomSignature(localSig)
                if (res != null && res.isFailure) {
                    anyUploadFailed = true
                    lastFailureMessage = res.exceptionOrNull()?.localizedMessage ?: "Pending cloud retry"
                }
            }

            hasCompletedInitialPush = true
            _syncState.value = if (anyUploadFailed) {
                SignatureCloudSyncState.Offline(
                    reason = lastFailureMessage,
                    pendingCount = currentPendingCount()
                )
            } else {
                SignatureCloudSyncState.Synced(
                    syncedCustomCount = (cloudIds + localOnly.map { it.id }).size
                )
            }
        } else {
            val preserveIds = synchronized(pendingLock) { pendingUploadIds.toSet() }
            localRepository.reconcileCloudCustomSignatures(
                cloudSignatures = effectiveCloudSignatures,
                preserveIds = preserveIds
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
     * One-tap retry action: flushes any queued offline custom signature uploads and deletions to
     * Firestore and restarts the real-time cloud observer if it previously terminated on error.
     */
    suspend fun retryPendingCloudUploads(): Result<Int> {
        if (cloudPort == null || currentUserId.isBlank()) {
            _syncState.value = SignatureCloudSyncState.LocalOnly
            return Result.success(0)
        }
        if (!isRetrying.compareAndSet(false, true)) {
            return Result.success(0)
        }

        return try {
            _syncState.value = SignatureCloudSyncState.Syncing

            val localCustomMap = localRepository.getLocalCustomSignatures().associateBy { it.id }
            val uploadsToRetry = synchronized(pendingLock) { pendingUploadIds.toSet() }
            val deletesToRetry = synchronized(pendingLock) { pendingDeleteIds.toSet() }

            var flushedCount = 0
            var lastError: Throwable? = null

            // 1. Flush pending deletions first
            for (deleteId in deletesToRetry) {
                val res = cloudPort.deleteCustomSignature(deleteId)
                if (res.isSuccess) {
                    synchronized(pendingLock) { pendingDeleteIds.remove(deleteId) }
                    flushedCount += 1
                } else {
                    lastError = res.exceptionOrNull()
                }
            }

            // 2. Flush pending uploads (remove stale IDs if no longer present in Room)
            for (uploadId in uploadsToRetry) {
                val entity = localCustomMap[uploadId]
                if (entity == null) {
                    synchronized(pendingLock) { pendingUploadIds.remove(uploadId) }
                    continue
                }
                val res = cloudPort.upsertCustomSignature(entity)
                if (res.isSuccess) {
                    synchronized(pendingLock) { pendingUploadIds.remove(uploadId) }
                    flushedCount += 1
                } else {
                    lastError = res.exceptionOrNull()
                }
            }

            // 3. Restart the live cloud observer if it stopped after an earlier network error
            val scope = activeScope
            if (scope != null && observerJob?.isActive != true) {
                startCloudObserver(scope)
            }

            val err = lastError
            if (err != null) {
                val msg = err.localizedMessage ?: "Cloud retry failed"
                logWarn("Retry sync incomplete: $msg")
                _syncState.value = SignatureCloudSyncState.Offline(
                    reason = msg,
                    pendingCount = currentPendingCount()
                )
                Result.failure(err)
            } else {
                val finalLocalCount = localRepository.getLocalCustomSignatures().size
                _syncState.value = SignatureCloudSyncState.Synced(syncedCustomCount = finalLocalCount)
                Result.success(flushedCount)
            }
        } finally {
            isRetrying.set(false)
        }
    }

    suspend fun toggleSignatureActive(
        id: String,
        isActive: Boolean,
        isCustomEntry: Boolean
    ) {
        localRepository.setSignatureActive(id, isActive)
        if (isCustomEntry && cloudPort != null && currentUserId.isNotBlank()) {
            val res = cloudPort.updateCustomSignatureActiveState(id, isActive)
            if (res.isFailure) {
                synchronized(pendingLock) { pendingUploadIds.add(id) }
                _syncState.value = SignatureCloudSyncState.Offline(
                    reason = res.exceptionOrNull()?.localizedMessage ?: "Sync deferred",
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
        localRepository.setCategoryActive(category, isActive)
        if (cloudPort != null && currentUserId.isNotBlank()) {
            var anyFailed = false
            for (sig in customEntriesInCategory) {
                val res = cloudPort.updateCustomSignatureActiveState(sig.id, isActive)
                if (res.isFailure) {
                    anyFailed = true
                    synchronized(pendingLock) { pendingUploadIds.add(sig.id) }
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

    suspend fun saveCustomSignature(signature: DeviceSignatureEntity) {
        val customEntry = signature.copy(isCustomUserEntry = true)
        synchronized(pendingLock) {
            pendingDeleteIds.remove(customEntry.id)
            pendingUploadIds.add(customEntry.id)
        }
        localRepository.addCustomSignature(customEntry)

        if (cloudPort == null || currentUserId.isBlank()) {
            synchronized(pendingLock) { pendingUploadIds.remove(customEntry.id) }
            return
        }

        val res = cloudPort.upsertCustomSignature(customEntry)
        if (res.isFailure) {
            val msg = res.exceptionOrNull()?.localizedMessage ?: "Cloud upload deferred"
            logWarn("Cloud sync deferred for ${customEntry.name}: $msg")
            _syncState.value = SignatureCloudSyncState.Offline(
                reason = msg,
                pendingCount = currentPendingCount()
            )
        }
    }

    suspend fun deleteCustomSignature(id: String) {
        synchronized(pendingLock) {
            pendingUploadIds.remove(id)
        }
        localRepository.deleteCustomSignature(id)
        if (cloudPort != null && currentUserId.isNotBlank()) {
            val res = cloudPort.deleteCustomSignature(id)
            if (res.isFailure) {
                synchronized(pendingLock) { pendingDeleteIds.add(id) }
                _syncState.value = SignatureCloudSyncState.Offline(
                    reason = res.exceptionOrNull()?.localizedMessage ?: "Cloud delete deferred",
                    pendingCount = currentPendingCount()
                )
            }
        }
    }

    private fun currentPendingCount(): Int = synchronized(pendingLock) {
        pendingUploadIds.size + pendingDeleteIds.size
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
