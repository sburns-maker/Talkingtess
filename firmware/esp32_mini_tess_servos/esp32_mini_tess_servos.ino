/*
 * Mini TESS v2.9.1 — ESP32 Dual-Servo Pan/Tilt Head Firmware (BLE Nordic UART)
 *
 * IMPORTANT HARDWARE VERIFICATION WARNING:
 *   Do NOT assume servo pin assignments or mechanical limits match your 3D-printed enclosure.
 *   Verify PIN_PAN_SERVO, PIN_TILT_SERVO, and mechanical travel BEFORE mounting phone weight!
 *
 * Wire protocol (BLE NUS):
 *   Service UUID : 6E400001-B5A3-F393-E0A9-E50E24DCCA9E
 *   TX (Write)   : 6E400002-B5A3-F393-E0A9-E50E24DCCA9E   (Android -> ESP32)
 *   RX (Notify)  : 6E400003-B5A3-F393-E0A9-E50E24DCCA9E   (ESP32 -> Android)
 *   Pose frame   : TESS1 Y:+12.5 P:-04.0 V:090 C:<XX>\n
 *   Safety cmds  : TESS1 ESTOP C:<XX>\n   -> immediate coil detach + latched halt
 *                  TESS1 RESUME C:<XX>\n  -> clears E-STOP latch
 *   XX = uppercase hex XOR CRC-8 over ASCII bytes before " C:".
 *
 * Safety highlights:
 *   - Servos stay DETACHED on boot until the first valid calibrated command arrives (no startup snap).
 *   - Dedicated 5V >=2A supply required for servos with shared GND to ESP32.
 *   - Automatic PWM coil detach after 4s idle to prevent buzz, gear wear, and heat.
 *   - Disconnect gently returns toward center only if not E-STOP latched.
 */

#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <ESP32Servo.h>

// ---- CONFIGURABLE PINS & MECHANICAL BOUNDS (VERIFY ON YOUR ASSEMBLY!) ----
#ifndef PIN_PAN_SERVO
#define PIN_PAN_SERVO  18
#endif
#ifndef PIN_TILT_SERVO
#define PIN_TILT_SERVO 19
#endif

static const int SERVO_MIN_US  = 500;
static const int SERVO_MAX_US  = 2400;
static const int SERVO_FREQ_HZ = 50;

static const float CENTER_ANGLE_DEG   = 90.0f;
static const float HARD_MIN_YAW_DEG   = -65.0f;
static const float HARD_MAX_YAW_DEG   =  65.0f;
static const float HARD_MIN_PITCH_DEG = -25.0f;
static const float HARD_MAX_PITCH_DEG =  30.0f;
static const float MIN_SPEED_DPS      = 10.0f;
static const float MAX_SPEED_DPS      = 180.0f;

static const unsigned long IDLE_DETACH_MS = 4000UL;
static const unsigned long LOOP_PERIOD_MS = 20UL; // 50 Hz smooth ramp

// ---- BLE Nordic UART Service UUIDs ----
#define BLE_DEVICE_NAME   "MiniTess-Head"
#define SERVICE_UUID      "6E400001-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHAR_TX_UUID      "6E400002-B5A3-F393-E0A9-E50E24DCCA9E"
#define CHAR_RX_UUID      "6E400003-B5A3-F393-E0A9-E50E24DCCA9E"

Servo panServo;
Servo tiltServo;

BLECharacteristic* rxCharacteristic = nullptr;
volatile bool deviceConnected = false;

String rxLineBuf;
portMUX_TYPE bufMux = portMUX_INITIALIZER_UNLOCKED;

float currentYawDeg   = 0.0f;
float currentPitchDeg = 0.0f;
float targetYawDeg    = 0.0f;
float targetPitchDeg  = 0.0f;
float moveSpeedDps    = 75.0f;

bool servosAttached = false;
bool hasReceivedPose = false;
bool estopLatched = false;
unsigned long lastMoveTimeMs = 0UL;
unsigned long lastLoopMs = 0UL;

static uint8_t crc8Xor(const String& payload) {
  uint8_t crc = 0;
  for (size_t i = 0; i < payload.length(); ++i) {
    crc ^= static_cast<uint8_t>(payload[i]);
  }
  return crc;
}

static float clampf(float v, float lo, float hi) {
  if (v < lo) return lo;
  if (v > hi) return hi;
  return v;
}

