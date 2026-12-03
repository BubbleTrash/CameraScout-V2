package com.example.util

import com.example.data.local.DeviceSignatureCatalog
import com.example.data.model.AiDetectionTargetFilter
import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.ElectronicSignatureType
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.SensorSnapshot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale

class LiveObjectFusionEngineTest {

    @Test
    fun fusesGeminiDetectionWithOverlapping30FpsAnchorAndOpticalTelemetry() {
        val now = 20_000L
        val gemini = AiRecognizedDevice(
            objectName = "Pinhole Smoke Detector Camera",
            concealmentHost = "Ceiling Smoke Detector",
            deviceCategory = "HIDDEN_CAMERA",
            threatLevel = "CRITICAL",
            confidence = 92,
            explanation = "Detected concealed pinhole lens",
            mitigationStep = "Inspect ceiling mount",
            boxCenterX = 0.50f,
            boxCenterY = 0.50f,
            boxXMin = 0.40f,
            boxYMin = 0.40f,
            boxXMax = 0.60f,
            boxYMax = 0.60f,
            detectedAtUptimeMs = now - 1_000L
        )
        val tracked = AiRecognizedDevice(
            objectName = "Motion Anchor #42",
            concealmentHost = "Ceiling",
            deviceCategory = "CONSUMER_ELECTRONICS",
            threatLevel = "LOW",
            confidence = 72,
            explanation = "30 FPS motion anchor",
            mitigationStep = "Hold steady",
            boxCenterX = 0.54f,
            boxCenterY = 0.52f,
            boxXMin = 0.44f,
            boxYMin = 0.42f,
            boxXMax = 0.64f,
            boxYMax = 0.62f,
            trackingId = 42,
            isLiveTracked = true,
            detectedAtUptimeMs = now - 500L
        )
        val hotspot = OpticalAnomalyPoint(
            normalizedX = 0.55f,
            normalizedY = 0.53f,
            intensity = 0.94f,
            isSpecularGlint = false,
            signatureKind = "IR_SIGNAL",
            label = "850nm IR",
            estimatedRangeMeters = 2.5f
        )
        val mag = SensorSnapshot(
            magnitudeUt = 84.6f,
            deltaUt = 36.2f,
            signatureType = ElectronicSignatureType.SWITCHING_POWER_SUPPLY
        )
        val settings = AiDetectorSettings(
            detectionWindowDurationSec = 8f,
            minConfidencePercent = 50,
            maxLabelsOnScreen = 5,
            enableOnDeviceMotionTracking = true,
            enableSignatureDbMatching = true
        )

        val fused = LiveObjectFusionEngine.fuse(
            geminiRawList = listOf(gemini),
            mlKitList = listOf(tracked),
            hotspots = listOf(hotspot),
            magSnap = mag,
            wirelessSignals = emptyList(),
            settings = settings,
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = now
        )

        assertEquals(1, fused.size)
        val item = fused.first()
        assertEquals("Pinhole Smoke Detector Camera", item.objectName)
        assertEquals(42, item.trackingId)
        assertTrue(item.isLiveTracked)
        // Gently blended: 70% authoritative Gemini (0.50) + 30% motion anchor (0.54) = 0.512
        assertEquals(0.512f, item.boxCenterX, 0.005f)
        assertEquals("Active 850/940nm IR Locked", item.irSignalStatus)
        assertTrue(item.electronicSignature.contains("85 µT"))
    }

