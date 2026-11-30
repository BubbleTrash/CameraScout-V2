package com.example.data.ai

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.GroundedIntelResult
import com.example.data.model.GroundingSourceLink
import com.example.util.formatUs
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.LatLng
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.ToolConfig
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.retrievalConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.util.Locale

class AiObjectRecognitionService {

    private val recognitionSchema = Schema.obj(
        properties = mapOf(
            "overallRisk" to Schema.enumeration(
                values = listOf("LOW", "MEDIUM", "HIGH", "CRITICAL"),
                description = "Overall surveillance risk level found in this camera frame (LOW if no cameras or surveillance devices are clearly visible)"
            ),
            "sceneSummary" to Schema.string(
                description = "Concise factual summary of what is actually visible. If no camera or target device is clearly present, explicitly state 'No cameras or surveillance devices detected in frame.'"
            ),
            "detections" to Schema.array(
                items = Schema.obj(
                    properties = mapOf(
                        "objectName" to Schema.string(
                            description = "Specific name of the visible camera or device (e.g., 'Dome CCTV Security Camera', 'Indoor Pan-Tilt Wi-Fi Camera', 'Bullet IP Security Camera', 'USB Wall Charger Pinhole Camera', 'Webcam', 'Video Doorbell')"
                        ),
                        "matchedSignatureId" to Schema.string(
                            description = "Exact [id] from the CameraScout Visual Signature Database if matched (e.g., cam_cctv_dome_security, cam_bullet_ip_security, cam_indoor_pantilt_wifi, cam_usb_wall_charger), or empty string if unmatched"
                        ),
                        "deviceCategory" to Schema.enumeration(
                            values = listOf(
                                "SECURITY_CAMERA",
                                "HIDDEN_CAMERA",
                                "LISTENING_DEVICE",
                                "TRACKER_RF_BUG",
                                "CONSUMER_ELECTRONICS",
                                "NETWORK_INFRASTRUCTURE",
                                "SMART_HOME_SENSOR"
                            ),
                            description = "Primary device category. Use SECURITY_CAMERA for any visible working security camera, CCTV dome/bullet/turret cam, Wi-Fi indoor cam, baby monitor cam, doorbell cam, or webcam. Use HIDDEN_CAMERA for covert/pinhole cameras."
                        ),
                        "cameraVisualCues" to Schema.string(
                            description = "Concrete visual evidence actually seen in the photo (e.g., 'black circular glass camera lens centered in white dome with IR LED ring', 'swivel mount bullet barrel with dark front optic and status LED')"
                        ),
                        "concealmentHost" to Schema.string(
                            description = "Where the camera or device is mounted or located (e.g., 'Ceiling mount', 'Shelf', 'Wall bracket', 'Wall outlet')"
                        ),
                        "threatLevel" to Schema.enumeration(
                            values = listOf("LOW", "MEDIUM", "HIGH", "CRITICAL"),
                            description = "HIGH for visible working security cameras, CRITICAL for covert hidden cameras or listening bugs, MEDIUM for unverified concealment hosts, LOW for benign consumer electronics"
                        ),
                        "confidence" to Schema.integer(
                            description = "Honest calibrated confidence 0 to 100 based solely on visual clarity in the frame. Do not include guesses below 60."
                        ),
                        "electronicSignature" to Schema.string(
                            description = "Likely hardware/electronic profile (e.g., 'Active IP Security Camera / CMOS + IR', 'Wired PoE CCTV', 'Wi-Fi IoT Camera Module')"
                        ),
                        "shapeProfile" to Schema.string(
                            description = "Observed physical housing geometry (e.g., 'Dome Security Housing', 'Bullet Camera Barrel', 'Pan-Tilt Sphere', 'Compact Cube', 'Wall Plate')"
                        ),
                        "irSignalStatus" to Schema.string(
                            description = "Observed infrared LED ring or status LED (e.g., 'Visible IR LED Ring Around Lens', 'Active Status LED', 'Passive / No Visible IR')"
                        ),
                        "glintSignature" to Schema.string(
                            description = "Observed optical glass lens or bezel reflection (e.g., 'Dark Circular Glass Camera Lens', 'Smoked Acrylic Dome', 'Pinpoint Specular Reflection')"
                        ),
                        "estimatedRangeMeters" to Schema.double(
                            description = "Estimated distance from phone to object in meters (0.2 to 12.0)"
                        ),
                        "explanation" to Schema.string(
                            description = "Brief factual justification of why this specific object in the image is a camera or target device"
                        ),
                        "mitigationStep" to Schema.string(
                            description = "Practical next verification step for the user"
                        ),
                        "boxYMin" to Schema.integer(
                            description = "Tight bounding box TOP edge in normalized 0..1000 integer coordinates (0 = top of image, 1000 = bottom)"
                        ),
                        "boxXMin" to Schema.integer(
                            description = "Tight bounding box LEFT edge in normalized 0..1000 integer coordinates (0 = left edge, 1000 = right edge)"
                        ),
                        "boxYMax" to Schema.integer(
                            description = "Tight bounding box BOTTOM edge in normalized 0..1000 integer coordinates (must be > boxYMin)"
                        ),
                        "boxXMax" to Schema.integer(
                            description = "Tight bounding box RIGHT edge in normalized 0..1000 integer coordinates (must be > boxXMin)"
                        )
                    ),
                    optionalProperties = listOf(
                        "matchedSignatureId",
                        "cameraVisualCues",
                        "electronicSignature",
                        "shapeProfile",
                        "irSignalStatus",
                        "glintSignature",
                        "estimatedRangeMeters"
                    )
                ),
                description = "ONLY clearly visible target cameras, listening devices, or requested electronics. Return an EMPTY array [] if none are unmistakably visible in the frame."
            )
        )
    )

