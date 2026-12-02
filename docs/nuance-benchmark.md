# Nuance comparison — 2026-12-01
Private user-supplied 16.7 s screen recording inspected at approximately 1.5 s intervals. Do not distribute the recording or its portrait. Observable: head/shoulder framing, changing mouth shapes, subtle head/shoulder motion, blink while user speaks around 9 s, word-highlighted transcript. Recording is a replay, not a measurement of live network latency. Screen capture FPS is not renderer FPS.

## Architecture choice
https://www.nuancelabs.ai/press/nuance-labs-series-a-release describes native joint audiovisual conversation. Our independent local components cannot be assumed to match it.

First evaluate https://github.com/genesisinteractive/LiveTalk-Unity on Windows D3D12/WebGPU using its sample scene, authorized Tess portrait, and authorized speech sample. Package includes LivePortrait, MuseTalk and separate Qwen3-TTS dependency; test external audio path before integration. Verify code, weights and face-detector licenses separately before commercial release. No dependency installed yet.

Research alternative https://github.com/avaturn-live/avtr-1 takes both speakers' audio, but NVIDIA/TensorRT requirements and noncommercial renderer/streamer terms make it unsuitable as the default on the RX 6700 XT or for future sales without permissions. See https://huggingface.co/avaturn-live/avtr-1. Published speed measured on A100. LivePortrait-AMD upstream ROCm path is not Windows-supported: https://github.com/thebestryan/LivePortrait-AMD.

## Acceptance tests
- Render authorized canonical portrait with independent facial and head motion, no whole-image-only transform.
- Idle/listen for 30 seconds: natural blinking, restrained nods and gaze, mouth stays closed unless appropriate, no short obvious repeat.
- Speak 30 seconds: phoneme-aligned lip motion, stable identity, no warping; track actual FPS and dropped frames.
- Transition listen/speak/listen without resets or freezing; cancel queued audio and motion together on interruption.
- Log cold/warm first-audio and first-frame latency, p50/p95, VRAM and CPU/RAM usage with Ollama also loaded. Target 24–30 FPS, under 2 s warm first response, not promises.
- Test 12-minute conversation for drift, leaks, responsiveness; no paid fallback.
- Word highlighting requires real timestamps or alignment, not fabricated timing.
- Commercial mode requires model and asset rights audit; no personal ChatGPT allowance for customer calls.
