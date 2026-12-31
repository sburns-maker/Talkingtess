# Mini TESS v2.9.1 — Release & Verification Report

**Date:** 2026-12-31  
**Branch:** `android-mini-tess-v2.9.1` (branched from `android-mini-tess-v2.9.0` at `0ddd398f549b68bd010e3bbd03aaa9f7b4698f9c`, locally tagged `rollback-pre-v2.9.1`)  
**Prerelease Tag:** `v2.9.1-mini-tess-pre1`  
**APK Branch:** `release-apk-v2.9.1-pre1`  
**Target Hardware:** Samsung Galaxy S20 FE 5G (`SM-G781` series) in a custom 3D-printed pan/tilt enclosure with optional ESP32 + dual MG90S servos

> **Important Verification Boundary:** All checks reported in this document were executed in the cloud Linux build environment (JVM unit tests, simulated actuator transport, Python/Node regression suites, static APK/ELF audits, and live HTTPS endpoint probes). **Physical Samsung Galaxy S20 FE (`SM-G781`) testing and physical ESP32 + MG90S servo hardware testing have NOT been performed in this session.**

---

## 1. Release Artifact & Signing Identity

| Field | Value |
| --- | --- |
| Filename | `TalkingTess-v2.9.1-mini-tess-arm64-signed.apk` |
| Exact Size | `36,606,987` bytes |
| APK SHA-256 | `4f382c7653a2b3668b2046676db097d6c39badb258e9bb4f4311a0b9a377bc9e` |
| Package ID | `com.talkingtess.avatar` |
| `versionCode` | `20901` |
| `versionName` | `2.9.1` |
| `minSdkVersion` | `26` (Android 8.0) |
| `targetSdkVersion` / `compileSdkVersion` | `35` (Android 15) |
| ABI | `arm64-v8a` (17 `.so` files, `51,189,016` bytes uncompressed) |
| Signing Certificate DN | `CN=TalkingTess, OU=AvatarV2, O=TalkingTess, L=Local, ST=NA, C=US` |
| Signing Cert SHA-256 | `15cd983e3e5f3807107207ad9742d8d1f0acf77c62e33ec9b51e3770b79a9cff` |
| Signing Cert SHA-1 | `c0106db8a26c11fff0720b71cf1449318e31e7ff` |
| Signing Cert MD5 | `cf8df9143a9d4245a83631c78b675076` |
| In-place Upgrade Compatibility | Matches v2.7.0 / v2.8.x / v2.9.0 package ID and signing certificate; preserves `talkingtess_v2.sqlite` (`DB_VERSION = 1`), `talkingtess_v2_prefs`, and downloaded Qwen/Kokoro/Whisper models. |

Direct downloads (orphan APK branch):
- APK: `https://github.com/sburns-maker/Talkingtess/raw/release-apk-v2.9.1-pre1/TalkingTess-v2.9.1-mini-tess-arm64-signed.apk`
- Checksums: `https://github.com/sburns-maker/Talkingtess/raw/release-apk-v2.9.1-pre1/SHA256SUMS.txt`

Untouched baseline branches:
- `main`: `d68af418af8ea63dff95d438f6959d4009fdbae7`
- `android-mini-tess-v2.7.0`: `28d69a9127b24fe5bc671f3cc0ca111fd0313856`
- `android-mini-tess-v2.9.0`: `0ddd398f549b68bd010e3bbd03aaa9f7b4698f9c` (rollback tag `rollback-pre-v2.9.1`)
- `android/third_party/llama.cpp` submodule: `80d05b1e6341d6b2c40833417e9b9ce9ea82d3b7` (CPU-only ARM64 build preserved)

---

## 2. Milestone Summary

