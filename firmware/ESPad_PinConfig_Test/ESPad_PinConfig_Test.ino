/*
  ESPad_PinConfig_Test.ino

  v15 — adds a first real test of a "driver beyond simple GPIO" role
  type: AUDIO_SIGNAL, playing one embedded PCM clip over I2S to a
  MAX98357A (see audio_signal.h). Deliberately scoped down from a
  general audio system — one fixed clip baked into flash, not
  dynamically loadable sounds (that needs SD card support first, a
  separate larger piece of work — see PIN_MAPPER_ROADMAP.md).

  Everything from earlier versions still applies: JSON config, SET
  digital, SETV PWM, SETA servo angle, GET analog input, GET_CONFIG#,
  OTA (both the app-facing chunked server on 8080 and the browser-
  facing plain-Content-Length upload on the web UI's 8081), CMD_VERSION,
  stale-client reclaim, CMD_WIFI_*, UDP discovery, the device-hosted
  web UI (board-aware pin suggestions, file-based export/import).

  IMPORTANT: everything still saves under one hardcoded "train" NVS
  namespace, same as it always has — this device has no real per-
  phone-profile awareness. Fine for a single test rig; flagged clearly
  in webui.h too.

  Target: WeMos D1 Mini32 (ESP32) for driving; MAX98357A wiring below
  is a real, tested example for the Train's audio, not this exact
  board's confirmed pinout — verify before relying on it.

  Libraries required:
    - ArduinoJson (Benoit Blanchon), version 6.x — NOT 7.x, a breaking
      API change
    - WiFi (built into the ESP32 core)
    - ESP32Servo (John K. Bennett / Kevin Harrington)
    - No new library needed for audio — driver/i2s_std.h is built into
      the ESP32 Arduino core itself (core 3.x / ESP-IDF 5.1+)

  HOW TO TEST AUDIO (v15, new):
    1. Wire a MAX98357A: BCLK->GPIO26, LRCLK/WS->GPIO25, DIN->GPIO22
       (see audio_signal.h for the full caveat on these being a real
       working example, not confirmed against this specific build).
    2. Assign an AUDIO_SIGNAL role via Pin Mapper or the web UI (the
       "pin" value doesn't matter for this role type — it's really a
       clip index, and there's only one clip, so anything works; the
       app side auto-fills 0).
    3. SET <role> 1 — should play a ~0.6s synthesized descending tone
       (a placeholder test tone, not a real train whistle recording).

  HOW TO TEST THE WEB UI:
    1. Connect your PC/phone browser to the ESP32's AP (ESPad_Test) or
       make sure it's on the same network if using STA mode.
    2. Visit http://192.168.4.1:8081 (or whatever IP CMD_WIFI_STATUS
       reports if using STA).
    3. Add a function, confirm it appears in the list.
    4. Back on the phone app, use Pin Mapper's new "Sync from Device"
       to confirm it shows up there too.
*/

#include <ArduinoJson.h>
#include <WiFi.h>
#include "pin_validation.h"
#include "board_defs.h"
#include "device_identity.h"
#include "pin_store.h"
#include "wifi_sta.h"
#include "discovery.h"
#include "ota.h"
#include "servo_ctrl.h"
#include "audio_signal.h"
#include "i2c_motor_shield.h"
#include "webui.h"

#define MAX_ROLES 16
#define FW_VERSION "24"

const char* AP_SSID = "ESPad_Test";
const char* AP_PASS = "espad1234";
const uint16_t TCP_PORT = 4000;

const unsigned long STALE_TIMEOUT_MS = 10000;

WiFiServer server(TCP_PORT);
WiFiClient tcpClient;
unsigned long lastActivityMillis = 0;

bool ledcAttachedPins[40] = { false };

