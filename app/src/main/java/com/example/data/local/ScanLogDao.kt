package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import kotlinx.coroutines.flow.Flow

@Dao
interface ScanLogDao {

    @Query(
        """
        SELECT * FROM scan_logs
        WHERE ownerUserId = :ownerUserId AND syncState != 'PENDING_DELETE'
        ORDER BY createdAtEpochMs DESC, updatedAtEpochMs DESC, id ASC
        """
    )
    fun observeVisibleLogs(ownerUserId: String): Flow<List<ScanLogEntity>>

    @Query(
        """
        SELECT * FROM scan_logs
        WHERE ownerUserId = :ownerUserId AND syncState != 'PENDING_DELETE'
        ORDER BY createdAtEpochMs DESC, updatedAtEpochMs DESC, id ASC
        """
    )
    suspend fun getVisibleLogsOnce(ownerUserId: String): List<ScanLogEntity>

    @Query("SELECT * FROM scan_logs WHERE ownerUserId = :ownerUserId AND id = :id LIMIT 1")
    suspend fun getById(ownerUserId: String, id: String): ScanLogEntity?

    @Query("SELECT * FROM scan_logs WHERE ownerUserId = :ownerUserId AND syncState = 'PENDING_UPSERT'")
    suspend fun getPendingUpserts(ownerUserId: String): List<ScanLogEntity>

    @Query("SELECT * FROM scan_logs WHERE ownerUserId = :ownerUserId AND syncState = 'PENDING_DELETE'")
    suspend fun getPendingDeletes(ownerUserId: String): List<ScanLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entity: ScanLogEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(entities: List<ScanLogEntity>)

    @Query(
        """
        UPDATE scan_logs
        SET status = :status,
            threatLevel = :threatLevel,
            roomLocation = :roomLocation,
            notes = :notes,
            updatedAtEpochMs = :updatedAtEpochMs,
            syncState = :syncState
        WHERE ownerUserId = :ownerUserId AND id = :id AND syncState != 'PENDING_DELETE'
        """
    )
    suspend fun updateFields(
        ownerUserId: String,
        id: String,
        status: String,
        threatLevel: String,
        roomLocation: String,
        notes: String,
        updatedAtEpochMs: Long,
        syncState: String
    ): Int

    @Query(
        """
        UPDATE scan_logs
        SET syncState = :syncState, updatedAtEpochMs = :updatedAtEpochMs
        WHERE ownerUserId = :ownerUserId AND id = :id
        """
    )
    suspend fun markSyncState(
        ownerUserId: String,
        id: String,
        syncState: String,
        updatedAtEpochMs: Long
    ): Int

    @Query("DELETE FROM scan_logs WHERE ownerUserId = :ownerUserId AND id = :id")
    suspend fun hardDelete(ownerUserId: String, id: String)

    @Query(
        """
        DELETE FROM scan_logs
        WHERE ownerUserId = :ownerUserId
          AND syncState = 'SYNCED'
          AND id NOT IN (:keepIds)
        """
    )
    suspend fun deleteSyncedLogsNotIn(ownerUserId: String, keepIds: List<String>)

    @Query("DELETE FROM scan_logs WHERE ownerUserId = :ownerUserId AND syncState = 'SYNCED'")
    suspend fun deleteAllSyncedLogs(ownerUserId: String)

    /**
     * Atomically reconciles an authoritative cloud snapshot for [ownerUserId] while protecting
     * offline `PENDING_UPSERT` rows and honoring persistent `PENDING_DELETE` tombstones so
     * deleted logs NEVER resurrect from stale cloud caches or after process restarts.
     */
    @Transaction
    suspend fun reconcileCloudSnapshot(
        ownerUserId: String,
        cloudLogs: List<ScanLogEntity>
    ) {
        val pendingDeletes = getPendingDeletes(ownerUserId).map { it.id }.toSet()
        val pendingUpserts = getPendingUpserts(ownerUserId).map { it.id }.toSet()
        val rawCloudIds = cloudLogs.map { it.id }.toSet()

        // Clean up tombstones that the cloud has already deleted
        for (deletedId in pendingDeletes) {
            if (deletedId !in rawCloudIds) {
                hardDelete(ownerUserId, deletedId)
            }
        }

        // Only upsert cloud entries that aren't locally tombstoned or superseded by a pending local edit
        val toUpsert = cloudLogs
            .filter { it.id !in pendingDeletes && it.id !in pendingUpserts }
            .map { it.copy(ownerUserId = ownerUserId, syncState = SyncStatus.SYNCED) }
        if (toUpsert.isNotEmpty()) {
            upsertAll(toUpsert)
        }

        val keepIds = (toUpsert.map { it.id } + pendingUpserts).distinct()
        if (keepIds.isEmpty()) {
            deleteAllSyncedLogs(ownerUserId)
        } else {
            deleteSyncedLogsNotIn(ownerUserId, keepIds)
        }
    }
}
