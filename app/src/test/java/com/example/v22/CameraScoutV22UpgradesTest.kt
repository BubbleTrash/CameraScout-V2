package com.example.v22

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import androidx.core.content.FileProvider
import androidx.room.Room
import androidx.room.testing.MigrationTestHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.ai.DirectGeminiVisionClient
import com.example.data.ai.GeminiApiHttpException
import com.example.data.ai.OnDeviceVisionFallback
import com.example.data.ai.OpticalFrame
import com.example.data.ai.VisionAiBackend
import com.example.data.ai.VisionTelemetryContext
import com.example.data.auth.SessionState
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.local.DeviceSignatureCatalog
import com.example.data.local.EvidencePhotoStore
import com.example.data.local.SyncStatus
import com.example.data.local.toEntity
import com.example.data.model.DetectionType
import com.example.data.model.GuidedRoomSweepCatalog
import com.example.data.model.GuidedSweepState
import com.example.data.model.ScanLog
import com.example.data.model.SweepEnvironmentPreset
import com.example.data.model.ThreatLevel
import com.example.data.pdf.PdfGenerationService
import com.example.data.pdf.PdfPassphrasePolicy
import com.example.data.preferences.ApiKeyVault
import com.example.data.sensors.LanCameraFingerprintEngine
import com.example.data.sensors.LanCameraScanner
import com.example.e2e.harness.E2ePdfOracle
import com.example.e2e.harness.FakeMonotonicClock
import com.example.e2e.harness.TestDispatcherProvider
import com.example.util.OfflineOpticalCameraClassifier
import com.example.util.ProximityTrend
import com.example.util.ProximityTrendTracker
import com.google.firebase.FirebaseApp
import com.google.firebase.firestore.Exclude
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Comprehensive verification suite covering all 6 CameraScout V2.2 upgrades:
 * 1. Encrypted BYOK Gemini API key vault ([ApiKeyVault])
 * 2. Header-only Direct Gemini REST Vision client ([DirectGeminiVisionClient]) & BYOK routing
 *    in [AiObjectRecognitionService]
 * 3. Offline passive dome/aperture optical classifier ([OfflineOpticalCameraClassifier]) &
 *    [OnDeviceVisionFallback] integration with zero false positives
 * 4. RFC-1918 LAN subnet & RTSP/Hikvision/Dahua/ESP32/ONVIF fingerprinting
 *    ([LanCameraFingerprintEngine])
 * 5. Guided multi-environment room sweep checklists ([GuidedRoomSweepCatalog], [GuidedSweepState])
 *    & rolling hot-cold proximity trend sparkline ([ProximityTrendTracker])
 * 6. On-device annotated evidence photo store ([EvidencePhotoStore]), Room v2->v3 migration,
 *    Firestore `@Exclude` isolation, and AES-256 PDF visual evidence exhibits ([PdfGenerationService])
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class CameraScoutV22UpgradesTest {

    @get:Rule
    val migrationTestHelper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        CameraScoutSignatureDatabase::class.java,
        emptyList(),
        FrameworkSQLiteOpenHelperFactory()
    )

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearFirebaseApps()
        resetFileProviderCache()
        context.getSharedPreferences(ApiKeyVault.PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
        File(context.filesDir, EvidencePhotoStore.EVIDENCE_DIR).deleteRecursively()
        File(context.cacheDir, PdfGenerationService.AUDIT_REPORTS_DIR).deleteRecursively()
    }

    @After
    fun tearDown() {
        clearFirebaseApps()
        File(context.filesDir, EvidencePhotoStore.EVIDENCE_DIR).deleteRecursively()
        File(context.cacheDir, PdfGenerationService.AUDIT_REPORTS_DIR).deleteRecursively()
    }

    private fun clearFirebaseApps() {
        FirebaseApp.getApps(context).toList().forEach { app ->
            runCatching { app.delete() }
        }
    }

    private fun resetFileProviderCache() {
        val cacheField = FileProvider::class.java.getDeclaredField("sCache")
        cacheField.isAccessible = true
        (cacheField.get(null) as? MutableMap<*, *>)?.clear()
    }

    // =========================================================================
    // Upgrade 1: Hardware-Backed Encrypted BYOK Gemini API Key Vault
    // =========================================================================

    @Test
    fun apiKeyVault_encryptsRoundTripsMasksValidatesAndNeverHijacksJcaPriority1() {
        val vault = ApiKeyVault(context)
        val buildConfigFallback = "AIzaSyBuildConfigFallbackKey0001"
        val userKey = "AIzaSyDemoUserKey9876543210XyZ9"

        // Initial clean state
        assertFalse(vault.hasUserApiKey())
        assertEquals("", vault.apiKeyFlow.value)
        assertEquals("", vault.getEffectiveApiKey())
        assertEquals(buildConfigFallback, vault.getEffectiveApiKey(buildConfigFallback))
        assertEquals(ApiKeyVault.NOT_CONFIGURED_LABEL, vault.maskedPreview())
        assertEquals("AIza••••0001", vault.maskedPreview(buildConfigFallback))

        // Strict format validation rejects blank, too short (<16), too long (>256), whitespace, and control chars
        assertFalse("Blank key must be rejected", vault.saveUserApiKey(""))
        assertFalse("Whitespace-only key must be rejected", vault.saveUserApiKey("    "))
        assertFalse("15-char key (< 16) must be rejected", vault.saveUserApiKey("AIzaSyShort1234"))
        assertFalse("257-char key (> 256) must be rejected", vault.saveUserApiKey("A".repeat(257)))
        assertFalse("Internal space must be rejected", vault.saveUserApiKey("AIzaSyValidKey WithSpace1234"))
        assertFalse("Internal tab must be rejected", vault.saveUserApiKey("AIzaSyValidKey\tWithTab1234"))
        assertFalse("Newline control char must be rejected", vault.saveUserApiKey("AIzaSyValidKey\nNewline1234"))
        assertFalse("ISO control char must be rejected", vault.saveUserApiKey("AIzaSyValidKey\u0007Bell123456"))
        assertFalse("Vault must remain empty after rejected saves", vault.hasUserApiKey())

        // Valid key (with surrounding whitespace trimmed) encrypts & persists
        assertTrue("Valid BYOK key must be accepted", vault.saveUserApiKey("  $userKey  "))
        assertTrue(vault.hasUserApiKey())
        assertEquals(userKey, vault.apiKeyFlow.value)

        // Raw SharedPreferences storage MUST NOT contain plaintext key or middle substring
        val rawPrefs = context.getSharedPreferences(ApiKeyVault.PREFS_NAME, Context.MODE_PRIVATE).all
        assertTrue("Expected encrypted entry persisted in SharedPreferences", rawPrefs.isNotEmpty())
        for ((prefKey, prefVal) in rawPrefs) {
            val serialized = prefVal?.toString().orEmpty()
            assertFalse("Preference '$prefKey' must never store plaintext API key", serialized.contains(userKey))
            assertFalse(
                "Preference '$prefKey' must never expose middle plaintext chars",
                serialized.contains("DemoUserKey9876")
            )
        }

        // Fresh ApiKeyVault instance decrypts and round-trips the persisted key cleanly
        val reloadedVault = ApiKeyVault(context)
        assertTrue(reloadedVault.hasUserApiKey())
        assertEquals(userKey, reloadedVault.apiKeyFlow.value)

        // Priority resolution: saved user BYOK key overrides buildConfig fallback
        assertEquals(userKey, reloadedVault.getEffectiveApiKey(buildConfigFallback))

        // Masked preview reveals only prefix/suffix and hides middle characters
        val preview = reloadedVault.maskedPreview(buildConfigFallback)
        assertEquals("AIza••••XyZ9", preview)
        assertFalse("Masked preview must hide middle key body", preview.contains("DemoUserKey"))

        // Clearing user key reverts seamlessly to buildConfig fallback
        reloadedVault.clearUserApiKey()
        assertFalse(reloadedVault.hasUserApiKey())
        assertEquals("", reloadedVault.apiKeyFlow.value)
        assertEquals(buildConfigFallback, reloadedVault.getEffectiveApiKey(buildConfigFallback))
        assertEquals("AIza••••0001", reloadedVault.maskedPreview(buildConfigFallback))
        assertEquals(ApiKeyVault.NOT_CONFIGURED_LABEL, reloadedVault.maskedPreview())

        // Reloading after clear confirms durable removal
        val afterClearVault = ApiKeyVault(context)
        assertFalse(afterClearVault.hasUserApiKey())

        // JCA provider ordering invariant
        E2ePdfOracle.assertJcaPriority1NotHijacked()
    }

    // =========================================================================
    // Upgrade 2: Direct Gemini REST Vision Client & BYOK Routing
    // =========================================================================

    @Test
    fun directGeminiVisionClient_sendsHeaderOnlyKeyAndParsesStructuredJsonResponse() = runTest {
        val dispatchers = TestDispatcherProvider(testScheduler)
        val secretKey = "AIzaSyDirectVisionTestKey1234567890"
        val sampleJpeg = encodeUniformGrayJpeg(width = 64, height = 64, luma = 128)

        assertEquals("x-goog-api-key", DirectGeminiVisionClient.API_KEY_HEADER)

        val expectedPayloadJson = JSONObject()
            .put("overallRisk", "HIGH")
            .put("sceneSummary", "White ceiling dome CCTV security camera visible.")
            .put(
                "detections",
                JSONArray().put(
                    JSONObject()
                        .put("objectName", "Dome CCTV Security Camera")
                        .put("matchedSignatureId", "cam_cctv_dome_security")
                        .put("deviceCategory", "SECURITY_CAMERA")
                        .put("threatLevel", "HIGH")
                        .put("confidence", 93)
                        .put("boxYMin", 180)
                        .put("boxXMin", 320)
                        .put("boxYMax", 460)
                        .put("boxXMax", 620)
                )
            )
            .toString()

        var capturedUrl = ""
        var capturedApiKey = ""
        var capturedBody = ""
        var capturedTimeoutMs = 0L

        val client = DirectGeminiVisionClient(dispatchers = dispatchers) { url, apiKey, requestBodyJson, timeoutMs ->
            capturedUrl = url
            capturedApiKey = apiKey
            capturedBody = requestBodyJson
            capturedTimeoutMs = timeoutMs
            Result.success(buildGeminiRestEnvelope(expectedPayloadJson))
        }

        val fastResult = client.analyzeCameraFrame(
            apiKey = secretKey,
            jpegBytes = sampleJpeg,
            prompt = "Inspect room frame for surveillance cameras.",
            useFastModel = true
        )

        assertTrue("Expected direct vision request to succeed, got ${fastResult.exceptionOrNull()}", fastResult.isSuccess)
        assertTrue("Endpoint must use HTTPS", capturedUrl.startsWith("https://generativelanguage.googleapis.com/"))
        assertTrue("Fast call must target fast model", capturedUrl.contains(DirectGeminiVisionClient.DEFAULT_FAST_MODEL))
        assertTrue("Endpoint must invoke :generateContent", capturedUrl.endsWith(":generateContent"))
        assertFalse("API key must NEVER appear in request URL", capturedUrl.contains(secretKey))
        assertFalse("URL must NEVER carry ?key= query parameter", capturedUrl.contains("key=", ignoreCase = true))
        assertEquals("API key must be passed for x-goog-api-key header transport", secretKey, capturedApiKey)
        assertTrue("Expected positive request timeout", capturedTimeoutMs > 0L)

        // Verify structured JSON request payload
        val requestRoot = JSONObject(capturedBody)
        val genConfig = requestRoot.getJSONObject("generationConfig")
        assertEquals("application/json", genConfig.getString("responseMimeType"))
        assertEquals(0.1, genConfig.getDouble("temperature"), 0.001)
        val parts = requestRoot.getJSONArray("contents").getJSONObject(0).getJSONArray("parts")
        assertEquals("image/jpeg", parts.getJSONObject(0).getJSONObject("inlineData").getString("mimeType"))
        assertTrue(parts.getJSONObject(0).getJSONObject("inlineData").getString("data").isNotBlank())
        assertEquals("Inspect room frame for surveillance cameras.", parts.getJSONObject(1).getString("text"))

        // Verify parsed candidate text matches structured JSON
        val extractedText = fastResult.getOrThrow()
        val parsed = JSONObject(extractedText)
        assertEquals("HIGH", parsed.getString("overallRisk"))
        assertEquals(
            "Dome CCTV Security Camera",
            parsed.getJSONArray("detections").getJSONObject(0).getString("objectName")
        )

        // Verify deep scan routes to deep model
        val deepResult = client.analyzeCameraFrame(
            apiKey = secretKey,
            jpegBytes = sampleJpeg,
            prompt = "Deep forensic scan.",
            useFastModel = false
        )
        assertTrue(deepResult.isSuccess)
        assertTrue("Deep call must target deep model", capturedUrl.contains(DirectGeminiVisionClient.DEFAULT_DEEP_MODEL))

        // Verify HTTP error redacts any leaked key string (both raw key and ?key= query form)
        val errorClient = DirectGeminiVisionClient(dispatchers = dispatchers) { _, _, _, _ ->
            Result.failure(
                GeminiApiHttpException(
                    403,
                    "Forbidden for key $secretKey at https://generativelanguage.googleapis.com/v1beta?key=$secretKey"
                )
            )
        }
        val errResult = errorClient.analyzeCameraFrame(
            apiKey = secretKey,
            jpegBytes = sampleJpeg,
            prompt = "Inspect room frame.",
            useFastModel = true
        )
        assertTrue(errResult.isFailure)
        val httpError = errResult.exceptionOrNull()
        assertTrue("Expected GeminiApiHttpException", httpError is GeminiApiHttpException)
        assertEquals(403, (httpError as GeminiApiHttpException).statusCode)
        val safeMsg = httpError.message.orEmpty()
        assertFalse("Error message must NEVER leak raw API key", safeMsg.contains(secretKey))
        assertTrue("Error message must redact leaked key", safeMsg.contains("[REDACTED]"))

        // Verify JSON error body redaction as well
        val jsonErrorClient = DirectGeminiVisionClient(dispatchers = dispatchers) { _, _, _, _ ->
            Result.success(
                JSONObject()
                    .put(
                        "error",
                        JSONObject()
                            .put("code", 401)
                            .put("message", "API key not valid: $secretKey")
                    )
                    .toString()
            )
        }
        val jsonErrResult = jsonErrorClient.analyzeCameraFrame(
            apiKey = secretKey,
            jpegBytes = sampleJpeg,
            prompt = "Inspect room frame.",
            useFastModel = true
        )
        assertTrue(jsonErrResult.isFailure)
        val jsonErrMsg = jsonErrResult.exceptionOrNull()?.message.orEmpty()
        assertFalse("JSON API error must NEVER leak raw API key", jsonErrMsg.contains(secretKey))
        assertTrue(jsonErrMsg.contains("[REDACTED]"))
    }

    @Test
    fun directGeminiVisionClient_validateApiKeyAndGenerateTextPromptHandleEdgeCases() = runTest {
        val dispatchers = TestDispatcherProvider(testScheduler)
        val validKey = "AIzaSyValidateTestKey998877665544"
        var networkCalls = 0
        var lastBody = ""

        val client = DirectGeminiVisionClient(dispatchers = dispatchers) { _, _, requestBodyJson, _ ->
            networkCalls += 1
            lastBody = requestBodyJson
            Result.success(
                buildGeminiRestEnvelope(
                    candidateText = "OK",
                    thoughtPrefix = "Internal reasoning token that must be excluded."
                )
            )
        }

        // Blank and short keys fail fast locally without invoking HTTP executor
        assertTrue(client.validateApiKey("").isFailure)
        assertTrue(client.validateApiKey("short_key").isFailure)
        assertEquals("Invalid keys must not trigger network calls", 0, networkCalls)

        // Valid key strips thought parts and formats confirmation cleanly
        val validation = client.validateApiKey(validKey)
        assertTrue("Expected validation success, got ${validation.exceptionOrNull()}", validation.isSuccess)
        assertEquals(1, networkCalls)
        val confirmation = validation.getOrThrow()
        assertTrue(confirmation.contains(DirectGeminiVisionClient.DEFAULT_FAST_MODEL))
        assertTrue(confirmation.contains("OK"))
        assertFalse("Thought part text must be filtered out", confirmation.contains("Internal reasoning"))
        val genConfig = JSONObject(lastBody).getJSONObject("generationConfig")
        assertEquals(16, genConfig.getInt("maxOutputTokens"))

        // Blocked candidate response fails cleanly with blockReason
        val blockedClient = DirectGeminiVisionClient(dispatchers = dispatchers) { _, _, _, _ ->
            Result.success(
                JSONObject()
                    .put("promptFeedback", JSONObject().put("blockReason", "SAFETY"))
                    .toString()
            )
        }
        val blockedResult = blockedClient.generateTextPrompt(validKey, "Analyze fixture")
        assertTrue(blockedResult.isFailure)
        assertTrue(blockedResult.exceptionOrNull()?.message.orEmpty().contains("SAFETY"))
    }

    @Test
    fun aiObjectRecognitionService_routesToDirectApiKeyWhenFirebaseUnconfiguredAndFallsBackOnError() = runTest {
        val clock = FakeMonotonicClock(initialUptimeMs = 20_000L)
        val dispatchers = TestDispatcherProvider(testScheduler)
        val byokKey = "AIzaSyByokRoutingTestKey1122334455"
        val quietFrameJpeg = encodeUniformGrayJpeg(width = 64, height = 64, luma = 140)

        var shouldFail = false
        var executorCalls = 0

        val domeVisionPayload = JSONObject()
            .put("overallRisk", "HIGH")
            .put("sceneSummary", "Detected ceiling-mounted Dome CCTV Security Camera.")
            .put(
                "detections",
                JSONArray().put(
                    JSONObject()
                        .put("objectName", "Dome CCTV Security Camera")
                        .put("matchedSignatureId", "cam_cctv_dome_security")
                        .put("deviceCategory", "SECURITY_CAMERA")
                        .put("concealmentHost", "Ceiling")
                        .put("threatLevel", "HIGH")
                        .put("confidence", 92)
                        .put("estimatedRangeMeters", 2.4)
                        .put("explanation", "Clear dark spherical lens inside white ceiling dome housing.")
                        .put("mitigationStep", "Verify authorization with facility security.")
                        .put("boxYMin", 200)
                        .put("boxXMin", 300)
                        .put("boxYMax", 500)
                        .put("boxXMax", 650)
                )
            )
            .toString()

        val fakeDirectClient = DirectGeminiVisionClient(dispatchers = dispatchers) { _, _, _, _ ->
            executorCalls += 1
            if (shouldFail) {
                Result.failure(GeminiApiHttpException(503, "Transient upstream error for $byokKey"))
            } else {
                Result.success(buildGeminiRestEnvelope(domeVisionPayload))
            }
        }

        val service = AiObjectRecognitionService(
            appContext = null,
            clock = clock,
            dispatchers = dispatchers,
            apiKeyProvider = { byokKey },
            directVisionClient = fakeDirectClient
        )

        // Firebase is unconfigured -> MUST route to DIRECT_API_KEY
        assertEquals(VisionAiBackend.DIRECT_API_KEY, service.activeBackend)
        assertTrue(service.isCloudConfigured)

        // 1. Successful BYOK Vision analysis
        val successResult = service.analyzeFrame(
            frameJpeg = quietFrameJpeg,
            width = 320,
            height = 240,
            roomLocation = "Hotel Corridor",
            telemetryContext = VisionTelemetryContext(),
            activeCatalogDigest = "",
            useFastModel = true
        ).getOrThrow()

        assertFalse("Direct BYOK success must not report offline fallback", successResult.fromOfflineFallback)
        assertEquals(1, successResult.devices.size)
        val detected = successResult.devices.first()
        assertEquals("Dome CCTV Security Camera", detected.objectName)
        assertEquals("SECURITY_CAMERA", detected.deviceCategory)
        assertEquals("HIGH", detected.threatLevel)
        assertEquals(92, detected.confidence)
        assertEquals("cam_cctv_dome_security", detected.matchedSignatureId)
        assertFalse(service.isInErrorBackoff())
        assertEquals(1, executorCalls)

        // 2. Simulated HTTP failure -> engages monotonic backoff & falls back cleanly to offline mode
        shouldFail = true
        val failedResult = service.analyzeFrame(
            frameJpeg = quietFrameJpeg,
            width = 320,
            height = 240,
            roomLocation = "Hotel Corridor",
            telemetryContext = VisionTelemetryContext(),
            activeCatalogDigest = "",
            useFastModel = true
        ).getOrThrow()

        assertTrue("HTTP failure must fall back cleanly to offline mode", failedResult.fromOfflineFallback)
        assertTrue("Quiet room offline fallback must return 0 false detections", failedResult.devices.isEmpty())
        assertTrue("Backoff must engage after direct API failure", service.isInErrorBackoff())
        assertEquals(AiObjectRecognitionService.BASE_BACKOFF_MS, service.remainingBackoffMs())
        assertEquals(2, executorCalls)

        // 3. Subsequent call during active backoff MUST skip cloud call and stay in offline fallback
        val duringBackoff = service.analyzeFrame(
            frameJpeg = quietFrameJpeg,
            width = 320,
            height = 240,
            roomLocation = "Hotel Corridor",
            telemetryContext = VisionTelemetryContext(),
            activeCatalogDigest = "",
            useFastModel = true
        ).getOrThrow()
        assertTrue(duringBackoff.fromOfflineFallback)
        assertEquals("Cloud client must not be invoked while backoff is active", 2, executorCalls)

        // 4. After backoff expires and upstream recovers -> resumes DIRECT_API_KEY and resets backoff
        clock.advanceByMs(AiObjectRecognitionService.BASE_BACKOFF_MS + 1L)
        shouldFail = false
        assertFalse(service.isInErrorBackoff())

        val recovered = service.analyzeFrame(
            frameJpeg = quietFrameJpeg,
            width = 320,
            height = 240,
            roomLocation = "Hotel Corridor",
            telemetryContext = VisionTelemetryContext(),
            activeCatalogDigest = "",
            useFastModel = true
        ).getOrThrow()
        assertFalse(recovered.fromOfflineFallback)
        assertEquals("Dome CCTV Security Camera", recovered.devices.first().objectName)
        assertEquals(3, executorCalls)
        assertFalse(service.isInErrorBackoff())
    }

    @Test
    fun aiObjectRecognitionService_routesThreatIntelAndSafetyLocatorThroughDirectByokAndOfflineFallback() = runTest {
        val clock = FakeMonotonicClock(initialUptimeMs = 5_000L)
        val dispatchers = TestDispatcherProvider(testScheduler)
        var currentKey = "AIzaSyIntelLocatorByokKey55667788"
        var lastPrompt = ""

        val fakeClient = DirectGeminiVisionClient(dispatchers = dispatchers) { _, _, bodyJson, _ ->
            lastPrompt = JSONObject(bodyJson)
                .getJSONArray("contents")
                .getJSONObject(0)
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
            Result.success(buildGeminiRestEnvelope("Verified direct BYOK advisory response."))
        }

        val service = AiObjectRecognitionService(
            appContext = null,
            clock = clock,
            dispatchers = dispatchers,
            apiKeyProvider = { currentKey },
            directVisionClient = fakeClient
        )

        val directIntel = service.lookupThreatIntel("ESP32-CAM").getOrThrow()
        assertFalse(directIntel.isOfflineFallback)
        assertTrue(directIntel.answerText.contains("Verified direct BYOK"))
        assertTrue(lastPrompt.contains("ESP32-CAM"))

        val directSafety = service.locateSafetyResources("Seattle, WA", latitude = 47.6062, longitude = -122.3321).getOrThrow()
        assertFalse(directSafety.isOfflineFallback)
        assertFalse(directSafety.hasMapsAttribution)
        assertTrue(lastPrompt.contains("Seattle, WA"))
        assertTrue(lastPrompt.contains("47.6062"))

        // Removing key switches cleanly to OFFLINE_ON_DEVICE
        currentKey = ""
        assertEquals(VisionAiBackend.OFFLINE_ON_DEVICE, service.activeBackend)
        assertFalse(service.isCloudConfigured)

        val offlineIntel = service.lookupThreatIntel("C0:56:E3:11:22:33").getOrThrow()
        assertTrue(offlineIntel.isOfflineFallback)
        assertTrue(offlineIntel.answerText.contains("Hikvision", ignoreCase = true))

        val offlineSafety = service.locateSafetyResources("Seattle, WA").getOrThrow()
        assertTrue(offlineSafety.isOfflineFallback)
        assertTrue(offlineSafety.answerText.contains("Seattle, WA"))
    }

    // =========================================================================
    // Upgrade 3: Offline Passive Dome & Lens Aperture Classifier
    // =========================================================================

    @Test
    fun offlineOpticalCameraClassifier_detectsPassiveWhiteCeilingDomeWithDarkCircularLensAperture() {
        val domeBitmap = createPassiveCeilingDomeBitmap(
            width = 320,
            height = 240,
            centerX = 160.5f,
            centerY = 120.5f,
            ceilingY = 195,
            housingRadius = 26f,
            housingY = 230,
            apertureRadius = 10f,
            apertureY = 22
        )

        try {
            // 1. Direct classifier detection
            val candidates = OfflineOpticalCameraClassifier.detectPassiveCameraDomes(domeBitmap)
            assertEquals("Expected exactly 1 passive ceiling dome candidate", 1, candidates.size)
            val candidate = candidates.first()
            assertTrue("Expected confidence >= 68, got ${candidate.confidence}", candidate.confidence >= 68)
            assertEquals(0.50f, candidate.normalizedX, 0.05f)
            assertEquals(0.50f, candidate.normalizedY, 0.05f)
            assertTrue(candidate.boxXMin < candidate.normalizedX && candidate.normalizedX < candidate.boxXMax)
            assertTrue(candidate.boxYMin < candidate.normalizedY && candidate.normalizedY < candidate.boxYMax)

            // 2. OnDeviceVisionFallback integration with $0 cloud API
            val fallbackResult = OnDeviceVisionFallback().analyze(
                roomLocation = "Gym Ceiling",
                telemetryContext = VisionTelemetryContext(
                    opticalHotspots = emptyList(),
                    currentMagneticUt = 45f,
                    magneticDeltaUt = 1f,
                    acRippleRmsUt = 0.2f,
                    wirelessSignals = emptyList()
                ),
                activeSignatures = DeviceSignatureCatalog.defaultSignatures,
                nowUptimeMs = 12_000L,
                frameBitmap = domeBitmap
            )

            assertTrue(fallbackResult.fromOfflineFallback)
            assertEquals("Expected 1 passive dome device in offline fallback", 1, fallbackResult.devices.size)
            val device = fallbackResult.devices.first()
            assertTrue("Expected confidence >= 68, got ${device.confidence}", device.confidence >= 68)
            assertTrue("Passive dome must set hasDarkApertureCore = true", device.hasDarkApertureCore)
            assertEquals("Offline passive dome must not fabricate range", 0f, device.estimatedRangeMeters, 0.0001f)
            assertEquals("SECURITY_CAMERA", device.deviceCategory)
            assertTrue(device.objectName.contains("Passive Dome", ignoreCase = true))
        } finally {
            domeBitmap.recycle()
        }
    }

    @Test
    fun offlineOpticalCameraClassifier_rejectsUniformWallsStraightDoorEdgesAndColorfulGlossyKettlebells() {
        val fallback = OnDeviceVisionFallback()
        val baselineTelemetry = VisionTelemetryContext(
            opticalHotspots = emptyList(),
            currentMagneticUt = 45f,
            magneticDeltaUt = 1f,
            acRippleRmsUt = 0.2f,
            wirelessSignals = emptyList()
        )

        // (a) Uniform gray wall
        val uniformWall = createBitmapFromGenerator(320, 240) { _, _ -> Color.rgb(140, 140, 140) }
        // (b) High-contrast black-and-white vertical door frame edge
        val doorFrameEdge = createBitmapFromGenerator(320, 240) { x, _ ->
            if (x < 160) Color.rgb(20, 20, 20) else Color.rgb(240, 240, 240)
        }
        // (c) Glossy purple, teal, and red circular gym kettlebells with bright specular highlights
        val glossyKettlebells = createBitmapFromGenerator(320, 240) { x, y ->
            val fx = x.toFloat()
            val fy = y.toFloat()
            when {
                // Specular gloss highlights on each kettlebell
                isInsideCircle(fx, fy, 67f, 108f, 5f) -> Color.rgb(252, 245, 255)
                isInsideCircle(fx, fy, 152f, 108f, 5f) -> Color.rgb(245, 255, 255)
                isInsideCircle(fx, fy, 237f, 108f, 5f) -> Color.rgb(255, 245, 245)
                // Deep saturated centers (high chroma, dark luma)
                isInsideCircle(fx, fy, 75f, 120f, 10f) -> Color.rgb(65, 10, 105)   // Deep purple
                isInsideCircle(fx, fy, 160f, 120f, 10f) -> Color.rgb(5, 72, 85)   // Deep teal
                isInsideCircle(fx, fy, 245f, 120f, 10f) -> Color.rgb(110, 12, 15) // Deep red
                // Saturated circular kettlebell housings
                isInsideCircle(fx, fy, 75f, 120f, 26f) -> Color.rgb(110, 25, 165) // Purple
                isInsideCircle(fx, fy, 160f, 120f, 26f) -> Color.rgb(15, 155, 165) // Teal
                isInsideCircle(fx, fy, 245f, 120f, 26f) -> Color.rgb(195, 25, 30)  // Red
                // Neutral gym floor/wall background
                else -> Color.rgb(200, 200, 200)
            }
        }

        try {
            val scenes = listOf(
                "uniform gray wall" to uniformWall,
                "black-and-white vertical door frame edge" to doorFrameEdge,
                "glossy purple/teal/red circular gym kettlebells" to glossyKettlebells
            )
            for ((sceneName, bitmap) in scenes) {
                val direct = OfflineOpticalCameraClassifier.detectPassiveCameraDomes(bitmap)
                assertTrue(
                    "Expected ZERO passive dome detections on $sceneName (got $direct)",
                    direct.isEmpty()
                )
                val fallbackResult = fallback.analyze(
                    roomLocation = "Gym Floor",
                    telemetryContext = baselineTelemetry,
                    activeSignatures = DeviceSignatureCatalog.defaultSignatures,
                    nowUptimeMs = 14_000L,
                    frameBitmap = bitmap
                )
                assertTrue(
                    "Expected ZERO offline fallback detections on $sceneName (got ${fallbackResult.devices})",
                    fallbackResult.devices.isEmpty()
                )
            }
        } finally {
            uniformWall.recycle()
            doorFrameEdge.recycle()
            glossyKettlebells.recycle()
        }
    }

    @Test
    fun offlineOpticalCameraClassifier_detectsPassiveDomeOnRawYuvOpticalFrameWithRotationAndRejectsInvalidInputs() {
        val width = 320
        val height = 240
        val yPlane = ByteArray(width * height)
        val uvWidth = width / 2
        val uvHeight = height / 2
        val uPlane = ByteArray(uvWidth * uvHeight) { 128.toByte() }
        val vPlane = ByteArray(uvWidth * uvHeight) { 128.toByte() }

        // Place dome off-center at (241, 73) => ux=0.75, uy=0.30; 90-degree rotation maps to (0.70, 0.75)
        for (y in 0 until height) {
            val rowBase = y * width
            for (x in 0 until width) {
                val dx = x - 241f
                val dy = y - 73f
                val distSq = dx * dx + dy * dy
                val luma = when {
                    distSq <= 10f * 10f -> 22
                    distSq <= 26f * 26f -> 230
                    else -> 195
                }
                yPlane[rowBase + x] = luma.toByte()
            }
        }

        val frame = OpticalFrame(
            width = width,
            height = height,
            yPlane = yPlane,
            uPlane = uPlane,
            vPlane = vPlane,
            yRowStride = width,
            uvRowStride = uvWidth,
            uvPixelStride = 1,
            rotationDegrees = 90,
            isFrontCamera = false
        )

        val candidates = OfflineOpticalCameraClassifier.detectPassiveCameraDomes(frame, viewportAspectRatio = 0f)
        assertEquals("Expected 1 passive dome from YUV OpticalFrame", 1, candidates.size)
        val hit = candidates.first()
        assertTrue("Expected confidence >= 68, got ${hit.confidence}", hit.confidence >= 68)
        assertEquals(0.70f, hit.normalizedX, 0.05f)
        assertEquals(0.75f, hit.normalizedY, 0.05f)

        // Guard checks: recycled bitmap, undersized bitmap, empty YUV frame all return emptyList safely
        val recycled = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888)
        recycled.recycle()
        assertTrue(OfflineOpticalCameraClassifier.detectPassiveCameraDomes(recycled).isEmpty())

        val tiny = Bitmap.createBitmap(24, 24, Bitmap.Config.ARGB_8888)
        try {
            assertTrue(OfflineOpticalCameraClassifier.detectPassiveCameraDomes(tiny).isEmpty())
        } finally {
            tiny.recycle()
        }

        val emptyFrame = OpticalFrame(
            width = 320,
            height = 240,
            yPlane = ByteArray(0),
            uPlane = ByteArray(0),
            vPlane = ByteArray(0),
            yRowStride = 320,
            uvRowStride = 160,
            uvPixelStride = 1
        )
        assertTrue(OfflineOpticalCameraClassifier.detectPassiveCameraDomes(emptyFrame).isEmpty())
    }

    // =========================================================================
    // Upgrade 4: LAN Subnet & RTSP / ONVIF / Vendor Camera Fingerprinting
    // =========================================================================

    @Test
    fun lanCameraFingerprintEngine_validatesPrivateRfc1918SubnetsAndBuilds253HostCandidates() {
        // Valid RFC-1918 private addresses
        assertTrue(LanCameraFingerprintEngine.isPrivateIpv4("192.168.1.42"))
        assertTrue(LanCameraFingerprintEngine.isPrivateIpv4("10.0.0.5"))
        assertTrue(LanCameraFingerprintEngine.isPrivateIpv4("172.16.4.9"))
        assertTrue(LanCameraFingerprintEngine.isPrivateIpv4("172.31.255.254"))

        // Public, loopback, link-local, out-of-range, and malformed addresses MUST be rejected
        assertFalse(LanCameraFingerprintEngine.isPrivateIpv4("8.8.8.8"))
        assertFalse(LanCameraFingerprintEngine.isPrivateIpv4("127.0.0.1"))
        assertFalse(LanCameraFingerprintEngine.isPrivateIpv4("169.254.1.1"))
        assertFalse(LanCameraFingerprintEngine.isPrivateIpv4("172.32.0.1"))
        assertFalse(LanCameraFingerprintEngine.isPrivateIpv4("172.15.255.255"))
        assertFalse(LanCameraFingerprintEngine.isPrivateIpv4("100.64.0.1"))
        assertFalse(LanCameraFingerprintEngine.isPrivateIpv4("999.1.1.1"))
        assertFalse(LanCameraFingerprintEngine.isPrivateIpv4(""))
        assertFalse(LanCameraFingerprintEngine.isPrivateIpv4("192.168.01.1"))
        assertFalse(LanCameraFingerprintEngine.isPrivateIpv4("2001:db8::1"))

        // Subnet candidate generation produces 253 unique hosts (.1..254 excluding self)
        val candidates = LanCameraFingerprintEngine.buildSubnetCandidates("192.168.1.42")
        assertEquals(253, candidates.size)
        assertEquals(253, candidates.toSet().size)
        assertFalse("Local device IP must be excluded", "192.168.1.42" in candidates)
        assertFalse("Network address .0 must be excluded", "192.168.1.0" in candidates)
        assertFalse("Broadcast address .255 must be excluded", "192.168.1.255" in candidates)
        assertTrue("192.168.1.1" in candidates)
        assertTrue("192.168.1.254" in candidates)
        assertTrue(candidates.all { it.startsWith("192.168.1.") && LanCameraFingerprintEngine.isPrivateIpv4(it) })

        // Non-private IPs produce zero scan targets
        assertTrue(LanCameraFingerprintEngine.buildSubnetCandidates("8.8.8.8").isEmpty())
        assertTrue(LanCameraFingerprintEngine.buildSubnetCandidates("127.0.0.1").isEmpty())

        // Verify scanner initial clean idle contract without opening sockets
        val scanner = LanCameraScanner(context)
        assertFalse(scanner.isScanning.value)
        assertTrue(scanner.lanFindings.value.isEmpty())
        assertEquals(LanCameraScanner.IDLE_STATUS_MESSAGE, scanner.statusMessage.value)
        scanner.stopSweep()
        assertFalse(scanner.isScanning.value)
    }

    @Test
    fun lanCameraFingerprintEngine_classifiesRtspHikvisionDahuaEsp32OnvifAndIgnoresBenignDevices() {
        // 1. Confirmed RTSP stream (port 554 + RTSP/1.0 200 OK banner) -> CRITICAL
        val rtsp = LanCameraFingerprintEngine.classifyEndpoint(
            ipAddress = "192.168.1.50",
            openPorts = listOf(554),
            rtspBanner = "RTSP/1.0 200 OK\r\nCSeq: 1\r\nPublic: OPTIONS, DESCRIBE, SETUP, PLAY",
            httpServerHeader = null,
            httpTitle = null,
            mdnsServiceName = null,
            nowUptimeMs = 1_000L
        )
        assertNotNull(rtsp)
        assertEquals("CRITICAL", requireNotNull(rtsp).threatLevel)
        assertTrue(rtsp.confidence >= 95)
        assertTrue(554 in rtsp.openPorts)

        // 2. Hikvision (port 8000 + App-webs server header) -> CRITICAL, port-only 8000 -> HIGH
        val hikvisionCorroborated = LanCameraFingerprintEngine.classifyEndpoint(
            ipAddress = "192.168.1.51",
            openPorts = listOf(8000, 80),
            rtspBanner = null,
            httpServerHeader = "App-webs/",
            httpTitle = "Web",
            mdnsServiceName = null,
            nowUptimeMs = 1_100L
        )
        assertNotNull(hikvisionCorroborated)
        assertEquals("CRITICAL", requireNotNull(hikvisionCorroborated).threatLevel)
        assertTrue(hikvisionCorroborated.vendorHint.contains("Hikvision", ignoreCase = true))

        val hikvisionPortOnly = LanCameraFingerprintEngine.classifyEndpoint(
            ipAddress = "192.168.1.52",
            openPorts = listOf(8000),
            rtspBanner = null,
            httpServerHeader = null,
            httpTitle = null,
            mdnsServiceName = null
        )
        assertNotNull(hikvisionPortOnly)
        assertEquals("HIGH", requireNotNull(hikvisionPortOnly).threatLevel)
        assertTrue(hikvisionPortOnly.vendorHint.contains("Hikvision", ignoreCase = true))

        // 3. Dahua (port 37777) -> HIGH
        val dahua = LanCameraFingerprintEngine.classifyEndpoint(
            ipAddress = "192.168.1.53",
            openPorts = listOf(37777),
            rtspBanner = null,
            httpServerHeader = null,
            httpTitle = null,
            mdnsServiceName = null
        )
        assertNotNull(dahua)
        assertEquals("HIGH", requireNotNull(dahua).threatLevel)
        assertTrue(dahua.vendorHint.contains("Dahua", ignoreCase = true))

        // 4. ESP32-CAM (port 80 + "ESP32-CAM MJPEG Stream" HTML title) -> HIGH
        val esp32 = LanCameraFingerprintEngine.classifyEndpoint(
            ipAddress = "192.168.1.54",
            openPorts = listOf(80),
            rtspBanner = null,
            httpServerHeader = null,
            httpTitle = "ESP32-CAM MJPEG Stream",
            mdnsServiceName = null
        )
        assertNotNull(esp32)
        assertEquals("HIGH", requireNotNull(esp32).threatLevel)
        assertTrue(esp32.vendorHint.contains("ESP32", ignoreCase = true))
        assertEquals("ESP32-CAM MJPEG Stream", esp32.hostName)

        // 5. ONVIF (port 8899) -> HIGH
        val onvif = LanCameraFingerprintEngine.classifyEndpoint(
            ipAddress = "192.168.1.55",
            openPorts = listOf(8899),
            rtspBanner = null,
            httpServerHeader = null,
            httpTitle = null,
            mdnsServiceName = null
        )
        assertNotNull(onvif)
        assertEquals("HIGH", requireNotNull(onvif).threatLevel)
        assertTrue(onvif.vendorHint.contains("ONVIF", ignoreCase = true))
        assertTrue(onvif.protocolSummary.contains("ONVIF", ignoreCase = true))

        // 6. Benign consumer network devices MUST all return null (zero false positives)
        assertNull(
            "Benign Router Login must be ignored",
            LanCameraFingerprintEngine.classifyEndpoint(
                ipAddress = "192.168.1.1",
                openPorts = listOf(80),
                rtspBanner = null,
                httpServerHeader = "lighttpd/1.4",
                httpTitle = "Router Login",
                mdnsServiceName = null
            )
        )
        assertNull(
            "Chromecast must be ignored",
            LanCameraFingerprintEngine.classifyEndpoint(
                ipAddress = "192.168.1.10",
                openPorts = listOf(8008),
                rtspBanner = null,
                httpServerHeader = null,
                httpTitle = "Chromecast",
                mdnsServiceName = "Living Room Chromecast"
            )
        )
        assertNull(
            "HP LaserJet printer must be ignored",
            LanCameraFingerprintEngine.classifyEndpoint(
                ipAddress = "192.168.1.11",
                openPorts = listOf(80),
                rtspBanner = null,
                httpServerHeader = "HP-ChaiSOE/1.0",
                httpTitle = "HP LaserJet Pro M404dn",
                mdnsServiceName = null
            )
        )
        assertNull(
            "Sonos speaker must be ignored",
            LanCameraFingerprintEngine.classifyEndpoint(
                ipAddress = "192.168.1.12",
                openPorts = listOf(1400),
                rtspBanner = null,
                httpServerHeader = "Linux UPnP/1.0 Sonos/70.3",
                httpTitle = "Sonos Beam",
                mdnsServiceName = "Sonos Living Room"
            )
        )
        assertNull(
            "AppleTV media box must be ignored",
            LanCameraFingerprintEngine.classifyEndpoint(
                ipAddress = "192.168.1.13",
                openPorts = listOf(7000),
                rtspBanner = null,
                httpServerHeader = "AirTunes/695.5",
                httpTitle = "AppleTV Bedroom",
                mdnsServiceName = "AppleTV"
            )
        )

        // Verify HTTP response header & HTML <title> parser utilities
        val rawHttp = "HTTP/1.1 200 OK\r\nServer: App-webs/\r\nContent-Type: text/html\r\n\r\n" +
            "<html><head><title>  ESP32-CAM\n  MJPEG Stream  </title></head></html>"
        assertEquals("App-webs/", LanCameraFingerprintEngine.extractHttpServerHeader(rawHttp))
        assertEquals("ESP32-CAM MJPEG Stream", LanCameraFingerprintEngine.extractHttpTitle(rawHttp))
    }

    // =========================================================================
    // Upgrade 5: Guided Room Sweep Checklists & Proximity Trend Sparkline
    // =========================================================================

    @Test
    fun guidedRoomSweep_allPresetsPopulatedAndPureStateTransitionsAreIsolated() {
        val presets = SweepEnvironmentPreset.entries
        assertEquals(4, presets.size)

        val allIds = mutableSetOf<String>()
        for (preset in presets) {
            val checkpoints = GuidedRoomSweepCatalog.checkpointsFor(preset)
            assertTrue(
                "Preset ${preset.name} must have >= 6 checkpoints (found ${checkpoints.size})",
                checkpoints.size >= 6
            )
            for (cp in checkpoints) {
                assertTrue(cp.id.isNotBlank())
                assertTrue(cp.title.isNotBlank())
                assertTrue(cp.targetHint.isNotBlank())
                assertTrue(cp.recommendedTool.isNotBlank())
                assertFalse(cp.isCleared)
                assertTrue("Checkpoint ID '${cp.id}' must be globally unique", allIds.add(cp.id))
            }
        }

        // Pure immutable state transitions
        var state = GuidedSweepState()
        assertEquals(SweepEnvironmentPreset.HOTEL_AIRBNB, state.selectedPreset)
        assertEquals(0, state.clearedCount)
        assertEquals(0f, state.progressFraction, 0.0001f)
        assertFalse(state.isPresetComplete)

        val hotelCheckpoints = state.activeCheckpoints()
        val carCheckpoints = GuidedRoomSweepCatalog.checkpointsFor(SweepEnvironmentPreset.RENTAL_CAR)

        // Unknown / foreign-preset IDs are safely ignored
        val unchanged = state.toggleCheckpoint(carCheckpoints.first().id)
        assertEquals(state, unchanged)
        assertEquals(0, unchanged.clearedCount)

        // Toggle single hotel checkpoint on and off
        val oneCleared = state.toggleCheckpoint(hotelCheckpoints.first().id)
        assertEquals(1, oneCleared.clearedCount)
        assertEquals(1f / hotelCheckpoints.size.toFloat(), oneCleared.progressFraction, 0.0001f)
        assertTrue(oneCleared.activeCheckpoints().first().isCleared)
        assertFalse(oneCleared.isPresetComplete)

        val untoggled = oneCleared.toggleCheckpoint(hotelCheckpoints.first().id)
        assertEquals(0, untoggled.clearedCount)
        assertEquals(0f, untoggled.progressFraction, 0.0001f)

        // Clear every hotel checkpoint -> preset reaches 100% completion
        for (cp in hotelCheckpoints) {
            state = state.toggleCheckpoint(cp.id)
        }
        assertEquals(hotelCheckpoints.size, state.clearedCount)
        assertEquals(1f, state.progressFraction, 0.0001f)
        assertTrue(state.isPresetComplete)

        // Switch to Rental Car preset -> independent progress starts at 0
        state = state.selectPreset(SweepEnvironmentPreset.RENTAL_CAR)
        assertEquals(SweepEnvironmentPreset.RENTAL_CAR, state.selectedPreset)
        assertEquals(0, state.clearedCount)
        assertFalse(state.isPresetComplete)

        // Clear 2 Rental Car checkpoints
        state = state.toggleCheckpoint(carCheckpoints[0].id)
            .toggleCheckpoint(carCheckpoints[1].id)
        assertEquals(2, state.clearedCount)
        assertEquals(2f / carCheckpoints.size.toFloat(), state.progressFraction, 0.0001f)

        // Switch back to Hotel -> all Hotel checkpoints are still cleared
        state = state.selectPreset(SweepEnvironmentPreset.HOTEL_AIRBNB)
        assertTrue(state.isPresetComplete)
        assertEquals(hotelCheckpoints.size, state.clearedCount)

        // resetCurrentPreset() clears ONLY the active preset (Hotel) and leaves Rental Car intact
        state = state.resetCurrentPreset()
        assertEquals(0, state.clearedCount)
        assertEquals(0f, state.progressFraction, 0.0001f)
        assertFalse(state.isPresetComplete)

        val backToCar = state.selectPreset(SweepEnvironmentPreset.RENTAL_CAR)
        assertEquals("Rental Car progress must survive Hotel reset", 2, backToCar.clearedCount)
    }

    @Test
    fun proximityTrendTracker_classifiesCloserSteadyAwayIgnoresNonFiniteAndNormalizesSparkline() {
        val tracker = ProximityTrendTracker(maxSamples = 12, trendThreshold = 3.0f)

        // Empty default state
        val initial = tracker.currentSnapshot()
        assertTrue(initial.history.isEmpty())
        assertTrue(initial.normalizedSparkline.isEmpty())
        assertEquals(ProximityTrend.STEADY, initial.trend)
        assertEquals(0f, initial.peakValue, 0.0001f)
        assertEquals(0f, initial.latestValue, 0.0001f)

        // 1. Ascending EMF sequence (8 samples: preceding mean 44.5 -> recent mean 64.5, delta +20 >= 3.0)
        var snap = initial
        for (sample in listOf(42f, 44f, 45f, 47f, 54f, 60f, 68f, 76f)) {
            snap = tracker.recordSample(sample)
        }
        assertEquals(ProximityTrend.GETTING_CLOSER, snap.trend)
        assertEquals(76f, snap.peakValue, 0.0001f)
        assertEquals(76f, snap.latestValue, 0.0001f)
        assertEquals(8, snap.history.size)
        assertEquals(8, snap.normalizedSparkline.size)
        assertEquals(0f, snap.normalizedSparkline.first(), 0.0001f)
        assertEquals(1f, snap.normalizedSparkline.last(), 0.0001f)
        assertTrue(snap.normalizedSparkline.all { it.isFinite() && it in 0f..1f })

        // 2. Non-finite inputs (NaN, +Infinity, -Infinity) are safely ignored without altering state
        val afterNan = tracker.recordSample(Float.NaN)
        val afterPosInf = tracker.recordSample(Float.POSITIVE_INFINITY)
        val afterNegInf = tracker.recordSample(Float.NEGATIVE_INFINITY)
        assertEquals(snap, afterNan)
        assertEquals(snap, afterPosInf)
        assertEquals(snap, afterNegInf)

        // 3. Descending sequence (preceding 4 = 54,60,68,76 [64.5] -> recent 4 = 66,60,54,49 [57.25], delta -7.25)
        for (sample in listOf(66f, 60f, 54f, 49f)) {
            snap = tracker.recordSample(sample)
        }
        assertEquals(ProximityTrend.MOVING_AWAY, snap.trend)
        assertEquals(76f, snap.peakValue, 0.0001f)
        assertEquals(49f, snap.latestValue, 0.0001f)
        assertEquals(12, snap.history.size)
        assertTrue(snap.normalizedSparkline.all { it.isFinite() && it in 0f..1f })

        // 4. Bounded maxSamples window + steady flat baseline
        repeat(10) {
            snap = tracker.recordSample(45f)
        }
        assertEquals("Rolling window must stay bounded to maxSamples", 12, snap.history.size)
        assertEquals(12, snap.normalizedSparkline.size)
        assertEquals(ProximityTrend.STEADY, snap.trend)
        assertTrue(snap.normalizedSparkline.all { it.isFinite() && it in 0f..1f })

        // 5. Flat baseline on fresh tracker emits centered 0.5f sparkline strictly inside 0f..1f
        val flatTracker = ProximityTrendTracker(maxSamples = 10, trendThreshold = 3.0f)
        var flatSnap = flatTracker.currentSnapshot()
        repeat(8) {
            flatSnap = flatTracker.recordSample(48.0f)
        }
        assertEquals(ProximityTrend.STEADY, flatSnap.trend)
        assertTrue(flatSnap.normalizedSparkline.all { it == 0.5f && it in 0f..1f })

        // 6. Reset clears history & peak cleanly
        val resetSnap = tracker.reset()
        assertTrue(resetSnap.history.isEmpty())
        assertTrue(resetSnap.normalizedSparkline.isEmpty())
        assertEquals(ProximityTrend.STEADY, resetSnap.trend)
        assertEquals(0f, resetSnap.peakValue, 0.0001f)
        assertEquals(0f, resetSnap.latestValue, 0.0001f)
    }

    // =========================================================================
    // Upgrade 6: Evidence Photo Store, Room v2->v3 Migration, & PDF Photo Exhibits
    // =========================================================================

    @Test
    fun evidencePhotoStore_savesAnnotatedDownscaledJpegBlocksPathTraversalAndDeletesCleanly() {
        val store = EvidencePhotoStore(context)
        val largeBitmap = createRichPatternBitmap(width = 1280, height = 960)
        val outsideSentinel = File(context.filesDir, "outside_sentinel_secret.jpg")

        try {
            val savedPath = store.saveAnnotatedSnapshot(
                logId = "log_ev_001",
                sourceBitmap = largeBitmap,
                boxXMin = 0.25f,
                boxYMin = 0.20f,
                boxXMax = 0.75f,
                boxYMax = 0.80f,
                labelText = "Dome CCTV Security Camera • 92%"
            )

            assertNotNull("Expected annotated snapshot to save cleanly", savedPath)
            assertFalse("Source bitmap must NEVER be recycled by store", largeBitmap.isRecycled)

            val savedFile = File(requireNotNull(savedPath))
            val expectedDirCanonical = File(context.filesDir, EvidencePhotoStore.EVIDENCE_DIR).canonicalPath
            assertTrue("Saved JPEG must exist on disk", savedFile.isFile)
            assertEquals("Snapshot must reside inside filesDir/evidence_snapshots", expectedDirCanonical, savedFile.parentFile?.canonicalPath)
            assertTrue(savedFile.name.endsWith(".jpg"))

            val jpegBytes = requireNotNull(store.readEvidenceBytes(savedPath)) { "Expected readable JPEG bytes" }
            assertTrue("Expected JPEG magic header FF D8 FF", jpegBytes.size >= 3 &&
                (jpegBytes[0].toInt() and 0xFF) == 0xFF &&
                (jpegBytes[1].toInt() and 0xFF) == 0xD8 &&
                (jpegBytes[2].toInt() and 0xFF) == 0xFF)

            val decoded = requireNotNull(BitmapFactory.decodeByteArray(jpegBytes, 0, jpegBytes.size)) {
                "Expected decodable JPEG snapshot"
            }
            try {
                val maxDim = maxOf(decoded.width, decoded.height)
                assertTrue(
                    "Downscaled JPEG max dimension must be <= ${EvidencePhotoStore.MAX_IMAGE_EDGE_PX} (was $maxDim)",
                    maxDim <= EvidencePhotoStore.MAX_IMAGE_EDGE_PX
                )
                assertEquals(640, decoded.width)
                assertEquals(480, decoded.height)
            } finally {
                decoded.recycle()
            }

            // Save two additional snapshots for deleteEvidence & pruneOrphans checks
            val activePath = requireNotNull(
                store.saveAnnotatedSnapshot(logId = "log_ev_keep", sourceBitmap = largeBitmap)
            )
            val orphanPath = requireNotNull(
                store.saveAnnotatedSnapshot(logId = "log_ev_orphan", sourceBitmap = largeBitmap)
            )

            // Recycled bitmap MUST safely return null without throwing
            largeBitmap.recycle()
            assertTrue(largeBitmap.isRecycled)
            assertNull(
                "Recycled source bitmap must safely return null",
                store.saveAnnotatedSnapshot(logId = "log_ev_recycled", sourceBitmap = largeBitmap)
            )

            // Strict path traversal blocking (relative, absolute, and sibling escape)
            assertNull(store.resolveSafeEvidenceFile("../etc/passwd"))
            assertNull(store.resolveSafeEvidenceFile("/etc/passwd"))

            outsideSentinel.writeBytes(byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0x00))
            val traversalPath = "${File(context.filesDir, EvidencePhotoStore.EVIDENCE_DIR).absolutePath}/../${outsideSentinel.name}"
            assertNull("Traversal path escaping evidence_snapshots must be blocked", store.resolveSafeEvidenceFile(traversalPath))
            assertNull(store.readEvidenceBytes(traversalPath))
            store.deleteEvidence(traversalPath)
            assertTrue("deleteEvidence must NEVER delete files outside evidence_snapshots", outsideSentinel.exists())

            // deleteEvidence deletes legitimate snapshot cleanly
            store.deleteEvidence(savedPath)
            assertFalse("Deleted evidence file must be removed from disk", savedFile.exists())
            assertNull(store.resolveSafeEvidenceFile(savedPath))

            // pruneOrphans deletes unreferenced snapshots while preserving active ones
            store.pruneOrphans(setOf(activePath))
            assertTrue("Active referenced snapshot must be preserved", File(activePath).exists())
            assertNotNull(store.resolveSafeEvidenceFile(activePath))
            assertFalse("Unreferenced orphan snapshot must be pruned", File(orphanPath).exists())
            assertNull(store.resolveSafeEvidenceFile(orphanPath))
        } finally {
            if (!largeBitmap.isRecycled) {
                largeBitmap.recycle()
            }
            outsideSentinel.delete()
        }
    }

    @Test
    fun roomMigration2To3_preservesExistingLogsAndPersistsEvidenceImagePath() = runBlocking {
        val dbName = "v22_migration_2_to_3_test.db"
        context.deleteDatabase(dbName)

        // 1. Create real v2 database from exported 2.json schema and insert a pre-upgrade v2 log row
        migrationTestHelper.createDatabase(dbName, 2).apply {
            execSQL(
                """
                INSERT INTO scan_logs (
                    id, ownerUserId, title, detectionType, threatLevel, status, roomLocation,
                    sensorSummary, aiAnalysis, confidenceScore, peakMagnitudeUt, signalStrengthDbm,
                    macOrBssid, notes, createdAtEpochMs, updatedAtEpochMs, syncState
                ) VALUES (
                    'v2_legacy_log', 'local_guest', 'Legacy V2 Infrared Hit', 'OPTICAL_IR',
                    'HIGH', 'ACTIVE', 'Suite 308', 'IR Luma 92%', 'Pre-V2.2 analysis text',
                    91, NULL, NULL, NULL, 'Saved prior to V2.2 upgrade',
                    1735689600000, 1735689600000, 'SYNCED'
                )
                """.trimIndent()
            )
            close()
        }

        // 2. Open Room v3 database with explicit MIGRATION_2_3 (triggers migration + live v3 schema validation)
        val roomDb = Room.databaseBuilder(
            context,
            CameraScoutSignatureDatabase::class.java,
            dbName
        )
            .addMigrations(
                CameraScoutSignatureDatabase.MIGRATION_1_2,
                CameraScoutSignatureDatabase.MIGRATION_2_3
            )
            .allowMainThreadQueries()
            .setQueryExecutor { command -> command.run() }
            .setTransactionExecutor { command -> command.run() }
            .build()

        try {
            val scanLogDao = roomDb.scanLogDao()

            // Confirm pre-existing v2 row survived intact with evidenceImagePath == null
            val migratedV2Row = scanLogDao.getById(SessionState.LOCAL_GUEST_OWNER_ID, "v2_legacy_log")
            assertNotNull("Pre-existing v2 scan log must survive MIGRATION_2_3", migratedV2Row)
            val v2Entity = requireNotNull(migratedV2Row)
            assertEquals("Legacy V2 Infrared Hit", v2Entity.title)
            assertEquals("Suite 308", v2Entity.roomLocation)
            assertEquals(91L, v2Entity.confidenceScore)
            assertNull("Legacy v2 row must migrate with null evidenceImagePath", v2Entity.evidenceImagePath)
            assertNull(v2Entity.toDomain().evidenceImagePath)

            // Insert a v3 row with local evidenceImagePath and verify round-trip persistence
            val expectedPath = "/data/user/0/com.example/files/evidence_snapshots/v3_log_001.jpg"
            val v3DomainLog = ScanLog.create(
                id = "v3_log_001",
                userId = SessionState.LOCAL_GUEST_OWNER_ID,
                title = "Ceiling Dome Camera Exhibit",
                detectionType = DetectionType.AI_VISION,
                threatLevel = ThreatLevel.CRITICAL,
                roomLocation = "Executive Suite 901",
                sensorSummary = "Concentric Aperture Locked",
                aiAnalysis = "Dark circular lens confirmed.",
                confidenceScore = 94,
                createdAtEpochMs = 1_735_690_000_000L,
                evidenceImagePath = expectedPath
            )
            scanLogDao.upsert(
                v3DomainLog.toEntity(
                    ownerUserId = SessionState.LOCAL_GUEST_OWNER_ID,
                    syncState = SyncStatus.PENDING_UPSERT
                )
            )

            val persistedV3 = scanLogDao.getById(SessionState.LOCAL_GUEST_OWNER_ID, "v3_log_001")
            assertNotNull("Newly inserted v3 row must be readable", persistedV3)
            val v3Entity = requireNotNull(persistedV3)
            assertEquals(expectedPath, v3Entity.evidenceImagePath)
            assertEquals(expectedPath, v3Entity.toDomain().evidenceImagePath)

            // Firestore isolation invariant: getter MUST carry @Exclude so local file paths are never synced
            val getter = ScanLog::class.java.getMethod("getEvidenceImagePath")
            assertTrue(
                "ScanLog.getEvidenceImagePath() must carry Firestore @Exclude annotation",
                getter.isAnnotationPresent(Exclude::class.java)
            )
        } finally {
            roomDb.close()
            context.deleteDatabase(dbName)
        }
    }

    @Test
    fun pdfGenerationService_embedsCapturedEvidencePhotoExhibitsInAes256EncryptedPdf() = runTest {
        val dispatchers = TestDispatcherProvider(testScheduler)
        val store = EvidencePhotoStore(context)
        val pdfService = PdfGenerationService(context = context, ioDispatcher = dispatchers.io)
        val passphrase = "V22-Evidence-Seal#2026"

        val sourceBitmap = createRichPatternBitmap(width = 640, height = 480)
        val evidencePath = try {
            requireNotNull(
                store.saveAnnotatedSnapshot(
                    logId = "log_pdf_exhibit_1",
                    sourceBitmap = sourceBitmap,
                    boxXMin = 0.20f,
                    boxYMin = 0.20f,
                    boxXMax = 0.80f,
                    boxYMax = 0.75f,
                    labelText = "Ceiling Dome Camera • HIGH"
                )
            )
        } finally {
            sourceBitmap.recycle()
        }

        val logWithExhibit = ScanLog.create(
            id = "log_pdf_exhibit_1",
            userId = SessionState.LOCAL_GUEST_OWNER_ID,
            title = "Ceiling Dome Camera",
            detectionType = DetectionType.AI_VISION,
            threatLevel = ThreatLevel.HIGH,
            roomLocation = "Conference Room B",
            sensorSummary = "Offline Concentric Aperture Classifier",
            aiAnalysis = "Neutral dark circular lens core framed by white ceiling housing.",
            confidenceScore = 91,
            createdAtEpochMs = 1_735_690_500_000L,
            evidenceImagePath = evidencePath
        )
        val controlLog = logWithExhibit.copy(evidenceImagePath = null)

        val exhibitExport = pdfService.exportAuditPdf(
            logs = listOf(logWithExhibit),
            roomName = "Conference Room B",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted(passphrase),
            auditorLabel = "Field Auditor"
        )
        val controlExport = pdfService.exportAuditPdf(
            logs = listOf(controlLog),
            roomName = "Conference Room B",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted(passphrase),
            auditorLabel = "Field Auditor"
        )

        assertTrue("Encrypted PDF with exhibit must succeed, got ${exhibitExport.exceptionOrNull()}", exhibitExport.isSuccess)
        assertTrue("Control encrypted PDF must succeed, got ${controlExport.exceptionOrNull()}", controlExport.isSuccess)

        val exhibitPdf = exhibitExport.getOrThrow()
        val controlPdf = controlExport.getOrThrow()

        assertTrue(exhibitPdf.isEncrypted)
        assertTrue(controlPdf.isEncrypted)
        assertTrue(
            "PDF embedding JPEG evidence exhibit (${exhibitPdf.pdfFile.length()} bytes) must be strictly larger than control PDF (${controlPdf.pdfFile.length()} bytes)",
            exhibitPdf.pdfFile.length() > controlPdf.pdfFile.length()
        )

        // Decrypt with real iText7 PdfReader using correct passphrase and verify exhibit section
        val exhibitText = E2ePdfOracle.extractPdfText(exhibitPdf.pdfFile, passphrase)
        assertTrue(
            "Expected visual evidence header in decrypted PDF, got: $exhibitText",
            exhibitText.contains("CAPTURED VISUAL EVIDENCE EXHIBITS")
        )
        assertTrue("Expected Exhibit 1 caption in decrypted PDF", exhibitText.contains("Exhibit 1:"))
        assertTrue(exhibitText.contains("Ceiling Dome Camera"))
        assertTrue(exhibitText.contains("Conference Room B"))
        E2ePdfOracle.assertNoFabricatedTelemetry(exhibitText)

        // Control PDF without evidence photos must cleanly omit the visual evidence section
        val controlText = E2ePdfOracle.extractPdfText(controlPdf.pdfFile, passphrase)
        assertFalse(
            "Control PDF with no evidence photos must omit visual evidence section",
            controlText.contains("CAPTURED VISUAL EVIDENCE EXHIBITS")
        )

        // Wrong, empty, and legacy hardcoded passphrases MUST throw BadPasswordException
        E2ePdfOracle.assertPasswordRejected(exhibitPdf.pdfFile, "WrongV22Passphrase!")
        E2ePdfOracle.assertAllLegacyAndWrongPasswordsRejected(exhibitPdf.pdfFile)

        // JCA priority-1 provider MUST NEVER be hijacked by BouncyCastle
        E2ePdfOracle.assertJcaPriority1NotHijacked()
    }

    @Test
    fun pdfGenerationService_gracefullySkipsMissingCorruptOrNonImageEvidencePathsWithoutBreakingExport() = runTest {
        val dispatchers = TestDispatcherProvider(testScheduler)
        val pdfService = PdfGenerationService(context = context, ioDispatcher = dispatchers.io)
        val passphrase = "Resilient-Pdf-Audit#2026"

        val evidenceDir = File(context.filesDir, EvidencePhotoStore.EVIDENCE_DIR).apply { mkdirs() }
        val nonImageFile = File(evidenceDir, "corrupt_text.jpg").apply {
            writeText("NOT_A_VALID_JPEG_OR_PNG_HEADER")
        }
        val emptyFile = File(evidenceDir, "zero_byte.jpg").apply {
            writeBytes(ByteArray(0))
        }

        val logs = listOf(
            ScanLog.create(
                id = "log_missing_photo",
                title = "Missing Snapshot Target",
                detectionType = DetectionType.OPTICAL_IR,
                threatLevel = ThreatLevel.HIGH,
                roomLocation = "Hallway North",
                evidenceImagePath = File(evidenceDir, "does_not_exist.jpg").absolutePath
            ),
            ScanLog.create(
                id = "log_corrupt_photo",
                title = "Corrupt Snapshot Target",
                detectionType = DetectionType.LENS_GLINT,
                threatLevel = ThreatLevel.MEDIUM,
                roomLocation = "Hallway South",
                evidenceImagePath = nonImageFile.absolutePath
            ),
            ScanLog.create(
                id = "log_empty_photo",
                title = "Empty Snapshot Target",
                detectionType = DetectionType.MAGNETIC_EMF,
                threatLevel = ThreatLevel.LOW,
                roomLocation = "Entry Desk",
                peakMagnitudeUt = 64.5,
                evidenceImagePath = emptyFile.absolutePath
            )
        )

        val result = pdfService.exportAuditPdf(
            logs = logs,
            roomName = "Inspection Wing",
            passphrasePolicy = PdfPassphrasePolicy.Encrypted(passphrase),
            auditorLabel = "QA Inspector"
        )

        assertTrue("PDF export must succeed even when evidence files are missing or corrupt", result.isSuccess)
        val exported = result.getOrThrow()
        assertEquals(3, exported.logCount)

        val text = E2ePdfOracle.extractPdfText(exported.pdfFile, passphrase)
        assertFalse(
            "Invalid/missing evidence files must not emit empty exhibit section",
            text.contains("CAPTURED VISUAL EVIDENCE EXHIBITS")
        )
        assertTrue(text.contains("Missing Snapshot Target"))
        assertTrue(text.contains("Corrupt Snapshot Target"))
        assertTrue(text.contains("Empty Snapshot Target"))
        assertTrue(text.contains("64.5"))
        E2ePdfOracle.assertJcaPriority1NotHijacked()
    }

    // =========================================================================
    // Deterministic Bitmap & Gemini REST Envelope Helpers
    // =========================================================================

    private fun buildGeminiRestEnvelope(
        candidateText: String,
        thoughtPrefix: String? = null
    ): String {
        val parts = JSONArray()
        if (thoughtPrefix != null) {
            parts.put(
                JSONObject()
                    .put("thought", true)
                    .put("text", thoughtPrefix)
            )
        }
        parts.put(JSONObject().put("text", candidateText))
        val content = JSONObject()
            .put("role", "model")
            .put("parts", parts)
        val candidate = JSONObject().put("content", content)
        return JSONObject()
            .put("candidates", JSONArray().put(candidate))
            .toString()
    }

    private fun createPassiveCeilingDomeBitmap(
        width: Int,
        height: Int,
        centerX: Float,
        centerY: Float,
        ceilingY: Int,
        housingRadius: Float,
        housingY: Int,
        apertureRadius: Float,
        apertureY: Int
    ): Bitmap {
        val ceilingColor = Color.rgb(ceilingY, ceilingY, ceilingY)
        val housingColor = Color.rgb(housingY, housingY, housingY)
        val apertureColor = Color.rgb(apertureY, apertureY, apertureY)
        val apertureRSq = apertureRadius * apertureRadius
        val housingRSq = housingRadius * housingRadius

        return createBitmapFromGenerator(width, height) { x, y ->
            val dx = x.toFloat() - centerX
            val dy = y.toFloat() - centerY
            val distSq = dx * dx + dy * dy
            when {
                distSq <= apertureRSq -> apertureColor
                distSq <= housingRSq -> housingColor
                else -> ceilingColor
            }
        }
    }

    private fun createRichPatternBitmap(width: Int, height: Int): Bitmap {
        return createBitmapFromGenerator(width, height) { x, y ->
            val r = ((x * 255) / width.coerceAtLeast(1)) and 0xFF
            val g = ((y * 255) / height.coerceAtLeast(1)) and 0xFF
            val b = (((x xor y) * 3) % 256) and 0xFF
            Color.rgb(r, g, b)
        }
    }

    private fun encodeUniformGrayJpeg(width: Int, height: Int, luma: Int): ByteArray {
        val bmp = createBitmapFromGenerator(width, height) { _, _ -> Color.rgb(luma, luma, luma) }
        return try {
            ByteArrayOutputStream().use { bos ->
                assertTrue(bmp.compress(Bitmap.CompressFormat.JPEG, 85, bos))
                bos.toByteArray()
            }
        } finally {
            bmp.recycle()
        }
    }

    private fun createBitmapFromGenerator(
        width: Int,
        height: Int,
        pixelColorAt: (x: Int, y: Int) -> Int
    ): Bitmap {
        val pixels = IntArray(width * height)
        var index = 0
        for (y in 0 until height) {
            for (x in 0 until width) {
                pixels[index++] = pixelColorAt(x, y)
            }
        }
        return Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            setPixels(pixels, 0, width, 0, 0, width, height)
        }
    }

    private fun isInsideCircle(x: Float, y: Float, cx: Float, cy: Float, radius: Float): Boolean {
        val dx = x - cx
        val dy = y - cy
        return dx * dx + dy * dy <= radius * radius
    }
}
