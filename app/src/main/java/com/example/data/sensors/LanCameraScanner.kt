package com.example.data.sensors

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import androidx.annotation.RequiresApi
import com.example.core.clock.MonotonicClock
import com.example.core.clock.SystemMonotonicClock
import com.example.data.model.ThreatLevel
import com.example.util.lowercaseUs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import java.io.IOException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.NoRouteToHostException
import java.net.Socket
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * Structured LAN / Wi-Fi subnet finding representing a discovered IP camera, NVR,
 * RTSP stream, ONVIF service, or DIY streaming camera board on the local private network.
 */
data class LanCameraFinding(
    val ipAddress: String,
    val hostName: String,
    val vendorHint: String,
    val openPorts: List<Int>,
    val protocolSummary: String,
    val threatLevel: String, // "CRITICAL", "HIGH", "MEDIUM"
    val confidence: Int,
    val riskReason: String,
    val discoveredAtUptimeMs: Long
)

/**
 * Pure-Kotlin LAN camera fingerprinting engine for RFC-1918 private subnets.
 *
 * Guarantees:
 * - Strictly validates RFC-1918 private IPv4 ranges (`10.0.0.0/8`, `172.16.0.0/12`,
 *   `192.168.0.0/16`) so public internet addresses are never probed.
 * - Classifies confirmed RTSP streams (`RTSP/1.0` banner or open TCP port `554`),
 *   known CCTV/IP-camera vendors and firmware signatures, ONVIF services, and DIY
 *   ESP32-CAM / MJPG-Streamer / GoAhead / IP Webcam endpoints.
 * - Filters out benign local routers, printers, cast receivers, speakers, and media boxes.
 */
object LanCameraFingerprintEngine {

    /** Ordered list of common IP camera RTSP, vendor SDK, ONVIF, and embedded HTTP ports. */
    val CAMERA_PROBE_PORTS: List<Int> = listOf(554, 8000, 37777, 8080, 8899, 80)

