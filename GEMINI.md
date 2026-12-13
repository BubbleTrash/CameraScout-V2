# CameraScout-V2 Project Context & Agent Instructions

## Project Overview

- **App Name:** CameraScout-V2
- **Purpose:** Offline-first Android counter-surveillance & hidden-camera audit app featuring near-IR and differential torch-strobe glint detection, rotation-compensated magnetometer, bounded Wi-Fi/BLE tracker scanner, full-duplex ultrasonic sonar, on-device + Gemini multimodal fusion, Covert Stealth mode (OLED crimson/black, emission interlock, blackout veil), owner-scoped optional Firestore sync, and AES-256 encrypted audit PDF export.
- **Tech Stack:** Kotlin 2.2.10 / Android SDK 36.1 (`minSdk 24`, `targetSdk 36`) / Gradle 9.3.1 (AGP 9.1.1, KSP 2.3.5) / Jetpack Compose (Material3) / CameraX 1.5.0 / Room 2.7.0 / DataStore 1.1.7 / Firebase BoM 34.17.0 (Auth, Firestore, AI, AppCheck) / iText7 7.2.5 / Robolectric 4.16.1 + JUnit 4 + Node.js (`node:test`) + Firebase Emulator Suite.

## Coding & Workflow Rules

1. **Model Requirement:** Always use the **`gemini-4-neon`** model (`GEMINI_MODEL: 'gemini-4-neon'` / `gemini_model: 'gemini-4-neon'` in `.github/workflows/gemini-agent.yml` and `.gemini/agents/*.md`) for the main agent and every spawned subagent—never switch or downgrade to another model.
2. **Parallel Subagent Orchestration:** Spawn as many parallel subagents as needed for the job rather than running everything serially on one thread. Delegate concurrently across built-in subagents (`codebase_investigator`, `generalist`) and project specialists in `.gemini/agents/` (`android-implementer`, `test-engineer`, `security-r8-auditor`), keeping write scopes disjoint and coordinating shared Gradle builds cleanly.
3. Always inspect existing files and recent git commits before making changes. Active revamp work lives on branch **`revamp/camerascout-v2`** (`origin/main` hosts `.github/workflows/gemini-agent.yml`, `.gemini/agents/`, and `GEMINI.md`—never force-push `main`).
4. Keep edits clean, modular, and consistent with existing project patterns:
   - Preserve AI Studio config (`signingConfigs`, `secrets`, `googleServices`, `keep.xml`, single-database `firebase.json`).
   - Never commit secrets (`debug.keystore`, `google-services.json`, `.env`, `local.properties`, `node_modules/`, `*-debug.log`) or transient `.gemini/settings.json` / `.gemini/commands/` / `.gemini/telemetry.log` files.
   - Never weaken assertions, use `Thread.sleep`, hijack JCA priority 1, hardcode PDF passphrases, fabricate telemetry (`-50 dBm`, `-48 dBm`, `0.0 µT`, `"San Francisco"`), or allow `firebase-appcheck-debug` in `releaseRuntimeClasspath`.
5. Run available build, lint, or test commands before committing:
   - Debug build + all unit/DAO/UI/E2E tests: `./gradlew assembleDebug :app:testDebugUnitTest --rerun`
   - Firebase Emulator rules + Kotlin rule tests: `npx firebase-tools emulators:exec --only auth,firestore --project demo-no-project "node --test firestore.test.js && ./gradlew :app:testDebugUnitTest --tests 'com.example.data.repository.ScanLogRepositoryRuleTest' --rerun"`
   - Release R8 + AppCheck audit: `./gradlew :app:minifyReleaseWithR8` and `./gradlew :app:dependencies --configuration releaseRuntimeClasspath`
6. **Mandatory Progress Log Update:** Before opening a pull request or finishing any task, you MUST update the **Current Progress & State** section at the bottom of this `GEMINI.md` file with:
   - What you just completed
   - Any modified or newly created files
   - What remains to be done next

## Current Progress & State

