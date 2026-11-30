package com.example

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.CameraEnhance
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.credentials.CredentialManager
import androidx.lifecycle.ViewModelProvider.AndroidViewModelFactory.Companion.APPLICATION_KEY
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.local.DeviceSignatureRepository
import com.example.data.network.NetworkReconnectMonitor
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.data.repository.CustomDeviceSignatureCloudRepository
import com.example.data.repository.ScanLogRepository
import com.example.data.sensors.DeviceTelemetryManager
import com.example.ui.screens.AiObjectDetectionCameraScreen
import com.example.ui.screens.AuthScreen
import com.example.ui.screens.CovertSettingsScreen
import com.example.ui.screens.DeviceSignatureDatabaseScreen
import com.example.ui.screens.FirstScanOnboardingOverlay
import com.example.ui.screens.MultiSensorRadarScreen
import com.example.ui.screens.OpticalScannerScreen
import com.example.ui.screens.PrivacyDashboardScreen
import com.example.ui.screens.signOutUser
import com.example.ui.theme.CameraScoutTheme
import com.example.ui.viewmodel.CameraScoutViewModel
import com.example.util.configureAppCheck
import com.google.firebase.Firebase
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.auth
import com.google.firebase.firestore.FirebaseFirestore

enum class MainDestination(val label: String, val icon: ImageVector, val tag: String) {
    OPTICAL_SCANNER("Scanner", Icons.Default.CameraEnhance, "nav_optical_scanner"),
    SENSOR_RADAR("RF & EM", Icons.Default.Radar, "nav_sensor_radar"),
    DEVICE_DATABASE("Device DB", Icons.Default.Memory, "nav_device_database"),
    PRIVACY_DASHBOARD("Reports", Icons.Default.Security, "nav_privacy_dashboard"),
    COVERT_SETTINGS("Settings", Icons.Default.Tune, "nav_covert_settings")
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // STEP 1: Mandatory App Check configuration with launch intent before any UI or Firebase calls
        configureAppCheck(this, intent)

        enableEdgeToEdge()

        setContent {
            AppRoot()
        }
    }
}

