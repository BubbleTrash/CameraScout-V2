package com.example.util

import com.example.data.model.OpticalAnomalyPoint
import kotlin.math.hypot

/**
 * Pure-Kotlin, lock-isolated tracker for optical camera anomalies (IR emitters, retro-reflective
 * lens glint, and electronic hotspots). Performs spatial clustering, exponential moving-average
 * coordinate smoothing, sensitivity-adaptive frame persistence filtering, and alert cooldown gating.
 */
class OpticalHotspotTracker(
    private val maxTrackedCandidates: Int = 6,
    private val maxConfirmedOutputs: Int = 4,
    private val matchRadiusNormalized: Float = 0.075f,
    private val trackExpiryMs: Long = 260L,
    private val confirmedFreshnessMs: Long = 180L,
    private val alertCooldownMs: Long = 3_000L,
    private val alertIntensityThreshold: Float = 0.96f
) {
    data class HotspotFrameResult(
        val confirmedPoints: List<OpticalAnomalyPoint>,
        val shouldTriggerAlert: Boolean
    )

    private data class PersistentHotspotTrack(
        var normalizedX: Float,
        var normalizedY: Float,
        var intensity: Float,
        var isSpecularGlint: Boolean,
        var signatureKind: String,
        var label: String,
        var estimatedRangeMeters: Float,
        var consecutiveFrames: Int,
        var lastSeenUptimeMs: Long
    )

    private val lock = Any()
    private val tracks = mutableListOf<PersistentHotspotTrack>()
    private var lastAlertUptimeMs: Long = 0L

    /**
     * Ingests a single CameraX analyzer frame of candidate [points] at [nowUptimeMs] using the
     * active [sensitivity] (`0.0f..1.0f`) and returns temporally confirmed hotspots plus whether
     * an audio/haptic alert should fire.
     */
    fun processFrame(
        points: List<OpticalAnomalyPoint>,
        sensitivity: Float,
        nowUptimeMs: Long
    ): HotspotFrameResult = synchronized(lock) {
        // If sensitivity is at minimum (<= 0.05f), immediately suppress and clear all tracks
        if (sensitivity <= 0.05f) {
            tracks.clear()
            return HotspotFrameResult(confirmedPoints = emptyList(), shouldTriggerAlert = false)
        }

        // Prune tracks that have not been re-observed within trackExpiryMs
        tracks.removeAll { nowUptimeMs - it.lastSeenUptimeMs > trackExpiryMs }

        for (candidate in points) {
            val match = tracks.minByOrNull {
                hypot(it.normalizedX - candidate.normalizedX, it.normalizedY - candidate.normalizedY)
            }
            if (match != null &&
                hypot(match.normalizedX - candidate.normalizedX, match.normalizedY - candidate.normalizedY) <= matchRadiusNormalized
            ) {
                match.normalizedX = match.normalizedX * 0.65f + candidate.normalizedX * 0.35f
                match.normalizedY = match.normalizedY * 0.65f + candidate.normalizedY * 0.35f
                match.intensity = maxOf(match.intensity * 0.8f, candidate.intensity)
                match.isSpecularGlint = candidate.isSpecularGlint
                match.signatureKind = candidate.signatureKind
                match.label = candidate.label
                match.estimatedRangeMeters = candidate.estimatedRangeMeters
                match.consecutiveFrames = (match.consecutiveFrames + 1).coerceAtMost(30)
                match.lastSeenUptimeMs = nowUptimeMs
            } else if (tracks.size < maxTrackedCandidates) {
                tracks.add(
                    PersistentHotspotTrack(
                        normalizedX = candidate.normalizedX,
                        normalizedY = candidate.normalizedY,
                        intensity = candidate.intensity,
                        isSpecularGlint = candidate.isSpecularGlint,
                        signatureKind = candidate.signatureKind,
                        label = candidate.label,
                        estimatedRangeMeters = candidate.estimatedRangeMeters,
                        consecutiveFrames = 1,
                        lastSeenUptimeMs = nowUptimeMs
                    )
                )
            }
        }

        // Higher consecutive-frame threshold at lower sensitivity suppresses single-frame noise
        val requiredFrames = when {
            sensitivity <= 0.35f -> 4
            sensitivity <= 0.70f -> 3
            else -> 2
        }

        val confirmedPoints = tracks
            .filter {
                it.consecutiveFrames >= requiredFrames &&
                    nowUptimeMs - it.lastSeenUptimeMs <= confirmedFreshnessMs
            }
            .sortedByDescending { it.intensity }
            .take(maxConfirmedOutputs)
            .map {
                OpticalAnomalyPoint(
                    normalizedX = it.normalizedX,
                    normalizedY = it.normalizedY,
                    intensity = it.intensity,
                    isSpecularGlint = it.isSpecularGlint,
                    signatureKind = it.signatureKind,
                    label = it.label,
                    estimatedRangeMeters = it.estimatedRangeMeters
                )
            }

        val shouldAlert = confirmedPoints.any { it.intensity >= alertIntensityThreshold } &&
            (lastAlertUptimeMs == 0L || nowUptimeMs - lastAlertUptimeMs >= alertCooldownMs)

        if (shouldAlert) {
            lastAlertUptimeMs = nowUptimeMs
        }

        HotspotFrameResult(
            confirmedPoints = confirmedPoints,
            shouldTriggerAlert = shouldAlert
        )
    }

    fun clear() = synchronized(lock) {
        tracks.clear()
        lastAlertUptimeMs = 0L
    }
}
