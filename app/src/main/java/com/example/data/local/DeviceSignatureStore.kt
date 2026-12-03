package com.example.data.local

import com.example.data.repository.SignatureSyncUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

/**
 * Multi-tenant, offline-first signature vault contract defined by PROJECT.md.
 */
interface DeviceSignatureStore {
    fun observeAll(ownerUserId: String): Flow<List<DeviceSignatureEntity>>
    fun observeActive(ownerUserId: String): Flow<List<DeviceSignatureEntity>>
    suspend fun seedBuiltInCatalogIfNeeded()
    suspend fun upsertCustom(ownerUserId: String, entity: DeviceSignatureEntity): Result<Unit>
    suspend fun toggleActive(ownerUserId: String, signatureId: String, isActive: Boolean): Result<Unit>
    suspend fun bulkSetCategoryActive(
        ownerUserId: String,
        category: DeviceSignatureCategory,
        isActive: Boolean
    ): Result<Unit>
    suspend fun deleteCustom(ownerUserId: String, signatureId: String): Result<Unit>
    val syncState: StateFlow<SignatureSyncUiState>
    suspend fun retrySync(ownerUserId: String)
}
