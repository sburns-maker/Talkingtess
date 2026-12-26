# Mini Tess v2.8.1 — conservative field-test hotfix

Base ed103f58930fa889758f8065eb47cdb135b82fc3. Fold 6 field logs showed Vulkan Adreno 750, reported 7/28 layers, moderate thermal throttling, FP32 XNNPACK RTF 0.61–0.85, and Android recognition errors 7/8/11. The full benchmark froze/crashed; native crash cause is not yet known.

- Separate CPU and four-layer GPU test buttons. Skip tests under thermal/RAM pressure, while TTS is synthesizing, or with a 4B model. Reduced batch and token limit; cooperative deadline cannot interrupt a wedged native call.
- Normal offload temporarily capped at 7 layers, 4 under moderate heat; disabled at severe heat or low memory. Persistent checkpoint before GPU load/generation and benchmarks triggers CPU settings recovery on restart after interruption. Does not isolate Vulkan in a separate process; native driver crashes still possible.
- Pause background reflex warmup on benchmark/voice change/disable. Cache warmup is manual, not automatic on robot entry.
- Retry recognizer busy/disconnected twice, preserving offline-only mode, then surface failure. Cancel pending retry on stop. Does not yet replace Android SpeechRecognizer with an embedded streaming ASR model.
- Existing identity, memory, models, voices and signing configuration unchanged.

## Qualification (pending)
This branch was edited without an Android SDK/NDK, release signing key or physical phone. Compile and run unit tests, lint, native tests and APK audit using the existing signing environment; do not publish until successful. Verify upgrade data preservation, CPU test first, 4-layer test on cool Fold 6, recovery after simulated abrupt termination, manual warmup and speech retry and disarm. Measure actual end-to-end response times. Separate-process native GPU/ASR architecture remains subsequent work.
