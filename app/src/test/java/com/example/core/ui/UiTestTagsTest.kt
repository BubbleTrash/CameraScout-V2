package com.example.core.ui

import com.example.ui.UiTestTags
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Modifier
import java.util.Locale

class UiTestTagsTest {

    private val tagFormatRegex = Regex("^[a-z][a-z0-9_]*$")

    @Test
    fun allStaticTags_matchReflectionWithZeroDuplicatesAndValidFormat() {
        val reflectedValues = UiTestTags::class.java.declaredFields
            .filter { field ->
                Modifier.isPublic(field.modifiers) &&
                    Modifier.isStatic(field.modifiers) &&
                    Modifier.isFinal(field.modifiers) &&
                    field.type == String::class.java
            }
            .map { field -> field.get(null) as String }

        assertTrue("Expected at least 100 static UiTestTags", reflectedValues.size >= 100)

        for (tag in reflectedValues) {
            assertTrue("Tag '$tag' must match ${tagFormatRegex.pattern}", tagFormatRegex.matches(tag))
        }

        val uniqueReflected = reflectedValues.toSet()
        assertEquals("Duplicate static tags detected in UiTestTags", reflectedValues.size, uniqueReflected.size)

        assertEquals(
            "UiTestTags.allStaticTags size must match reflected const val count",
            reflectedValues.size,
            UiTestTags.allStaticTags.size
        )
        assertEquals(
            "UiTestTags.allStaticTags must contain the exact same set as reflected const vals",
            uniqueReflected,
            UiTestTags.allStaticTags.toSet()
        )
    }

    @Test
    fun requiredContractTagsAndPrefixGroupsExist() {
        val tags = UiTestTags.allStaticTags.toSet()
        val requiredExact = listOf(
            "nav_tab_scan",
            "nav_tab_sensors",
            "nav_tab_reports",
            "nav_tab_signatures",
            "top_bar_covert_toggle",
            "top_bar_settings",
            "top_bar_guide",
            "status_snackbar",
            "covert_blackout_veil",
            "confirm_dialog_accept",
            "confirm_dialog_cancel"
        )
        for (required in requiredExact) {
            assertTrue("Missing required contract tag '$required'", required in tags)
        }

        val requiredPrefixes = listOf(
            "scanner_",
            "sensors_",
            "mag_",
            "sonar_",
            "rf_",
            "reports_",
            "pdf_",
            "sig_",
            "settings_",
            "onboarding_"
        )
        for (prefix in requiredPrefixes) {
            assertTrue(
                "Missing tags for required prefix group '$prefix'",
                tags.any { it.startsWith(prefix) }
            )
        }
    }

    @Test
    fun parameterizedTagBuilders_areLocaleUsSafeUnderTurkishAndAzerbaijaniLocales() {
        val original = Locale.getDefault()
        try {
            listOf(
                Locale.forLanguageTag("tr-TR"),
                Locale.forLanguageTag("az-AZ"),
                Locale.US
            ).forEach { locale ->
                Locale.setDefault(locale)

                assertEquals("scanner_mode_ir_thermal", UiTestTags.scannerMode("IR_THERMAL"))
                assertEquals("scanner_mode_omni_electronics", UiTestTags.scannerMode("OMNI-ELECTRONICS"))
                assertEquals("scanner_zoom_3.5x", UiTestTags.scannerZoom(" 3.5X "))
                assertEquals("scanner_target_label_2", UiTestTags.scannerTargetLabel(2))
                assertEquals("scanner_ai_target_filter_high_threat_only", UiTestTags.scannerAiTargetFilter("HIGH_THREAT_ONLY"))
                assertEquals("scanner_ai_cadence_rapid_sweep", UiTestTags.scannerAiCadence("RAPID-SWEEP"))
                assertEquals("scanner_ai_model_auto_hybrid", UiTestTags.scannerAiModel("AUTO_HYBRID"))
                assertEquals("scanner_ai_box_style_corner_brackets", UiTestTags.scannerAiBoxStyle("CORNER BRACKETS"))
                assertEquals("scanner_ai_label_density_forensic_full", UiTestTags.scannerAiLabelDensity("FORENSIC_FULL"))
                assertEquals("scanner_ai_max_labels_5", UiTestTags.scannerAiMaxLabels(5))

                assertEquals("sonar_mode_active_chirp", UiTestTags.sonarMode("ACTIVE_CHIRP"))
                assertEquals("rf_signal_card_sig-01", UiTestTags.rfSignalCard(" sig-01 "))
                assertEquals("rf_signal_log_sig-01", UiTestTags.rfSignalLog(" sig-01 "))

                assertEquals("reports_filter_optical_ir", UiTestTags.reportsFilter("OPTICAL_IR"))
                assertEquals("reports_log_card_log_42", UiTestTags.reportsLogCard(" log_42 "))
                assertEquals("reports_log_resolve_log_42", UiTestTags.reportsLogResolve("log_42"))
                assertEquals("reports_log_edit_log_42", UiTestTags.reportsLogEdit("log_42"))
                assertEquals("reports_log_delete_log_42", UiTestTags.reportsLogDelete("log_42"))
                assertEquals("reports_editor_type_ai_vision", UiTestTags.reportsEditorType("AI_VISION"))
                assertEquals("reports_editor_threat_critical", UiTestTags.reportsEditorThreat("CRITICAL"))
                assertEquals("reports_editor_status_active", UiTestTags.reportsEditorStatus("ACTIVE"))

                assertEquals("sig_cat_hidden_camera", UiTestTags.sigCategory("HIDDEN_CAMERA"))
                assertEquals("sig_card_cam-1", UiTestTags.sigCard(" cam-1 "))
                assertEquals("sig_toggle_cam-1", UiTestTags.sigToggle("cam-1"))
                assertEquals("sig_edit_cam-1", UiTestTags.sigEdit("cam-1"))
                assertEquals("sig_delete_cam-1", UiTestTags.sigDelete("cam-1"))
                assertEquals("sig_scan_for_cam-1", UiTestTags.sigScanFor("cam-1"))
                assertEquals("sig_editor_cat_rf_tracker", UiTestTags.sigEditorCategory("RF_TRACKER"))
                assertEquals("sig_editor_threat_high", UiTestTags.sigEditorThreat("HIGH"))

                assertEquals("settings_theme_covert_stealth", UiTestTags.settingsTheme("COVERT_STEALTH"))

                // Explicitly confirm no dotless Turkish 'ı' (U+0131) leaks into lowercase tags
                assertFalse(UiTestTags.scannerMode("IR_THERMAL").contains('\u0131'))
                assertFalse(UiTestTags.reportsFilter("OPTICAL_IR").contains('\u0131'))
            }
        } finally {
            Locale.setDefault(original)
        }
    }
}
