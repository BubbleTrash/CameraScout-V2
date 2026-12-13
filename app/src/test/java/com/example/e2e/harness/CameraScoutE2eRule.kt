package com.example.e2e.harness

import android.content.Context
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.CameraScoutApplication
import com.example.core.dispatchers.DefaultDispatcherProvider
import com.example.data.ai.AiObjectRecognitionService
import com.example.data.ai.AiVisionFrameResult
import com.example.data.ai.SafetyLocatorResult
import com.example.data.ai.ThreatIntelResult
import com.example.data.ai.VisionAiPort
import com.example.data.ai.VisionTelemetryContext
import com.example.data.auth.AuthSessionRepository
import com.example.data.auth.AuthSignInCancelledException
import com.example.data.auth.SessionState
import com.example.data.local.CameraScoutSignatureDatabase
import com.example.data.local.DeviceSignatureEntity
import com.example.data.local.DeviceSignatureRepository
import com.example.data.model.ProximityAnomalyEvent
import com.example.data.model.ProximityDetectionState
import com.example.data.model.ScanLog
import com.example.data.model.ScanLogStatus
import com.example.data.model.ThreatLevel
import com.example.data.model.UltrasonicSonarMode
import com.example.data.network.NetworkReconnectSource
import com.example.data.pdf.PdfGenerationService
import com.example.data.preferences.PreferencesRepository
import com.example.data.repository.CustomSignatureCloudSyncPort
import com.example.data.repository.OfflineFirstDeviceSignatureStore
import com.example.data.repository.OfflineFirstScanLogRepository
import com.example.data.repository.ScanLogCloudSyncPort
import com.example.data.sensors.AcousticSonarPort
import com.example.data.sensors.CameraScoutLifecycleSensorCoordinator
import com.example.data.sensors.MagnetometerSensorManager
import com.example.data.sensors.ProximityLightSensorManager
import com.example.data.sensors.WirelessSpectrumScanner
import com.example.di.AlertFeedbackController
import com.example.di.AppContainer
import com.example.util.MultiModalFusionEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.rules.ExternalResource
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * Authoritative outer JUnit TestRule (`@get:Rule(order = 0)` before `createAndroidComposeRule<MainActivity>()`)
 * installing an isolated, deterministic [AppContainer] with controllable auth, cloud sync ports,
 * Room v2 DB (in-memory or persistent file-backed), DataStore (clean, pre-seeded, or corrupted),
 * sensors, sonar, and alert feedback counters.
 */
