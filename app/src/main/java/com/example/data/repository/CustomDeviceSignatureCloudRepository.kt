package com.example.data.repository

import com.example.data.local.DeviceSignatureEntity
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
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

/**
 * Cloud Firestore synchronization repository for user-authored custom device signatures.
 * Mirrors custom [DeviceSignatureEntity] profiles to `/users/{userId}/custom_device_signatures/{signatureId}`
 * so custom camera/bug profiles survive app reinstalls and phone upgrades.
 */
class CustomDeviceSignatureCloudRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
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

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before syncing custom signatures.")
    }

    override fun observeCustomSignatures(userId: String): Flow<List<DeviceSignatureEntity>> = flow {
        if (userId.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$userId/custom_device_signatures"
        emitAll(
            db.collection("users").document(userId).collection("custom_device_signatures")
                .snapshots()
                .map { snapshot ->
                    snapshot.documents.mapNotNull { doc ->
                        val data = doc.data ?: return@mapNotNull null
                        val name = (data["name"] as? String)?.trim().orEmpty()
                        if (name.isEmpty()) return@mapNotNull null
                        val rawCat = (data["category"] as? String)?.uppercase() ?: "CONSUMER_ELECTRONICS"
                        val rawThreat = (data["threatLevel"] as? String)?.uppercase() ?: "HIGH"
                        val rawGeo = (data["shapeGeometry"] as? String)?.uppercase() ?: "COMPACT_RECT_BLOCK"
                        val aspectMin = ((data["aspectRatioMin"] as? Number)?.toFloat() ?: 0.6f).coerceIn(0.1f, 10f)
                        val aspectMax = ((data["aspectRatioMax"] as? Number)?.toFloat() ?: 1.6f).coerceIn(aspectMin, 10f)
                        val magMin = ((data["expectedMagneticMinUt"] as? Number)?.toFloat() ?: 55f).coerceIn(0f, 5000f)
                        val magMax = ((data["expectedMagneticMaxUt"] as? Number)?.toFloat() ?: 160f).coerceIn(magMin, 5000f)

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
                            isCustomUserEntry = true
                        )
                    }
                }
                .catch { error ->
                    val firestoreError = generateSequence(error) { it.cause }
                        .filterIsInstance<FirebaseFirestoreException>()
                        .firstOrNull()
                    if (firestoreError == null && error is CancellationException) throw error
                    val exceptionToLog = firestoreError ?: (error as? Exception)
                    if (exceptionToLog != null && auth.currentUser?.uid == userId) {
                        handleFirestoreError(exceptionToLog, OperationType.LIST, path)
                    }
                    throw error
                }
        )
    }

    override suspend fun upsertCustomSignature(signature: DeviceSignatureEntity): Result<Unit> {
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return Result.failure(e)
        }
        val safeId = sanitizeDocId(signature.id)
        val docRef = db.collection("users").document(uid)
            .collection("custom_device_signatures").document(safeId)

        val category = signature.category.uppercase().takeIf { it in allowedCategories } ?: "CONSUMER_ELECTRONICS"
        val threatLevel = signature.threatLevel.uppercase().takeIf { it in allowedThreatLevels } ?: "HIGH"
        val shapeGeometry = signature.shapeGeometry.uppercase().takeIf { it in allowedGeometries } ?: "COMPACT_RECT_BLOCK"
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
            val snapshot = docRef.get().await()
            if (snapshot.exists()) {
                docRef.update(mutableFields).await()
            } else {
                val createPayload = mutableFields + mapOf(
                    "userId" to uid,
                    "createdAt" to FieldValue.serverTimestamp()
                )
                docRef.set(createPayload).await()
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
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return Result.failure(e)
        }
        val safeId = sanitizeDocId(signatureId)
        val docRef = db.collection("users").document(uid)
            .collection("custom_device_signatures").document(safeId)
        return try {
            val snapshot = docRef.get().await()
            if (snapshot.exists()) {
                docRef.update(
                    mapOf(
                        "activeInDetector" to isActive,
                        "updatedAt" to FieldValue.serverTimestamp()
                    )
                ).await()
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
        val uid = try {
            requireUserId()
        } catch (e: Exception) {
            return Result.failure(e)
        }
        val safeId = sanitizeDocId(signatureId)
        val docRef = db.collection("users").document(uid)
            .collection("custom_device_signatures").document(safeId)
        return try {
            docRef.delete().await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.DELETE, docRef.path)
            Result.failure(e)
        }
    }

    private fun sanitizeDocId(rawId: String): String {
        val cleaned = rawId.replace(Regex("[^a-zA-Z0-9_\\-]"), "_").take(128)
        return cleaned.ifBlank { "custom_profile" }
    }
}
