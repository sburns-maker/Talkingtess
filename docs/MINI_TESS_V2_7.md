# Mini Tess v2.7.0 — Responsiveness & Personality

Built from `android-mini-tess-v2.6.0` (`7c2d4949315ea07029f6a79f7f0daed2dff90280`). Preserves the 3D Living Avatar (`tess_v2.glb`), animated robot face, CameraX/ML Kit vision, SQLite memory notes/history, downloadable Qwen3 GGUF models, Kokoro 82M offline neural TTS, `com.talkingtess.avatar` package identity, and existing release signing certificate. `main` and `android-mini-tess-v2.6.0` are untouched.

## 1. Latency Diagnosis (v2.6.0 Root Causes)

Audit of the v2.6.0 pipeline identified five concrete bottlenecks:
1. **End-of-speech & ASR wait (`TessSpeechController.kt`):** `RecognizerIntent` omitted silence-length hints (falling back to Android's ~1.5–2.0 s default silence window), disabled `EXTRA_PARTIAL_RESULTS` in armed `localOnly` robot mode, lacked RMS + partial-stability early endpointing, and recorded no EOS/ASR timestamps.
2. **Cold model loads & conservative CPU caps in Robot Mode (`OnDeviceLlmService.kt`, `KokoroTtsService.kt`, `DeviceResourceMonitor.kt`):** Models loaded lazily on turn 1 (cold start penalty), worker threads ran at `NORM_PRIORITY - 1`, and 3D-Filament CPU caps (`<=4` solo, `3+2` concurrent) remained active even with Filament disabled in Robot Mode.
3. **Full-sentence buffering before first TTS synthesis (`StreamResponseProcessor.kt`):** `SentenceChunker` waited for `.`/`!`/`?` or 160 chars before queueing the first phrase for Kokoro.
4. **Non-streaming HTTP (`TessBrain.kt`):** Ollama (`"stream": false`) and OpenAI-compatible endpoints blocked until 100% completion before emitting text.
5. **No Reflex audio cache (`TessViewModel.kt`):** Short greetings, wake acknowledgments, laughter, thanks, and rival quips ran full LLM + live ONNX synthesis every time.

## 2. Measured Results vs Physical-Device Targets

> **Important:** Physical Samsung Galaxy Z Fold 6 / Galaxy S20 FE hardware was **not** attached in this build environment. JVM/MockWebServer timings below are **actually measured** here; end-to-end phone timings are **targets** to be validated on device using the new in-app `LatencyTracker` readout inside Settings → Performance Diagnostics and the Mini Tess top bar badge.

| Metric | Measurement in Build Environment (JVM / MockWebServer) | Physical-Device Target (S20 FE / Z Fold 6) |
|---|---|---|
| Reflex `.rfx` binary load (24 kHz PCM16 + envelope) | **2.03 ms avg** (20 iterations, `LatencyBenchmarkAndRoutingTest`) | **200–500 ms** user speech end → first audible response |
| Eager first-clause chunker vs v2.6.0 full-sentence wait | **Token 6 vs end (token 9)** (−33% tokens waited on first phrase) | **1–2 s** Conversation mode TTFA (warm Qwen3 0.6B/1.7B + Kokoro INT8) |
| Streaming Ollama NDJSON first phrase vs full body | **1,296 ms first phrase vs 1,377 ms total** (throttled MockWebServer) | Streams sentence 1 into Kokoro while sentence 2 generates |
| End-of-speech early VAD endpointing | Verified unit timing: triggers at **680 ms** short / **850 ms** long silence (`VadEchoAndCooldownTest`) | Reduces Android default ~1.5–2.0 s pause to ~0.7–0.85 s |
| On-device LLM TTFT / tok/s / Kokoro RTF | **Not measured on ARM64 hardware here** (instrumented live via `LatencyTracker`) | Measure on SM-G781 & SM-F956 in-app |

## 3. Architecture Overview

- **Latency Instrumentation (`diagnostics/LatencyTelemetry.kt`):** Monotonic per-turn breakdown covering `eosDetectionMs`, `asrCompletionMs`, `facialReactionMs`, `llmTtftMs`, `llmTokensPerSec`, `firstPhraseReadyMs`, `ttsSynthesisMs`, `userSpeechEndToFirstAudioMs`, and `transcriptToFirstAudioMs`, aggregated by tier (p50 & mean over the last 30 turns).
- **Three-Tier Response System:**
  1. **Reflex (`robot/ReflexCatalog.kt`, `speech/ReflexAudioCache.kt`):** 154 distinct reactions across 9 categories (plus 4 rival quips, all wake-word-free) with anti-repetition LRU ring buffer, family-friendly & sarcasm filtering, and atomic binary `.rfx` disk cache (`TRFX` v1: PCM16 + `AudioEnvelopeFrame` `(rms, lowEnergy, highZcr)`). Background warmup automatically yields whenever live speech, LLM generation, TTS synthesis, or `MODERATE+` thermal throttling is active.
  2. **Conversation (`ai/ResponseTierCoordinator.kt`, `StreamResponseProcessor.kt`):** Warm models in Robot Mode with headless CPU thread allocation (up to 5 solo / 4+2 concurrent on Z Fold 6; 4 solo / 3+2 concurrent on S20 FE), `Thread.NORM_PRIORITY`, KV-cache-friendly `historyBlockStep = 4`, `eagerFirstClause = true`, `maxTokens = 110`.
  3. **Deep Thinking:** Activated only for analytical/multi-step/≥14-word queries; `maxTokens = 260`, `historyLimit = 20`, with rate-limited cached verbal acknowledgment fillers (90 s / 3-turn cooldown).
- **Natural Conversational Guards (`speech/VadEchoAndLoopGuard.kt`):**
  - `VadEndpointTracker`: adaptive noise-floor RMS + partial-transcript stability early endpointing (partial results enabled even in `localOnly` mode).
  - `EchoAndLoopGuard`: rejects Tess's own speaker output leaking into the mic (2.6 s window, ≥0.62 token overlap or substring), adds 420 ms acoustic tail guard before reopening the mic, and applies escalating anti-loop cooldowns for rival assistants (120 s → 300 s on repeated triggers).
  - `AssistantWakeWordSanitizer`: strips/replaces assistant wake commands (`Alexa`, `Hey Google`, `Hey Siri`, `Bixby`) in outgoing spoken output.
- **9 Coordinated Robot Expressions (`animation/RobotFacePose.kt`, `ui/RobotFaceScreen.kt`):**
  `LISTENING`, `THINKING`, `SPEAKING`, `SKEPTICISM`, `EYE_ROLL` (1.3 s upward arc settling into skepticism), `AMUSEMENT`, `SURPRISE`, `BOREDOM` (after 2 min idle), and `SLEEP` (after 5 min idle or during quiet hours). Expressions trigger immediately on transcript arrival, independently of LLM completion. Adaptive display layout for Galaxy S20 FE (20:9) and Galaxy Z Fold 6 (cover + unfolded inner display).
- **Optional Cloud Acceleration (`security/SecureCredentialVault.kt`, `ai/CloudUsageTracker.kt`):**
  - `BackendMode.CLOUD_ACCELERATED` supports OpenAI-compatible SSE streaming with automatic plain-JSON fallback.
  - API keys encrypted with **AndroidKeyStore AES-256-GCM** (no plaintext logging).
  - Monthly token & estimated USD spend tracker with automatic month rollover, configurable spending cap, manual reset, and automatic fallback to local Qwen3 / offline when limit reached or offline.
  - Zero mandatory paid APIs. Camera images are **never** uploaded.
- **Hardware Preparation (`hardware/DeviceProfileAndActuator.kt`):**
  - Auto-detects `GALAXY_Z_FOLD_6` (`SM-F956*`), `GALAXY_S20_FE` (`SM-G781*`), `GENERIC_FLAGSHIP`, and `GENERIC_COMPACT`.
  - Ready-to-wire ESP32 BLE pan/tilt servo protocol (`TESS1 Y:+12.5 P:-04.0 V:090 C:<XX>\n`, XOR CRC-8, safe angle clamping, deadband, 50 ms rate limit, Nordic UART Service UUIDs). Defaults to `DisconnectedBleHeadActuatorTransport` so the app runs 100% without hardware or Bluetooth permissions.

## 4. Physical-Device Verification Checklist (Still Required)

1. Upgrade over v2.6.0 without uninstalling; confirm memory notes, history, downloaded Qwen3 GGUF, and Kokoro voice packs remain intact.
2. Open Mini Tess on **Galaxy S20 FE (SM-G781)** and **Galaxy Z Fold 6** (cover & unfolded inner display); verify layout, warm-up RAM/thermals, and in-app latency readout.
3. Warm Reflex cache in Companion dialog; confirm cached reactions play audibly in ~200–500 ms with lip sync and immediate facial expressions (`SKEPTICISM`, `EYE_ROLL`, `AMUSEMENT`, `SURPRISE`, `BOREDOM`, `SLEEP`).
4. Verify Conversation mode streaming latency with Qwen3 + Kokoro, barge-in interruption, self-echo rejection, and Alexa rival cooldown behavior.
5. Verify quiet hours (22:00–07:00), family-friendly toggle, sarcasm & spontaneity sliders, and airplane-mode offline operation.
6. If testing optional Cloud Acceleration, verify Keystore key save/clear, SSE streaming, and budget-cap fallback (with no camera images transmitted).
7. Verify 3D Living Avatar mode regression and that Portrait recovery remains intact.
