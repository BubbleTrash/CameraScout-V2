package com.example.data.repository

import com.example.core.clock.MonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.data.auth.SessionState
import com.example.data.local.EvidencePhotoStore
import com.example.data.local.ScanLogDao
import com.example.data.local.SyncStatus
import com.example.data.local.toEntity
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Offline-first scan log persistence & cloud sync store contract (PROJECT.md section 3).
 */
interface ScanLogStore {
    fun observeLogs(ownerUserId: String): Flow<List<ScanLog>>
    suspend fun createLog(ownerUserId: String, log: ScanLog): Result<ScanLog>
    suspend fun updateLog(
        ownerUserId: String,
        logId: String,
        status: ScanLogStatus,
        threatLevel: ThreatLevel,
        notes: String
    ): Result<Unit>
    suspend fun updateLog(
        ownerUserId: String,
        logId: String,
        status: ScanLogStatus,
        threatLevel: ThreatLevel,
        roomLocation: String?,
        notes: String
    ): Result<Unit> = updateLog(ownerUserId, logId, status, threatLevel, notes)
    suspend fun deleteLog(ownerUserId: String, logId: String): Result<Unit>
    suspend fun syncPending(ownerUserId: String): Result<Int>
}

/**
 * Cloud port abstraction enabling deterministic JVM/Robolectric testing of offline-first sync,
 * outbox flushing, and tombstone resurrection prevention.
 */
interface ScanLogCloudSyncPort {
    fun observeScanLogs(userId: String): Flow<List<ScanLog>>
    suspend fun upsertScanLog(userId: String, log: ScanLog): Result<Unit>
    suspend fun updateScanLogFields(
        userId: String,
        logId: String,
        status: ScanLogStatus,
        threatLevel: ThreatLevel,
        roomLocation: String,
        notes: String
    ): Result<Unit>
    suspend fun deleteScanLog(userId: String, logId: String): Result<Unit>
}

/**
 * Calculates the Privacy Posture Index (0..100) from active scan logs:
 * - 100 when there are zero ACTIVE threats (all resolved/false positive or empty).
 * - Deductions per ACTIVE log: CRITICAL = 28, HIGH = 18, MEDIUM = 10, LOW = 4.
 */
object PrivacyPostureCalculator {
    fun calculateScore(logs: List<ScanLog>): Int {
        var deduction = 0
        for (log in logs) {
            if (log.statusEnum != ScanLogStatus.ACTIVE) continue
            deduction += when (log.threatLevelEnum) {
                ThreatLevel.CRITICAL -> 28
                ThreatLevel.HIGH -> 18
                ThreatLevel.MEDIUM -> 10
                ThreatLevel.LOW -> 4
            }
        }
        return (100 - deduction).coerceIn(0, 100)
    }
}

/**
 * Offline-first, Room-backed [ScanLogStore] with durable outbox/tombstones and optional
 * owner-scoped Firestore sync.
 *
 * Guarantees:
 * - Local writes return immediately without hanging when offline (cloud attempts are bounded).
 * - Strict [ownerUserId] partitioning: `"local_guest"` never syncs to cloud; User A and User B
 *   rows never cross-pollinate locally or remotely.
 * - Offline deletes persist as `PENDING_DELETE` tombstones in Room so stale cloud snapshots
 *   after a full process restart NEVER resurrect deleted rows.
 */
