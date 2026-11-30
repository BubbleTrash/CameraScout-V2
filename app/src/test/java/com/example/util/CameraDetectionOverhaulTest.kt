package com.example.util

import com.example.data.ai.AiObjectRecognitionService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CameraDetectionOverhaulTest {

    @Test
    fun parsesNativeThousandScaleBoundingBoxForVisibleSecurityCamera() {
        val json = """
            {
              "overallRisk": "HIGH",
              "sceneSummary": "Visible white indoor pan-tilt Wi-Fi security camera detected on shelf.",
              "detections": [
                {
                  "objectName": "Indoor Pan-Tilt Wi-Fi Security Camera",
                  "matchedSignatureId": "cam_indoor_pantilt_wifi",
                  "deviceCategory": "SECURITY_CAMERA",
                  "cameraVisualCues": "Glossy black circular lens face with surrounding IR LED ring on motorized base",
                  "concealmentHost": "Bookshelf",
                  "threatLevel": "HIGH",
                  "confidence": 94,
                  "electronicSignature": "2.4GHz Wi-Fi IP Camera + IR",
                  "shapeProfile": "Pan-Tilt Sphere",
                  "irSignalStatus": "Visible IR LED Ring",
                  "glintSignature": "Dark Circular Glass Camera Lens",
                  "estimatedRangeMeters": 1.4,
                  "explanation": "Clearly visible active security camera facing into the room.",
                  "mitigationStep": "Check status LED and power cable.",
                  "boxYMin": 200,
                  "boxXMin": 300,
                  "boxYMax": 600,
                  "boxXMax": 700
                }
              ]
            }
        """.trimIndent()

        val (summary, detections) = AiObjectRecognitionService.parseVisionResponseJson(
            jsonString = json,
            roomLocation = "Living Room",
            cameraZoomRatio = 1.0f
        )

        assertTrue(summary.contains("security camera", ignoreCase = true))
        assertEquals(1, detections.size)
        val cam = detections.first()
        assertEquals("SECURITY_CAMERA", cam.deviceCategory)
        assertEquals("HIGH", cam.threatLevel)
        assertEquals(94, cam.confidence)
        assertEquals(0.30f, cam.boxXMin, 0.001f)
        assertEquals(0.20f, cam.boxYMin, 0.001f)
        assertEquals(0.70f, cam.boxXMax, 0.001f)
        assertEquals(0.60f, cam.boxYMax, 0.001f)
        assertEquals(0.50f, cam.boxCenterX, 0.001f)
        assertEquals(0.40f, cam.boxCenterY, 0.001f)
    }

    @Test
    fun filtersEmptyScenesNonDevicePlaceholdersAndBogusFullFrameHallucinations() {
        val json = """
            {
              "overallRisk": "LOW",
              "sceneSummary": "",
              "detections": [
                {
                  "objectName": "Wall",
                  "deviceCategory": "CONSUMER_ELECTRONICS",
                  "concealmentHost": "Room",
                  "threatLevel": "LOW",
                  "confidence": 80,
                  "explanation": "Plain wall",
                  "mitigationStep": "None",
                  "boxYMin": 100,
                  "boxXMin": 100,
                  "boxYMax": 500,
                  "boxXMax": 500
                },
                {
                  "objectName": "Possible Hidden Device",
                  "deviceCategory": "HIDDEN_CAMERA",
                  "concealmentHost": "Entire Room",
                  "threatLevel": "MEDIUM",
                  "confidence": 68,
                  "explanation": "Uncertain full frame",
                  "mitigationStep": "Rescan",
                  "boxYMin": 10,
                  "boxXMin": 10,
                  "boxYMax": 990,
                  "boxXMax": 990
                }
              ]
            }
        """.trimIndent()

        val (summary, detections) = AiObjectRecognitionService.parseVisionResponseJson(
            jsonString = json,
            roomLocation = "Bedroom"
        )

        assertTrue(detections.isEmpty())
        assertTrue(summary.contains("Clear", ignoreCase = true))
    }

    @Test
    fun fillCenterCropRectMatchesLandscapeToPortraitAndPortraitToSquareViewports() {
        // 1080x1920 (0.5625 aspect) displayed in a 3:4 (0.75) viewfinder -> crops top & bottom symmetrically
        val portraitToBox = CameraFrameCaptureBuffer.computeFillCenterCropRect(
            sourceWidth = 1080,
            sourceHeight = 1920,
            viewportAspectRatio = 0.75f
        )
        assertEquals(0, portraitToBox.left)
        assertEquals(1080, portraitToBox.width())
        assertEquals(1440, portraitToBox.height())
        assertEquals(240, portraitToBox.top)

        // 1920x1080 (1.777 aspect) displayed in a 1:1 (1.0) square viewfinder -> crops left & right symmetrically
        val wideToSquare = CameraFrameCaptureBuffer.computeFillCenterCropRect(
            sourceWidth = 1920,
            sourceHeight = 1080,
            viewportAspectRatio = 1.0f
        )
        assertEquals(0, wideToSquare.top)
        assertEquals(1080, wideToSquare.width())
        assertEquals(1080, wideToSquare.height())
        assertEquals(420, wideToSquare.left)
    }

    @Test
    fun fillCenterViewportProjectionKeepsCenteredPointAndDropsCroppedMarginPoints() {
        // Oriented 1080x1920 in a 0.75 viewport -> visible Y band is [0.125 .. 0.875]
        val center = CameraFrameCaptureBuffer.projectNormalizedToFillCenterViewport(
            normX = 0.50f,
            normY = 0.50f,
            orientedWidth = 1080,
            orientedHeight = 1920,
            viewportAspectRatio = 0.75f
        )
        assertNotNull(center)
        assertEquals(0.50f, center!!.first, 0.002f)
        assertEquals(0.50f, center.second, 0.002f)

        // Point at normY = 0.05 is cropped out by FILL_CENTER -> returns null instead of clamping to top edge
        val croppedOut = CameraFrameCaptureBuffer.projectNormalizedToFillCenterViewport(
            normX = 0.50f,
            normY = 0.05f,
            orientedWidth = 1080,
            orientedHeight = 1920,
            viewportAspectRatio = 0.75f
        )
        assertNull(croppedOut)
    }

    @Test
    fun sensorRotationAndViewportMappingMaps90DegreeSensorCenterAccurately() {
        val mapped = RealTimeVisionAnalyzer.mapSensorToNormalizedViewport(
            rawX = 320f,
            rawY = 240f,
            bufferWidth = 640,
            bufferHeight = 480,
            rotationDegrees = 90,
            useFrontCamera = false,
            viewportAspectRatio = 0.75f
        )
        assertNotNull(mapped)
        assertEquals(0.50f, mapped!!.first, 0.01f)
        assertEquals(0.50f, mapped.second, 0.01f)
    }
}
