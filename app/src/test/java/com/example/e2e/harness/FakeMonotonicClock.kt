package com.example.e2e.harness

import com.example.core.clock.MonotonicClock
import java.util.concurrent.atomic.AtomicLong

/**
 * Deterministic monotonic and wall-clock test double for the 4-tier opaque-box E2E suite.
 */
class FakeMonotonicClock(
    initialUptimeMs: Long = 10_000L,
    initialWallTimeMs: Long = 1_735_689_600_000L
) : MonotonicClock {

    private val uptime = AtomicLong(initialUptimeMs)
    private val wall = AtomicLong(initialWallTimeMs)

    override fun uptimeMs(): Long = uptime.get()

    override fun nanoTime(): Long = uptime.get() * 1_000_000L

    override fun wallTimeMs(): Long = wall.get()

    fun advanceByMs(deltaMs: Long) {
        uptime.addAndGet(deltaMs)
        wall.addAndGet(deltaMs)
    }

    fun setUptimeMs(value: Long) {
        uptime.set(value)
    }

    fun setWallTimeMs(value: Long) {
        wall.set(value)
    }
}
