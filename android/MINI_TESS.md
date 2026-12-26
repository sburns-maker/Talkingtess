# Mini Tess v2.4.0
A stationary landscape robot display for the case-free Galaxy S20 FE (SM-G781).
From Settings choose **Open Mini Tess · Robot face**. Tap the face or Talk to start
a conversation. Stop disarms hands-free listening. Hands-free uses the existing
conversation loop after the first user-initiated turn; it is not a wake-word detector.
Exit robot or Android Back returns to the usual TalkingTess avatar and restores
normal screen orientation and timeout. Robot display preference survives app restart.
No Filament rendering is created in robot mode; existing models, history, voices
and memory remain untouched. No new paid APIs or hardware are required.

## Qualification before signed release
- Run the existing signed build script from the release environment, using the existing
  signing key and pinned native dependencies; testDebugUnitTest, lintVitalRelease,
  assembleRelease, apksigner verify, and confirm versionCode 20400.
- Upgrade the installed 2.3.0 without uninstalling; confirm models and settings retained.
- Open the robot display; check both landscape orientations, tap face, permission flow,
  voice, captions, blink/gaze and audio-driven mouth, hands-free loop, Stop, app background,
  Exit, restart into robot mode, then return to portrait/3D mode.
- Test on the Galaxy S20 FE with Qwen + Kokoro: measure response time, RAM, and heat.
  This change only removes the 3D renderer workload; it does not promise faster inference.
- For extended desk use, avoid maximum brightness and continuous charging if the phone heats.
  Small facial motion does not eliminate OLED burn-in risk; exit or turn off when unused.