1. **`f8c0256` — Expressive 2D AMOLED Face & S20 FE Framing (`[skip ci]`):**
   - Expanded `RobotExpression` to 17 states (`NEUTRAL`, `LISTENING`, `THINKING`, `SPEAKING`, `HAPPINESS`, `EXCITEMENT`, `SKEPTICISM`, `SARCASM`, `EYE_ROLL`, `AMUSEMENT`, `CONFUSION`, `CONCERN`, `ANNOYANCE`, `SURPRISE`, `BOREDOM`, `SLEEPINESS`, `SLEEP`) and updated `pickImmediateExpression`.
   - Added kinematics in `RobotFacePose.kt`, `DeskDisplayPolicy` frame pacing (`EXCITEMENT` = 16 ms, `SLEEPINESS` = 50 ms), and exhaustive actuator command mappings in `DeviceProfileAndActuator.kt`.
   - Simplified `RobotFaceScreen.kt` to a clean full-screen true AMOLED `#000000` 2D face with auto-hiding controls (6 s timeout behind `•••`) and always-visible `MIC` / `CAM` privacy indicator pills.
   - Bumped `versionCode = 20901`, `versionName = "2.9.1"`.
2. **`ab56773` — Recurring Topic Memory, News Caching & v2.9.1 Settings (`[skip ci]`):**
   - Added v2.9.1 `CompanionSettings` fields in `TessMemoryStore.kt` (autonomy toggle & cooldown, news polling interval, ESP32 simulation/BLE mode, configurable GPIO pins, limits, offsets, inversions, max speed, calibration flag, and `esp32LiveArmed`).
   - Enforced cold-start safety invariant: `esp32LiveArmed` always resets to `false` on process start.
   - Added `MemoryRecall.detectRecurringTopics(...)` and wired it into `TessBrain.kt` for both local streaming and message construction.
   - Added `NewsHeadline.formattedAge`, `NewsCacheSnapshot`, thread-safe `NewsRadar.findWithCache(...)` (TTL reuse + transient-outage fallback cache), `attributionWithTimestamp(...)`, and time-of-day opener variant while keeping v2.9.0 opener tests green.
3. **`3772447` — Modular ESP32 BLE Controller, Simulator, E-STOP & Firmware (`[skip ci]`):**
   - Added optional BLE permissions (`BLUETOOTH`/`BLUETOOTH_ADMIN` `maxSdkVersion="30"`, `BLUETOOTH_SCAN` `neverForLocation`, `BLUETOOTH_CONNECT`) and `<uses-feature android:name="android.hardware.bluetooth_le" android:required="false" />`.
   - Added `ServoCalibrationConfig` and `TESS1 ESTOP` / `TESS1 RESUME` protocol encoding/parsing in `DeviceProfileAndActuator.kt`.
   - Added `HeadMotionController.kt` with `SimulatedHeadActuatorTransport` (default ON), `HeadGestureEngine` (`NOD`, `SHAKE`, `CURIOUS_TILT`, `GREETING_PERK`, idle micro-sway, speech-sync pitch bob), calibration lock, deadband, rate limiting, thermal idle suppression, and `emergencyStop()` latch.
   - Ported `AndroidBleHeadActuator.kt` (425 lines) from `origin/android-mini-tess-v2.8.0`.
   - Added `firmware/esp32_mini_tess_servos/esp32_mini_tess_servos.ino` with safe detached boot, configurable `PIN_PAN_SERVO`/`PIN_TILT_SERVO` macros, 50 Hz ramping, 4 s idle detach, and `ESTOP`/`RESUME` latch.
4. **`151f063` — Autonomy Scheduler, Hardware Calibration UI & Privacy Indicators (`[skip ci]`):**
   - Added `AutonomyScheduler.kt` (master toggle, cooldowns, `NEUTRAL -> BOREDOM -> SLEEPINESS -> SLEEP` progression, quiet hours, thermal deferral, recurring-topic callbacks, news-triggered alerts, anti-repetition).
   - Wired `AndroidBleHeadActuatorTransport`, `HeadMotionController`, `AutonomyScheduler`, `NewsRadar.findWithCache`, configurable `newsPollIntervalMinutes`, contextual gestures, E-STOP, and `bleActuator.release()` into `TessViewModel.kt`.
   - Added 1-tap red `E-STOP` pill (when armed) / `ESTOP` badge (when latched) and `autonomyEnabled` switch in `RobotFaceScreen.kt`.
   - Added Autonomy & News Scheduler controls and full ESP32 Pan/Tilt Enclosure configuration panel in `VideoCallScreen.kt` (runtime Android 12+ BLE permission launcher, Scan/Connect/Disconnect, pin inputs, neutral trim, max speed, axis invert, jog/center/gesture test buttons, Calibrated/Arm switches, `EMERGENCY STOP` / `Clear E-STOP`, live simulated yaw/pitch readout).
