package com.example.data.ai

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Rect
import android.util.Log
import com.example.core.clock.MonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.core.dispatchers.DispatcherProvider
import com.example.core.firebase.FirebaseBootstrap
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.local.DeviceSignatureEntity
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiRecognizedDevice
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.GroundedIntelResult
import com.example.data.model.GroundingSourceLink
import com.example.data.sensors.OuiVendorDatabase
import com.example.util.formatUs
import com.example.util.lowercaseUs
import com.example.util.uppercaseUs
import com.google.firebase.Firebase
import com.google.firebase.ai.ai
import com.google.firebase.ai.type.GenerativeBackend
import com.google.firebase.ai.type.LatLng
import com.google.firebase.ai.type.Schema
import com.google.firebase.ai.type.ThinkingLevel
import com.google.firebase.ai.type.Tool
import com.google.firebase.ai.type.ToolConfig
import com.google.firebase.ai.type.content
import com.google.firebase.ai.type.generationConfig
import com.google.firebase.ai.type.retrievalConfig
import com.google.firebase.ai.type.thinkingConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * Active Vision AI execution backend resolved dynamically from Firebase configuration and
 * optional BYOK Gemini API key presence.
 */
enum class VisionAiBackend(val label: String) {
    FIREBASE_CLOUD("Firebase Gemini AI"),
    DIRECT_API_KEY("Direct Gemini API (BYOK)"),
    OFFLINE_ON_DEVICE("Offline On-Device Vision")
}

/**
 * Low-latency Firebase AI Logic Vision, Direct Gemini BYOK REST Vision, Threat Intelligence, and
 * Safety Locator service (M4+) implementing [VisionAiPort].
 *
 * Key upgrades:
 * 1. **`ThinkingLevel.LOW` on `gemini-3.8-flash`** (both Pass-1 deep scan and Pass-2 crop verify)
 *    reducing reasoning latency while preserving strict anti-hallucination schema accuracy.
 * 2. **`AUTO_HYBRID` model routing**: `gemini-3.5-flash-lite` for continuous live sweeps,
 *    `gemini-3.8-flash` (`ThinkingLevel.LOW`) for manual deep scans.
 * 3. **Direct Gemini BYOK REST fallback**: when Firebase is unconfigured and the user supplies
 *    a Gemini API key via [apiKeyProvider], routes Vision, Threat Intel, and Safety Locator
 *    through [DirectGeminiVisionClient] over HTTPS with `x-goog-api-key`.
 * 4. **Parallel Pass-2 ROI crop verification off `Dispatchers.Main`**: executes up to
 *    `maxCandidatesToVerify` zoomed crops concurrently on `dispatchers.io`/`dispatchers.default`.
 * 5. **Fence-tolerant, NaN/`"null"`-safe JSON parser**: strips markdown code fences and prevents
 *    Android `JSONObject.optString` literal `"null"` strings or `NaN` coordinate crashes.
 * 6. **Monotonic exponential backoff + genuine [OnDeviceVisionFallback]**: gracefully falls back
 *    to corroborated local optical/EM/RF + offline concentric dome detection when cloud AI is
 *    offline, unconfigured, or temporarily backing off (`5s -> 10s -> 20s -> 40s -> 60s`).
 */
