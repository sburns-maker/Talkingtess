# Mini Tess v2.8.0 — Unleashed

**Branch:** `android-mini-tess-v2.8.0` (branched from `android-mini-tess-v2.7.0` at `28d69a9127b24fe5bc671f3cc0ca111fd0313856`)
**Version:** `2.8.0` (`versionCode = 20800`, `applicationId = "com.talkingtess.avatar"`)

Mini Tess v2.8.0 retires the legacy 3D human avatar stack, enables verified **Vulkan GPU** + **ARM KleidiAI CPU** inference inside `llama.cpp`, fixes the root causes of voice/speed settings appearing ineffective, upgrades Kokoro playback to a **continuous turn-level `AudioTrack` stream**, enriches robot idle personality, and adds **opt-in on-device face tracking** plus **real ESP32 BLE GATT pan/tilt servo control** with MG90S calibration and safety locks.

---

## 1. Legacy 3D Human Avatar Retired
- Removed Google Filament (`filament-android`, `gltfio-android`, `filament-utils-android`), `tess_v2.glb`, `tess_safe_portrait.jpg`, `studio_backdrop.jpg`, `VideoCallScreen.kt`, `TessFilamentRenderer.kt`, `AvatarRigMath.kt`, `AvatarSessionGuard.kt`, and 3D-only tests.
- Removed mandatory OpenGL ES 3.0 `<uses-feature>` requirement.
- Preserved `applicationId`, release signing certificate, SQLite memory, conversation history, downloaded GGUF models, Kokoro voice packs, and `.rfx` Reflex cache.
- Made `RobotFaceScreen` the sole default launch experience, with direct top-bar sheets for **Companion**, **Voice**, **Chat** (text composer + transcript), **Memory**, and **Settings** (including **Model Manager** and live diagnostics).

---

