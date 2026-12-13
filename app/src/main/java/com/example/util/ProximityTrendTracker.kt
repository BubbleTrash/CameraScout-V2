package com.example.util

import kotlin.math.max

/**
 * Directional hot-cold proximity cue derived from rolling EMF (µT) or RF RSSI (dBm) trends.
 */
enum class ProximityTrend(val label: String) {
    GETTING_CLOSER("Getting Closer ↑"),
    STEADY("Steady →"),
    MOVING_AWAY("Moving Away ↓")
}

/**
 * Immutable snapshot produced by [ProximityTrendTracker] for sparkline gauges and directional HUDs.
 *
 * @property history Bounded rolling sample history (oldest to newest) in raw sensor units.
 * @property normalizedSparkline Values normalized cleanly to `0f..1f` matching [history] length.
 * @property trend Directional hot-cold trend comparing recent vs preceding windows.
 * @property peakValue Highest finite sample observed since initialization or last [ProximityTrendTracker.reset].
 * @property latestValue Most recent finite sample recorded (`0f` when empty).
 */
data class ProximityTrendSnapshot(
    val history: List<Float> = emptyList(),
    val normalizedSparkline: List<Float> = emptyList(),
    val trend: ProximityTrend = ProximityTrend.STEADY,
    val peakValue: Float = 0f,
    val latestValue: Float = 0f
)

/**
 * Thread-safe, pure-Kotlin rolling proximity trend tracker for live EMF (µT) and RF RSSI (dBm)
 * hot-cold homing workflows.
 *
 * Invariants:
 * - Non-finite samples (`NaN`, `±Infinity`) are silently ignored without corrupting state.
 * - Retains at most [maxSamples] recent samples in FIFO order.
 * - Compares the arithmetic mean of the most recent 4 samples against the preceding 4 samples
 *   using [trendThreshold] to classify [ProximityTrend.GETTING_CLOSER],
 *   [ProximityTrend.MOVING_AWAY], or [ProximityTrend.STEADY].
 * - Normalizes sparkline samples strictly to `0f..1f` (flat or single-sample windows emit `0.5f`).
 */
class ProximityTrendTracker(
    private val maxSamples: Int = 30,
    private val trendThreshold: Float = 3.0f
) {
    private val lock = Any()
    private val samples = ArrayDeque<Float>(maxSamples.coerceAtLeast(1))
    private var sessionPeak: Float? = null

    /**
     * Records a new scalar intensity sample (e.g., EMF magnitude in µT or RSSI in dBm, where
     * larger values signify closer proximity) and returns the updated [ProximityTrendSnapshot].
     *
     * Non-finite inputs (`NaN`, `Infinity`, `-Infinity`) are ignored and return the current
     * unchanged snapshot.
     */
    fun recordSample(value: Float): ProximityTrendSnapshot = synchronized(lock) {
        if (!value.isFinite()) {
            return@synchronized buildSnapshotLocked()
        }

        val limit = maxSamples.coerceAtLeast(1)
        while (samples.size >= limit) {
            samples.removeFirst()
        }
        samples.addLast(value)
        sessionPeak = sessionPeak?.let { existing -> max(existing, value) } ?: value

        buildSnapshotLocked()
    }

    /** Returns the current [ProximityTrendSnapshot] without mutating tracker state. */
    fun currentSnapshot(): ProximityTrendSnapshot = synchronized(lock) {
        buildSnapshotLocked()
    }

    /** Clears rolling sample history and peak state, returning a clean default snapshot. */
    fun reset(): ProximityTrendSnapshot = synchronized(lock) {
        samples.clear()
        sessionPeak = null
        ProximityTrendSnapshot()
    }

    private fun buildSnapshotLocked(): ProximityTrendSnapshot {
        if (samples.isEmpty()) {
            return ProximityTrendSnapshot()
        }
        val historyList = samples.toList()
        val normalized = normalizeSparkline(historyList)
        val trend = computeTrend(historyList)
        return ProximityTrendSnapshot(
            history = historyList,
            normalizedSparkline = normalized,
            trend = trend,
            peakValue = sessionPeak ?: historyList.last(),
            latestValue = historyList.last()
        )
    }

    private fun computeTrend(history: List<Float>): ProximityTrend {
        val windowSize = TREND_WINDOW_SAMPLES
        if (history.size < windowSize * 2) {
            return ProximityTrend.STEADY
        }

        val count = history.size
        var recentSum = 0.0
        for (i in (count - windowSize) until count) {
            recentSum += history[i].toDouble()
        }
        var precedingSum = 0.0
        for (i in (count - windowSize * 2) until (count - windowSize)) {
            precedingSum += history[i].toDouble()
        }

        val delta = ((recentSum - precedingSum) / windowSize.toDouble()).toFloat()
        val effectiveThreshold = trendThreshold.takeIf { it.isFinite() && it > 0f }
            ?: DEFAULT_TREND_THRESHOLD

        return when {
            delta >= effectiveThreshold -> ProximityTrend.GETTING_CLOSER
            delta <= -effectiveThreshold -> ProximityTrend.MOVING_AWAY
            else -> ProximityTrend.STEADY
        }
    }

    private fun normalizeSparkline(history: List<Float>): List<Float> {
        if (history.isEmpty()) return emptyList()
        var minVal = Float.POSITIVE_INFINITY
        var maxVal = Float.NEGATIVE_INFINITY
        for (v in history) {
            if (v < minVal) minVal = v
            if (v > maxVal) maxVal = v
        }
        val span = maxVal - minVal
        if (!span.isFinite() || span < MIN_SPARKLINE_SPAN) {
            return List(history.size) { FLAT_SPARKLINE_VALUE }
        }
        return history.map { value ->
            ((value - minVal) / span).coerceIn(0f, 1f)
        }
    }

    companion object {
        private const val TREND_WINDOW_SAMPLES = 4
        private const val DEFAULT_TREND_THRESHOLD = 3.0f
        private const val MIN_SPARKLINE_SPAN = 1e-4f
        private const val FLAT_SPARKLINE_VALUE = 0.5f
    }
}
