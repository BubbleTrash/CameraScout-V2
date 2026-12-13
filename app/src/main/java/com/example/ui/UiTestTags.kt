package com.example.ui

import java.util.Locale

/**
 * Single authoritative constant table of Compose `Modifier.testTag(...)` strings shared across
 * M5 screens and the independent E2E Testing Track.
 *
 * Invariants:
 * - Every static tag matches `^[a-z][a-z0-9_]*$` with zero duplicates.
 * - Every parameterized builder normalizes tokens with [Locale.US] to prevent Turkish/Azerbaijani
 *   dotted-I casing drift.
 * - [allStaticTags] enumerates every static `const val` in this object.
 */
object UiTestTags {

    // -------------------------------------------------------------------------
    // Shell & Navigation
    // -------------------------------------------------------------------------
    const val NAV_TAB_SCAN = "nav_tab_scan"
    const val NAV_TAB_SENSORS = "nav_tab_sensors"
    const val NAV_TAB_REPORTS = "nav_tab_reports"
    const val NAV_TAB_SIGNATURES = "nav_tab_signatures"
    const val TOP_BAR_ROOM_PILL = "top_bar_room_pill"
    const val TOP_BAR_COVERT_TOGGLE = "top_bar_covert_toggle"
    const val TOP_BAR_SETTINGS = "top_bar_settings"
    const val TOP_BAR_GUIDE = "top_bar_guide"
    const val TOP_BAR_BACK = "top_bar_back"
    const val STATUS_SNACKBAR = "status_snackbar"

    // -------------------------------------------------------------------------
    // Scanner (scanner_*)
    // -------------------------------------------------------------------------
    const val SCANNER_VIEWPORT = "scanner_viewport"
    const val SCANNER_PERMISSION_GATE = "scanner_permission_gate"
    const val SCANNER_GRANT_PERMISSION_BTN = "scanner_grant_permission_btn"
    const val SCANNER_OPEN_SETTINGS_BTN = "scanner_open_settings_btn"
    const val SCANNER_ERROR_CARD = "scanner_error_card"
    const val SCANNER_RETRY_BTN = "scanner_retry_btn"
    const val SCANNER_CAPTURE_LOADING = "scanner_capture_loading"
    const val SCANNER_ROOM_PILL = "scanner_room_pill"
    const val SCANNER_LENS_TOGGLE = "scanner_lens_toggle"
    const val SCANNER_TORCH_TOGGLE = "scanner_torch_toggle"
    const val SCANNER_STROBE_TOGGLE = "scanner_strobe_toggle"
    const val SCANNER_PAUSE_LIVE_TOGGLE = "scanner_pause_live_toggle"
    const val SCANNER_COVERT_VEIL_BTN = "scanner_covert_veil_btn"
    const val SCANNER_HUD_TELEMETRY_STRIP = "scanner_hud_telemetry_strip"
    const val SCANNER_IDENTIFY_BTN = "scanner_identify_btn"
    const val SCANNER_SAVE_BTN = "scanner_save_btn"
    const val SCANNER_CLEAR_BTN = "scanner_clear_btn"
    const val SCANNER_TUNING_BTN = "scanner_tuning_btn"
    const val SCANNER_TUNING_SHEET = "scanner_tuning_sheet"
    const val SCANNER_TARGET_SHEET = "scanner_target_sheet"
    const val SCANNER_TARGET_SAVE_BTN = "scanner_target_save_btn"
    const val SCANNER_IR_SLIDER = "scanner_ir_slider"
    const val SCANNER_GLINT_SLIDER = "scanner_glint_slider"
    const val SCANNER_AI_LIVE_SWITCH = "scanner_ai_live_switch"
    const val SCANNER_AI_CONFIDENCE_SLIDER = "scanner_ai_confidence_slider"
    const val SCANNER_AI_WINDOW_SLIDER = "scanner_ai_window_slider"
    const val SCANNER_AI_STICKY_SWITCH = "scanner_ai_sticky_switch"
    const val SCANNER_AI_BOX_OPACITY_SLIDER = "scanner_ai_box_opacity_slider"
    const val SCANNER_AI_DB_MATCH_SWITCH = "scanner_ai_db_match_switch"
    const val SCANNER_AI_RESET_DEFAULTS_BTN = "scanner_ai_reset_defaults_btn"
    const val SCANNER_GLINT_STROBE_HINT = "scanner_glint_strobe_hint"
    const val SCANNER_VISION_BACKEND_PILL = "scanner_vision_backend_pill"

