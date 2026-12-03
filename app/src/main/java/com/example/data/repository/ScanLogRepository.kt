package com.example.data.repository

import android.content.Context
import com.example.core.firebase.FirebaseBootstrap
import com.example.data.local.SignatureIdNormalizer
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import com.google.firebase.firestore.Query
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
 * Firestore cloud adapter for owner-scoped `/users/{userId}/scan_logs` records.
 *
 * All writes normalize [DetectionType], [ThreatLevel], and [ScanLogStatus] to canonical enums,
 * preserve `null` for unmeasured modality telemetry (`peakMagnitudeUt`, `signalStrengthDbm`,
 * `macOrBssid`), bound operations with timeouts so offline devices never hang, and return safe
 * [Result] failures instead of throwing uncaught exceptions.
 */
class ScanLogRepository(
    private val db: FirebaseFirestore?,
    private val auth: FirebaseAuth? = FirebaseBootstrap.safeAuth(),
    private val operationTimeoutMs: Long = 4_000L
) : ScanLogCloudSyncPort {

    constructor(context: Context) : this(
        db = FirebaseBootstrap.safeFirestore(context),
        auth = FirebaseBootstrap.safeAuth()
    )

    private fun currentSignedInUidOrNull(): String? = auth?.currentUser?.uid?.takeIf { it.isNotBlank() }

    private fun requireDbAndUid(expectedUserId: String? = null): Result<Pair<FirebaseFirestore, String>> {
        val firestore = db
            ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable in offline mode."))
        val uid = currentSignedInUidOrNull()
            ?: return Result.failure(IllegalStateException("User must be signed in with Google before accessing Firestore."))
        if (expectedUserId != null && expectedUserId != uid) {
            return Result.failure(IllegalStateException("Authenticated user does not match target ownerId."))
        }
        return Result.success(firestore to uid)
    }

    override fun observeScanLogs(userId: String): Flow<List<ScanLog>> = flow {
        val firestore = db
        if (firestore == null || userId.isBlank()) {
            emit(emptyList())
            return@flow
        }
        val path = "users/$userId/scan_logs"
        emitAll(
            firestore.collection("users").document(userId).collection("scan_logs")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.documents.mapNotNull { doc -> documentToScanLog(doc) }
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

    fun observeScanLogs(): Flow<List<ScanLog>> {
        val uid = currentSignedInUidOrNull() ?: return flow { emit(emptyList()) }
        return observeScanLogs(uid)
    }

    suspend fun getScanLogs(userId: String = currentSignedInUidOrNull().orEmpty()): Result<List<ScanLog>> {
        val firestore = db
            ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable in offline mode."))
        if (userId.isBlank()) {
            return Result.failure(IllegalStateException("User must be signed in before reading cloud scan logs."))
        }
        val path = "users/$userId/scan_logs"
        return try {
            val snapshot = withTimeout(operationTimeoutMs) {
                firestore.collection("users").document(userId).collection("scan_logs")
                    .orderBy("createdAt", Query.Direction.DESCENDING)
                    .get()
                    .await()
            }
            val items = snapshot.documents.mapNotNull { doc -> documentToScanLog(doc) }
            Result.success(items)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun getScanLogById(targetUserId: String, logId: String): Result<ScanLog?> {
        val firestore = db
            ?: return Result.failure(IllegalStateException("Cloud Firestore is unavailable in offline mode."))
        val path = "users/$targetUserId/scan_logs/$logId"
        return try {
            val doc = withTimeout(operationTimeoutMs) {
                firestore.collection("users").document(targetUserId)
                    .collection("scan_logs").document(logId)
                    .get()
                    .await()
            }
            Result.success(if (doc.exists()) documentToScanLog(doc) else null)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            Result.failure(e)
        }
    }

    suspend fun createScanLog(log: ScanLog): Result<String> {
        val (firestore, uid) = requireDbAndUid().getOrElse { return Result.failure(it) }
        val docRef = if (log.id.isNotBlank()) {
            val safeId = SignatureIdNormalizer.canonicalId(log.id, prefix = "log")
            firestore.collection("users").document(uid).collection("scan_logs").document(safeId)
        } else {
            firestore.collection("users").document(uid).collection("scan_logs").document()
        }
        val payload = buildCreatePayload(uid, log)
        return try {
            withTimeout(operationTimeoutMs) {
                docRef.set(payload).await()
            }
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
            Result.failure(e)
        }
    }

    override suspend fun upsertScanLog(userId: String, log: ScanLog): Result<Unit> {
        val (firestore, uid) = requireDbAndUid(userId).getOrElse { return Result.failure(it) }
        val safeId = SignatureIdNormalizer.canonicalId(log.id, prefix = "log")
        val docRef = firestore.collection("users").document(uid).collection("scan_logs").document(safeId)
        val mutableUpdate = mapOf(
            "title" to log.title.trim().take(160).ifBlank { "Detected Anomaly" },
            "threatLevel" to ThreatLevel.fromCode(log.threatLevel).name,
            "status" to ScanLogStatus.fromCode(log.status).name,
            "roomLocation" to log.roomLocation.trim().take(120).ifBlank { "General Area" },
            "notes" to log.notes.trim().take(2000),
            "aiAnalysis" to log.aiAnalysis.trim().take(2500),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        return try {
            withTimeout(operationTimeoutMs) {
                try {
                    docRef.update(mutableUpdate).await()
                } catch (e: FirebaseFirestoreException) {
                    if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                        docRef.set(buildCreatePayload(uid, log)).await()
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

    override suspend fun updateScanLogFields(
        userId: String,
        logId: String,
        status: ScanLogStatus,
        threatLevel: ThreatLevel,
        roomLocation: String,
        notes: String
    ): Result<Unit> {
        val (firestore, uid) = requireDbAndUid(userId).getOrElse { return Result.failure(it) }
        val safeId = SignatureIdNormalizer.canonicalId(logId, prefix = "log")
        val docRef = firestore.collection("users").document(uid).collection("scan_logs").document(safeId)
        val updates = mapOf(
            "status" to status.name,
            "threatLevel" to threatLevel.name,
            "roomLocation" to roomLocation.trim().take(120).ifBlank { "General Area" },
            "notes" to notes.trim().take(2000),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        return try {
            withTimeout(operationTimeoutMs) {
                docRef.update(updates).await()
            }
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun updateScanLogStatusAndNotes(
        logId: String,
        status: String,
        threatLevel: String,
        roomLocation: String,
        notes: String
    ): Result<Unit> {
        val uid = currentSignedInUidOrNull()
            ?: return Result.failure(IllegalStateException("User must be signed in before updating cloud scan logs."))
        return updateScanLogFields(
            userId = uid,
            logId = logId,
            status = ScanLogStatus.fromCode(status),
            threatLevel = ThreatLevel.fromCode(threatLevel),
            roomLocation = roomLocation,
            notes = notes
        )
    }

    override suspend fun deleteScanLog(userId: String, logId: String): Result<Unit> {
        val (firestore, uid) = requireDbAndUid(userId).getOrElse { return Result.failure(it) }
        val safeId = SignatureIdNormalizer.canonicalId(logId, prefix = "log")
        val docRef = firestore.collection("users").document(uid).collection("scan_logs").document(safeId)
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

    suspend fun deleteScanLog(logId: String): Result<Unit> {
        val uid = currentSignedInUidOrNull()
            ?: return Result.failure(IllegalStateException("User must be signed in before deleting cloud scan logs."))
        return deleteScanLog(uid, logId)
    }

    private fun buildCreatePayload(uid: String, log: ScanLog): Map<String, Any?> {
        val canonicalType = DetectionType.fromCode(log.detectionType).name
        val canonicalThreat = ThreatLevel.fromCode(log.threatLevel).name
        val canonicalStatus = ScanLogStatus.fromCode(log.status).name
        return hashMapOf(
            "userId" to uid,
            "title" to log.title.trim().take(160).ifBlank { "Detected Anomaly" },
            "detectionType" to canonicalType,
            "threatLevel" to canonicalThreat,
            "status" to canonicalStatus,
            "roomLocation" to log.roomLocation.trim().take(120).ifBlank { "General Area" },
            "sensorSummary" to log.sensorSummary.trim().take(500),
            "aiAnalysis" to log.aiAnalysis.trim().take(2500),
            "confidenceScore" to log.confidenceScore.coerceIn(0L, 100L),
            "peakMagnitudeUt" to log.resolvedPeakMagnitudeUt?.coerceIn(0.0, 100_000.0),
            "signalStrengthDbm" to log.resolvedSignalStrengthDbm?.coerceIn(-150, 50),
            "macOrBssid" to log.resolvedMacOrBssid?.trim()?.take(100),
            "notes" to log.notes.trim().take(2000),
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    private fun documentToScanLog(doc: DocumentSnapshot): ScanLog? {
        val data = doc.data ?: return null
        val createdTs = doc.getTimestamp("createdAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        val updatedTs = doc.getTimestamp("updatedAt", DocumentSnapshot.ServerTimestampBehavior.ESTIMATE)
        val peakMag = (data["peakMagnitudeUt"] as? Number)?.toDouble()
        val signalDbm = (data["signalStrengthDbm"] as? Number)?.toInt()
        val mac = (data["macOrBssid"] as? String)?.trim()?.takeIf { it.isNotEmpty() }
        return ScanLog.create(
            id = doc.id,
            userId = (data["userId"] as? String).orEmpty(),
            title = (data["title"] as? String).orEmpty().ifBlank { "Detected Anomaly" },
            detectionType = DetectionType.fromCode(data["detectionType"] as? String),
            threatLevel = ThreatLevel.fromCode(data["threatLevel"] as? String),
            status = ScanLogStatus.fromCode(data["status"] as? String),
            roomLocation = (data["roomLocation"] as? String).orEmpty().ifBlank { "General Area" },
            sensorSummary = (data["sensorSummary"] as? String).orEmpty(),
            aiAnalysis = (data["aiAnalysis"] as? String).orEmpty(),
            confidenceScore = ((data["confidenceScore"] as? Number)?.toInt() ?: 80).coerceIn(0, 100),
            peakMagnitudeUt = peakMag,
            signalStrengthDbm = signalDbm,
            macOrBssid = mac,
            notes = (data["notes"] as? String).orEmpty(),
            createdAtEpochMs = createdTs?.toDate()?.time ?: 0L,
            updatedAtEpochMs = updatedTs?.toDate()?.time ?: createdTs?.toDate()?.time ?: 0L
        ).copy(
            createdAt = createdTs,
            updatedAt = updatedTs
        )
    }
}
