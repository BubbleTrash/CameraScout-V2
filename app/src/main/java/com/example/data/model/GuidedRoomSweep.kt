package com.example.data.model

/**
 * Environment presets for step-by-step physical and electronic room sweep checklists.
 */
enum class SweepEnvironmentPreset(val label: String, val subtitle: String) {
    HOTEL_AIRBNB("Hotel / Airbnb", "Bedroom, outlets, fixtures & mirrors"),
    RENTAL_CAR("Rental Car", "OBD-II, cabin trim, visor & GPS trackers"),
    CONFERENCE_OFFICE("Office / Conf", "Ceiling domes, phones, vents & clocks"),
    BATHROOM_CHANGING("Bathroom / Dressing", "Mirrors, vents, hooks & GFCI outlets")
}

/**
 * Individual inspection checkpoint within a [SweepEnvironmentPreset] room sweep workflow.
 */
data class SweepCheckpoint(
    val id: String,
    val title: String,
    val targetHint: String,
    val recommendedTool: String,
    val isCleared: Boolean = false
)

/**
 * Curated field-accurate sweep checklists covering the highest-probability covert camera,
 * microphone, and GPS/BLE tracker concealment sites for each environment preset.
 */
object GuidedRoomSweepCatalog {

    private val checkpointsByPreset: Map<SweepEnvironmentPreset, List<SweepCheckpoint>> = mapOf(
        SweepEnvironmentPreset.HOTEL_AIRBNB to listOf(
            SweepCheckpoint(
                id = "hotel_smoke_detector",
                title = "Smoke Detectors & Ceiling Sprinklers",
                targetHint = "Scan central bezels, fake status LEDs, and side louvers in dim lighting for circular lens glints or 940nm IR.",
                recommendedTool = "Optical Glint + IR"
            ),
            SweepCheckpoint(
                id = "hotel_outlets_chargers",
                title = "Wall Outlets, USB Chargers & Nightlights",
                targetHint = "Sweep bedside USB adapters, plug-in nightlights, and outlet faceplates for elevated EMF flux and dark micro-apertures.",
                recommendedTool = "EMF / Magnetometer"
            ),
            SweepCheckpoint(
                id = "hotel_clock_tv",
                title = "Alarm Clock, TV Bezel & Streaming Box",
                targetHint = "Inspect smoked-acrylic clock displays, TV IR receivers, and set-top boxes angled toward the bed.",
                recommendedTool = "Optical Glint + IR"
            ),
            SweepCheckpoint(
                id = "hotel_mirrors_frames",
                title = "Wall Mirrors & Picture Frames",
                targetHint = "Run the fingernail reflection-gap check on mirrors and probe top/side frame trim for recessed pinholes or cavities.",
                recommendedTool = "Proximity / Sonar"
            ),
            SweepCheckpoint(
                id = "hotel_thermostat_vents",
                title = "Thermostat, HVAC Vents & Desk Lamps",
                targetHint = "Check louvered air grilles, wall thermostats, and lamp finials aimed at sleeping or changing areas.",
                recommendedTool = "AI Vision HUD"
            ),
            SweepCheckpoint(
                id = "hotel_wifi_lan_audit",
                title = "Wi-Fi Spectrum & Local Subnet Audit",
                targetHint = "Run RF + LAN subnet sweep to flag hidden SSIDs, camera MAC OUIs, and active RTSP / ONVIF camera streams.",
                recommendedTool = "RF / LAN Scanner"
            ),
            SweepCheckpoint(
                id = "hotel_hooks_decor",
                title = "Coat Hooks, Tissue Boxes & Shelving",
                targetHint = "Inspect plastic wall hooks, clock radios, and shelf ornaments for concealed lenses or magnetic mounts.",
                recommendedTool = "EMF / Magnetometer"
            )
        ),
        SweepEnvironmentPreset.RENTAL_CAR to listOf(
            SweepCheckpoint(
                id = "car_obd_under_dash",
                title = "OBD-II Port & Under-Dash Loom",
                targetHint = "Inspect beneath the steering column for pass-through OBD-II GPS dongles or spliced power taps.",
                recommendedTool = "EMF / Magnetometer"
            ),
            SweepCheckpoint(
                id = "car_mirror_visor",
                title = "Rearview Mirror, Visors & Dashcam Mount",
                targetHint = "Check rearview mirror housing, sun-visor clips, and windshield transponders for cabin-facing pinhole lenses.",
                recommendedTool = "Optical Glint + IR"
            ),
            SweepCheckpoint(
                id = "car_ble_trackers",
                title = "Cabin BLE Tracker & RF Sweep",
                targetHint = "Scan for concealed Apple AirTag (0x004C), Tile (0xFEED), Samsung SmartTag (0xFD5A), or Google FMDN beacons.",
                recommendedTool = "RF / LAN Scanner"
            ),
            SweepCheckpoint(
                id = "car_dome_console",
                title = "Overhead Dome Light & Center Console",
                targetHint = "Sweep map-light grilles, USB charging bays, and glovebox cavities for covert audio bugs or micro-cameras.",
                recommendedTool = "EMF / Magnetometer"
            ),
            SweepCheckpoint(
                id = "car_seats_trunk",
                title = "Under Seats, Headrests & Spare Tire Well",
                targetHint = "Probe seat rails, rear deck speaker grilles, and trunk floor liners for ferromagnetic GPS hide-boxes.",
                recommendedTool = "EMF / Magnetometer"
            ),
            SweepCheckpoint(
                id = "car_wheel_bumper",
                title = "Wheel Wells & Rear Bumper Cavity",
                targetHint = "Sweep inner fender lips and rear bumper beams for weatherproof magnetic tracking pucks.",
                recommendedTool = "EMF / Magnetometer"
            )
        ),
        SweepEnvironmentPreset.CONFERENCE_OFFICE to listOf(
            SweepCheckpoint(
                id = "office_ceiling_domes",
                title = "Ceiling Domes, PIR Sensors & Drop Tiles",
                targetHint = "Inspect motion-sensor domes, smoke detectors, and ceiling tile seams for downward pinhole apertures or IR glow.",
                recommendedTool = "Optical Glint + IR"
            ),
            SweepCheckpoint(
                id = "office_conference_phone",
                title = "Conference Phone & Table Power Wells",
                targetHint = "Sweep center-table VoIP spider phones, HDMI grommets, and under-table cable trays for active listening circuitry.",
                recommendedTool = "EMF / Magnetometer"
            ),
            SweepCheckpoint(
                id = "office_displays_clocks",
                title = "Monitors, Soundbars & Wall Clocks",
                targetHint = "Inspect presentation soundbars, room-booking panels, and wall clock faces for unauthorized optical lenses.",
                recommendedTool = "AI Vision HUD"
            ),
            SweepCheckpoint(
                id = "office_vents_thermostat",
                title = "HVAC Diffusers & Wall Control Boxes",
                targetHint = "Scan air vents and thermostats positioned with direct line-of-sight to whiteboards or briefing seats.",
                recommendedTool = "Optical Glint + IR"
            ),
            SweepCheckpoint(
                id = "office_lan_rf_audit",
                title = "Office Wi-Fi, BLE & Subnet Audit",
                targetHint = "Scan for rogue access points, close-range BLE audio relays, and unauthorized RTSP / ONVIF camera endpoints.",
                recommendedTool = "RF / LAN Scanner"
            ),
            SweepCheckpoint(
                id = "office_power_strips",
                title = "Power Strips, USB Hubs & Desk Fixtures",
                targetHint = "Probe surge protectors, desktop chargers, and bookshelf items for abnormal AC/DC switching ripple.",
                recommendedTool = "EMF / Magnetometer"
            )
        ),
        SweepEnvironmentPreset.BATHROOM_CHANGING to listOf(
            SweepCheckpoint(
                id = "bath_mirror_surface",
                title = "Vanity / Fitting-Room Mirror Surface",
                targetHint = "Perform fingernail reflection-gap check and sweep frame seams for behind-mirror voids or sudden lux drops.",
                recommendedTool = "Proximity / Sonar"
            ),
            SweepCheckpoint(
                id = "bath_exhaust_lights",
                title = "Ceiling Exhaust Fan & Recessed Lights",
                targetHint = "Dim room lighting and sweep exhaust louvers and recessed downlight trim rings for IR emitters or specular glints.",
                recommendedTool = "Optical Glint + IR"
            ),
            SweepCheckpoint(
                id = "bath_hooks_hangers",
                title = "Coat Hooks, Towel Bars & Door Stops",
                targetHint = "Inspect upper lips of plastic/metal wall hooks and mounting screws for tiny circular camera pinholes.",
                recommendedTool = "Optical Glint + IR"
            ),
            SweepCheckpoint(
                id = "bath_gfci_outlets",
                title = "GFCI Outlets, Shaver Ports & Nightlights",
                targetHint = "Sweep wall receptacles, plug-in air fresheners, and countertop chargers for anomalous magnetic field spikes.",
                recommendedTool = "EMF / Magnetometer"
            ),
            SweepCheckpoint(
                id = "bath_shower_dispensers",
                title = "Shower Fixtures, Dispensers & Corners",
                targetHint = "Inspect mounted soap dispensers, vent trim, and ceiling corners using live AI concealment recognition.",
                recommendedTool = "AI Vision HUD"
            ),
            SweepCheckpoint(
                id = "bath_rf_ble_proximity",
                title = "Close-Range RF & BLE Signal Check",
                targetHint = "Check for unusually strong (>= -55 dBm) camera OUI Wi-Fi or hidden BLE transmitters behind partition walls.",
                recommendedTool = "RF / LAN Scanner"
            )
        )
    )