    @Test
    fun neverEmitsStandaloneFalseDetectionsFromUncorroboratedEdgeBlobs() {
        val now = 25_000L
        val wallEdgeBlob = AiRecognizedDevice(
            objectName = "Motion Anchor #1",
            concealmentHost = "Living Room",
            deviceCategory = "CONSUMER_ELECTRONICS",
            threatLevel = "LOW",
            confidence = 78,
            explanation = "30 FPS motion anchor",
            mitigationStep = "Hold steady",
            boxCenterX = 0.50f,
            boxCenterY = 0.50f,
            boxXMin = 0.40f,
            boxYMin = 0.40f,
            boxXMax = 0.60f,
            boxYMax = 0.60f,
            trackingId = 1,
            isLiveTracked = true,
            detectedAtUptimeMs = now
        )

        val fused = LiveObjectFusionEngine.fuse(
            geminiRawList = emptyList(),
            mlKitList = listOf(wallEdgeBlob),
            hotspots = emptyList(),
            magSnap = SensorSnapshot(magnitudeUt = 43f, baselineUt = 42f, deltaUt = 1f),
            wirelessSignals = emptyList(),
            settings = AiDetectorSettings(
                targetFilter = AiDetectionTargetFilter.ALL_FIXTURES,
                minConfidencePercent = 50,
                enableOnDeviceMotionTracking = true,
                enableSignatureDbMatching = true
            ),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = now
        )

        assertTrue("Unverified edge blobs must NEVER spawn standalone HUD detections", fused.isEmpty())
    }

    @Test
    fun passesVisibleWorkingSecurityCameraThroughCamerasAndBugsFilter() {
        val now = 40_000L
        val workingSecurityCam = AiRecognizedDevice(
            objectName = "Dome CCTV Security Camera",
            concealmentHost = "Ceiling Mount",
            deviceCategory = "SECURITY_CAMERA",
            threatLevel = "HIGH",
            confidence = 94,
            explanation = "Visible white dome security camera with dark circular glass lens and IR ring.",
            mitigationStep = "Verify camera field of view and disclosure.",
            boxCenterX = 0.48f,
            boxCenterY = 0.35f,
            boxXMin = 0.36f,
            boxYMin = 0.22f,
            boxXMax = 0.60f,
            boxYMax = 0.48f,
            matchedSignatureId = "cam_cctv_dome_security",
            detectedAtUptimeMs = now
        )

        val result = LiveObjectFusionEngine.fuse(
            geminiRawList = listOf(workingSecurityCam),
            mlKitList = emptyList(),
            hotspots = emptyList(),
            magSnap = SensorSnapshot(),
            wirelessSignals = emptyList(),
            settings = AiDetectorSettings(
                targetFilter = AiDetectionTargetFilter.CAMERAS_AND_BUGS_ONLY,
                minConfidencePercent = 65
            ),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = now
        )

        assertEquals(1, result.size)
        assertEquals("SECURITY_CAMERA", result.first().deviceCategory)
        assertEquals("Dome CCTV Security Camera", result.first().objectName)
    }

