package com.example.core.clock

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class FakeMonotonicClock(
    private var currentUptimeMs: Long = 1_000L,
    private var currentNanoTime: Long = 1_000_000_000L,
    private var currentWallTimeMs: Long = 1_700_000_000_000L
) : MonotonicClock {

    override fun uptimeMs(): Long = currentUptimeMs

    override fun nanoTime(): Long = currentNanoTime

    override fun wallTimeMs(): Long = currentWallTimeMs

    fun advanceByMs(deltaMs: Long) {
        require(deltaMs >= 0L) { "Monotonic clock cannot advance backwards: $deltaMs" }
        currentUptimeMs += deltaMs
        currentNanoTime += deltaMs * 1_000_000L
        currentWallTimeMs += deltaMs
    }

    fun advanceByNanos(deltaNanos: Long) {
        require(deltaNanos >= 0L) { "Monotonic clock cannot advance backwards: $deltaNanos" }
        currentNanoTime += deltaNanos
        val deltaMs = deltaNanos / 1_000_000L
        currentUptimeMs += deltaMs
        currentWallTimeMs += deltaMs
    }
}

class MonotonicClockTest {

    @Test
    fun systemMonotonicClock_isNonDecreasingAndDoesNotThrowOnJvm() {
        val uptime1 = SystemMonotonicClock.uptimeMs()
        val nano1 = SystemMonotonicClock.nanoTime()
        val wall1 = SystemMonotonicClock.wallTimeMs()

        val uptime2 = SystemMonotonicClock.uptimeMs()
        val nano2 = SystemMonotonicClock.nanoTime()
        val wall2 = SystemMonotonicClock.wallTimeMs()

        assertTrue("Expected non-negative uptimeMs, got $uptime1", uptime1 >= 0L)
        assertTrue("Expected monotonic uptimeMs ($uptime2 >= $uptime1)", uptime2 >= uptime1)
        assertTrue("Expected monotonic nanoTime ($nano2 >= $nano1)", nano2 >= nano1)
        assertTrue("Expected positive wallTimeMs, got $wall1", wall1 > 0L)
        assertTrue("Expected wallTimeMs not to jump backwards in immediate read", wall2 >= wall1)
    }

    @Test
    fun fakeMonotonicClock_advancesDeterministicallyAndRejectsNegativeDeltas() {
        val clock = FakeMonotonicClock(
            currentUptimeMs = 5_000L,
            currentNanoTime = 5_000_000_000L,
            currentWallTimeMs = 1_750_000_000_000L
        )

        clock.advanceByMs(0L)
        assertEquals(5_000L, clock.uptimeMs())
        assertEquals(5_000_000_000L, clock.nanoTime())
        assertEquals(1_750_000_000_000L, clock.wallTimeMs())

        clock.advanceByMs(250L)
        assertEquals(5_250L, clock.uptimeMs())
        assertEquals(5_250_000_000L, clock.nanoTime())
        assertEquals(1_750_000_000_250L, clock.wallTimeMs())

        clock.advanceByNanos(2_500_000L)
        assertEquals(5_252L, clock.uptimeMs())
        assertEquals(5_252_500_000L, clock.nanoTime())
        assertEquals(1_750_000_000_252L, clock.wallTimeMs())

        try {
            clock.advanceByMs(-1L)
            fail("Expected IllegalArgumentException for negative ms delta")
        } catch (_: IllegalArgumentException) {
            // expected
        }

        try {
            clock.advanceByNanos(-1L)
            fail("Expected IllegalArgumentException for negative nanos delta")
        } catch (_: IllegalArgumentException) {
            // expected
        }
    }
}
