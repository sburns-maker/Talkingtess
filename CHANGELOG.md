# Changelog — TalkingTess / Mini TESS

All notable changes for the Mini TESS S20 FE desktop companion line.

## [2.9.1] — 2026-12-31
**Branch:** `android-mini-tess-v2.9.1` · **Rollback tag:** `rollback-pre-v2.9.1` (`0ddd398`)

### Added
- **12+ Expressive 2D Face States:** Added `HAPPINESS`, `EXCITEMENT`, `CONCERN`, `ANNOYANCE`, `SLEEPINESS`, and `SARCASM` alongside `NEUTRAL`, `LISTENING`, `THINKING`, `SPEAKING`, `CONFUSION`, `AMUSEMENT`, `SKEPTICISM`, `EYE_ROLL`, `SURPRISE`, `BOREDOM`, and `SLEEP`.
- **Clean Full-Screen Operation & Privacy Indicators:** Auto-hiding control bar (6 s idle timeout) behind a subtle `•••` toggle; always-visible `MIC` (green) and `CAM` (amber) privacy pills and a 1-tap red `E-STOP` pill whenever live ESP32 servo motion is armed.
- **Modular ESP32 Pan/Tilt Hardware Controller:**
  - `HeadMotionController` with transport switching, calibration safety lock (`esp32LiveArmed` always `false` on cold boot), deadband/rate limiting, thermal deferral, and emergency stop latching.
  - `SimulatedHeadActuatorTransport` (default ON) for full testing before physical ESP32 connection.
  - `HeadGestureEngine` (`NOD`, `SHAKE`, `CURIOUS_TILT`, `GREETING_PERK`, idle micro-sway, and speech-sync pitch bob).
  - Ported `AndroidBleHeadActuatorTransport` (BLE NUS GATT client) and optional BLE permissions in `AndroidManifest.xml`.
  - Upgraded `firmware/esp32_mini_tess_servos/esp32_mini_tess_servos.ino` with detached safe startup, configurable GPIO pins, and `TESS1 ESTOP` / `TESS1 RESUME` CRC-8 commands.
- **Autonomous Behavior Scheduler (`AutonomyScheduler`):** Master `autonomyEnabled` toggle, configurable `autonomyCooldownMinutes`, `NEUTRAL -> BOREDOM -> SLEEPINESS -> SLEEP` progression, quiet hours, thermal deferral, recurring-topic callbacks, and anti-repetition.
- **News Caching & Timestamps:** Added `NewsCacheSnapshot`, TTL reuse, transient-outage fallback cache, publication age formatting (`2m ago`), configurable `newsPollIntervalMinutes` (`10..120` min), and natural time-of-day breaking opener (`"Sean, did you see what happened this morning? You're probably going to have an opinion about this."`).
- **Recurring Topic Recall:** Added `MemoryRecall.detectRecurringTopics(...)` injected into local Qwen3 and remote/cloud prompts as untrusted data.
- **Documentation & Tests:** Added `MiniTessV291Test.kt`, `docs/ESP32_INTEGRATION_V2_9_1.md`, `docs/CONFIGURATION_V2_9_1.md`, `docs/MINI_TESS_V2_9_1_REPORT.md`, and `CHANGELOG.md`.

### Preserved
- Application ID (`com.talkingtess.avatar`), signing certificate, SQLite database (`talkingtess_v2.sqlite`, `DB_VERSION = 1`), `talkingtess_v2_prefs`, Qwen3 CPU-only native inference (`llama.cpp` `80d05b1e`), Kokoro neural TTS, and v2.7.0 / v2.9.0 branches untouched.

---

## [2.9.0] — 2026-12-29
**Branch:** `android-mini-tess-v2.9.0` (`0ddd398`)

### Added
- 3-source corroborated `NewsRadar` (BBC News RSS, The Guardian RSS, CNN Google News Sitemap `/sitemap/news.xml`) with significance scoring, FIFO-200 dedup, fact-vs-commentary separation, and hardened DOM XML parser.
- `InternetLookupService` for user-requested weather (Open-Meteo) and web search (DuckDuckGo Instant Answer + Wikipedia REST fallback).
- Sarcastic roommate personality update and 174 wake-word-free `ReflexCatalog` lines (20 uncensored roommate + 2 uncensored rival quips gated behind `familyFriendly = false`).
- `DeskDisplayPolicy` (true AMOLED `#000000`, Lissajous burn-in drift, idle/sleep/thermal dimming, adaptive 15–60 FPS pacing), `CONFUSION` expression, low-pass smoothing, and gaze catchlights.
- `MemoryRecall` long-term snippet retrieval and `RobotInitiative.idleWithContext(...)`.

### Removed
- Google Filament 1.70.0 dependencies, `glEsVersion` manifest requirement, `tess_v2.glb`, legacy portrait drawables, `renderer/*`, and obsolete 3D-only tests.

---

## [2.7.0] — Known-Good Baseline
**Branch:** `android-mini-tess-v2.7.0` (`28d69a91`)

- Three-tier response system (Reflex cache, streaming Conversation mode, Deep Thinking), VAD/echo/Alexa cooldown guards, quiet hours, optional cloud acceleration with monthly budget caps, Kokoro 82M neural TTS, Qwen3 local CPU inference, and initial ESP32 actuator abstraction.
