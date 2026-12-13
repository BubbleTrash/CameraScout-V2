package com.example.data.ai

import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.core.dispatchers.DispatcherProvider
import com.example.data.preferences.ApiKeyVault
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * HTTP status exception raised by [DirectGeminiVisionClient] with API-key-redacted error details.
 */
class GeminiApiHttpException(
    val statusCode: Int,
    message: String
) : IOException(message)

/**
 * Pure `java.net.HttpURLConnection` HTTPS REST client for Google's Generative Language API
 * (`v1beta/models/{model}:generateContent`) requiring zero additional Gradle dependencies and
 * fully R8-safe.
 *
 * Security invariants:
 * - Always authenticates via the `x-goog-api-key` HTTP header — NEVER puts the API key in URL
 *   query parameters, logcat output, or exception messages.
 * - Enforces HTTPS (`https://`) endpoints exclusively.
 * - Supports deterministic unit testing via injectable [httpExecutor].
 */
class DirectGeminiVisionClient(
    dispatchers: DispatcherProvider = DefaultDispatcherProvider,
    private val httpExecutor: suspend (
        url: String,
        apiKey: String,
        requestBodyJson: String,
        timeoutMs: Long
    ) -> Result<String> = { url, apiKey, requestBodyJson, timeoutMs ->
        executeHttpsPost(
            dispatchers = dispatchers,
            url = url,
            apiKey = apiKey,
            requestBodyJson = requestBodyJson,
            timeoutMs = timeoutMs
        )
    }
) {

    /**
     * Sends a multimodal JPEG frame + forensic prompt to the direct Gemini REST API requesting
     * JSON output (`responseMimeType = "application/json"`, `temperature = 0.1`) and returns
     * the raw candidate model text from `candidates[0].content.parts[0].text`.
     */
    suspend fun analyzeCameraFrame(
        apiKey: String,
        jpegBytes: ByteArray,
        prompt: String,
        useFastModel: Boolean
    ): Result<String> {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return Result.failure(IllegalArgumentException("Gemini API key is not configured."))
        }
        if (jpegBytes.isEmpty()) {
            return Result.failure(IllegalArgumentException("Camera frame JPEG payload is empty."))
        }
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            return Result.failure(IllegalArgumentException("Vision analysis prompt cannot be empty."))
        }

        val model = if (useFastModel) DEFAULT_FAST_MODEL else DEFAULT_DEEP_MODEL
        val endpointUrl = buildEndpointUrl(model)
        val requestJson = buildVisionRequestJson(jpegBytes = jpegBytes, prompt = cleanPrompt)

        return executeAndExtractText(
            endpointUrl = endpointUrl,
            apiKey = cleanKey,
            requestJson = requestJson,
            timeoutMs = VISION_TIMEOUT_MS
        )
    }

    /**
     * Executes a text-only Gemini prompt (used for Threat Intelligence and Safety Resource
     * Locator queries when a direct BYOK Gemini API key is configured).
     */
    suspend fun generateTextPrompt(
        apiKey: String,
        prompt: String,
        model: String = DEFAULT_DEEP_MODEL
    ): Result<String> {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return Result.failure(IllegalArgumentException("Gemini API key is not configured."))
        }
        val cleanPrompt = prompt.trim()
        if (cleanPrompt.isEmpty()) {
            return Result.failure(IllegalArgumentException("Prompt cannot be empty."))
        }

        val endpointUrl = buildEndpointUrl(model)
        val requestJson = buildTextRequestJson(prompt = cleanPrompt, temperature = 0.2, maxOutputTokens = null)

        return executeAndExtractText(
            endpointUrl = endpointUrl,
            apiKey = cleanKey,
            requestJson = requestJson,
            timeoutMs = TEXT_TIMEOUT_MS
        )
    }

    /**
     * Sends a lightweight connectivity check against [DEFAULT_FAST_MODEL] for the Settings
     * "Test Key" button, returning a clean confirmation with model name or a redacted error.
     */
    suspend fun validateApiKey(apiKey: String): Result<String> {
        val cleanKey = apiKey.trim()
        if (cleanKey.isEmpty()) {
            return Result.failure(IllegalArgumentException("Enter a Gemini API key to test."))
        }
        if (!ApiKeyVault.isValidApiKeyFormat(cleanKey)) {
            return Result.failure(
                IllegalArgumentException(
                    "Invalid Gemini API key format (must be 16–256 non-whitespace characters)."
                )
            )
        }

        val model = DEFAULT_FAST_MODEL
        val endpointUrl = buildEndpointUrl(model)
        val requestJson = buildTextRequestJson(
            prompt = "Reply with OK.",
            temperature = 0.0,
            maxOutputTokens = 16
        )

        return executeAndExtractText(
            endpointUrl = endpointUrl,
            apiKey = cleanKey,
            requestJson = requestJson,
            timeoutMs = VALIDATE_TIMEOUT_MS
        ).map { reply ->
            val concise = reply.lineSequence()
                .firstOrNull { it.isNotBlank() }
                ?.trim()
                ?.take(24)
                ?: "OK"
            "Connected ($model): $concise"
        }
    }

    private suspend fun executeAndExtractText(
        endpointUrl: String,
        apiKey: String,
        requestJson: String,
        timeoutMs: Long
    ): Result<String> {
        val rawResult = try {
            httpExecutor(endpointUrl, apiKey, requestJson, timeoutMs)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }

        return rawResult.fold(
            onSuccess = { responseJson ->
                extractCandidateText(responseJson, apiKey)
            },
            onFailure = { err ->
                val safeMsg = redactApiKey(err.message ?: "Gemini API request failed.", apiKey)
                val sanitized = if (err is GeminiApiHttpException) {
                    GeminiApiHttpException(err.statusCode, safeMsg)
                } else {
                    IOException(safeMsg)
                }
                Result.failure(sanitized)
            }
        )
    }

    companion object {
        const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta/models"
        const val DEFAULT_FAST_MODEL = "gemini-2.5-flash-lite"
        const val DEFAULT_DEEP_MODEL = "gemini-2.5-flash"
        const val API_KEY_HEADER = "x-goog-api-key"

        private const val VISION_TIMEOUT_MS = 45_000L
        private const val TEXT_TIMEOUT_MS = 45_000L
        private const val VALIDATE_TIMEOUT_MS = 15_000L
        private const val MAX_RESPONSE_BYTES = 2 * 1024 * 1024

        private val QUERY_KEY_REGEX = Regex("([?&]key=)[^&\\s]+", RegexOption.IGNORE_CASE)

        fun buildEndpointUrl(model: String): String {
            val cleanModel = model.trim().removePrefix("models/").ifEmpty { DEFAULT_FAST_MODEL }
            return "$BASE_URL/$cleanModel:generateContent"
        }

        internal fun buildVisionRequestJson(jpegBytes: ByteArray, prompt: String): String {
            val inlineData = JSONObject()
                .put("mimeType", "image/jpeg")
                .put("data", ApiKeyVault.encodeBase64(jpegBytes))

            val parts = JSONArray()
                .put(JSONObject().put("inlineData", inlineData))
                .put(JSONObject().put("text", prompt))

            val contentObj = JSONObject()
                .put("role", "user")
                .put("parts", parts)

            val generationConfig = JSONObject()
                .put("temperature", 0.1)
                .put("responseMimeType", "application/json")

            return JSONObject()
                .put("contents", JSONArray().put(contentObj))
                .put("generationConfig", generationConfig)
                .toString()
        }

        internal fun buildTextRequestJson(
            prompt: String,
            temperature: Double = 0.2,
            maxOutputTokens: Int? = null
        ): String {
            val parts = JSONArray()
                .put(JSONObject().put("text", prompt))

            val contentObj = JSONObject()
                .put("role", "user")
                .put("parts", parts)

            val generationConfig = JSONObject()
                .put("temperature", temperature)
            if (maxOutputTokens != null && maxOutputTokens > 0) {
                generationConfig.put("maxOutputTokens", maxOutputTokens)
            }

            return JSONObject()
                .put("contents", JSONArray().put(contentObj))
                .put("generationConfig", generationConfig)
                .toString()
        }

        internal fun extractCandidateText(responseJson: String, apiKey: String = ""): Result<String> {
            val root = runCatching { JSONObject(responseJson) }.getOrNull()
                ?: return Result.failure(
                    IllegalStateException("Gemini API returned an invalid JSON payload.")
                )

            val apiError = root.optJSONObject("error")
            if (apiError != null) {
                val code = apiError.optInt("code", 500)
                val msg = apiError.optString("message", "").trim()
                    .ifEmpty { "Gemini API error ($code)." }
                return Result.failure(GeminiApiHttpException(code, redactApiKey(msg, apiKey)))
            }

            val candidates = root.optJSONArray("candidates")
            val firstCandidate = candidates?.optJSONObject(0)
            if (firstCandidate == null) {
                val blockReason = root.optJSONObject("promptFeedback")
                    ?.optString("blockReason", "")
                    ?.trim()
                    .orEmpty()
                val reasonMsg = if (blockReason.isNotEmpty()) {
                    "Gemini API returned no candidates (blocked: $blockReason)."
                } else {
                    "Gemini API returned no candidate responses."
                }
                return Result.failure(IllegalStateException(reasonMsg))
            }

            val parts = firstCandidate.optJSONObject("content")?.optJSONArray("parts")
            if (parts == null || parts.length() == 0) {
                return Result.failure(
                    IllegalStateException("Gemini API candidate response contained no content parts.")
                )
            }

            val visibleTexts = mutableListOf<String>()
            val allTexts = mutableListOf<String>()
            for (i in 0 until parts.length()) {
                val part = parts.optJSONObject(i) ?: continue
                if (!part.has("text") || part.isNull("text")) continue
                val text = part.optString("text", "")
                if (text.isNotEmpty()) {
                    allTexts.add(text)
                    if (!part.optBoolean("thought", false)) {
                        visibleTexts.add(text)
                    }
                }
            }

            val resolved = (if (visibleTexts.isNotEmpty()) visibleTexts else allTexts)
                .joinToString("\n")
                .trim()

            return if (resolved.isNotEmpty()) {
                Result.success(resolved)
            } else {
                Result.failure(IllegalStateException("Gemini API returned an empty text response."))
            }
        }

        internal fun redactApiKey(message: String, apiKey: String): String {
            var sanitized = message
            val trimmed = apiKey.trim()
            if (trimmed.isNotEmpty()) {
                sanitized = sanitized.replace(trimmed, "[REDACTED]")
            }
            if (apiKey.isNotEmpty() && apiKey != trimmed) {
                sanitized = sanitized.replace(apiKey, "[REDACTED]")
            }
            return QUERY_KEY_REGEX.replace(sanitized, "$1[REDACTED]")
        }

        internal suspend fun executeHttpsPost(
            dispatchers: DispatcherProvider,
            url: String,
            apiKey: String,
            requestBodyJson: String,
            timeoutMs: Long
        ): Result<String> = withContext(dispatchers.io) {
            if (!url.startsWith("https://", ignoreCase = true)) {
                return@withContext Result.failure(
                    IllegalArgumentException("Direct Gemini API endpoint must use HTTPS.")
                )
            }

            var connection: HttpURLConnection? = null
            try {
                val conn = (URL(url).openConnection() as? HttpURLConnection)
                    ?: return@withContext Result.failure(
                        IOException("Unable to open HTTPS connection to Gemini API.")
                    )
                connection = conn

                val boundedTimeout = timeoutMs.coerceIn(1_000L, 60_000L).toInt()
                conn.requestMethod = "POST"
                conn.doOutput = true
                conn.doInput = true
                conn.useCaches = false
                conn.connectTimeout = boundedTimeout
                conn.readTimeout = boundedTimeout
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                conn.setRequestProperty("Accept", "application/json")
                conn.setRequestProperty(API_KEY_HEADER, apiKey.trim())

                val payloadBytes = requestBodyJson.toByteArray(Charsets.UTF_8)
                conn.outputStream.use { out ->
                    out.write(payloadBytes)
                    out.flush()
                }

                val statusCode = conn.responseCode
                if (statusCode in 200..299) {
                    val body = readStreamBounded(conn.inputStream)
                    Result.success(body)
                } else {
                    val errBody = runCatching { readStreamBounded(conn.errorStream) }.getOrDefault("")
                    val cleanError = formatHttpError(statusCode, errBody, apiKey)
                    Result.failure(GeminiApiHttpException(statusCode, cleanError))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                val safeMsg = redactApiKey(
                    e.message ?: "Network error contacting Gemini API.",
                    apiKey
                )
                Result.failure(IOException(safeMsg))
            } finally {
                connection?.disconnect()
            }
        }

        internal fun formatHttpError(statusCode: Int, errorBody: String, apiKey: String): String {
            val apiMsg = runCatching {
                JSONObject(errorBody).optJSONObject("error")?.optString("message", "")?.trim()
            }.getOrNull().orEmpty()

            val baseMessage = when {
                apiMsg.isNotEmpty() -> "Gemini API error ($statusCode): $apiMsg"
                statusCode == 400 -> "Gemini API rejected the request (HTTP 400). Verify your API key and request."
                statusCode == 401 || statusCode == 403 -> "Gemini API key was rejected or lacks permission (HTTP $statusCode)."
                statusCode == 404 -> "Requested Gemini model was not found (HTTP 404)."
                statusCode == 429 -> "Gemini API rate limit or quota exceeded (HTTP 429). Try again shortly."
                statusCode in 500..599 -> "Gemini API service is temporarily unavailable (HTTP $statusCode)."
                else -> "Gemini API request failed with HTTP $statusCode."
            }
            return redactApiKey(baseMessage, apiKey)
        }

        private fun readStreamBounded(stream: InputStream?): String {
            if (stream == null) return ""
            stream.use { input ->
                val out = ByteArrayOutputStream()
                val buffer = ByteArray(8192)
                var totalRead = 0
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    val remaining = MAX_RESPONSE_BYTES - totalRead
                    if (remaining <= 0) break
                    val toWrite = minOf(read, remaining)
                    out.write(buffer, 0, toWrite)
                    totalRead += toWrite
                }
                return out.toString(Charsets.UTF_8.name())
            }
        }
    }
}
