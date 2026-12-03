package com.example.data.local

import androidx.room.Entity
import androidx.room.Index

/**
 * Room Entity storing how an electronic object, covert camera, or listening device looks to a
 * smartphone camera (optical silhouette, aperture/pinhole cues, near-IR glow, flashlight lens
 * glint) plus its correlated electromagnetic (magnetometer µT / AC ripple) and RF signatures.
 *
 * Scoped by [ownerUserId] (`BUILT_IN_OWNER_ID = ""` for shared bundled signatures, or
 * `"local_guest"` / Firebase UID for user-authored custom entries) with durable [syncState]
 * (`SYNCED`, `PENDING_UPSERT`, `PENDING_DELETE`) so offline edits and deletions survive restarts
 * and never leak across accounts.
 */
@Entity(
    tableName = "device_signatures",
    primaryKeys = ["id", "ownerUserId"],
    indices = [Index(value = ["ownerUserId", "isCustomUserEntry", "syncState"])]
)
data class DeviceSignatureEntity(
    val id: String,
    val name: String,
    /**
     * One of: SECURITY_CAMERA, HIDDEN_CAMERA, LISTENING_DEVICE, TRACKER_RF_BUG,
     * CONSUMER_ELECTRONICS, NETWORK_INFRASTRUCTURE, SMART_HOME_SENSOR
     */
    val category: String,
    /** LOW, MEDIUM, HIGH, CRITICAL */
    val threatLevel: String,
    /** Exact visual description of what this device looks like through a phone camera lens. */
    val cameraAppearance: String,
    /** What the device looks like under 850nm/940nm near-IR camera inspection. */
    val irCameraLook: String,
    /** How its glass lens or surface reacts to phone flashlight / glint strobe sweep. */
    val glintCameraLook: String,
    /**
     * Machine-matchable geometric contour type matching OmniShapeTracker:
     * CIRCULAR_APERTURE_DOME, COMPACT_RECT_BLOCK, WIDE_GRILLE_HOUSING, VERTICAL_WALL_PLATE
     */
    val shapeGeometry: String,
    val aspectRatioMin: Float,
    val aspectRatioMax: Float,
    val hasDarkApertureCore: Boolean,
    val emitsNearIr: Boolean,
    val hasRetroReflectiveGlint: Boolean,
    val expectedMagneticMinUt: Float,
    val expectedMagneticMaxUt: Float,
    val acRippleExpected: Boolean,
    val wirelessSignatureHint: String,
    val commonConcealmentHosts: String,
    val inspectionChecklist: String,
    val isActiveInDetector: Boolean = true,
    val isCustomUserEntry: Boolean = false,
    val ownerUserId: String = BUILT_IN_OWNER_ID,
    val syncState: String = SyncStatus.SYNCED,
    val updatedAtEpochMs: Long = 0L
) {
    companion object {
        const val BUILT_IN_OWNER_ID: String = ""
    }
}

enum class DeviceSignatureCategory(val code: String, val label: String) {
    ALL("ALL", "All Devices"),
    SECURITY_CAMERA("SECURITY_CAMERA", "Security Cameras"),
    HIDDEN_CAMERA("HIDDEN_CAMERA", "Hidden Cameras"),
    LISTENING_DEVICE("LISTENING_DEVICE", "Listening Devices"),
    TRACKER_RF_BUG("TRACKER_RF_BUG", "RF / Trackers"),
    CONSUMER_ELECTRONICS("CONSUMER_ELECTRONICS", "General Electronics"),
    NETWORK_INFRASTRUCTURE("NETWORK_INFRASTRUCTURE", "Network & IoT"),
    SMART_HOME_SENSOR("SMART_HOME_SENSOR", "Smart Sensors");

    companion object {
        fun fromCode(code: String): DeviceSignatureCategory =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: CONSUMER_ELECTRONICS

        val assignableCategories: List<DeviceSignatureCategory>
            get() = entries.filter { it != ALL }
    }
}
