# TalkingTess 2.0.1 startup compatibility repair

Base: antigravity-avatar-v2 at 629b0c2910751168077d460fbb4c79e743f1117b.

The reported Samsung force-close has no device exception or tombstone yet. The
original screen invokes Filament immediately, even when initialization threw an
exception; the frame loop can then access partially initialized native resources.
Native aborts cannot be caught by JVM exception handling. This release opens on
a still crop of the existing canonical showcase, retaining microphone, text,
memory, settings, and backend controls. Select **Enable 3D avatar** to start the
unchanged 3D rig explicitly. The guard synchronously records the session before
any JNI initialization, refuses startup if storage fails, and clears the marker
only after clean teardown. After a forced exit, reopen the app in portrait mode.
The 3D renderer now guards initialization and frames, releases the swap chain
before its window, and clears resource handles. Local TTS initialization errors
are handled without intentionally crashing the activity.

## Verification and release
- Run `gradle :app:testDebugUnitTest :app:lintVitalRelease :app:assembleRelease`.
- Use the original signing host and original signing identity:
  `bash android/build-signed-hotfix.sh` from the repository root after exporting
  the four existing TESS_KEY* variables (see android/README.md). Never commit or
  transfer signing credentials. The script rejects a certificate mismatch.
- Install the signed update over v2.0.0 on the actual Samsung, without deleting
  application data. Confirm portrait startup, chat, voice, memory and settings.
  Enable 3D, exercise expressions and lip sync, disable/re-enable it, background
  and reopen, and confirm portrait recovery after interruption.
- If 3D still crashes, keep portrait mode and collect the device crash stack:
  `adb logcat -b crash -d` and `adb logcat -d -s TessFilamentRenderer AndroidRuntime`.
  Redact anything private before sharing. Do not claim native GPU rendering is
  fixed until the actual device test passes.
- Version code 20002, name 2.0.1; app ID and GLB are unchanged.