5. **Milestone 5 (this commit) — Tests, Documentation & Report (`[skip ci]`):**
   - `android/app/src/test/java/com/talkingtess/avatar/MiniTessV291Test.kt`
   - `docs/ESP32_INTEGRATION_V2_9_1.md`
   - `docs/CONFIGURATION_V2_9_1.md`
   - `docs/MINI_TESS_V2_9_1_REPORT.md`
   - `CHANGELOG.md`

Diff summary from `0ddd398..151f063` (code milestones): `15 files changed, 2541 insertions(+), 353 deletions(-)`.

---

## 3. Automated Verification Results (Build / JVM / Simulated / Live Feeds)

### 3.1 Gradle Build, Lint & Signing (`android/build-signed-hotfix.sh`)
- Command ran `:app:testDebugUnitTest`, `:app:lintVitalRelease`, `:app:assembleRelease`, and `apksigner verify`.
- Result: **EXIT 0** (54s, 81 tasks).
- Warning observed: non-fatal deprecation warning for `LocalLifecycleOwner` in `android/app/src/main/java/com/talkingtess/avatar/ui/RobotFaceScreen.kt:118` (imported on line 70).

### 3.2 Android JVM Unit Tests (Exact JUnit XML Totals)
**Total:** `23` suites, **`91` tests, `91` passed, `0` failures, `0` errors, `0` skipped**

| Suite | Tests | Failures | Errors | Skipped | Time |
| --- | ---: | ---: | ---: | ---: | ---: |
| `AudioFormantAndTtsFallbackTest` | 2 | 0 | 0 | 0 | 0.109s |
| `CloudAccelerationAndBudgetTest` | 2 | 0 | 0 | 0 | 0.553s |
| `FacialAnimationControllerTest` | 7 | 0 | 0 | 0 | 0.033s |
| `InterruptionAndAudioQueueV27Test` | 2 | 0 | 0 | 0 | 0.178s |
| `LatencyBenchmarkAndRoutingTest` | 5 | 0 | 0 | 0 | 2.23s |
| `LipSyncEngineTest` | 2 | 0 | 0 | 0 | 0.01s |
| `LivingAvatarV23Test` | 4 | 0 | 0 | 0 | 0.011s |
| **`MiniTessV291Test`** | **5** | **0** | **0** | **0** | **0.287s** |
| `MiniTessV29Test` | 7 | 0 | 0 | 0 | 0.305s |
| `NewsMatchRulesTest` | 9 | 0 | 0 | 0 | 0.101s |
| `ReflexSystemAndCacheTest` | 4 | 0 | 0 | 0 | 0.024s |
| `RobotCommandsTest` | 2 | 0 | 0 | 0 | 0.004s |
| `RobotExpressionsAndHardwareTest` | 4 | 0 | 0 | 0 | 0.003s |
| `RobotFacePoseTest` | 2 | 0 | 0 | 0 | 0.0s |
| `RobotInitiativeTest` | 3 | 0 | 0 | 0 | 0.001s |
| `TessBrainAndMemoryTest` | 4 | 0 | 0 | 0 | 0.214s |
| `VadEchoAndCooldownTest` | 4 | 0 | 0 | 0 | 0.008s |
| `llm.LocalAiRoutingAndLifecycleTest` | 4 | 0 | 0 | 0 | 0.025s |
| `llm.ModelDownloadManagerTest` | 4 | 0 | 0 | 0 | 0.076s |
| `llm.Qwen3PromptAndStreamTest` | 5 | 0 | 0 | 0 | 0.013s |
| `speech.SpeechTextPreprocessorAndAudioTest` | 4 | 0 | 0 | 0 | 0.024s |
| `speech.VoiceModelDownloadManagerTest` | 3 | 0 | 0 | 0 | 0.23s |
| `speech.VoiceQueueAndFallbackTest` | 3 | 0 | 0 | 0 | 0.002s |

