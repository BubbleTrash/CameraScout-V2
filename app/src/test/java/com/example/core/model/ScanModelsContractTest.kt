package com.example.core.model

import com.example.data.model.AiDetectorSettings
import com.example.data.model.AiModelPrecisionMode
import com.example.data.model.AiScanCadenceMode
import com.example.data.model.DetectionType
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.Locale

class ScanModelsContractTest {

    @Test
    fun detectionType_hasAllSevenCanonicalValuesAndMapsLegacyCodesUnderTurkishLocale() {
        assertEquals(
            listOf(
                DetectionType.OPTICAL_IR,
                DetectionType.LENS_GLINT,
                DetectionType.MAGNETIC_EMF,
                DetectionType.RF_WIRELESS,
                DetectionType.AI_VISION,
                DetectionType.PROXIMITY_SONAR,
                DetectionType.MANUAL_INSPECTION
            ),
            DetectionType.entries
        )

        val original = Locale.getDefault()
        try {
            listOf(Locale.forLanguageTag("tr-TR"), Locale.GERMANY, Locale.US).forEach { locale ->
                Locale.setDefault(locale)

                assertEquals(DetectionType.OPTICAL_IR, DetectionType.fromCodeOrNull("optical_ir"))
                assertEquals(DetectionType.LENS_GLINT, DetectionType.fromCodeOrNull("lens_glint"))
                assertEquals(DetectionType.LENS_GLINT, DetectionType.fromCodeOrNull("lens_reflection"))
                assertEquals(DetectionType.MAGNETIC_EMF, DetectionType.fromCodeOrNull("magnetic_emf"))
                assertEquals(DetectionType.MAGNETIC_EMF, DetectionType.fromCodeOrNull("magnetic_rf"))
                assertEquals(DetectionType.RF_WIRELESS, DetectionType.fromCodeOrNull("rf_wireless"))
                assertEquals(DetectionType.RF_WIRELESS, DetectionType.fromCodeOrNull("network_signal"))
                assertEquals(DetectionType.AI_VISION, DetectionType.fromCodeOrNull("ai_vision"))
                assertEquals(DetectionType.AI_VISION, DetectionType.fromCodeOrNull("ai_object"))
                assertEquals(DetectionType.PROXIMITY_SONAR, DetectionType.fromCodeOrNull("proximity_sonar"))
                assertEquals(DetectionType.MANUAL_INSPECTION, DetectionType.fromCodeOrNull("manual_inspection"))

                assertNull(DetectionType.fromCodeOrNull(null))
                assertNull(DetectionType.fromCodeOrNull("   "))
                assertNull(DetectionType.fromCodeOrNull("UNKNOWN_TYPE"))
                assertEquals(DetectionType.MANUAL_INSPECTION, DetectionType.fromCode("UNKNOWN_TYPE"))
            }
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun threatLevelAndScanLogStatus_parseReliablyUnderTurkishLocale() {
        assertEquals(
            listOf(ThreatLevel.LOW, ThreatLevel.MEDIUM, ThreatLevel.HIGH, ThreatLevel.CRITICAL),
            ThreatLevel.entries
        )
        assertEquals(
            listOf(ScanLogStatus.ACTIVE, ScanLogStatus.RESOLVED, ScanLogStatus.FALSE_POSITIVE),
            ScanLogStatus.entries
        )
        assertEquals(listOf(0, 1, 2, 3), ThreatLevel.entries.map { it.severityRank })

        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))

            assertEquals(ThreatLevel.LOW, ThreatLevel.fromCodeOrNull("low"))
            assertEquals(ThreatLevel.MEDIUM, ThreatLevel.fromCodeOrNull("medium"))
            assertEquals(ThreatLevel.HIGH, ThreatLevel.fromCodeOrNull("high"))
            assertEquals(ThreatLevel.CRITICAL, ThreatLevel.fromCodeOrNull("critical"))
            assertNull(ThreatLevel.fromCodeOrNull("bogus"))
            assertEquals(ThreatLevel.MEDIUM, ThreatLevel.fromCode(null))

            assertEquals(ScanLogStatus.ACTIVE, ScanLogStatus.fromCodeOrNull("active"))
            assertEquals(ScanLogStatus.RESOLVED, ScanLogStatus.fromCodeOrNull("resolved"))
            assertEquals(ScanLogStatus.FALSE_POSITIVE, ScanLogStatus.fromCodeOrNull("false_positive"))
            assertNull(ScanLogStatus.fromCodeOrNull(""))
            assertEquals(ScanLogStatus.ACTIVE, ScanLogStatus.fromCode("unknown"))
        } finally {
            Locale.setDefault(original)
        }
    }

    @Test
    fun scanLog_defaultAndFactoryNeverFabricateTelemetryAndResolveLegacySentinels() {
        val defaultLog = ScanLog()
        assertEquals(0.0, defaultLog.peakMagnitudeUt, 0.0)
        assertEquals(0L, defaultLog.signalStrengthDbm)
        assertEquals("", defaultLog.macOrBssid)
        assertNull(defaultLog.measuredPeakMagnitudeUt)
        assertNull(defaultLog.measuredSignalStrengthDbm)
        assertNull(defaultLog.measuredMacOrBssid)
        assertNull(defaultLog.resolvedPeakMagnitudeUt)
        assertNull(defaultLog.resolvedSignalStrengthDbm)
        assertNull(defaultLog.resolvedMacOrBssid)
        assertEquals(DetectionType.OPTICAL_IR, defaultLog.detectionTypeEnum)
        assertEquals(ThreatLevel.MEDIUM, defaultLog.threatLevelEnum)
        assertEquals(ScanLogStatus.ACTIVE, defaultLog.statusEnum)

        val legacySentinelLog = ScanLog(
            detectionType = "AI_OBJECT",
            macOrBssid = "OPTICAL-AI-FRAME"
        )
        assertEquals(DetectionType.AI_VISION, legacySentinelLog.detectionTypeEnum)
        assertNull(legacySentinelLog.resolvedMacOrBssid)

        val legacyNaLog = ScanLog(macOrBssid = "N/A")
        assertNull(legacyNaLog.resolvedMacOrBssid)

        val opticalLog = ScanLog.create(
            title = "850nm IR Emitter",
            detectionType = DetectionType.OPTICAL_IR,
            threatLevel = ThreatLevel.HIGH,
            confidenceScore = 150,
            createdAtEpochMs = 1_700_000_000_000L
        )
        assertEquals(100L, opticalLog.confidenceScore)
        assertNull(opticalLog.measuredPeakMagnitudeUt)
        assertNull(opticalLog.measuredSignalStrengthDbm)
        assertNull(opticalLog.measuredMacOrBssid)
        assertNull(opticalLog.resolvedPeakMagnitudeUt)
        assertNull(opticalLog.resolvedSignalStrengthDbm)
        assertNull(opticalLog.resolvedMacOrBssid)

        val rfLog = ScanLog.create(
            title = "Hidden IP Cam AP",
            detectionType = DetectionType.RF_WIRELESS,
            threatLevel = ThreatLevel.CRITICAL,
            signalStrengthDbm = -50,
            macOrBssid = "  AA:BB:CC:DD:EE:FF  "
        )
        assertEquals(-50, rfLog.measuredSignalStrengthDbm)
        assertEquals(-50, rfLog.resolvedSignalStrengthDbm)
        assertEquals("AA:BB:CC:DD:EE:FF", rfLog.measuredMacOrBssid)
        assertEquals("AA:BB:CC:DD:EE:FF", rfLog.resolvedMacOrBssid)
        assertNull(rfLog.resolvedPeakMagnitudeUt)

        val zeroMagLog = ScanLog.create(
            title = "Baseline Mag Check",
            detectionType = DetectionType.MAGNETIC_EMF,
            peakMagnitudeUt = 0.0
        )
        assertEquals(0.0, zeroMagLog.measuredPeakMagnitudeUt!!, 0.0)
        assertEquals(0.0, zeroMagLog.resolvedPeakMagnitudeUt!!, 0.0)
        assertNull(zeroMagLog.resolvedSignalStrengthDbm)
    }

    @Test
    @Suppress("DEPRECATION")
    fun aiScanCadenceMode_matchesContractAndLegacyAliasesAndAutoHybridDefault() {
        assertEquals(4, AiScanCadenceMode.entries.size)
        assertEquals(
            listOf(
                AiScanCadenceMode.ECO_BATTERY,
                AiScanCadenceMode.BALANCED_LIVE,
                AiScanCadenceMode.RAPID_SWEEP,
                AiScanCadenceMode.MANUAL_DEEP
            ),
            AiScanCadenceMode.entries
        )

        assertEquals(6000L, AiScanCadenceMode.ECO_BATTERY.intervalMs)
        assertEquals(true, AiScanCadenceMode.ECO_BATTERY.useFastModel)
        assertEquals(3500L, AiScanCadenceMode.BALANCED_LIVE.intervalMs)
        assertEquals(true, AiScanCadenceMode.BALANCED_LIVE.useFastModel)
        assertEquals(2000L, AiScanCadenceMode.RAPID_SWEEP.intervalMs)
        assertEquals(true, AiScanCadenceMode.RAPID_SWEEP.useFastModel)
        assertEquals(0L, AiScanCadenceMode.MANUAL_DEEP.intervalMs)
        assertEquals(false, AiScanCadenceMode.MANUAL_DEEP.useFastModel)

        assertSame(AiScanCadenceMode.RAPID_SWEEP, AiScanCadenceMode.TURBO_REALTIME)
        assertSame(AiScanCadenceMode.ECO_BATTERY, AiScanCadenceMode.DEEP_INSPECTION)
        assertSame(AiScanCadenceMode.MANUAL_DEEP, AiScanCadenceMode.MANUAL_ONLY)

        val original = Locale.getDefault()
        try {
            Locale.setDefault(Locale.forLanguageTag("tr-TR"))
            assertEquals(AiScanCadenceMode.RAPID_SWEEP, AiScanCadenceMode.fromCodeOrDefault("turbo_realtime"))
            assertEquals(AiScanCadenceMode.ECO_BATTERY, AiScanCadenceMode.fromCodeOrDefault("deep_inspection"))
            assertEquals(AiScanCadenceMode.MANUAL_DEEP, AiScanCadenceMode.fromCodeOrDefault("manual_only"))
            assertEquals(AiScanCadenceMode.BALANCED_LIVE, AiScanCadenceMode.fromCodeOrDefault("invalid"))
        } finally {
            Locale.setDefault(original)
        }

        assertEquals(AiModelPrecisionMode.AUTO_HYBRID, AiDetectorSettings().aiModelMode)
    }
}
