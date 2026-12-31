# Mini TESS v2.9.1 — ESP32 Pan/Tilt Enclosure Integration Guide

This guide documents the modular ESP32 BLE controller, simulated hardware mode, wire protocol, calibration safety locks, and solderless wiring plan for the Mini TESS 3D-printed robotic enclosure.

> **Important Assembly Warning:** Do **not** assume default GPIO pins (`18` / `19`) or default soft limits match your physical 3D-printed assembly. Verify signal wiring, power rails, horn alignment, and mechanical clearances with **no phone weight mounted** before arming live motion.

---

## 1. Architecture (Isolated from Core App)

- **`HeadMotionController`** ([HeadMotionController.kt](file:///home/antigravity/TalkingTess-hotfix/android/app/src/main/java/com/talkingtess/avatar/hardware/HeadMotionController.kt)):
  - Owns transport switching (`SimulatedHeadActuatorTransport` vs `AndroidBleHeadActuatorTransport`).
  - Applies `ServoCalibrationConfig` (soft limits, neutral offsets, axis inversion, max speed cap).
  - Runs `HeadGestureEngine` (`NOD`, `SHAKE`, `CURIOUS_TILT`, `GREETING_PERK`, slow idle micro-sway, and speech-synchronized vertical pitch driven by live mouth envelope).
  - Deadband-filters (`1.2°`) and rate-limits (`55 ms` minimum interval) frames; suppresses non-essential idle servo moves when `thermalLevel >= 3`.
  - Latches **`emergencyStop()`** immediately, disarming live motion and sending `TESS1 ESTOP` when connected.
- **`SimulatedHeadActuatorTransport`** (default ON):
  - Full in-memory ESP32 simulator validating CRC-8 framing, E-STOP latching, resume, pose clamping, and unexpected-disconnect recovery without physical hardware.
- **`AndroidBleHeadActuatorTransport`** ([AndroidBleHeadActuator.kt](file:///home/antigravity/TalkingTess-hotfix/android/app/src/main/java/com/talkingtess/avatar/hardware/AndroidBleHeadActuator.kt)):
  - Android BLE GATT Nordic UART Service (NUS) client with automatic scanning, MTU request, ACK notifications, and bounded reconnect backoff.
  - All Bluetooth permissions (`BLUETOOTH_SCAN` `neverForLocation`, `BLUETOOTH_CONNECT`, `bluetooth_le required="false"`) are optional; the app runs fully without BLE hardware.
- **ESP32 Firmware:** [esp32_mini_tess_servos.ino](file:///home/antigravity/TalkingTess-hotfix/firmware/esp32_mini_tess_servos/esp32_mini_tess_servos.ino)
  - Servos stay **detached** on boot until the first valid calibrated command arrives (eliminates violent startup snaps).
  - Syncs current angle on first pose, ramps smoothly at 50 Hz capped by requested `V` speed, and detaches coils after 4 seconds idle to eliminate buzz, gear wear, and heat.

---

## 2. Wire Protocol (BLE Nordic UART Service)

| Item | Value |
|------|-------|
| Advertised Device Name | `MiniTess-Head` |
| Service UUID | `6E400001-B5A3-F393-E0A9-E50E24DCCA9E` |
| TX Characteristic (Write: Android → ESP32) | `6E400002-B5A3-F393-E0A9-E50E24DCCA9E` |
| RX Characteristic (Notify: ESP32 → Android) | `6E400003-B5A3-F393-E0A9-E50E24DCCA9E` |

**ASCII Frames (newline terminated, XOR CRC-8 hex over ASCII bytes before ` C:`):**
- Pose command: `TESS1 Y:+12.5 P:-04.0 V:090 C:<XX>\n`
  - Hard protocol clamp: Yaw `[-65°, +65°]`, Pitch `[-25°, +30°]`, Speed `[10, 180] °/s`
- Emergency stop: `TESS1 ESTOP C:<XX>\n` → ESP32 detaches both servos immediately, latches E-STOP, responds `OK ESTOP\n`
- Clear E-STOP: `TESS1 RESUME C:<XX>\n` → ESP32 clears latch (Android leaves live motion disarmed until user re-arms), responds `OK RESUME\n`
- Pose ACK: `OK Y:+12.5 P:-04.0\n`

---

## 3. Configurable Pinout & Power Requirements (Reference Only)

Default compile-time macros in `esp32_mini_tess_servos.ino` (override with `#define PIN_PAN_SERVO` / `#define PIN_TILT_SERVO` or match your actual harness):

| Signal | Reference Pin | Notes |
|--------|---------------|-------|
| Pan Servo Signal (Orange/Yellow) | `GPIO 18` (configurable) | Verify against actual board & wiring |
| Tilt Servo Signal (Orange/Yellow) | `GPIO 19` (configurable) | Verify against actual board & wiring |
| Servo `VCC` (Red) | Dedicated **5V ≥ 2A** supply | **Do NOT power MG90S servos from ESP32 `3V3` or weak PC USB** |
| Servo `GND` (Brown/Black) | Common `GND` shared with ESP32 | Mandatory reference ground for 3.3V PWM |

> **Brownout Warning:** Two MG90S servos moving under phone weight can spike `1.2–1.8 A`. Use a dedicated 5V ≥ 2A supply for the servos with GND tied to ESP32 GND.

---

## 4. Safety Locks & Calibration Workflow

1. **Cold-boot safety lock:** `esp32LiveArmed` is **always `false`** on process start, even if previously armed.
2. **Test in Simulated Mode first:** Settings → **ESP32 Pan/Tilt Enclosure** → enable controller → keep **Simulated hardware mode** ON → **Connect Sim** → test jog/center/gestures/E-STOP.
3. **Physical calibration (no phone mounted first):**
   - Flash `esp32_mini_tess_servos.ino` using Arduino IDE 2.x (`esp32` board package + `ESP32Servo` library).
   - Verify Serial Monitor prints `[BLE] Advertising as MiniTess-Head (servos detached until armed)`.
   - Switch off **Simulated hardware mode**, tap **Scan BLE**, select `MiniTess-Head`, and tap **Connect BLE**.
   - Adjust **Pan/Tilt GPIO** (match firmware), **neutral trim offsets** (`±20°`), **invert axis**, and **max speed cap**.
   - Use **Pan ±10°**, **Tilt ±8°**, **Center**, **Nod**, **Shake**, and **Tilt** to confirm free travel and cable slack.
   - Toggle **Mark calibrated & safe**, then **Arm live automatic servo motion**.
4. **Emergency Stop:** Tap the red **`E-STOP`** pill (top-left of the robot face while armed) or **EMERGENCY STOP** in Settings at any time to detach servos and latch halt.
