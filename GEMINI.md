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

- **Last Updated:** Initial setup (migrated from Google Antigravity — branch `revamp/camerascout-v2` at commit `7315910`)
- **Completed:**
  - **M1 (`3c374c2`):** Gradle 9.3.1 / SDK 36.1 toolchain, core contracts, debug/release AppCheck split, `UiTestTags`.
  - **M2 (`9d3ef24`):** Room v2 + `MIGRATION_1_2`, `LocalGuest` + Google Auth, offline-first `ScanLogStore` & `DeviceSignatureStore`, `PreferencesRepository`, `NetworkReconnectMonitor`, AES-256 `PdfGenerationService`, aligned `firestore.rules`.
  - **M3 (`36e306f`):** 50 Hz rotation-compensated `MagnetometerSensorManager`, bounded 8s `WirelessSpectrumScanner` + BLE/OUI parsers, full-duplex `UltrasonicSonarManager` + CA-CFAR `UltrasonicEchoDsp`, lifecycle coordinator.
  - **M4 (`7839a9e`):** Near-IR & 160×120 differential strobe glint optics, `OnDeviceVisionFallback`, `RealTimeVisionAnalyzer`, `CameraFrameCaptureBuffer`, `AiObjectRecognitionService`, `DeviceSignatureMatcher`, `MultiModalFusionEngine`.
  - **M5 (`46d2a23`):** Ground-up Compose UI/UX revamp, 5 screen ViewModels, `AppContainer`, Covert Stealth brightness/interlock/Blackout Veil, WCAG AA Daylight Audit theme, XML vector icons, legacy asset/screen removal.
  - **Phase B E2E + Hardening (`7315910`):** 38-file, **343-case 4-tier E2E suite** (`app/src/test/java/com/example/e2e/`) + 12 production hardening fixes (tombstone anti-resurrection, listener synchronization, safe AI JSON parsing, compact-360dp `Dialog` fixes, IO-dispatched preference writes).
  - **Verified Passing:** **467 / 467** runnable unit/DAO/UI/E2E tests (0 failed, 0 warnings) + **M6 Gate A** live Firebase Emulator (**12 / 12** Node suites / **62 / 62** rule checks + **4 / 4** Kotlin `ScanLogRepositoryRuleTest`).
- **In Progress / Left Off At:**
  - Starting **Milestone M6 Gate B**: creating the **Tier 5 Adversarial Hardening** suite (`app/src/test/java/com/example/e2e/tier5/Tier5AdversarialHardeningTest.kt`) on branch `revamp/camerascout-v2`.
- **Next Steps:**
  1. **Tier 5 Adversarial Hardening:** Implement and pass `app/src/test/java/com/example/e2e/tier5/Tier5AdversarialHardeningTest.kt` (concurrent multi-owner Room/cloud races, SQL-injection/RTL/oversized Unicode payloads, `tr-TR`/`de-DE`/`ar-SA` locales, rapid Covert lifecycle + Blackout Veil interleaving, malformed/zero-byte sensor/AI buffers, legacy unknown Room enums, concurrent Unicode-passphrase PDF exports, account-switch storms, and recycled-bitmap capture races). Fix any real defects uncovered.
  2. **Release R8 & AppCheck Security Audit:** Run `./gradlew :app:minifyReleaseWithR8` and `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` and confirm zero `firebase-appcheck-debug` / `DebugAppCheckProviderFactory` references in release outputs.
  3. **Forensic Audit & Final Verification:** Verify clean `git status` / `git ls-files` (zero tracked secrets or legacy files, intact AI Studio config) and re-run full `./gradlew assembleDebug :app:testDebugUnitTest --rerun` + Firebase Emulator rules suite.
  4. **Commit, Push & Open PR:** Update this `GEMINI.md` progress log, push to `origin/revamp/camerascout-v2`, and open a Pull Request from `revamp/camerascout-v2` into `main` on `BubbleTrash/CameraScout-V2`.
