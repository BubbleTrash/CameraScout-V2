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

- **Last Updated:** Milestone M6 Complete — all M1–M6 milestones, 5-tier E2E suite (355 cases), live Firebase Emulator rules, Release R8/AppCheck security audit, and forensic audit 100% verified; PR opened from `revamp/camerascout-v2` into `main`.
- **Completed:**
  - **M1 (`3c374c2`):** Gradle 9.3.1 / SDK 36.1 toolchain, core contracts, debug/release AppCheck split, `UiTestTags`.
  - **M2 (`9d3ef24`):** Room v2 + `MIGRATION_1_2`, `LocalGuest` + Google Auth, offline-first `ScanLogStore` & `DeviceSignatureStore`, `PreferencesRepository`, `NetworkReconnectMonitor`, AES-256 `PdfGenerationService`, aligned `firestore.rules`.
  - **M3 (`36e306f`):** 50 Hz rotation-compensated `MagnetometerSensorManager`, bounded 8s `WirelessSpectrumScanner` + BLE/OUI parsers, full-duplex `UltrasonicSonarManager` + CA-CFAR `UltrasonicEchoDsp`, lifecycle coordinator.
  - **M4 (`7839a9e`):** Near-IR & 160×120 differential strobe glint optics, `OnDeviceVisionFallback`, `RealTimeVisionAnalyzer`, `CameraFrameCaptureBuffer`, `AiObjectRecognitionService`, `DeviceSignatureMatcher`, `MultiModalFusionEngine`.
  - **M5 (`46d2a23`):** Ground-up Compose UI/UX revamp, 5 screen ViewModels, `AppContainer`, Covert Stealth brightness/interlock/Blackout Veil, WCAG AA Daylight Audit theme, XML vector icons, legacy asset/screen removal.
  - **Phase B E2E + Hardening (`7315910`):** 38-file, **343-case 4-tier E2E suite** (`app/src/test/java/com/example/e2e/`) + 12 production hardening fixes (tombstone anti-resurrection, listener synchronization, safe AI JSON parsing, compact-360dp `Dialog` fixes, IO-dispatched preference writes).
  - **Milestone M6 — Tier 5 Adversarial Hardening, Release R8 Security Audit & Final Verification:**
    - Added 12-case **Tier 5 Adversarial Hardening** suite at `app/src/test/java/com/example/e2e/tier5/Tier5AdversarialHardeningTest.kt` (concurrent multi-owner Room/cloud races, SQL-injection/RTL/oversized Unicode payloads, `tr-TR`/`de-DE`/`ar-SA` locales, rapid Covert lifecycle + Blackout Veil interleaving, malformed/zero-byte/NaN/Inf sensor/optical/acoustic inputs, legacy unknown Room enums, concurrent Unicode-passphrase AES-256 PDF exports, hostile AI JSON/HTML responses, rapid account-switch storms, bulk category signature toggle + matcher, 250-log Privacy Posture & covert alert bounds, recycled-bitmap/cancel capture races).
    - **Full Debug & Unit/DAO/UI/E2E Pass:** **483 / 483** total Gradle tests passed (**479 / 479** runnable in `:app:testDebugUnitTest` including **355 / 355** E2E across Tiers 1–5 + **124 / 124** M1–M5 tests, plus **4 / 4** live emulator `ScanLogRepositoryRuleTest`), 0 failed, **0 Kotlin compiler warnings**.
    - **Live Firebase Auth + Firestore Emulator Pass:** **12 / 12** Node rule blocks (**62 / 62** checks in `firestore.test.js`) + **4 / 4** Kotlin `ScanLogRepositoryRuleTest` passed.
    - **Release R8 & AppCheck Security Audit Pass:** `:app:minifyReleaseWithR8` succeeded (`73 MB` `mapping.txt`); **zero** `firebase-appcheck-debug` or `DebugAppCheckProviderFactory` references in `releaseRuntimeClasspath` or R8 mapping (only `firebase-appcheck:19.4.0` + `firebase-appcheck-recaptcha:19.2.0`).
    - **Forensic & AI Studio Audit Pass:** Zero tracked secrets or legacy files; `signingConfigs`, `secrets`, `googleServices`, `app/src/main/res/raw/keep.xml`, and single-database `firebase.json` intact.
- **In Progress / Left Off At:**
  - All M1–M6 revamp deliverables complete and pushed on `revamp/camerascout-v2`; Pull Request opened into `main` awaiting user review/merge.
- **Next Steps:**
  1. Review and merge the `revamp/camerascout-v2` → `main` Pull Request on `BubbleTrash/CameraScout-V2`.
  2. (Optional) Set `gemini_debug: false` in `.github/workflows/gemini-agent.yml` if running future long GitHub Actions Gemini CLI runs so `$GITHUB_STEP_SUMMARY` stays under GitHub's 1 MB limit.
  3. (Optional) Perform on-device hardware smoke validation on a physical Android device (rear near-IR/strobe torch optics, live BLE/Wi-Fi scan, and full-duplex ultrasonic speaker/mic ranging).
