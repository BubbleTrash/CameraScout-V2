package com.example.data.local

import kotlinx.coroutines.flow.Flow

class DeviceSignatureRepository(
    private val dao: DeviceSignatureDao
) {
    val allSignatures: Flow<List<DeviceSignatureEntity>> = dao.observeAllSignatures()
    val activeSignatures: Flow<List<DeviceSignatureEntity>> = dao.observeActiveSignatures()

    /**
     * Idempotently pre-populates the bundled 28-device visual & sensor signature catalog into Room
     * without overwriting any user toggles or custom signatures.
     */
    suspend fun ensureSeeded() {
        dao.insertAllIgnoreExisting(DeviceSignatureCatalog.defaultSignatures)
    }

    suspend fun setSignatureActive(id: String, isActive: Boolean) {
        dao.updateActiveState(id, isActive)
    }

    suspend fun setCategoryActive(category: String, isActive: Boolean) {
        dao.updateCategoryActiveState(category, isActive)
    }

    suspend fun addCustomSignature(signature: DeviceSignatureEntity) {
        dao.upsertSignature(signature.copy(isCustomUserEntry = true))
    }

    suspend fun upsertCloudCustomSignatures(signatures: List<DeviceSignatureEntity>) {
        if (signatures.isNotEmpty()) {
            dao.upsertSignatures(signatures.map { it.copy(isCustomUserEntry = true) })
        }
    }

    /**
     * Reconciles the local Room custom signature cache with an authoritative cloud snapshot.
     * Upserts all [cloudSignatures] and prunes any custom local entries missing from the union of
     * [cloudSignatures] and [preserveIds] (e.g., offline-created entries still pending upload).
     */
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
}
