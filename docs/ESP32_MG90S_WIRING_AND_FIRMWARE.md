# Mini Tess v2.8.0 — Solderless ESP32 + Dual MG90S Pan/Tilt Head Guide

Build a real BLE-controlled pan-and-tilt desktop stand for Mini Tess using **100% solderless parts**. The app works completely normally with no hardware connected, and **live servo movement stays safety-locked until connected AND calibrated**.

---

## 1. Solderless Parts List (BOM)

| Qty | Part | Notes |
|-----|------|-------|
| 1 | ESP32 DevKitC (30-pin or 38-pin) **with pre-soldered header pins** | Avoid bare unpopulated boards |
| 2 | TowerPro **MG90S** metal-gear micro servos (180°) | 1× Pan (horizontal), 1× Tilt (vertical) |
| 1 | 2-axis pan/tilt bracket kit sized for MG90S / SG90 | Includes screws & plastic horns |
| 1 | Dedicated **5V ≥ 2A** power supply (e.g., 5V 2A USB breakout or buck converter) | Do **not** power both MG90S servos from ESP32 `3V3` |
| 1 | Mini breadboard **or** two 3-port **Wago 221-413** lever nuts | Clean solderless 5V & GND power bus |
| 1 pack | Male-to-Female & Female-to-Female **DuPont jumper wires** | Standard 2.54 mm pitch |
| 1 | Phone cradle / Velcro strap / zip ties | Mount phone screen to tilt bracket |

---

## 2. Wiring Diagram (Mandatory Separate 5V Rail + Shared GND)

```text
  Dedicated 5V >= 2A Supply
    (+5V) ──┬───────────────────────► Pan MG90S  VCC (Red)
            └───────────────────────► Tilt MG90S VCC (Red)

    (GND) ──┬───────────────────────► Pan MG90S  GND (Brown/Black)
            ├───────────────────────► Tilt MG90S GND (Brown/Black)
            └───────────────────────► ESP32      GND   (REQUIRED common ground!)

  ESP32 DevKitC (powered by its own USB cable)
    GPIO 18 ────────────────────────► Pan MG90S  Signal (Orange/Yellow)
    GPIO 19 ────────────────────────► Tilt MG90S Signal (Orange/Yellow)
```

> **Important Brownout Warning:** Two MG90S servos stalling or accelerating together can draw **1.2–1.8 A**. Powering them from the ESP32's `3V3` pin or weak PC USB port will cause ESP32 brownout resets (`Brownout detector was triggered`). Always use a dedicated 5V ≥ 2A rail for the red servo wires and tie the **GND** rails together so the 3.3V PWM signal has a clean reference.

---

## 3. Flash the ESP32 Firmware

1. Open [esp32_mini_tess_servos.ino](file:///home/antigravity/TalkingTess-hotfix/firmware/esp32_mini_tess_servos/esp32_mini_tess_servos.ino) in Arduino IDE 2.x.
2. Install the **esp32** board package (Espressif Systems) via Boards Manager.
3. Install **ESP32Servo** (by Kevin Harrington / John K. Bennett) via Library Manager.
4. Select your ESP32 Dev Module board and serial port, then click **Upload**.
5. Open Serial Monitor at `115200` baud — you should see:
   ```text
   Mini Tess v2.8.0 ESP32 MG90S Head starting...
   [BLE] Advertising as MiniTess-Head
   ```

---

## 4. Mechanical Centering & Safety Calibration (Do Before Arming!)

1. **Power up the ESP32 first** with the plastic servo horns **unscrewed** — the firmware automatically commands both servos to exact mechanical center (`90° / 90°`).
2. Attach the Pan bracket facing straight forward and the Tilt cradle level, then tighten the horn screws.
3. On your Samsung device in **Mini Tess v2.8.0**:
   - Open **Settings → Physical Robot (ESP32 MG90S Servos)**.
   - Enable **ESP32 Head Bridge** and tap **Scan BLE**.
   - Select **`MiniTess-Head`** (or enter its BLE MAC address) and wait for **Connected**.
   - Note that **Live Movement remains LOCKED** while uncalibrated.
   - Use **Center (0°/0°)**, **Pan ±10°**, and **Tilt ±8°** to verify direction and cable clearance.
   - Adjust **Pan/Tilt Trim**, **Invert Axis**, and **Min/Max Soft Limits** (defaults: Pan `±45°`, Tilt `-15°..+20°`).
   - Run **Gentle Sweep Test** to confirm zero binding or strain on the phone mount.
   - Once verified, toggle **Mark Calibrated & Arm Live Movement**.

---

## 5. Wire Protocol Reference

- **BLE Service:** Nordic UART Service (`6E400001-B5A3-F393-E0A9-E50E24DCCA9E`)
- **Write (Android → ESP32):** `6E400002-B5A3-F393-E0A9-E50E24DCCA9E`
- **Notify ACK (ESP32 → Android):** `6E400003-B5A3-F393-E0A9-E50E24DCCA9E`
- **Command Frame:** `TESS1 Y:+12.5 P:-04.0 V:090 C:<XX>\n` (`XX` = XOR CRC-8 hex over payload before ` C:`)
- **ACK Frame:** `OK Y:+12.5 P:-04.0\n`
- **Idle Protection:** Servos automatically detach PWM 4 seconds after movement stops to prevent buzz and heat buildup.
