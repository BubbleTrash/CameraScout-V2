package com.example.data.ai

import com.example.data.model.AiRecognizedDevice
import com.example.data.model.GroundingSourceLink
import com.example.data.model.OpticalAnomalyPoint
import com.example.data.model.WirelessSignalItem

/**
 * Pure-Kotlin YUV_420_888 optical camera frame snapshot decoupled from CameraX `ImageProxy` so
 * Near-IR, specular lens glint, and differential strobe pipelines run identically on hardware
 * frames and deterministic synthetic physics tests.
 */
data class OpticalFrame(
    val width: Int,
    val height: Int,
    val yPlane: ByteArray,
    val uPlane: ByteArray,
    val vPlane: ByteArray,
    val yRowStride: Int,
    val uvRowStride: Int,
    val uvPixelStride: Int,
    val rotationDegrees: Int = 0,
    val isFrontCamera: Boolean = false,
    val timestampNs: Long = 0L,
    val torchActive: Boolean = false
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is OpticalFrame) return false
        return width == other.width &&
            height == other.height &&
            yPlane.contentEquals(other.yPlane) &&
            uPlane.contentEquals(other.uPlane) &&
            vPlane.contentEquals(other.vPlane) &&
            yRowStride == other.yRowStride &&
            uvRowStride == other.uvRowStride &&
            uvPixelStride == other.uvPixelStride &&
            rotationDegrees == other.rotationDegrees &&
            isFrontCamera == other.isFrontCamera &&
            timestampNs == other.timestampNs &&
            torchActive == other.torchActive
    }

    override fun hashCode(): Int {
        var result = width
        result = 31 * result + height
        result = 31 * result + yPlane.contentHashCode()
        result = 31 * result + uPlane.contentHashCode()
        result = 31 * result + vPlane.contentHashCode()
        result = 31 * result + yRowStride
        result = 31 * result + uvRowStride
        result = 31 * result + uvPixelStride
        result = 31 * result + rotationDegrees
        result = 31 * result + isFrontCamera.hashCode()
        result = 31 * result + timestampNs.hashCode()
        result = 31 * result + torchActive.hashCode()
        return result
    }
}

/**
 * Auxiliary multi-modal sensor snapshot passed alongside an optical camera frame to cloud AI
 * Vision or [OnDeviceVisionFallback].
 */
data class VisionTelemetryContext(
    val filterModeName: String = "OMNI_ELECTRONICS",
    val opticalHotspots: List<OpticalAnomalyPoint> = emptyList(),
    val currentMagneticUt: Float = 0f,
    val magneticDeltaUt: Float = 0f,
    val acRippleRmsUt: Float = 0f,
    val wirelessSignals: List<WirelessSignalItem> = emptyList(),
    val cameraZoomRatio: Float = 1.0f,
    val targetFilterFocus: String = "CAMERAS_AND_BUGS_ONLY"
)

data class AiVisionFrameResult(
    val sceneSummary: String,
    val devices: List<AiRecognizedDevice>,
    val usedFastModel: Boolean,
    val fromOfflineFallback: Boolean = false,
    val latencyMs: Long = 0L
)

data class ThreatIntelResult(
    val answerText: String,
    val searchQueries: List<String> = emptyList(),
    val sources: List<GroundingSourceLink> = emptyList(),
    val searchSuggestionsHtml: String? = null,
    val isOfflineFallback: Boolean = false
)

data class SafetyLocatorResult(
    val answerText: String,
    val sources: List<GroundingSourceLink> = emptyList(),
    val hasMapsAttribution: Boolean = false,
    val isOfflineFallback: Boolean = false
)

/**
 * Clean abstraction over cloud Gemini AI Vision / Search / Maps grounding and corroborated
 * offline fallback.
 */
interface VisionAiPort {
    val isCloudConfigured: Boolean

    suspend fun analyzeFrame(
        frameJpeg: ByteArray,
        width: Int,
        height: Int,
        roomLocation: String,
        telemetryContext: VisionTelemetryContext,
        activeCatalogDigest: String,
        useFastModel: Boolean
    ): Result<AiVisionFrameResult>

    suspend fun lookupThreatIntel(query: String): Result<ThreatIntelResult>

    suspend fun locateSafetyResources(
        query: String,
        latitude: Double? = null,
        longitude: Double? = null
    ): Result<SafetyLocatorResult>
}
