package com.example.data.preferences

import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Hardware-backed encrypted vault for an optional user-supplied BYOK Gemini API key.
 *
 * Security invariants:
 * - On Android devices, encrypts/decrypts the key with an Android Keystore AES-256-GCM key
 *   ([KEY_ALIAS], `AES/GCM/NoPadding`, randomized 96-bit IV) and stores only Base64(IV || ciphertext)
 *   in private [SharedPreferences] ([PREFS_NAME], `MODE_PRIVATE`).
 * - When `AndroidKeyStore` is unavailable (e.g., Robolectric JVM unit tests or broken OEM keystore),
 *   gracefully falls back to deterministic local AES-256-GCM obfuscation so it never crashes.
 * - NEVER modifies JVM/Android JCA provider ordering (`Security.insertProviderAt` is never called).
 * - NEVER logs plaintext API keys or exposes full keys in [maskedPreview].
 */
class ApiKeyVault(context: Context) {

    private val appContext: Context = context.applicationContext ?: context
    private val prefs: SharedPreferences =
        appContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    private val lock = Any()
    private val secureRandom = SecureRandom()

    private val _apiKeyFlow = MutableStateFlow(loadDecryptedUserApiKey())
    val apiKeyFlow: StateFlow<String> = _apiKeyFlow.asStateFlow()

    /**
     * Returns the user-saved BYOK Gemini API key if present and non-blank; otherwise falls back
     * to the trimmed [buildConfigFallback] (for example, `BuildConfig.GEMINI_API_KEY`).
     */
    fun getEffectiveApiKey(buildConfigFallback: String = ""): String {
        val userKey = _apiKeyFlow.value
        if (userKey.isNotBlank()) return userKey
        return buildConfigFallback.trim()
    }

    /**
     * Trims and validates [rawKey] (non-blank, length in `16..256`, no whitespace or ISO control
     * characters), encrypts it with AES-256-GCM, persists it to private SharedPreferences, and
     * updates [apiKeyFlow]. Returns `true` on success or `false` if validation or encryption fails.
     */
    fun saveUserApiKey(rawKey: String): Boolean {
        val trimmed = rawKey.trim()
        if (!isValidApiKeyFormat(trimmed)) return false

        synchronized(lock) {
            val encrypted = encryptPlaintext(trimmed) ?: return false
            prefs.edit()
                .putString(KEY_ENCRYPTED_API_KEY, encrypted.first)
                .putString(KEY_STORAGE_MODE, encrypted.second)
                .apply()
            _apiKeyFlow.value = trimmed
            return true
        }
    }

    /**
     * Securely clears any saved user BYOK Gemini API key from local storage and resets [apiKeyFlow].
     */
    fun clearUserApiKey() {
        synchronized(lock) {
            prefs.edit()
                .remove(KEY_ENCRYPTED_API_KEY)
                .remove(KEY_STORAGE_MODE)
                .apply()
            _apiKeyFlow.value = ""
        }
    }

    /**
     * Returns `true` iff a user-supplied BYOK Gemini API key is currently saved in the vault.
     */
    fun hasUserApiKey(): Boolean = _apiKeyFlow.value.isNotBlank()

    /**
     * Returns a redacted display preview of the active API key (e.g. `"AIza••••9xQ2"`) or
     * `"Not configured"` when neither a BYOK key nor [buildConfigFallback] is present.
     * Never returns the full unmasked key.
     */
    fun maskedPreview(buildConfigFallback: String = ""): String {
        val effective = getEffectiveApiKey(buildConfigFallback)
        if (effective.isBlank()) return NOT_CONFIGURED_LABEL
        return when {
            effective.length >= 10 -> "${effective.take(4)}••••${effective.takeLast(4)}"
            effective.length >= 5 -> "${effective.take(2)}••••${effective.takeLast(2)}"
            else -> "••••"
        }
    }