    // -------------------------------------------------------------------------
    // Sensors (sensors_*, mag_*, sonar_*, rf_*, lan_*, sweep_*)
    // -------------------------------------------------------------------------
    const val SENSORS_TAB_MAGNETIC = "sensors_tab_magnetic"
    const val SENSORS_TAB_PROXIMITY = "sensors_tab_proximity"
    const val SENSORS_TAB_WIRELESS = "sensors_tab_wireless"

    const val MAG_LIVE_VALUE = "mag_live_value"
    const val MAG_DELTA_VALUE = "mag_delta_value"
    const val MAG_SIGNATURE_BANNER = "mag_signature_banner"
    const val MAG_WAVEFORM_CANVAS = "mag_waveform_canvas"
    const val MAG_TREND_BADGE = "mag_trend_badge"
    const val MAG_ZERO_BTN = "mag_zero_btn"
    const val MAG_RESET_PEAK_BTN = "mag_reset_peak_btn"
    const val MAG_LOG_BTN = "mag_log_btn"
    const val MAG_HISTORY_CARD = "mag_history_card"
    const val MAG_CLEAR_HISTORY_BTN = "mag_clear_history_btn"
    const val MAG_UNAVAILABLE_BANNER = "mag_unavailable_banner"

    const val SONAR_PRIMARY_CARD = "sonar_primary_card"
    const val SONAR_LIVE_DISTANCE = "sonar_live_distance"
    const val SONAR_SIGNATURE_BANNER = "sonar_signature_banner"
    const val SONAR_WAVEFORM_CANVAS = "sonar_waveform_canvas"
    const val SONAR_ECHOGRAM_CANVAS = "sonar_echogram_canvas"
    const val SONAR_ZERO_BTN = "sonar_zero_btn"
    const val SONAR_LOG_BTN = "sonar_log_btn"
    const val SONAR_MODE_STANDBY = "sonar_mode_standby"
    const val SONAR_MODE_ACTIVE_CHIRP = "sonar_mode_active_chirp"
    const val SONAR_MODE_PASSIVE_LISTEN = "sonar_mode_passive_listen"
    const val SONAR_SENSITIVITY_SLIDER = "sonar_sensitivity_slider"
    const val SONAR_PERMISSION_GATE = "sonar_permission_gate"
    const val SONAR_ROUTING_WARNING = "sonar_routing_warning"
    const val SONAR_HISTORY_CARD = "sonar_history_card"
    const val SONAR_CLEAR_HISTORY_BTN = "sonar_clear_history_btn"

    const val RF_SWEEP_BTN = "rf_sweep_btn"
    const val RF_SCANNING_INDICATOR = "rf_scanning_indicator"
    const val RF_THROTTLE_BANNER = "rf_throttle_banner"
    const val RF_PERMISSION_GATE = "rf_permission_gate"
    const val RF_SIGNAL_LIST = "rf_signal_list"
    const val RF_INTEL_INPUT = "rf_intel_input"
    const val RF_INTEL_SEARCH_BTN = "rf_intel_search_btn"
    const val RF_INTEL_RESULT_CARD = "rf_intel_result_card"

    const val LAN_SWEEP_CARD = "lan_sweep_card"
    const val LAN_SWEEP_BTN = "lan_sweep_btn"
    const val SWEEP_GUIDE_CARD = "sweep_guide_card"
    const val SWEEP_GUIDE_RESET_BTN = "sweep_guide_reset_btn"

