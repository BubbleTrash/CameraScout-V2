package com.example.data.repository

import com.example.core.firebase.FirebaseBootstrap
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.SignatureIdNormalizer
import com.example.data.local.SyncStatus
import com.example.util.uppercaseUs
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.snapshots
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeout

/**
 * Cloud Firestore synchronization repository for user-authored custom device signatures.
 * Mirrors custom [DeviceSignatureEntity] profiles to `/users/{userId}/custom_device_signatures/{signatureId}`
 * with owner-scoped isolation, canonical IDs, `Locale.US` normalization, and bounded write timeouts.
 */
class CustomDeviceSignatureCloudRepository(
    private val db: FirebaseFirestore?,
    private val auth: FirebaseAuth? = FirebaseBootstrap.safeAuth(),
    private val operationTimeoutMs: Long = 4_000L
) : CustomSignatureCloudSyncPort {
    private val allowedCategories = setOf(
        "SECURITY_CAMERA",
        "HIDDEN_CAMERA",
        "LISTENING_DEVICE",
        "TRACKER_RF_BUG",
        "CONSUMER_ELECTRONICS",
        "NETWORK_INFRASTRUCTURE",
        "SMART_HOME_SENSOR"
    )

    private val allowedThreatLevels = setOf("LOW", "MEDIUM", "HIGH", "CRITICAL")

    private val allowedGeometries = setOf(
        "CIRCULAR_APERTURE_DOME",
        "COMPACT_RECT_BLOCK",
        "WIDE_GRILLE_HOUSING",
        "VERTICAL_WALL_PLATE"
    )

    private fun requireDbAndUid(): Result<Pair<FirebaseFirestore, String>> {
        val firestore = db
            ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable in offline mode."))
        val uid = auth?.currentUser?.uid?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("User must be signed in with Google before syncing custom signatures."))
        return Result.success(firestore to uid)
    }

    override fun observeCustomSignatures(userId: String): Flow<List<DeviceSignatureEntity>> = flow {
        val firestore = db
        if (firestore == null || userId.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$userId/custom_device_signatures"
        emitAll(
            firestore.collection("users").document(userId).collection("custom_device_signatures")
                .snapshots()
                .map { snapshot ->
                    snapshot.documents.mapNotNull { doc ->
                        val data = doc.data ?: return@mapNotNull null
                        val name = (data["name"] as? String)?.trim().orEmpty()
                        if (name.isEmpty()) return@mapNotNull null
                        val rawCat = (data["category"] as? String)?.trim()?.uppercaseUs() ?: "CONSUMER_ELECTRONICS"
                        val rawThreat = (data["threatLevel"] as? String)?.trim()?.uppercaseUs() ?: "HIGH"
                        val rawGeo = (data["shapeGeometry"] as? String)?.trim()?.uppercaseUs() ?: "COMPACT_RECT_BLOCK"
                        val aspectMin = ((data["aspectRatioMin"] as? Number)?.toFloat() ?: 0.6f).coerceIn(0.1f, 10f)
                        val aspectMax = ((data["aspectRatioMax"] as? Number)?.toFloat() ?: 1.6f).coerceIn(aspectMin, 10f)
                        val magMin = ((data["expectedMagneticMinUt"] as? Number)?.toFloat() ?: 55f).coerceIn(0f, 5000f)
                        val magMax = ((data["expectedMagneticMaxUt"] as? Number)?.toFloat() ?: 160f).coerceIn(magMin, 5000f)
                        val updatedMs = doc.getTimestamp("updatedAt")?.toDate()?.time ?: 0L

                        DeviceSignatureEntity(
                            id = doc.id,
                            name = name.take(120),
                            category = if (rawCat in allowedCategories) rawCat else "CONSUMER_ELECTRONICS",
                            threatLevel = if (rawThreat in allowedThreatLevels) rawThreat else "HIGH",
                            cameraAppearance = (data["cameraAppearance"] as? String)?.take(800)
                                .orEmpty()
                                .ifBlank { "Custom electronic or covert surveillance profile synced from Cloud Dossier." },
                            irCameraLook = (data["irCameraLook"] as? String)?.take(400).orEmpty(),
                            glintCameraLook = (data["glintCameraLook"] as? String)?.take(400).orEmpty(),
                            shapeGeometry = if (rawGeo in allowedGeometries) rawGeo else "COMPACT_RECT_BLOCK",
                            aspectRatioMin = aspectMin,
                            aspectRatioMax = aspectMax,
                            hasDarkApertureCore = data["hasDarkApertureCore"] as? Boolean ?: true,
                            emitsNearIr = data["emitsNearIr"] as? Boolean ?: false,
                            hasRetroReflectiveGlint = data["hasRetroReflectiveGlint"] as? Boolean ?: false,
                            expectedMagneticMinUt = magMin,
                            expectedMagneticMaxUt = magMax,
                            acRippleExpected = data["acRippleExpected"] as? Boolean ?: true,
                            wirelessSignatureHint = (data["wirelessSignatureHint"] as? String)?.take(400).orEmpty(),
                            commonConcealmentHosts = (data["commonConcealmentHosts"] as? String)?.take(400).orEmpty(),
                            inspectionChecklist = (data["inspectionChecklist"] as? String)?.take(800).orEmpty(),
                            isActiveInDetector = data["activeInDetector"] as? Boolean ?: true,
                            isCustomUserEntry = true,
                            ownerUserId = userId,
                            syncState = SyncStatus.SYNCED,
                            updatedAtEpochMs = updatedMs
                        )
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth?.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    override suspend fun upsertCustomSignature(signature: DeviceSignatureEntity): Result<Unit> {
        val (firestore, uid) = requireDbAndUid().getOrElse { return Result.failure(it) }
        val safeId = SignatureIdNormalizer.canonicalId(signature.id, prefix = "custom")
        val docRef = firestore.collection("users").document(uid)
            .collection("custom_device_signatures").document(safeId)

        val category = signature.category.trim().uppercaseUs().takeIf { it in allowedCategories }
            ?: "CONSUMER_ELECTRONICS"
        val threatLevel = signature.threatLevel.trim().uppercaseUs().takeIf { it in allowedThreatLevels }
            ?: "HIGH"
        val shapeGeometry = signature.shapeGeometry.trim().uppercaseUs().takeIf { it in allowedGeometries }
            ?: "COMPACT_RECT_BLOCK"
        val aspectMin = signature.aspectRatioMin.toDouble().coerceIn(0.1, 10.0)
        val aspectMax = signature.aspectRatioMax.toDouble().coerceIn(aspectMin, 10.0)
        val magMin = signature.expectedMagneticMinUt.toDouble().coerceIn(0.0, 5000.0)
        val magMax = signature.expectedMagneticMaxUt.toDouble().coerceIn(magMin, 5000.0)

        val mutableFields = mapOf(
            "name" to signature.name.trim().take(120).ifBlank { "Custom Profile" },
            "category" to category,
            "threatLevel" to threatLevel,
            "cameraAppearance" to signature.cameraAppearance.trim().take(800)
                .ifBlank { "Custom electronic or covert surveillance profile." },
            "irCameraLook" to signature.irCameraLook.trim().take(400),
            "glintCameraLook" to signature.glintCameraLook.trim().take(400),
            "shapeGeometry" to shapeGeometry,
            "aspectRatioMin" to aspectMin,
            "aspectRatioMax" to aspectMax,
            "hasDarkApertureCore" to signature.hasDarkApertureCore,
            "emitsNearIr" to signature.emitsNearIr,
            "hasRetroReflectiveGlint" to signature.hasRetroReflectiveGlint,
            "expectedMagneticMinUt" to magMin,
            "expectedMagneticMaxUt" to magMax,
            "acRippleExpected" to signature.acRippleExpected,
            "wirelessSignatureHint" to signature.wirelessSignatureHint.trim().take(400),
            "commonConcealmentHosts" to signature.commonConcealmentHosts.trim().take(400),
            "inspectionChecklist" to signature.inspectionChecklist.trim().take(800),
            "activeInDetector" to signature.isActiveInDetector,
            "updatedAt" to FieldValue.serverTimestamp()
        )

        return try {
            withTimeout(operationTimeoutMs) {
                try {
                    docRef.update(mutableFields).await()
                } catch (e: FirebaseFirestoreException) {
                    if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                        val createPayload = mutableFields + mapOf(
                            "userId" to uid,
                            "createdAt" to FieldValue.serverTimestamp()
                        )
                        docRef.set(createPayload).await()
                    } else {
                        throw e
                    }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.WRITE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun updateCustomSignatureActiveState(signatureId: String, isActive: Boolean): Result<Unit> {
        val (firestore, uid) = requireDbAndUid().getOrElse { return Result.failure(it) }
        val safeId = SignatureIdNormalizer.canonicalId(signatureId, prefix = "custom")
        val docRef = firestore.collection("users").document(uid)
            .collection("custom_device_signatures").document(safeId)
        return try {
            withTimeout(operationTimeoutMs) {
                try {
                    docRef.update(
                        mapOf(
                            "activeInDetector" to isActive,
                            "updatedAt" to FieldValue.serverTimestamp()
                        )
                    ).await()
                } catch (e: FirebaseFirestoreException) {
                    if (e.code != FirebaseFirestoreException.Code.NOT_FOUND) {
                        throw e
                    }
                }
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun deleteCustomSignature(signatureId: String): Result<Unit> {
        val (firestore, uid) = requireDbAndUid().getOrElse { return Result.failure(it) }
        val safeId = SignatureIdNormalizer.canonicalId(signatureId, prefix = "custom")
        val docRef = firestore.collection("users").document(uid)
            .collection("custom_device_signatures").document(safeId)
        return try {
            withTimeout(operationTimeoutMs) {
                docRef.delete().await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }
}