    private fun loadDecryptedUserApiKey(): String = synchronized(lock) {
        val encoded = prefs.getString(KEY_ENCRYPTED_API_KEY, null)?.trim()
        if (encoded.isNullOrEmpty()) return@synchronized ""
        val mode = prefs.getString(KEY_STORAGE_MODE, null)
        val combined = decodeBase64(encoded) ?: return@synchronized ""
        if (combined.size <= GCM_IV_LENGTH_BYTES + GCM_TAG_LENGTH_BYTES) return@synchronized ""

        val iv = combined.copyOfRange(0, GCM_IV_LENGTH_BYTES)
        val ciphertext = combined.copyOfRange(GCM_IV_LENGTH_BYTES, combined.size)

        val decrypted = when (mode) {
            MODE_KEYSTORE -> decryptWithKeystore(iv, ciphertext)
            MODE_LOCAL_FALLBACK -> decryptWithLocalFallback(iv, ciphertext)
            else -> decryptWithKeystore(iv, ciphertext) ?: decryptWithLocalFallback(iv, ciphertext)
        } ?: return@synchronized ""

        val trimmed = decrypted.trim()
        if (isValidApiKeyFormat(trimmed)) trimmed else ""
    }

    private fun encryptPlaintext(plaintext: String): Pair<String, String>? {
        val plainBytes = plaintext.toByteArray(Charsets.UTF_8)
        encryptWithKeystore(plainBytes)?.let { return it to MODE_KEYSTORE }
        encryptWithLocalFallback(plainBytes)?.let { return it to MODE_LOCAL_FALLBACK }
        return null
    }

    private fun encryptWithKeystore(plainBytes: ByteArray): String? {
        return try {
            val key = getOrCreateKeystoreSecretKey() ?: return null
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            // Android Keystore requires randomized encryption without a caller-supplied IV.
            cipher.init(Cipher.ENCRYPT_MODE, key)
            val iv = cipher.iv
            if (iv == null || iv.size != GCM_IV_LENGTH_BYTES) return null
            val ciphertext = cipher.doFinal(plainBytes)
            encodeBase64(iv + ciphertext)
        } catch (_: Exception) {
            null
        }
    }

    private fun decryptWithKeystore(iv: ByteArray, ciphertext: ByteArray): String? {
        return try {
            val key = getExistingKeystoreSecretKey() ?: return null
            val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
            String(cipher.doFinal(ciphertext), Charsets.UTF_8)
        } catch (_: Exception) {
            null
        }
    }

    private fun encryptWithLocalFallback(plainBytes: ByteArray): String? = try {
        val key = deriveLocalFallbackKey()
        val iv = ByteArray(GCM_IV_LENGTH_BYTES)
        secureRandom.nextBytes(iv)
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        val ciphertext = cipher.doFinal(plainBytes)
        encodeBase64(iv + ciphertext)
    } catch (_: Exception) {
        null
    }

