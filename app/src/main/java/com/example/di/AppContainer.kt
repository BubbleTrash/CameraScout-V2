package com.example.di

import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.example.CameraScoutApplication
import com.example.core.clock.MonotonicClock
import com.example.core.covert.CovertEffectivePolicy
import com.example.core.covert.CovertModePolicy
import com.example.core.dispatchers.DispatcherProvider
import com.example.core.firebase.FirebaseBootstrap
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.ai.VisionAiPort
import com.example.data.auth.AuthSessionRepository
import com.example.data.auth.FirebaseAuthSessionRepository
import com.example.data.auth.SessionState
import com.example.data.auth.ownerUserId
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
import com.example.data.local.DeviceSignatureStore
import com.example.data.local.EvidencePhotoStore
import com.example.data.network.NetworkReconnectMonitor
import com.example.data.network.NetworkReconnectSource
import com.example.data.pdf.PdfAuditExporterPort
import com.example.data.pdf.PdfGenerationService
import com.example.data.preferences.ApiKeyVault
import com.example.data.preferences.PreferencesRepository
import com.example.data.preferences.ThemeMode
import com.example.data.repository.CustomDeviceSignatureCloudRepository
import com.example.data.repository.OfflineFirstDeviceSignatureStore
import com.example.data.repository.OfflineFirstScanLogRepository
import com.example.data.repository.ScanLogRepository
import com.example.data.repository.ScanLogStore
import com.example.data.sensors.AcousticSonarPort
import com.example.data.sensors.CameraScoutLifecycleSensorCoordinator
import com.example.data.sensors.LanCameraScanner
import com.example.data.sensors.LifecycleSensorCoordinator
import com.example.data.sensors.MagnetometerSensorManager
import com.example.data.sensors.MagnetometerSource
import com.example.data.sensors.ProximityLightSensorManager
import com.example.data.sensors.WirelessScannerPort
import com.example.data.sensors.WirelessSpectrumScanner
import com.example.util.MultiModalFusionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger

/**
 * Feedback controller handling Geiger audio tones and haptic alerts under strict
 * [CovertEffectivePolicy] enforcement (0 audio emissions whenever `audioAllowed == false`).
 */
open class AlertFeedbackController(
    context: Context
) {
    private val appContext = context.applicationContext
    private val _audioEmitCount = AtomicInteger(0)
    private val _hapticEmitCount = AtomicInteger(0)

    val audioEmitCount: Int get() = _audioEmitCount.get()
    val hapticEmitCount: Int get() = _hapticEmitCount.get()

    @Volatile
    private var toneGenerator: ToneGenerator? = null

    fun triggerAlert(
        intensityRatio: Float,
        audioAllowed: Boolean,
        hapticEnabled: Boolean
    ) {
        val clamped = intensityRatio.coerceIn(0.25f, 1.0f)
        if (audioAllowed) {
            emitAudioTone(clamped)
        }
        if (hapticEnabled) {
            emitHaptic(clamped)
        }
    }

    protected open fun emitAudioTone(intensityRatio: Float) {
        _audioEmitCount.incrementAndGet()
        runCatching {
            val tg = toneGenerator ?: ToneGenerator(AudioManager.STREAM_NOTIFICATION, 60).also {
                toneGenerator = it
            }
            val tone = if (intensityRatio >= 0.80f) {
                ToneGenerator.TONE_PROP_BEEP2
            } else {
                ToneGenerator.TONE_PROP_BEEP
            }
            tg.startTone(tone, if (intensityRatio >= 0.80f) 110 else 70)
        }
    }

    protected open fun emitHaptic(intensityRatio: Float) {
        _hapticEmitCount.incrementAndGet()
        runCatching {
            val durationMs = if (intensityRatio >= 0.80f) 90L else 45L
            val amplitude = (intensityRatio * 220f).toInt().coerceIn(60, 255)
            val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            if (vibrator != null && vibrator.hasVibrator()) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    vibrator.vibrate(VibrationEffect.createOneShot(durationMs, amplitude))
                } else {
                    @Suppress("DEPRECATION")
                    vibrator.vibrate(durationMs)
                }
            }
        }
    }

    fun resetCounters() {
        _audioEmitCount.set(0)
        _hapticEmitCount.set(0)
    }

    fun release() {
        runCatching { toneGenerator?.release() }
        toneGenerator = null
    }
}

