package com.example.util

import com.example.data.local.DeviceSignatureCatalog
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.SensorSnapshot
import com.example.data.model.WirelessSignalItem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DeviceSignatureMatcherTest {

    @Test
    fun catalogContainsRichCovertCameraListeningDeviceAndElectronicsSignatures() {
        val signatures = DeviceSignatureCatalog.defaultSignatures
        assertEquals(32, signatures.size)
        assertTrue(signatures.count { it.category == "SECURITY_CAMERA" } >= 4)
        assertTrue(signatures.count { it.category == "HIDDEN_CAMERA" } >= 10)
        assertTrue(signatures.count { it.category == "LISTENING_DEVICE" } >= 7)
        assertTrue(signatures.count { it.category == "TRACKER_RF_BUG" } >= 3)
        assertTrue(signatures.all { it.cameraAppearance.length >= 30 })
        assertTrue(signatures.all { it.irCameraLook.isNotBlank() && it.glintCameraLook.isNotBlank() })
        // Unique primary keys required for Room
        assertEquals(signatures.size, signatures.map { it.id }.toSet().size)
    }

    @Test
    fun matchesCircularDomeWithIrAndGlintToHiddenCameraSignature() {
        val tracked = AiRecognizedDevice(
            objectName = "Optical Sensor / Dome Housing #1",
            concealmentHost = "Ceiling",
            threatLevel = "MEDIUM",
            confidence = 82,
            explanation = "30 FPS track",
            mitigationStep = "Inspect",
            boxCenterX = 0.5f,
            boxCenterY = 0.3f,
            boxXMin = 0.40f,
            boxYMin = 0.20f,
            boxXMax = 0.60f,
            boxYMax = 0.40f,
            isLiveTracked = true,
            shapeProfile = "Circular Lens / Dome Profile"
        )
        val irSpot = OpticalAnomalyPoint(
            normalizedX = 0.50f,
            normalizedY = 0.30f,
            intensity = 0.96f,
            isSpecularGlint = false,
            signatureKind = "IR_SIGNAL"
        )
        val sensor = SensorSnapshot(
            magnitudeUt = 86f,
            baselineUt = 42f,
            deltaUt = 44f,
            acRippleRmsUt = 2.8f
        )

        val enriched = DeviceSignatureMatcher.enrichTrackedDevice(
            tracked = tracked,
            hotspots = listOf(irSpot),
            sensorSnapshot = sensor,
            wirelessSignals = emptyList(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 5000L
        )

        assertNotNull(enriched.matchedSignatureId)
        assertTrue(
            "Expected SECURITY_CAMERA or HIDDEN_CAMERA, got ${enriched.deviceCategory}",
            enriched.deviceCategory in listOf("SECURITY_CAMERA", "HIDDEN_CAMERA")
        )
        assertTrue(enriched.threatLevel == "HIGH" || enriched.threatLevel == "CRITICAL")
        assertTrue(enriched.cameraVisualCues.isNotBlank())
        assertEquals(5000L, enriched.detectedAtUptimeMs)
    }

    @Test
    fun matchesCompactBlockWithAcRippleAndNoIrOrGlintToListeningDeviceOrBug() {
        val tracked = AiRecognizedDevice(
            objectName = "Electronic Device / Hub #2",
            concealmentHost = "Under Desk",
            threatLevel = "LOW",
            confidence = 76,
            explanation = "30 FPS track",
            mitigationStep = "Inspect",
            boxCenterX = 0.4f,
            boxCenterY = 0.6f,
            boxXMin = 0.32f,
            boxYMin = 0.54f,
            boxXMax = 0.48f,
            boxYMax = 0.66f,
            isLiveTracked = true,
            hasDarkApertureCore = true,
            shapeProfile = "Compact Rect Electronic Profile"
        )
        val sensor = SensorSnapshot(
            magnitudeUt = 98f,
            baselineUt = 42f,
            deltaUt = 56f,
            acRippleRmsUt = 3.2f
        )

        val match = DeviceSignatureMatcher.matchTrackedObject(
            tracked = tracked,
            nearbySpot = null,
            sensorSnapshot = sensor,
            wirelessSignals = emptyList(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures
        )

        assertNotNull(match)
        assertTrue(
            "Expected SECURITY_CAMERA, LISTENING_DEVICE, TRACKER_RF_BUG, or HIDDEN_CAMERA match, got ${match!!.signature.category}",
            match.signature.category in listOf("SECURITY_CAMERA", "LISTENING_DEVICE", "TRACKER_RF_BUG", "HIDDEN_CAMERA")
        )
    }

    @Test
    fun hydratesGeminiDetectionWithRoomCatalogMetadata() {
        val rawAi = AiRecognizedDevice(
            objectName = "Suspicious USB Adapter",
            concealmentHost = "Wall Outlet",
            threatLevel = "CRITICAL",
            confidence = 91,
            explanation = "Pinhole beside USB port",
            mitigationStep = "",
            matchedSignatureId = "cam_usb_wall_charger",
            deviceCategory = "CONSUMER_ELECTRONICS",
            cameraVisualCues = ""
        )

        val hydrated = DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(
            detection = rawAi,
            catalog = DeviceSignatureCatalog.defaultSignatures
        )

        assertEquals("cam_usb_wall_charger", hydrated.matchedSignatureId)
        assertEquals("HIDDEN_CAMERA", hydrated.deviceCategory)
        assertTrue(hydrated.cameraVisualCues.contains("pinhole", ignoreCase = true))
        assertTrue(hydrated.mitigationStep.isNotBlank())
    }

    @Test
    fun respectsDisabledSignatureProfilesInMatcher() {
        val disabledAll = DeviceSignatureCatalog.defaultSignatures.map { it.copy(isActiveInDetector = false) }
        val tracked = AiRecognizedDevice(
            objectName = "Test #1",
            concealmentHost = "Room",
            threatLevel = "LOW",
            confidence = 75,
            explanation = "",
            mitigationStep = "",
            shapeProfile = "Circular Lens / Dome Profile"
        )
        val result = DeviceSignatureMatcher.matchTrackedObject(
            tracked = tracked,
            nearbySpot = null,
            sensorSnapshot = SensorSnapshot(),
            wirelessSignals = listOf(
                WirelessSignalItem("1", "ESP-CAM-01", "AA:BB", -45, 2412, "Wi-Fi 2.4GHz", "Espressif", false, "HIGH", "")
            ),
            activeSignatures = disabledAll
        )
        assertEquals(null, result)
    }

    @Test
    fun pixelVerifiedDarkCoreScoreBeatsSolidBlockWithoutDarkCore() {
        val baseTracked = AiRecognizedDevice(
            objectName = "Compact Rect Object #4",
            concealmentHost = "Wall Outlet",
            threatLevel = "LOW",
            confidence = 75,
            explanation = "30 FPS track",
            mitigationStep = "Inspect",
            boxCenterX = 0.5f,
            boxCenterY = 0.5f,
            boxXMin = 0.42f,
            boxYMin = 0.44f,
            boxXMax = 0.58f,
            boxYMax = 0.56f,
            isLiveTracked = true,
            shapeProfile = "Compact Rect Electronic Profile"
        )
        val sensor = SensorSnapshot(magnitudeUt = 85f, baselineUt = 42f, deltaUt = 43f, acRippleRmsUt = 2.6f)
        val usbCamOnly = DeviceSignatureCatalog.defaultSignatures.filter { it.id == "cam_usb_wall_charger" }

        val matchWithDarkCore = DeviceSignatureMatcher.matchTrackedObject(
            tracked = baseTracked.copy(hasDarkApertureCore = true),
            nearbySpot = null,
            sensorSnapshot = sensor,
            wirelessSignals = emptyList(),
            activeSignatures = usbCamOnly
        )
        val matchWithoutDarkCoreDefault = DeviceSignatureMatcher.matchTrackedObject(
            tracked = baseTracked.copy(hasDarkApertureCore = false),
            nearbySpot = null,
            sensorSnapshot = sensor,
            wirelessSignals = emptyList(),
            activeSignatures = usbCamOnly
        )
        val matchWithoutDarkCoreRelaxed = DeviceSignatureMatcher.matchTrackedObject(
            tracked = baseTracked.copy(hasDarkApertureCore = false),
            nearbySpot = null,
            sensorSnapshot = sensor,
            wirelessSignals = emptyList(),
            activeSignatures = usbCamOnly,
            minMatchScore = 50
        )

        assertNotNull(matchWithDarkCore)
        assertEquals(null, matchWithoutDarkCoreDefault)
        assertNotNull(matchWithoutDarkCoreRelaxed)
        assertTrue(
            "Expected pixel-verified dark core score (${matchWithDarkCore!!.matchScore}) > solid block score (${matchWithoutDarkCoreRelaxed!!.matchScore})",
            matchWithDarkCore.matchScore > matchWithoutDarkCoreRelaxed.matchScore
        )
    }

    @Test
    fun dynamicRfTokenizationBoostsCustomUserSignatures() {
        val customSig = com.example.data.local.DeviceSignatureEntity(
            id = "custom_lab_99",
            name = "Custom Lab Acoustic Transmitter",
            category = "LISTENING_DEVICE",
            threatLevel = "CRITICAL",
            cameraAppearance = "Small matte black transmitter box with 1mm microphone port",
            irCameraLook = "No IR glow",
            glintCameraLook = "Faint metallic reflection on antenna pad",
            shapeGeometry = "COMPACT_RECT_BLOCK",
            aspectRatioMin = 0.6f,
            aspectRatioMax = 1.6f,
            hasDarkApertureCore = true,
            emitsNearIr = false,
            hasRetroReflectiveGlint = false,
            expectedMagneticMinUt = 55f,
            expectedMagneticMaxUt = 160f,
            acRippleExpected = true,
            wirelessSignatureHint = "CustomLabSensor-99 Zigbee telemetry beacon",
            commonConcealmentHosts = "Desk underside",
            inspectionChecklist = "Inspect desk underside and power strip.",
            isActiveInDetector = true,
            isCustomUserEntry = true
        )
        val tracked = AiRecognizedDevice(
            objectName = "Electronic Box #7",
            concealmentHost = "Desk",
            threatLevel = "LOW",
            confidence = 72,
            explanation = "30 FPS track",
            mitigationStep = "Inspect",
            boxXMin = 0.40f,
            boxYMin = 0.42f,
            boxXMax = 0.56f,
            boxYMax = 0.54f,
            isLiveTracked = true,
            hasDarkApertureCore = true,
            shapeProfile = "Compact Rect Electronic Profile"
        )
        val sensor = SensorSnapshot(magnitudeUt = 88f, baselineUt = 42f, deltaUt = 46f, acRippleRmsUt = 2.4f)
        val matchingRf = listOf(
            WirelessSignalItem(
                id = "rf-1",
                nameOrSsid = "CustomLabSensor-99-Node",
                bssidOrMac = "DE:AD:BE:EF:00:01",
                rssiDbm = -48,
                frequencyMhz = 2405,
                protocol = "BLE / 2.4GHz",
                vendorHint = "Custom Lab",
                isHiddenSsid = false,
                threatLevel = "HIGH",
                riskReason = "Strong nearby beacon"
            )
        )

        val matchWithRf = DeviceSignatureMatcher.matchTrackedObject(
            tracked = tracked,
            nearbySpot = null,
            sensorSnapshot = sensor,
            wirelessSignals = matchingRf,
            activeSignatures = listOf(customSig)
        )
        val matchWithoutRf = DeviceSignatureMatcher.matchTrackedObject(
            tracked = tracked,
            nearbySpot = null,
            sensorSnapshot = sensor,
            wirelessSignals = emptyList(),
            activeSignatures = listOf(customSig)
        )

        assertNotNull(matchWithRf)
        assertNotNull(matchWithoutRf)
        assertEquals("custom_lab_99", matchWithRf!!.signature.id)
        assertTrue(
            "Expected dynamic RF token boost (${matchWithRf.matchScore}) > no-RF score (${matchWithoutRf!!.matchScore})",
            matchWithRf.matchScore > matchWithoutRf.matchScore
        )
        assertTrue(matchWithRf.matchedCues.any { it.contains("RF", ignoreCase = true) })
    }

    @Test
    fun rejectsPlainContrastRectangleWithNoSensorOrOpticalCorroboration() {
        val plainWallBlob = AiRecognizedDevice(
            objectName = "Motion Anchor #1",
            concealmentHost = "Bedroom",
            threatLevel = "LOW",
            confidence = 70,
            explanation = "Plain contrast edge",
            mitigationStep = "None",
            boxCenterX = 0.5f,
            boxCenterY = 0.5f,
            boxXMin = 0.40f,
            boxYMin = 0.40f,
            boxXMax = 0.60f,
            boxYMax = 0.60f,
            isLiveTracked = true,
            hasDarkApertureCore = false,
            shapeProfile = "Compact Rect Contour"
        )
        val baselineSensor = SensorSnapshot(
            magnitudeUt = 44f,
            baselineUt = 42f,
            deltaUt = 2f,
            acRippleRmsUt = 0.2f
        )

        val match = DeviceSignatureMatcher.matchTrackedObject(
            tracked = plainWallBlob,
            nearbySpot = null,
            sensorSnapshot = baselineSensor,
            wirelessSignals = emptyList(),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures
        )

        assertEquals(null, match)
    }

    @Test
    fun rejectsBenignHome5gAndBleSpeakerRfStopwordsAndSkipsMutedCatalogHydration() {
        val plainObject = AiRecognizedDevice(
            objectName = "Electronic Box #9",
            concealmentHost = "Living Room",
            threatLevel = "LOW",
            confidence = 70,
            explanation = "30 FPS track",
            mitigationStep = "Inspect",
            boxXMin = 0.40f,
            boxYMin = 0.42f,
            boxXMax = 0.56f,
            boxYMax = 0.54f,
            isLiveTracked = true,
            hasDarkApertureCore = true,
            shapeProfile = "Compact Rect Electronic Profile"
        )
        val benignSignals = listOf(
            WirelessSignalItem(
                id = "WIFI:11:22:33:44:55:66",
                nameOrSsid = "Home_5G",
                bssidOrMac = "11:22:33:44:55:66",
                rssiDbm = -58,
                frequencyMhz = 5180,
                protocol = "Wi-Fi 5GHz",
                vendorHint = "Standard IEEE 802.11 Transceiver",
                isHiddenSsid = false,
                threatLevel = "LOW",
                riskReason = "Normal ambient wireless infrastructure"
            ),
            WirelessSignalItem(
                id = "BLE:AA:BB:CC:DD:EE:FF",
                nameOrSsid = "BLE_Speaker",
                bssidOrMac = "AA:BB:CC:DD:EE:FF",
                rssiDbm = -62,
                frequencyMhz = 2402,
                protocol = "BLE 5.0",
                vendorHint = "BLE Peripheral Beacon",
                isHiddenSsid = false,
                threatLevel = "LOW",
                riskReason = "Normal ambient wireless infrastructure"
            )
        )
        val match = DeviceSignatureMatcher.matchTrackedObject(
            tracked = plainObject,
            nearbySpot = null,
            sensorSnapshot = SensorSnapshot(magnitudeUt = 44f, baselineUt = 42f, deltaUt = 2f, acRippleRmsUt = 0.2f),
            wirelessSignals = benignSignals,
            activeSignatures = DeviceSignatureCatalog.defaultSignatures
        )
        assertEquals("Benign Home_5G / BLE_Speaker must NEVER false-match surveillance signatures", null, match)

        // Muted signature in catalog must NOT hydrate AI detection
        val mutedUsbCatalog = DeviceSignatureCatalog.defaultSignatures.map {
            if (it.id == "cam_usb_wall_charger") it.copy(isActiveInDetector = false) else it
        }
        val rawAi = AiRecognizedDevice(
            objectName = "Suspicious USB Adapter",
            concealmentHost = "Wall Outlet",
            threatLevel = "CRITICAL",
            confidence = 91,
            explanation = "Pinhole beside USB port",
            mitigationStep = "",
            matchedSignatureId = "cam_usb_wall_charger",
            deviceCategory = "CONSUMER_ELECTRONICS",
            cameraVisualCues = ""
        )
        val hydrated = DeviceSignatureMatcher.hydrateAiDetectionWithCatalog(rawAi, mutedUsbCatalog)
        assertEquals("Muted catalog signature must not overwrite category", "CONSUMER_ELECTRONICS", hydrated.deviceCategory)
        assertEquals("Muted catalog signature must not inject cues", "", hydrated.cameraVisualCues)
    }
}
