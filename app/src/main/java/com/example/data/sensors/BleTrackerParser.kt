package com.example.data.sensors

import android.bluetooth.le.ScanRecord
import android.os.ParcelUuid
import com.example.data.model.ThreatLevel
import com.example.util.uppercaseUs

/**
 * Structured classification result for known BLE covert trackers and beacon frames.
 */
data class BleTrackerMatch(
    val trackerKind: BleTrackerKind,
    val displayName: String,
    val vendorHint: String,
    val threatLevel: ThreatLevel,
    val riskReason: String
)

enum class BleTrackerKind {
    APPLE_AIRTAG_FINDMY,
    TILE_TRACKER,
    SAMSUNG_SMARTTAG,
    GOOGLE_FMDN_TRACKER
}

/**
 * Pure-Kotlin BLE Advertisement Data (AD) parser recognizing covert location trackers without
 * throwing on malformed, truncated, or zero-length manufacturer/service payloads.
 *
 * Recognized protocols:
 * - Apple Find My / AirTag: Company ID `0x004C` (`[0x4C, 0x00]`) with Find My / Offline Finding
 *   type `0x12` or AirTag/FindMy proximity pairing payload `0x07`.
 * - Tile Tracker: 16-bit Service UUID `0xFEED`.
 * - Samsung Galaxy SmartTag: 16-bit Service UUID `0xFD5A`.
 * - Google Find My Device Network (FMDN) / Eddystone: 16-bit Service UUID `0xFEAA`.
 */
object BleTrackerParser {

    const val APPLE_COMPANY_ID: Int = 0x004C
    const val TILE_SERVICE_UUID_16: Int = 0xFEED
    const val SMARTTAG_SERVICE_UUID_16: Int = 0xFD5A
    const val GOOGLE_FMDN_SERVICE_UUID_16: Int = 0xFEAA

    private const val AD_TYPE_INCOMPLETE_UUID16 = 0x02
    private const val AD_TYPE_COMPLETE_UUID16 = 0x03
    private const val AD_TYPE_SERVICE_DATA_UUID16 = 0x16
    private const val AD_TYPE_MANUFACTURER_SPECIFIC = 0xFF

    private val TILE_PARCEL_UUID = ParcelUuid.fromString("0000feed-0000-1000-8000-00805f9b34fb")
    private val SMARTTAG_PARCEL_UUID = ParcelUuid.fromString("0000fd5a-0000-1000-8000-00805f9b34fb")
    private val GOOGLE_FMDN_PARCEL_UUID = ParcelUuid.fromString("0000feaa-0000-1000-8000-00805f9b34fb")

    /**
     * Parses raw BLE advertisement bytes (up to 31 or 255 bytes) safely using length-prefixed
     * Bluetooth Core Specification AD structures. Never throws on malformed input.
     */
    fun parseAdvertisementBytes(
        rawBytes: ByteArray?,
        rssiDbm: Int = -65,
        deviceName: String? = null
    ): BleTrackerMatch? {
        if (rawBytes == null || rawBytes.isEmpty()) {
            return classifyByNameFallback(deviceName, rssiDbm)
        }

        var index = 0
        val totalLen = rawBytes.size
        while (index < totalLen) {
            val fieldLength = rawBytes[index].toInt() and 0xFF
            if (fieldLength == 0) {
                // Zero-length terminator ends standard BLE advertisement padding
                break
            }
            val dataStart = index + 1
            val fieldEnd = dataStart + fieldLength
            if (fieldEnd > totalLen) {
                // Truncated/malformed AD record — stop safely without throwing
                break
            }
            val adType = rawBytes[dataStart].toInt() and 0xFF
            val payloadStart = dataStart + 1
            val payloadLen = fieldLength - 1

            when (adType) {
                AD_TYPE_MANUFACTURER_SPECIFIC -> {
                    if (payloadLen >= 2) {
                        val companyId = (rawBytes[payloadStart].toInt() and 0xFF) or
                            ((rawBytes[payloadStart + 1].toInt() and 0xFF) shl 8)
                        if (companyId == APPLE_COMPANY_ID) {
                            val subType = if (payloadLen >= 3) rawBytes[payloadStart + 2].toInt() and 0xFF else -1
                            if (subType == 0x12 || subType == 0x07) {
                                return buildAirTagMatch(rssiDbm, subType)
                            }
                        }
                    }
                }
                AD_TYPE_INCOMPLETE_UUID16, AD_TYPE_COMPLETE_UUID16 -> {
                    var offset = payloadStart
                    while (offset + 1 < fieldEnd) {
                        val uuid16 = (rawBytes[offset].toInt() and 0xFF) or
                            ((rawBytes[offset + 1].toInt() and 0xFF) shl 8)
                        matchServiceUuid16(uuid16, rssiDbm)?.let { return it }
                        offset += 2
                    }
                }
                AD_TYPE_SERVICE_DATA_UUID16 -> {
                    if (payloadLen >= 2) {
                        val uuid16 = (rawBytes[payloadStart].toInt() and 0xFF) or
                            ((rawBytes[payloadStart + 1].toInt() and 0xFF) shl 8)
                        matchServiceUuid16(uuid16, rssiDbm)?.let { return it }
                    }
                }
            }

            index = fieldEnd
        }

        return classifyByNameFallback(deviceName, rssiDbm)
    }

