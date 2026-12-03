package com.example.core.clock

import android.os.SystemClock

/**
 * Abstraction over monotonic and wall-clock time sources enabling deterministic testing of
 * cooldowns, detection-window expiries, strobe timings, and timestamped scan logs.
 */
interface MonotonicClock {
    /** Monotonic milliseconds since boot (including deep sleep); immune to wall-clock/NTP jumps. */
    fun uptimeMs(): Long

    /** High-resolution monotonic nanoseconds for sensor derivative (dt) calculations. */
    fun nanoTime(): Long

    /** Wall-clock epoch milliseconds (UTC) for user-facing timestamps and persisted logs. */
    fun wallTimeMs(): Long
}

object SystemMonotonicClock : MonotonicClock {
    override fun uptimeMs(): Long = try {
        SystemClock.elapsedRealtime().takeIf { it > 0L } ?: (System.nanoTime() / 1_000_000L)
    } catch (_: RuntimeException) {
        // Safe fallback when invoked from non-Robolectric pure JVM unit tests where android.jar stubs throw.
        System.nanoTime() / 1_000_000L
    }

    override fun nanoTime(): Long = System.nanoTime()

    override fun wallTimeMs(): Long = System.currentTimeMillis()
}