    // -------------------------------------------------------------------------
    // Reports & PDF (reports_*, pdf_*)
    // -------------------------------------------------------------------------
    const val REPORTS_PRIVACY_SCORE = "reports_privacy_score"
    const val REPORTS_EXPORT_PDF_BTN = "reports_export_pdf_btn"
    const val REPORTS_ADD_MANUAL_BTN = "reports_add_manual_btn"
    const val REPORTS_EMPTY_STATE = "reports_empty_state"
    const val REPORTS_LOG_LIST = "reports_log_list"
    const val REPORTS_EDITOR_DIALOG = "reports_editor_dialog"
    const val REPORTS_EDITOR_TITLE_INPUT = "reports_editor_title_input"
    const val REPORTS_EDITOR_ROOM_INPUT = "reports_editor_room_input"
    const val REPORTS_EDITOR_NOTES_INPUT = "reports_editor_notes_input"
    const val REPORTS_EDITOR_SAVE_BTN = "reports_editor_save_btn"
    const val REPORTS_EDITOR_CANCEL_BTN = "reports_editor_cancel_btn"
    const val REPORTS_LOCATOR_INPUT = "reports_locator_input"
    const val REPORTS_LOCATOR_SEARCH_BTN = "reports_locator_search_btn"
    const val REPORTS_LOCATOR_RESULT = "reports_locator_result"

    const val PDF_EXPORT_DIALOG = "pdf_export_dialog"
    const val PDF_FACILITY_INPUT = "pdf_facility_input"
    const val PDF_PASSPHRASE_INPUT = "pdf_passphrase_input"
    const val PDF_UNENCRYPTED_SWITCH = "pdf_unencrypted_switch"
    const val PDF_CONFIRM_BTN = "pdf_confirm_btn"
    const val PDF_CANCEL_BTN = "pdf_cancel_btn"
    const val PDF_EXPORT_LOADING = "pdf_export_loading"
    const val PDF_EXPORT_READY = "pdf_export_ready"
    const val PDF_EXPORT_ERROR = "pdf_export_error"
    const val PDF_SHARE_BTN = "pdf_share_btn"
    const val PDF_DISMISS_BTN = "pdf_dismiss_btn"
    const val PDF_RETRY_BTN = "pdf_retry_btn"

    // -------------------------------------------------------------------------
    // Signatures (sig_*)
    // -------------------------------------------------------------------------
    const val SIG_SEARCH_INPUT = "sig_search_input"
    const val SIG_SEARCH_CLEAR = "sig_search_clear"
    const val SIG_MASTER_SWITCH = "sig_master_switch"
    const val SIG_SYNC_BADGE = "sig_sync_badge"
    const val SIG_SYNC_RETRY_BTN = "sig_sync_retry_btn"
    const val SIG_BULK_TOGGLE_BTN = "sig_bulk_toggle_btn"
    const val SIG_LIST = "sig_list"
    const val SIG_ADD_BTN = "sig_add_btn"
    const val SIG_EDITOR_DIALOG = "sig_editor_dialog"
    const val SIG_NAME_INPUT = "sig_name_input"
    const val SIG_APPEARANCE_INPUT = "sig_appearance_input"
    const val SIG_WIRELESS_INPUT = "sig_wireless_input"
    const val SIG_HOSTS_INPUT = "sig_hosts_input"
    const val SIG_SAVE_BTN = "sig_save_btn"
    const val SIG_CANCEL_BTN = "sig_cancel_btn"

    // -------------------------------------------------------------------------
    // Settings & Covert (settings_*, covert_*)
    // -------------------------------------------------------------------------
    const val SETTINGS_AUDIO_SWITCH = "settings_audio_switch"
    const val SETTINGS_HAPTIC_SWITCH = "settings_haptic_switch"
    const val SETTINGS_MAG_SLIDER = "settings_mag_slider"
    const val SETTINGS_ROOM_INPUT = "settings_room_input"
    const val SETTINGS_COVERT_DIM_SLIDER = "settings_covert_dim_slider"
    const val SETTINGS_COVERT_VEIL_BTN = "settings_covert_veil_btn"
    const val SETTINGS_GEMINI_KEY_CARD = "settings_gemini_key_card"
    const val SETTINGS_GEMINI_KEY_INPUT = "settings_gemini_key_input"
    const val SETTINGS_GEMINI_KEY_SAVE_BTN = "settings_gemini_key_save_btn"
    const val SETTINGS_GEMINI_KEY_CLEAR_BTN = "settings_gemini_key_clear_btn"
    const val SETTINGS_ACCOUNT_CARD = "settings_account_card"
    const val SETTINGS_SIGN_IN_BTN = "settings_sign_in_btn"
    const val SETTINGS_SIGN_OUT_BTN = "settings_sign_out_btn"
    const val SETTINGS_CLOUD_STATUS_TEXT = "settings_cloud_status_text"
    const val COVERT_BLACKOUT_VEIL = "covert_blackout_veil"