    private val STREAM_TOKEN_REGEX = Regex("""\bstream(er|ing)?\b""")
    private val HTML_TITLE_REGEX = Regex(
        """<title[^>]*>(.*?)</title>""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.DOT_MATCHES_ALL)
    )
    private val WHITESPACE_REGEX = Regex("""\s+""")

    private val BENIGN_DEVICE_TOKENS = listOf(
        "router login",
        "router",
        "gateway",
        "modem",
        "openwrt",
        "dd-wrt",
        "asuswrt",
        "fritz!box",
        "netgear",
        "linksys",
        "pfsense",
        "opnsense",
        "mikrotik",
        "chromecast",
        "google cast",
        "nest hub",
        "google home",
        "hp laserjet",
        "laserjet",
        "deskjet",
        "officejet",
        "epson",
        "canon printer",
        "brother printer",
        "printer",
        "cups",
        "sonos",
        "bose",
        "denon",
        "yamaha",
        "appletv",
        "apple tv",
        "airplay",
        "airtunes",
        "homepod",
        "macbook",
        "iphone",
        "ipad",
        "roku",
        "fire tv",
        "shield tv",
        "plex",
        "samsung tv",
        "webos",
        "philips hue",
        "hue bridge",
        "pi-hole"
    )

    private val CAMERA_CONTEXT_TOKENS = listOf(
        "cam",
        "camera",
        "ipc",
        "kasa cam",
        "tapo",
        "vigi",
        "rtsp",
        "onvif",
        "video",
        "stream"
    )

    private data class VendorFingerprint(
        val vendorHint: String,
        val signatureDetail: String,
        val baseConfidence: Int
    )

    /**
     * Returns `true` strictly for valid RFC-1918 private IPv4 addresses:
     * `10.0.0.0/8`, `172.16.0.0/12`, or `192.168.0.0/16`.
     *
     * Rejects public internet IPs, loopback (`127.x.x.x`), link-local (`169.254.x.x`),
     * CGNAT (`100.64.x.x`), IPv6 strings, leading-zero octets, and malformed inputs.
     */
    fun isPrivateIpv4(ip: String): Boolean {
        val octets = parseIpv4Octets(ip) ?: return false
        val first = octets[0]
        val second = octets[1]
        return when {
            first == 10 -> true
            first == 172 && second in 16..31 -> true
            first == 192 && second == 168 -> true
            else -> false
        }
    }

    /**
     * Generates all `/24` host addresses (`.1` through `.254`) in the same subnet as [localIpv4],
     * excluding [localIpv4] itself. Returns an empty list if [localIpv4] is not a valid RFC-1918
     * private IPv4 address.
     */
    fun buildSubnetCandidates(localIpv4: String): List<String> {
        val normalized = localIpv4.trim()
        val octets = parseIpv4Octets(normalized) ?: return emptyList()
        if (!isPrivateIpv4(normalized)) return emptyList()
        val prefix = "${octets[0]}.${octets[1]}.${octets[2]}"
        val selfHost = octets[3]
        return (1..254)
            .filter { it != selfHost }
            .map { host -> "$prefix.$host" }
    }

    /**
     * Classifies a local network endpoint from its open TCP ports, optional RTSP `OPTIONS`
     * banner, HTTP `Server` header / `<title>`, and mDNS service advertisement.
     *
     * Returns `null` for benign consumer infrastructure (routers, gateways, printers, speakers,
     * cast/AirPlay devices, and generic non-camera HTTP servers).
     */
    fun classifyEndpoint(
        ipAddress: String,
        openPorts: List<Int>,
        rtspBanner: String?,
        httpServerHeader: String?,
        httpTitle: String?,
        mdnsServiceName: String?,
        nowUptimeMs: Long = 0L
    ): LanCameraFinding? {
        val cleanIp = ipAddress.trim()
        if (cleanIp.isEmpty()) return null

        val sortedPorts = openPorts.filter { it in 1..65535 }.distinct().sorted()
        val cleanRtsp = rtspBanner?.trim().orEmpty()
        val cleanServer = httpServerHeader?.trim().orEmpty()
        val cleanTitle = httpTitle?.trim().orEmpty()
        val cleanMdns = mdnsServiceName?.trim().orEmpty()

        val rtspLower = cleanRtsp.lowercaseUs()
        val serverLower = cleanServer.lowercaseUs()
        val titleLower = cleanTitle.lowercaseUs()
        val mdnsLower = cleanMdns.lowercaseUs()
        val combinedText = listOf(rtspLower, serverLower, titleLower, mdnsLower)
            .filter { it.isNotEmpty() }
            .joinToString(" ")

        if (sortedPorts.isEmpty() && combinedText.isEmpty()) {
            return null
        }

        val hasRtspBanner = rtspLower.contains("rtsp/1.0") || rtspLower.contains("rtsp/2.0")
        val hasRtspPort = 554 in sortedPorts
        val isConfirmedRtsp = hasRtspBanner || hasRtspPort
        val isBenignDevice = combinedText.isNotEmpty() &&
            BENIGN_DEVICE_TOKENS.any { token -> combinedText.contains(token) }

        val textMatch = matchTextFingerprint(
            combinedText = combinedText,
            isBenignDevice = isBenignDevice
        )
        val portMatch = if (!isBenignDevice) matchPortFingerprint(sortedPorts) else null
        val hasRtspMdns = !isBenignDevice &&
            (mdnsLower.contains("_rtsp._tcp") || mdnsLower.contains("rtsp"))
        val hasOnvifSignal = (8899 in sortedPorts && !isBenignDevice) ||
            combinedText.contains("onvif")

        if (!isConfirmedRtsp && textMatch == null && portMatch == null && !hasRtspMdns) {
            return null
        }

        val vendorHint = textMatch?.vendorHint
            ?: portMatch?.vendorHint
            ?: if (hasRtspMdns && !isConfirmedRtsp) {
                "RTSP Network Camera (mDNS)"
            } else {
                "RTSP Streaming Camera"
            }

        val hasDedicatedCameraPort = (8000 in sortedPorts || 37777 in sortedPorts || 8899 in sortedPorts) &&
            !isBenignDevice

        val threatLevel: String
        val confidence: Int
        val riskReason: String

        when {
            isConfirmedRtsp -> {
                threatLevel = ThreatLevel.CRITICAL.name
                confidence = when {
                    hasRtspBanner && (textMatch != null || portMatch != null) -> 98
                    hasRtspBanner && hasRtspPort -> 96
                    hasRtspBanner -> 95
                    hasRtspPort && (textMatch != null || portMatch != null || cleanMdns.isNotEmpty()) -> 95
                    else -> 92
                }
                riskReason = when {
                    hasRtspBanner && textMatch != null ->
                        "Confirmed RTSP/1.0 video stream banner matching ${textMatch.vendorHint} (${textMatch.signatureDetail})"
                    hasRtspBanner ->
                        "Confirmed RTSP/1.0 live video streaming banner responded on $cleanIp"
                    textMatch != null ->
                        "Open RTSP streaming port 554 with ${textMatch.vendorHint} fingerprint (${textMatch.signatureDetail})"
                    portMatch != null ->
                        "Open RTSP port 554 corroborated with ${portMatch.vendorHint} service (${portMatch.signatureDetail})"
                    else ->
                        "Open RTSP live video streaming port 554 detected on local subnet"
                }
            }

            textMatch != null -> {
                val corroborated = hasDedicatedCameraPort ||
                    (hasOnvifSignal && textMatch.vendorHint != "ONVIF Network Camera") ||
                    hasRtspMdns
                threatLevel = if (corroborated) ThreatLevel.CRITICAL.name else ThreatLevel.HIGH.name
                confidence = if (corroborated) {
                    (textMatch.baseConfidence + 6).coerceAtMost(95)
                } else {
                    textMatch.baseConfidence
                }
                riskReason = if (corroborated) {
                    "Corroborated ${textMatch.vendorHint} fingerprint (${textMatch.signatureDetail}) with camera service port(s) ${formatPortList(sortedPorts)}"
                } else {
                    "Detected ${textMatch.vendorHint} signature (${textMatch.signatureDetail}) on local subnet"
                }
            }

            portMatch != null -> {
                threatLevel = ThreatLevel.HIGH.name
                confidence = portMatch.baseConfidence
                riskReason = "Open ${portMatch.vendorHint} service (${portMatch.signatureDetail}) exposed on local subnet"
            }

            else -> {
                // Advertised _rtsp._tcp mDNS service on non-benign host
                threatLevel = ThreatLevel.HIGH.name
                confidence = 88
                riskReason = "Advertised mDNS RTSP camera streaming service ($cleanMdns)"
            }
        }

        val hostName = resolveHostDisplayName(
            ipAddress = cleanIp,
            mdnsServiceName = cleanMdns,
            httpTitle = cleanTitle
        )
        val protocolSummary = buildProtocolSummary(
            openPorts = sortedPorts,
            hasRtspBanner = hasRtspBanner,
            hasOnvif = hasOnvifSignal,
            hasMdns = cleanMdns.isNotEmpty()
        )

        return LanCameraFinding(
            ipAddress = cleanIp,
            hostName = hostName,
            vendorHint = vendorHint,
            openPorts = sortedPorts,
            protocolSummary = protocolSummary,
            threatLevel = threatLevel,
            confidence = confidence.coerceIn(0, 100),
            riskReason = riskReason,
            discoveredAtUptimeMs = nowUptimeMs
        )
    }

    /** Extracts the HTTP `Server` response header value using Locale-invariant case matching. */
    fun extractHttpServerHeader(rawHttpResponse: String?): String? {
        if (rawHttpResponse.isNullOrBlank()) return null
        for (line in rawHttpResponse.lineSequence()) {
            val trimmed = line.trim()
            if (trimmed.isEmpty()) break
            if (trimmed.lowercaseUs().startsWith("server:")) {
                return trimmed.substringAfter(':').trim().takeIf { it.isNotEmpty() }
            }
        }
        return null
    }

    /** Extracts and normalizes an HTML `<title>` element if present in an HTTP response body. */
    fun extractHttpTitle(rawHttpResponse: String?): String? {
        if (rawHttpResponse.isNullOrBlank()) return null
        val match = HTML_TITLE_REGEX.find(rawHttpResponse) ?: return null
        return match.groupValues.getOrNull(1)
            ?.replace(WHITESPACE_REGEX, " ")
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
    }

    internal fun ipv4SortKey(ip: String): Long {
        val octets = parseIpv4Octets(ip) ?: return Long.MAX_VALUE
        return (octets[0].toLong() shl 24) or
            (octets[1].toLong() shl 16) or
            (octets[2].toLong() shl 8) or
            octets[3].toLong()
    }

    private fun parseIpv4Octets(ip: String): IntArray? {
        val trimmed = ip.trim()
        if (trimmed.isEmpty()) return null
        val parts = trimmed.split('.')
        if (parts.size != 4) return null
        val result = IntArray(4)
        for (i in 0 until 4) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3) return null
            if (part.length > 1 && part[0] == '0') return null
            if (!part.all { it in '0'..'9' }) return null
            val value = part.toIntOrNull() ?: return null
            if (value !in 0..255) return null
            result[i] = value
        }
        return result
    }

    private fun matchTextFingerprint(
        combinedText: String,
        isBenignDevice: Boolean
    ): VendorFingerprint? {
        if (combinedText.isEmpty()) return null

        return when {
            combinedText.contains("hikvision") ||
                combinedText.contains("app-webs") ||
                combinedText.contains("dnvrs-webs") ||
                combinedText.contains("hik-connect") -> VendorFingerprint(
                vendorHint = "Hikvision IP Camera / NVR",
                signatureDetail = "Hikvision / App-webs firmware",
                baseConfidence = 89
            )

            combinedText.contains("dahua") ||
                combinedText.contains("dh-ipc") ||
                combinedText.contains("dh_ipc") ||
                combinedText.contains("dahuatech") -> VendorFingerprint(
                vendorHint = "Dahua IP Camera / NVR",
                signatureDetail = "Dahua CCTV firmware",
                baseConfidence = 89
            )

            combinedText.contains("reolink") -> VendorFingerprint(
                vendorHint = "Reolink IP Camera",
                signatureDetail = "Reolink web/mDNS signature",
                baseConfidence = 88
            )

            combinedText.contains("amcrest") -> VendorFingerprint(
                vendorHint = "Amcrest IP Camera",
                signatureDetail = "Amcrest firmware signature",
                baseConfidence = 88
            )

            !isBenignDevice && combinedText.contains("axis") -> VendorFingerprint(
                vendorHint = "Axis Network Camera",
                signatureDetail = "Axis network video signature",
                baseConfidence = 88
            )

            combinedText.contains("wyze") -> VendorFingerprint(
                vendorHint = "Wyze Wi-Fi Camera",
                signatureDetail = "Wyze camera signature",
                baseConfidence = 86
            )

            combinedText.contains("tapo") ||
                combinedText.contains("vigi") ||
                (!isBenignDevice &&
                    (combinedText.contains("tp-link") || combinedText.contains("tplink")) &&
                    CAMERA_CONTEXT_TOKENS.any { combinedText.contains(it) }) -> VendorFingerprint(
                vendorHint = "TP-Link Tapo Camera",
                signatureDetail = "Tapo / TP-Link camera signature",
                baseConfidence = 86
            )

            combinedText.contains("foscam") -> VendorFingerprint(
                vendorHint = "Foscam IP Camera",
                signatureDetail = "Foscam camera signature",
                baseConfidence = 86
            )

            combinedText.contains("mjpg-streamer") ||
                combinedText.contains("mjpg_streamer") ||
                combinedText.contains("mjpeg-streamer") -> VendorFingerprint(
                vendorHint = "MJPG-Streamer Video Server",
                signatureDetail = "MJPG-Streamer HTTP video endpoint",
                baseConfidence = 87
            )

            combinedText.contains("esp32") ||
                combinedText.contains("espressif") -> VendorFingerprint(
                vendorHint = "ESP32-CAM / DIY Wi-Fi Camera",
                signatureDetail = "ESP32 camera board HTTP signature",
                baseConfidence = 86
            )

            combinedText.contains("goahead") -> VendorFingerprint(
                vendorHint = "GoAhead Embedded IP Camera",
                signatureDetail = "GoAhead-Webs embedded camera server",
                baseConfidence = 85
            )

            combinedText.contains("onvif") -> VendorFingerprint(
                vendorHint = "ONVIF Network Camera",
                signatureDetail = "ONVIF camera discovery service",
                baseConfidence = 86
            )

            combinedText.contains("ip webcam") ||
                combinedText.contains("ipwebcam") ||
                combinedText.contains("droidcam") ||
                combinedText.contains("ipcam") ||
                combinedText.contains("ip camera") ||
                combinedText.contains("network camera") ||
                combinedText.contains("webcam") ||
                combinedText.contains("motioneye") ||
                combinedText.contains("zoneminder") ||
                combinedText.contains("shinobi") ||
                combinedText.contains("v380") ||
                combinedText.contains("yoosee") ||
                combinedText.contains("tenvis") ||
                combinedText.contains("hdwificam") -> VendorFingerprint(
                vendorHint = "IP Webcam / Network Camera",
                signatureDetail = "Embedded IP webcam HTTP service",
                baseConfidence = 85
            )

            !isBenignDevice &&
                (combinedText.contains("mjpeg") ||
                    combinedText.contains("mjpg") ||
                    STREAM_TOKEN_REGEX.containsMatchIn(combinedText)) -> VendorFingerprint(
                vendorHint = "ESP32-CAM / MJPEG Streamer",
                signatureDetail = "Live MJPEG / HTTP camera stream endpoint",
                baseConfidence = 84
            )

            else -> null
        }
    }

    private fun matchPortFingerprint(sortedPorts: List<Int>): VendorFingerprint? = when {
        37777 in sortedPorts -> VendorFingerprint(
            vendorHint = "Dahua IP Camera / NVR",
            signatureDetail = "Dahua private media port 37777",
            baseConfidence = 88
        )

        8000 in sortedPorts -> VendorFingerprint(
            vendorHint = "Hikvision IP Camera / NVR",
            signatureDetail = "Hikvision SDK/control port 8000",
            baseConfidence = 82
        )

        8899 in sortedPorts -> VendorFingerprint(
            vendorHint = "ONVIF Network Camera",
            signatureDetail = "ONVIF SOAP discovery port 8899",
            baseConfidence = 82
        )

        else -> null
    }

    private fun resolveHostDisplayName(
        ipAddress: String,
        mdnsServiceName: String,
        httpTitle: String
    ): String {
        if (mdnsServiceName.isNotEmpty()) {
            val cleaned = mdnsServiceName
                .substringBefore("._rtsp._tcp")
                .substringBefore("._onvif._tcp")
                .substringBefore(" (")
                .trim()
            if (cleaned.isNotEmpty()) {
                return cleaned.take(64)
            }
        }
        if (httpTitle.isNotEmpty()) {
            return httpTitle.take(64)
        }
        return ipAddress
    }

    private fun buildProtocolSummary(
        openPorts: List<Int>,
        hasRtspBanner: Boolean,
        hasOnvif: Boolean,
        hasMdns: Boolean
    ): String {
        val parts = mutableListOf<String>()
        if (554 in openPorts) {
            parts.add("RTSP/554")
        } else if (hasRtspBanner) {
            parts.add("RTSP/1.0")
        }
        if (8899 in openPorts) {
            parts.add("ONVIF/8899")
        } else if (hasOnvif) {
            parts.add("ONVIF")
        }
        if (8000 in openPorts) {
            parts.add("SDK/8000")
        }
        if (37777 in openPorts) {
            parts.add("Dahua/37777")
        }
        if (80 in openPorts) {
            parts.add("HTTP/80")
        }
        if (8080 in openPorts) {
            parts.add("HTTP/8080")
        }
        for (extraPort in openPorts) {
            if (extraPort !in CAMERA_PROBE_PORTS) {
                parts.add("TCP/$extraPort")
            }
        }
        if (hasMdns) {
            parts.add("mDNS")
        }
        return if (parts.isEmpty()) "LAN Endpoint" else parts.joinToString(" • ")
    }

    private fun formatPortList(ports: List<Int>): String =
        if (ports.isEmpty()) "none" else ports.joinToString(", ")
}

/**
 * Bounded, read-only local Wi-Fi `/24` subnet & mDNS (`_rtsp._tcp.` / `_onvif._tcp.`) camera scanner.
 *
 * Safety & lifecycle guarantees:
 * 1. Inspects active Wi-Fi IPv4 exclusively via `ConnectivityManager.getLinkProperties(activeNetwork)`
 *    (zero deprecated `WifiManager.connectionInfo` calls) and strictly verifies RFC-1918 private space.
 * 2. Caps total sweep runtime to [MAX_SWEEP_DURATION_MS] (`8_000L` ms) with bounded concurrency
 *    (`Semaphore(24)`) and `220 ms` per-port connect timeout.
 * 3. Sends only non-destructive, read-only `OPTIONS` (RTSP) and `HEAD` (HTTP) probes.
 * 4. Wraps all Android [NsdManager] discovery/resolution operations in `runCatching` and guarantees
 *    listener teardown in `finally` as well as on [stopSweep].
 */
class LanCameraScanner(
    context: Context,
    private val clock: MonotonicClock = SystemMonotonicClock,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) {
    private val appContext: Context = context.applicationContext
    private val connectivityManager: ConnectivityManager? =
        appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    private val nsdManager: NsdManager? =
        appContext.getSystemService(Context.NSD_SERVICE) as? NsdManager

    private val stateLock = Any()
    private val nsdLock = Any()
    private val evidenceLock = Any()

    private var sweepJob: Job? = null
    private var isMdnsSessionActive: Boolean = false
    private val activeDiscoveryListeners = mutableListOf<NsdManager.DiscoveryListener>()
    private val activeServiceInfoCallbacks = mutableListOf<Any>()

    private val endpointEvidenceByIp = HashMap<String, EndpointEvidence>()
    private val findingsByIp = ConcurrentHashMap<String, LanCameraFinding>()

    private val _lanFindings = MutableStateFlow<List<LanCameraFinding>>(emptyList())
    val lanFindings: StateFlow<List<LanCameraFinding>> = _lanFindings.asStateFlow()

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    private val _scanProgress = MutableStateFlow(0f)
    val scanProgress: StateFlow<Float> = _scanProgress.asStateFlow()

    private val _statusMessage = MutableStateFlow(IDLE_STATUS_MESSAGE)
    val statusMessage: StateFlow<String> = _statusMessage.asStateFlow()

    private data class EndpointEvidence(
        val openPorts: Set<Int> = emptySet(),
        val rtspBanner: String? = null,
        val httpServerHeader: String? = null,
        val httpTitle: String? = null,
        val mdnsServiceName: String? = null
    )

    private sealed class ConnectAttempt {
        data class Open(val socket: Socket) : ConnectAttempt()
        data object Closed : ConnectAttempt()
        data object HostUnreachable : ConnectAttempt()
    }

    /**
     * Starts a bounded 8-second parallel sweep of the active Wi-Fi `/24` private subnet and
     * concurrent mDNS discovery for `_rtsp._tcp.` and `_onvif._tcp.` camera services.
     *
     * If no active Wi-Fi private IPv4 network is available, posts an honest guidance message
     * and returns cleanly without opening any sockets.
     */
    fun startSweep(scope: CoroutineScope) {
        stopSweep()

        val localIpv4 = extractActiveWifiPrivateIpv4()
        if (localIpv4 == null) {
            _isScanning.value = false
            _scanProgress.value = 0f
            _statusMessage.value = NO_WIFI_STATUS_MESSAGE
            return
        }

        val candidates = LanCameraFingerprintEngine.buildSubnetCandidates(localIpv4)
        if (candidates.isEmpty()) {
            _isScanning.value = false
            _scanProgress.value = 0f
            _statusMessage.value = NO_WIFI_STATUS_MESSAGE
            return
        }

        val subnetPrefix = localIpv4.substringBeforeLast('.')
        synchronized(evidenceLock) {
            endpointEvidenceByIp.clear()
        }
        findingsByIp.clear()
        _lanFindings.value = emptyList()
        _scanProgress.value = 0f
        _isScanning.value = true
        _statusMessage.value = "Scanning $subnetPrefix.0/24 & mDNS (_rtsp / _onvif) for cameras..."

        val job = scope.launch(context = ioDispatcher, start = CoroutineStart.LAZY) {
            val completedHosts = AtomicInteger(0)
            val totalHosts = candidates.size
            try {
                startMdnsDiscovery()

                val semaphore = Semaphore(MAX_CONCURRENT_PROBES)
                withTimeoutOrNull(MAX_SWEEP_DURATION_MS) {
                    coroutineScope {
                        for (ip in candidates) {
                            launch {
                                semaphore.withPermit {
                                    probeHost(ip)
                                }
                                val done = completedHosts.incrementAndGet()
                                _scanProgress.value =
                                    (done.toFloat() / totalHosts.toFloat()).coerceIn(0f, 1f)
                            }
                        }
                    }
                }
            } finally {
                stopMdnsDiscovery()
                val completedNormally = isActive
                val detectedCount = findingsByIp.size
                if (completedNormally) {
                    _scanProgress.value = 1f
                    _statusMessage.value = if (detectedCount == 0) {
                        "Subnet $subnetPrefix.0/24 sweep complete — no RTSP / ONVIF cameras detected."
                    } else {
                        val noun = if (detectedCount == 1) "camera endpoint" else "camera endpoints"
                        "Subnet $subnetPrefix.0/24 sweep complete — $detectedCount $noun detected."
                    }
                }
                synchronized(stateLock) {
                    if (sweepJob === coroutineContext[Job]) {
                        sweepJob = null
                        _isScanning.value = false
                    }
                }
            }
        }

        synchronized(stateLock) {
            sweepJob = job
        }
        job.start()
    }

    /**
     * Cancels any active subnet sweep and tears down all registered [NsdManager] discovery
     * listeners and service-info callbacks cleanly. Safe to call repeatedly.
     */
    fun stopSweep() {
        val jobToCancel: Job?
        val wasScanning: Boolean
        synchronized(stateLock) {
            jobToCancel = sweepJob
            sweepJob = null
            wasScanning = _isScanning.value
            _isScanning.value = false
        }

        jobToCancel?.cancel()
        stopMdnsDiscovery()

        if (wasScanning) {
            _statusMessage.value = STOPPED_STATUS_MESSAGE
        }
    }

    private fun extractActiveWifiPrivateIpv4(): String? {
        val cm = connectivityManager ?: return null
        return runCatching {
            val activeNetwork = cm.activeNetwork ?: return@runCatching null
            val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return@runCatching null
            if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)) {
                return@runCatching null
            }
            val linkProperties = cm.getLinkProperties(activeNetwork) ?: return@runCatching null
            linkProperties.linkAddresses
                .asSequence()
                .mapNotNull { it.address as? Inet4Address }
                .filter { !it.isLoopbackAddress }
                .mapNotNull { it.hostAddress?.trim() }
                .firstOrNull { LanCameraFingerprintEngine.isPrivateIpv4(it) }
        }.getOrNull()
    }

    private suspend fun probeHost(ip: String) {
        if (!LanCameraFingerprintEngine.isPrivateIpv4(ip)) return

        val discoveredPorts = mutableListOf<Int>()
        var rtspBanner: String? = null
        val serverHeaders = mutableListOf<String>()
        val titles = mutableListOf<String>()

        for (port in LanCameraFingerprintEngine.CAMERA_PROBE_PORTS) {
            when (val attempt = connectSocketWithTimeout(ip, port)) {
                is ConnectAttempt.HostUnreachable -> {
                    // ARP / route failure indicates no host at this LAN IP; skip remaining ports.
                    break
                }

                is ConnectAttempt.Closed -> Unit

                is ConnectAttempt.Open -> {
                    discoveredPorts.add(port)
                    val socket = attempt.socket
                    try {
                        when (port) {
                            554 -> {
                                val response = exchangeReadOnlyBanner(
                                    socket = socket,
                                    payload = "OPTIONS rtsp://$ip:554/ RTSP/1.0\r\nCSeq: 1\r\n\r\n"
                                )
                                if (!response.isNullOrBlank()) {
                                    rtspBanner = response
                                }
                            }

                            80, 8080, 8000, 8899 -> {
                                val response = exchangeReadOnlyBanner(
                                    socket = socket,
                                    payload = "HEAD / HTTP/1.0\r\nHost: $ip\r\n\r\n"
                                )
                                LanCameraFingerprintEngine.extractHttpServerHeader(response)
                                    ?.takeIf { it !in serverHeaders }
                                    ?.let { serverHeaders.add(it) }
                                LanCameraFingerprintEngine.extractHttpTitle(response)
                                    ?.takeIf { it !in titles }
                                    ?.let { titles.add(it) }
                            }
                        }
                    } finally {
                        runCatching { socket.close() }
                    }
                }
            }
        }

        if (discoveredPorts.isEmpty()) return

        recordAndClassifyEvidence(
            ipAddress = ip,
            additionalPorts = discoveredPorts,
            rtspBanner = rtspBanner,
            httpServerHeader = serverHeaders.takeIf { it.isNotEmpty() }?.joinToString(" / "),
            httpTitle = titles.takeIf { it.isNotEmpty() }?.joinToString(" / "),
            mdnsServiceName = null
        )
    }

    private suspend fun connectSocketWithTimeout(ip: String, port: Int): ConnectAttempt {
        val socket = Socket()
        var closedOnFailure = false
        val result = withTimeoutOrNull(SOCKET_CONNECT_TIMEOUT_MS) {
            try {
                socket.connect(
                    InetSocketAddress(ip, port),
                    SOCKET_CONNECT_TIMEOUT_MS.toInt()
                )
                ConnectAttempt.Open(socket)
            } catch (_: NoRouteToHostException) {
                closedOnFailure = true
                runCatching { socket.close() }
                ConnectAttempt.HostUnreachable
            } catch (_: IOException) {
                closedOnFailure = true
                runCatching { socket.close() }
                ConnectAttempt.Closed
            }
        }
        if (result == null) {
            if (!closedOnFailure) {
                runCatching { socket.close() }
            }
            return ConnectAttempt.Closed
        }
        return result
    }

    private fun exchangeReadOnlyBanner(socket: Socket, payload: String): String? {
        return try {
            socket.soTimeout = SOCKET_READ_TIMEOUT_MS
            val output = socket.getOutputStream()
            output.write(payload.toByteArray(Charsets.US_ASCII))
            output.flush()

            val input = socket.getInputStream()
            val buffer = ByteArray(MAX_BANNER_BYTES)
            var totalRead = 0
            while (totalRead < buffer.size) {
                val readCount = try {
                    input.read(buffer, totalRead, buffer.size - totalRead)
                } catch (_: SocketTimeoutException) {
                    break
                }
                if (readCount <= 0) break
                totalRead += readCount
                val partial = String(buffer, 0, totalRead, Charsets.ISO_8859_1)
                if (partial.contains("\r\n\r\n") || partial.contains("\n\n")) {
                    break
                }
            }
            if (totalRead > 0) {
                String(buffer, 0, totalRead, Charsets.ISO_8859_1).trim()
            } else {
                null
            }
        } catch (_: IOException) {
            null
        }
    }

    private fun startMdnsDiscovery() {
        val manager = nsdManager ?: return
        synchronized(nsdLock) {
            isMdnsSessionActive = true
        }

        for (serviceType in MDNS_SERVICE_TYPES) {
            val listener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(regType: String) {
                    // Active discovery tracked via activeDiscoveryListeners
                }

                override fun onServiceFound(serviceInfo: NsdServiceInfo) {
                    resolveMdnsService(manager, serviceInfo)
                }

                override fun onServiceLost(serviceInfo: NsdServiceInfo) {
                    // Retain discovered findings for duration of sweep
                }

                override fun onDiscoveryStopped(serviceTypeStopped: String) {
                    synchronized(nsdLock) {
                        activeDiscoveryListeners.remove(this)
                    }
                }

                override fun onStartDiscoveryFailed(serviceTypeFailed: String, errorCode: Int) {
                    synchronized(nsdLock) {
                        activeDiscoveryListeners.remove(this)
                    }
                    runCatching { manager.stopServiceDiscovery(this) }
                }

                override fun onStopDiscoveryFailed(serviceTypeFailed: String, errorCode: Int) {
                    synchronized(nsdLock) {
                        activeDiscoveryListeners.remove(this)
                    }
                }
            }

            val started = runCatching {
                manager.discoverServices(serviceType, NsdManager.PROTOCOL_DNS_SD, listener)
                true
            }.getOrDefault(false)

            if (started) {
                val shouldImmediatelyStop = synchronized(nsdLock) {
                    if (isMdnsSessionActive) {
                        activeDiscoveryListeners.add(listener)
                        false
                    } else {
                        true
                    }
                }
                if (shouldImmediatelyStop) {
                    runCatching { manager.stopServiceDiscovery(listener) }
                }
            }
        }
    }

    private fun resolveMdnsService(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo
    ) {
        val isActiveSession = synchronized(nsdLock) { isMdnsSessionActive }
        if (!isActiveSession) return

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            resolveMdnsServiceApi34(manager, serviceInfo)
        } else {
            resolveMdnsServiceLegacy(manager, serviceInfo)
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun resolveMdnsServiceApi34(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo
    ) {
        val resolved = AtomicBoolean(false)
        val callback = object : NsdManager.ServiceInfoCallback {
            override fun onServiceInfoCallbackRegistrationFailed(errorCode: Int) {
                synchronized(nsdLock) {
                    activeServiceInfoCallbacks.remove(this)
                }
            }

            override fun onServiceUpdated(updatedInfo: NsdServiceInfo) {
                val ipv4 = updatedInfo.hostAddresses
                    .asSequence()
                    .mapNotNull { it as? Inet4Address }
                    .filter { !it.isLoopbackAddress }
                    .mapNotNull { it.hostAddress?.trim() }
                    .firstOrNull { LanCameraFingerprintEngine.isPrivateIpv4(it) }
                if (ipv4 != null && resolved.compareAndSet(false, true)) {
                    onMdnsServiceResolved(
                        ipAddress = ipv4,
                        port = updatedInfo.port,
                        serviceName = updatedInfo.serviceName,
                        serviceType = updatedInfo.serviceType
                    )
                    val shouldUnregister = synchronized(nsdLock) {
                        activeServiceInfoCallbacks.remove(this)
                    }
                    if (shouldUnregister) {
                        runCatching { manager.unregisterServiceInfoCallback(this) }
                    }
                }
            }

            override fun onServiceLost() {
                // No-op during bounded sweep
            }

            override fun onServiceInfoCallbackUnregistered() {
                synchronized(nsdLock) {
                    activeServiceInfoCallbacks.remove(this)
                }
            }
        }

        val registered = runCatching {
            manager.registerServiceInfoCallback(
                serviceInfo,
                ioDispatcher.asExecutor(),
                callback
            )
            true
        }.getOrDefault(false)

        if (registered) {
            val shouldUnregister = synchronized(nsdLock) {
                if (isMdnsSessionActive && !resolved.get()) {
                    activeServiceInfoCallbacks.add(callback)
                    false
                } else {
                    true
                }
            }
            if (shouldUnregister) {
                runCatching { manager.unregisterServiceInfoCallback(callback) }
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun resolveMdnsServiceLegacy(
        manager: NsdManager,
        serviceInfo: NsdServiceInfo
    ) {
        val resolveListener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(failedInfo: NsdServiceInfo, errorCode: Int) {
                // Best-effort mDNS resolution; TCP subnet probes continue independently
            }

            override fun onServiceResolved(resolvedInfo: NsdServiceInfo) {
                val host = resolvedInfo.host
                val ipv4 = (host as? Inet4Address)
                    ?.takeIf { !it.isLoopbackAddress }
                    ?.hostAddress
                    ?.trim()
                if (ipv4 != null && LanCameraFingerprintEngine.isPrivateIpv4(ipv4)) {
                    onMdnsServiceResolved(
                        ipAddress = ipv4,
                        port = resolvedInfo.port,
                        serviceName = resolvedInfo.serviceName,
                        serviceType = resolvedInfo.serviceType
                    )
                }
            }
        }

        runCatching {
            manager.resolveService(serviceInfo, resolveListener)
        }
    }

    private fun stopMdnsDiscovery() {
        val manager = nsdManager
        val listenersToStop: List<NsdManager.DiscoveryListener>
        val callbacksToUnregister: List<Any>

        synchronized(nsdLock) {
            isMdnsSessionActive = false
            listenersToStop = activeDiscoveryListeners.toList()
            activeDiscoveryListeners.clear()
            callbacksToUnregister = activeServiceInfoCallbacks.toList()
            activeServiceInfoCallbacks.clear()
        }

        if (manager != null) {
            for (listener in listenersToStop) {
                runCatching { manager.stopServiceDiscovery(listener) }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                unregisterServiceInfoCallbacksApi34(manager, callbacksToUnregister)
            }
        }
    }

    @RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
    private fun unregisterServiceInfoCallbacksApi34(
        manager: NsdManager,
        callbacks: List<Any>
    ) {
        for (callback in callbacks) {
            if (callback is NsdManager.ServiceInfoCallback) {
                runCatching { manager.unregisterServiceInfoCallback(callback) }
            }
        }
    }

    private fun onMdnsServiceResolved(
        ipAddress: String,
        port: Int,
        serviceName: String?,
        serviceType: String?
    ) {
        if (!LanCameraFingerprintEngine.isPrivateIpv4(ipAddress)) return
        val cleanName = serviceName?.trim().orEmpty()
        val cleanType = serviceType?.trim().orEmpty()
        val combinedMdns = when {
            cleanName.isNotEmpty() && cleanType.isNotEmpty() -> "$cleanName ($cleanType)"
            cleanName.isNotEmpty() -> cleanName
            cleanType.isNotEmpty() -> cleanType
            else -> null
        }
        val resolvedPorts = if (port in 1..65535) listOf(port) else emptyList()
        recordAndClassifyEvidence(
            ipAddress = ipAddress,
            additionalPorts = resolvedPorts,
            rtspBanner = null,
            httpServerHeader = null,
            httpTitle = null,
            mdnsServiceName = combinedMdns
        )
    }

    private fun recordAndClassifyEvidence(
        ipAddress: String,
        additionalPorts: List<Int>,
        rtspBanner: String?,
        httpServerHeader: String?,
        httpTitle: String?,
        mdnsServiceName: String?
    ) {
        val merged = synchronized(evidenceLock) {
            val previous = endpointEvidenceByIp[ipAddress] ?: EndpointEvidence()
            val updated = EndpointEvidence(
                openPorts = previous.openPorts + additionalPorts.filter { it in 1..65535 },
                rtspBanner = rtspBanner?.takeIf { it.isNotBlank() } ?: previous.rtspBanner,
                httpServerHeader = mergeDistinctText(previous.httpServerHeader, httpServerHeader),
                httpTitle = mergeDistinctText(previous.httpTitle, httpTitle),
                mdnsServiceName = mergeDistinctText(previous.mdnsServiceName, mdnsServiceName)
            )
            endpointEvidenceByIp[ipAddress] = updated
            updated
        }

        val finding = LanCameraFingerprintEngine.classifyEndpoint(
            ipAddress = ipAddress,
            openPorts = merged.openPorts.toList(),
            rtspBanner = merged.rtspBanner,
            httpServerHeader = merged.httpServerHeader,
            httpTitle = merged.httpTitle,
            mdnsServiceName = merged.mdnsServiceName,
            nowUptimeMs = clock.uptimeMs()
        ) ?: return

        findingsByIp[ipAddress] = finding
        publishFindings()
    }

    private fun mergeDistinctText(existing: String?, incoming: String?): String? {
        val cleanExisting = existing?.trim()?.takeIf { it.isNotEmpty() }
        val cleanIncoming = incoming?.trim()?.takeIf { it.isNotEmpty() }
        return when {
            cleanExisting == null -> cleanIncoming
            cleanIncoming == null -> cleanExisting
            cleanExisting.lowercaseUs().contains(cleanIncoming.lowercaseUs()) -> cleanExisting
            cleanIncoming.lowercaseUs().contains(cleanExisting.lowercaseUs()) -> cleanIncoming
            else -> "$cleanExisting / $cleanIncoming"
        }
    }

    private fun publishFindings() {
        _lanFindings.value = findingsByIp.values.sortedWith(
            compareByDescending<LanCameraFinding> { ThreatLevel.fromCode(it.threatLevel).severityRank }
                .thenBy { LanCameraFingerprintEngine.ipv4SortKey(it.ipAddress) }
                .thenBy { it.ipAddress }
        )
    }

    companion object {
        const val MAX_SWEEP_DURATION_MS: Long = 8_000L
        const val MAX_CONCURRENT_PROBES: Int = 24
        const val SOCKET_CONNECT_TIMEOUT_MS: Long = 220L
        private const val SOCKET_READ_TIMEOUT_MS: Int = 200
        private const val MAX_BANNER_BYTES: Int = 2048

        const val IDLE_STATUS_MESSAGE: String =
            "Ready to scan local Wi-Fi subnet for RTSP / ONVIF cameras."
        const val NO_WIFI_STATUS_MESSAGE: String =
            "Connect to local Wi-Fi to scan subnet for RTSP / ONVIF cameras."
        const val STOPPED_STATUS_MESSAGE: String =
            "LAN subnet sweep stopped."

        private val MDNS_SERVICE_TYPES = listOf("_rtsp._tcp.", "_onvif._tcp.")
    }
}