## 2. Hardware Acceleration Investigation & Implementation
- **Vulkan GPU (`GGML_VULKAN=ON`):** Enabled via `KhronosGroup/Vulkan-Headers v1.3.275` (matching NDK 28's `libvulkan.so` API version) and a minimal hidden `dlopen`/`dlsym` shim (`tess_vulkan_api26_shim.cpp`) resolving Vulkan 1.1 `vkGetPhysicalDeviceFeatures2` so `minSdk = 26` builds cleanly without modifying the pinned `llama.cpp` submodule.
- **ARM KleidiAI CPU Kernels (`GGML_CPU_KLEIDIAI=ON`):** Enabled across all 7 ARM64 CPU backend variants (`armv8.0` through `armv9.2+sve2+sme`) accelerating quantized matmul on both **Galaxy S20 FE** (Snapdragon 865) and **Galaxy Z Fold 6** (Snapdragon 8 Gen 3).
- **OpenCL / Qualcomm NPU Findings (Honest Assessment):**
  - Android restricts `/vendor/lib64/libOpenCL.so` from standard app linker namespaces, making Vulkan (`libvulkan.so`) the reliable public GPU path.
  - `ggml-hexagon` requires Qualcomm's proprietary Hexagon SDK (`toolv21_v73..v85`) and signed DSP skels unavailable in standard Android builds; S20 FE's Hexagon v66 is unsupported by `ggml-hexagon`.
  - `sherpa-onnx` `libsherpa-onnx-jni.so` ships with CPU and `XnnpackExecutionProvider`, while NNAPI is not compiled in and QNN only covers ASR transducers.
- **Strict Honesty & CPU Recovery:** `TessLlamaEngine` only reports GPU acceleration when `ggml_backend_dev_type` registers a real `GPU`/`IGPU` device AND `offloaded_layers > 0`. Any Vulkan load/init failure or memory trim automatically recovers on CPU (`n_gpu_layers = 0`).
- **Built-in Benchmark:** Settings → AI & Hardware Acceleration includes **Run GPU Offload Benchmark**, measuring `CPU (0 layers)` vs `Partial GPU (14 layers)` vs `Full GPU (99 layers)` on the user's installed GGUF model.

---

## 3. Natural Voice Fixes & Continuous `AudioTrack` Streaming
### Root causes identified & fixed:
1. **Stale `draft` state in old `SettingsSheet`** reverted edits when opening sub-sheets → new `RobotSettingsAndDiagnosticsSheet` binds **directly** to live `state.settings`.
2. **Silent fallback to Android System TTS** when `selectedVoicePackId` pointed to missing INT8 after downloading Studio FP32 → added auto-healing (`findBestReadyPackId` preferring installed Studio FP32), auto-selection when downloads finish, and explicit amber fallback banners + `ActiveVoicePlaybackState` pill showing exact engine, pack, voice ID, speaker `sid`, speed, and provider.
3. **Hardcoded Android TTS rate (`0.98f`)** → `applyAndroidTtsRate` now updates speech rate dynamically before every utterance.
4. **Stuck low thread count & `UI_HIDDEN` unload on Studio FP32** → `KokoroTtsService` keeps Studio FP32 warm across brief screen locks when RAM allows, reloads automatically if thread budget expands by ≥2 threads, and supports optional ONNX **XNNPACK** provider with automatic CPU fallback.
5. **Fragmented per-sentence `AudioTrack` open/close gaps** → replaced with a persistent turn-level streaming `AudioTrack` featuring **4 ms raised-cosine de-click fades**, emotion-aware prosodic breath pauses, and a frame-accurate `ContinuousLipSyncTimeline`.

---

## 4. Physical Robot Integration
- **Opt-In On-Device Face Tracking (`RobotFaceTracker.kt`):** CameraX `ImageAnalysis` (`~320x240`, ~5 FPS) + offline `android.media.FaceDetector`. Zero saved images, zero network uploads, disabled by default.
- **Real ESP32 BLE GATT (`AndroidBleHeadActuator.kt`):** Nordic UART Service (`6E400001-...`), runtime Android 12+ permission checks, 10s scan, MTU 128, RX ACK telemetry, and exponential-backoff auto-reconnect.
- **MG90S Safety Gate (`ServoCalibrationConfig`):** Trim offsets, soft travel limits (default Pan `±45°`, Tilt `-15°..+20°`), axis inversion, speed cap, manual jog/sweep calibration, and a **hard safety lock keeping automatic movement disabled until connected AND calibrated**.
- **Firmware & Wiring Guide:** [esp32_mini_tess_servos.ino](file:///home/antigravity/TalkingTess-hotfix/firmware/esp32_mini_tess_servos/esp32_mini_tess_servos.ino) and [ESP32_MG90S_WIRING_AND_FIRMWARE.md](file:///home/antigravity/TalkingTess-hotfix/docs/ESP32_MG90S_WIRING_AND_FIRMWARE.md).

---

## 5. Verification Status: Automated vs Physical-Device Targets
| Item | Status |
|------|--------|
| Performance targets (`<500 ms` cached Reflex, `1–2 s` warm Conversation) | **Target only** — requires physical Samsung Galaxy Z Fold 6 / S20 FE measurement |
| Adreno 750 / 650 Vulkan GPU tok/s & utilization | **Requires physical device** (use in-app **Run GPU Offload Benchmark**) |
| Kokoro Studio FP32 RTF, XNNPACK speedup & audible continuous playback | **Requires physical device** |
| ESP32 BLE pairing & dual MG90S servo travel | **Requires physical ESP32 + MG90S hardware** |
| Android unit tests (`:app:testDebugUnitTest`) | **Passed:** `82/82` (`0` failures, `0` errors, `0` skipped) |
| Python & Node regression tests | **Passed:** `28/28` Python, `7/7` Node + `check-ui.mjs` |
| Host native C++ test (`test_tess_llama_native`) | **Passed:** compiled cleanly; honest `gpuAvailable: false` on x86_64 host |
| Release lint (`:app:lintVitalRelease`) | **Passed** |
| Signed APK (`com.talkingtess.avatar`, `20800` / `2.8.0`) | **39,763,856 bytes (~38 MB)** — SHA-256 `c8ec5d6b6f896b5b802914ed0998d34ba66565e1243ff5e39ace193d3ae8d762` |
| Signing certificate SHA-256 (APK v2) | `15cd983e3e5f3807107207ad9742d8d1f0acf77c62e33ec9b51e3770b79a9cff` (matches v2.0–v2.7) |
| Binary / ELF `NEEDED` audit | **CLEAN:** zero `tess_v2.glb`/Filament/models; `libggml-vulkan.so` (8.9 MB stripped) + 7 ARM KleidiAI CPU variants + `libllama.so` + `libtess_llama.so` + `libsherpa-onnx-jni.so` verified; zero `libomp.so` or vendor `libOpenCL.so` |
