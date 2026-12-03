package com.example.util

import com.example.core.clock.FakeMonotonicClock
import com.example.core.covert.CovertModePolicy
import com.example.data.ai.OpticalFrame
import com.example.data.preferences.ThemeMode
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class StrobeSessionControllerTest {

    private fun buildStrobeFrame(
        width: Int = 1280,
        height: Int = 720,
        baseY: Int,
        pinpointCenter: Pair<Int, Int>? = null,
        lampCenter: Pair<Int, Int>? = 220 to 180,
        isFrontCamera: Boolean = false,
        torchActive: Boolean = false
    ): OpticalFrame {
        val yPlane = ByteArray(width * height) { baseY.toByte() }
        // Static 40x40 ceiling lamp present on both OFF and ON frames
        lampCenter?.let { (lx, ly) ->
            for (dy in -20..20) {
                for (dx in -20..20) {
                    val px = lx + dx
                    val py = ly + dy
                    if (px in 0 until width && py in 0 until height) {
                        yPlane[py * width + px] = 248.toByte()
                    }
                }
            }
        }
        // Tiny 2x2 retro-reflective camera lens pinpoint (missed by legacy center-point sampling, captured by 160x120 max-pool!)
        pinpointCenter?.let { (gx, gy) ->
            for (dy in 0..1) {
                for (dx in 0..1) {
                    val px = gx + dx
                    val py = gy + dy
                    if (px in 0 until width && py in 0 until height) {
                        yPlane[py * width + px] = 252.toByte()
                    }
                }
            }
        }
        return OpticalFrame(
            width = width,
            height = height,
            yPlane = yPlane,
            uPlane = ByteArray(0),
            vPlane = ByteArray(0),
            yRowStride = width,
            uvRowStride = 0,
            uvPixelStride = 1,
            rotationDegrees = 0,
            isFrontCamera = isFrontCamera,
            torchActive = torchActive
        )
    }

    @Test
    fun maxPoolStrobeSessionDiscardsHalLagFramesCaptures2x2PinpointUnder2PxJitterAndPersistsOver1200Ms() = runTest {
        val torchCommands = mutableListOf<Boolean>()
        val clock = FakeMonotonicClock(currentUptimeMs = 10_000L)
        val controller = StrobeSessionController(
            torchController = { enabled ->
                torchCommands.add(enabled)
                true
            },
            clock = clock,
            settleFramesToDiscard = 2
        )

        assertTrue(controller.start(isFrontCamera = false))
        assertEquals(listOf(false), torchCommands)
        assertEquals(StrobePhase.DISCARDING_OFF_SETTLE, controller.state.value.phase)

        // 2 HAL settle frames after torch OFF -> discarded
        val staleBrightFrame = buildStrobeFrame(baseY = 95, pinpointCenter = 640 to 360, torchActive = true)
        assertEquals(StrobeFrameOutcome.Discarded, controller.onFrame(staleBrightFrame, sensitivity = 0.70f))
        clock.advanceByMs(33L)
        assertEquals(StrobeFrameOutcome.Discarded, controller.onFrame(staleBrightFrame, sensitivity = 0.70f))
        clock.advanceByMs(33L)

        // Settled torch-OFF baseline frame (no pinpoint glare)
        val settledOffFrame = buildStrobeFrame(baseY = 42, pinpointCenter = null, torchActive = false)
        assertEquals(StrobeFrameOutcome.BaselineCaptured, controller.onFrame(settledOffFrame, sensitivity = 0.70f))
        assertEquals(listOf(false, true), torchCommands)
        assertEquals(StrobePhase.DISCARDING_ON_SETTLE, controller.state.value.phase)
        clock.advanceByMs(33L)

        // 2 HAL-lagged dark frames arriving BEFORE LED hardware actually lights up -> discarded cleanly!
        assertEquals(StrobeFrameOutcome.Discarded, controller.onFrame(settledOffFrame, sensitivity = 0.70f))
        clock.advanceByMs(33L)
        assertEquals(StrobeFrameOutcome.Discarded, controller.onFrame(settledOffFrame, sensitivity = 0.70f))
        clock.advanceByMs(33L)

        // Settled torch-ON frame with +2px hand jitter and tiny 2x2 pinpoint at (642, 362) + +22 global flash lift
        val settledOnFrame = buildStrobeFrame(baseY = 64, pinpointCenter = 642 to 362, torchActive = true)
        val outcome = controller.onFrame(settledOnFrame, sensitivity = 0.70f)
        assertTrue("Expected PairEvaluated outcome, got $outcome", outcome is StrobeFrameOutcome.PairEvaluated)
        val points = (outcome as StrobeFrameOutcome.PairEvaluated).points
        assertEquals("Expected exact 2x2 pinpoint lock and 0 static lamp false positives", 1, points.size)

        val lock = points.first()
        assertEquals("CAMERA_GLINT", lock.signatureKind)
        assertTrue("Must never fabricate zoom-proportional distance", lock.estimatedRangeMeters == 0f)
        assertTrue("Expected X near 0.50, got ${lock.normalizedX}", abs(lock.normalizedX - 0.50f) < 0.03f)
        assertTrue("Expected Y near 0.50, got ${lock.normalizedY}", abs(lock.normalizedY - 0.50f) < 0.03f)
        assertTrue("Calibrated strobe intensity must reach alert threshold (>= 0.88f)", lock.intensity >= 0.88f)

        // Verify strobe-aware OpticalHotspotTracker persists >= 1200ms and triggers alert!
        val tracker = OpticalHotspotTracker()
        val r1 = tracker.processFrame(points, sensitivity = 0.70f, nowUptimeMs = 20_000L, isStrobeMode = true)
        assertEquals(1, r1.confirmedPoints.size)
        assertTrue("Strobe retro-glint lock must trigger alert at calibrated intensity", r1.shouldTriggerAlert)

        // 1,250 ms later (during OFF/settle frames with empty points) -> track MUST still persist!
        val persisted = tracker.processFrame(emptyList(), sensitivity = 0.70f, nowUptimeMs = 21_250L, isStrobeMode = true)
        assertEquals("Strobe track must persist >= 1,200 ms between pulses", 1, persisted.confirmedPoints.size)

        // Past 1,500 ms inactivity -> cleanly expires
        val expired = tracker.processFrame(emptyList(), sensitivity = 0.70f, nowUptimeMs = 21_600L, isStrobeMode = true)
        assertTrue(expired.confirmedPoints.isEmpty())

        controller.stop()
        assertFalse(controller.state.value.isActive)
        assertFalse(controller.state.value.torchCommandedOn)
    }

    @Test
    fun frontCameraAndCovertInterlockBlockStrobeAndCommandTorchOff() = runTest {
        val torchLog = mutableListOf<Boolean>()
        val controller = StrobeSessionController(torchController = { enabled ->
            torchLog.add(enabled)
            true
        })

        // Front camera blocked
        assertFalse(controller.start(isFrontCamera = true))
        assertEquals(StrobeRejectionReason.FRONT_CAMERA_UNSUPPORTED, controller.state.value.lastRejectionReason)
        assertTrue("Front camera must never command torch ON", torchLog.none { it })

        // Covert Stealth policy without explicit torch override blocked
        val covertBlocked = CovertModePolicy.evaluate(
            themeMode = ThemeMode.COVERT_STEALTH,
            userAudioEnabled = true,
            userTorchOverrideConfirmed = false
        )
        assertFalse(controller.start(isFrontCamera = false, covertPolicy = covertBlocked))
        assertEquals(StrobeRejectionReason.COVERT_INTERLOCK_BLOCKED, controller.state.value.lastRejectionReason)
        assertTrue("Covert interlock must never command torch ON", torchLog.none { it })

        // Armed on rear camera in Tactical Dark -> switching to Covert Stealth mid-session kills strobe + torch
        val normalPolicy = CovertModePolicy.evaluate(ThemeMode.TACTICAL_DARK, userAudioEnabled = true)
        assertTrue(controller.start(isFrontCamera = false, covertPolicy = normalPolicy))
        assertTrue(controller.state.value.isActive)

        controller.enforcePolicy(isFrontCamera = false, covertPolicy = covertBlocked)
        assertFalse(controller.state.value.isActive)
        assertFalse(controller.state.value.torchCommandedOn)
        assertEquals(StrobeRejectionReason.COVERT_INTERLOCK_BLOCKED, controller.state.value.lastRejectionReason)
        assertEquals(false, torchLog.last())
    }
}