    private fun decryptWithLocalFallback(iv: ByteArray, ciphertext: ByteArray): String? = try {
        val key = deriveLocalFallbackKey()
        val cipher = Cipher.getInstance(CIPHER_TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
        String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    private fun getExistingKeystoreSecretKey(): SecretKey? = try {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
        keyStore.load(null)
        if (!keyStore.containsAlias(KEY_ALIAS)) {
            null
        } else {
            keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        }
    } catch (_: Exception) {
        null
    }

    private fun getOrCreateKeystoreSecretKey(): SecretKey? {
        return try {
            val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE_PROVIDER)
            keyStore.load(null)
            if (keyStore.containsAlias(KEY_ALIAS)) {
                (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }
            }
            val keyGenerator = KeyGenerator.getInstance(
                KeyProperties.KEY_ALGORITHM_AES,
                ANDROID_KEYSTORE_PROVIDER
            )
            val spec = KeyGenParameterSpec.Builder(
                KEY_ALIAS,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(AES_KEY_BITS)
                .setRandomizedEncryptionRequired(true)
                .build()
            keyGenerator.init(spec)
            keyGenerator.generateKey()
        } catch (_: Exception) {
            null
        }
    }

    private fun deriveLocalFallbackKey(): SecretKey {
        val pkg = runCatching { appContext.packageName }.getOrDefault("com.example")
        val seed = "$pkg:$KEY_ALIAS:local_aes_gcm_fallback_v1".toByteArray(Charsets.UTF_8)
        val digest = MessageDigest.getInstance("SHA-256").digest(seed)
        return SecretKeySpec(digest, "AES")
    }

    companion object {
        const val KEY_ALIAS = "camerascout_byok_gemini_key_v1"
        const val PREFS_NAME = "camerascout_secure_vault"
        const val NOT_CONFIGURED_LABEL = "Not configured"
        const val MIN_KEY_LENGTH = 16
        const val MAX_KEY_LENGTH = 256

        private const val ANDROID_KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val CIPHER_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val AES_KEY_BITS = 256
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
        private const val GCM_TAG_LENGTH_BYTES = GCM_TAG_LENGTH_BITS / 8

        private const val KEY_ENCRYPTED_API_KEY = "byok_gemini_api_key_enc"
        private const val KEY_STORAGE_MODE = "byok_gemini_api_key_mode"
        private const val MODE_KEYSTORE = "android_keystore_aes_gcm"
        private const val MODE_LOCAL_FALLBACK = "local_aes_gcm"

        private const val BASE64_ALPHABET =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"

        private val BASE64_DECODE_TABLE = IntArray(128) { -1 }.apply {
            for (i in BASE64_ALPHABET.indices) {
                this[BASE64_ALPHABET[i].code] = i
            }
        }

        fun isValidApiKeyFormat(rawKey: String): Boolean {
            val trimmed = rawKey.trim()
            if (trimmed.isBlank()) return false
            if (trimmed.length !in MIN_KEY_LENGTH..MAX_KEY_LENGTH) return false
            return trimmed.none { ch -> ch.isWhitespace() || ch.isISOControl() }
        }

        internal fun encodeBase64(bytes: ByteArray): String {
            if (bytes.isEmpty()) return ""
            val out = StringBuilder(((bytes.size + 2) / 3) * 4)
            var i = 0
            while (i < bytes.size) {
                val b0 = bytes[i].toInt() and 0xFF
                val has1 = i + 1 < bytes.size
                val has2 = i + 2 < bytes.size
                val b1 = if (has1) bytes[i + 1].toInt() and 0xFF else 0
                val b2 = if (has2) bytes[i + 2].toInt() and 0xFF else 0

                out.append(BASE64_ALPHABET[(b0 ushr 2) and 0x3F])
                out.append(BASE64_ALPHABET[((b0 shl 4) or (b1 ushr 4)) and 0x3F])
                out.append(if (has1) BASE64_ALPHABET[((b1 shl 2) or (b2 ushr 6)) and 0x3F] else '=')
                out.append(if (has2) BASE64_ALPHABET[b2 and 0x3F] else '=')
                i += 3
            }
            return out.toString()
        }

        internal fun decodeBase64(encoded: String): ByteArray? {
            val clean = buildString(encoded.length) {
                for (ch in encoded) {
                    if (!ch.isWhitespace()) append(ch)
                }
            }
            if (clean.isEmpty()) return ByteArray(0)
            if (clean.length % 4 != 0) return null

            var padding = 0
            if (clean.endsWith("==")) {
                padding = 2
            } else if (clean.endsWith("=")) {
                padding = 1
            }

            val outputLength = (clean.length / 4) * 3 - padding
            if (outputLength < 0) return null
            val out = ByteArray(outputLength)

            var inPos = 0
            var outPos = 0
            while (inPos < clean.length) {
                val c0 = clean[inPos]
                val c1 = clean[inPos + 1]
                val c2 = clean[inPos + 2]
                val c3 = clean[inPos + 3]

                val v0 = decodeChar(c0)
                val v1 = decodeChar(c1)
                if (v0 < 0 || v1 < 0) return null

                out[outPos++] = ((v0 shl 2) or (v1 ushr 4)).toByte()

                if (c2 != '=') {
                    val v2 = decodeChar(c2)
                    if (v2 < 0) return null
                    if (outPos < outputLength) {
                        out[outPos++] = (((v1 and 0x0F) shl 4) or (v2 ushr 2)).toByte()
                    }
                    if (c3 != '=') {
                        val v3 = decodeChar(c3)
                        if (v3 < 0) return null
                        if (outPos < outputLength) {
                            out[outPos++] = (((v2 and 0x03) shl 6) or v3).toByte()
                        }
                    }
                } else if (c3 != '=') {
                    return null
                }

                inPos += 4
            }
            return out
        }

        private fun decodeChar(ch: Char): Int {
            val code = ch.code
            return if (code in BASE64_DECODE_TABLE.indices) BASE64_DECODE_TABLE[code] else -1
        }
    }
}