- **Last Updated:** CameraScout V2.2 complete & pushed to `main` (**501 / 501** total Gradle tests + **62 / 62** Firestore emulator rule checks + clean `releaseRuntimeClasspath` AppCheck audit, zero compiler warnings).
- **Completed:**
  - **M1–M6 Full Revamp (PR #2 merged into `main`)** & **V2.1 Real-Device Anti-False-Positive Polish (`78b9b96`)**.
  - **V2.2 Major Upgrades (All 6 Implemented & Verified):**
    1. **CI Flake Fixes + Node 24 Modernization + Seamless In-Place APK Signing:** Fixed `CameraScoutNavShell.kt` paused-activity `SideEffect` brightness race (`Tier5:e2e_t5_04`), eliminated initial-push vs. debounce race in `ScenarioCCorruptedPrefsNetworkDropTest.kt`, hardened `OfflineFirstScanLogRepository.startCloudSync` / `SignatureSyncCoordinator` cloud collectors & `CameraScoutE2eRule` coroutine-drain before `database.close()` (`Tier3:e2e_t3_14`), and upgraded `.github/workflows/android-ci.yml` to fully Node 24-native actions (`checkout@v5`, `setup-java@v5`, `setup-node@v5`, `setup-gradle@v6`, `upload-artifact@v7`) with `GEMINI_API_KEY` + persistent `DEBUG_KEYSTORE_BASE64` secret support.
    2. **Direct Gemini Vision API Key (BYOK — No Firebase Required):** Added Android Keystore AES-256-GCM `ApiKeyVault.kt`, pure `HttpURLConnection` `DirectGeminiVisionClient.kt`, live `VisionAiBackend` routing in `AiObjectRecognitionService.kt`, HUD engine badge (`SCANNER_VISION_BACKEND_PILL`), and Settings BYOK key card (`SETTINGS_GEMINI_KEY_CARD`).
    3. **100% Offline Passive Dome Camera Vision:** Added pure-Kotlin concentric dark-aperture + neutral-housing classifier (`OfflineOpticalCameraClassifier.kt`) wired into `OnDeviceVisionFallback.kt` to detect passive daytime white/silver ceiling dome cameras offline (`$0` API cost) while rejecting walls, doors, and glossy colorful kettlebells.
    4. **LAN / Wi-Fi Subnet Hidden Camera Discovery:** Added bounded 8-second RFC-1918 `/24` TCP probe + `NsdManager` mDNS scanner (`LanCameraScanner.kt`) detecting RTSP (`:554`), Hikvision (`:8000`), Dahua (`:37777`), ONVIF (`:8899`), ESP32-CAM, and MJPG-Streamer endpoints while ignoring benign devices; wired into `SensorRadarViewModel` & `SensorsScreen` (`LAN_SWEEP_CARD`).
    5. **Captured Annotated Photo Evidence + Room v2→v3 + AES-256 PDF Exhibits:** Added `EvidencePhotoStore.kt`, Room `version = 3` + `MIGRATION_2_3` + exported `3.json`, Firestore-`@Exclude` `evidenceImagePath`, auto-capture on scanner save, `64dp` thumbnails on Report cards, and iText7 embedded **"CAPTURED VISUAL EVIDENCE EXHIBITS"** inside AES-256 encrypted PDF dossiers.
    6. **Guided Room Sweep Checklists + Live EMF Hot/Cold Trend + Glint Strobe Hint:** Added `GuidedRoomSweep.kt` (4 environment presets, interactive checkboxes, reset), `ProximityTrendTracker.kt` (30-sample rolling sparkline + `Getting Closer ↑` / `Steady →` / `Moving Away ↓` badge), and 1-tap `SCANNER_GLINT_STROBE_HINT` pill in Glint mode.
  - **Verification:** **501 / 501** total Gradle tests passed (**497 / 497** runnable in `:app:testDebugUnitTest` including 16 new `CameraScoutV22UpgradesTest` cases + **4 / 4** live emulator `ScanLogRepositoryRuleTest`), **12 / 12** Node Firestore rule suites (**62 / 62** checks), zero Kotlin warnings, zero `firebase-appcheck-debug` on `releaseRuntimeClasspath`.
- **In Progress / Left Off At:**
  - All V2.2 upgrades verified and pushed to `main`; Android CI building fresh downloadable V2.2 APK (`CameraScout-v2-debug-apk`) with persistent `DEBUG_KEYSTORE_BASE64` signing.
- **Next Steps:**
  1. Download and install the fresh V2.2 `CameraScout-v2-debug-apk` from the green GitHub Actions run onto your Android phone (one-time uninstall of prior ephemeral APK; all future builds will upgrade in-place!).
  2. Test offline passive dome detection, LAN RTSP/ONVIF camera sweep on local Wi-Fi, Guided Room Sweep, EMF Hot/Cold sparkline, photo evidence + encrypted PDF exhibits, and optionally enter a Gemini API key in **Settings → Direct Gemini Vision AI (BYOK)** for live cloud Gemini Vision without Firebase.
