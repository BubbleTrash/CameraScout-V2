package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DeviceSignatureDao {

    @Query(
        """
        SELECT * FROM device_signatures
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

    @Query("SELECT * FROM device_signatures WHERE isActiveInDetector = 1 ORDER BY name ASC")
    fun observeActiveSignatures(): Flow<List<DeviceSignatureEntity>>

    @Query("SELECT COUNT(*) FROM device_signatures")
    suspend fun getCount(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAllIgnoreExisting(items: List<DeviceSignatureEntity>)

    @Query("SELECT * FROM device_signatures WHERE isCustomUserEntry = 1")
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
}
