package com.example.data.sensors

import com.example.util.uppercaseUs

/**
 * Curated IEEE OUI (first 3 MAC octets) vendor database focused on IP security cameras,
 * embedded Wi-Fi camera SoCs, smart-home cameras, and DIY covert camera boards.
 */
data class OuiVendorInfo(
    val ouiPrefix: String,
    val vendorName: String,
    val isCameraOrSurveillanceVendor: Boolean
)

object OuiVendorDatabase {

    private val entries: Map<String, OuiVendorInfo> = listOf(
        // Hikvision Digital Technology (IP CCTV / NVR / PoE cameras)
        OuiVendorInfo("C0:56:E3", "Hikvision IP Camera", true),
        OuiVendorInfo("44:19:B6", "Hikvision IP Camera", true),
        OuiVendorInfo("28:57:BE", "Hikvision IP Camera", true),
        OuiVendorInfo("54:C4:15", "Hikvision IP Camera", true),
        OuiVendorInfo("BC:AD:28", "Hikvision IP Camera", true),
        OuiVendorInfo("C4:2F:90", "Hikvision IP Camera", true),
        OuiVendorInfo("4C:BD:8F", "Hikvision IP Camera", true),
        OuiVendorInfo("80:7C:62", "Hikvision IP Camera", true),
        OuiVendorInfo("A4:14:37", "Hikvision IP Camera", true),
        OuiVendorInfo("18:68:CB", "Hikvision IP Camera", true),

        // Dahua Technology (IP CCTV / covert pinhole modules)
        OuiVendorInfo("3C:EF:8C", "Dahua IP Camera", true),
        OuiVendorInfo("A0:BD:1D", "Dahua IP Camera", true),
        OuiVendorInfo("E0:50:8B", "Dahua IP Camera", true),
        OuiVendorInfo("4C:11:BF", "Dahua IP Camera", true),
        OuiVendorInfo("90:02:A9", "Dahua IP Camera", true),
        OuiVendorInfo("B4:A3:82", "Dahua IP Camera", true),

        // Espressif Systems (ESP32-CAM / ESP8266 DIY covert Wi-Fi cameras)
        OuiVendorInfo("24:0A:C4", "Espressif IoT / ESP32-CAM", true),
        OuiVendorInfo("30:AE:A4", "Espressif IoT / ESP32-CAM", true),
        OuiVendorInfo("A4:CF:12", "Espressif IoT / ESP32-CAM", true),
        OuiVendorInfo("EC:FA:BC", "Espressif IoT / ESP32-CAM", true),
        OuiVendorInfo("7C:9E:BD", "Espressif IoT / ESP32-CAM", true),
        OuiVendorInfo("C8:2B:96", "Espressif IoT / ESP32-CAM", true),
        OuiVendorInfo("40:F5:20", "Espressif IoT / ESP32-CAM", true),
        OuiVendorInfo("AC:67:B2", "Espressif IoT / ESP32-CAM", true),

        // Wyze Labs
        OuiVendorInfo("2C:AA:8E", "Wyze Wi-Fi Camera", true),
        OuiVendorInfo("7C:78:B2", "Wyze Wi-Fi Camera", true),
        OuiVendorInfo("D0:3F:27", "Wyze Wi-Fi Camera", true),

        // Reolink
        OuiVendorInfo("EC:71:DB", "Reolink IP Camera", true),

        // Axis Communications
        OuiVendorInfo("00:40:8C", "Axis Network Camera", true),
        OuiVendorInfo("AC:CC:8E", "Axis Network Camera", true),
        OuiVendorInfo("B8:A4:4F", "Axis Network Camera", true),

        // Foscam / Amcrest / Shenzhen RTSP Camera SoCs
        OuiVendorInfo("00:62:6E", "Foscam / Shenzhen IP Camera", true),
        OuiVendorInfo("C4:D6:55", "Amcrest / Shenzhen IP Camera", true),
        OuiVendorInfo("9C:8E:CD", "Amcrest IP Camera", true),
        OuiVendorInfo("B0:C5:54", "Shenzhen IP Camera SoC", true),
        OuiVendorInfo("C8:3A:35", "Shenzhen IP Camera SoC", true),
        OuiVendorInfo("00:12:17", "Embedded RTSP Video Module", true),

        // Ring / Arlo / Blink
        OuiVendorInfo("34:3E:A4", "Ring Camera / Doorbell", true),
        OuiVendorInfo("54:E0:19", "Ring Camera / Doorbell", true),
        OuiVendorInfo("B0:09:DA", "Ring Camera / Doorbell", true),
        OuiVendorInfo("A4:11:62", "Arlo Wireless Camera", true),
        OuiVendorInfo("9C:3D:CF", "Arlo Wireless Camera", true),
        OuiVendorInfo("70:AD:43", "Blink Security Camera", true),
        OuiVendorInfo("F4:B8:5E", "Blink Security Camera", true),

        // Tuya / TP-Link Tapo / Xiaomi / Yi
        OuiVendorInfo("D8:F1:5B", "Tuya Smart Camera / IoT", true),
        OuiVendorInfo("10:D5:61", "Tuya Smart Camera / IoT", true),
        OuiVendorInfo("70:89:76", "Tuya Smart Camera / IoT", true),
        OuiVendorInfo("50:C7:BF", "TP-Link Tapo / Smart IoT", true),
        OuiVendorInfo("B0:BE:76", "TP-Link Tapo / Smart IoT", true),
        OuiVendorInfo("98:DA:C4", "TP-Link Tapo / Smart IoT", true),
        OuiVendorInfo("3C:84:6A", "TP-Link Tapo / Smart IoT", true),
        OuiVendorInfo("78:11:DC", "Xiaomi / Yi Smart Camera", true),
        OuiVendorInfo("64:90:C1", "Xiaomi / Yi Smart Camera", true),
        OuiVendorInfo("50:EC:50", "Xiaomi / Yi Smart Camera", true),

        // Raspberry Pi (DIY hidden camera / network tap boards)
        OuiVendorInfo("B8:27:EB", "Raspberry Pi Board (DIY IoT/Cam)", true),
        OuiVendorInfo("DC:A6:32", "Raspberry Pi Board (DIY IoT/Cam)", true),
        OuiVendorInfo("E4:5F:01", "Raspberry Pi Board (DIY IoT/Cam)", true),
        OuiVendorInfo("28:CD:C1", "Raspberry Pi Board (DIY IoT/Cam)", true)
    ).associateBy { it.ouiPrefix }

    /**
     * Normalizes a MAC/BSSID string (colon, hyphen, or raw hex) into canonical `"AA:BB:CC"` OUI prefix.
     */
    fun normalizeOui(macOrBssid: String?): String? {
        if (macOrBssid.isNullOrBlank()) return null
        val hexOnly = macOrBssid.trim()
            .uppercaseUs()
            .filter { it in '0'..'9' || it in 'A'..'F' }
        if (hexOnly.length < 6) return null
        return "${hexOnly.substring(0, 2)}:${hexOnly.substring(2, 4)}:${hexOnly.substring(4, 6)}"
    }

    fun lookup(macOrBssid: String?): OuiVendorInfo? {
        val prefix = normalizeOui(macOrBssid) ?: return null
        return entries[prefix]
    }
}