    private val visionModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = generationConfig {
                temperature = 0.1f
                responseMimeType = "application/json"
                responseSchema = recognitionSchema
            }
        )
    }

    private val fastRealtimeVisionModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.5-flash-lite",
            generationConfig = generationConfig {
                temperature = 0.1f
                responseMimeType = "application/json"
                responseSchema = recognitionSchema
            }
        )
    }

    private val cropVerificationSchema = Schema.obj(
        properties = mapOf(
            "confirmed" to Schema.boolean(
                description = "True ONLY if this zoomed high-resolution close-up unmistakably shows a real camera lens, security camera housing, hidden pinhole camera, or surveillance bug. False for ordinary screws, wall marks, shadows, blank outlets, vents without lenses, or furniture."
            ),
            "refinedName" to Schema.string(
                description = "More specific device name visible in the zoomed crop (e.g., 'Ceiling Dome CCTV Camera', 'Indoor Pan-Tilt Wi-Fi Camera', 'USB Charger Pinhole Lens')"
            ),
            "deviceCategory" to Schema.enumeration(
                values = listOf(
                    "SECURITY_CAMERA",
                    "HIDDEN_CAMERA",
                    "LISTENING_DEVICE",
                    "TRACKER_RF_BUG",
                    "CONSUMER_ELECTRONICS",
                    "NETWORK_INFRASTRUCTURE",
                    "SMART_HOME_SENSOR"
                ),
                description = "Confirmed device category based on the zoomed crop"
            ),
            "threatLevel" to Schema.enumeration(
                values = listOf("LOW", "MEDIUM", "HIGH", "CRITICAL"),
                description = "Confirmed threat level (HIGH for visible working security camera, CRITICAL for covert hidden camera/bug)"
            ),
            "refinedConfidence" to Schema.integer(
                description = "Calibrated confidence 0..100 after inspecting the zoomed high-resolution crop"
            ),
            "visualEvidence" to Schema.string(
                description = "Specific close-up optical evidence observed (e.g., 'circular dark glass lens barrel with 6 IR LEDs')"
            )
        ),
        optionalProperties = listOf("refinedName", "visualEvidence")
    )

    private val cropVerificationModel by lazy {
        Firebase.ai.generativeModel(
            modelName = "gemini-3.8-flash",
            generationConfig = generationConfig {
                temperature = 0.1f
                responseMimeType = "application/json"
                responseSchema = cropVerificationSchema
            }
        )
    }

    // Grounded with Google Search (gemini-3.8-flash + Tool.googleSearch())
    private val googleSearchGroundedModel by lazy {
        Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = "gemini-3.8-flash",
            tools = listOf(Tool.googleSearch())
        )
    }

    suspend fun analyzeCameraFrame(
        bitmap: Bitmap,
        roomLocation: String,
        filterModeName: String,
        opticalHotspotsCount: Int,
        currentMagneticUt: Float,
        useFastModel: Boolean = false,
        targetFilterFocus: String = "CAMERAS_AND_BUGS_ONLY",
        cameraZoomRatio: Float = 1.0f,
        activeWirelessSummary: String = "2.4GHz/5GHz Wi-Fi & BLE Active",
        signatureCatalogDigest: String = ""
    ): Result<Pair<String, List<AiRecognizedDevice>>> {
        return try {
            val maxDim = if (useFastModel) 896 else 1024
            val scaledBitmap = scaleBitmapUnderLimit(bitmap, maxDim)
            val response = try {
                val focusInstruction = when (targetFilterFocus) {
                    "CAMERAS_AND_BUGS_ONLY" -> """
                        TARGET SCOPE — CAMERAS & SURVEILLANCE DEVICES ONLY:
                        1. VISIBLE WORKING SECURITY CAMERAS (category = SECURITY_CAMERA, threatLevel = HIGH):
                           Detect ANY visible security camera, CCTV dome or turret camera, bullet/box IP camera, indoor pan-tilt or tabletop Wi-Fi camera (Wyze, Ring, Nest, Arlo, Blink, Eufy, Tapo, Reolink, Hikvision, Dahua, Amcrest, UniFi, Xiaomi), video doorbell, baby monitor camera, webcam, dashcam, action camera, or standalone camera lens/IR-LED ring.
                        2. HIDDEN / COVERT CAMERAS (category = HIDDEN_CAMERA, threatLevel = CRITICAL):
                           Detect pinhole cameras inside USB chargers, smoke detectors, digital clocks, outlets, vents, screws, coat hooks, mirrors, or mini black Wi-Fi cubes ONLY when an actual lens aperture, dark glass eye, or IR LED array is visually discernible.
                        3. LISTENING DEVICES / RF TRACKERS (category = LISTENING_DEVICE or TRACKER_RF_BUG):
                           Detect standalone audio bugs, voice recorders, or covert GPS/BLE trackers ONLY if clearly visible.
                        DO NOT report ordinary household objects (walls, ceilings, doors, blinds, furniture, light bulbs, lamps, TVs, outlets without lenses, smoke alarms without visible lenses, cups, plants, shadows) in this mode!
                    """.trimIndent()
                    "CONCEALMENT_HOSTS" -> """
                        TARGET SCOPE — CAMERAS & HIGH-RISK CONCEALMENT HOSTS:
                        Detect any visible security camera (SECURITY_CAMERA) or hidden camera (HIDDEN_CAMERA) first, plus close-up views of common concealment fixtures (smoke detectors, bedside digital clocks, USB wall chargers, air vents, corner PIR sensors) that warrant lens inspection. Do NOT label bare walls, furniture, or room clutter.
                    """.trimIndent()
                    "HIGH_THREAT_ONLY" -> """
                        TARGET SCOPE — CONFIRMED CAMERAS & HIGH-CONFIDENCE THREATS ONLY:
                        Report ONLY clearly visible working security cameras (SECURITY_CAMERA), confirmed hidden/pinhole cameras (HIDDEN_CAMERA), or visible listening bugs (LISTENING_DEVICE) with confidence >= 75. Return an empty array [] for everything else.
                    """.trimIndent()
                    else -> """
                        TARGET SCOPE — ALL CAMERAS & VISIBLE ELECTRONICS:
                        Prioritize detecting any visible working security cameras (SECURITY_CAMERA) and hidden cameras (HIDDEN_CAMERA), then clearly visible consumer electronics (routers, smart speakers, TVs, laptops, phones, smart sensors). NEVER label non-electronic items (walls, doors, furniture, shadows, textiles, plants).
                    """.trimIndent()
                }

                val catalogSection = if (signatureCatalogDigest.isNotBlank()) {
                    """
                    REFERENCE VISUAL SIGNATURES (match exact [id] in matchedSignatureId only when the object genuinely matches):
                    $signatureCatalogDigest
                    """.trimIndent()
                } else {
                    ""
                }

                val promptText = """
                    You are CameraScout's precision forensic vision detector inspecting a real smartphone camera frame in "$roomLocation" (Filter: $filterModeName, Zoom: ${cameraZoomRatio.formatUs(1)}x).
                    Auxiliary sensor context (supporting context only — NEVER invent a visual object just because a sensor reading is non-zero):
                    - Optical IR/Glint cues in frame: $opticalHotspotsCount
                    - Ambient magnetometer reading: ${currentMagneticUt.formatUs(1)} uT
                    - Nearby wireless context: $activeWirelessSummary

                    $focusInstruction

                    $catalogSection

                    STRICT GROUNDING & ANTI-HALLUCINATION RULES:
                    1. INSPECT THE ENTIRE IMAGE CAREFULLY for real camera lenses (dark circular glass optics, smoked domes, security camera housings, pan-tilt heads, swivel brackets, IR LED rings around lenses, camera status LEDs). If a working security camera is visible ANYWHERE in the frame — close-up, angled, mounted on a wall/ceiling, or sitting on a desk/shelf — you MUST detect it accurately with a tight bounding box around the entire camera body.
                    2. ZERO FALSE POSITIVES: If NO target camera or device is clearly and unmistakably visible in the image, return an EMPTY "detections" array ([]) and set "overallRisk" to "LOW". NEVER guess, hallucinate, or label plain walls, ceilings, doorframes, curtains, shadows, light fixtures, or ordinary furniture as cameras or bugs.
                    3. BOUNDING BOX FORMAT: Return tight integer coordinates in 0..1000 scale: boxYMin (top), boxXMin (left), boxYMax (bottom), boxXMax (right). Ensure the box tightly frames the actual object you see.
                """.trimIndent()

                val activeModel = if (useFastModel) fastRealtimeVisionModel else visionModel
                withTimeout(45_000L) {
                    activeModel.generateContent(
                        content {
                            image(scaledBitmap)
                            text(promptText)
                        }
                    )
                }
            } finally {
                if (scaledBitmap !== bitmap && !scaledBitmap.isRecycled) {
                    scaledBitmap.recycle()
                }
            }

            val jsonString = response.text ?: throw IllegalStateException("AI Vision model returned an empty response.")
            val parsed = parseVisionResponseJson(
                jsonString = jsonString,
                roomLocation = roomLocation,
                cameraZoomRatio = cameraZoomRatio
            )
            Result.success(parsed)
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "AI frame recognition timed out", e)
            Result.failure(IllegalStateException("AI Vision timed out. Check connection and try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "AI frame recognition failed", e)
            Result.failure(e)
        }
    }

    /**
     * Two-pass high-resolution ROI crop re-verification for small/distant (`boxArea < 4.5%`) or
     * borderline (`confidence 58..76%`) camera candidates. Crops the region directly from the
     * full-resolution [fullBitmap] with surrounding housing context so Gemini 3.8 Flash can inspect
     * fine lens/IR details, boosting true cameras and rejecting false positives.
     */
    suspend fun verifySmallOrBorderlineCandidates(
        fullBitmap: Bitmap,
        candidates: List<AiRecognizedDevice>,
        roomLocation: String,
        maxCandidatesToVerify: Int = 2
    ): List<AiRecognizedDevice> {
        if (candidates.isEmpty() || fullBitmap.isRecycled || fullBitmap.width < 120 || fullBitmap.height < 120) {
            return candidates
        }
        val verifiedOutput = mutableListOf<AiRecognizedDevice>()
        var verifiedCount = 0

        for (candidate in candidates) {
            if (verifiedCount >= maxCandidatesToVerify || !needsCropReVerification(candidate)) {
                verifiedOutput.add(candidate)
                continue
            }
            verifiedCount++
            val cropResult = verifySingleCandidateCrop(fullBitmap, candidate, roomLocation)
            cropResult.fold(
                onSuccess = { maybeVerified ->
                    // null means Pass 2 explicitly rejected a false positive — omit it!
                    if (maybeVerified != null) {
                        verifiedOutput.add(maybeVerified)
                    }
                },
                onFailure = { err ->
                    // Network or timeout issue on Pass 2: gracefully preserve Pass 1 candidate
                    Log.w(TAG, "Pass-2 ROI verification skipped for ${candidate.objectName}: ${err.localizedMessage}")
                    verifiedOutput.add(candidate)
                }
            )
        }
        return verifiedOutput
    }

    private suspend fun verifySingleCandidateCrop(
        fullBitmap: Bitmap,
        candidate: AiRecognizedDevice,
        roomLocation: String
    ): Result<AiRecognizedDevice?> {
        val rect = computeExpandedCropRect(
            bitmapWidth = fullBitmap.width,
            bitmapHeight = fullBitmap.height,
            device = candidate
        )
        if (rect.width() < 24 || rect.height() < 24) {
            return Result.success(candidate)
        }
        var cropped: Bitmap? = null
        var scaled: Bitmap? = null
        return try {
            cropped = Bitmap.createBitmap(fullBitmap, rect.left, rect.top, rect.width(), rect.height())
            scaled = scaleBitmapUnderLimit(cropped, 768)
            val prompt = """
                You are performing a 2x zoomed close-up forensic verification crop inside "$roomLocation".
                Initial full-frame detection candidate: "${candidate.objectName}" (category: ${candidate.deviceCategory}, initial confidence: ${candidate.confidence}%).
                Inspect this zoomed crop closely for an actual optical camera lens (dark circular glass eye, smoked CCTV dome, IR LED ring, bullet/pan-tilt security camera body, or covert pinhole lens) or surveillance bug.
                - Set "confirmed": true ONLY if a real camera or surveillance device is genuinely visible in this close-up.
                - Set "confirmed": false if this close-up reveals an ordinary screw, dark shadow, blank outlet hole, wall mark, light fixture, or benign non-camera household item.
            """.trimIndent()

            val response = withTimeout(20_000L) {
                cropVerificationModel.generateContent(
                    content {
                        image(scaled)
                        text(prompt)
                    }
                )
            }
            val json = response.text ?: throw IllegalStateException("Empty crop verification response")
            Result.success(parseCropVerificationJson(json, candidate))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            if (scaled != null && scaled !== cropped && !scaled.isRecycled) {
                scaled.recycle()
            }
            if (cropped != null && !cropped.isRecycled) {
                cropped.recycle()
            }
        }
    }

    /**
     * Queries up-to-date device/MAC/SSID hardware signatures and counter-surveillance advisories
     * grounded with live Google Search (`Tool.googleSearch()`).
     */
    suspend fun lookupThreatWithGoogleSearch(query: String): Result<GroundedIntelResult> {
        return try {
            val prompt = """
                You are a counter-surveillance hardware and wireless security analyst.
                Use Google Search to investigate this device, SSID, MAC OUI vendor, or hidden camera model: "$query".
                Explain:
                1. Whether this hardware/SSID is associated with hidden cameras, IoT video modules, or benign smart home electronics.
                2. Specific infrared (850nm/940nm), optical lens reflection, or RF/magnetic indicators to verify it physically.
                3. Recommended privacy remediation steps.
            """.trimIndent()

            val response = withTimeout(60_000L) {
                googleSearchGroundedModel.generateContent(prompt)
            }
            val text = response.text?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Google Search grounded lookup returned an empty response.")

            val metadata = response.candidates.firstOrNull()?.groundingMetadata
            val queries = metadata?.webSearchQueries.orEmpty()
            val renderedHtml = metadata?.searchEntryPoint?.renderedContent
            val sources = mutableListOf<GroundingSourceLink>()

            metadata?.groundingChunks?.forEach { chunk ->
                val web = chunk.web
                if (web != null && !web.uri.isNullOrBlank()) {
                    sources.add(
                        GroundingSourceLink(
                            title = web.title?.takeIf { it.isNotBlank() } ?: web.uri.orEmpty(),
                            uri = web.uri.orEmpty(),
                            isMapsPlace = false
                        )
                    )
                }
            }

            Result.success(
                GroundedIntelResult(
                    answerText = text,
                    searchQueries = queries,
                    sources = sources,
                    searchSuggestionsHtml = renderedHtml
                )
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Google Search grounding timed out", e)
            Result.failure(IllegalStateException("Google Search threat lookup timed out after 60 seconds."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Google Search grounding failed", e)
            Result.failure(e)
        }
    }

    /**
     * Finds nearby physical security, law enforcement, or TSCM (Technical Surveillance Counter-Measures)
     * resources grounded with Google Maps (`Tool.googleMaps()`).
     */
    suspend fun findSafetyHelpWithGoogleMaps(
        locationQuery: String,
        latitude: Double? = null,
        longitude: Double? = null
    ): Result<GroundedIntelResult> {
        return try {
            val toolConfig = if (latitude != null && longitude != null) {
                ToolConfig(
                    retrievalConfig = retrievalConfig {
                        this.latLng = LatLng(latitude, longitude)
                    }
                )
            } else {
                null
            }

            val mapsModel = Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
                modelName = "gemini-3.8-flash",
                tools = listOf(Tool.googleMaps()),
                toolConfig = toolConfig
            )

            val prompt = """
                A traveler or resident conducting a privacy and hidden camera inspection needs local assistance or safe relocation options for: "$locationQuery".
                Using Google Maps, list relevant nearby police precincts, security investigation offices, electronics inspection services, or 24-hour safe hotels/places with their addresses and operating details.
            """.trimIndent()

            val response = withTimeout(60_000L) {
                mapsModel.generateContent(prompt)
            }
            val text = response.text?.takeIf { it.isNotBlank() }
                ?: throw IllegalStateException("Google Maps grounded lookup returned an empty response.")

            val metadata = response.candidates.firstOrNull()?.groundingMetadata
            val sources = mutableListOf<GroundingSourceLink>()
            metadata?.groundingChunks?.forEach { chunk ->
                val maps = chunk.maps
                if (maps != null && !maps.uri.isNullOrBlank()) {
                    sources.add(
                        GroundingSourceLink(
                            title = maps.title?.takeIf { it.isNotBlank() } ?: "Google Maps Place",
                            uri = maps.uri.orEmpty(),
                            isMapsPlace = true,
                            placeId = maps.placeId
                        )
                    )
                }
            }

            Result.success(
                GroundedIntelResult(
                    answerText = text,
                    sources = sources
                )
            )
        } catch (e: TimeoutCancellationException) {
            Log.e(TAG, "Google Maps grounding timed out", e)
            Result.failure(IllegalStateException("Google Maps lookup timed out after 60 seconds."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Google Maps grounding failed", e)
            Result.failure(e)
        }
    }

    private fun scaleBitmapUnderLimit(source: Bitmap, maxDimension: Int): Bitmap {
        val width = source.width
        val height = source.height
        if (width <= maxDimension && height <= maxDimension) return source
        val ratio = width.toFloat() / height.toFloat()
        val (targetW, targetH) = if (width > height) {
            maxDimension to (maxDimension / ratio).toInt().coerceAtLeast(1)
        } else {
            (maxDimension * ratio).toInt().coerceAtLeast(1) to maxDimension
        }
        return Bitmap.createScaledBitmap(source, targetW, targetH, true)
    }

    companion object {
        private const val TAG = "AiRecognitionService"

        /**
         * Pure JSON parser for Gemini Vision structured output supporting both native `0..1000`
         * integer coordinates and legacy `0.0..1.0` float coordinates, with strict sanity filtering
         * against empty/degenerate boxes and non-object filler responses.
         */
        fun parseVisionResponseJson(
            jsonString: String,
            roomLocation: String,
            cameraZoomRatio: Float = 1.0f
        ): Pair<String, List<AiRecognizedDevice>> {
            val root = JSONObject(jsonString)
            val arr = root.optJSONArray("detections")
            val list = mutableListOf<AiRecognizedDevice>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val rawName = obj.optString("objectName", "").trim()
                    if (rawName.isBlank() || isNonDetectionPlaceholder(rawName)) continue

                    val confidence = obj.optInt("confidence", 0).coerceIn(0, 100)
                    if (confidence < 45) continue

                    val rawXMinVal = obj.optDouble("boxXMin", Double.NaN)
                    val rawYMinVal = obj.optDouble("boxYMin", Double.NaN)
                    val rawXMaxVal = obj.optDouble("boxXMax", Double.NaN)
                    val rawYMaxVal = obj.optDouble("boxYMax", Double.NaN)

                    // Determine if model returned 0..1000 coordinates or 0..1 coordinates
                    val coords = listOf(rawXMinVal, rawYMinVal, rawXMaxVal, rawYMaxVal).filter { !it.isNaN() }
                    val isThousandScale = coords.any { it > 1.05 }

                    var xMin = normalizeCoord(rawXMinVal, isThousandScale, 0.35f)
                    var yMin = normalizeCoord(rawYMinVal, isThousandScale, 0.35f)
                    var xMax = normalizeCoord(rawXMaxVal, isThousandScale, 0.65f)
                    var yMax = normalizeCoord(rawYMaxVal, isThousandScale, 0.65f)

                    if (xMax < xMin) {
                        val tmp = xMin; xMin = xMax; xMax = tmp
                    }
                    if (yMax < yMin) {
                        val tmp = yMin; yMin = yMax; yMax = tmp
                    }
                    if (xMax - xMin < 0.05f) {
                        val mid = (xMin + xMax) * 0.5f
                        xMin = (mid - 0.05f).coerceIn(0.01f, 0.90f)
                        xMax = (mid + 0.05f).coerceIn(xMin + 0.05f, 0.99f)
                    }
                    if (yMax - yMin < 0.05f) {
                        val mid = (yMin + yMax) * 0.5f
                        yMin = (mid - 0.05f).coerceIn(0.01f, 0.90f)
                        yMax = (mid + 0.05f).coerceIn(yMin + 0.05f, 0.99f)
                    }

                    // Reject bogus full-frame low-confidence hallucination boxes covering almost the entire screen
                    val boxArea = (xMax - xMin) * (yMax - yMin)
                    if (boxArea > 0.92f && confidence < 85) continue

                    val estRange = obj.optDouble("estimatedRangeMeters", (2.0 / cameraZoomRatio.coerceAtLeast(1f)))
                        .toFloat().coerceIn(0.2f, 15.0f)
                    val matchedId = obj.optString("matchedSignatureId", "").trim()
                        .takeIf { it.isNotEmpty() && !it.equals("none", ignoreCase = true) && !it.equals("null", ignoreCase = true) }

                    val rawCategory = obj.optString("deviceCategory", "CONSUMER_ELECTRONICS").trim().uppercase(Locale.US)
                    val inferredCategory = inferCameraCategory(rawName, rawCategory)
                    val rawThreat = obj.optString("threatLevel", "").trim().uppercase(Locale.US)
                    val resolvedThreat = when {
                        rawThreat in setOf("LOW", "MEDIUM", "HIGH", "CRITICAL") -> rawThreat
                        inferredCategory == "HIDDEN_CAMERA" || inferredCategory == "LISTENING_DEVICE" -> "CRITICAL"
                        inferredCategory == "SECURITY_CAMERA" -> "HIGH"
                        else -> "MEDIUM"
                    }

                    list.add(
                        AiRecognizedDevice(
                            objectName = rawName,
                            concealmentHost = obj.optString("concealmentHost", roomLocation).ifBlank { roomLocation },
                            threatLevel = resolvedThreat,
                            confidence = confidence,
                            explanation = obj.optString("explanation", "Visual camera/device match confirmed in live frame."),
                            mitigationStep = obj.optString("mitigationStep", "Inspect lens orientation, status LED, and power cable."),
                            boxCenterX = ((xMin + xMax) * 0.5f).coerceIn(0.04f, 0.96f),
                            boxCenterY = ((yMin + yMax) * 0.5f).coerceIn(0.04f, 0.96f),
                            boxXMin = xMin,
                            boxYMin = yMin,
                            boxXMax = xMax,
                            boxYMax = yMax,
                            isLiveTracked = false,
                            electronicSignature = obj.optString("electronicSignature", "Active Optical / Electronic Hardware"),
                            shapeProfile = obj.optString("shapeProfile", "Camera / Device Housing"),
                            irSignalStatus = obj.optString("irSignalStatus", "Passive / No Visible IR"),
                            glintSignature = obj.optString("glintSignature", "Optical Lens / Housing"),
                            estimatedRangeMeters = estRange,
                            matchedSignatureId = matchedId,
                            deviceCategory = inferredCategory,
                            cameraVisualCues = obj.optString("cameraVisualCues", "")
                        )
                    )
                }
            }

            val defaultSummary = if (list.isEmpty()) {
                "Clear — no cameras or surveillance devices detected in frame."
            } else {
                val camCount = list.count { it.deviceCategory in setOf("SECURITY_CAMERA", "HIDDEN_CAMERA") }
                if (camCount > 0) {
                    "Detected $camCount camera${if (camCount == 1) "" else "s"} in $roomLocation."
                } else {
                    "Detected ${list.size} device${if (list.size == 1) "" else "s"} in $roomLocation."
                }
            }
            val summary = root.optString("sceneSummary", "").trim().ifBlank { defaultSummary }
            return summary to list
        }

        private fun normalizeCoord(value: Double, isThousandScale: Boolean, fallback: Float): Float {
            if (value.isNaN() || value.isInfinite()) return fallback
            val scaled = if (isThousandScale) (value / 1000.0).toFloat() else value.toFloat()
            return scaled.coerceIn(0.01f, 0.99f)
        }

        private fun isNonDetectionPlaceholder(name: String): Boolean {
            val lower = name.lowercase(Locale.US)
            return lower == "none" ||
                lower == "no camera" ||
                lower == "no cameras" ||
                lower == "nothing detected" ||
                lower == "empty room" ||
                lower == "wall" ||
                lower == "ceiling" ||
                lower == "floor" ||
                lower == "shadow"
        }

        private fun inferCameraCategory(name: String, rawCategory: String): String {
            if (rawCategory in setOf(
                    "SECURITY_CAMERA",
                    "HIDDEN_CAMERA",
                    "LISTENING_DEVICE",
                    "TRACKER_RF_BUG",
                    "CONSUMER_ELECTRONICS",
                    "NETWORK_INFRASTRUCTURE",
                    "SMART_HOME_SENSOR"
                )
            ) {
                return rawCategory
            }
            val lower = name.lowercase(Locale.US)
            return when {
                lower.contains("pinhole") || lower.contains("hidden") || lower.contains("covert") || lower.contains("spy") -> "HIDDEN_CAMERA"
                lower.contains("security") || lower.contains("cctv") || lower.contains("dome") ||
                    lower.contains("bullet") || lower.contains("webcam") || lower.contains("doorbell") ||
                    lower.contains("camera") || lower.contains("cam") -> "SECURITY_CAMERA"
                lower.contains("bug") || lower.contains("microphone") || lower.contains("listening") -> "LISTENING_DEVICE"
                lower.contains("tracker") || lower.contains("airtag") || lower.contains("gps") -> "TRACKER_RF_BUG"
                else -> "CONSUMER_ELECTRONICS"
            }
        }

        /**
         * Returns `true` when a Pass-1 camera/surveillance detection is either small/distant
         * (`boxArea < 4.5%` of frame) or borderline confidence (`58..76%`) and warrants a zoomed
         * Pass-2 ROI crop confirmation.
         */
        fun needsCropReVerification(device: AiRecognizedDevice): Boolean {
            val cat = device.deviceCategory.uppercase(Locale.US)
            val isCameraOrBug = cat in setOf("SECURITY_CAMERA", "HIDDEN_CAMERA", "LISTENING_DEVICE") ||
                device.objectName.contains("cam", ignoreCase = true) ||
                device.objectName.contains("lens", ignoreCase = true) ||
                device.objectName.contains("pinhole", ignoreCase = true)
            if (!isCameraOrBug) return false

            val boxW = (device.boxXMax - device.boxXMin).coerceAtLeast(0f)
            val boxH = (device.boxYMax - device.boxYMin).coerceAtLeast(0f)
            val boxArea = boxW * boxH
            val isSmallDistant = boxArea < 0.045f
            val isBorderlineConfidence = device.confidence in 58..76
            return isSmallDistant || isBorderlineConfidence
        }

        /**
         * Computes an expanded pixel crop [Rect] around [device]'s normalized bounding box so the
         * Pass-2 zoom verification sees both the candidate lens and its surrounding mounting context.
         */
        fun computeExpandedCropRect(
            bitmapWidth: Int,
            bitmapHeight: Int,
            device: AiRecognizedDevice,
            padFactor: Float = 0.45f,
            minCropPx: Int = 160
        ): Rect {
            if (bitmapWidth <= 0 || bitmapHeight <= 0) return Rect(0, 0, 0, 0)
            val rawLeft = (device.boxXMin.coerceIn(0f, 1f) * bitmapWidth).toInt()
            val rawTop = (device.boxYMin.coerceIn(0f, 1f) * bitmapHeight).toInt()
            val rawRight = (device.boxXMax.coerceIn(0f, 1f) * bitmapWidth).toInt().coerceAtLeast(rawLeft + 4)
            val rawBottom = (device.boxYMax.coerceIn(0f, 1f) * bitmapHeight).toInt().coerceAtLeast(rawTop + 4)

            val rawW = (rawRight - rawLeft).coerceAtLeast(4)
            val rawH = (rawBottom - rawTop).coerceAtLeast(4)
            val padX = (rawW * padFactor).toInt().coerceAtLeast(24)
            val padY = (rawH * padFactor).toInt().coerceAtLeast(24)

            var targetW = (rawW + padX * 2).coerceAtLeast(minCropPx.coerceAtMost(bitmapWidth))
            var targetH = (rawH + padY * 2).coerceAtLeast(minCropPx.coerceAtMost(bitmapHeight))
            targetW = targetW.coerceAtMost(bitmapWidth)
            targetH = targetH.coerceAtMost(bitmapHeight)

            val centerX = (rawLeft + rawRight) / 2
            val centerY = (rawTop + rawBottom) / 2

            val left = (centerX - targetW / 2).coerceIn(0, (bitmapWidth - targetW).coerceAtLeast(0))
            val top = (centerY - targetH / 2).coerceIn(0, (bitmapHeight - targetH).coerceAtLeast(0))
            val right = (left + targetW).coerceAtMost(bitmapWidth)
            val bottom = (top + targetH).coerceAtMost(bitmapHeight)
            return Rect(left, top, right, bottom)
        }

        /**
         * Pure parser for Pass-2 zoomed crop verification JSON.
         * Returns `null` if the close-up rejected the candidate as a false positive, or returns an
         * upgraded [AiRecognizedDevice] if confirmed.
         */
        fun parseCropVerificationJson(
            jsonString: String,
            original: AiRecognizedDevice
        ): AiRecognizedDevice? {
            val root = JSONObject(jsonString)
            val confirmed = root.optBoolean("confirmed", false)
            if (!confirmed) return null

            val refinedConf = root.optInt("refinedConfidence", original.confidence).coerceIn(0, 99)
            if (refinedConf < 55) return null

            val refinedName = root.optString("refinedName", "").trim()
                .takeIf { it.isNotBlank() && !isNonDetectionPlaceholder(it) }
                ?: original.objectName

            val rawCat = root.optString("deviceCategory", original.deviceCategory).trim().uppercase(Locale.US)
            val resolvedCat = inferCameraCategory(refinedName, rawCat)

            val rawThreat = root.optString("threatLevel", original.threatLevel).trim().uppercase(Locale.US)
            val resolvedThreat = if (rawThreat in setOf("LOW", "MEDIUM", "HIGH", "CRITICAL")) {
                rawThreat
            } else {
                original.threatLevel
            }

            val evidence = root.optString("visualEvidence", "").trim()
            val updatedExplanation = buildString {
                if (evidence.isNotBlank()) {
                    append(evidence)
                } else {
                    append(original.explanation)
                }
                if (!toString().contains("2x Crop Verified", ignoreCase = true)) {
                    append(" • 2x Crop Verified")
                }
            }

            return original.copy(
                objectName = refinedName,
                deviceCategory = resolvedCat,
                threatLevel = resolvedThreat,
                confidence = maxOf(refinedConf, (original.confidence + refinedConf) / 2).coerceIn(55, 99),
                cameraVisualCues = evidence.ifBlank { original.cameraVisualCues },
                explanation = updatedExplanation
            )
        }
    }
}
