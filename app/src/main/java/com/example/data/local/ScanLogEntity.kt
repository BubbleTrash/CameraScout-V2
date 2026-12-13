package com.example.data.local

import androidx.room.Entity
import androidx.room.Index
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel

/**
 * Offline-first Room single source of truth for counter-surveillance scan logs.
 *
 * Scoped strictly by [ownerUserId] (`"local_guest"` vs Firebase UID) with nullable modality-specific
 * telemetry (`peakMagnitudeUt`, `signalStrengthDbm`, `macOrBssid`) and durable [syncState] outbox
 * tombstones (`SYNCED`, `PENDING_UPSERT`, `PENDING_DELETE`).
 */
@Entity(
    tableName = "scan_logs",
    primaryKeys = ["id", "ownerUserId"],
    indices = [Index(value = ["ownerUserId", "syncState", "createdAtEpochMs"])]
)
data class ScanLogEntity(
    val id: String,
    val ownerUserId: String,
    val title: String,
    val detectionType: String,
    val threatLevel: String,
    val status: String,
    val roomLocation: String,
    val sensorSummary: String,
    val aiAnalysis: String,
    val confidenceScore: Long,
    val peakMagnitudeUt: Double?,
    val signalStrengthDbm: Int?,
    val macOrBssid: String?,
    val notes: String,
    val createdAtEpochMs: Long,
    val updatedAtEpochMs: Long,
    val syncState: String = SyncStatus.SYNCED,
    val evidenceImagePath: String? = null
) {
    fun toDomain(): ScanLog = ScanLog.create(
        id = id,
        userId = ownerUserId,
        title = title,
        detectionType = DetectionType.fromCode(detectionType),
        threatLevel = ThreatLevel.fromCode(threatLevel),
        status = ScanLogStatus.fromCode(status),
        roomLocation = roomLocation,
        sensorSummary = sensorSummary,
        aiAnalysis = aiAnalysis,
        confidenceScore = confidenceScore.toInt().coerceIn(0, 100),
        peakMagnitudeUt = peakMagnitudeUt,
        signalStrengthDbm = signalStrengthDbm,
        macOrBssid = macOrBssid,
        notes = notes,
        createdAtEpochMs = createdAtEpochMs,
        updatedAtEpochMs = updatedAtEpochMs,
        evidenceImagePath = evidenceImagePath
    )
}

fun ScanLog.toEntity(
    ownerUserId: String,
    syncState: String = SyncStatus.SYNCED,
    nowEpochMs: Long = System.currentTimeMillis()
): ScanLogEntity {
    val resolvedId = SignatureIdNormalizer.canonicalId(id.takeIf { it.isNotBlank() }, prefix = "log")
    val createdMs = when {
        createdAtEpochMs > 0L -> createdAtEpochMs
        createdAt != null -> createdAt.toDate().time
        else -> nowEpochMs
    }
    val updatedMs = when {
        updatedAtEpochMs > 0L -> updatedAtEpochMs
        updatedAt != null -> updatedAt.toDate().time
        else -> createdMs
    }
    val canonicalType = DetectionType.fromCode(detectionType).name
    val canonicalThreat = ThreatLevel.fromCode(threatLevel).name
    val canonicalStatus = ScanLogStatus.fromCode(status).name

    return ScanLogEntity(
        id = resolvedId,
        ownerUserId = ownerUserId,
        title = title.trim().take(160).ifBlank { "Detected Anomaly" },
        detectionType = canonicalType,
        threatLevel = canonicalThreat,
        status = canonicalStatus,
        roomLocation = roomLocation.trim().take(120).ifBlank { "General Area" },
        sensorSummary = sensorSummary.trim().take(500),
        aiAnalysis = aiAnalysis.trim().take(2500),
        confidenceScore = confidenceScore.coerceIn(0L, 100L),
        peakMagnitudeUt = resolvedPeakMagnitudeUt?.coerceIn(0.0, 100_000.0),
        signalStrengthDbm = resolvedSignalStrengthDbm?.coerceIn(-150, 50),
        macOrBssid = resolvedMacOrBssid?.trim()?.take(100)?.takeIf { it.isNotEmpty() },
        notes = notes.trim().take(2000),
        createdAtEpochMs = createdMs,
        updatedAtEpochMs = updatedMs,
        syncState = syncState,
        evidenceImagePath = evidenceImagePath?.trim()?.takeIf { it.isNotEmpty() }
    )
}
