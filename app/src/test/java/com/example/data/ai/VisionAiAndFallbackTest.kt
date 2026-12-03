package com.example.data.ai

import com.example.core.clock.FakeMonotonicClock
import com.example.core.dispatchers.TestDispatcherProvider
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.WirelessSignalItem
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class VisionAiAndFallbackTest {

    @Test
    fun fenceTolerantJsonParserStripsMarkdownFencesAndHandlesJsonNullAndNanSafely() {
        val fencedJson = """
            ```json
            {
              "overallRisk": "HIGH",
              "sceneSummary": null,
              "detections": [
                {
                  "objectName": "Smoke Detector Pinhole Camera",
                  "matchedSignatureId": null,
                  "deviceCategory": "HIDDEN_CAMERA",
                  "cameraVisualCues": null,
                  "concealmentHost": "Ceiling",
                  "threatLevel": "CRITICAL",
                  "confidence": 89,
                  "estimatedRangeMeters": "NaN",
                  "explanation": "Recessed circular lens visible in vent grille",
                  "mitigationStep": null,
                  "boxYMin": 200,
                  "boxXMin": 300,
                  "boxYMax": 500,
                  "boxXMax": 600
                }
              ]
            }
            ```
        """.trimIndent()

        val (summary, detections) = AiObjectRecognitionService.parseVisionResponseJson(
            jsonString = fencedJson,
            roomLocation = "Guest Bedroom",
            cameraZoomRatio = 3.0f
        )

        assertFalse("Summary must never be literal 'null'", summary.equals("null", ignoreCase = true))
        assertTrue(summary.contains("camera", ignoreCase = true))
        assertEquals(1, detections.size)
        val dev = detections.first()
        assertNull("matchedSignatureId null must parse as Kotlin null", dev.matchedSignatureId)
        assertEquals("", dev.cameraVisualCues)
        assertFalse("mitigationStep must not become literal 'null'", dev.mitigationStep.equals("null", ignoreCase = true))
        assertEquals("NaN estimatedRangeMeters must fall back honestly to 0f", 0f, dev.estimatedRangeMeters, 0.001f)

        val fencedCropJson = """
            ```json
            {
              "confirmed": true,
              "refinedName": null,
              "deviceCategory": "HIDDEN_CAMERA",
              "threatLevel": "CRITICAL",
              "refinedConfidence": 94,
              "visualEvidence": "Dark 2mm circular optic centered inside smoke vent"
            }
            ```
        """.trimIndent()
        val verified = AiObjectRecognitionService.parseCropVerificationJson(fencedCropJson, dev)
        assertNotNull(verified)
        assertEquals("Smoke Detector Pinhole Camera", verified!!.objectName)
        assertTrue(verified.explanation.contains("2x Crop Verified"))
    }

    @Test
    fun autoHybridRoutingSelectsFlashLiteForLiveSweepsAndFlashDeepForManualScans() {
        assertTrue(
            AiObjectRecognitionService.resolveUseFastModel(
                precisionMode = AiModelPrecisionMode.AUTO_HYBRID,
                cadenceMode = AiScanCadenceMode.BALANCED_LIVE,
                isContinuousBackground = true
            )
        )
        assertFalse(
            AiObjectRecognitionService.resolveUseFastModel(
                precisionMode = AiModelPrecisionMode.AUTO_HYBRID,
                cadenceMode = AiScanCadenceMode.BALANCED_LIVE,
                isContinuousBackground = false
            )
        )
        assertFalse(
            AiObjectRecognitionService.resolveUseFastModel(
                precisionMode = AiModelPrecisionMode.GEMINI_FLASH_DEEP,
                cadenceMode = AiScanCadenceMode.RAPID_SWEEP,
                isContinuousBackground = true
            )
        )
        assertTrue(
            AiObjectRecognitionService.resolveUseFastModel(
                precisionMode = AiModelPrecisionMode.GEMINI_LITE_TURBO,
                cadenceMode = AiScanCadenceMode.MANUAL_DEEP,
                isContinuousBackground = false
            )
        )
    }

    @Test
    fun pass2CropVerificationRunsConcurrentlyOffMainAndFiltersRejectedFalsePositives() = runTest {
        val dispatchers = TestDispatcherProvider(testScheduler)
        val service = AiObjectRecognitionService(dispatchers = dispatchers)

        val candidateA = AiRecognizedDevice(
            objectName = "Distant Dome Camera A",
            concealmentHost = "Ceiling",
            threatLevel = "HIGH",
            confidence = 70,
            explanation = "Small ceiling fixture",
            mitigationStep = "Inspect",
            boxXMin = 0.10f, boxYMin = 0.10f, boxXMax = 0.22f, boxYMax = 0.22f,
            deviceCategory = "SECURITY_CAMERA"
        )
        val candidateB = candidateA.copy(
            objectName = "Wall Screw False Positive B",
            boxXMin = 0.70f, boxYMin = 0.10f, boxXMax = 0.80f, boxYMax = 0.20f
        )

        val startVirtualMs = currentTime
        val verified = service.verifyCandidatesInParallel(
            candidates = listOf(candidateA, candidateB),
            maxCandidatesToVerify = 2
        ) { dev ->
            delay(500L) // If run sequentially this would take 1,000 ms; in parallel it takes 500 ms!
            if (dev.objectName.contains("False Positive")) {
                Result.success(null)
            } else {
                Result.success(dev.copy(confidence = 92, explanation = "${dev.explanation} • 2x Crop Verified"))
            }
        }
        val elapsedVirtualMs = currentTime - startVirtualMs

        assertEquals("Pass-2 crops must execute concurrently (500ms, not 1000ms)", 500L, elapsedVirtualMs)
        assertEquals(1, verified.size)
        assertEquals("Distant Dome Camera A", verified.first().objectName)
        assertEquals(92, verified.first().confidence)
    }

    @Test
    fun monotonicExponentialBackoffScales5sTo60sAndResetsCleanly() {
        val clock = FakeMonotonicClock(currentUptimeMs = 1_000L)
        val service = AiObjectRecognitionService(clock = clock)

        assertFalse(service.isInErrorBackoff())
        assertEquals(5_000L, service.recordCloudFailure())
        assertTrue(service.isInErrorBackoff())
        assertEquals(5_000L, service.remainingBackoffMs())

        clock.advanceByMs(5_001L)
        assertFalse(service.isInErrorBackoff())

        assertEquals(10_000L, service.recordCloudFailure())
        assertEquals(20_000L, service.recordCloudFailure())
        assertEquals(40_000L, service.recordCloudFailure())
        assertEquals(60_000L, service.recordCloudFailure())
        assertEquals(60_000L, service.recordCloudFailure()) // capped at 60s

        service.resetBackoff()
        assertFalse(service.isInErrorBackoff())
        assertEquals(0L, service.remainingBackoffMs())
    }

    @Test
    fun offlineFallbackReturnsEmptyOnQuietRoomAndCorroboratesRealMultiSensorLocks() = runTest {
        val clock = FakeMonotonicClock(currentUptimeMs = 5_000L)
        val dispatchers = TestDispatcherProvider(testScheduler)
        val service = AiObjectRecognitionService(
            appContext = null,
            clock = clock,
            dispatchers = dispatchers,
            activeSignaturesProvider = { DeviceSignatureCatalog.defaultSignatures }
        )

        // 1. Quiet room offline -> MUST return 0 detections (zero false positives)
        val quietResult = service.analyzeFrame(
            frameJpeg = byteArrayOf(1, 2, 3),
            width = 1280,
            height = 720,
            roomLocation = "Hotel Room 412",
            telemetryContext = VisionTelemetryContext(
                opticalHotspots = emptyList(),
                currentMagneticUt = 45f,
                magneticDeltaUt = 2f,
                acRippleRmsUt = 0.2f,
                wirelessSignals = emptyList()
            ),
            activeCatalogDigest = "",
            useFastModel = true
        ).getOrThrow()

        assertTrue(quietResult.fromOfflineFallback)
        assertTrue("Quiet room must yield 0 fallback detections", quietResult.devices.isEmpty())

        // 2. Corroborated IR hotspot + magnetic anomaly + Hikvision RF offline -> produces grounded local detection
        val irSpot = OpticalAnomalyPoint(
            normalizedX = 0.52f,
            normalizedY = 0.34f,
            intensity = 0.94f,
            isSpecularGlint = false,
            signatureKind = "IR_SIGNAL",
            label = "850nm IR Emitter",
            estimatedRangeMeters = 0f
        )
        val hikWifi = WirelessSignalItem(
            id = "WIFI:C0:56:E3:AA:BB:CC",
            nameOrSsid = "HikCam_Lobby",
            bssidOrMac = "C0:56:E3:AA:BB:CC",
            rssiDbm = -44,
            frequencyMhz = 2437,
            protocol = "Wi-Fi 2.4GHz",
            vendorHint = "Hikvision Digital Technology",
            isHiddenSsid = false,
            threatLevel = "CRITICAL",
            riskReason = "High-proximity IP camera"
        )
        val corroboratedResult = service.analyzeFrame(
            frameJpeg = byteArrayOf(1, 2, 3),
            width = 1280,
            height = 720,
            roomLocation = "Hotel Room 412",
            telemetryContext = VisionTelemetryContext(
                opticalHotspots = listOf(irSpot),
                currentMagneticUt = 92f,
                magneticDeltaUt = 44f,
                acRippleRmsUt = 2.6f,
                wirelessSignals = listOf(hikWifi)
            ),
            activeCatalogDigest = "",
            useFastModel = false
        ).getOrThrow()

        assertTrue(corroboratedResult.fromOfflineFallback)
        assertEquals(1, corroboratedResult.devices.size)
        val detected = corroboratedResult.devices.first()
        assertNotNull("Expected catalog signature match", detected.matchedSignatureId)
        assertTrue(detected.threatLevel == "HIGH" || detected.threatLevel == "CRITICAL")
        assertEquals(0.52f, detected.boxCenterX, 0.02f)

        // 3. Offline OUI intel lookup identifies Hikvision & Safety Locator has no hardcoded San Francisco
        val intel = service.lookupThreatIntel("C0:56:E3:11:22:33").getOrThrow()
        assertTrue(intel.isOfflineFallback)
        assertTrue(intel.answerText.contains("Hikvision", ignoreCase = true))

        val safety = service.locateSafetyResources("Austin, TX").getOrThrow()
        assertTrue(safety.isOfflineFallback)
        assertFalse(safety.answerText.contains("San Francisco", ignoreCase = true))
        assertTrue(safety.answerText.contains("Austin, TX"))
    }

    @Test
    fun offlineFallbackDropsUncorroboratedPassiveSpecularGlintsWithoutHallucinatingDomeCctv() = runTest {
        val fallback = OnDeviceVisionFallback()
        val passiveGlint = OpticalAnomalyPoint(
            normalizedX = 0.78f,
            normalizedY = 0.62f,
            intensity = 0.90f,
            isSpecularGlint = true,
            signatureKind = "CAMERA_GLINT",
            label = "Lens Glint",
            estimatedRangeMeters = 0f
        )

        // Uncorroborated passive specular highlights (e.g. glossy gym kettlebells under ceiling lights)
        // with baseline magnetics and zero suspicious RF MUST NOT fabricate Dome/Turret CCTV targets.
        val result = fallback.analyze(
            roomLocation = "Master Suite",
            telemetryContext = VisionTelemetryContext(
                opticalHotspots = listOf(passiveGlint),
                currentMagneticUt = 46f,
                magneticDeltaUt = 1.5f,
                acRippleRmsUt = 0.2f,
                wirelessSignals = emptyList()
            ),
            activeSignatures = DeviceSignatureCatalog.defaultSignatures,
            nowUptimeMs = 8_000L
        )
        assertTrue(
            "Uncorroborated passive specular glint must yield 0 offline detections (got ${result.devices})",
            result.devices.isEmpty()
        )
    }
}