`MiniTessV291Test` covers: all 12+ expressive face states and kinematics, recurring-topic detection, news caching/outage-fallback/timestamps, simulated ESP32 safety locks/calibration/gestures/E-STOP/disconnect recovery, and `AutonomyScheduler` progression/thermal deferral/cooldowns/10,000-tick stability.

### 3.3 Legacy/Cross-Platform Regressions
- Python regression tests: **28/28 passed**.
- Node regression tests: **7/7 passed** + `node tests/check-ui.mjs` passed.

### 3.4 APK Static & Native Library Audit
- `aapt2 dump badging`: verified `com.talkingtess.avatar`, `versionCode='20901'`, `versionName='2.9.1'`, `minSdkVersion:'26'`, `targetSdkVersion:'35'`, `compileSdkVersion='35'`, `native-code: 'arm64-v8a'`, optional BLE permissions (`BLUETOOTH`/`BLUETOOTH_ADMIN` `maxSdkVersion='30'`, `BLUETOOTH_SCAN` `neverForLocation`, `BLUETOOTH_CONNECT`), and `android.hardware.bluetooth_le` with `required="false"`.
- `apksigner verify --print-certs`: verified APK Signature Scheme v2 certificate SHA-256 = `15cd983e3e5f3807107207ad9742d8d1f0acf77c62e33ec9b51e3770b79a9cff`.
- Forbidden asset check (`unzip -l` grep for `filament`, `\.glb`, `\.onnx`, `\.gguf`, `\.tar\.bz2`, `studio_backdrop`, `tess_safe_portrait`): **CLEAN — zero forbidden assets found**.
- Native libraries (`lib/arm64-v8a/`, 17 `.so` files, `51,189,016` bytes uncompressed):
  - `libandroidx.graphics.path.so`, `libc++_shared.so`, `libggml-base.so`, `libggml-cpu-android_armv{8.0_1,8.2_1,8.2_2,8.6_1,9.0_1,9.2_1,9.2_2}.so`, `libggml.so`, `libimage_processing_util_jni.so`, `libllama.so`, `libmlkitcommonpipeline.so`, `libsherpa-onnx-jni.so`, `libsurface_util_jni.so`, `libtess_llama.so`.
- `llvm-readelf -d` (`NEEDED`) audit: **zero references** to Vulkan, Filament, OpenGL (note: `libmlkitcommonpipeline.so` links system `libEGL.so`/`libGLESv2.so` as standard ML Kit transitive deps), or `libOpenCL`.

### 3.5 Live Endpoint Verification (Cloud Build VM — 2026-12-31)

| Endpoint | Result | Size | Latency | Notes |
| --- | --- | ---: | ---: | --- |
| BBC News RSS (`feeds.bbci.co.uk`) | `HTTP 200` | 25,404 bytes | 214 ms | Accessible, valid RSS feed |
| The Guardian RSS (`theguardian.com`) | `HTTP 200` | 148,327 bytes | 92 ms | Accessible, valid RSS feed |
| CNN News Sitemap (`cnn.com/sitemap/news.xml`) | `HTTP 200` | 78,139 bytes | 105 ms | Accessible HTTPS news sitemap |
| Open-Meteo Geocoding (`Seattle`) | `HTTP 200` | 848 bytes | 553 ms | `match=Seattle` |
| Open-Meteo Forecast (`47.6062,-122.3321`) | **`HTTP 429 Too Many Requests`** | — | 149 ms | Rate-limited on shared cloud VM IP |
| DuckDuckGo Instant Answer (`quantum computing`) | `HTTP 202` | 5,337 bytes | 140 ms | `heading='Quantum computing'`, `abstract_len=957` |
| Wikipedia REST Summary (`Quantum_computing`) | `HTTP 200` | 2,971 bytes | 80 ms | `title='Quantum computing'`, `extract_len=585` |