class AiObjectRecognitionService(
    private val appContext: Context? = null,
    private val clock: MonotonicClock = SystemMonotonicClock,
    private val dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val onDeviceFallback: OnDeviceVisionFallback = OnDeviceVisionFallback(),
    private val activeSignaturesProvider: () -> List<DeviceSignatureEntity> = { DeviceSignatureCatalog.defaultSignatures },
    private val apiKeyProvider: () -> String = { "" },
    private val directVisionClient: DirectGeminiVisionClient = DirectGeminiVisionClient(dispatchers = dispatchers)
) : VisionAiPort {

    private val consecutiveFailures = AtomicInteger(0)
    private val backoffUntilUptimeMs = AtomicLong(0L)

    private val isFirebaseConfigured: Boolean
        get() = appContext?.let { FirebaseBootstrap.isConfigured(it) }
            ?: (FirebaseBootstrap.safeAuth() != null)

    val activeBackend: VisionAiBackend
        get() = when {
            isFirebaseConfigured -> VisionAiBackend.FIREBASE_CLOUD
            apiKeyProvider().trim().isNotBlank() -> VisionAiBackend.DIRECT_API_KEY
            else -> VisionAiBackend.OFFLINE_ON_DEVICE
        }

    override val isCloudConfigured: Boolean
        get() = activeBackend != VisionAiBackend.OFFLINE_ON_DEVICE

    fun isInErrorBackoff(): Boolean = clock.uptimeMs() < backoffUntilUptimeMs.get()

    fun remainingBackoffMs(): Long = (backoffUntilUptimeMs.get() - clock.uptimeMs()).coerceAtLeast(0L)

    fun resetBackoff() {
        consecutiveFailures.set(0)
        backoffUntilUptimeMs.set(0L)
    }

    internal fun recordCloudFailure(): Long {
        val count = consecutiveFailures.incrementAndGet()
        val shift = (count - 1).coerceIn(0, 4)
        val delayMs = (BASE_BACKOFF_MS shl shift).coerceAtMost(MAX_BACKOFF_MS)
        backoffUntilUptimeMs.set(clock.uptimeMs() + delayMs)
        return delayMs
    }

    private fun recordCloudSuccess() {
        resetBackoff()
    }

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
                            description = "Primary device category. Use SECURITY_CAMERA for any visible working security camera. Use HIDDEN_CAMERA for covert/pinhole cameras."
                        ),
                        "cameraVisualCues" to Schema.string(
                            description = "Concrete visual evidence actually seen in the photo"
                        ),
                        "concealmentHost" to Schema.string(
                            description = "Where the camera or device is mounted or located"
                        ),
                        "threatLevel" to Schema.enumeration(
                            values = listOf("LOW", "MEDIUM", "HIGH", "CRITICAL"),
                            description = "HIGH for visible working security cameras, CRITICAL for covert hidden cameras or listening bugs, MEDIUM for unverified concealment hosts, LOW for benign consumer electronics"
                        ),
                        "confidence" to Schema.integer(
                            description = "Honest calibrated confidence 0 to 100 based solely on visual clarity in the frame. Do not include guesses below 60."
                        ),
                        "electronicSignature" to Schema.string(
                            description = "Likely hardware/electronic profile"
                        ),
                        "shapeProfile" to Schema.string(
                            description = "Observed physical housing geometry"
                        ),
                        "irSignalStatus" to Schema.string(
                            description = "Observed infrared LED ring or status LED"
                        ),
                        "glintSignature" to Schema.string(
                            description = "Observed optical glass lens or bezel reflection"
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
                            description = "Tight bounding box TOP edge in normalized 0..1000 integer coordinates"
                        ),
                        "boxXMin" to Schema.integer(
                            description = "Tight bounding box LEFT edge in normalized 0..1000 integer coordinates"
                        ),
                        "boxYMax" to Schema.integer(
                            description = "Tight bounding box BOTTOM edge in normalized 0..1000 integer coordinates"
                        ),
                        "boxXMax" to Schema.integer(
                            description = "Tight bounding box RIGHT edge in normalized 0..1000 integer coordinates"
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
            modelName = MODEL_FLASH_DEEP,
            generationConfig = generationConfig {
                temperature = 0.1f
                responseMimeType = "application/json"
                responseSchema = recognitionSchema
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            }
        )
    }

    private val fastRealtimeVisionModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_FLASH_LITE,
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
                description = "True ONLY if this zoomed high-resolution close-up unmistakably shows a real camera lens, security camera housing, hidden pinhole camera, or surveillance bug."
            ),
            "refinedName" to Schema.string(
                description = "More specific device name visible in the zoomed crop"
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
                description = "Confirmed threat level"
            ),
            "refinedConfidence" to Schema.integer(
                description = "Calibrated confidence 0..100 after inspecting the zoomed high-resolution crop"
            ),
            "visualEvidence" to Schema.string(
                description = "Specific close-up optical evidence observed"
            )
        ),
        optionalProperties = listOf("refinedName", "visualEvidence")
    )

    private val cropVerificationModel by lazy {
        Firebase.ai.generativeModel(
            modelName = MODEL_FLASH_DEEP,
            generationConfig = generationConfig {
                temperature = 0.1f
                responseMimeType = "application/json"
                responseSchema = cropVerificationSchema
                thinkingConfig = thinkingConfig {
                    thinkingLevel = ThinkingLevel.LOW
                }
            }
        )
    }

    private val googleSearchGroundedModel by lazy {
        Firebase.ai(backend = GenerativeBackend.googleAI()).generativeModel(
            modelName = MODEL_FLASH_DEEP,
            tools = listOf(Tool.googleSearch())
        )
    }

    /**
     * [VisionAiPort] entry point accepting compressed JPEG bytes with automatic routing across
     * Firebase Cloud AI, Direct Gemini BYOK REST API, and offline corroborated/optical fallback
     * ([OnDeviceVisionFallback]) executed off the main thread.
     */
    override suspend fun analyzeFrame(
        frameJpeg: ByteArray,
        width: Int,
        height: Int,
        roomLocation: String,
        telemetryContext: VisionTelemetryContext,
        activeCatalogDigest: String,
        useFastModel: Boolean
    ): Result<AiVisionFrameResult> = withContext(dispatchers.io) {
        val startMs = clock.uptimeMs()
        val backend = activeBackend
        if (backend == VisionAiBackend.OFFLINE_ON_DEVICE || isInErrorBackoff() || frameJpeg.isEmpty()) {
            return@withContext Result.success(
                runOfflineFallback(
                    frameJpeg = frameJpeg,
                    existingBitmap = null,
                    roomLocation = roomLocation,
                    telemetryContext = telemetryContext,
                    startMs = startMs
                )
            )
        }

        val wirelessSummary = if (telemetryContext.wirelessSignals.isEmpty()) {
            "No nearby RF sweep telemetry"
        } else {
            telemetryContext.wirelessSignals.take(4).joinToString("; ") {
                "${it.nameOrSsid} (${it.vendorHint}, ${it.rssiDbm} dBm)"
            }
        }

        if (backend == VisionAiBackend.DIRECT_API_KEY) {
            val apiKey = apiKeyProvider().trim()
            val promptText = buildVisionAnalysisPrompt(
                roomLocation = roomLocation,
                filterModeName = telemetryContext.filterModeName,
                opticalHotspotsCount = telemetryContext.opticalHotspots.size,
                currentMagneticUt = telemetryContext.currentMagneticUt,
                targetFilterFocus = telemetryContext.targetFilterFocus,
                cameraZoomRatio = telemetryContext.cameraZoomRatio,
                activeWirelessSummary = wirelessSummary,
                signatureCatalogDigest = activeCatalogDigest,
                includeExplicitJsonSchema = true
            )

            val directResult = try {
                withTimeout(VISION_TIMEOUT_MS) {
                    directVisionClient.analyzeCameraFrame(
                        apiKey = apiKey,
                        jpegBytes = frameJpeg,
                        prompt = promptText,
                        useFastModel = useFastModel
                    )
                }
            } catch (e: TimeoutCancellationException) {
                Result.failure(IllegalStateException("Direct Gemini Vision API timed out."))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }

            return@withContext directResult.fold(
                onSuccess = { jsonText ->
                    val (summary, parsedDevices) = parseVisionResponseJson(
                        jsonString = jsonText,
                        roomLocation = roomLocation,
                        cameraZoomRatio = telemetryContext.cameraZoomRatio
                    )
                    recordCloudSuccess()
                    Result.success(
                        AiVisionFrameResult(
                            sceneSummary = summary,
                            devices = parsedDevices,
                            usedFastModel = useFastModel,
                            fromOfflineFallback = false,
                            latencyMs = (clock.uptimeMs() - startMs).coerceAtLeast(0L)
                        )
                    )
                },
                onFailure = { err ->
                    recordCloudFailure()
                    runCatching { Log.e(TAG, "Direct Gemini Vision API failed: ${err.localizedMessage}") }
                    Result.success(
                        runOfflineFallback(
                            frameJpeg = frameJpeg,
                            existingBitmap = null,
                            roomLocation = roomLocation,
                            telemetryContext = telemetryContext,
                            startMs = startMs
                        )
                    )
                }
            )
        }

        val bitmap = safeDecodeJpeg(frameJpeg)
            ?: return@withContext Result.success(
                runOfflineFallback(
                    frameJpeg = ByteArray(0),
                    existingBitmap = null,
                    roomLocation = roomLocation,
                    telemetryContext = telemetryContext,
                    startMs = startMs
                )
            )

        try {
            val cloudResult = analyzeCameraFrame(
                bitmap = bitmap,
                roomLocation = roomLocation,
                filterModeName = telemetryContext.filterModeName,
                opticalHotspotsCount = telemetryContext.opticalHotspots.size,
                currentMagneticUt = telemetryContext.currentMagneticUt,
                useFastModel = useFastModel,
                targetFilterFocus = telemetryContext.targetFilterFocus,
                cameraZoomRatio = telemetryContext.cameraZoomRatio,
                activeWirelessSummary = wirelessSummary,
                signatureCatalogDigest = activeCatalogDigest
            )
            cloudResult.fold(
                onSuccess = { (summary, rawDevices) ->
                    val verifiedDevices = if (!useFastModel && rawDevices.isNotEmpty()) {
                        verifySmallOrBorderlineCandidates(
                            fullBitmap = bitmap,
                            candidates = rawDevices,
                            roomLocation = roomLocation
                        )
                    } else {
                        rawDevices
                    }
                    Result.success(
                        AiVisionFrameResult(
                            sceneSummary = summary,
                            devices = verifiedDevices,
                            usedFastModel = useFastModel,
                            fromOfflineFallback = false,
                            latencyMs = (clock.uptimeMs() - startMs).coerceAtLeast(0L)
                        )
                    )
                },
                onFailure = {
                    Result.success(
                        runOfflineFallback(
                            frameJpeg = frameJpeg,
                            existingBitmap = bitmap,
                            roomLocation = roomLocation,
                            telemetryContext = telemetryContext,
                            startMs = startMs
                        )
                    )
                }
            )
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    override suspend fun lookupThreatIntel(query: String): Result<ThreatIntelResult> = withContext(dispatchers.io) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Enter an SSID, MAC OUI, or device model to investigate."))
        }
        val backend = activeBackend
        if (!isInErrorBackoff()) {
            when (backend) {
                VisionAiBackend.FIREBASE_CLOUD -> {
                    val cloud = lookupThreatWithGoogleSearch(cleanQuery)
                    if (cloud.isSuccess) {
                        val r = cloud.getOrThrow()
                        return@withContext Result.success(
                            ThreatIntelResult(
                                answerText = r.answerText,
                                searchQueries = r.searchQueries,
                                sources = r.sources,
                                searchSuggestionsHtml = r.searchSuggestionsHtml,
                                isOfflineFallback = false
                            )
                        )
                    }
                }
                VisionAiBackend.DIRECT_API_KEY -> {
                    val apiKey = apiKeyProvider().trim()
                    val prompt = """
                        You are a counter-surveillance hardware and wireless security analyst.
                        Investigate this device, SSID, MAC OUI vendor, or hidden camera model: "$cleanQuery".
                        Explain clearly and concisely:
                        1. Whether this hardware/SSID is associated with hidden cameras, IoT video modules, or benign smart home electronics.
                        2. Specific infrared (850nm/940nm), optical lens reflection, or RF/magnetic indicators to verify it physically.
                        3. Recommended privacy remediation steps.
                    """.trimIndent()
                    val direct = try {
                        withTimeout(GROUNDED_TIMEOUT_MS) {
                            directVisionClient.generateTextPrompt(
                                apiKey = apiKey,
                                prompt = prompt,
                                model = DirectGeminiVisionClient.DEFAULT_DEEP_MODEL
                            )
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        Result.failure(e)
                    }
                    if (direct.isSuccess) {
                        recordCloudSuccess()
                        return@withContext Result.success(
                            ThreatIntelResult(
                                answerText = direct.getOrThrow(),
                                searchQueries = listOf(cleanQuery),
                                sources = emptyList(),
                                searchSuggestionsHtml = null,
                                isOfflineFallback = false
                            )
                        )
                    } else {
                        recordCloudFailure()
                    }
                }
                VisionAiBackend.OFFLINE_ON_DEVICE -> Unit
            }
        }
        // Honest offline local OUI + signature catalog intelligence lookup
        Result.success(buildLocalOfflineThreatIntel(cleanQuery))
    }

    override suspend fun locateSafetyResources(
        query: String,
        latitude: Double?,
        longitude: Double?
    ): Result<SafetyLocatorResult> = withContext(dispatchers.io) {
        val cleanQuery = query.trim()
        if (cleanQuery.isEmpty()) {
            return@withContext Result.failure(IllegalArgumentException("Enter a city, neighborhood, or address to search local safety resources."))
        }
        val backend = activeBackend
        if (backend == VisionAiBackend.OFFLINE_ON_DEVICE || isInErrorBackoff()) {
            return@withContext Result.success(
                SafetyLocatorResult(
                    answerText = "Cloud Maps lookup is unavailable offline. For \"$cleanQuery\", contact local emergency services, front desk management, or a certified TSCM professional directly once reconnected.",
                    sources = emptyList(),
                    hasMapsAttribution = false,
                    isOfflineFallback = true
                )
            )
        }
        if (backend == VisionAiBackend.DIRECT_API_KEY) {
            val apiKey = apiKeyProvider().trim()
            val coordNote = if (latitude != null && longitude != null) {
                " (near coordinates ${latitude.formatUs(4)}, ${longitude.formatUs(4)})"
            } else {
                ""
            }
            val prompt = """
                A traveler or resident conducting a privacy and hidden camera inspection needs local assistance or safe relocation guidance for: "$cleanQuery"$coordNote.
                Provide practical guidance on contacting local police non-emergency/emergency lines, certified TSCM privacy inspection services, tenant/traveler privacy support steps, and safe relocation considerations for this area. Do not fabricate phone numbers or unverified street addresses.
            """.trimIndent()
            val direct = try {
                withTimeout(GROUNDED_TIMEOUT_MS) {
                    directVisionClient.generateTextPrompt(
                        apiKey = apiKey,
                        prompt = prompt,
                        model = DirectGeminiVisionClient.DEFAULT_DEEP_MODEL
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            return@withContext direct.fold(
                onSuccess = { text ->
                    recordCloudSuccess()
                    Result.success(
                        SafetyLocatorResult(
                            answerText = text,
                            sources = emptyList(),
                            hasMapsAttribution = false,
                            isOfflineFallback = false
                        )
                    )
                },
                onFailure = { err ->
                    recordCloudFailure()
                    Result.failure(err)
                }
            )
        }
        findSafetyHelpWithGoogleMaps(cleanQuery, latitude, longitude).map { grounded ->
            SafetyLocatorResult(
                answerText = grounded.answerText,
                sources = grounded.sources,
                hasMapsAttribution = grounded.sources.any { it.isMapsPlace },
                isOfflineFallback = false
            )
        }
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
    ): Result<Pair<String, List<AiRecognizedDevice>>> = withContext(dispatchers.io) {
        val backend = activeBackend
        if (backend == VisionAiBackend.OFFLINE_ON_DEVICE) {
            return@withContext Result.failure(IllegalStateException("Cloud AI Vision is not configured in offline mode."))
        }
        if (isInErrorBackoff()) {
            return@withContext Result.failure(
                IllegalStateException("Cloud AI Vision is cooling down (${remainingBackoffMs() / 1000L}s remaining).")
            )
        }
        try {
            val maxDim = if (useFastModel) 896 else 1024
            val scaledBitmap = scaleBitmapUnderLimit(bitmap, maxDim)
            val jsonString = try {
                val promptText = buildVisionAnalysisPrompt(
                    roomLocation = roomLocation,
                    filterModeName = filterModeName,
                    opticalHotspotsCount = opticalHotspotsCount,
                    currentMagneticUt = currentMagneticUt,
                    targetFilterFocus = targetFilterFocus,
                    cameraZoomRatio = cameraZoomRatio,
                    activeWirelessSummary = activeWirelessSummary,
                    signatureCatalogDigest = signatureCatalogDigest,
                    includeExplicitJsonSchema = (backend == VisionAiBackend.DIRECT_API_KEY)
                )

                if (backend == VisionAiBackend.DIRECT_API_KEY) {
                    val jpegBytes = encodeBitmapToJpegBytes(scaledBitmap)
                    withTimeout(VISION_TIMEOUT_MS) {
                        directVisionClient.analyzeCameraFrame(
                            apiKey = apiKeyProvider().trim(),
                            jpegBytes = jpegBytes,
                            prompt = promptText,
                            useFastModel = useFastModel
                        ).getOrThrow()
                    }
                } else {
                    val activeModel = if (useFastModel) fastRealtimeVisionModel else visionModel
                    val response = withTimeout(VISION_TIMEOUT_MS) {
                        activeModel.generateContent(
                            content {
                                image(scaledBitmap)
                                text(promptText)
                            }
                        )
                    }
                    response.text ?: throw IllegalStateException("AI Vision model returned an empty response.")
                }
            } finally {
                if (scaledBitmap !== bitmap && !scaledBitmap.isRecycled) {
                    scaledBitmap.recycle()
                }
            }

            val parsed = parseVisionResponseJson(
                jsonString = jsonString,
                roomLocation = roomLocation,
                cameraZoomRatio = cameraZoomRatio
            )
            recordCloudSuccess()
            Result.success(parsed)
        } catch (e: TimeoutCancellationException) {
            recordCloudFailure()
            runCatching { Log.e(TAG, "AI frame recognition timed out", e) }
            Result.failure(IllegalStateException("AI Vision timed out. Check connection and try again."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordCloudFailure()
            runCatching { Log.e(TAG, "AI frame recognition failed", e) }
            Result.failure(e)
        }
    }

    private fun buildVisionAnalysisPrompt(
        roomLocation: String,
        filterModeName: String,
        opticalHotspotsCount: Int,
        currentMagneticUt: Float,
        targetFilterFocus: String,
        cameraZoomRatio: Float,
        activeWirelessSummary: String,
        signatureCatalogDigest: String,
        includeExplicitJsonSchema: Boolean
    ): String {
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

        val jsonSchemaSection = if (includeExplicitJsonSchema) {
            """
            REQUIRED JSON OUTPUT FORMAT (respond ONLY with valid JSON matching this schema):
            {
              "overallRisk": "LOW" | "MEDIUM" | "HIGH" | "CRITICAL",
              "sceneSummary": "Concise factual summary of what is actually visible",
              "detections": [
                {
                  "objectName": "Specific camera or device name",
                  "matchedSignatureId": "Exact [id] from catalog or empty string",
                  "deviceCategory": "SECURITY_CAMERA" | "HIDDEN_CAMERA" | "LISTENING_DEVICE" | "TRACKER_RF_BUG" | "CONSUMER_ELECTRONICS" | "NETWORK_INFRASTRUCTURE" | "SMART_HOME_SENSOR",
                  "cameraVisualCues": "Concrete visual evidence seen in the frame",
                  "concealmentHost": "Mounting surface or host object",
                  "threatLevel": "LOW" | "MEDIUM" | "HIGH" | "CRITICAL",
                  "confidence": 0..100,
                  "electronicSignature": "Likely hardware profile",
                  "shapeProfile": "Observed physical housing geometry",
                  "irSignalStatus": "Observed IR LED ring or status LED",
                  "glintSignature": "Observed glass lens or bezel reflection",
                  "estimatedRangeMeters": 0.2..12.0,
                  "explanation": "Brief factual justification",
                  "mitigationStep": "Practical next verification step",
                  "boxYMin": 0..1000,
                  "boxXMin": 0..1000,
                  "boxYMax": 0..1000,
                  "boxXMax": 0..1000
                }
              ]
            }
            """.trimIndent()
        } else {
            ""
        }

        return """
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

            $jsonSchemaSection
        """.trimIndent()
    }

    private fun safeDecodeJpeg(frameJpeg: ByteArray): Bitmap? {
        if (frameJpeg.size < 4) return null
        return runCatching {
            BitmapFactory.decodeByteArray(frameJpeg, 0, frameJpeg.size)
        }.getOrNull()
    }

    private fun encodeBitmapToJpegBytes(bitmap: Bitmap, quality: Int = 85): ByteArray {
        val stream = ByteArrayOutputStream()
        bitmap.compress(Bitmap.CompressFormat.JPEG, quality.coerceIn(50, 95), stream)
        return stream.toByteArray()
    }

    private fun runOfflineFallback(
        frameJpeg: ByteArray,
        existingBitmap: Bitmap?,
        roomLocation: String,
        telemetryContext: VisionTelemetryContext,
        startMs: Long
    ): AiVisionFrameResult {
        var decoded: Bitmap? = null
        return try {
            val bitmapForClassifier = when {
                existingBitmap != null && !existingBitmap.isRecycled -> existingBitmap
                else -> {
                    decoded = safeDecodeJpeg(frameJpeg)
                    decoded
                }
            }
            val fallback = onDeviceFallback.analyze(
                roomLocation = roomLocation,
                telemetryContext = telemetryContext,
                activeSignatures = activeSignaturesProvider(),
                nowUptimeMs = clock.uptimeMs(),
                frameBitmap = bitmapForClassifier
            )
            fallback.copy(latencyMs = (clock.uptimeMs() - startMs).coerceAtLeast(0L))
        } finally {
            if (decoded != null && !decoded.isRecycled) {
                decoded.recycle()
            }
        }
    }

    /**
     * Two-pass high-resolution ROI crop re-verification executed **in parallel off `Dispatchers.Main`**
     * for small/distant (`boxArea < 4.5%`) or borderline (`confidence 58..76%`) camera candidates.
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
        return verifyCandidatesInParallel(
            candidates = candidates,
            maxCandidatesToVerify = maxCandidatesToVerify
        ) { candidate ->
            verifySingleCandidateCrop(fullBitmap, candidate, roomLocation)
        }
    }

    /**
     * Runs Pass-2 candidate verification concurrently on [dispatchers.default] / [dispatchers.io]
     * while preserving candidate order and gracefully keeping original candidates on transient errors.
     */
    suspend fun verifyCandidatesInParallel(
        candidates: List<AiRecognizedDevice>,
        maxCandidatesToVerify: Int = 2,
        verifier: suspend (AiRecognizedDevice) -> Result<AiRecognizedDevice?>
    ): List<AiRecognizedDevice> = withContext(dispatchers.default) {
        if (candidates.isEmpty()) return@withContext emptyList()
        val verifyIndices = HashSet<Int>()
        for (idx in candidates.indices) {
            if (verifyIndices.size >= maxCandidatesToVerify) break
            if (needsCropReVerification(candidates[idx])) {
                verifyIndices.add(idx)
            }
        }
        if (verifyIndices.isEmpty()) return@withContext candidates

        coroutineScope {
            val jobs = candidates.mapIndexed { idx, candidate ->
                if (idx in verifyIndices) {
                    async(dispatchers.io) {
                        val cropResult = verifier(candidate)
                        cropResult.fold(
                            onSuccess = { maybeVerified -> maybeVerified },
                            onFailure = { err ->
                                runCatching {
                                    Log.w(TAG, "Pass-2 ROI verification skipped for ${candidate.objectName}: ${err.localizedMessage}")
                                }
                                candidate
                            }
                        )
                    }
                } else {
                    null
                }
            }

            val output = ArrayList<AiRecognizedDevice>(candidates.size)
            for (idx in candidates.indices) {
                val job = jobs[idx]
                if (job == null) {
                    output.add(candidates[idx])
                } else {
                    val resolved = job.await()
                    if (resolved != null) {
                        output.add(resolved)
                    }
                }
            }
            output
        }
    }

    private suspend fun verifySingleCandidateCrop(
        fullBitmap: Bitmap,
        candidate: AiRecognizedDevice,
        roomLocation: String
    ): Result<AiRecognizedDevice?> {
        val backend = activeBackend
        if (backend == VisionAiBackend.OFFLINE_ON_DEVICE) {
            return Result.success(candidate)
        }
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
            val basePrompt = """
                You are performing a 2x zoomed close-up forensic verification crop inside "$roomLocation".
                Initial full-frame detection candidate: "${candidate.objectName}" (category: ${candidate.deviceCategory}, initial confidence: ${candidate.confidence}%).
                Inspect this zoomed crop closely for an actual optical camera lens (dark circular glass eye, smoked CCTV dome, IR LED ring, bullet/pan-tilt security camera body, or covert pinhole lens) or surveillance bug.
                - Set "confirmed": true ONLY if a real camera or surveillance device is genuinely visible in this close-up.
                - Set "confirmed": false if this close-up reveals an ordinary screw, dark shadow, blank outlet hole, wall mark, light fixture, or benign non-camera household item.
            """.trimIndent()

            val json = if (backend == VisionAiBackend.DIRECT_API_KEY) {
                val directPrompt = """
                    $basePrompt

                    Respond ONLY with valid JSON:
                    {"confirmed": true|false, "refinedName": "string", "deviceCategory": "SECURITY_CAMERA"|"HIDDEN_CAMERA"|"LISTENING_DEVICE"|"TRACKER_RF_BUG"|"CONSUMER_ELECTRONICS"|"NETWORK_INFRASTRUCTURE"|"SMART_HOME_SENSOR", "threatLevel": "LOW"|"MEDIUM"|"HIGH"|"CRITICAL", "refinedConfidence": 0..100, "visualEvidence": "string"}
                """.trimIndent()
                val cropJpeg = encodeBitmapToJpegBytes(scaled)
                withTimeout(CROP_TIMEOUT_MS) {
                    directVisionClient.analyzeCameraFrame(
                        apiKey = apiKeyProvider().trim(),
                        jpegBytes = cropJpeg,
                        prompt = directPrompt,
                        useFastModel = false
                    ).getOrThrow()
                }
            } else {
                val response = withTimeout(CROP_TIMEOUT_MS) {
                    cropVerificationModel.generateContent(
                        content {
                            image(scaled)
                            text(basePrompt)
                        }
                    )
                }
                response.text ?: throw IllegalStateException("Empty crop verification response")
            }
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

    suspend fun lookupThreatWithGoogleSearch(query: String): Result<GroundedIntelResult> = withContext(dispatchers.io) {
        if (!isFirebaseConfigured) {
            return@withContext Result.failure(IllegalStateException("Google Search grounding unavailable offline."))
        }
        try {
            val prompt = """
                You are a counter-surveillance hardware and wireless security analyst.
                Use Google Search to investigate this device, SSID, MAC OUI vendor, or hidden camera model: "$query".
                Explain:
                1. Whether this hardware/SSID is associated with hidden cameras, IoT video modules, or benign smart home electronics.
                2. Specific infrared (850nm/940nm), optical lens reflection, or RF/magnetic indicators to verify it physically.
                3. Recommended privacy remediation steps.
            """.trimIndent()

            val response = withTimeout(GROUNDED_TIMEOUT_MS) {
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

            recordCloudSuccess()
            Result.success(
                GroundedIntelResult(
                    answerText = text,
                    searchQueries = queries,
                    sources = sources,
                    searchSuggestionsHtml = renderedHtml
                )
            )
        } catch (e: TimeoutCancellationException) {
            recordCloudFailure()
            runCatching { Log.e(TAG, "Google Search grounding timed out", e) }
            Result.failure(IllegalStateException("Google Search threat lookup timed out after 60 seconds."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordCloudFailure()
            runCatching { Log.e(TAG, "Google Search grounding failed", e) }
            Result.failure(e)
        }
    }

    suspend fun findSafetyHelpWithGoogleMaps(
        locationQuery: String,
        latitude: Double? = null,
        longitude: Double? = null
    ): Result<GroundedIntelResult> = withContext(dispatchers.io) {
        if (!isFirebaseConfigured) {
            return@withContext Result.failure(IllegalStateException("Google Maps lookup unavailable offline."))
        }
        try {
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
                modelName = MODEL_FLASH_DEEP,
                tools = listOf(Tool.googleMaps()),
                toolConfig = toolConfig
            )

            val prompt = """
                A traveler or resident conducting a privacy and hidden camera inspection needs local assistance or safe relocation options for: "$locationQuery".
                Using Google Maps, list relevant nearby police precincts, security investigation offices, electronics inspection services, or 24-hour safe hotels/places with their addresses and operating details.
            """.trimIndent()

            val response = withTimeout(GROUNDED_TIMEOUT_MS) {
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

            recordCloudSuccess()
            Result.success(
                GroundedIntelResult(
                    answerText = text,
                    sources = sources
                )
            )
        } catch (e: TimeoutCancellationException) {
            recordCloudFailure()
            runCatching { Log.e(TAG, "Google Maps grounding timed out", e) }
            Result.failure(IllegalStateException("Google Maps lookup timed out after 60 seconds."))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            recordCloudFailure()
            runCatching { Log.e(TAG, "Google Maps grounding failed", e) }
            Result.failure(e)
        }
    }

    private fun buildLocalOfflineThreatIntel(query: String): ThreatIntelResult {
        val oui = OuiVendorDatabase.lookup(query)
        val qLower = query.lowercaseUs()
        val matchingSigs = activeSignaturesProvider().filter { sig ->
            sig.name.lowercaseUs().contains(qLower) ||
                sig.wirelessSignatureHint.lowercaseUs().contains(qLower) ||
                sig.cameraAppearance.lowercaseUs().contains(qLower)
        }.take(3)

        val answer = buildString {
            append("Offline Local Hardware Intel for \"$query\":\n")
            if (oui != null) {
                append("• OUI Vendor Match: ${oui.vendorName} (${if (oui.isCameraOrSurveillanceVendor) "Known Camera / Surveillance Hardware" else "General Consumer Hardware"}).\n")
            }
            if (matchingSigs.isNotEmpty()) {
                append("• Matching Local Catalog Profiles:\n")
                matchingSigs.forEach { sig ->
                    append("  - ${sig.name} [${sig.threatLevel}]: ${sig.inspectionChecklist}\n")
                }
            }
            if (oui == null && matchingSigs.isEmpty()) {
                append("• No exact offline OUI or local catalog match found. Reconnect to run live Google Search grounding, or verify physically with IR/strobe glint and magnetometer sweeps.")
            }
        }
        return ThreatIntelResult(
            answerText = answer.trim(),
            searchQueries = listOf(query),
            sources = emptyList(),
            isOfflineFallback = true
        )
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
        const val MODEL_FLASH_DEEP = "gemini-3.8-flash"
        const val MODEL_FLASH_LITE = "gemini-3.5-flash-lite"
        const val BASE_BACKOFF_MS = 5_000L
        const val MAX_BACKOFF_MS = 60_000L
        private const val VISION_TIMEOUT_MS = 45_000L
        private const val CROP_TIMEOUT_MS = 20_000L
        private const val GROUNDED_TIMEOUT_MS = 60_000L

        /**
         * Authoritative model-routing resolver wiring `AUTO_HYBRID` to `gemini-3.5-flash-lite`
         * for continuous live sweeps and `gemini-3.8-flash` (`ThinkingLevel.LOW`) for manual deep scans.
         */
        fun resolveUseFastModel(
            precisionMode: AiModelPrecisionMode,
            cadenceMode: AiScanCadenceMode,
            isContinuousBackground: Boolean
        ): Boolean = when (precisionMode) {
            AiModelPrecisionMode.GEMINI_LITE_TURBO -> true
            AiModelPrecisionMode.GEMINI_FLASH_DEEP -> false
            AiModelPrecisionMode.AUTO_HYBRID -> isContinuousBackground && cadenceMode.useFastModel
        }

        /**
         * Strips markdown code fences (```` ```json ... ``` ````) and extracts the outermost JSON
         * object substring so wrapped model responses never fail JSON parsing.
         */
        fun extractJsonObjectString(raw: String): String {
            var trimmed = raw.trim()
            if (trimmed.startsWith("```")) {
                val firstNewline = trimmed.indexOf('\n')
                if (firstNewline >= 0) {
                    trimmed = trimmed.substring(firstNewline + 1)
                }
                val closingFence = trimmed.lastIndexOf("```")
                if (closingFence >= 0) {
                    trimmed = trimmed.substring(0, closingFence)
                }
                trimmed = trimmed.trim()
            }
            val startBrace = trimmed.indexOf('{')
            val endBrace = trimmed.lastIndexOf('}')
            return if (startBrace >= 0 && endBrace > startBrace) {
                trimmed.substring(startBrace, endBrace + 1)
            } else {
                trimmed
            }
        }

        /**
         * Safe JSON string extractor guarding against Android `JSONObject.optString` returning
         * the literal string `"null"` for JSON `null` values.
         */
        private fun JSONObject.optCleanString(key: String, fallback: String = ""): String {
            if (!has(key) || isNull(key)) return fallback
            val value = optString(key, fallback).trim()
            return if (value.isEmpty() || value.equals("null", ignoreCase = true)) fallback else value
        }

        /**
         * Fence-tolerant, NaN/`"null"`-safe JSON parser for Gemini Vision structured output
         * supporting both native `0..1000` integer coordinates and legacy `0.0..1.0` float
         * coordinates, with strict sanity filtering against empty/degenerate boxes and placeholders.
         */
        fun parseVisionResponseJson(
            jsonString: String,
            roomLocation: String,
            cameraZoomRatio: Float = 1.0f
        ): Pair<String, List<AiRecognizedDevice>> {
            val cleanJson = extractJsonObjectString(jsonString)
            val root = runCatching { JSONObject(cleanJson) }.getOrNull()
                ?: return Pair("Unable to parse vision response.", emptyList())
            val arr = root.optJSONArray("detections")
            val list = mutableListOf<AiRecognizedDevice>()
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val rawName = obj.optCleanString("objectName")
                    if (rawName.isBlank() || isNonDetectionPlaceholder(rawName)) continue

                    val confidence = obj.optInt("confidence", 0).coerceIn(0, 100)
                    if (confidence < 45) continue

                    val rawXMinVal = obj.optDouble("boxXMin", Double.NaN)
                    val rawYMinVal = obj.optDouble("boxYMin", Double.NaN)
                    val rawXMaxVal = obj.optDouble("boxXMax", Double.NaN)
                    val rawYMaxVal = obj.optDouble("boxYMax", Double.NaN)

                    val coords = listOf(rawXMinVal, rawYMinVal, rawXMaxVal, rawYMaxVal)
                        .filter { !it.isNaN() && !it.isInfinite() }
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

                    val boxArea = (xMax - xMin) * (yMax - yMin)
                    if (boxArea > 0.92f && confidence < 85) continue

                    val rawRange = if (obj.has("estimatedRangeMeters") && !obj.isNull("estimatedRangeMeters")) {
                        obj.optDouble("estimatedRangeMeters", Double.NaN)
                    } else {
                        Double.NaN
                    }
                    val estRange = if (rawRange.isNaN() || rawRange.isInfinite() || rawRange <= 0.0) {
                        0f
                    } else {
                        rawRange.toFloat().coerceIn(0.2f, 15.0f)
                    }

                    val matchedId = obj.optCleanString("matchedSignatureId")
                        .takeIf { it.isNotEmpty() && !it.equals("none", ignoreCase = true) }

                    val rawCategory = obj.optCleanString("deviceCategory", "CONSUMER_ELECTRONICS").uppercaseUs()
                    val inferredCategory = inferCameraCategory(rawName, rawCategory)
                    val rawThreat = obj.optCleanString("threatLevel").uppercaseUs()
                    val resolvedThreat = when {
                        rawThreat in setOf("LOW", "MEDIUM", "HIGH", "CRITICAL") -> rawThreat
                        inferredCategory == "HIDDEN_CAMERA" || inferredCategory == "LISTENING_DEVICE" -> "CRITICAL"
                        inferredCategory == "SECURITY_CAMERA" -> "HIGH"
                        else -> "MEDIUM"
                    }

                    list.add(
                        AiRecognizedDevice(
                            objectName = rawName,
                            concealmentHost = obj.optCleanString("concealmentHost", roomLocation).ifBlank { roomLocation },
                            threatLevel = resolvedThreat,
                            confidence = confidence,
                            explanation = obj.optCleanString("explanation", "Visual camera/device match confirmed in live frame."),
                            mitigationStep = obj.optCleanString("mitigationStep", "Inspect lens orientation, status LED, and power cable."),
                            boxCenterX = ((xMin + xMax) * 0.5f).coerceIn(0.04f, 0.96f),
                            boxCenterY = ((yMin + yMax) * 0.5f).coerceIn(0.04f, 0.96f),
                            boxXMin = xMin,
                            boxYMin = yMin,
                            boxXMax = xMax,
                            boxYMax = yMax,
                            isLiveTracked = false,
                            electronicSignature = obj.optCleanString("electronicSignature", "Active Optical / Electronic Hardware"),
                            shapeProfile = obj.optCleanString("shapeProfile", "Camera / Device Housing"),
                            irSignalStatus = obj.optCleanString("irSignalStatus", "Passive / No Visible IR"),
                            glintSignature = obj.optCleanString("glintSignature", "Optical Lens / Housing"),
                            estimatedRangeMeters = estRange,
                            matchedSignatureId = matchedId,
                            deviceCategory = inferredCategory,
                            cameraVisualCues = obj.optCleanString("cameraVisualCues")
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
            val summary = root.optCleanString("sceneSummary").ifBlank { defaultSummary }
            return summary to list
        }

        private fun normalizeCoord(value: Double, isThousandScale: Boolean, fallback: Float): Float {
            if (value.isNaN() || value.isInfinite()) return fallback
            val scaled = if (isThousandScale) (value / 1000.0).toFloat() else value.toFloat()
            return scaled.coerceIn(0.01f, 0.99f)
        }

        private fun isNonDetectionPlaceholder(name: String): Boolean {
            val lower = name.lowercaseUs()
            return lower == "none" ||
                lower == "null" ||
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
            val lower = name.lowercaseUs()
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

        fun needsCropReVerification(device: AiRecognizedDevice): Boolean {
            val cat = device.deviceCategory.uppercaseUs()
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

        fun parseCropVerificationJson(
            jsonString: String,
            original: AiRecognizedDevice
        ): AiRecognizedDevice? {
            val cleanJson = extractJsonObjectString(jsonString)
            val root = JSONObject(cleanJson)
            val confirmed = root.optBoolean("confirmed", false)
            if (!confirmed) return null

            val refinedConf = root.optInt("refinedConfidence", original.confidence).coerceIn(0, 99)
            if (refinedConf < 55) return null

            val refinedName = root.optCleanString("refinedName")
                .takeIf { it.isNotBlank() && !isNonDetectionPlaceholder(it) }
                ?: original.objectName

            val rawCat = root.optCleanString("deviceCategory", original.deviceCategory).uppercaseUs()
            val resolvedCat = inferCameraCategory(refinedName, rawCat)

            val rawThreat = root.optCleanString("threatLevel", original.threatLevel).uppercaseUs()
            val resolvedThreat = if (rawThreat in setOf("LOW", "MEDIUM", "HIGH", "CRITICAL")) {
                rawThreat
            } else {
                original.threatLevel
            }

            val evidence = root.optCleanString("visualEvidence")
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
