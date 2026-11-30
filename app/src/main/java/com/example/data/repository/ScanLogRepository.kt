package com.example.data.repository

import android.content.Context
import com.example.R
import com.example.data.model.ScanLog
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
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

class ScanLogRepository(
    private val db: FirebaseFirestore,
    private val auth: FirebaseAuth = Firebase.auth
) {
    constructor(context: Context) : this(
        FirebaseFirestore.getInstance(
            context.applicationContext.getString(R.string.firestore_database_id)
        ),
        Firebase.auth
    )

    private fun requireUserId(): String {
        return auth.currentUser?.uid
            ?: throw IllegalStateException("User must be signed in with Google before accessing Firestore.")
    }

    fun observeScanLogs(userId: String = requireUserId()): Flow<List<ScanLog>> = flow {
        val path = "users/$userId/scan_logs"
        emitAll(
            db.collection("users").document(userId).collection("scan_logs")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .snapshots()
                .map { snapshot ->
                    snapshot.toObjects(
                        ScanLog::class.java,
                        DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
                    )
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

    suspend fun getScanLogs(userId: String = requireUserId()): Result<List<ScanLog>> {
        val path = "users/$userId/scan_logs"
        return try {
            val snapshot = db.collection("users").document(userId).collection("scan_logs")
                .orderBy("createdAt", Query.Direction.DESCENDING)
                .get()
                .await()
            val items = snapshot.toObjects(
                ScanLog::class.java,
                DocumentSnapshot.ServerTimestampBehavior.ESTIMATE
            )
            Result.success(items)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.LIST, path)
            Result.failure(e)
        }
    }

    suspend fun getScanLogById(targetUserId: String, logId: String): Result<ScanLog?> {
        val path = "users/$targetUserId/scan_logs/$logId"
        return try {
            val doc = db.collection("users").document(targetUserId)
                .collection("scan_logs").document(logId)
                .get()
                .await()
            Result.success(doc.toObject(ScanLog::class.java, DocumentSnapshot.ServerTimestampBehavior.ESTIMATE))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.GET, path)
            throw e
        }
    }

    suspend fun createScanLog(log: ScanLog): Result<String> {
        val uid = requireUserId()
        val docRef = db.collection("users").document(uid).collection("scan_logs").document()
        val payload = mapOf(
            "userId" to uid,
            "title" to log.title.take(160).ifBlank { "Detected Anomaly" },
            "detectionType" to log.detectionType,
            "threatLevel" to log.threatLevel,
            "status" to log.status,
            "roomLocation" to log.roomLocation.take(120).ifBlank { "General Area" },
            "sensorSummary" to log.sensorSummary.take(500),
            "aiAnalysis" to log.aiAnalysis.take(2500),
            "confidenceScore" to log.confidenceScore.coerceIn(0L, 100L),
            "peakMagnitudeUt" to log.peakMagnitudeUt.coerceIn(0.0, 100000.0),
            "signalStrengthDbm" to log.signalStrengthDbm.coerceIn(-150L, 50L),
            "macOrBssid" to log.macOrBssid.take(100),
            "notes" to log.notes.take(2000),
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        return try {
            docRef.set(payload).await()
            Result.success(docRef.id)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.CREATE, docRef.path)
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
        val uid = requireUserId()
        val docRef = db.collection("users").document(uid).collection("scan_logs").document(logId)
        val updates = mapOf(
            "status" to status,
            "threatLevel" to threatLevel,
            "roomLocation" to roomLocation.take(120).ifBlank { "General Area" },
            "notes" to notes.take(2000),
            "updatedAt" to FieldValue.serverTimestamp()
        )
        return try {
            docRef.update(updates).await()
            Result.success(Unit)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            handleFirestoreError(e, OperationType.UPDATE, docRef.path)
            Result.failure(e)
        }
    }

    suspend fun deleteScanLog(logId: String): Result<Unit> {
        val uid = requireUserId()
        val docRef = db.collection("users").document(uid).collection("scan_logs").document(logId)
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
}