    /**
     * Parses an Android [ScanRecord] safely, inspecting both its parsed manufacturer/service
     * fields and raw advertisement bytes (handles Robolectric shadows where only one is populated).
     */
    fun parseScanRecord(
        scanRecord: ScanRecord?,
        rssiDbm: Int = -65,
        fallbackDeviceName: String? = null
    ): BleTrackerMatch? {
        if (scanRecord == null) {
            return classifyByNameFallback(fallbackDeviceName, rssiDbm)
        }

        // 1. Check parsed Apple manufacturer-specific data (Company ID 0x004C)
        val appleData = runCatching { scanRecord.getManufacturerSpecificData(APPLE_COMPANY_ID) }.getOrNull()
        if (appleData != null && appleData.isNotEmpty()) {
            val subType = appleData[0].toInt() and 0xFF
            if (subType == 0x12 || subType == 0x07) {
                return buildAirTagMatch(rssiDbm, subType)
            }
        }

        // 2. Check parsed 16-bit service UUIDs and service data
        val serviceUuids = runCatching { scanRecord.serviceUuids }.getOrNull().orEmpty()
        for (uuid in serviceUuids) {
            when (uuid) {
                TILE_PARCEL_UUID -> return buildTileMatch(rssiDbm)
                SMARTTAG_PARCEL_UUID -> return buildSmartTagMatch(rssiDbm)
                GOOGLE_FMDN_PARCEL_UUID -> return buildGoogleFmdnMatch(rssiDbm)
            }
        }
        val serviceData = runCatching { scanRecord.serviceData }.getOrNull().orEmpty()
        for (uuid in serviceData.keys) {
            when (uuid) {
                TILE_PARCEL_UUID -> return buildTileMatch(rssiDbm)
                SMARTTAG_PARCEL_UUID -> return buildSmartTagMatch(rssiDbm)
                GOOGLE_FMDN_PARCEL_UUID -> return buildGoogleFmdnMatch(rssiDbm)
            }
        }

        // 3. Fall back to raw AD byte parsing
        val rawBytes = runCatching { scanRecord.bytes }.getOrNull()
        val effectiveName = runCatching { scanRecord.deviceName }.getOrNull() ?: fallbackDeviceName
        return parseAdvertisementBytes(rawBytes, rssiDbm, effectiveName)
    }

    private fun matchServiceUuid16(uuid16: Int, rssiDbm: Int): BleTrackerMatch? = when (uuid16) {
        TILE_SERVICE_UUID_16 -> buildTileMatch(rssiDbm)
        SMARTTAG_SERVICE_UUID_16 -> buildSmartTagMatch(rssiDbm)
        GOOGLE_FMDN_SERVICE_UUID_16 -> buildGoogleFmdnMatch(rssiDbm)
        else -> null
    }

    private fun buildAirTagMatch(rssiDbm: Int, subType: Int): BleTrackerMatch {
        val threat = if (rssiDbm >= -55) ThreatLevel.CRITICAL else ThreatLevel.HIGH
        val modeLabel = if (subType == 0x12) "Offline Finding (0x12)" else "Proximity Pairing (0x07)"
        return BleTrackerMatch(
            trackerKind = BleTrackerKind.APPLE_AIRTAG_FINDMY,
            displayName = "Apple AirTag / Find My Tracker",
            vendorHint = "Apple Inc. (0x004C Find My)",
            threatLevel = threat,
            riskReason = "Apple Find My / AirTag BLE tracker beacon ($modeLabel, $rssiDbm dBm)"
        )
    }

    private fun buildTileMatch(rssiDbm: Int): BleTrackerMatch {
        val threat = if (rssiDbm >= -55) ThreatLevel.CRITICAL else ThreatLevel.HIGH
        return BleTrackerMatch(
            trackerKind = BleTrackerKind.TILE_TRACKER,
            displayName = "Tile BLE Tracker",
            vendorHint = "Tile Inc. (UUID 0xFEED)",
            threatLevel = threat,
            riskReason = "Tile location tracker BLE advertisement (0xFEED, $rssiDbm dBm)"
        )
    }

    private fun buildSmartTagMatch(rssiDbm: Int): BleTrackerMatch {
        val threat = if (rssiDbm >= -55) ThreatLevel.CRITICAL else ThreatLevel.HIGH
        return BleTrackerMatch(
            trackerKind = BleTrackerKind.SAMSUNG_SMARTTAG,
            displayName = "Samsung Galaxy SmartTag",
            vendorHint = "Samsung SmartThings Find (UUID 0xFD5A)",
            threatLevel = threat,
            riskReason = "Samsung SmartTag location tracker advertisement (0xFD5A, $rssiDbm dBm)"
        )
    }

    private fun buildGoogleFmdnMatch(rssiDbm: Int): BleTrackerMatch {
        val threat = if (rssiDbm >= -55) ThreatLevel.CRITICAL else ThreatLevel.HIGH
        return BleTrackerMatch(
            trackerKind = BleTrackerKind.GOOGLE_FMDN_TRACKER,
            displayName = "Google Find My Device Tracker (FMDN)",
            vendorHint = "Google FMDN / Eddystone (UUID 0xFEAA)",
            threatLevel = threat,
            riskReason = "Google Find My Device Network BLE tracker frame (0xFEAA, $rssiDbm dBm)"
        )
    }

    private fun classifyByNameFallback(deviceName: String?, rssiDbm: Int): BleTrackerMatch? {
        val upper = deviceName?.trim()?.uppercaseUs().orEmpty()
        if (upper.isEmpty()) return null
        return when {
            upper.contains("AIRTAG") -> buildAirTagMatch(rssiDbm, 0x12)
            upper == "TILE" || upper.startsWith("TILE ") || upper.contains("TILE MATE") || upper.contains("TILE PRO") ->
                buildTileMatch(rssiDbm)
            upper.contains("SMARTTAG") || upper.contains("SMART TAG") -> buildSmartTagMatch(rssiDbm)
            else -> null
        }
    }
}
