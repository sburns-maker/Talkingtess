# Mini Tess v2.6.0 — Companion behavior

- Preserve v2.5.0 robot and original avatar, local Qwen, Kokoro, memory, and explicit Look.
- Arm mic, then open Companion and enable spontaneous banter. Bounded 10-minute foreground session; Stop, exit, pause, expiry and recognition errors disarm and clear opt-ins. No background listening. 
- On-device recognition hears a leading Alexa wake phrase; the robot can respond with a short, rotating original quip without passing ambient speech to any LLM or memory. No Alexa control or emitted wake word in canned replies.
- Idle remarks require three minutes without a recognized utterance, share a two-minute cooldown with rivalry and presence. Unsolicited speech does not open follow-up capture. No unsolicited remarks from 10 PM to 7 AM local time.
- Optional camera presence checks require both separate opt-in and camera permission. Single local ML Kit snapshot at eligible idle/rearm cycles, at least 90 seconds apart and only outside active follow-up. A possible person label can trigger a greeting on arrival. Not identity recognition, full vision, or guaranteed presence detection. No saved/uploaded photographs. Failed scans disable presence checks. Grant permission using Look, then re-arm and enable.
- Playful squint, asymmetric eyebrow, side-eye and crooked smile. Existing voice and animation pipeline retained.
- No new dependencies, paid APIs, or changes to package identity.

## Build verification required in Antigravity
Use existing signing script/key. Run testDebugUnitTest, lintVitalRelease, assembleRelease, apksigner and ABI/ELF audit. Keep main untouched and publish prerelease only after build checks. Physical Samsung test: arm/stop, permission denial/allow, Alexa quip and cooldown, three-minute idle, camera checks with no person/possible person, quit while scanning/synthesizing, quiet hours, wake phrase and follow-ups, offline Qwen/Kokoro, original avatar regression. Validate notifications or errors aren't hidden, camera/mic indicators and no network from unsolicited paths. Android recognition availability varies by device. No APK built in source editing environment.