    // -------------------------------------------------------------------------
    // Confirm Dialogs (confirm_dialog_*)
    // -------------------------------------------------------------------------
    const val CONFIRM_DIALOG = "confirm_dialog"
    const val CONFIRM_DIALOG_TITLE = "confirm_dialog_title"
    const val CONFIRM_DIALOG_ACCEPT = "confirm_dialog_accept"
    const val CONFIRM_DIALOG_CANCEL = "confirm_dialog_cancel"

    // -------------------------------------------------------------------------
    // Onboarding (onboarding_*)
    // -------------------------------------------------------------------------
    const val ONBOARDING_SHEET = "onboarding_sheet"
    const val ONBOARDING_STEP_INDICATOR = "onboarding_step_indicator"
    const val ONBOARDING_NEXT_BTN = "onboarding_next_btn"
    const val ONBOARDING_PREV_BTN = "onboarding_prev_btn"
    const val ONBOARDING_SKIP_BTN = "onboarding_skip_btn"
    const val ONBOARDING_DONE_BTN = "onboarding_done_btn"
    const val ONBOARDING_PRESET_BTN = "onboarding_preset_btn"

    // -------------------------------------------------------------------------
    // Parameterized Tag Builders (Locale.US normalized)
    // -------------------------------------------------------------------------
    fun scannerMode(mode: String): String = "scanner_mode_${normalizeToken(mode)}"
    fun scannerZoom(label: String): String = "scanner_zoom_${label.trim().lowercase(Locale.US)}"
    fun scannerTargetLabel(index: Int): String = "scanner_target_label_$index"
    fun scannerAiTargetFilter(filter: String): String = "scanner_ai_target_filter_${normalizeToken(filter)}"
    fun scannerAiCadence(cadence: String): String = "scanner_ai_cadence_${normalizeToken(cadence)}"
    fun scannerAiModel(mode: String): String = "scanner_ai_model_${normalizeToken(mode)}"
    fun scannerAiBoxStyle(style: String): String = "scanner_ai_box_style_${normalizeToken(style)}"
    fun scannerAiLabelDensity(density: String): String = "scanner_ai_label_density_${normalizeToken(density)}"
    fun scannerAiMaxLabels(count: Int): String = "scanner_ai_max_labels_$count"

    fun sonarMode(mode: String): String = "sonar_mode_${normalizeToken(mode)}"
    fun rfSignalCard(id: String): String = "rf_signal_card_${id.trim()}"
    fun rfSignalLog(id: String): String = "rf_signal_log_${id.trim()}"

    fun reportsFilter(key: String): String = "reports_filter_${normalizeToken(key)}"
    fun reportsLogCard(id: String): String = "reports_log_card_${id.trim()}"
    fun reportsLogResolve(id: String): String = "reports_log_resolve_${id.trim()}"
    fun reportsLogEdit(id: String): String = "reports_log_edit_${id.trim()}"
    fun reportsLogDelete(id: String): String = "reports_log_delete_${id.trim()}"
    fun reportsEditorType(type: String): String = "reports_editor_type_${normalizeToken(type)}"
    fun reportsEditorThreat(level: String): String = "reports_editor_threat_${normalizeToken(level)}"
    fun reportsEditorStatus(status: String): String = "reports_editor_status_${normalizeToken(status)}"