void setup() {
  Serial.begin(115200);
  delay(500);
  Serial.println();
  Serial.println("=== ESPad Pin Config Test Harness (v11 - device web UI) ===");
  Serial.print("Firmware version: ");
  Serial.println(FW_VERSION);

  WiFi.softAP(AP_SSID, AP_PASS);
  Serial.print("AP started: ");
  Serial.print(AP_SSID);
  Serial.print("  IP: ");
  Serial.println(WiFi.softAPIP());

  wifiSta_setup();
  if (staConnected) {
    Serial.print("STA connected — IP: ");
    Serial.println(wifiSta_getIp());
  } else {
    Serial.println("STA not connected (no saved credentials, or connect failed).");
  }

  Serial.print("TCP port: ");
  Serial.println(TCP_PORT);
  Serial.println("OTA HTTP port: 8080");
  Serial.println("Web UI port: 8081");
  Serial.println();

  server.begin();
  discovery_setup();
  ota_setup();
  webui_setup();
  audio_setup();
  i2cMotor_setup();

  Serial.println("Commands: JSON config | SET | SETV | SETA | GET | GET_CONFIG# | CMD_VERSION# | CMD_WIFI_*");
  Serial.println();

  printSavedConfig(Serial, "train");
}

void loop() {
  discovery_poll();
  ota_poll();
  webui_poll();

  if (Serial.available()) {
    String line = Serial.readStringUntil('\n');
    line.trim();
    if (line.length() > 0) {
      handleLine(Serial, line);
    }
  }

  if (server.hasClient()) {
    bool currentIsLive = tcpClient && tcpClient.connected();
    bool currentIsStale = currentIsLive && (millis() - lastActivityMillis > STALE_TIMEOUT_MS);

    if (!currentIsLive || currentIsStale) {
      if (currentIsStale) {
        Serial.println("[TCP] Current client silent too long — reclaiming slot for new connection.");
        tcpClient.stop();
      }
      WiFiClient newClient = server.available();
      if (newClient) {
        tcpClient = newClient;
        lastActivityMillis = millis();
        Serial.println("[TCP] Client connected.");
        tcpClient.println("Connected to ESPad test harness.");
      }
    } else {
      WiFiClient rejected = server.available();
      if (rejected) {
        rejected.println("ESPad busy — another client is connected.");
        rejected.stop();
      }
    }
  }

  if (tcpClient && tcpClient.connected() && tcpClient.available()) {
    String line = tcpClient.readStringUntil('\n');
    line.trim();
    if (line.length() > 0) {
      lastActivityMillis = millis();
      handleLine(tcpClient, line);
    }
  }
}

void handleLine(Stream& out, const String& line) {
  if (line.startsWith("SETV ")) {
    handleSetValueCommand(out, line);
  } else if (line.startsWith("SETA ")) {
    handleSetAngleCommand(out, line);
  } else if (line.startsWith("SET ")) {
    handleSetCommand(out, line);
  } else if (line.startsWith("GET_CONFIG")) {
    out.println(webui_buildConfigJson());
  } else if (line.startsWith("GET ")) {
    handleGetCommand(out, line);
  } else if (line.startsWith("CMD_VERSION")) {
    out.print("CMD_VERSION#");
    out.println(FW_VERSION);
  } else if (line.startsWith("CMD_WIFI_STA#")) {
    handleWifiSta(out, line);
  } else if (line.startsWith("CMD_WIFI_FORGET")) {
    handleWifiForget(out);
  } else if (line.startsWith("CMD_WIFI_STATUS")) {
    handleWifiStatus(out);
  } else if (line.startsWith("CMD_SET_NAME#")) {
    handleSetName(out, line);
  } else if (line.startsWith("CMD_GET_NAME")) {
    // Raw stored value (possibly blank), NOT device_getDisplayName()'s
    // AP_SSID-fallback version — callers (the app's auto-default-from-
    // profile-name logic) need to distinguish "never actually set" from
    // "user genuinely set it," which the display version can't do
    // once it's already substituted a fallback in.
    out.print("CMD_NAME#");
    out.println(device_getName());
  } else if (line.startsWith("CMD_I2C_SCAN")) {
    out.print("CMD_I2C_SCAN#");
    out.println(i2cMotor_scanBus());
  } else {
    handleIncomingPayload(out, line);
  }
}

void handleSetName(Stream& out, const String& line) {
  int hashIdx = line.indexOf('#');
  if (hashIdx < 0) {
    out.println("NACK: expected CMD_SET_NAME#<name>");
    return;
  }
  String name = line.substring(hashIdx + 1);
  name.trim();
  device_setName(name);
  out.print("CMD_NAME#");
  out.println(device_getDisplayName(AP_SSID));
}

// ── WiFi STA commands ──────────────────────────────────────────────