@Composable
fun AppRoot() {
    val context = LocalContext.current
    val preferencesRepo = remember { PreferencesRepository(context.applicationContext) }
    val prefs by preferencesRepo.preferencesFlow.collectAsStateWithLifecycle(
        initialValue = com.example.data.preferences.UserPreferences(hasCompletedOnboarding = true)
    )

    var currentUser by remember { mutableStateOf(Firebase.auth.currentUser) }

    DisposableEffect(Unit) {
        val listener = FirebaseAuth.AuthStateListener { auth ->
            currentUser = auth.currentUser
        }
        Firebase.auth.addAuthStateListener(listener)
        onDispose {
            Firebase.auth.removeAuthStateListener(listener)
        }
    }

    CameraScoutTheme(themeMode = prefs.themeMode) {
        val user = currentUser
        if (user == null) {
            AuthScreen(
                onAuthSuccess = { currentUser = Firebase.auth.currentUser }
            )
        } else {
            val uid = user.uid
            val email = user.email ?: "Authenticated Inspector"
            key(uid) {
                CameraScoutAuthenticatedApp(
                    currentUserId = uid,
                    userEmail = email
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScoutAuthenticatedApp(
    currentUserId: String,
    userEmail: String
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember { CredentialManager.create(context) }

    val viewModel: CameraScoutViewModel = viewModel(
        key = currentUserId,
        factory = viewModelFactory {
            initializer {
                val app = checkNotNull(this[APPLICATION_KEY]) {
                    "APPLICATION_KEY missing from CreationExtras"
                }
                val databaseId = app.getString(R.string.firestore_database_id)
                val db = FirebaseFirestore.getInstance(databaseId)
                val signatureDb = CameraScoutSignatureDatabase.getInstance(app)
                CameraScoutViewModel(
                    repository = ScanLogRepository(db),
                    preferencesRepository = PreferencesRepository(app),
                    telemetryManager = DeviceTelemetryManager(app),
                    aiService = AiObjectRecognitionService(),
                    signatureRepository = DeviceSignatureRepository(signatureDb.deviceSignatureDao()),
                    currentUserId = currentUserId,
                    customSignatureCloudRepository = CustomDeviceSignatureCloudRepository(db),
                    networkReconnectSource = NetworkReconnectMonitor(app)
                )
            }
        }
    )

    val preferences by viewModel.preferences.collectAsStateWithLifecycle()
    val manualOnboardingTrigger by viewModel.manualOnboardingTrigger.collectAsStateWithLifecycle()
    val logsState by viewModel.logsState.collectAsStateWithLifecycle()
    val sensorTelemetry by viewModel.sensorTelemetry.collectAsStateWithLifecycle()
    val probeOffsetUt by viewModel.probeOffsetUt.collectAsStateWithLifecycle()
    val useFrontCamera by viewModel.useFrontCamera.collectAsStateWithLifecycle()
    val filterMode by viewModel.filterMode.collectAsStateWithLifecycle()
    val cameraZoomRatio by viewModel.cameraZoomRatio.collectAsStateWithLifecycle()
    val maxSupportedZoomRatio by viewModel.maxSupportedZoomRatio.collectAsStateWithLifecycle()
    val flashlightTorchEnabled by viewModel.flashlightTorchEnabled.collectAsStateWithLifecycle()
    val strobeReflectionPulse by viewModel.strobeReflectionPulse.collectAsStateWithLifecycle()
    val opticalHotspots by viewModel.opticalHotspots.collectAsStateWithLifecycle()
    val aiScanState by viewModel.aiScanState.collectAsStateWithLifecycle()
    val isAiCameraWindowOpen by viewModel.isAiCameraWindowOpen.collectAsStateWithLifecycle()
    val aiDetectorSettings by viewModel.aiDetectorSettings.collectAsStateWithLifecycle()
    val liveCombinedAiObjects by viewModel.liveCombinedAiObjects.collectAsStateWithLifecycle()
    val allDeviceSignatures by viewModel.allDeviceSignatures.collectAsStateWithLifecycle()
    val activeDeviceSignatures by viewModel.activeDeviceSignatures.collectAsStateWithLifecycle()
    val signatureCloudSyncState by viewModel.signatureCloudSyncState.collectAsStateWithLifecycle()
    val lastAiLatencyMs by viewModel.lastAiLatencyMs.collectAsStateWithLifecycle()
    val aiCompletedScansCount by viewModel.aiCompletedScansCount.collectAsStateWithLifecycle()
    val isStaticScenePaused by viewModel.isStaticScenePaused.collectAsStateWithLifecycle()
    val searchGroundingState by viewModel.searchGroundingState.collectAsStateWithLifecycle()
    val mapsGroundingState by viewModel.mapsGroundingState.collectAsStateWithLifecycle()
    val pdfExportState by viewModel.pdfExportState.collectAsStateWithLifecycle()
    val wirelessSignals by viewModel.wirelessSignals.collectAsStateWithLifecycle()
    val isScanningNetworks by viewModel.isScanningNetworks.collectAsStateWithLifecycle()
    val magneticAnomalyEvents by viewModel.magneticAnomalyEvents.collectAsStateWithLifecycle()
    val proximityDetectionState by viewModel.proximityDetectionState.collectAsStateWithLifecycle()
    val proximityAnomalyEvents by viewModel.proximityAnomalyEvents.collectAsStateWithLifecycle()
    val sensorRadarSelectedTab by viewModel.sensorRadarSelectedTab.collectAsStateWithLifecycle()
    val statusBannerMessage by viewModel.statusBannerMessage.collectAsStateWithLifecycle()

    var currentDestination by rememberSaveable { mutableStateOf(MainDestination.OPTICAL_SCANNER) }
    val showOnboardingOverlay = !preferences.hasCompletedOnboarding || manualOnboardingTrigger

    if (showOnboardingOverlay) {
        BackHandler {
            viewModel.completeOnboardingOverlay()
        }
    } else if (isAiCameraWindowOpen) {
        BackHandler {
            viewModel.closeAiCameraWindow()
        }
    } else if (currentDestination != MainDestination.OPTICAL_SCANNER) {
        BackHandler {
            currentDestination = MainDestination.OPTICAL_SCANNER
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val isExpandedScreen = maxWidth >= 600.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            topBar = {
                TopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.secondary)
                            )
                            Text(
                                text = "CAMERASCOUT",
                                style = MaterialTheme.typography.titleMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(
                                text = "• ${preferences.defaultRoomName.uppercase()}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f, fill = false)
                            )
                        }
                    },
                    actions = {
                        // Reopen First-Scan Onboarding Guide Button
                        IconButton(
                            onClick = { viewModel.openOnboardingOverlay() },
                            modifier = Modifier.testTag("open_onboarding_guide_button")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                                contentDescription = "Open First Scan Field Guide",
                                tint = MaterialTheme.colorScheme.primary
                            )
                        }

                        // Quick Covert Night Mode Toggle in Top Bar
                        IconButton(
                            onClick = {
                                val nextMode = if (preferences.themeMode == ThemeMode.COVERT_STEALTH) {
                                    ThemeMode.TACTICAL_DARK
                                } else {
                                    ThemeMode.COVERT_STEALTH
                                }
                                viewModel.setThemeMode(nextMode)
                            },
                            modifier = Modifier.testTag("quick_covert_mode_toggle")
                        ) {
                            Icon(
                                imageVector = Icons.Default.NightlightRound,
                                contentDescription = "Toggle Covert Nighttime Mode",
                                tint = if (preferences.themeMode == ThemeMode.COVERT_STEALTH) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                }
                            )
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background,
                        titleContentColor = MaterialTheme.colorScheme.onBackground
                    )
                )
            },
            bottomBar = {
                if (!isExpandedScreen) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        MainDestination.entries.forEach { dest ->
                            NavigationBarItem(
                                selected = currentDestination == dest,
                                onClick = {
                                    if (dest != MainDestination.OPTICAL_SCANNER) {
                                        viewModel.closeAiCameraWindow()
                                    }
                                    currentDestination = dest
                                },
                                icon = {
                                    Icon(
                                        imageVector = dest.icon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = {
                                    Text(
                                        text = dest.label,
                                        style = MaterialTheme.typography.labelSmall,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(dest.tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (isExpandedScreen) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        MainDestination.entries.forEach { dest ->
                            NavigationRailItem(
                                selected = currentDestination == dest,
                                onClick = {
                                    if (dest != MainDestination.OPTICAL_SCANNER) {
                                        viewModel.closeAiCameraWindow()
                                    }
                                    currentDestination = dest
                                },
                                icon = {
                                    Icon(
                                        imageVector = dest.icon,
                                        contentDescription = dest.label
                                    )
                                },
                                label = {
                                    Text(
                                        text = dest.label,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                modifier = Modifier.testTag(dest.tag)
                            )
                        }
                    }
                }

                Column(modifier = Modifier.weight(1f)) {
                    // Status Toast Banner
                    AnimatedVisibility(visible = statusBannerMessage != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .clickable { viewModel.dismissBanner() }
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 8.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = statusBannerMessage ?: "",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "OK",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    }

                    when (currentDestination) {
                        MainDestination.OPTICAL_SCANNER -> {
                            if (isAiCameraWindowOpen) {
                                AiObjectDetectionCameraScreen(
                                    useFrontCamera = useFrontCamera,
                                    cameraZoomRatio = cameraZoomRatio,
                                    maxZoomRatio = maxSupportedZoomRatio,
                                    flashlightTorchEnabled = flashlightTorchEnabled,
                                    defaultRoomName = preferences.defaultRoomName,
                                    currentMagneticUt = sensorTelemetry.magnitudeUt + probeOffsetUt,
                                    irSensitivity = preferences.irSensitivity,
                                    glintThreshold = preferences.glintThreshold,
                                    opticalHotspots = opticalHotspots,
                                    activeSignaturesCount = activeDeviceSignatures.size,
                                    aiScanState = aiScanState,
                                    isStaticScenePaused = isStaticScenePaused,
                                    liveObjects = liveCombinedAiObjects,
                                    settings = aiDetectorSettings,
                                    lastAiLatencyMs = lastAiLatencyMs,
                                    completedScansCount = aiCompletedScansCount,
                                    onCloseWindow = viewModel::closeAiCameraWindow,
                                    onToggleCameraLens = viewModel::toggleCameraLens,
                                    onSetCameraZoomRatio = viewModel::setCameraZoomRatio,
                                    onMaxZoomRatioDetected = viewModel::updateHardwareMaxZoomRatio,
                                    onToggleTorch = viewModel::toggleFlashlightTorch,
                                    onUpdateSettings = viewModel::updateAiDetectorSettings,
                                    onResetSettings = viewModel::resetAiDetectorSettings,
                                    onClearActiveWindows = viewModel::clearAiScanState,
                                    onHotspotsDetected = viewModel::updateOpticalHotspots,
                                    onUpdateMlKitTrackedObjects = viewModel::updateMlKitTrackedObjects,
                                    onTriggerAiFrameAnalysis = { bmp, room, isContinuous ->
                                        viewModel.runAiFrameObjectRecognition(
                                            bitmap = bmp,
                                            roomLocation = room,
                                            isContinuousBackground = isContinuous
                                        )
                                    },
                                    onLogDetectedObject = { device ->
                                        viewModel.logDetectionToCloud(
                                            title = "AI Vision: ${device.objectName}",
                                            detectionType = "AI_OBJECT",
                                            threatLevel = device.threatLevel,
                                            sensorSummary = "Shape: ${device.shapeProfile} | Sig: ${device.electronicSignature} | Conf: ${device.confidence}%",
                                            aiAnalysis = "${device.explanation} Mitigation: ${device.mitigationStep}",
                                            confidenceScore = device.confidence.toLong(),
                                            notes = "Logged from Real-Time AI Object Detection Camera Window"
                                        )
                                    }
                                )
                            } else {
                                OpticalScannerScreen(
                                    useFrontCamera = useFrontCamera,
                                    filterMode = filterMode,
                                    cameraZoomRatio = cameraZoomRatio,
                                    maxZoomRatio = maxSupportedZoomRatio,
                                    flashlightTorchEnabled = flashlightTorchEnabled,
                                    strobeReflectionPulse = strobeReflectionPulse,
                                    irSensitivity = preferences.irSensitivity,
                                    glintThreshold = preferences.glintThreshold,
                                    opticalHotspots = opticalHotspots,
                                    liveOmniObjects = liveCombinedAiObjects,
                                    aiDetectorSettings = aiDetectorSettings,
                                    activeSignaturesCount = activeDeviceSignatures.size,
                                    aiScanState = aiScanState,
                                    isStaticScenePaused = isStaticScenePaused,
                                    defaultRoomName = preferences.defaultRoomName,
                                    currentMagneticUt = sensorTelemetry.magnitudeUt + probeOffsetUt,
                                    electronicSignatureSummary = sensorTelemetry.signatureType.label,
                                    activeRfSignalsCount = wirelessSignals.size,
                                    proximityState = proximityDetectionState,
                                    onToggleCameraLens = viewModel::toggleCameraLens,
                                    onSelectFilterMode = viewModel::setScannerFilterMode,
                                    onSetCameraZoomRatio = viewModel::setCameraZoomRatio,
                                    onMaxZoomRatioDetected = viewModel::updateHardwareMaxZoomRatio,
                                    onOpenAiCameraWindow = viewModel::openAiCameraWindow,
                                    onOpenDeviceDatabase = { currentDestination = MainDestination.DEVICE_DATABASE },
                                    onOpenSensorRadar = {
                                        viewModel.selectSensorRadarTab(0)
                                        currentDestination = MainDestination.SENSOR_RADAR
                                    },
                                    onOpenProximitySonar = {
                                        viewModel.selectSensorRadarTab(1)
                                        currentDestination = MainDestination.SENSOR_RADAR
                                    },
                                    onChangeRoomName = viewModel::setDefaultRoomName,
                                    onToggleTorch = viewModel::toggleFlashlightTorch,
                                    onToggleStrobePulse = viewModel::toggleStrobePulse,
                                    onIrSensitivityChanged = viewModel::setIrSensitivity,
                                    onGlintThresholdChanged = viewModel::setGlintThreshold,
                                    onUpdateAiSettings = viewModel::updateAiDetectorSettings,
                                    onHotspotsDetected = viewModel::updateOpticalHotspots,
                                    onUpdateShapeProfileTracks = viewModel::updateMlKitTrackedObjects,
                                    onRunAiRecognition = { bmp, room, isContinuous ->
                                        viewModel.runAiFrameObjectRecognition(bmp, room, isContinuous)
                                    },
                                    onClearAiState = viewModel::clearAiScanState,
                                    onLogOpticalDetection = { title, detType, threat, summary, notes ->
                                        viewModel.logDetectionToCloud(
                                            title = title,
                                            detectionType = detType,
                                            threatLevel = threat,
                                            sensorSummary = summary,
                                            aiAnalysis = "Rear-Camera Multi-Signature Omni-Detector Verification",
                                            notes = notes
                                        )
                                    }
                                )
                            }
                        }
                        MainDestination.SENSOR_RADAR -> {
                            MultiSensorRadarScreen(
                                sensorSnapshot = sensorTelemetry,
                                probeOffsetUt = probeOffsetUt,
                                magneticThresholdUt = preferences.magneticAlertThresholdUt,
                                wirelessSignals = wirelessSignals,
                                isScanningNetworks = isScanningNetworks,
                                searchGroundingState = searchGroundingState,
                                defaultRoomName = preferences.defaultRoomName,
                                magneticAnomalyEvents = magneticAnomalyEvents,
                                proximityDetectionState = proximityDetectionState,
                                proximityAnomalyEvents = proximityAnomalyEvents,
                                selectedTab = sensorRadarSelectedTab,
                                onSelectTab = viewModel::selectSensorRadarTab,
                                onProbeOffsetChanged = viewModel::setProbeOffsetUt,
                                onCalibrateBaseline = viewModel::calibrateMagnetometerBaseline,
                                onResetPeakHold = viewModel::resetMagnetometerPeakHold,
                                onClearAnomalyHistory = viewModel::clearMagneticAnomalyHistory,
                                onProximityModuleActiveChanged = viewModel::setProximityModuleActive,
                                onSelectUltrasonicSonarMode = viewModel::setUltrasonicSonarMode,
                                onCalibrateProximityBaseline = viewModel::calibrateProximityBaseline,
                                onProximitySensitivityChanged = viewModel::setProximitySensitivity,
                                onClearProximityAnomalyHistory = viewModel::clearProximityAnomalyHistory,
                                onRunWirelessSweep = viewModel::runWirelessSpectrumSweep,
                                onRunGoogleSearchLookup = viewModel::runGoogleSearchThreatLookup,
                                onClearSearchGrounding = viewModel::clearSearchGroundingState,
                                onLogSensorAnomaly = { title, detType, threat, summary, peakUt, rssi, mac, notes ->
                                    viewModel.logDetectionToCloud(
                                        title = title,
                                        detectionType = detType,
                                        threatLevel = threat,
                                        sensorSummary = summary,
                                        aiAnalysis = "Hardware Sensor, Proximity Sonar & Wireless Spectrum Audit",
                                        peakMagnitudeUt = peakUt,
                                        signalStrengthDbm = rssi,
                                        macOrBssid = mac,
                                        notes = notes
                                    )
                                }
                            )
                        }
                        MainDestination.DEVICE_DATABASE -> {
                            DeviceSignatureDatabaseScreen(
                                allSignatures = allDeviceSignatures,
                                isDbMatchingEnabled = aiDetectorSettings.enableSignatureDbMatching,
                                cloudSyncState = signatureCloudSyncState,
                                onRetryCloudSync = viewModel::retryCustomSignatureCloudSync,
                                onToggleDbMatchingEnabled = { enabled ->
                                    viewModel.updateAiDetectorSettings {
                                        it.copy(enableSignatureDbMatching = enabled)
                                    }
                                },
                                onToggleSignatureActive = viewModel::toggleDeviceSignatureActive,
                                onSetCategoryActive = viewModel::setSignatureCategoryActive,
                                onAddCustomSignature = viewModel::addCustomDeviceSignature,
                                onDeleteCustomSignature = viewModel::deleteCustomDeviceSignature,
                                onScanForSignature = { sig ->
                                    viewModel.focusScanOnSignature(sig)
                                    currentDestination = MainDestination.OPTICAL_SCANNER
                                }
                            )
                        }
                        MainDestination.PRIVACY_DASHBOARD -> {
                            PrivacyDashboardScreen(
                                logsState = logsState,
                                pdfExportState = pdfExportState,
                                mapsGroundingState = mapsGroundingState,
                                userEmail = userEmail,
                                defaultRoomName = preferences.defaultRoomName,
                                onAddManualAuditLog = { title, detType, threat, room, summary, notes ->
                                    viewModel.logDetectionToCloud(
                                        title = title,
                                        detectionType = detType,
                                        threatLevel = threat,
                                        roomLocation = room,
                                        sensorSummary = summary,
                                        aiAnalysis = "Inspector Physical Verification",
                                        notes = notes
                                    )
                                },
                                onUpdateLog = viewModel::updateLogEntry,
                                onDeleteLog = viewModel::deleteLogEntry,
                                onExportEncryptedPdf = { passphrase, facility ->
                                    viewModel.exportEncryptedAuditPdf(
                                        context = context,
                                        passphrase = passphrase,
                                        inspectorEmail = userEmail,
                                        facilityName = facility
                                    )
                                },
                                onResetPdfExportState = viewModel::resetPdfExportState,
                                onRunGoogleMapsLookup = viewModel::runGoogleMapsSafetyLookup,
                                onClearMapsGrounding = viewModel::clearMapsGroundingState
                            )
                        }
                        MainDestination.COVERT_SETTINGS -> {
                            CovertSettingsScreen(
                                preferences = preferences,
                                aiDetectorSettings = aiDetectorSettings,
                                userEmail = userEmail,
                                onSelectThemeMode = viewModel::setThemeMode,
                                onMagneticThresholdChanged = viewModel::setMagneticThreshold,
                                onAudioGeigerChanged = viewModel::setAudioGeigerEnabled,
                                onHapticChanged = viewModel::setHapticFeedbackEnabled,
                                onDefaultRoomChanged = viewModel::setDefaultRoomName,
                                onUpdateAiSettings = viewModel::updateAiDetectorSettings,
                                onResetAiSettings = viewModel::resetAiDetectorSettings,
                                onSignOut = {
                                    signOutUser(credentialManager, scope)
                                }
                            )
                        }
                    }
                }
            }
        }

        // First-Scan Interactive Onboarding Overlay
        AnimatedVisibility(visible = showOnboardingOverlay) {
            FirstScanOnboardingOverlay(
                onDismissAndComplete = { viewModel.completeOnboardingOverlay() },
                onApplyStepPreset = { _, filterPreset, themePreset, navigateToRadar ->
                    filterPreset?.let { viewModel.setScannerFilterMode(it) }
                    themePreset?.let { viewModel.setThemeMode(it) }
                    if (navigateToRadar) {
                        currentDestination = MainDestination.SENSOR_RADAR
                    } else if (filterPreset != null) {
                        currentDestination = MainDestination.OPTICAL_SCANNER
                    }
                    viewModel.completeOnboardingOverlay()
                }
            )
        }
    }
}
