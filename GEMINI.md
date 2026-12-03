# CameraScout-V2 Project Context & Agent Instructions

## Project Overview

- **App Name:** CameraScout-V2
- **Purpose:** Offline-first Android counter-surveillance, hidden-camera & RF/EMF/acoustic audit tool with real-time near-IR & differential torch-strobe glint optics, rotation-compensated magnetometer, bounded Wi-Fi/BLE tracker scanner, full-duplex ultrasonic sonar, on-device + Gemini multimodal object fusion, Covert Stealth mode (OLED crimson/black + emission interlock + blackout veil), owner-scoped optional Firestore cloud sync, and AES-256 encrypted legal audit PDF export.
- **Tech Stack:** Kotlin 2.2.10 / Android SDK 36.1 (`minSdk 24`, `targetSdk 36`) / Gradle 9.3.1 (AGP 9.1.1, KSP 2.3.5) / Jetpack Compose (Material3, Navigation Compose) / CameraX 1.5.0 / Room 2.7.0 (SQLite v2 + `MIGRATION_1_2`) / DataStore Preferences 1.1.7 / Firebase BoM 34.17.0 (Auth, Firestore, Firebase AI, AppCheck) / Credential Manager + Google ID / iText7 7.2.5 (AES-256 PDF) / Robolectric 4.16.1 + JUnit 4 + Node.js (`node:test`) + Firebase Emulator Suite.

## Coding & Workflow Rules

1. Always inspect existing files and recent git commits before making changes. Active revamp work lives on branch **`revamp/camerascout-v2`** (`origin/main` has the GitHub Actions workflow commit `f03367e`—do not overwrite or force-push `main`).
2. Keep edits clean, modular, and consistent with existing project patterns:
   - Preserve AI Studio build/release config (`signingConfigs`, `secrets`, `googleServices`, `keep.xml`, single-database `firebase.json`).
   - Never commit secrets (`debug.keystore`, `google-services.json`, `.env`, `local.properties`, `node_modules/`, `*-debug.log`).
   - Never weaken assertions, use `Thread.sleep`, hijack JCA Provider priority 1, hardcode PDF passphrases, or fabricate telemetry (`-50 dBm`, `-48 dBm`, `0.0 µT`, `"San Francisco"`).
   - Keep `firebase-appcheck-debug` / `DebugAppCheckProviderFactory` strictly out of `releaseRuntimeClasspath` and release R8 outputs.
3. Run available build, lint, or test commands before committing:
   - Full debug build + unit/DAO/UI/E2E tests: `./gradlew assembleDebug :app:testDebugUnitTest --rerun`
   - Live Firebase Auth + Firestore rules & Kotlin emulator tests: `npx firebase-tools emulators:exec --only auth,firestore --project demo-no-project "node --test firestore.test.js && ./gradlew :app:testDebugUnitTest --tests 'com.example.data.repository.ScanLogRepositoryRuleTest' --rerun"`
   - Release R8 & AppCheck security check: `./gradlew :app:minifyReleaseWithR8` and `./gradlew :app:dependencies --configuration releaseRuntimeClasspath`
4. **Mandatory Progress Log Update:** Before opening a pull request or finishing any task, you MUST update the **Current Progress & State** section at the bottom of this `GEMINI.md` file with:
   - What you just completed
   - Any modified or newly created files
   - What remains to be done next

## Current Progress & State

- **Last Updated:** Initial setup (migrated from Google Antigravity — branch `revamp/camerascout-v2` at commit `7315910`)
- **Completed:**
  - **M1 (`3c374c2`):** Gradle 9.3.1 / AGP 9.1.1 / SDK 36.1 toolchain bootstrap, core contracts, debug/release AppCheck split, `UiTestTags`.
  - **M2 (`9d3ef24`):** Room v2 + `MIGRATION_1_2`, `FirebaseAuthSessionRepository` (offline-first `LocalGuest` + optional Google sign-in), durable offline-first `ScanLogStore` & `DeviceSignatureStore`, `PreferencesRepository`, `NetworkReconnectMonitor`, JCA-safe AES-256 `PdfGenerationService`, single-DB `firebase.json` + aligned `firestore.rules`.
  - **M3 (`36e306f`):** Physics-correct 50 Hz rotation-compensated `MagnetometerSensorManager`, bounded 8s `WirelessSpectrumScanner` + `BleTrackerParser` + `OuiVendorDatabase`, full-duplex `UltrasonicSonarManager` + CA-CFAR `UltrasonicEchoDsp` + `ProximityFluctuationEngine`, `CameraScoutLifecycleSensorCoordinator`.
  - **M4 (`7839a9e`):** `OpticalFilterConfigs`, `StrobeSessionController`, `OnDeviceVisionFallback`, upgraded `RealTimeVisionAnalyzer`, 160×120 max-pool `DifferentialStrobeGlintAnalyzer`, strobe-aware `OpticalHotspotTracker`, crash-free `buildHardwareZoomPresets`, `CameraFrameCaptureBuffer`, upgraded `AiObjectRecognitionService`, `DeviceSignatureMatcher`, `MultiModalFusionEngine`.
  - **M5 (`46d2a23`):** Ground-up Compose UI/UX revamp, 5 screen-scoped ViewModels + session-scoped `ViewModelStoreOwner`, `AppContainer`, Covert Stealth brightness/interlock/Blackout Veil, WCAG AA Daylight Audit theme, multi-weight fonts + `tnum`, XML vector icons, removal of legacy 1.41 MB JPEGs, monolithic ViewModel, and 9 legacy screens.
  - **Phase B E2E + Hardening (`7315910`):** Complete 38-file, **343-case 4-tier opaque-box E2E suite** under `app/src/test/java/com/example/e2e/` (`harness/`, `tier1/` 147 tests, `tier2/` 147 tests, `tier3/` 37 tests, `tier4/` 12 scenarios) plus 12 production hardening fixes (`ScanLogDao`, `DeviceSignatureDao`, `SignatureSyncCoordinator` tombstone anti-resurrection & listener sync; `ScanLogStore` sync; `AiObjectRecognitionService` safe JSON parsing; `CameraFrameCaptureBuffer` clean cancel; `PdfExportDialog` & `UnifiedScannerScreen` tuning sheet compact-360dp `Dialog` fix; IO-dispatched `DebouncedPreferenceWriter` & AI settings persistence).
  - **Verified Passing:** **467 / 467** runnable unit/DAO/UI/E2E tests pass (0 failed, 0 Kotlin compiler warnings) AND **M6 Gate A (Live Firebase Auth + Firestore Emulator)** passed **12 / 12** Node rule blocks (**62 / 62** checks in `firestore.test.js`) + **4 / 4** Kotlin `ScanLogRepositoryRuleTest` tests.
- **In Progress / Left Off At:**
  - Starting **Milestone M6 Gate B**: writing the **Tier 5 Adversarial Hardening** test suite at `app/src/test/java/com/example/e2e/tier5/Tier5AdversarialHardeningTest.kt` on branch `revamp/camerascout-v2` (paused cleanly with a clean working tree right after M6 Gate A passed).
- **Next Steps:**
  A. **Tier 5 Adversarial Hardening:** Create `app/src/test/java/com/example/e2e/tier5/Tier5AdversarialHardeningTest.kt` covering concurrent multi-owner Room/cloud races, SQL-injection/RTL
