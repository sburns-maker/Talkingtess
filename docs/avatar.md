# Avatar prototype
The browser currently animates the entire still portrait with small transforms driven by idle, listening, thinking and speaking states. This is not facial animation, nodding anatomy, blinking or lip sync.

Candidates to benchmark:
- https://github.com/thebestryan/LivePortrait-AMD (driving-video portrait motion; check exact RX 6700 XT compatibility)
- https://github.com/lipku/LiveTalking (audio-driven lip sync and idle clips; upstream GPU assumptions need validation)
- https://github.com/genesisinteractive/LiveTalk-Unity (ONNX WebGPU Windows path; verify hardware and model licensing)

Do not auto-install third-party forks until dependency, license and model-weight review. Use authorized Tess portrait and motion footage. First run separate idle clip and speech clip benchmarks, record cold/warm latency, output resolution, sustained FPS, VRAM and audio/video sync. Target 24 FPS and under 2 seconds warm response-to-motion where feasible, not guaranteed. Do not substitute whole-image animation for a completed facial engine. Preserve local audio fallback and reduced-motion controls.
