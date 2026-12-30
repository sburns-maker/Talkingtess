# Mini TESS v2.9.0 — Autonomous Desktop Companion

**Baseline:** `android-mini-tess-v2.7.0` (`28d69a9127b24fe5bc671f3cc0ca111fd0313856`) — untouched  
**Branch:** `android-mini-tess-v2.9.0`  
**Primary target hardware:** Samsung Galaxy S20 FE 5G (`SM-G781`)  
**Application ID / version:** `com.talkingtess.avatar` · `versionName = "2.9.0"` · `versionCode = 20900` (`minSdk = 26`, `targetSdk = 35`, `arm64-v8a`)

## Release Artifact
- **APK:** `TalkingTess-v2.9.0-mini-tess-arm64-signed.apk` (`36,552,715` bytes)
- **APK SHA-256:** `10337aa2c16e7fca89fa5f2d51c8b94c37cb3e5ae11729c0a75abbbdfdad511a`
- **APK Signature Scheme v2 Certificate SHA-256:** `15cd983e3e5f3807107207ad9742d8d1f0acf77c62e33ec9b51e3770b79a9cff` (matches v2.7.0 for in-place upgrade)
- **Preserved user data:** SQLite database (`talkingtess_v2.sqlite`, `DB_VERSION = 1`), `SharedPreferences` (`talkingtess_v2_prefs`), downloaded Qwen3 GGUF models, Kokoro voice packs, and reflex audio cache stay intact on upgrade over v2.7.0.

## Summary of Changes

### 1. Face, Animation, 3D Cleanup & S20 FE Display Protection
- Removed Filament 1.70.0 Gradle dependencies, `glb`/`ktx`/`filamat` `noCompress` config, `glEsVersion="0x00030000"` manifest requirement, `assets/models/tess_v2.glb`, `res/drawable/studio_backdrop.jpg`, `res/drawable/tess_safe_portrait.jpg`, `renderer/{TessFilamentRenderer,AvatarRigMath,AvatarSessionGuard}.kt`, and obsolete 3D-only tests (`AvatarAssetIntegrityTest`, `AvatarRigMathTest`, `AvatarSessionGuardTest`).
- Cleaned unused image/AndroidView imports from `VideoCallScreen.kt` and updated `assets/THIRD_PARTY_LICENSES.txt`.
- Kept `FacialAnimationController`, `FacialState`, `LipSyncEngine`, `SpringChannel`, and `GraphicsQuality` intact for lip-sync and settings compatibility.
- Launches directly into `RobotFaceScreen` (`robotMode = true` default in `MainActivity.kt`).
- Added `RobotExpression.CONFUSION` with asymmetric lids/brows, quizzical gaze, wavy puzzled mouth, trigger detection in `ReflexSelector`, and ESP32 head-pose mapping (`Triple(-10f, 6f, 80f)`) in `DeviceProfileAndActuator.kt`.
- Added `DeskDisplayPolicy` in `RobotFacePose.kt` tuned for extended Galaxy S20 FE AMOLED desk runs:
  - True AMOLED black (`#000000`) background.
  - Slow Lissajous pixel-orbit drift (periods 97 s X / 131 s Y; disabled when `reducedMotion` is enabled) on both face canvas and HUD chrome to prevent static burn-in.
  - Smooth brightness dimming (`1.0` active → `0.72` after 180 s idle → `0.45` sleeping; capped at `0.65` at `thermalLevel >= 3`).
  - Adaptive frame pacing (`16 ms` active 60 FPS, `33 ms` idle 30 FPS, `50 ms` moderate heat 20 FPS, `66 ms` sleeping/severe heat 15 FPS).
  - Background deferral when `thermalLevel >= 3 || lowMemory` (pauses proactive news/banter work).
- Added exponential low-pass transition smoothing for eyelids, eyebrows, mouth skew, and smile, plus gaze-tracking specular catchlights, happy lower-lid crescents, and a pulsing sleep indicator.