    /** Returns the ordered checklist checkpoints for [preset]. */
    fun checkpointsFor(preset: SweepEnvironmentPreset): List<SweepCheckpoint> =
        checkpointsByPreset[preset].orEmpty()
}

/**
 * Immutable state container tracking selected sweep environment preset and cleared checkpoint IDs
 * per preset, preserving progress independently as the user switches environments.
 */
data class GuidedSweepState(
    val selectedPreset: SweepEnvironmentPreset = SweepEnvironmentPreset.HOTEL_AIRBNB,
    val clearedIdsByPreset: Map<SweepEnvironmentPreset, Set<String>> = emptyMap()
) {
    /** Returns the active preset's checkpoints with [SweepCheckpoint.isCleared] hydrated. */
    fun activeCheckpoints(): List<SweepCheckpoint> {
        val clearedSet = clearedIdsByPreset[selectedPreset].orEmpty()
        return GuidedRoomSweepCatalog.checkpointsFor(selectedPreset).map { checkpoint ->
            checkpoint.copy(isCleared = checkpoint.id in clearedSet)
        }
    }

    /** Number of valid checkpoints cleared in the currently selected preset. */
    val clearedCount: Int
        get() {
            val clearedSet = clearedIdsByPreset[selectedPreset].orEmpty()
            if (clearedSet.isEmpty()) return 0
            return GuidedRoomSweepCatalog.checkpointsFor(selectedPreset)
                .count { it.id in clearedSet }
        }

    /** Total number of checkpoints in the currently selected preset. */
    val totalCount: Int
        get() = GuidedRoomSweepCatalog.checkpointsFor(selectedPreset).size

    /** Normalized completion fraction in `0f..1f` for the currently selected preset. */
    val progressFraction: Float
        get() {
            val total = totalCount
            if (total <= 0) return 0f
            return (clearedCount.toFloat() / total.toFloat()).coerceIn(0f, 1f)
        }

    /** `true` when every checkpoint in the currently selected preset has been cleared. */
    val isPresetComplete: Boolean
        get() = totalCount > 0 && clearedCount >= totalCount

    /** Switches the active environment preset while retaining cleared progress for all presets. */
    fun selectPreset(preset: SweepEnvironmentPreset): GuidedSweepState =
        if (preset == selectedPreset) this else copy(selectedPreset = preset)

    /**
     * Toggles cleared status for [id] within [selectedPreset]. Unknown IDs not belonging to the
     * active preset are safely ignored.
     */
    fun toggleCheckpoint(id: String): GuidedSweepState {
        val validIds = GuidedRoomSweepCatalog.checkpointsFor(selectedPreset)
        if (validIds.none { it.id == id }) return this

        val currentCleared = clearedIdsByPreset[selectedPreset].orEmpty()
        val updatedSet = if (id in currentCleared) {
            currentCleared - id
        } else {
            currentCleared + id
        }
        val updatedMap = if (updatedSet.isEmpty()) {
            clearedIdsByPreset - selectedPreset
        } else {
            clearedIdsByPreset + (selectedPreset to updatedSet)
        }
        return copy(clearedIdsByPreset = updatedMap)
    }

    /** Clears all checked progress for [selectedPreset] without affecting other presets. */
    fun resetCurrentPreset(): GuidedSweepState =
        if (selectedPreset !in clearedIdsByPreset) {
            this
        } else {
            copy(clearedIdsByPreset = clearedIdsByPreset - selectedPreset)
        }
}