static void detachServos() {
  if (servosAttached) {
    panServo.detach();
    tiltServo.detach();
    servosAttached = false;
  }
}

static void attachServosIfNeeded() {
  if (estopLatched) return;
  if (!servosAttached) {
    panServo.setPeriodHertz(SERVO_FREQ_HZ);
    tiltServo.setPeriodHertz(SERVO_FREQ_HZ);
    panServo.attach(PIN_PAN_SERVO, SERVO_MIN_US, SERVO_MAX_US);
    tiltServo.attach(PIN_TILT_SERVO, SERVO_MIN_US, SERVO_MAX_US);
    servosAttached = true;
  }
}

static void writeServoAngles(float yawDeg, float pitchDeg) {
  if (estopLatched) return;
  attachServosIfNeeded();
  float panPos  = clampf(CENTER_ANGLE_DEG + yawDeg, 25.0f, 155.0f);
  float tiltPos = clampf(CENTER_ANGLE_DEG + pitchDeg, 60.0f, 120.0f);
  panServo.writeMicroseconds((int)(SERVO_MIN_US + (panPos / 180.0f) * (SERVO_MAX_US - SERVO_MIN_US)));
  tiltServo.writeMicroseconds((int)(SERVO_MIN_US + (tiltPos / 180.0f) * (SERVO_MAX_US - SERVO_MIN_US)));
}

static void notifyLine(const char* text) {
  if (!deviceConnected || rxCharacteristic == nullptr) return;
  rxCharacteristic->setValue(reinterpret_cast<uint8_t*>(const_cast<char*>(text)), strlen(text));
  rxCharacteristic->notify();
}

static void sendAck(float yawDeg, float pitchDeg) {
  char out[64];
  snprintf(out, sizeof(out), "OK Y:%+05.1f P:%+05.1f\n", yawDeg, pitchDeg);
  notifyLine(out);
}

static void handleCommandLine(const String& rawLine) {
  String line = rawLine;
  line.trim();
  if (!line.startsWith("TESS1 ")) return;

  int cIdx = line.indexOf(" C:");
  if (cIdx < 0 || cIdx + 5 > (int)line.length()) return;

  String payload = line.substring(0, cIdx);
  String hexCrc  = line.substring(cIdx + 3, cIdx + 5);
  uint8_t expected = crc8Xor(payload);
  uint8_t received = static_cast<uint8_t>(strtoul(hexCrc.c_str(), nullptr, 16));
  if (expected != received) {
    return; // Silently drop corrupted BLE packet
  }

  if (payload == "TESS1 ESTOP") {
    estopLatched = true;
    detachServos();
    targetYawDeg = currentYawDeg;
    targetPitchDeg = currentPitchDeg;
    Serial.println("[SAFETY] ESTOP latched — servos detached");
    notifyLine("OK ESTOP\n");
    return;
  }

  if (payload == "TESS1 RESUME") {
    estopLatched = false;
    Serial.println("[SAFETY] ESTOP cleared — ready for calibrated commands");
    notifyLine("OK RESUME\n");
    return;
  }

  if (estopLatched) {
    return;
  }

  int yIdx = payload.indexOf("Y:");
  int pIdx = payload.indexOf("P:");
  int vIdx = payload.indexOf("V:");
  if (yIdx < 0 || pIdx < 0 || vIdx < 0) return;

  float parsedYaw   = payload.substring(yIdx + 2, pIdx).toFloat();
  float parsedPitch = payload.substring(pIdx + 2, vIdx).toFloat();
  float parsedSpeed = payload.substring(vIdx + 2).toFloat();

  targetYawDeg   = clampf(parsedYaw, HARD_MIN_YAW_DEG, HARD_MAX_YAW_DEG);
  targetPitchDeg = clampf(parsedPitch, HARD_MIN_PITCH_DEG, HARD_MAX_PITCH_DEG);
  moveSpeedDps   = clampf(parsedSpeed, MIN_SPEED_DPS, MAX_SPEED_DPS);

  if (!hasReceivedPose) {
    // Sync current pose on first command to prevent an unexpected full-speed snap.
    currentYawDeg = targetYawDeg;
    currentPitchDeg = targetPitchDeg;
    writeServoAngles(currentYawDeg, currentPitchDeg);
    hasReceivedPose = true;
  }
  lastMoveTimeMs = millis();
  sendAck(targetYawDeg, targetPitchDeg);
}

