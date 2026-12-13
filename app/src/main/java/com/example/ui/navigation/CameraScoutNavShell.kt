package com.example.ui.navigation

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.view.WindowManager
import androidx.activity.compose.BackHandler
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
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.HelpOutline
import androidx.compose.material.icons.filled.CameraEnhance
import androidx.compose.material.icons.filled.Memory
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import com.example.data.auth.ownerUserId
import com.example.data.preferences.ThemeMode
import com.example.data.preferences.UserPreferences
import com.example.di.AppContainer
import com.example.ui.UiTestTags
import com.example.ui.components.CovertBlackoutVeil
import com.example.ui.onboarding.FieldGuideSheet
import com.example.ui.reports.ReportsScreen
import com.example.ui.reports.ReportsViewModel
import com.example.ui.scanner.ScannerViewModel
import com.example.ui.scanner.UnifiedScannerScreen
import com.example.ui.sensors.SensorRadarViewModel
import com.example.ui.sensors.SensorsScreen
import com.example.ui.settings.SettingsScreen
import com.example.ui.settings.SettingsViewModel
import com.example.ui.signatures.SignatureDatabaseScreen
import com.example.ui.signatures.SignatureVaultViewModel
import com.example.ui.theme.CameraScoutTheme
import kotlinx.coroutines.launch

enum class PrimaryNavTab(
    val label: String,
    val icon: ImageVector,
    val testTag: String
) {
    SCAN("Scan", Icons.Default.CameraEnhance, UiTestTags.NAV_TAB_SCAN),
    SENSORS("Sensors", Icons.Default.Radar, UiTestTags.NAV_TAB_SENSORS),
    REPORTS("Reports", Icons.Default.Security, UiTestTags.NAV_TAB_REPORTS),
    SIGNATURES("Vault", Icons.Default.Memory, UiTestTags.NAV_TAB_SIGNATURES)
}