void handleWifiSta(Stream& out, const String& line) {
  int firstHash = line.indexOf('#');
  int secondHash = line.indexOf('#', firstHash + 1);
  if (firstHash < 0 || secondHash < 0) {
    out.println("NACK: expected CMD_WIFI_STA#<ssid>#<pass>");
    return;
  }

  String ssid = line.substring(firstHash + 1, secondHash);
  String pass = line.substring(secondHash + 1);
  pass.trim();

  wifiSta_saveCredentials(ssid.c_str(), pass.c_str());
  out.println("CMD_WIFI_TRYING#");

  WiFi.disconnect(true);
  delay(200);
  bool ok = wifiSta_connect();

  if (ok) {
    out.print("CMD_WIFI_OK#");
    out.println(wifiSta_getIp());
  } else {
    out.println("CMD_WIFI_FAIL#");
  }
}

void handleWifiForget(Stream& out) {
  wifiSta_saveCredentials("", "");
  WiFi.disconnect(false);
  out.println("CMD_WIFI_FORGOTTEN#");
}

void handleWifiStatus(Stream& out) {
  String staIp = wifiSta_getIp();
  String storedSsid = wifiSta_getStoredSsid();
  out.print("CMD_WIFI_STATUS#");
  out.print(staConnected ? "1" : "0");
  out.print("#");
  out.print(staIp);
  out.print("#");
  out.println(storedSsid);
}

// ── SET <role> <0|1> — digital output ──────────────────────────────

void handleSetCommand(Stream& out, const String& line) {
  int firstSpace = line.indexOf(' ');
  int secondSpace = line.indexOf(' ', firstSpace + 1);

  if (firstSpace < 0 || secondSpace < 0) {
    out.println("NACK: expected 'SET <role> <0|1>'");
    return;
  }

  String role = line.substring(firstSpace + 1, secondSpace);
  String valueStr = line.substring(secondSpace + 1);
  valueStr.trim();

  if (valueStr != "0" && valueStr != "1") {
    out.println("NACK: value must be 0 or 1");
    return;
  }

  uint8_t gpio = getPin("train", role.c_str(), 255);
  if (gpio == 255) {
    out.print("NACK: role '");
    out.print(role);
    out.println("' has no saved pin — assign it first via a JSON payload");
    return;
  }

  // AUDIO_SIGNAL roles reinterpret the stored "gpio" value as a clip
  // index instead of a real pin — see audio_signal.h. Checked here,
  // before treating it as a real digital pin write.
  String roleType = getRoleType("train", role.c_str());
  if (roleType == "AUDIO_SIGNAL") {
    if (valueStr != "1") {
      out.print("OK: role '");
      out.print(role);
      out.println("' -> ignored (audio signal only triggers on value 1)");
      return;
    }
    bool played = audio_playClip(gpio); // gpio field reinterpreted as clip index
    if (played) {
      out.print("OK: role '");
      out.print(role);
      out.println("' -> played clip");
    } else {
      out.print("NACK: role '");
      out.print(role);
      out.println("' -> audio playback failed (I2S not ready, or invalid clip index)");
    }
    return;
  }

  // I2C_MOTOR_DIR roles ALSO reinterpret "gpio" — no real pin here
  // either, it's (channel << 4) | directionSlot, see
  // i2c_motor_shield.h. Unlike a normal digital pin, this doesn't just
  // toggle something directly — it updates this channel's tracked
  // state and sends the shield a full combined direction+speed I2C
  // command, since the shield's protocol needs both together.
  if (roleType == "I2C_MOTOR_DIR") {
    bool motorOn = (valueStr == "1");
    bool i2cOk = i2cMotor_handleDirSet(gpio, motorOn);
    if (i2cOk) {
      out.print("OK: role '");
      out.print(role);
      out.println("' -> I2C motor direction updated");
    } else {
      out.print("NACK: role '");
      out.print(role);
      out.println("' -> I2C write failed (shield not responding — check VM power, STBY jumper mode, I2C wiring/address)");
    }
    return;
  }

  // Defense in depth: I2C_MOTOR_SPEED wants SETV, not SET — this
  // shouldn't happen from the web UI anymore (fixed there directly),
  // but reject it explicitly here too rather than let it silently fall
  // through to the plain digitalWrite below, which would misinterpret
  // the reinterpreted channel number (0 or 1) as a real GPIO to write —
  // GPIO 0 is a genuine strapping pin, not a harmless no-op target.
  if (roleType == "I2C_MOTOR_SPEED") {
    out.print("NACK: role '");
    out.print(role);
    out.println("' is an I2C motor speed — use SETV, not SET");
    return;
  }

  bool on = (valueStr == "1");
  pinMode(gpio, OUTPUT);
  digitalWrite(gpio, on ? HIGH : LOW);

  out.print("OK: role '");
  out.print(role);
  out.print("' (GPIO ");
  out.print(gpio);
  out.print(") -> ");
  out.println(on ? "HIGH" : "LOW");
}