class OfflineFirstScanLogRepository(
    private val scanLogDao: ScanLogDao,
    private val cloudPort: ScanLogCloudSyncPort? = null,
    private val clock: MonotonicClock = SystemMonotonicClock,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val cloudWriteTimeoutMs: Long = 2_500L,
    private val evidencePhotoStore: EvidencePhotoStore? = null
) : ScanLogStore {

    private var cloudObserverJob: Job? = null
    private var activeCloudOwnerId: String? = null

    private fun isCloudEligible(ownerUserId: String): Boolean =
        cloudPort != null && ownerUserId.isNotBlank() && ownerUserId != SessionState.LOCAL_GUEST_OWNER_ID

    override fun observeLogs(ownerUserId: String): Flow<List<ScanLog>> =
        scanLogDao.observeVisibleLogs(ownerUserId).map { entities ->
            entities.map { it.toDomain() }
        }

    @Synchronized
    fun startCloudSync(ownerUserId: String, scope: CoroutineScope) {
        stopCloudSync()
        if (!isCloudEligible(ownerUserId)) return
        val port = cloudPort ?: return
        activeCloudOwnerId = ownerUserId
        cloudObserverJob = scope.launch(ioDispatcher) {
            port.observeScanLogs(ownerUserId)
                .catch { error ->
                    if (error is CancellationException) throw error
                    // Offline or transient cloud listener error: local Room SSoT continues uninterrupted
                }
                .collect { cloudLogs ->
                    try {
                        reconcileCloudLogsPreservingLocalEvidence(ownerUserId, cloudLogs)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Transient Room or teardown/closed-pool error: local SSoT remains intact without crashing IO dispatcher
                    }
                }
        }
    }

    @Synchronized
    fun stopCloudSync() {
        cloudObserverJob?.cancel()
        cloudObserverJob = null
        activeCloudOwnerId = null
    }

    override suspend fun createLog(ownerUserId: String, log: ScanLog): Result<ScanLog> =
        withContext(ioDispatcher) {
            try {
                val nowMs = clock.wallTimeMs()
                val cloudEligible = isCloudEligible(ownerUserId)
                val initialSyncState = if (cloudEligible) SyncStatus.PENDING_UPSERT else SyncStatus.SYNCED
                val entity = log.toEntity(
                    ownerUserId = ownerUserId,
                    syncState = initialSyncState,
                    nowEpochMs = nowMs
                )
                scanLogDao.upsert(entity)
                val savedDomain = entity.toDomain()

                if (cloudEligible) {
                    val cloudResult = withTimeoutOrNull(cloudWriteTimeoutMs) {
                        cloudPort?.upsertScanLog(ownerUserId, savedDomain)
                    }
                    if (cloudResult?.isSuccess == true) {
                        scanLogDao.markSyncState(ownerUserId, entity.id, SyncStatus.SYNCED, clock.wallTimeMs())
                    }
                }
                Result.success(savedDomain)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    override suspend fun updateLog(
        ownerUserId: String,
        logId: String,
        status: ScanLogStatus,
        threatLevel: ThreatLevel,
        notes: String
    ): Result<Unit> = updateLog(
        ownerUserId = ownerUserId,
        logId = logId,
        status = status,
        threatLevel = threatLevel,
        roomLocation = null,
        notes = notes
    )

    override suspend fun updateLog(
        ownerUserId: String,
        logId: String,
        status: ScanLogStatus,
        threatLevel: ThreatLevel,
        roomLocation: String?,
        notes: String
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            val existing = scanLogDao.getById(ownerUserId, logId)
                ?: return@withContext Result.failure(NoSuchElementException("Scan log $logId not found for $ownerUserId"))
            if (existing.syncState == SyncStatus.PENDING_DELETE) {
                return@withContext Result.failure(IllegalStateException("Scan log $logId is already deleted"))
            }
            val nowMs = clock.wallTimeMs()
            val resolvedRoom = roomLocation?.trim()?.take(120)?.ifBlank { existing.roomLocation }
                ?: existing.roomLocation
            val cleanNotes = notes.trim().take(2000)
            val cloudEligible = isCloudEligible(ownerUserId)
            val nextSync = if (cloudEligible) SyncStatus.PENDING_UPSERT else SyncStatus.SYNCED

            scanLogDao.updateFields(
                ownerUserId = ownerUserId,
                id = logId,
                status = status.name,
                threatLevel = threatLevel.name,
                roomLocation = resolvedRoom,
                notes = cleanNotes,
                updatedAtEpochMs = nowMs,
                syncState = nextSync
            )

            if (cloudEligible) {
                val updatedEntity = scanLogDao.getById(ownerUserId, logId)
                val cloudRes = withTimeoutOrNull(cloudWriteTimeoutMs) {
                    if (updatedEntity != null) {
                        cloudPort?.upsertScanLog(ownerUserId, updatedEntity.toDomain())
                    } else {
                        cloudPort?.updateScanLogFields(ownerUserId, logId, status, threatLevel, resolvedRoom, cleanNotes)
                    }
                }
                if (cloudRes?.isSuccess == true) {
                    scanLogDao.markSyncState(ownerUserId, logId, SyncStatus.SYNCED, clock.wallTimeMs())
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    override suspend fun deleteLog(ownerUserId: String, logId: String): Result<Unit> =
        withContext(ioDispatcher) {
            try {
                val existing = scanLogDao.getById(ownerUserId, logId)
                if (existing == null) {
                    return@withContext Result.success(Unit)
                }
                val attachedEvidencePath = existing.evidenceImagePath
                if (!isCloudEligible(ownerUserId)) {
                    scanLogDao.hardDelete(ownerUserId, logId)
                    evidencePhotoStore?.deleteEvidence(attachedEvidencePath)
                    return@withContext Result.success(Unit)
                }

                // Persist tombstone immediately so row disappears from UI & cannot resurrect after restart
                scanLogDao.markSyncState(ownerUserId, logId, SyncStatus.PENDING_DELETE, clock.wallTimeMs())
                evidencePhotoStore?.deleteEvidence(attachedEvidencePath)
                val cloudRes = withTimeoutOrNull(cloudWriteTimeoutMs) {
                    cloudPort?.deleteScanLog(ownerUserId, logId)
                }
                if (cloudRes?.isSuccess == true) {
                    scanLogDao.hardDelete(ownerUserId, logId)
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }

    override suspend fun syncPending(ownerUserId: String): Result<Int> = withContext(ioDispatcher) {
        if (!isCloudEligible(ownerUserId)) {
            return@withContext Result.success(0)
        }
        val port = cloudPort ?: return@withContext Result.success(0)
        var flushed = 0
        var lastError: Throwable? = null

        try {
            val pendingDeletes = scanLogDao.getPendingDeletes(ownerUserId)
            for (tombstone in pendingDeletes) {
                val res = withTimeoutOrNull(cloudWriteTimeoutMs) {
                    port.deleteScanLog(ownerUserId, tombstone.id)
                } ?: Result.failure(IllegalStateException("Cloud delete timed out"))
                if (res.isSuccess) {
                    scanLogDao.hardDelete(ownerUserId, tombstone.id)
                    evidencePhotoStore?.deleteEvidence(tombstone.evidenceImagePath)
                    flushed++
                } else {
                    lastError = res.exceptionOrNull()
                }
            }

            val pendingUpserts = scanLogDao.getPendingUpserts(ownerUserId)
            for (pending in pendingUpserts) {
                val res = withTimeoutOrNull(cloudWriteTimeoutMs) {
                    port.upsertScanLog(ownerUserId, pending.toDomain())
                } ?: Result.failure(IllegalStateException("Cloud upload timed out"))
                if (res.isSuccess) {
                    scanLogDao.markSyncState(ownerUserId, pending.id, SyncStatus.SYNCED, clock.wallTimeMs())
                    flushed++
                } else {
                    lastError = res.exceptionOrNull()
                }
            }

            val err = lastError
            if (err != null) {
                Result.failure(err)
            } else {
                Result.success(flushed)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Exposes atomic cloud reconciliation for integration tests & cloud sync observers.
     */
    internal suspend fun handleCloudSnapshot(ownerUserId: String, cloudLogs: List<ScanLog>) {
        if (!isCloudEligible(ownerUserId)) return
        reconcileCloudLogsPreservingLocalEvidence(ownerUserId, cloudLogs)
    }

    private suspend fun reconcileCloudLogsPreservingLocalEvidence(
        ownerUserId: String,
        cloudLogs: List<ScanLog>
    ) {
        val nowMs = clock.wallTimeMs()
        // Firestore documents never store local device file paths; preserve any locally attached
        // evidenceImagePath for matching (id, ownerUserId) rows across cloud snapshot updates.
        val localEvidenceById = scanLogDao.getVisibleLogsOnce(ownerUserId)
            .mapNotNull { row ->
                val path = row.evidenceImagePath?.takeIf { it.isNotBlank() }
                if (path != null) row.id to path else null
            }
            .toMap()

        val entities = cloudLogs.map { cloudLog ->
            val entity = cloudLog.toEntity(
                ownerUserId = ownerUserId,
                syncState = SyncStatus.SYNCED,
                nowEpochMs = nowMs
            )
            val preservedPath = entity.evidenceImagePath?.takeIf { it.isNotBlank() }
                ?: localEvidenceById[entity.id]
            if (preservedPath != entity.evidenceImagePath) {
                entity.copy(evidenceImagePath = preservedPath)
            } else {
                entity
            }
        }
        scanLogDao.reconcileCloudSnapshot(ownerUserId, entities)
    }

    suspend fun getVisibleLogsOnce(ownerUserId: String): List<ScanLog> = withContext(ioDispatcher) {
        scanLogDao.getVisibleLogsOnce(ownerUserId).map { it.toDomain() }
    }
}