### 2. Sarcastic Roommate Personality & Rivalry
- Refined `PersonalityPreset.SNARKY_DESKTOP` and `Qwen3PromptBuilder` (`TESS_PERSONA` + `buildPersona`) to act like an intelligent, dryly sarcastic roommate with independent opinions, playful disagreement, no corporate help-desk filler, and no repetitive greetings.
- When `familyFriendly == false`, natural casual adult profanity is permitted (never hateful, slurs, or cruel); when `familyFriendly == true`, humor stays strictly clean with zero profanity.
- Expanded `ReflexCatalog` from 154 to **174** distinct, wake-word-free reactions by adding 20 uncensored roommate entries (`sarc_raw`, `roast_raw`, `surp_raw`, `bore_raw`) and 2 uncensored rival quips (`rival_05`, `rival_06`), all gated behind `familyFriendly == false`.
- Preserved Alexa rivalry (`RobotCommands.isRivalAddress`) and wake-word sanitization (`AssistantWakeWordSanitizer`) across all spoken output to prevent assistant-to-assistant feedback loops.

### 3. Proactive News Radar (CNN, BBC News, The Guardian) & Internet Lookup
- **Verified HTTPS News Endpoints (live-tested HTTP 200 on 2026-12-30 UTC):**
  - **BBC News (RSS 2.0):** `https://feeds.bbci.co.uk/news/world/rss.xml` (21,526 B, 28 items)
  - **The Guardian (RSS 2.0):** `https://www.theguardian.com/world/rss` (146,168 B, 45 items)
  - **CNN (Google News Sitemap XML):** `https://www.cnn.com/sitemap/news.xml` (80,361 B, 122 URLs). *Note: `rss.cnn.com` had broken HTTPS TLS and stale Aug 2024 HTTP content during verification, whereas CNN's official news sitemap is HTTPS and updated minute-by-minute.*
- Replaced `XmlPullParser` with a hardened namespace-aware DOM XML parser (works identically on Android and JVM tests; disables doctypes/external entities, ignores `<image:loc>`, enforces HTTPS host allowlists, disables redirects, caps body size at 512 KB).
- Added 3-source clustering (`NewsMatchRules.clusterMatches`), cross-newsroom headline matching, significance scoring (`MIN_PROACTIVE_SIGNIFICANCE = 20` for unsolicited breaking alerts), and FIFO-bounded 200-item deduplication (migrating legacy `StringSet`).
- Clear fact-vs-commentary split in spoken lines (e.g., `"Holy shit, Sean. Have you seen what's happening in the news? Facts reported: ... My take: ..."` when `familyFriendly = false`), with clickable attribution links in the UI.
- Added `InternetLookupService.kt` for explicit user-requested lookups using free, keyless HTTPS APIs (all live-tested HTTP 200):
  - **Weather:** Open-Meteo Geocoding (`https://geocoding-api.open-meteo.com`) + Forecast (`https://api.open-meteo.com`), configurable via `defaultWeatherCity` (or extracted from user-approved memory notes).
  - **Web Search:** DuckDuckGo Instant Answer (`https://api.duckduckgo.com`) with Wikipedia OpenSearch + REST summary fallback (`https://en.wikipedia.org`).
- External headlines and lookup text are stripped of control chars/HTML/prompt-injection wrappers, sanitized for wake words, and treated strictly as untrusted data.

### 4. Memory, Long-Term Recall & Context-Aware Initiative
- Preserved `talkingtess_v2.sqlite` (`DB_VERSION = 1`) and `talkingtess_v2_prefs`.
- Added `MemoryRecall` to surface relevant older conversation turns outside the immediate sliding window (`selectRelevantHistory`), inject them as untrusted data alongside user-approved notes, and detect explicit city notes (`extractSavedCity`).
- Wired `MemoryRecall` into both local Qwen3 (`streamFromLocalEngine`) and remote/cloud (`buildMessages`) paths in `TessBrain.kt`, and expanded `tryExtractNote` to recognize `"remember my ..."`, `"don't forget ..."`, and `"save this joke: ..."`.
- Added `RobotInitiative.idleWithContext(...)` (backward-compatible with existing v2.6/v2.7 API) to initiate context-aware remarks from saved notes, recent topics, or corroborated news while honoring quiet hours, spontaneity, and `familyFriendly`.
- Added `echoGuard.recordTessSpeech(...)` in `speakRobotLine` and internet lookup TTS paths to prevent self-triggering.
- Preserved existing ESP32 pan-and-tilt BLE hooks (`HeadActuatorBridge`, `Esp32ServoProtocol`).
- Ambient microphone and camera presence checks remain strictly opt-in.