// ── SETV <role> <0-255> — PWM duty via LEDC ────────────────────────

void handleSetValueCommand(Stream& out, const String& line) {
  int firstSpace = line.indexOf(' ');
  int secondSpace = line.indexOf(' ', firstSpace + 1);

  if (firstSpace < 0 || secondSpace < 0) {
    out.println("NACK: expected 'SETV <role> <0-255>'");
    return;
  }

  String role = line.substring(firstSpace + 1, secondSpace);
  String valueStr = line.substring(secondSpace + 1);
  valueStr.trim();

  bool looksNumeric = valueStr.length() > 0;
  for (unsigned int i = 0; i < valueStr.length(); i++) {
    if (!isDigit(valueStr[i])) { looksNumeric = false; break; }
  }
  int value = valueStr.toInt();
  if (!looksNumeric || value < 0 || value > 255) {
    out.println("NACK: value must be a number 0-255");
    return;
  }

  uint8_t gpio = getPin("train", role.c_str(), 255);
  if (gpio == 255) {
    out.print("NACK: role '");
    out.print(role);
    out.println("' has no saved pin — assign it first via a JSON payload");
    return;
  }

  // I2C_MOTOR_SPEED roles reinterpret "gpio" as just the channel (0 or
  // 1) — checked here, before the ledcAttach/ledcWrite fallthrough
  // below, since otherwise a channel number of 0 or 1 would be
  // misinterpreted as a real GPIO to PWM-attach (GPIO 0 and 1 are
  // strapping/serial-TX pins — a real risk, not just a logic error).
  String roleType = getRoleType("train", role.c_str());
  if (roleType == "I2C_MOTOR_SPEED") {
    bool i2cOk = i2cMotor_handleSpeedSet(gpio, value);
    if (i2cOk) {
      out.print("OK: role '");
      out.print(role);
      out.println("' -> I2C motor speed updated");
    } else {
      out.print("NACK: role '");
      out.print(role);
      out.println("' -> I2C write failed (shield not responding — check VM power, STBY jumper mode, I2C wiring/address)");
    }
    return;
  }

  if (!ledcAttachedPins[gpio]) {
    ledcAttach(gpio, 5000, 8);
    ledcAttachedPins[gpio] = true;
  }
  ledcWrite(gpio, value);

  out.print("OK: role '");
  out.print(role);
  out.print("' (GPIO ");
  out.print(gpio);
  out.print(") -> PWM ");
  out.println(value);
}

// ── GET <role> — analog input ──────────────────────────────────────

void handleGetCommand(Stream& out, const String& line) {
  int firstSpace = line.indexOf(' ');
  if (firstSpace < 0) {
    out.println("NACK: expected 'GET <role>'");
    return;
  }
  String role = line.substring(firstSpace + 1);
  role.trim();

  uint8_t gpio = getPin("train", role.c_str(), 255);
  if (gpio == 255) {
    out.print("NACK: role '");
    out.print(role);
    out.println("' has no saved pin — assign it first via a JSON payload");
    return;
  }

  // None of the reinterpreted-value types (AUDIO_SIGNAL/I2C_MOTOR_DIR/
  // I2C_MOTOR_SPEED) have anything meaningful to report via GET — their
  // "gpio" isn't a real pin at all, so an analogReadMilliVolts() on it
  // would report a meaningless number for whatever the reinterpreted
  // value happens to be, not a genuine voltage reading. Lower risk than
  // the SET/SETV cases (read-only, no hardware-damage concern), but
  // still worth closing this the same way rather than leaving one path
  // in this class of bug unguarded.
  String roleType = getRoleType("train", role.c_str());
  if (roleType == "AUDIO_SIGNAL" || roleType == "I2C_MOTOR_DIR" || roleType == "I2C_MOTOR_SPEED") {
    out.print("NACK: role '");
    out.print(role);
    out.println("' doesn't support GET — its stored value isn't a real analog pin");
    return;
  }

  uint32_t millivolts = analogReadMilliVolts(gpio);

  out.print("OK: role '");
  out.print(role);
  out.print("' (GPIO ");
  out.print(gpio);
  out.print(") -> ");
  out.print(millivolts);
  out.println("mV");
}

