package com.example.util

import com.example.data.ai.AiObjectRecognitionService
import com.example.data.model.AiRecognizedDevice
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CameraOverhaulUpgradesTest {

    // ==================== 1. Differential Torch-Strobe Glint Analyzer ====================

    @Test
    fun differentialStrobeLocksPinpointLensGlintAndRejectsStaticLampAndWallBounce() {
        val w = 96
        val h = 96
        val offGrid = IntArray(w * h) { 55 }
        val onGrid = IntArray(w * h) { 75 } // +20 global AE / flash room lift

        // Static bright ceiling lamp at (24, 24) present in BOTH OFF and ON frames -> must be rejected
        for (dy in -1..1) {
            for (dx in -1..1) {
                offGrid[(24 + dy) * w + (24 + dx)] = 248
                onGrid[(24 + dy) * w + (24 + dx)] = 250
            }
        }

        // Broad flashlight bounce patch on nearby wall around (72, 24) -> must be rejected by ring isolation
        for (dy in -6..6) {
            for (dx in -6..6) {
                onGrid[(24 + dy) * w + (72 + dx)] = 225
            }
        }

        // High-contrast doorframe edge shifted by 1 cell due to hand jitter at x=15..16 -> must be rejected
        for (y in 40..80) {
            offGrid[y * w + 15] = 200
            onGrid[y * w + 16] = 215
        }

        // True retro-reflective camera lens pinpoint at (48, 60): dark on OFF, intense pinpoint on ON
        offGrid[60 * w + 48] = 35
        onGrid[60 * w + 48] = 246

        val spots = DifferentialStrobeGlintAnalyzer.analyzeDifferentialGrids(
            offGrid = offGrid,
            onGrid = onGrid,
            gridW = w,
            gridH = h,
            sensitivity = 0.65f,
            cameraZoomRatio = 1.0f
        )

        assertEquals(1, spots.size)
        val lock = spots.first()
        assertEquals("CAMERA_GLINT", lock.signatureKind)
        assertTrue(lock.label.contains("Strobe", ignoreCase = true))
        assertEquals(48.5f / 96f, lock.normalizedX, 0.02f)
        assertEquals(60.5f / 96f, lock.normalizedY, 0.02f)
    }

    // ==================== 2. Two-Pass High-Resolution ROI Crop Re-Verification ====================

    @Test
    fun twoPassCropVerificationIdentifiesSmallOrBorderlineCamerasAndClampsCropRect() {
        val distantDome = AiRecognizedDevice(
            objectName = "Ceiling Dome CCTV Camera",
            concealmentHost = "Ceiling",
            threatLevel = "HIGH",
            confidence = 82,
            explanation = "Small ceiling dome",
            mitigationStep = "Inspect",
            boxXMin = 0.90f,
            boxYMin = 0.02f,
            boxXMax = 0.98f,
            boxYMax = 0.10f, // 0.08 * 0.08 = 0.0064 < 0.045 -> triggers Pass 2!
            deviceCategory = "SECURITY_CAMERA"
        )
        val closeHighConfCam = distantDome.copy(
            confidence = 92,
            boxXMin = 0.20f,
            boxYMin = 0.20f,
            boxXMax = 0.70f,
            boxYMax = 0.70f // 0.25 area & 92% conf -> no Pass 2 needed
        )
        val benignTv = distantDome.copy(
            objectName = "Smart TV",
            deviceCategory = "CONSUMER_ELECTRONICS",
            confidence = 70
        )

        assertTrue(AiObjectRecognitionService.needsCropReVerification(distantDome))
        assertFalse(AiObjectRecognitionService.needsCropReVerification(closeHighConfCam))
        assertFalse(AiObjectRecognitionService.needsCropReVerification(benignTv))

        val rect = AiObjectRecognitionService.computeExpandedCropRect(
            bitmapWidth = 1000,
            bitmapHeight = 1000,
            device = distantDome
        )
        assertTrue(rect.left >= 0 && rect.top >= 0)
        assertTrue(rect.right <= 1000 && rect.bottom <= 1000)
        assertTrue(rect.width() >= 160 && rect.height() >= 160)
    }

    @Test
    fun twoPassCropParserUpgradesConfirmedCameraAndDropsRejectedFalsePositive() {
        val borderlineCandidate = AiRecognizedDevice(
            objectName = "Possible Pinhole Camera",
            concealmentHost = "Wall Outlet",
            threatLevel = "HIGH",
            confidence = 68,
            explanation = "Dark circular dot",
            mitigationStep = "Check closely",
            deviceCategory = "HIDDEN_CAMERA"
        )

        val confirmJson = """
            {
              "confirmed": true,
              "refinedName": "USB Charger Pinhole Camera",
              "deviceCategory": "HIDDEN_CAMERA",
              "threatLevel": "CRITICAL",
              "refinedConfidence": 92,
              "visualEvidence": "Distinct 2mm recessed dark glass camera lens beside USB port"
            }
        """.trimIndent()

        val upgraded = AiObjectRecognitionService.parseCropVerificationJson(confirmJson, borderlineCandidate)
        assertNotNull(upgraded)
        assertEquals("USB Charger Pinhole Camera", upgraded!!.objectName)
        assertEquals("CRITICAL", upgraded.threatLevel)
        assertTrue(upgraded.confidence >= 80)
        assertTrue(upgraded.explanation.contains("2x Crop Verified"))

        val rejectJson = """
            {
              "confirmed": false,
              "refinedName": "Wall Screw",
              "deviceCategory": "CONSUMER_ELECTRONICS",
              "threatLevel": "LOW",
              "refinedConfidence": 15,
              "visualEvidence": "Standard Phillips metal screw head with no optical lens"
            }
        """.trimIndent()

        val rejected = AiObjectRecognitionService.parseCropVerificationJson(rejectJson, borderlineCandidate)
        assertNull(rejected)
    }

    // ==================== 3. Multi-Frame Temporal Confirmation ====================

    @Test
    fun temporalConfirmerAlertsHighConfidenceImmediatelyAndRequiresTwoFramesForBorderline() {
        val confirmer = TemporalDetectionConfirmer(immediateConfirmConfidence = 80, iouMatchThreshold = 0.30f)

        val highConfCam = AiRecognizedDevice(
            objectName = "Indoor Pan-Tilt Security Camera",
            concealmentHost = "Shelf",
            threatLevel = "HIGH",
            confidence = 91,
            explanation = "Clear security camera",
            mitigationStep = "Inspect",
            boxXMin = 0.30f,
            boxYMin = 0.30f,
            boxXMax = 0.60f,
            boxYMax = 0.60f,
            deviceCategory = "SECURITY_CAMERA"
        )
        val immediate = confirmer.evaluateScan(listOf(highConfCam), isContinuousBackground = true, nowUptimeMs = 1_000L)
        assertEquals(1, immediate.confirmedAlertDevices.size)
        assertFalse(immediate.hasPendingCandidates)

        // Reset and test borderline 70% detection
        confirmer.clear()
        val borderlineFrame1 = highConfCam.copy(confidence = 70, boxXMin = 0.25f, boxYMin = 0.25f, boxXMax = 0.55f, boxYMax = 0.55f)
        val out1 = confirmer.evaluateScan(listOf(borderlineFrame1), isContinuousBackground = true, nowUptimeMs = 2_000L)
        assertEquals(1, out1.displayDevices.size)
        assertTrue("Frame 1 borderline should not fire alert yet", out1.confirmedAlertDevices.isEmpty())
        assertTrue(out1.hasPendingCandidates)
        assertTrue(out1.displayDevices.first().explanation.startsWith("Verifying (1/2):"))

        // Frame 2 overlapping strongly (IoU > 0.7) -> confirms!
        val borderlineFrame2 = borderlineFrame1.copy(boxXMin = 0.27f, boxYMin = 0.26f, boxXMax = 0.57f, boxYMax = 0.56f)
        val out2 = confirmer.evaluateScan(listOf(borderlineFrame2), isContinuousBackground = true, nowUptimeMs = 5_500L)
        assertEquals(1, out2.confirmedAlertDevices.size)
        assertFalse(out2.hasPendingCandidates)
        assertTrue(out2.confirmedAlertDevices.first().confidence > 70)
        assertTrue(out2.confirmedAlertDevices.first().explanation.contains("2-Frame Confirmed"))

        // Empty frame clears history so subsequent single borderline frame does not falsely confirm
        confirmer.evaluateScan(emptyList(), isContinuousBackground = true, nowUptimeMs = 9_000L)
        val outAfterEmpty = confirmer.evaluateScan(listOf(borderlineFrame2), isContinuousBackground = true, nowUptimeMs = 12_000L)
        assertTrue(outAfterEmpty.confirmedAlertDevices.isEmpty())
        assertTrue(outAfterEmpty.hasPendingCandidates)
    }

    // ==================== 4. Adaptive Frame-Motion Gate ====================

    @Test
    fun motionGateSkipsStaticSceneAndResumesOnMotionPendingCandidateOrHeartbeat() {
        val gate = FrameMotionGate(gridDim = 16, madThreshold = 6.5f, maxIdleBypassMs = 18_000L)
        val roomFp = IntArray(256) { 100 }
        val slightlyNoisySameFp = IntArray(256) { 102 } // MAD = 2.0 < 6.5 -> static
        val pannedFp = IntArray(256) { idx -> if (idx % 2 == 0) 140 else 70 } // MAD = 35 -> motion

        // 1. First scan always runs
        val d1 = gate.evaluateFingerprint(roomFp, isContinuousBackground = true, hasPendingTemporalCandidate = false, nowUptimeMs = 1_000L)
        assertTrue(d1.shouldAnalyze)
        assertEquals(FrameMotionGate.GateReason.INITIAL_SCAN, d1.reason)

        // 2. Same static scene 3.5s later -> skipped!
        val d2 = gate.evaluateFingerprint(slightlyNoisySameFp, isContinuousBackground = true, hasPendingTemporalCandidate = false, nowUptimeMs = 4_500L)
        assertFalse(d2.shouldAnalyze)
        assertEquals(FrameMotionGate.GateReason.STATIC_SCENE_SKIPPED, d2.reason)

        // 3. Static scene WITH pending 1/2 temporal candidate -> MUST run confirmation scan!
        val d3 = gate.evaluateFingerprint(slightlyNoisySameFp, isContinuousBackground = true, hasPendingTemporalCandidate = true, nowUptimeMs = 8_000L)
        assertTrue(d3.shouldAnalyze)
        assertEquals(FrameMotionGate.GateReason.PENDING_CONFIRMATION, d3.reason)

        // 4. Static scene 19s later -> heartbeat refresh triggers!
        val d4 = gate.evaluateFingerprint(slightlyNoisySameFp, isContinuousBackground = true, hasPendingTemporalCandidate = false, nowUptimeMs = 27_000L)
        assertTrue(d4.shouldAnalyze)
        assertEquals(FrameMotionGate.GateReason.HEARTBEAT_REFRESH, d4.reason)

        // 5. User pans camera 3s later -> motion triggers immediately!
        val d5 = gate.evaluateFingerprint(pannedFp, isContinuousBackground = true, hasPendingTemporalCandidate = false, nowUptimeMs = 30_000L)
        assertTrue(d5.shouldAnalyze)
        assertEquals(FrameMotionGate.GateReason.MOTION_DETECTED, d5.reason)
    }
}