class CameraScoutE2eRule(
    private val grantAllPermissionsOnStart: Boolean = true,
    private val completeOnboardingOnStart: Boolean = false,
    private val corruptPrefsBeforeLaunch: Boolean = false,
    private val initialSession: SessionState = SessionState.LocalGuest,
    private val cloudAvailable: Boolean = false,
    private val usePersistentDbFile: Boolean = false,
    private val useFakeSonarPort: Boolean = false,
    private val registerShadowSensors: Boolean = false,
    private val customVisionAiPort: VisionAiPort? = null
) : ExternalResource() {

    lateinit var app: CameraScoutApplication
        private set
    lateinit var tempDir: File
        private set
    lateinit var prefsFile: File
        private set
    lateinit var clock: FakeMonotonicClock
        private set
    lateinit var database: CameraScoutSignatureDatabase
        private set
    lateinit var preferencesRepository: PreferencesRepository
        private set
    lateinit var authRepo: ControllableAuthSessionRepository
        private set
    lateinit var scanLogCloudPort: FakeScanLogCloudPort
        private set
    lateinit var signatureCloudPort: FakeSignatureCloudPort
        private set
    lateinit var scanLogStore: OfflineFirstScanLogRepository
        private set
    lateinit var deviceSignatureStore: OfflineFirstDeviceSignatureStore
        private set
    lateinit var networkReconnectSource: ControllableNetworkReconnectSource
        private set
    lateinit var magnetometer: MagnetometerSensorManager
        private set
    lateinit var wirelessScanner: WirelessSpectrumScanner
        private set
    lateinit var acousticSonar: AcousticSonarPort
        private set
    var fakeSonar: ControllableAcousticSonarPort? = null
        private set
    lateinit var alertFeedback: AlertFeedbackController
        private set
    lateinit var container: AppContainer
        private set

    private var dataStoreScope: CoroutineScope? = null
    private var persistentDbFileName: String? = null

    override fun before() {
        E2eHardwareShadows.resetFileProviderCache()
        app = ApplicationProvider.getApplicationContext()
        tempDir = kotlin.io.path.createTempDirectory("camerascout_e2e").toFile()
        prefsFile = File(tempDir, "camera_scout_prefs.preferences_pb")

        if (grantAllPermissionsOnStart) {
            E2eHardwareShadows.grantAllRuntimePermissions(app)
        } else {
            E2eHardwareShadows.denyAllRuntimePermissions(app)
        }

        if (registerShadowSensors) {
            E2eHardwareShadows.registerShadowHardwareSensors(app)
        }

        if (corruptPrefsBeforeLaunch) {
            prefsFile.writeBytes(ByteArray(256) { ((it * 73 + 19) and 0xFF).toByte() })
        }

        clock = FakeMonotonicClock(
            initialUptimeMs = 10_000L,
            initialWallTimeMs = 1_735_689_600_000L
        )
        authRepo = ControllableAuthSessionRepository(
            initialSession = initialSession,
            cloudAvailable = cloudAvailable
        )
        scanLogCloudPort = FakeScanLogCloudPort()
        signatureCloudPort = FakeSignatureCloudPort()
        networkReconnectSource = ControllableNetworkReconnectSource()

        buildAndInstallContainer(isRestart = false)
    }

    /**
     * Simulates a cold process restart reusing the exact on-disk Room SQLite DB and DataStore file.
     */
    fun simulateProcessRestart() {
        check(usePersistentDbFile) { "simulateProcessRestart() requires usePersistentDbFile = true" }
        releaseContainerAndDrainCoroutines()
        database.close()
        dataStoreScope?.cancel()
        buildAndInstallContainer(isRestart = true)
    }

    private fun releaseContainerAndDrainCoroutines() {
        val appScopeJob = if (::container.isInitialized) {
            container.applicationScope.coroutineContext[Job]
        } else {
            null
        }
        if (::container.isInitialized) {
            container.release()
        }
        if (appScopeJob != null) {
            runBlocking {
                withTimeoutOrNull(2_000L) { appScopeJob.join() }
            }
        }
    }

    private fun buildAndInstallContainer(isRestart: Boolean) {
        val dsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        dataStoreScope = dsScope
        val dataStore = PreferenceDataStoreFactory.create(
            corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
                androidx.datastore.preferences.core.emptyPreferences()
            },
            scope = dsScope,
            produceFile = { prefsFile }
        )
        preferencesRepository = PreferencesRepository(dataStore)
        if (!isRestart && completeOnboardingOnStart && !corruptPrefsBeforeLaunch) {
            runBlocking { preferencesRepository.setHasCompletedOnboarding(true) }
        }

        database = if (usePersistentDbFile) {
            val dbName = persistentDbFileName ?: "e2e_persistent_${System.nanoTime()}.db".also {
                persistentDbFileName = it
            }
            Room.databaseBuilder(app, CameraScoutSignatureDatabase::class.java, dbName)
                .addMigrations(
                    CameraScoutSignatureDatabase.MIGRATION_1_2,
                    CameraScoutSignatureDatabase.MIGRATION_2_3
                )
                .allowMainThreadQueries()
                .build()
        } else {
            CameraScoutSignatureDatabase.buildInMemory(app)
        }

        scanLogStore = OfflineFirstScanLogRepository(
            scanLogDao = database.scanLogDao(),
            cloudPort = if (cloudAvailable) scanLogCloudPort else null,
            clock = clock
        )
        deviceSignatureStore = OfflineFirstDeviceSignatureStore(
            localRepository = DeviceSignatureRepository(database.deviceSignatureDao()),
            cloudPortProvider = { if (cloudAvailable) signatureCloudPort else null },
            networkReconnectSource = networkReconnectSource,
            clock = clock
        )
        magnetometer = MagnetometerSensorManager(app, clock = clock)
        wirelessScanner = WirelessSpectrumScanner(app, clock = clock)
        acousticSonar = if (useFakeSonarPort) {
            ControllableAcousticSonarPort().also { fakeSonar = it }
        } else {
            ProximityLightSensorManager(app, clock = clock)
        }
        val coordinator = CameraScoutLifecycleSensorCoordinator(magnetometer, wirelessScanner, acousticSonar)
        alertFeedback = AlertFeedbackController(app)

        container = AppContainer(
            appContext = app,
            clock = clock,
            dispatchers = DefaultDispatcherProvider,
            database = database,
            preferencesRepository = preferencesRepository,
            authSessionRepository = authRepo,
            scanLogStore = scanLogStore,
            deviceSignatureStore = deviceSignatureStore,
            pdfExporter = PdfGenerationService(app),
            visionAiPort = customVisionAiPort ?: AiObjectRecognitionService(appContext = null, clock = clock),
            fusionEngine = MultiModalFusionEngine(),
            magnetometerSource = magnetometer,
            wirelessScanner = wirelessScanner,
            acousticSonar = acousticSonar,
            lifecycleSensorCoordinator = coordinator,
            networkReconnectSource = networkReconnectSource,
            alertFeedback = alertFeedback
        )
        app.setContainerOverride(container)
    }

    override fun after() {
        runCatching { releaseContainerAndDrainCoroutines() }
        runCatching { database.close() }
        runCatching { dataStoreScope?.cancel() }
        persistentDbFileName?.let { runCatching { app.deleteDatabase(it) } }
        runCatching { app.resetTestOverrides() }
        runCatching { tempDir.deleteRecursively() }
    }

    class ControllableAuthSessionRepository(
        initialSession: SessionState = SessionState.LocalGuest,
        var cloudAvailable: Boolean = false
    ) : AuthSessionRepository {
        private val _state = MutableStateFlow(initialSession)
        override val sessionState: StateFlow<SessionState> = _state.asStateFlow()
        override val isCloudAvailable: Boolean get() = cloudAvailable

        var nextSignInUser: SessionState.Authenticated =
            SessionState.Authenticated("alice_123", "alice@camerascout.test", "Alice Auditor")
        var simulateCancelOnSignIn: Boolean = false
        var signOutInvocations: Int = 0

        fun setSession(state: SessionState) {
            _state.value = state
        }

        override suspend fun signInWithGoogle(activityContext: Context): Result<SessionState.Authenticated> {
            if (!cloudAvailable) {
                return Result.failure(IllegalStateException("Cloud sign-in unavailable offline"))
            }
            if (simulateCancelOnSignIn) {
                return Result.failure(AuthSignInCancelledException("User cancelled Google Sign-In"))
            }
            _state.value = nextSignInUser
            return Result.success(nextSignInUser)
        }

        override suspend fun signOut(activityContext: Context): Result<Unit> {
            signOutInvocations++
            _state.value = SessionState.LocalGuest
            return Result.success(Unit)
        }
    }

    class FakeScanLogCloudPort(
        @Volatile var failWrites: Boolean = false
    ) : ScanLogCloudSyncPort {
        val upsertedByUser = mutableMapOf<String, CopyOnWriteArrayList<ScanLog>>()
        val deletedByUser = mutableMapOf<String, CopyOnWriteArrayList<String>>()
        val cloudFlows = mutableMapOf<String, MutableStateFlow<List<ScanLog>>>()
        val activeSubscriptions = AtomicInteger(0)

        fun snapshotFlowFor(userId: String): MutableStateFlow<List<ScanLog>> =
            cloudFlows.getOrPut(userId) { MutableStateFlow(emptyList()) }

        override fun observeScanLogs(userId: String): Flow<List<ScanLog>> {
            val flow = snapshotFlowFor(userId)
            return kotlinx.coroutines.flow.flow {
                activeSubscriptions.incrementAndGet()
                try {
                    flow.collect { emit(it) }
                } finally {
                    activeSubscriptions.decrementAndGet()
                }
            }
        }

        override suspend fun upsertScanLog(userId: String, log: ScanLog): Result<Unit> {
            if (failWrites) return Result.failure(IllegalStateException("Simulated offline network"))
            upsertedByUser.getOrPut(userId) { CopyOnWriteArrayList() }.add(log)
            return Result.success(Unit)
        }

        override suspend fun updateScanLogFields(
            userId: String,
            logId: String,
            status: ScanLogStatus,
            threatLevel: ThreatLevel,
            roomLocation: String,
            notes: String
        ): Result<Unit> {
            if (failWrites) return Result.failure(IllegalStateException("Simulated offline network"))
            return Result.success(Unit)
        }

        override suspend fun deleteScanLog(userId: String, logId: String): Result<Unit> {
            if (failWrites) return Result.failure(IllegalStateException("Simulated offline network"))
            deletedByUser.getOrPut(userId) { CopyOnWriteArrayList() }.add(logId)
            return Result.success(Unit)
        }
    }

    class FakeSignatureCloudPort(
        @Volatile var failWrites: Boolean = false
    ) : CustomSignatureCloudSyncPort {
        val uploadedByUser = mutableMapOf<String, CopyOnWriteArrayList<DeviceSignatureEntity>>()
        val deletedIds = CopyOnWriteArrayList<String>()
        val cloudFlows = mutableMapOf<String, MutableStateFlow<List<DeviceSignatureEntity>>>()
        val activeSubscriptions = AtomicInteger(0)

        fun snapshotFlowFor(userId: String): MutableStateFlow<List<DeviceSignatureEntity>> =
            cloudFlows.getOrPut(userId) { MutableStateFlow(emptyList()) }

        override fun observeCustomSignatures(userId: String): Flow<List<DeviceSignatureEntity>> {
            val flow = snapshotFlowFor(userId)
            return kotlinx.coroutines.flow.flow {
                activeSubscriptions.incrementAndGet()
                try {
                    flow.collect { emit(it) }
                } finally {
                    activeSubscriptions.decrementAndGet()
                }
            }
        }

        override suspend fun upsertCustomSignature(signature: DeviceSignatureEntity): Result<Unit> {
            if (failWrites) return Result.failure(IllegalStateException("Simulated offline network"))
            uploadedByUser.getOrPut(signature.ownerUserId) { CopyOnWriteArrayList() }.add(signature)
            return Result.success(Unit)
        }

        override suspend fun updateCustomSignatureActiveState(signatureId: String, isActive: Boolean): Result<Unit> {
            if (failWrites) return Result.failure(IllegalStateException("Simulated offline network"))
            return Result.success(Unit)
        }

        override suspend fun deleteCustomSignature(signatureId: String): Result<Unit> {
            if (failWrites) return Result.failure(IllegalStateException("Simulated offline network"))
            deletedIds.add(signatureId)
            return Result.success(Unit)
        }
    }

    class ControllableNetworkReconnectSource : NetworkReconnectSource {
        private val flow = MutableSharedFlow<Unit>(extraBufferCapacity = 32)
        override fun observeNetworkReconnects(): Flow<Unit> = flow
        fun emitReconnect() {
            flow.tryEmit(Unit)
        }
    }

    class ControllableAcousticSonarPort : AcousticSonarPort {
        override val proximityState = MutableStateFlow(ProximityDetectionState())
        override val anomalyEvents = MutableStateFlow<List<ProximityAnomalyEvent>>(emptyList())
        override val sonarMode = MutableStateFlow(UltrasonicSonarMode.STANDBY)
        override val routingWarning = MutableStateFlow<String?>(null)
        var pauseOrStopCalls: Int = 0

        override fun setMode(mode: UltrasonicSonarMode) {
            sonarMode.value = mode
            proximityState.value = proximityState.value.copy(sonarMode = mode)
        }

        override fun setSensitivity(value: Float) {}
        override fun zeroBaseline() {}
        override fun clearHistory() { anomalyEvents.value = emptyList() }
        override fun onPauseOrStop() {
            pauseOrStopCalls++
            sonarMode.value = UltrasonicSonarMode.STANDBY
        }

        override fun release() {
            sonarMode.value = UltrasonicSonarMode.STANDBY
        }
    }

    class StubVisionAiPort(
        override val isCloudConfigured: Boolean = false,
        var locatorResponse: SafetyLocatorResult = SafetyLocatorResult(
            answerText = "Local emergency & consumer privacy resources for query.",
            sources = listOf(com.example.data.model.GroundingSourceLink("Local Police Non-Emergency", "https://maps.google.com/?q=police", isMapsPlace = true)),
            hasMapsAttribution = true,
            isOfflineFallback = false
        ),
        var intelResponse: ThreatIntelResult = ThreatIntelResult(
            answerText = "Hikvision OUI C0:56:E3 correlates with embedded IP surveillance cameras.",
            isOfflineFallback = true
        )
    ) : VisionAiPort {
        override suspend fun analyzeFrame(
            frameJpeg: ByteArray,
            width: Int,
            height: Int,
            roomLocation: String,
            telemetryContext: VisionTelemetryContext,
            activeCatalogDigest: String,
            useFastModel: Boolean
        ): Result<AiVisionFrameResult> = Result.success(
            AiVisionFrameResult(
                sceneSummary = "Offline fallback active",
                devices = emptyList(),
                usedFastModel = useFastModel,
                fromOfflineFallback = true
            )
        )

        override suspend fun lookupThreatIntel(query: String): Result<ThreatIntelResult> =
            Result.success(intelResponse)

        override suspend fun locateSafetyResources(
            query: String,
            latitude: Double?,
            longitude: Double?
        ): Result<SafetyLocatorResult> = Result.success(locatorResponse)
    }
}
