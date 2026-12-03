package com.example.data.sensors

import com.example.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class BleTrackerParserTest {

    @Test
    fun parsesAppleAirTagFindMyOfflineFindingAndProximityPairing() {
        // Apple Find My (0x004C little-endian = 0x4C, 0x00) type 0x12
        val airTagAd = byteArrayOf(
            0x02, 0x01, 0x1A, // Flags
            0x1E, 0xFF.toByte(), 0x4C, 0x00, 0x12, 0x19, 0x10,
            0x01, 0x02, 0x03, 0x04, 0x05, 0x06, 0x07, 0x08,
            0x09, 0x0A, 0x0B, 0x0C, 0x0D, 0x0E, 0x0F, 0x10,
            0x11, 0x12, 0x13, 0x14, 0x15, 0x16, 0x17, 0x18
        )
        val match = BleTrackerParser.parseAdvertisementBytes(airTagAd, rssiDbm = -48)
        assertNotNull(match)
        assertEquals(BleTrackerKind.APPLE_AIRTAG_FINDMY, match!!.trackerKind)
        assertEquals(ThreatLevel.CRITICAL, match.threatLevel)
        assertTrue(match.vendorHint.contains("0x004C"))

        // Distant AirTag (-72 dBm) -> HIGH threat
        val distant = BleTrackerParser.parseAdvertisementBytes(airTagAd, rssiDbm = -72)
        assertNotNull(distant)
        assertEquals(ThreatLevel.HIGH, distant!!.threatLevel)
    }

    @Test
    fun parsesTileSmartTagAndGoogleFmdnServiceUuids() {
        // Tile 0xFEED (little-endian: 0xED, 0xFE)
        val tileAd = byteArrayOf(0x03, 0x03, 0xED.toByte(), 0xFE.toByte())
        val tile = BleTrackerParser.parseAdvertisementBytes(tileAd, rssiDbm = -52)
        assertEquals(BleTrackerKind.TILE_TRACKER, tile?.trackerKind)
        assertEquals(ThreatLevel.CRITICAL, tile?.threatLevel)

        // Samsung SmartTag 0xFD5A (little-endian: 0x5A, 0xFD)
        val smartTagAd = byteArrayOf(0x05, 0x16, 0x5A, 0xFD.toByte(), 0x10, 0x01)
        val smartTag = BleTrackerParser.parseAdvertisementBytes(smartTagAd, rssiDbm = -60)
        assertEquals(BleTrackerKind.SAMSUNG_SMARTTAG, smartTag?.trackerKind)
        assertEquals(ThreatLevel.HIGH, smartTag?.threatLevel)

        // Google FMDN 0xFEAA (little-endian: 0xAA, 0xFE)
        val fmdnAd = byteArrayOf(0x06, 0x16, 0xAA.toByte(), 0xFE.toByte(), 0x40, 0x11, 0x22)
        val fmdn = BleTrackerParser.parseAdvertisementBytes(fmdnAd, rssiDbm = -50)
        assertEquals(BleTrackerKind.GOOGLE_FMDN_TRACKER, fmdn?.trackerKind)
        assertEquals(ThreatLevel.CRITICAL, fmdn?.threatLevel)
    }

    @Test
    fun malformedTruncatedAndZeroLengthAdBytesNeverThrow() {
        val malformedPayloads = listOf(
            null,
            byteArrayOf(),
            byteArrayOf(0x00),
            byteArrayOf(0x00, 0x00, 0x00),
            byteArrayOf(0xFF.toByte(), 0xFF.toByte()), // Oversized length > array length
            byteArrayOf(0x01, 0xFF.toByte()), // Manufacturer AD with 0 payload bytes
            byteArrayOf(0x02, 0xFF.toByte(), 0x4C), // Truncated company ID
            byteArrayOf(0x03, 0xFF.toByte(), 0x4C, 0x00), // Missing Apple sub-type
            byteArrayOf(0x02, 0x16, 0xED.toByte()), // Truncated 16-bit UUID
            ByteArray(255) { 0x7F }
        )

        for (payload in malformedPayloads) {
            val result = BleTrackerParser.parseAdvertisementBytes(payload, rssiDbm = -65)
            assertNull("Malformed payload must safely return null", result)
        }
    }

    @Test
    fun ouiVendorDatabaseRecognizesCameraVendorsUnderTurkishLocale() {
        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            val hik = OuiVendorDatabase.lookup("c0:56:e3:11:22:33")
            assertNotNull(hik)
            assertTrue(hik!!.vendorName.contains("Hikvision"))
            assertTrue(hik.isCameraOrSurveillanceVendor)

            assertNotNull(OuiVendorDatabase.lookup("3c-ef-8c-aa-bb-cc")) // Dahua
            assertNotNull(OuiVendorDatabase.lookup("24:0a:c4:01:02:03")) // Espressif
            assertNotNull(OuiVendorDatabase.lookup("2c:aa:8e:10:20:30")) // Wyze
            assertNotNull(OuiVendorDatabase.lookup("ec:71:db:00:11:22")) // Reolink
            assertNotNull(OuiVendorDatabase.lookup("b8:27:eb:aa:bb:cc")) // Raspberry Pi
            assertNull(OuiVendorDatabase.lookup("02:11:22:33:44:55")) // Random local MAC
        } finally {
            Locale.setDefault(original)
        }
    }
}
