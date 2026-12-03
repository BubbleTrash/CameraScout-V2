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

- **Last Updated:** V2.1 real-device anti-false-positive & HUD label polish pushed to `main`.
- **Completed:**
  - **M1–M6 Full Revamp (PR #2 merged into `main`):** Toolchain/Gradle 9.3.1, Room v2 + offline-first Auth/Sync, AES-256 PDF, aligned Firestore rules, rotation-compensated magnetometer, bounded RF/BLE scanner, full-duplex ultrasonic sonar, near-IR & 160×120 strobe glint optics, upgraded AI + multi-modal fusion, ground-up Compose UI/UX + Covert Stealth mode, 355-case 5-tier E2E suite (**483 / 483** total Gradle tests + **62 / 62** Firestore emulator rule checks + Release R8/AppCheck audit + forensic audit all 100% green).
  - **GitHub Actions Android CI (`.github/workflows/android-ci.yml`):** Automated Debug APK build + downloadable `CameraScout-v2-debug-apk` artifact (30-day retention), 481+ unit/DAO/UI/E2E test pass, release AppCheck classpath leak check, and parallel 62-check Firebase Emulator Firestore rules job.
  - **V2.1 Real-Device Anti-False-Positive & HUD Fixes:**
    - Gated passive non-strobe `CAMERA_GLINT` on rear torch illumination (`CameraHudComponents.kt`) to eliminate ambient overhead-light specular false positives on glossy objects when torch/strobe are off.
    - Added neutral outer-ring guard (`outerMagentaCount <= 2 && outerMeanChroma <= 12`) in `RealTimeVisionAnalyzer.kt` so glossy purple/colored surfaces never false-trigger Near-IR emitter locks.
    - Hardened `OnDeviceVisionFallback.kt` to drop uncorroborated passive specular glints and stop fabricating `hasDarkApertureCore = true` / `"Dome / Turret CCTV"` without strobe or EM/RF corroboration.
    - Added vertical chip collision de-overlapping & 12dp edge margins in `TacticalScannerHudOverlay` (`CameraHudComponents.kt`).
    - Added regression tests in `RealTimeVisionAnalyzerTest.kt` and `VisionAiAndFallbackTest.kt`.
- **In Progress / Left Off At:**
  - Waiting on `GOOGLE_SERVICES_JSON` repo secret to enable live cloud Gemini Vision AI (`gemini-3.8-flash` / `gemini-3.5-flash-lite`) in CI APK builds so passive daytime cameras are visually recognized.
- **Next Steps:**
  1. Add Firebase `google-services.json` (for `com.aistudio.camerascout.vbxkqz`) to GitHub repo secret `GOOGLE_SERVICES_JSON` and re-run **Android CI & Downloadable Debug APK** to bake live Gemini Vision AI into the APK.
  2. Re-test the fresh APK on-device against both the gym kettlebells (zero false alerts) and the ceiling dome camera (live Gemini Vision detection).
