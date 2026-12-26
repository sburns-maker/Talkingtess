/*
 * Mini Tess v2.8.0 — Dual MG90S Pan/Tilt Servo Head Firmware (ESP32 + BLE NUS)
 *
 * Protocol (must match Esp32ServoProtocol.kt):
 *   Service UUID : 6E400001-B5A3-F393-E0A9-E50E24DCCA9E (Nordic UART Service)
 *   TX Char UUID : 6E400002-B5A3-F393-E0A9-E50E24DCCA9E (Write from Android)
 *   RX Char UUID : 6E400003-B5A3-F393-E0A9-E50E24DCCA9E (Notify ACK to Android)
 *   Frame format : TESS1 Y:+12.5 P:-04.0 V:090 C:<XX>\n
 *                  XX = uppercase hex XOR CRC-8 over ASCII bytes before " C:".
 *
 * Wiring (100% solderless — see docs/ESP32_MG90S_WIRING_AND_FIRMWARE.md):
 *   Pan MG90S  Signal (Orange/Yellow) -> GPIO 18
 *   Tilt MG90S Signal (Orange/Yellow) -> GPIO 19
 *   Both MG90S VCC (Red)              -> Dedicated 5V >=2A supply (NOT ESP32 3V3!)
 *   Both MG90S GND (Brown/Black)      -> Common GND shared with ESP32 GND
 *
 * Required Arduino libraries:
 *   - ESP32 board package (Espressif Systems, 2.0.x or 3.x)
 *   - ESP32Servo (by Kevin Harrington / John K. Bennett)
 */

#include <BLEDevice.h>
#include <BLEServer.h>
#include <BLEUtils.h>
#include <BLE2902.h>
#include <ESP32Servo.h>

// ---- Hardware pins & safe mechanical bounds for MG90S micro servos ----
static const int PIN_PAN_SERVO  = 18;
static const int PIN_TILT_SERVO = 19;

static const int SERVO_MIN_US = 500;
static const int SERVO_MAX_US = 2400;
static const int SERVO_FREQ_HZ = 50;

static const float CENTER_ANGLE_DEG = 90.0f;
static const float HARD_MIN_YAW_DEG   = -65.0f;
static const float HARD_MAX_YAW_DEG   =  65.0f;
static const float HARD_MIN_PITCH_DEG = -25.0f;
static const float HARD_MAX_PITCH_DEG =  30.0f;
static const float MIN_SPEED_DPS = 10.0f;
static const float MAX_SPEED_DPS = 180.0f;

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

static void attachServosIfNeeded() {
  if (!servosAttached) {
    panServo.setPeriodHertz(SERVO_FREQ_HZ);
    tiltServo.setPeriodHertz(SERVO_FREQ_HZ);
    panServo.attach(PIN_PAN_SERVO, SERVO_MIN_US, SERVO_MAX_US);
    tiltServo.attach(PIN_TILT_SERVO, SERVO_MIN_US, SERVO_MAX_US);
    servosAttached = true;
  }
}

static void writeServoAngles(float yawDeg, float pitchDeg) {
  attachServosIfNeeded();
  float panPos  = clampf(CENTER_ANGLE_DEG + yawDeg, 15.0f, 165.0f);
  float tiltPos = clampf(CENTER_ANGLE_DEG + pitchDeg, 55.0f, 125.0f);
  panServo.writeMicroseconds((int)(SERVO_MIN_US + (panPos / 180.0f) * (SERVO_MAX_US - SERVO_MIN_US)));
  tiltServo.writeMicroseconds((int)(SERVO_MIN_US + (tiltPos / 180.0f) * (SERVO_MAX_US - SERVO_MIN_US)));
}

static void sendAck(float yawDeg, float pitchDeg) {
  if (!deviceConnected || rxCharacteristic == nullptr) return;
  char out[64];
  snprintf(out, sizeof(out), "OK Y:%+05.1f P:%+05.1f\n", yawDeg, pitchDeg);
  rxCharacteristic->setValue(reinterpret_cast<uint8_t*>(out), strlen(out));
  rxCharacteristic->notify();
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
    Serial.println("[BLE] Client disconnected — returning gently to center");
    targetYawDeg = 0.0f;
    targetPitchDeg = 0.0f;
    moveSpeedDps = 45.0f;
    lastMoveTimeMs = millis();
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
  Serial.println("Mini Tess v2.8.0 ESP32 MG90S Head starting...");

  ESP32PWM::allocateTimer(0);
  ESP32PWM::allocateTimer(1);
  writeServoAngles(0.0f, 0.0f);
  lastMoveTimeMs = millis();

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
  Serial.println("[BLE] Advertising as MiniTess-Head");
}

void loop() {
  // Drain complete ASCII command lines queued by BLE writes.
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
      // Relax MG90S coils when idle to prevent buzz, gear wear, and heat.
      panServo.detach();
      tiltServo.detach();
      servosAttached = false;
    }
  }
}