data class CovertRuntimeState(
    val themeMode: ThemeMode = ThemeMode.TACTICAL_DARK,
    val covertBrightness: Float = PreferencesRepository.DEFAULT_COVERT_BRIGHTNESS,
    val userAudioEnabled: Boolean = true,
    val userHapticEnabled: Boolean = true,
    val userTorchOverrideConfirmed: Boolean = false,
    val blackoutVeilActive: Boolean = false
) {
    val policy: CovertEffectivePolicy
        get() {
            val base = CovertModePolicy.evaluate(
                themeMode = themeMode,
                userAudioEnabled = userAudioEnabled,
                userTorchOverrideConfirmed = userTorchOverrideConfirmed,
                blackoutVeilActive = blackoutVeilActive
            )
            return if (base.isCovertActive && !base.blackoutVeilActive) {
                base.copy(
                    targetScreenBrightness = covertBrightness.coerceIn(
                        PreferencesRepository.MIN_COVERT_BRIGHTNESS,
                        PreferencesRepository.MAX_COVERT_BRIGHTNESS
                    )
                )
            } else {
                base
            }
        }
}

/**
 * Single authoritative application dependency container wired into [CameraScoutApplication] and
 * replaceable via `CameraScoutApplication.setContainerOverride(...)` in Robolectric/E2E tests.
 */
