# Mini Tess v2.8.1 — experimental offline streaming listening

This is source-only until Antigravity compiles/signs it. Main and v2.8.0 remain untouched.

## Behavior
- Settings > Offline Listening: explicitly download the English Zipformer2 streaming model (~73 MB), then enable the listener. Uses the existing sherpa-onnx AAR, no paid service.
- AudioRecord 16 kHz mono PCM16; two CPU threads; incremental greedy decoding. Armed listening keeps capture through idle/silent endpoints. Manual Talk ends on no match. Trailing silence target 800 ms after speech; 20 second utterance limit. The existing 10-minute arm timeout, wake routing, echo guard and quiet hours remain in charge.
- The decoder stays warm between turns. Cancel invalidates callbacks, and the single worker releases the microphone before Android fallback. No recording files or audio uploads by this listener. Downstream transcript use follows existing backend settings.
- New engine is opt-in. If a caught runtime error occurs, Android on-device recognition is used for the rest of that process until toggled off/on; no implicit network recognition while this option is enabled. Native crashes cannot be caught by Kotlin, so validate before wider rollout.
- Model source: https://huggingface.co/csukuangfj/sherpa-onnx-streaming-zipformer-en-2023-06-26 (Apache-2.0); fixed revision 6037ea07e3abfe599ad00d418968bcf9656e7472; the three INT8 ONNX files use upstream SHA-256 pointers; token table is pinned and checked for 502 sequential unique symbols. Download is bounded and installed only after verification. No ASR model bundled in APK.
- Existing transcript callbacks and UI diagnostics are reused; MIC-OFFLINE log records readiness, endpoints and fallback. The observed end-to-end response delay still includes recognition, LLM and TTS. This is not full-duplex barge-in or background service operation.

## Antigravity rebuild
1. Fetch and checkout android-mini-tess-v2.8.1, fast-forward only. Preserve the preceding GPU crash recovery and benchmark changes.
2. Verify exact v2.0.4 AAR class signatures for OnlineRecognizer/OnlineStream/FeatureConfig/etc.; compile against the existing pinned AAR. If the AAR differs from the documented upstream API, adjust adapter only, record the change, and retain the Android fallback. Verify the selected INT8 model trio in a real inference smoke test with the upstream sample WAV. Do not bypass download checksum failures.
3. Run :app:testDebugUnitTest, :app:lintVitalRelease, :app:assembleRelease via existing android/build-signed-hotfix.sh with the existing release signing credentials (do not print credentials). Run existing Python/Node regressions and APK native library/signature audit. Publish a signed v2.8.1 prerelease artifact; do not change main or v2.8.0.
4. If no real phone available, label the release experimental and report unverified behavior rather than claim phone benchmarks.

## Phone acceptance tests
- On Fold 6 and S20 FE install over v2.8.0, preserve memory/settings/voice models; initial offline switch is off.
- Install model over Wi-Fi, enable, turn on airplane mode, Talk: say "Tess, hello", then a longer question. Arm, wait through 30 seconds of silence, speak again; should not produce repeated Android mic 7/8/11 errors. Disarm and verify microphone indicator goes off. Repeat, cancel immediately during startup, background app, deny/revoke microphone permission, then toggle back to Android.
- Check wake commands, Alexa cooldown and self-echo filtering, no unsolicited replies to unrelated speech, TTS voice, and that no recording remains after disarm. Test using cached reflex audio and ordinary conversation separately.
- Compare real speech-end to first audible response, endpoint delay, missed words and false wake count for both engines; test warm/cold, RAM and thermals over 10 minutes. Do not use full GPU benchmark until the earlier crash recovery has been physically tested.
- No physical latency results or compilation claimed here. Model startup can still delay first listening; the two-thread ASR model consumes CPU/RAM and may need tuning on S20 FE. No true duplex or OS background service.
