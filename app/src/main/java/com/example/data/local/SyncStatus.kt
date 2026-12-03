package com.example.data.local

import java.security.MessageDigest
import java.util.Locale
import java.util.UUID

/**
 * Durable Room outbox & tombstone sync status values persisted across process restarts.
 */
object SyncStatus {
    const val SYNCED: String = "SYNCED"
    const val PENDING_UPSERT: String = "PENDING_UPSERT"
    const val PENDING_DELETE: String = "PENDING_DELETE"
}

/**
 * Normalizes document IDs for both Room primary keys and Firestore `isValidId` compliance
 * (`^[a-zA-Z0-9_-]{1,128}$`) without colliding distinct illegal inputs onto a single constant.
 */
object SignatureIdNormalizer {
    private val validIdRegex = Regex("^[a-zA-Z0-9_\\-]{1,128}$")
    private val illegalCharsRegex = Regex("[^a-zA-Z0-9_\\-]")

    fun canonicalId(rawId: String?, prefix: String = "custom"): String {
        val trimmed = rawId?.trim().orEmpty()
        if (trimmed.isEmpty()) {
            return "${prefix}_${UUID.randomUUID().toString().replace("-", "").take(16)}"
        }
        if (validIdRegex.matches(trimmed)) {
            return trimmed
        }
        val cleaned = trimmed.replace(illegalCharsRegex, "_").trim('_').take(96)
        val hashSuffix = sha256ShortHex(trimmed)
        return if (cleaned.isNotEmpty()) {
            "${cleaned}_$hashSuffix".take(128)
        } else {
            "${prefix}_$hashSuffix".take(128)
        }
    }

    private fun sha256ShortHex(input: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(input.toByteArray(Charsets.UTF_8))
        return digest.take(6).joinToString("") { String.format(Locale.US, "%02x", it) }
    }
}