/**
 * Offline-first adaptive navigation shell for CameraScout V2 (M5).
 *
 * Architectural invariants:
 * - Launches directly into `UnifiedScannerScreen` in `LocalGuest` mode (zero mandatory auth wall).
 * - Holds onboarding display decision until DataStore's first emission arrives (`null` sentinel)
 *   eliminating the 1-frame onboarding flash for returning users.
 * - Zero high-frequency telemetry (50 Hz magnetometer / 30 Hz optical / sonar waveforms) is
 *   collected at the root shell; each of the 5 feature screens owns its own ViewModel keyed cleanly
 *   to `ownerUserId` so signing out clears all prior-user ViewModel state.
 * - Adapts automatically between bottom `NavigationBar` (`< 600.dp`) and leading `NavigationRail`
 *   (`>= 600.dp`), with Settings cleanly mounted in the TopAppBar (`top_bar_settings` + `top_bar_back`).
 * - Applies and restores real `WindowManager.LayoutParams.screenBrightness` for Covert Mode and
 *   Blackout Veil (restoring the pre-covert brightness on exit AND `ON_PAUSE`).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraScoutNavShell(
    container: AppContainer
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    // Low-frequency root flows ONLY (zero 50 Hz sensor recomposition storms!)
    val loadedPrefs: UserPreferences? by container.preferencesRepository.preferencesFlow
        .collectAsStateWithLifecycle(initialValue = null)
    val effectivePrefs = loadedPrefs ?: UserPreferences()
    val session by container.authSessionRepository.sessionState.collectAsStateWithLifecycle()
    val covertRuntime by container.covertRuntimeState.collectAsStateWithLifecycle()
    val statusMessage by container.statusMessage.collectAsStateWithLifecycle()

    var currentTab by rememberSaveable { mutableStateOf(PrimaryNavTab.SCAN) }
    var isSettingsOpen by rememberSaveable { mutableStateOf(false) }
    var manualGuideOpen by rememberSaveable { mutableStateOf(false) }

    // Never flash onboarding before DataStore has emitted its first real preference snapshot
    val showFieldGuide = (loadedPrefs != null && !loadedPrefs!!.hasCompletedOnboarding) || manualGuideOpen
    val covertPolicy = covertRuntime.policy

    // Apply & restore real Activity window screenBrightness under Covert Mode & ON_PAUSE
    val activity = remember(context) { context.findActivityOrNull() }
    val brightnessState = remember {
        object {
            var applied: Boolean = false
            var savedOriginal: Float = activity?.window?.attributes?.screenBrightness
                ?: WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        }
    }

    fun applyWindowBrightness(target: Float) {
        val win = activity?.window ?: return
        val lp = win.attributes
        if (lp.screenBrightness != target) {
            lp.screenBrightness = target
            win.attributes = lp
        }
    }

    fun syncWindowBrightness(policy: com.example.core.covert.CovertEffectivePolicy) {
        val win = activity?.window ?: return
        val target = policy.targetScreenBrightness
        if (policy.isCovertActive && target != null) {
            if (!brightnessState.applied) {
                brightnessState.savedOriginal = win.attributes.screenBrightness
                brightnessState.applied = true
            }
            applyWindowBrightness(target)
        } else if (brightnessState.applied) {
            applyWindowBrightness(brightnessState.savedOriginal)
            brightnessState.applied = false
        }
    }

    androidx.compose.runtime.SideEffect {
        if (lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
            syncWindowBrightness(covertPolicy)
        } else if (brightnessState.applied && !covertPolicy.isCovertActive) {
            applyWindowBrightness(brightnessState.savedOriginal)
            brightnessState.applied = false
        }
    }

    // Restore original brightness on ON_PAUSE and re-apply on ON_RESUME without re-registering on theme toggles
    DisposableEffect(lifecycleOwner, activity) {
        val observer = LifecycleEventObserver { _, event ->
            val currentPolicy = container.covertRuntimeState.value.policy
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    if (brightnessState.applied) {
                        applyWindowBrightness(brightnessState.savedOriginal)
                    }
                }
                Lifecycle.Event.ON_RESUME -> {
                    if (currentPolicy.isCovertActive) {
                        syncWindowBrightness(currentPolicy)
                    }
                }
                else -> {}
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            if (brightnessState.applied) {
                applyWindowBrightness(brightnessState.savedOriginal)
                brightnessState.applied = false
            }
        }
    }

    // System back button hierarchy
    BackHandler(enabled = covertPolicy.blackoutVeilActive || showFieldGuide || isSettingsOpen || currentTab != PrimaryNavTab.SCAN) {
        when {
            covertPolicy.blackoutVeilActive -> container.setBlackoutVeilActive(false)
            showFieldGuide -> {
                manualGuideOpen = false
                scope.launch { container.preferencesRepository.setHasCompletedOnboarding(true) }
            }
            isSettingsOpen -> isSettingsOpen = false
            else -> currentTab = PrimaryNavTab.SCAN
        }
    }

    CameraScoutTheme(themeMode = covertRuntime.themeMode) {
        // Dedicated session-scoped ViewModelStoreOwner so sign-out/account switches call onCleared()
        // and completely destroy all prior-user ViewModel state.
        key(session.ownerUserId) {
            val sessionStoreOwner = remember(session.ownerUserId) {
                object : androidx.lifecycle.ViewModelStoreOwner {
                    override val viewModelStore: androidx.lifecycle.ViewModelStore = androidx.lifecycle.ViewModelStore()
                }
            }
            DisposableEffect(sessionStoreOwner) {
                onDispose { sessionStoreOwner.viewModelStore.clear() }
            }

            androidx.compose.runtime.CompositionLocalProvider(
                androidx.lifecycle.viewmodel.compose.LocalViewModelStoreOwner provides sessionStoreOwner
            ) {
                val scannerViewModel: ScannerViewModel = viewModel(
                    key = "scanner_${session.ownerUserId}",
                    factory = viewModelFactory { initializer { ScannerViewModel(container) } }
                )
                val sensorsViewModel: SensorRadarViewModel = viewModel(
                    key = "sensors_${session.ownerUserId}",
                    factory = viewModelFactory { initializer { SensorRadarViewModel(container) } }
                )
                val reportsViewModel: ReportsViewModel = viewModel(
                    key = "reports_${session.ownerUserId}",
                    factory = viewModelFactory { initializer { ReportsViewModel(container) } }
                )
                val signaturesViewModel: SignatureVaultViewModel = viewModel(
                    key = "signatures_${session.ownerUserId}",
                    factory = viewModelFactory { initializer { SignatureVaultViewModel(container) } }
                )
                val settingsViewModel: SettingsViewModel = viewModel(
                    key = "settings_${session.ownerUserId}",
                    factory = viewModelFactory { initializer { SettingsViewModel(container) } }
                )

            Box(modifier = Modifier.fillMaxSize()) {
                BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                    val useNavigationRail = maxWidth >= 600.dp

                    Scaffold(
                        contentWindowInsets = WindowInsets.safeDrawing,
                        topBar = {
                            TopAppBar(
                                navigationIcon = {
                                    if (isSettingsOpen) {
                                        IconButton(
                                            onClick = { isSettingsOpen = false },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .semantics {
                                                    role = Role.Button
                                                    contentDescription = "Navigate back from Settings"
                                                }
                                                .testTag(UiTestTags.TOP_BAR_BACK)
                                        ) {
                                            Icon(
                                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                                contentDescription = "Back"
                                            )
                                        }
                                    }
                                },
                                title = {
                                    Column(
                                        verticalArrangement = Arrangement.Center
                                    ) {
                                        Row(
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(8.dp)
                                                    .clip(CircleShape)
                                                    .background(MaterialTheme.colorScheme.primary)
                                            )
                                            Text(
                                                text = if (isSettingsOpen) "SETTINGS" else "CAMERASCOUT",
                                                style = MaterialTheme.typography.titleMedium,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                        if (!isSettingsOpen) {
                                            Text(
                                                text = effectivePrefs.defaultRoomName,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary,
                                                maxLines = 1,
                                                softWrap = false,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.testTag(UiTestTags.TOP_BAR_ROOM_PILL)
                                            )
                                        }
                                    }
                                },
                                actions = {
                                    IconButton(
                                        onClick = { manualGuideOpen = true },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .semantics {
                                                role = Role.Button
                                                contentDescription = "Open Field Guide"
                                            }
                                            .testTag(UiTestTags.TOP_BAR_GUIDE)
                                    ) {
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.HelpOutline,
                                            contentDescription = "Open Field Guide",
                                            tint = MaterialTheme.colorScheme.onBackground
                                        )
                                    }

                                    IconButton(
                                        onClick = {
                                            val currentMode = container.covertRuntimeState.value.themeMode
                                            val nextMode = if (currentMode == ThemeMode.COVERT_STEALTH) {
                                                ThemeMode.TACTICAL_DARK
                                            } else {
                                                ThemeMode.COVERT_STEALTH
                                            }
                                            container.setThemeModeImmediate(nextMode)
                                        },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .semantics {
                                                role = Role.Button
                                                contentDescription = if (covertPolicy.isCovertActive) {
                                                    "Disable Covert Stealth Mode"
                                                } else {
                                                    "Enable Covert Stealth Mode"
                                                }
                                            }
                                            .testTag(UiTestTags.TOP_BAR_COVERT_TOGGLE)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.NightlightRound,
                                            contentDescription = "Toggle Covert Stealth Mode",
                                            tint = if (covertPolicy.isCovertActive) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onBackground
                                            }
                                        )
                                    }

                                    IconButton(
                                        onClick = { isSettingsOpen = !isSettingsOpen },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .semantics {
                                                role = Role.Button
                                                contentDescription = "Open Settings"
                                            }
                                            .testTag(UiTestTags.TOP_BAR_SETTINGS)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Settings,
                                            contentDescription = "Settings",
                                            tint = if (isSettingsOpen) {
                                                MaterialTheme.colorScheme.primary
                                            } else {
                                                MaterialTheme.colorScheme.onBackground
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
                            if (!useNavigationRail && !isSettingsOpen) {
                                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                                    PrimaryNavTab.entries.forEach { tab ->
                                        NavigationBarItem(
                                            selected = currentTab == tab,
                                            onClick = {
                                                isSettingsOpen = false
                                                currentTab = tab
                                            },
                                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                                            label = {
                                                Text(
                                                    text = tab.label,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 1,
                                                    softWrap = false,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                            },
                                            modifier = Modifier.testTag(tab.testTag)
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
                            if (useNavigationRail && !isSettingsOpen) {
                                NavigationRail(
                                    containerColor = MaterialTheme.colorScheme.surface,
                                    modifier = Modifier.fillMaxHeight()
                                ) {
                                    PrimaryNavTab.entries.forEach { tab ->
                                        NavigationRailItem(
                                            selected = currentTab == tab,
                                            onClick = {
                                                isSettingsOpen = false
                                                currentTab = tab
                                            },
                                            icon = { Icon(tab.icon, contentDescription = tab.label) },
                                            label = {
                                                Text(
                                                    text = tab.label,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    maxLines = 1,
                                                    softWrap = false
                                                )
                                            },
                                            modifier = Modifier.testTag(tab.testTag)
                                        )
                                    }
                                }
                            }

                            Column(modifier = Modifier.weight(1f).fillMaxHeight()) {
                                AnimatedVisibility(visible = statusMessage != null) {
                                    Surface(
                                        color = MaterialTheme.colorScheme.primaryContainer,
                                        shape = RoundedCornerShape(10.dp),
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 12.dp, vertical = 4.dp)
                                            .clickable { container.clearStatusMessage() }
                                            .testTag(UiTestTags.STATUS_SNACKBAR)
                                    ) {
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .padding(horizontal = 12.dp, vertical = 8.dp),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = statusMessage.orEmpty(),
                                                style = MaterialTheme.typography.labelMedium,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Spacer(Modifier.width(8.dp))
                                            Text(
                                                text = "OK",
                                                style = MaterialTheme.typography.labelLarge,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                }

                                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                                    if (isSettingsOpen) {
                                        SettingsScreen(viewModel = settingsViewModel)
                                    } else {
                                        when (currentTab) {
                                            PrimaryNavTab.SCAN -> UnifiedScannerScreen(
                                                viewModel = scannerViewModel,
                                                suppressPermissionPrompts = showFieldGuide
                                            )
                                            PrimaryNavTab.SENSORS -> SensorsScreen(viewModel = sensorsViewModel)
                                            PrimaryNavTab.REPORTS -> ReportsScreen(viewModel = reportsViewModel)
                                            PrimaryNavTab.SIGNATURES -> SignatureDatabaseScreen(
                                                viewModel = signaturesViewModel,
                                                onNavigateToScanner = {
                                                    isSettingsOpen = false
                                                    currentTab = PrimaryNavTab.SCAN
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 3-Step Non-Flashing Field Guide Sheet (sequenced BEFORE camera permission prompt)
                if (showFieldGuide) {
                    FieldGuideSheet(
                        onApplyPreset = { preset ->
                            scannerViewModel.selectFilterMode(preset)
                            container.postStatusMessage("Applied ${preset.label} preset.")
                        },
                        onComplete = {
                            manualGuideOpen = false
                            scope.launch { container.preferencesRepository.setHasCompletedOnboarding(true) }
                        }
                    )
                }

                // OLED #000000 Covert Blackout Veil (consumes single taps, double-tap wakes)
                if (covertPolicy.blackoutVeilActive) {
                    CovertBlackoutVeil(
                        onWake = { container.setBlackoutVeilActive(false) }
                    )
                }
            }
            }
        }
    }
}

private tailrec fun Context.findActivityOrNull(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivityOrNull()
    else -> null
}