// ── JSON pin config payload ───────────────────────────────────────
// Now also reads "type" and "label" per entry (v11) — defaults applied
// if a payload doesn't include them, so older app builds/manual test
// payloads keep working unchanged.

void handleIncomingPayload(Stream& out, const String& payload) {
  StaticJsonDocument<1536> doc;
  DeserializationError err = deserializeJson(doc, payload);

  if (err) {
    out.print("NACK: JSON parse error - ");
    out.println(err.c_str());
    return;
  }

  const char* profile = doc["profile"] | "";
  if (strlen(profile) == 0) {
    out.println("NACK: missing 'profile' field");
    return;
  }

  JsonObject pins = doc["pins"];
  if (pins.isNull()) {
    out.println("NACK: missing 'pins' object");
    return;
  }

  PinRole roles[MAX_ROLES];
  size_t count = 0;

  for (JsonPair kv : pins) {
    if (count >= MAX_ROLES) {
      out.println("NACK: too many pin roles (max 16)");
      return;
    }

    const char* key = kv.key().c_str();
    JsonObject entry = kv.value().as<JsonObject>();
    int gpio = entry["gpio"] | -1;
    const char* role = entry["role"] | "";
    const char* label = entry["label"] | role;   // default: same as role key
    const char* type = entry["type"] | "DIGITAL_OUTPUT"; // default: plain digital

    if (gpio < 0 || strlen(role) == 0) {
      out.print("NACK: malformed entry for key '");
      out.print(key);
      out.println("'");
      return;
    }

    ValidationResult vr = validateGpio(gpio, role, type);
    if (!vr.ok) {
      out.print("NACK: gpio ");
      out.print(gpio);
      out.print(" (role '");
      out.print(role);
      out.print("') rejected - ");
      out.println(vr.reason);
      return;
    }

    roles[count].role = strdup(role);
    roles[count].label = strdup(label);
    roles[count].type = strdup(type);
    roles[count].gpio = (uint8_t)gpio;
    count++;
  }

  // Type-aware collision check, same reasoning and same real bug as
  // the matching fixes in webui.h — a raw gpio-number match alone
  // isn't a real conflict for reinterpreted types (AUDIO_SIGNAL/
  // I2C_MOTOR_DIR/I2C_MOTOR_SPEED each have their own separate value
  // space). roles[i].type is a const char*, not a String — passed
  // directly here relying on String's own const char* constructor for
  // the implicit conversion, not a special case needed for that.
  for (size_t i = 0; i < count; i++) {
    for (size_t j = i + 1; j < count; j++) {
      if (gpioValuesCollide(roles[i].gpio, roles[i].type, roles[j].gpio, roles[j].type)) {
        out.print("NACK: gpio ");
        out.print(roles[i].gpio);
        out.println(" assigned to more than one role");
        return;
      }
    }
  }

  out.println("VALIDATION OK");

  savePinConfig(profile, roles, count);

  out.println("SAVED to NVS");
  out.println("ACK");
  out.println();

  printSavedConfig(out, profile);
}

void printSavedConfig(Stream& out, const char* profile) {
  out.print("--- Saved config for profile '");
  out.print(profile);
  out.println("' ---");

  PinRole roles[MAX_ROLES];
  size_t count = loadPinConfig(profile, roles, MAX_ROLES);

  if (count == 0) {
    out.println("(none saved yet)");
  } else {
    for (size_t i = 0; i < count; i++) {
      out.print("  ");
      out.print(roles[i].role);
      out.print(" (");
      out.print(roles[i].label);
      out.print(", ");
      out.print(roles[i].type);
      out.print(") -> GPIO ");
      out.println(roles[i].gpio);
    }
  }
  out.println("-------------------------------------");
  out.println();
}
