# Mini Tess v2.9.0 — face-only S20 FE candidate

Base: working v2.7.0 commit 28d69a9127b24fe5bc671f3cc0ca111fd0313856. New branch; existing releases and main remain untouched. Version code 20900, same application ID and signing configuration. Existing SQLite settings, history, notes, downloaded Qwen and Kokoro models retained.

- Opens directly in the existing landscape vector face, with blinks, expression, eye rolls, lip sync, speech, camera look and BLE hooks retained. Settings route is a plain control panel with model, voice, typed chat, and memory controls; no 3D or portrait renderer is instantiated. Legacy renderer sources/dependencies remain dormant to avoid destabilizing the baseline.
- Opt-in spontaneous desk banter without microphone or camera; existing mic-armed companion/rival mode remains available with its 10-minute wake session and loop guard. Stop pauses proactive speech; reopening face or re-enabling a feature resumes it. Family-friendly and quiet-hours controls retained. Existing notes/history and explicit voice memory commands retained.
- Opt-in foreground news checks about every 20 minutes; privacy-preserving direct BBC and Guardian RSS downloads, bounded size/time, no account data. A conservative lexical match on two fresh headlines (no contradictory number/negation tokens) is required for an alert; this is screening, not factual verification. May miss many real stories. Headlines are treated as data, never injected into model prompts. Sources appear with links in Companion settings. On-demand "check news" works from face without opting in to polling. No general-purpose browsing, weather or background service in this candidate.
- No paid API requirement; keep existing backend selection. No network news requests when disabled except explicit Check news. Never auto-announces during quiet hours, active conversation, or while app is paused. In-flight network may finish within bounded timeout after pause but cannot announce. 
- Personality prompt: concise, dry, occasional disagreement; no invented current facts. Existing family mode and sarcasm sliders retained; news intro respects family setting. Existing voice and latency instrumentation retained.

## Verification
Source review only in this workspace; Android SDK, Gradle and existing signing keys unavailable. Added NewsMatchRulesTest; must run it together with existing JVM tests and lint before building. Do not distribute as an APK until built and tested.

Build on Antigravity or existing signing host:
1. Check out this branch; verify exact HEAD and signing certificate matches installed v2.7.0. Run `cd android && gradle :app:testDebugUnitTest :app:lintRelease`.
2. Use existing `android/build-signed-hotfix.sh` signing flow. No generated or replacement signing key. Check APK version code 20900, ARM64 native libs and matching certificate; upgrade without uninstalling.
3. On SM-G781 (Galaxy S20 FE): cold launch directly to face; test face gestures, text/voice, Qwen/Kokoro model retention, memory/history, Alexa cooldown, stop, mute, app pause, quiet hours, family toggle, opt-in banter, offline fallback, feed availability, manual news, links, dedup, no overlapping speech, and charging/thermal behavior during long desk sessions.
4. If any regression, retain v2.7.0 as baseline; do not overwrite known-good release. Do not uninstall to downgrade unless data is backed up. No production deployment.