---

## 4. What Is NOT Verified (Requires Physical Hardware)

- Physical installation and in-place upgrade over v2.7.0 / v2.9.0 on Samsung Galaxy S20 FE (`SM-G781`).
- Real-device AMOLED visual appearance, burn-in drift, touch auto-hide responsiveness, and sustained thermal/battery behavior inside the 3D-printed enclosure.
- On-device Qwen GGUF inference speed, Kokoro neural TTS synthesis latency, audible speaker playback, Android SpeechRecognizer/offline microphone pickup, echo rejection, and Alexa rivalry behavior in a real room.
- Flashing `firmware/esp32_mini_tess_servos/esp32_mini_tess_servos.ino` onto a physical ESP32 board, BLE pairing on Android 11–14, servo GPIO pin assignments against actual wiring, mechanical pan/tilt limits, load torque/current draw, stall safety, and physical E-STOP responsiveness.

---

## 5. Known Issues & Limitations

1. **Unverified physical S20 FE & ESP32 hardware:** See Section 4 above. Keep `esp32SimulatedMode = true` until physical wiring, GPIO pins, and mechanical limits are verified against your enclosure.
2. **Open-Meteo Forecast rate limit (`HTTP 429`) on shared VM IP:** Live check from the cloud VM received HTTP 429 (`Too Many Requests`) while Geocoding succeeded (`HTTP 200`). On a residential phone IP Open-Meteo normally serves unauthenticated requests within its free-tier quota; transient 429s fall back cleanly without crashing.
3. **DuckDuckGo Instant Answer returns `HTTP 202`:** Returned valid JSON (`heading='Quantum computing'`, `abstract_len=957`) with status 202 during this check.
4. **Non-fatal Compose deprecation warning:** `RobotFaceScreen.kt:118` uses deprecated `androidx.compose.ui.platform.LocalLifecycleOwner` instead of `androidx.lifecycle.compose.LocalLifecycleOwner`. Safe at runtime on current dependencies; clean up in a future release.
5. **Implied `android.hardware.bluetooth` feature:** Requesting `BLUETOOTH` / `BLUETOOTH_ADMIN` (`maxSdkVersion='30'`) for Android 8–11 BLE compatibility causes Android build tools to emit `uses-implied-feature: name='android.hardware.bluetooth'`. `android.hardware.bluetooth_le` is explicitly marked `required="false"`. S20 FE (`SM-G781`) supports both Classic BT and BLE.
6. **Cold-start ESP32 arming safety lock:** `esp32LiveArmed` intentionally resets to `false` on every app launch so unexpected startup motion cannot damage servos or the enclosure; users must re-arm manually after connecting and verifying calibration.

---

## 6. Rollback Instructions

### 6.1 Git / Source Rollback
- Pre-v2.9.1 rollback tag: `rollback-pre-v2.9.1` (points to `android-mini-tess-v2.9.0` at `0ddd398f549b68bd010e3bbd03aaa9f7b4698f9c`).
- Known-good v2.7.0 foundation: `android-mini-tess-v2.7.0` at `28d69a9127b24fe5bc671f3cc0ca111fd0313856`.

```bash
# Return working tree to exact pre-v2.9.1 (v2.9.0) state on a new branch:
git fetch origin --tags
git checkout -b rollback-from-v2.9.1 rollback-pre-v2.9.1

# Or return to the v2.7.0 foundation:
git checkout -b rollback-to-v2.7.0 origin/android-mini-tess-v2.7.0
```

### 6.2 Android APK Rollback
Android rejects downgrading `versionCode` in place (`20901` → `20900` / `20700`) via normal tap-to-install:
- **Via ADB (preserves app data where supported by OS version):**
  ```bash
  adb install -r -d TalkingTess-v2.9.0-mini-tess-arm64-signed.apk
  ```
- **Without ADB:** Android requires uninstalling `com.talkingtess.avatar` first (which clears app-private storage, SQLite memory, and downloaded models — back up any custom settings or notes beforehand) before installing the older APK.
