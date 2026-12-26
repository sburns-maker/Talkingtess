# Mini Tess v2.5.0 — Listening, personality, vision

- In Mini Tess, tap **Arm mic** to start a ten-minute foreground-only, device-local
  Android recognition session. Say "Hey Tess" or "Hey Tess, [question]"; after an
  answer, follow-ups are accepted for 45 seconds. Silence restarts the recognizer
  with a delay; errors disarm; Stop, exit, pause and timeout disarm. Not an always-on
  hardware wake-word engine. No unattended network recognition fallback. Normal
  Talk uses the normal Android recognizer, which may use a network.
- **Look** requests camera permission on first tap; tap again after granting.
  Say "Hey Tess, look at this" or ask "What do you see?" after waking. Select
  front or rear camera. CameraX grabs one frame in memory and Google's bundled ML Kit
  model returns up to three likely category labels. Images are not saved or sent to
  a backend; no facial identification or full visual reasoning. Camera closes
  before the response. Stop cancels an active camera request.
- Local Qwen and direct remote prompt styles favor dry, family-friendly banter.
  Existing gateway can have its own server-side persona; no claim that Tess can
  control or contact other assistants. No paid APIs added. ML Kit is a new Google
  dependency: verify transitive licensing, APK native libraries and size before release.
- Existing voice, downloaded models, memory and 3D renderer retained.
- Qualification: run unit tests/lint, signed build with original key, APK/ELF audit,
  then physical Samsung test for wake phrase, timeout, foreground/background,
  unrelated speech rejection outside follow-up window, camera permission denial,
  front/rear, clear/unclear images, stop during scan, offline mode, audio playback,
  memory and 3D regressions. Verify no camera remains active after pause or stop.