    fun sigCategory(code: String): String = "sig_cat_${normalizeToken(code)}"
    fun sigCard(id: String): String = "sig_card_${id.trim()}"
    fun sigToggle(id: String): String = "sig_toggle_${id.trim()}"
    fun sigEdit(id: String): String = "sig_edit_${id.trim()}"
    fun sigDelete(id: String): String = "sig_delete_${id.trim()}"
    fun sigScanFor(id: String): String = "sig_scan_for_${id.trim()}"
    fun sigEditorCategory(code: String): String = "sig_editor_cat_${normalizeToken(code)}"
    fun sigEditorThreat(level: String): String = "sig_editor_threat_${normalizeToken(level)}"

    fun settingsTheme(mode: String): String = "settings_theme_${normalizeToken(mode)}"

    private val whitespaceOrHyphen = Regex("[\\s-]+")

    private fun normalizeToken(raw: String): String =
        raw.trim().lowercase(Locale.US).replace(whitespaceOrHyphen, "_")

    val allStaticTags: List<String> = listOf(
        // Shell & Navigation
        NAV_TAB_SCAN,
        NAV_TAB_SENSORS,
        NAV_TAB_REPORTS,
        NAV_TAB_SIGNATURES,
        TOP_BAR_ROOM_PILL,
        TOP_BAR_COVERT_TOGGLE,
        TOP_BAR_SETTINGS,
        TOP_BAR_GUIDE,
        TOP_BAR_BACK,
        STATUS_SNACKBAR,
        // Scanner
        SCANNER_VIEWPORT,
        SCANNER_PERMISSION_GATE,
        SCANNER_GRANT_PERMISSION_BTN,
        SCANNER_OPEN_SETTINGS_BTN,
        SCANNER_ERROR_CARD,
        SCANNER_RETRY_BTN,
        SCANNER_CAPTURE_LOADING,
        SCANNER_ROOM_PILL,
        SCANNER_LENS_TOGGLE,
        SCANNER_TORCH_TOGGLE,
        SCANNER_STROBE_TOGGLE,
        SCANNER_PAUSE_LIVE_TOGGLE,
        SCANNER_COVERT_VEIL_BTN,
        SCANNER_HUD_TELEMETRY_STRIP,
        SCANNER_IDENTIFY_BTN,
        SCANNER_SAVE_BTN,
        SCANNER_CLEAR_BTN,
        SCANNER_TUNING_BTN,
        SCANNER_TUNING_SHEET,
        SCANNER_TARGET_SHEET,
        SCANNER_TARGET_SAVE_BTN,
        SCANNER_IR_SLIDER,
        SCANNER_GLINT_SLIDER,
        SCANNER_AI_LIVE_SWITCH,
        SCANNER_AI_CONFIDENCE_SLIDER,
        SCANNER_AI_WINDOW_SLIDER,
        SCANNER_AI_STICKY_SWITCH,
        SCANNER_AI_BOX_OPACITY_SLIDER,
        SCANNER_AI_DB_MATCH_SWITCH,
        SCANNER_AI_RESET_DEFAULTS_BTN,
        SCANNER_GLINT_STROBE_HINT,
        SCANNER_VISION_BACKEND_PILL,
        // Sensors
        SENSORS_TAB_MAGNETIC,
        SENSORS_TAB_PROXIMITY,
        SENSORS_TAB_WIRELESS,
        MAG_LIVE_VALUE,
        MAG_DELTA_VALUE,
        MAG_SIGNATURE_BANNER,
        MAG_WAVEFORM_CANVAS,
        MAG_TREND_BADGE,
        MAG_ZERO_BTN,
        MAG_RESET_PEAK_BTN,
        MAG_LOG_BTN,
        MAG_HISTORY_CARD,
        MAG_CLEAR_HISTORY_BTN,
        MAG_UNAVAILABLE_BANNER,
        SONAR_PRIMARY_CARD,
        SONAR_LIVE_DISTANCE,
        SONAR_SIGNATURE_BANNER,
        SONAR_WAVEFORM_CANVAS,
        SONAR_ECHOGRAM_CANVAS,
        SONAR_ZERO_BTN,
        SONAR_LOG_BTN,
        SONAR_MODE_STANDBY,
        SONAR_MODE_ACTIVE_CHIRP,
        SONAR_MODE_PASSIVE_LISTEN,
        SONAR_SENSITIVITY_SLIDER,
        SONAR_PERMISSION_GATE,
        SONAR_ROUTING_WARNING,
        SONAR_HISTORY_CARD,
        SONAR_CLEAR_HISTORY_BTN,
        RF_SWEEP_BTN,
        RF_SCANNING_INDICATOR,
        RF_THROTTLE_BANNER,
        RF_PERMISSION_GATE,
        RF_SIGNAL_LIST,
        RF_INTEL_INPUT,
        RF_INTEL_SEARCH_BTN,
        RF_INTEL_RESULT_CARD,
        LAN_SWEEP_CARD,
        LAN_SWEEP_BTN,
        SWEEP_GUIDE_CARD,
        SWEEP_GUIDE_RESET_BTN,
        // Reports & PDF
        REPORTS_PRIVACY_SCORE,
        REPORTS_EXPORT_PDF_BTN,
        REPORTS_ADD_MANUAL_BTN,
        REPORTS_EMPTY_STATE,
        REPORTS_LOG_LIST,
        REPORTS_EDITOR_DIALOG,
        REPORTS_EDITOR_TITLE_INPUT,
        REPORTS_EDITOR_ROOM_INPUT,
        REPORTS_EDITOR_NOTES_INPUT,
        REPORTS_EDITOR_SAVE_BTN,
        REPORTS_EDITOR_CANCEL_BTN,
        REPORTS_LOCATOR_INPUT,
        REPORTS_LOCATOR_SEARCH_BTN,
        REPORTS_LOCATOR_RESULT,
        PDF_EXPORT_DIALOG,
        PDF_FACILITY_INPUT,
        PDF_PASSPHRASE_INPUT,
        PDF_UNENCRYPTED_SWITCH,
        PDF_CONFIRM_BTN,
        PDF_CANCEL_BTN,
        PDF_EXPORT_LOADING,
        PDF_EXPORT_READY,
        PDF_EXPORT_ERROR,
        PDF_SHARE_BTN,
        PDF_DISMISS_BTN,
        PDF_RETRY_BTN,
        // Signatures
        SIG_SEARCH_INPUT,
        SIG_SEARCH_CLEAR,
        SIG_MASTER_SWITCH,
        SIG_SYNC_BADGE,
        SIG_SYNC_RETRY_BTN,
        SIG_BULK_TOGGLE_BTN,
        SIG_LIST,
        SIG_ADD_BTN,
        SIG_EDITOR_DIALOG,
        SIG_NAME_INPUT,
        SIG_APPEARANCE_INPUT,
        SIG_WIRELESS_INPUT,
        SIG_HOSTS_INPUT,
        SIG_SAVE_BTN,
        SIG_CANCEL_BTN,
        // Settings & Covert
        SETTINGS_AUDIO_SWITCH,
        SETTINGS_HAPTIC_SWITCH,
        SETTINGS_MAG_SLIDER,
        SETTINGS_ROOM_INPUT,
        SETTINGS_COVERT_DIM_SLIDER,
        SETTINGS_COVERT_VEIL_BTN,
        SETTINGS_GEMINI_KEY_CARD,
        SETTINGS_GEMINI_KEY_INPUT,
        SETTINGS_GEMINI_KEY_SAVE_BTN,
        SETTINGS_GEMINI_KEY_CLEAR_BTN,
        SETTINGS_ACCOUNT_CARD,
        SETTINGS_SIGN_IN_BTN,
        SETTINGS_SIGN_OUT_BTN,
        SETTINGS_CLOUD_STATUS_TEXT,
        COVERT_BLACKOUT_VEIL,
        // Confirm Dialogs
        CONFIRM_DIALOG,
        CONFIRM_DIALOG_TITLE,
        CONFIRM_DIALOG_ACCEPT,
        CONFIRM_DIALOG_CANCEL,
        // Onboarding
        ONBOARDING_SHEET,
        ONBOARDING_STEP_INDICATOR,
        ONBOARDING_NEXT_BTN,
        ONBOARDING_PREV_BTN,
        ONBOARDING_SKIP_BTN,
        ONBOARDING_DONE_BTN,
        ONBOARDING_PRESET_BTN
    )
}
