# TalkingTess v2 — Native Android 3D Companion

Standalone, hardware-accelerated Android companion featuring Tess's canonical 3D rigged PBR avatar rendered locally at 60 FPS with **Google Filament 1.56.0** + **Jetpack Compose**.

## Key Capabilities

- **Realistic 3D Rigged Avatar (`tess_v2.glb`)**: USC Light Stage facial topology (MIT) sculpted to Tess's canonical proportions (platinum-champagne blonde hair with shadowed ash-blonde roots, fair cool-toned complexion, cool blue-green eyes, defined cheekbones, understated natural makeup, charcoal ribbed knit sweater) with **53 ARKit-standard blendshapes** and a **5-bone skeletal rig** (`Chest`, `Neck`, `Head`, `LeftEye`, `RightEye`).
- **Independent Facial Animation (`animation/`)**: Critically-damped spring solver driving probabilistic single/double blinking, natural eye contact with inward convergence and conversational saccades, eyelid-gaze follow, independent eyebrow/cheek/lip/jaw expressions (Warm, Happy, Laughing, Empathetic, Curious, Thoughtful, Surprised, Playful), continuous breathing, posture drift, and live microphone-reactive listening micro-nods.
- **Hybrid Speech Lip Synchronization (`lipsync/` & `speech/`)**: English grapheme-to-viseme scheduler fused with real-time 16-bit PCM WAV formant/RMS envelope analysis, synchronized to on-device Android TTS or TalkingTess desktop `/speak` audio.
- **Zero Mandatory Paid APIs (`ai/` & `memory/`)**: Works standalone out of the box with on-device speech, TTS, offline conversational fallback, and SQLite persistent memory (40 user-managed notes, 1–500 chars, matching `memory.py`). Connects cleanly to TalkingTess desktop/mobile gateway (`/chat`, `/speak`, `/status`), local/LAN Ollama (`/api/chat`), or any self-hosted OpenAI-compatible server.

## Building & Testing Locally

```bash
cd android
# Run all JVM unit tests (facial animation, lip-sync, AI/memory, binary GLB verification)
gradle :app:testDebugUnitTest

# Build release APK (supply release signing via environment variables — never commit keystores)
TESS_KEYSTORE_PATH=/path/to/release.jks \
TESS_KEYSTORE_PASSWORD=... \
TESS_KEY_ALIAS=... \
TESS_KEY_PASSWORD=... \
gradle :app:assembleRelease
```

## License & Provenance

- Base facial topology & 53 ARKit expression deltas derived from [USC ICT-FaceKit](https://github.com/ICT-VGL/ICT-FaceKit) (MIT License, Copyright (c) 2020 USC Institute for Creative Technologies).
- 3D rendering powered by [Google Filament](https://github.com/google/filament) (Apache 2.0).
