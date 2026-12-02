package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import com.example.data.auth.SessionState
import kotlinx.coroutines.flow.Flow

@Dao
interface DeviceSignatureDao {

    // -------------------------------------------------------------------------
    // Owner-scoped V2 queries (strict multi-tenant isolation + tombstone hiding)
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT * FROM device_signatures
        WHERE ((isCustomUserEntry = 0 AND ownerUserId = '') OR (isCustomUserEntry = 1 AND ownerUserId = :ownerUserId))
          AND syncState != 'PENDING_DELETE'
        ORDER BY
            CASE category
                WHEN 'SECURITY_CAMERA' THEN 1
                WHEN 'HIDDEN_CAMERA' THEN 2
                WHEN 'LISTENING_DEVICE' THEN 3
                WHEN 'TRACKER_RF_BUG' THEN 4
                WHEN 'SMART_HOME_SENSOR' THEN 5
                WHEN 'NETWORK_INFRASTRUCTURE' THEN 6
                ELSE 7
            END,
            name ASC
        """
    )
    fun observeAllForOwner(ownerUserId: String): Flow<List<DeviceSignatureEntity>>

    @Query(
        """
        SELECT * FROM device_signatures
        WHERE ((isCustomUserEntry = 0 AND ownerUserId = '') OR (isCustomUserEntry = 1 AND ownerUserId = :ownerUserId))
          AND syncState != 'PENDING_DELETE'
          AND isActiveInDetector = 1
        ORDER BY name ASC
        """
    )
    fun observeActiveForOwner(ownerUserId: String): Flow<List<DeviceSignatureEntity>>

    @Query(
        """
        SELECT * FROM device_signatures
        WHERE isCustomUserEntry = 1 AND ownerUserId = :ownerUserId AND syncState != 'PENDING_DELETE'
        ORDER BY name ASC
        """
    )
    suspend fun getCustomForOwnerOnce(ownerUserId: String): List<DeviceSignatureEntity>

    @Query(
        """
        SELECT * FROM device_signatures
        WHERE isCustomUserEntry = 1 AND ownerUserId = :ownerUserId AND syncState = 'PENDING_UPSERT'
        """
    )
    suspend fun getPendingUpsertsForOwner(ownerUserId: String): List<DeviceSignatureEntity>

    @Query(
        """
        SELECT * FROM device_signatures
        WHERE isCustomUserEntry = 1 AND ownerUserId = :ownerUserId AND syncState = 'PENDING_DELETE'
        """
    )
    suspend fun getPendingDeletesForOwner(ownerUserId: String): List<DeviceSignatureEntity>

    @Query(
        """
        SELECT * FROM device_signatures
        WHERE id = :id AND ((isCustomUserEntry = 0 AND ownerUserId = '') OR (isCustomUserEntry = 1 AND ownerUserId = :ownerUserId))
        LIMIT 1
        """
    )
    suspend fun getByIdForOwner(id: String, ownerUserId: String): DeviceSignatureEntity?

    @Query(
        """
        UPDATE device_signatures
        SET isActiveInDetector = :isActive,
            updatedAtEpochMs = :updatedAtEpochMs,
            syncState = CASE
                WHEN isCustomUserEntry = 1 AND :markPendingUpsert = 1 THEN 'PENDING_UPSERT'
                ELSE syncState
            END
        WHERE id = :id
          AND ((isCustomUserEntry = 0 AND ownerUserId = '') OR (isCustomUserEntry = 1 AND ownerUserId = :ownerUserId))
          AND syncState != 'PENDING_DELETE'
        """
    )
    suspend fun updateActiveStateForOwner(
        id: String,
        ownerUserId: String,
        isActive: Boolean,
        updatedAtEpochMs: Long = System.currentTimeMillis(),
        markPendingUpsert: Boolean = false
    )

    @Query(
        """
        UPDATE device_signatures
        SET isActiveInDetector = :isActive,
            updatedAtEpochMs = :updatedAtEpochMs,
            syncState = CASE
                WHEN isCustomUserEntry = 1 AND :markPendingUpsert = 1 THEN 'PENDING_UPSERT'
                ELSE syncState
            END
        WHERE category = :category
          AND ((isCustomUserEntry = 0 AND ownerUserId = '') OR (isCustomUserEntry = 1 AND ownerUserId = :ownerUserId))
          AND syncState != 'PENDING_DELETE'
        """
    )
    suspend fun updateCategoryActiveStateForOwner(
        category: String,
        ownerUserId: String,
        isActive: Boolean,
        updatedAtEpochMs: Long = System.currentTimeMillis(),
        markPendingUpsert: Boolean = false
    )

    @Query(
        """
        UPDATE device_signatures
        SET syncState = 'PENDING_DELETE', updatedAtEpochMs = :updatedAtEpochMs
        WHERE id = :id AND ownerUserId = :ownerUserId AND isCustomUserEntry = 1
        """
    )
    suspend fun markCustomPendingDelete(
        id: String,
        ownerUserId: String,
        updatedAtEpochMs: Long = System.currentTimeMillis()
    ): Int

    @Query(
        """
        UPDATE device_signatures
        SET syncState = 'SYNCED', updatedAtEpochMs = :updatedAtEpochMs
        WHERE id = :id AND ownerUserId = :ownerUserId AND isCustomUserEntry = 1
        """
    )
    suspend fun markCustomSynced(
        id: String,
        ownerUserId: String,
        updatedAtEpochMs: Long = System.currentTimeMillis()
    ): Int

    @Query("DELETE FROM device_signatures WHERE id = :id AND ownerUserId = :ownerUserId AND isCustomUserEntry = 1")
    suspend fun hardDeleteCustomForOwner(id: String, ownerUserId: String)

    @Query(
        """
        DELETE FROM device_signatures
        WHERE isCustomUserEntry = 1
          AND ownerUserId = :ownerUserId
          AND syncState = 'SYNCED'
          AND id NOT IN (:keepIds)
        """
    )
    suspend fun deleteSyncedCustomForOwnerNotIn(ownerUserId: String, keepIds: List<String>)

    @Query(
        """
        DELETE FROM device_signatures
        WHERE isCustomUserEntry = 1
          AND ownerUserId = :ownerUserId
          AND syncState = 'SYNCED'
        """
    )
    suspend fun deleteAllSyncedCustomForOwner(ownerUserId: String)

    @Query("DELETE FROM device_signatures WHERE id = :id AND ownerUserId = '' AND isCustomUserEntry = 0")
    suspend fun deleteLegacyBuiltInById(id: String)

    /**
     * Atomically reconciles an authoritative cloud snapshot for [ownerUserId] in a single Room
     * transaction, protecting local `PENDING_UPSERT` edits and `PENDING_DELETE` tombstones while
     * never touching any other user's custom rows.
     */
    @Transaction
    suspend fun reconcileCloudCustomSignaturesForOwner(
        ownerUserId: String,
        cloudSignatures: List<DeviceSignatureEntity>,
        additionalPreserveIds: Set<String> = emptySet()
    ) {
        val pendingDeletes = getPendingDeletesForOwner(ownerUserId).map { it.id }.toSet()
        val pendingUpserts = getPendingUpsertsForOwner(ownerUserId).map { it.id }.toSet() + additionalPreserveIds
        val rawCloudIds = cloudSignatures.map { it.id }.toSet()

        // Remove tombstones that cloud has already deleted
        for (deletedId in pendingDeletes) {
            if (deletedId !in rawCloudIds) {
                hardDeleteCustomForOwner(deletedId, ownerUserId)
            }
        }

        // Upsert cloud items not locally tombstoned or awaiting local upload
        val toUpsert = cloudSignatures
            .filter { it.id !in pendingDeletes && it.id !in pendingUpserts }
            .map {
                it.copy(
                    isCustomUserEntry = true,
                    ownerUserId = ownerUserId,
                    syncState = SyncStatus.SYNCED
                )
            }
        if (toUpsert.isNotEmpty()) {
            upsertSignatures(toUpsert)
        }

        val keepIds = (toUpsert.map { it.id } + pendingUpserts).distinct()
        if (keepIds.isEmpty()) {
            deleteAllSyncedCustomForOwner(ownerUserId)
        } else {
            deleteSyncedCustomForOwnerNotIn(ownerUserId, keepIds)
        }
    }

    // -------------------------------------------------------------------------
    // Shared write & legacy-compatible methods (kept compiling for M1-M4 callers)
    // -------------------------------------------------------------------------

    @Query(
        """
        SELECT * FROM device_signatures
        WHERE syncState != 'PENDING_DELETE'
        ORDER BY
            CASE category
                WHEN 'SECURITY_CAMERA' THEN 1
                WHEN 'HIDDEN_CAMERA' THEN 2
                WHEN 'LISTENING_DEVICE' THEN 3
                WHEN 'TRACKER_RF_BUG' THEN 4
                WHEN 'SMART_HOME_SENSOR' THEN 5
                WHEN 'NETWORK_INFRASTRUCTURE' THEN 6
                ELSE 7
            END,
            name ASC
        """
    )
    fun observeAllSignatures(): Flow<List<DeviceSignatureEntity>>

    @Query("SELECT * FROM device_signatures WHERE isActiveInDetector = 1 AND syncState != 'PENDING_DELETE' ORDER BY name ASC")
    fun observeActiveSignatures(): Flow<List<DeviceSignatureEntity>>

    @Query("SELECT COUNT(*) FROM device_signatures")
    suspend fun getCount(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnoreExisting(items: List<DeviceSignatureEntity>)

    @Query("SELECT * FROM device_signatures WHERE isCustomUserEntry = 1 AND syncState != 'PENDING_DELETE'")
    suspend fun getCustomSignaturesOnce(): List<DeviceSignatureEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSignature(item: DeviceSignatureEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertSignatures(items: List<DeviceSignatureEntity>)

    @Query("UPDATE device_signatures SET isActiveInDetector = :isActive WHERE id = :id")
    suspend fun updateActiveState(id: String, isActive: Boolean)

    @Query("UPDATE device_signatures SET isActiveInDetector = :isActive WHERE category = :category")
    suspend fun updateCategoryActiveState(category: String, isActive: Boolean)

    @Query("DELETE FROM device_signatures WHERE id = :id AND isCustomUserEntry = 1")
    suspend fun deleteCustomSignature(id: String)

    @Query("DELETE FROM device_signatures WHERE isCustomUserEntry = 1 AND id NOT IN (:keepIds)")
    suspend fun deleteCustomSignaturesNotIn(keepIds: List<String>)

    @Query("DELETE FROM device_signatures WHERE isCustomUserEntry = 1")
    suspend fun deleteAllCustomSignatures()

    companion object {
        const val DEFAULT_GUEST_OWNER: String = SessionState.LOCAL_GUEST_OWNER_ID
    }
}