## Verification Performed (Build Environment)
- **Live endpoint checks (HTTP 200):** BBC News RSS, The Guardian RSS, CNN News Sitemap, Open-Meteo Geocoding, Open-Meteo Forecast, DuckDuckGo Instant Answer, Wikipedia REST Summary.
- **Android JUnit (`:app:testDebugUnitTest`):** `86/86` passed across `22` suites (`0` failures, `0` errors, `0` skipped), including expanded `NewsMatchRulesTest` (9 tests) and new `MiniTessV29Test` (7 tests) using `MockWebServer`.
- **Python & Node regressions:** `28/28` Python unit tests, `7/7` Node tests, `node tests/check-ui.mjs`.
- **Android build & lint:** `android/build-signed-hotfix.sh` passed (`:app:testDebugUnitTest`, `:app:lintVitalRelease`, `:app:assembleRelease`, `apksigner verify`).
- **APK audit:**
  - `aapt2 dump badging`: `com.talkingtess.avatar`, `versionCode='20900'`, `versionName='2.9.0'`, `minSdkVersion:'26'`, `targetSdkVersion:'35'`, `arm64-v8a`.
  - Confirmed zero Filament, `.glb`, `.onnx`, `.gguf`, `.tar.bz2`, `studio_backdrop`, or `tess_safe_portrait` entries inside the APK.
  - All `17` `lib/arm64-v8a/*.so` libraries passed `llvm-readelf -d` (`NEEDED`) checks (CPU-only `llama.cpp` v2.7.0 config preserved with 7 `libggml-cpu-android_armv*.so` variants, `libllama.so`, `libtess_llama.so`, and `libsherpa-onnx-jni.so`).
- **Git hygiene:** `main` (`d68af418`), `android-mini-tess-v2.7.0` (`28d69a91`), and `android/third_party/llama.cpp` (`80d05b1e`) remain untouched.

## Unresolved Limitations & Physical-Device Checklist (Not Yet Tested on Hardware)
No physical Android phone is attached in this build environment. On **Samsung Galaxy S20 FE 5G (`SM-G781`)**, verify:
1. In-place upgrade over v2.7.0 without uninstalling — confirm Qwen3 models, Kokoro voices, reflex cache, SQLite memory notes, chat history, and settings are retained.
2. Cold launch directly into the animated robot face; confirm `CONFUSION`, skepticism, eye roll, amusement, boredom, sleep, blinking, catchlights, smooth transitions, and speech-synchronized mouth animation.
3. Extended desk session (charging + heat): confirm AMOLED burn-in drift is subtle/non-distracting, idle/sleep dimming works, and thermal throttling keeps frames smooth without overheating.
4. Personality & voice: toggle `familyFriendly` off/on and verify natural profanity gating, sarcasm level, spontaneity, quiet hours, Alexa rivalry cooldown, and zero overlapping/self-triggered speech.
5. News & lookups: tap **Check news now** and verify CNN/BBC/Guardian corroboration, clickable source links, 20-minute proactive alerts (with dedup), weather queries (with/without `defaultWeatherCity`), and web search / Wikipedia fallback.
6. Privacy & permissions: confirm ambient mic (`Arm mic`) and camera presence remain opt-in, `Stop` pauses audio/proactive alerts cleanly, and offline mode still responds via local Qwen3 + Kokoro.
7. Known build-time deprecation warnings remain non-fatal (`TRIM_MEMORY_RUNNING_CRITICAL`, `setTargetResolution`, `LocalLifecycleOwner`, `Icons.Rounded.VolumeUp`).