open class AppContainer(
    val appContext: Context,
    val clock: MonotonicClock,
    val dispatchers: DispatcherProvider,
    val database: CameraScoutSignatureDatabase,
    val preferencesRepository: PreferencesRepository,
    val authSessionRepository: AuthSessionRepository,
    val scanLogStore: ScanLogStore,
    val deviceSignatureStore: DeviceSignatureStore,
    val pdfExporter: PdfAuditExporterPort,
    val visionAiPort: VisionAiPort,
    val fusionEngine: MultiModalFusionEngine,
    val magnetometerSource: MagnetometerSource,
    val wirelessScanner: WirelessScannerPort,
    val acousticSonar: AcousticSonarPort,
    val lifecycleSensorCoordinator: LifecycleSensorCoordinator,
    val networkReconnectSource: NetworkReconnectSource,
    val alertFeedback: AlertFeedbackController,
    val apiKeyVault: ApiKeyVault = ApiKeyVault(appContext),
    val evidencePhotoStore: EvidencePhotoStore = EvidencePhotoStore(appContext),
    val lanCameraScanner: LanCameraScanner = LanCameraScanner(appContext, clock = clock, ioDispatcher = dispatchers.io),
    val buildConfigGeminiKey: String = ""
) {
    val applicationScope: CoroutineScope = CoroutineScope(SupervisorJob() + dispatchers.default)

    private val _covertRuntimeState = MutableStateFlow(CovertRuntimeState())
    val covertRuntimeState: StateFlow<CovertRuntimeState> = _covertRuntimeState.asStateFlow()

    private val _focusedScanSignature = MutableStateFlow<DeviceSignatureEntity?>(null)
    val focusedScanSignature: StateFlow<DeviceSignatureEntity?> = _focusedScanSignature.asStateFlow()

    private val _statusMessage = MutableStateFlow<String?>(null)
    val statusMessage: StateFlow<String?> = _statusMessage.asStateFlow()

    private val themeWriteMutex = kotlinx.coroutines.sync.Mutex()
    private val themeWriteGen = java.util.concurrent.atomic.AtomicLong(0L)

    @Volatile
    private var pendingThemeOverride: ThemeMode? = null

    init {
        // Seed built-in Room signature catalog once at startup
        applicationScope.launch(dispatchers.io) {
            runCatching { deviceSignatureStore.seedBuiltInCatalogIfNeeded() }
        }

        // Keep runtime covert policy & magnetometer threshold synchronized with DataStore preferences
        applicationScope.launch {
            preferencesRepository.preferencesFlow.collectLatest { prefs ->
                magnetometerSource.setAlertThresholdUt(prefs.magneticAlertThresholdUt)
                acousticSonar.setSensitivity(prefs.proximitySensitivity)
                val effectiveTheme = pendingThemeOverride ?: prefs.themeMode
                val leavingCovert = _covertRuntimeState.value.themeMode == ThemeMode.COVERT_STEALTH &&
                    effectiveTheme != ThemeMode.COVERT_STEALTH
                val next = _covertRuntimeState.value.copy(
                    themeMode = effectiveTheme,
                    covertBrightness = prefs.covertBrightness,
                    userAudioEnabled = prefs.audioGeigerEnabled,
                    userHapticEnabled = prefs.hapticFeedbackEnabled,
                    userTorchOverrideConfirmed = if (leavingCovert || effectiveTheme != ThemeMode.COVERT_STEALTH) {
                        false
                    } else {
                        _covertRuntimeState.value.userTorchOverrideConfirmed
                    },
                    blackoutVeilActive = if (effectiveTheme != ThemeMode.COVERT_STEALTH) {
                        false
                    } else {
                        _covertRuntimeState.value.blackoutVeilActive
                    }
                )
                _covertRuntimeState.value = next
                enforceCovertInterlockOnHardware(next.policy)
            }
        }

        // Route magnetometer and sonar alert callbacks through CovertEffectivePolicy-gated feedback
        val alertHandler: (Float) -> Unit = { intensity ->
            val rt = _covertRuntimeState.value
            val policy = rt.policy
            alertFeedback.triggerAlert(
                intensityRatio = intensity,
                audioAllowed = policy.audioAllowed,
                hapticEnabled = rt.userHapticEnabled
            )
        }
        magnetometerSource.setAlertCallback(alertHandler)
        (acousticSonar as? ProximityLightSensorManager)?.setAlertCallback(alertHandler)

        // Start/stop owner-scoped cloud sync cleanly on session changes and flush on network reconnect
        applicationScope.launch {
            var previousOwnerId: String? = null
            authSessionRepository.sessionState
                .map { it.ownerUserId }
                .distinctUntilChanged()
                .collectLatest { ownerId ->
                    if (previousOwnerId != null && previousOwnerId != ownerId &&
                        previousOwnerId != SessionState.LOCAL_GUEST_OWNER_ID
                    ) {
                        onSessionSignedOutCleanup()
                    }
                    previousOwnerId = ownerId
                    (scanLogStore as? OfflineFirstScanLogRepository)?.stopCloudSync()
                    (deviceSignatureStore as? OfflineFirstDeviceSignatureStore)?.detachSession()
                    if (ownerId != SessionState.LOCAL_GUEST_OWNER_ID) {
                        (scanLogStore as? OfflineFirstScanLogRepository)?.startCloudSync(ownerId, applicationScope)
                        (deviceSignatureStore as? OfflineFirstDeviceSignatureStore)?.attachSession(ownerId, applicationScope)
                    }
                }
        }

        applicationScope.launch {
            networkReconnectSource.observeNetworkReconnects().collectLatest {
                val ownerId = authSessionRepository.sessionState.value.ownerUserId
                if (ownerId != SessionState.LOCAL_GUEST_OWNER_ID) {
                    runCatching { scanLogStore.syncPending(ownerId) }
                    runCatching { deviceSignatureStore.retrySync(ownerId) }
                }
            }
        }
    }

    fun postStatusMessage(message: String) {
        _statusMessage.value = message
    }

    fun clearStatusMessage() {
        _statusMessage.value = null
    }

    fun setFocusedScanSignature(signature: DeviceSignatureEntity?) {
        _focusedScanSignature.value = signature
    }

    fun setThemeModeImmediate(mode: ThemeMode) {
        val myGen = themeWriteGen.incrementAndGet()
        pendingThemeOverride = mode
        val current = _covertRuntimeState.value
        val leavingCovert = current.themeMode == ThemeMode.COVERT_STEALTH && mode != ThemeMode.COVERT_STEALTH
        val next = current.copy(
            themeMode = mode,
            userTorchOverrideConfirmed = if (leavingCovert || mode != ThemeMode.COVERT_STEALTH) false else current.userTorchOverrideConfirmed,
            blackoutVeilActive = if (mode != ThemeMode.COVERT_STEALTH) false else current.blackoutVeilActive
        )
        _covertRuntimeState.value = next
        enforceCovertInterlockOnHardware(next.policy)
        applicationScope.launch(dispatchers.io) {
            themeWriteMutex.lock()
            try {
                if (themeWriteGen.get() == myGen) {
                    preferencesRepository.setThemeMode(mode)
                    if (themeWriteGen.get() == myGen) {
                        pendingThemeOverride = null
                    }
                }
            } finally {
                themeWriteMutex.unlock()
            }
        }
    }

    fun setTorchOverrideConfirmed(confirmed: Boolean) {
        _covertRuntimeState.value = _covertRuntimeState.value.copy(
            userTorchOverrideConfirmed = confirmed
        )
    }

    fun setBlackoutVeilActive(active: Boolean) {
        val current = _covertRuntimeState.value
        val next = current.copy(
            blackoutVeilActive = active && current.themeMode == ThemeMode.COVERT_STEALTH,
            userTorchOverrideConfirmed = if (active) false else current.userTorchOverrideConfirmed
        )
        _covertRuntimeState.value = next
        enforceCovertInterlockOnHardware(next.policy)
    }

    fun onSessionSignedOutCleanup() {
        lifecycleSensorCoordinator.pauseAllHardware()
        lanCameraScanner.stopSweep()
        (scanLogStore as? OfflineFirstScanLogRepository)?.stopCloudSync()
        (deviceSignatureStore as? OfflineFirstDeviceSignatureStore)?.detachSession()
        _focusedScanSignature.value = null
        _covertRuntimeState.value = _covertRuntimeState.value.copy(
            userTorchOverrideConfirmed = false,
            blackoutVeilActive = false
        )
    }

    private fun enforceCovertInterlockOnHardware(policy: CovertEffectivePolicy) {
        if (!policy.activeUltrasonicAllowed) {
            val currentSonar = acousticSonar.sonarMode.value
            val effective = policy.effectiveSonarMode(currentSonar)
            if (effective != currentSonar) {
                acousticSonar.setMode(effective)
            }
        }
    }

    open fun release() {
        lifecycleSensorCoordinator.releaseAll()
        lanCameraScanner.stopSweep()
        (scanLogStore as? OfflineFirstScanLogRepository)?.stopCloudSync()
        (deviceSignatureStore as? OfflineFirstDeviceSignatureStore)?.detachSession()
        (authSessionRepository as? FirebaseAuthSessionRepository)?.release()
        alertFeedback.release()
        applicationScope.cancel()
    }

    companion object {
        fun createDefault(app: CameraScoutApplication): AppContainer {
            val context = app.applicationContext
            val clock = app.clock
            val dispatchers = app.dispatchers
            val db = CameraScoutSignatureDatabase.getInstance(context)
            val prefsRepo = PreferencesRepository(context)
            val apiKeyVault = ApiKeyVault(context)
            val evidencePhotoStore = EvidencePhotoStore(context)
            val lanCameraScanner = LanCameraScanner(context, clock = clock, ioDispatcher = dispatchers.io)
            val buildConfigGeminiKey = runCatching {
                com.example.BuildConfig::class.java.getField("GEMINI_API_KEY").get(null) as? String
            }.getOrNull().orEmpty().trim()
            val firestore = FirebaseBootstrap.safeFirestore(context)
            val networkMonitor = NetworkReconnectMonitor(context)

            val scanLogCloud = firestore?.let { ScanLogRepository(it) }
            val scanLogStore = OfflineFirstScanLogRepository(
                scanLogDao = db.scanLogDao(),
                cloudPort = scanLogCloud,
                clock = clock,
                ioDispatcher = dispatchers.io,
                evidencePhotoStore = evidencePhotoStore
            )

            val sigLocalRepo = DeviceSignatureRepository(db.deviceSignatureDao())
            val sigCloudRepo = firestore?.let { CustomDeviceSignatureCloudRepository(it) }
            val sigStore = OfflineFirstDeviceSignatureStore(
                localRepository = sigLocalRepo,
                cloudPortProvider = { sigCloudRepo },
                networkReconnectSource = networkMonitor,
                ioDispatcher = dispatchers.io,
                clock = clock
            )

            val magSource = MagnetometerSensorManager(context, clock = clock)
            val rfScanner = WirelessSpectrumScanner(context, clock = clock, dispatchers = dispatchers)
            val sonar = ProximityLightSensorManager(context, clock = clock, dispatchers = dispatchers)
            val lifecycleCoord = CameraScoutLifecycleSensorCoordinator(
                magnetometerSource = magSource,
                wirelessScanner = rfScanner,
                acousticSonar = sonar
            )

            val pdfExporter = PdfGenerationService(context, ioDispatcher = dispatchers.io)
            val visionAi = AiObjectRecognitionService(
                appContext = context,
                clock = clock,
                dispatchers = dispatchers,
                apiKeyProvider = { apiKeyVault.getEffectiveApiKey(buildConfigGeminiKey) }
            )
            val alertFeedback = AlertFeedbackController(context)

            var containerRef: AppContainer? = null
            val authRepo = FirebaseAuthSessionRepository(
                context = context,
                onSessionCleared = { containerRef?.onSessionSignedOutCleanup() }
            )

            val container = AppContainer(
                appContext = context,
                clock = clock,
                dispatchers = dispatchers,
                database = db,
                preferencesRepository = prefsRepo,
                authSessionRepository = authRepo,
                scanLogStore = scanLogStore,
                deviceSignatureStore = sigStore,
                pdfExporter = pdfExporter,
                visionAiPort = visionAi,
                fusionEngine = MultiModalFusionEngine(),
                magnetometerSource = magSource,
                wirelessScanner = rfScanner,
                acousticSonar = sonar,
                lifecycleSensorCoordinator = lifecycleCoord,
                networkReconnectSource = networkMonitor,
                alertFeedback = alertFeedback,
                apiKeyVault = apiKeyVault,
                evidencePhotoStore = evidencePhotoStore,
                lanCameraScanner = lanCameraScanner,
                buildConfigGeminiKey = buildConfigGeminiKey
            )
            containerRef = container
            return container
        }
    }
}