class TessServerCallbacks : public BLEServerCallbacks {
  void onConnect(BLEServer*) override {
    deviceConnected = true;
    Serial.println("[BLE] Android client connected");
  }
  void onDisconnect(BLEServer* server) override {
    deviceConnected = false;
    if (!estopLatched && hasReceivedPose) {
      Serial.println("[BLE] Client disconnected — returning gently to center");
      targetYawDeg = 0.0f;
      targetPitchDeg = 0.0f;
      moveSpeedDps = 40.0f;
      lastMoveTimeMs = millis();
    } else {
      detachServos();
    }
    server->startAdvertising();
  }
};

class TessTxCallbacks : public BLECharacteristicCallbacks {
  void onWrite(BLECharacteristic* characteristic) override {
    auto raw = characteristic->getValue();
    if (raw.length() == 0) return;
    portENTER_CRITICAL(&bufMux);
    for (size_t i = 0; i < raw.length(); ++i) {
      rxLineBuf += static_cast<char>(raw[i]);
    }
    if (rxLineBuf.length() > 512) {
      rxLineBuf = "";
    }
    portEXIT_CRITICAL(&bufMux);
  }
};

void setup() {
  Serial.begin(115200);
  Serial.printf("Mini Tess v2.9.1 ESP32 Head (pan=GPIO%d tilt=GPIO%d — verify assembly!)\n",
                PIN_PAN_SERVO, PIN_TILT_SERVO);

  ESP32PWM::allocateTimer(0);
  ESP32PWM::allocateTimer(1);
  // Safe startup: keep servos DETACHED until the first calibrated command arrives.

  BLEDevice::init(BLE_DEVICE_NAME);
  BLEServer* server = BLEDevice::createServer();
  server->setCallbacks(new TessServerCallbacks());

  BLEService* service = server->createService(SERVICE_UUID);
  rxCharacteristic = service->createCharacteristic(
      CHAR_RX_UUID,
      BLECharacteristic::PROPERTY_NOTIFY
  );
  rxCharacteristic->addDescriptor(new BLE2902());

  BLECharacteristic* txCharacteristic = service->createCharacteristic(
      CHAR_TX_UUID,
      BLECharacteristic::PROPERTY_WRITE | BLECharacteristic::PROPERTY_WRITE_NR
  );
  txCharacteristic->setCallbacks(new TessTxCallbacks());

  service->start();
  BLEAdvertising* advertising = BLEDevice::getAdvertising();
  advertising->addServiceUUID(SERVICE_UUID);
  advertising->setScanResponse(true);
  advertising->setMinPreferred(0x06);
  advertising->setMinPreferred(0x12);
  BLEDevice::startAdvertising();
  Serial.println("[BLE] Advertising as MiniTess-Head (servos detached until armed)");
}

void loop() {
  while (true) {
    String line;
    bool hasLine = false;
    portENTER_CRITICAL(&bufMux);
    int nl = rxLineBuf.indexOf('\n');
    if (nl >= 0) {
      line = rxLineBuf.substring(0, nl);
      rxLineBuf.remove(0, nl + 1);
      hasLine = true;
    }
    portEXIT_CRITICAL(&bufMux);
    if (!hasLine) break;
    handleCommandLine(line);
  }

  unsigned long now = millis();
  if (now - lastLoopMs >= LOOP_PERIOD_MS) {
    float dt = (now - lastLoopMs) / 1000.0f;
    lastLoopMs = now;
    if (dt > 0.1f) dt = 0.02f;

    if (!estopLatched && hasReceivedPose) {
      float maxStep = moveSpeedDps * dt;
      float dYaw   = targetYawDeg - currentYawDeg;
      float dPitch = targetPitchDeg - currentPitchDeg;
      bool moved = false;

      if (fabsf(dYaw) > 0.05f) {
        currentYawDeg += clampf(dYaw, -maxStep, maxStep);
        moved = true;
      }
      if (fabsf(dPitch) > 0.05f) {
        currentPitchDeg += clampf(dPitch, -maxStep, maxStep);
        moved = true;
      }

      if (moved) {
        writeServoAngles(currentYawDeg, currentPitchDeg);
        lastMoveTimeMs = now;
      } else if (servosAttached && (now - lastMoveTimeMs >= IDLE_DETACH_MS)) {
        detachServos();
      }
    }
  }
}
