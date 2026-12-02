package com.example.util

import com.example.data.model.OpticalAnomalyPoint
import kotlin.math.hypot

/**
 * Pure-Kotlin, lock-isolated tracker for optical camera anomalies (IR emitters, retro-reflective
 * lens glint, and differential torch-strobe locks). Performs spatial clustering, exponential
 * moving-average coordinate smoothing, sensitivity-adaptive frame persistence filtering,
 * strobe-aware expiry (`>= 1200 ms`), and calibrated alert cooldown gating.
 */
class OpticalHotspotTracker(
    private val maxTrackedCandidates: Int = 6,
    private val maxConfirmedOutputs: Int = 4,
    private val matchRadiusNormalized: Float = 0.075f,
    private val trackExpiryMs: Long = 260L,
    private val confirmedFreshnessMs: Long = 180L,
    private val alertCooldownMs: Long = 3_000L,
    private val alertIntensityThreshold: Float = 0.96f,
    private val strobeTrackExpiryMs: Long = STROBE_TRACK_EXPIRY_MS,
    private val strobeConfirmedFreshnessMs: Long = STROBE_CONFIRMED_FRESHNESS_MS,
    private val strobeAlertIntensityThreshold: Float = STROBE_ALERT_INTENSITY_THRESHOLD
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
     * Ingests a single analyzer frame of candidate [points] at [nowUptimeMs] using the active
     * [sensitivity] (`0.0f..1.0f`) and returns temporally confirmed hotspots plus whether an
     * audio/haptic alert should fire.
     *
     * When [isStrobeMode] is `true`, uses strobe-aware persistence (`>= 1200 ms`) so intermittent
     * OFF/ON strobe pairs do not drop between pulses and applies the calibrated strobe alert
     * threshold ([strobeAlertIntensityThreshold]).
     */
    fun processFrame(
        points: List<OpticalAnomalyPoint>,
        sensitivity: Float,
        nowUptimeMs: Long,
        isStrobeMode: Boolean = false
    ): HotspotFrameResult = synchronized(lock) {
        if (sensitivity <= 0.05f) {
            tracks.clear()
            return HotspotFrameResult(confirmedPoints = emptyList(), shouldTriggerAlert = false)
        }

        val effectiveExpiryMs = if (isStrobeMode) maxOf(trackExpiryMs, strobeTrackExpiryMs) else trackExpiryMs
        val effectiveFreshnessMs = if (isStrobeMode) maxOf(confirmedFreshnessMs, strobeConfirmedFreshnessMs) else confirmedFreshnessMs
        val effectiveAlertThreshold = if (isStrobeMode) {
            minOf(alertIntensityThreshold, strobeAlertIntensityThreshold)
        } else {
            alertIntensityThreshold
        }

        // Prune tracks that have not been re-observed within effectiveExpiryMs
        tracks.removeAll { nowUptimeMs - it.lastSeenUptimeMs > effectiveExpiryMs }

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

        // Higher consecutive-frame threshold at lower sensitivity suppresses single-frame noise;
        // in strobe mode each candidate is already a differential OFF/ON pair.
        val requiredFrames = if (isStrobeMode) {
            when {
                sensitivity <= 0.35f -> 2
                else -> 1
            }
        } else {
            when {
                sensitivity <= 0.35f -> 4
                sensitivity <= 0.70f -> 3
                else -> 2
            }
        }

        val confirmedPoints = tracks
            .filter {
                it.consecutiveFrames >= requiredFrames &&
                    nowUptimeMs - it.lastSeenUptimeMs <= effectiveFreshnessMs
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

        val shouldAlert = confirmedPoints.any { it.intensity >= effectiveAlertThreshold } &&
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

    companion object {
        const val STROBE_TRACK_EXPIRY_MS = 1_400L
        const val STROBE_CONFIRMED_FRESHNESS_MS = 1_300L
        const val STROBE_ALERT_INTENSITY_THRESHOLD = 0.88f
    }
}