    @Test
    fun filtersByTargetCategoryConfidenceAndMaxLabelsAndFormatsLocaleSafely() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.GERMANY)
            val now = 30_000L
            val benignRouter = AiRecognizedDevice(
                objectName = "Home Wi-Fi Router",
                concealmentHost = "Desk",
                deviceCategory = "NETWORK_INFRASTRUCTURE",
                threatLevel = "LOW",
                confidence = 95,
                explanation = "Router",
                mitigationStep = "None",
                boxCenterX = 0.2f,
                boxCenterY = 0.2f,
                detectedAtUptimeMs = now
            )
            val covertBug = AiRecognizedDevice(
                objectName = "GSM Listening Bug",
                concealmentHost = "Power Strip",
                deviceCategory = "LISTENING_DEVICE",
                threatLevel = "HIGH",
                confidence = 88,
                explanation = "Concealed mic",
                mitigationStep = "Unplug strip",
                boxCenterX = 0.8f,
                boxCenterY = 0.8f,
                detectedAtUptimeMs = now
            )
            val lowConfidenceCam = AiRecognizedDevice(
                objectName = "Possible Camera",
                concealmentHost = "Shelf",
                deviceCategory = "HIDDEN_CAMERA",
                threatLevel = "HIGH",
                confidence = 30,
                explanation = "Weak match",
                mitigationStep = "Rescan",
                boxCenterX = 0.5f,
                boxCenterY = 0.5f,
                detectedAtUptimeMs = now
            )

            val settings = AiDetectorSettings(
                targetFilter = AiDetectionTargetFilter.CAMERAS_AND_BUGS_ONLY,
                minConfidencePercent = 60,
                maxLabelsOnScreen = 4,
                enableOnDeviceMotionTracking = false
            )

            val result = LiveObjectFusionEngine.fuse(
                geminiRawList = listOf(benignRouter, covertBug, lowConfidenceCam),
                mlKitList = emptyList(),
                hotspots = emptyList(),
                magSnap = SensorSnapshot(magnitudeUt = 92f, deltaUt = 45f),
                wirelessSignals = emptyList(),
                settings = settings,
                activeSignatures = emptyList(),
                nowUptimeMs = now
            )

            assertEquals(1, result.size)
            assertEquals("GSM Listening Bug", result.first().objectName)
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun corroboratesHighThreatRfAtBaselineMagneticsAndFiltersConcealmentHostsStrictly() {
        val now = 50_000L
        val hikCam = AiRecognizedDevice(
            objectName = "Dome Security Camera",
            concealmentHost = "Hallway Ceiling",
            deviceCategory = "SECURITY_CAMERA",
            threatLevel = "HIGH",
            confidence = 84,
            explanation = "Ceiling dome lens",
            mitigationStep = "Inspect",
            boxCenterX = 0.5f,
            boxCenterY = 0.5f,
            detectedAtUptimeMs = now
        )
        val hikRf = com.example.data.model.WirelessSignalItem(
            id = "WIFI:C0:56:E3:11:22:33",
            nameOrSsid = "HikCam_01",
            bssidOrMac = "C0:56:E3:11:22:33",
            rssiDbm = -46,
            frequencyMhz = 2437,
            protocol = "Wi-Fi 2.4GHz",
            vendorHint = "Hikvision Digital Technology",
            isHiddenSsid = false,
            threatLevel = "CRITICAL",
            riskReason = "High-proximity IP camera"
        )
        val fused = MultiModalFusionEngine().fuse(
            aiDetections = listOf(hikCam),
            motionAnchors = emptyList(),
            opticalHotspots = emptyList(),
            sensorSnapshot = SensorSnapshot(magnitudeUt = 44f, baselineUt = 42f, deltaUt = 2f),
            wirelessSignals = listOf(hikRf),
            settings = AiDetectorSettings(targetFilter = AiDetectionTargetFilter.CAMERAS_AND_BUGS_ONLY),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = now
        )
        assertEquals(1, fused.size)
        assertTrue(
            "RF corroboration must populate electronicSignature even at baseline magnetics (was ${fused.first().electronicSignature})",
            fused.first().electronicSignature.contains("Hikvision", ignoreCase = true)
        )
        assertEquals("RF corroboration should boost camera confidence (+3)", 87, fused.first().confidence)

        // CONCEALMENT_HOSTS filter keeps smoke detector host but rejects plain benign TV in "Living Room"
        val smokeHost = AiRecognizedDevice(
            objectName = "Ceiling Smoke Detector",
            concealmentHost = "Bedroom Ceiling",
            deviceCategory = "SMART_HOME_SENSOR",
            threatLevel = "LOW",
            confidence = 82,
            explanation = "Standard fixture",
            mitigationStep = "Inspect grille",
            detectedAtUptimeMs = now
        )
        val benignTv = AiRecognizedDevice(
            objectName = "Flatscreen Television",
            concealmentHost = "Living Room",
            deviceCategory = "CONSUMER_ELECTRONICS",
            threatLevel = "LOW",
            confidence = 92,
            explanation = "Ordinary TV",
            mitigationStep = "None",
            detectedAtUptimeMs = now
        )
        val filtered = LiveObjectFusionEngine.fuse(
            geminiRawList = listOf(smokeHost, benignTv),
            mlKitList = emptyList(),
            hotspots = emptyList(),
            magSnap = SensorSnapshot(),
            wirelessSignals = emptyList(),
            settings = AiDetectorSettings(targetFilter = AiDetectionTargetFilter.CONCEALMENT_HOSTS, minConfidencePercent = 60),
            activeSignatures = emptyList(),
            nowUptimeMs = now
        )
        assertEquals(1, filtered.size)
        assertEquals("Ceiling Smoke Detector", filtered.first().objectName)
    }
}
