package com.example.data.local

import com.example.data.auth.SessionState
import kotlinx.coroutines.flow.Flow

class DeviceSignatureRepository(
    private val dao: DeviceSignatureDao
) {
    val allSignatures: Flow<List<DeviceSignatureEntity>> = dao.observeAllSignatures()
    val activeSignatures: Flow<List<DeviceSignatureEntity>> = dao.observeActiveSignatures()

    fun observeAllForOwner(ownerUserId: String): Flow<List<DeviceSignatureEntity>> =
        dao.observeAllForOwner(ownerUserId)

    fun observeActiveForOwner(ownerUserId: String): Flow<List<DeviceSignatureEntity>> =
        dao.observeActiveForOwner(ownerUserId)

    /**
     * Idempotently pre-populates the deduplicated 32-device visual & sensor signature catalog into
     * Room without overwriting any user toggles or custom signatures, and removes the superseded
     * legacy duplicate `elec_indoor_security_cam` row if present from v1 installs.
     */
    suspend fun ensureSeeded() {
        dao.deleteLegacyBuiltInById(LEGACY_DUPLICATE_ID)
        dao.insertAllIgnoreExisting(
            DeviceSignatureCatalog.defaultSignatures.map {
                it.copy(
                    isCustomUserEntry = false,
                    ownerUserId = DeviceSignatureEntity.BUILT_IN_OWNER_ID,
                    syncState = SyncStatus.SYNCED
                )
            }
        )
    }

    suspend fun setSignatureActive(id: String, isActive: Boolean) {
        dao.updateActiveState(id, isActive)
    }

    suspend fun setSignatureActiveForOwner(
        ownerUserId: String,
        id: String,
        isActive: Boolean,
        nowEpochMs: Long = System.currentTimeMillis(),
        markPendingUpsert: Boolean = false
    ) {
        dao.updateActiveStateForOwner(
            id = id,
            ownerUserId = ownerUserId,
            isActive = isActive,
            updatedAtEpochMs = nowEpochMs,
            markPendingUpsert = markPendingUpsert
        )
    }

    suspend fun setCategoryActive(category: String, isActive: Boolean) {
        dao.updateCategoryActiveState(category, isActive)
    }

    suspend fun setCategoryActiveForOwner(
        ownerUserId: String,
        category: String,
        isActive: Boolean,
        nowEpochMs: Long = System.currentTimeMillis(),
        markPendingUpsert: Boolean = false
    ) {
        dao.updateCategoryActiveStateForOwner(
            category = category,
            ownerUserId = ownerUserId,
            isActive = isActive,
            updatedAtEpochMs = nowEpochMs,
            markPendingUpsert = markPendingUpsert
        )
    }

    suspend fun addCustomSignature(
        signature: DeviceSignatureEntity,
        ownerUserId: String = signature.ownerUserId.ifBlank { SessionState.LOCAL_GUEST_OWNER_ID },
        syncState: String = SyncStatus.SYNCED,
        nowEpochMs: Long = System.currentTimeMillis()
    ): DeviceSignatureEntity {
        val canonicalId = SignatureIdNormalizer.canonicalId(signature.id, prefix = "custom")
        val normalized = signature.copy(
            id = canonicalId,
            isCustomUserEntry = true,
            ownerUserId = ownerUserId,
            syncState = syncState,
            updatedAtEpochMs = if (signature.updatedAtEpochMs > 0L) signature.updatedAtEpochMs else nowEpochMs
        )
        dao.upsertSignature(normalized)
        return normalized
    }

    suspend fun upsertCloudCustomSignatures(
        signatures: List<DeviceSignatureEntity>,
        ownerUserId: String = SessionState.LOCAL_GUEST_OWNER_ID
    ) {
        if (signatures.isNotEmpty()) {
            dao.upsertSignatures(
                signatures.map {
                    it.copy(
                        id = SignatureIdNormalizer.canonicalId(it.id, prefix = "custom"),
                        isCustomUserEntry = true,
                        ownerUserId = ownerUserId,
                        syncState = SyncStatus.SYNCED
                    )
                }
            )
        }
    }

    /**
     * Atomically reconciles local custom signatures for [ownerUserId] with an authoritative cloud
     * snapshot inside a single Room `@Transaction`, preserving offline `PENDING_UPSERT` items and
     * honoring `PENDING_DELETE` tombstones across restarts.
     */
    suspend fun reconcileCloudCustomSignaturesForOwner(
        ownerUserId: String,
        cloudSignatures: List<DeviceSignatureEntity>,
        additionalPreserveIds: Set<String> = emptySet()
    ) {
        dao.reconcileCloudCustomSignaturesForOwner(
            ownerUserId = ownerUserId,
            cloudSignatures = cloudSignatures,
            additionalPreserveIds = additionalPreserveIds
        )
    }

    suspend fun reconcileCloudCustomSignatures(
        cloudSignatures: List<DeviceSignatureEntity>,
        preserveIds: Set<String> = emptySet()
    ) {
        if (cloudSignatures.isNotEmpty()) {
            dao.upsertSignatures(cloudSignatures.map { it.copy(isCustomUserEntry = true) })
        }
        val keepIds = (cloudSignatures.map { it.id } + preserveIds).distinct()
        if (keepIds.isEmpty()) {
            dao.deleteAllCustomSignatures()
        } else {
            dao.deleteCustomSignaturesNotIn(keepIds)
        }
    }

    suspend fun getLocalCustomSignatures(): List<DeviceSignatureEntity> =
        dao.getCustomSignaturesOnce()

    suspend fun getLocalCustomSignaturesForOwner(ownerUserId: String): List<DeviceSignatureEntity> =
        dao.getCustomForOwnerOnce(ownerUserId)

    suspend fun getPendingUpsertsForOwner(ownerUserId: String): List<DeviceSignatureEntity> =
        dao.getPendingUpsertsForOwner(ownerUserId)

    suspend fun getPendingDeletesForOwner(ownerUserId: String): List<DeviceSignatureEntity> =
        dao.getPendingDeletesForOwner(ownerUserId)

    suspend fun getByIdForOwner(id: String, ownerUserId: String): DeviceSignatureEntity? =
        dao.getByIdForOwner(id, ownerUserId)

    suspend fun markCustomPendingDelete(
        ownerUserId: String,
        id: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ) {
        dao.markCustomPendingDelete(id, ownerUserId, nowEpochMs)
    }

    suspend fun markCustomSynced(
        ownerUserId: String,
        id: String,
        nowEpochMs: Long = System.currentTimeMillis()
    ) {
        dao.markCustomSynced(id, ownerUserId, nowEpochMs)
    }

    suspend fun hardDeleteCustomForOwner(ownerUserId: String, id: String) {
        dao.hardDeleteCustomForOwner(id, ownerUserId)
    }

    suspend fun deleteCustomSignature(id: String) {
        dao.deleteCustomSignature(id)
    }

    /**
     * Builds a compact, high-signal visual signature reference digest from active Room database
     * entries so Gemini AI Vision can directly match camera frames against what each visible
     * security camera, hidden camera, listening device, and electronic object looks like.
     */
    fun buildVisionPromptCatalogDigest(
        activeProfiles: List<DeviceSignatureEntity>,
        targetFilterFocus: String = "CAMERAS_AND_BUGS_ONLY",
        maxProfiles: Int = 24
    ): String {
        val baseList = if (activeProfiles.isNotEmpty()) activeProfiles else DeviceSignatureCatalog.defaultSignatures
        val prioritized = when (targetFilterFocus) {
            "CAMERAS_AND_BUGS_ONLY", "HIGH_THREAT_ONLY" -> baseList.filter {
                it.category in setOf("SECURITY_CAMERA", "HIDDEN_CAMERA", "LISTENING_DEVICE", "TRACKER_RF_BUG")
            }.ifEmpty { baseList }
            "CONCEALMENT_HOSTS" -> baseList.filter {
                it.category in setOf("SECURITY_CAMERA", "HIDDEN_CAMERA", "LISTENING_DEVICE", "SMART_HOME_SENSOR")
            }.ifEmpty { baseList }
            else -> baseList
        }
        return prioritized
            .take(maxProfiles)
            .joinToString(separator = "\n") { sig ->
                val flags = buildList {
                    if (sig.hasDarkApertureCore) add("DARK_LENS")
                    if (sig.emitsNearIr) add("IR_850/940nm")
                    if (sig.hasRetroReflectiveGlint) add("LENS_GLINT")
                }.joinToString(",")
                "- [${sig.id}] ${sig.name} (${sig.category}): ${sig.cameraAppearance.take(125)} [Cues:$flags]"
            }
    }

    private companion object {
        const val LEGACY_DUPLICATE_ID = "elec_indoor_security_cam"
    }
}
