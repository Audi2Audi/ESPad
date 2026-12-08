#ifndef WEBUI_H
#define WEBUI_H

/*
  webui.h

  The actual "device-hosted web profile creator" (Option A from the
  roadmap discussion) — visit the ESP32's own IP in a browser to
  view/add/edit/delete functions directly on the device, no phone
  needed. Runs on port 8081 (separate from OTA's 8080, to keep chunked-
  binary-upload handling and small-JSON-API handling as two simple
  things instead of one complicated one).

    GET  /              -> the actual page (embedded HTML/CSS/vanilla
                            JS, no external dependencies — the AP has
                            no internet access, so a CDN script would
                            just fail)
    GET  /api/config     -> JSON array of current roles (reuses
                             loadPinConfig — same data GET_CONFIG#
                             reports over the TCP channel)
    POST /api/config     -> add or update a role: JSON body
                             {"role","label","type","gpio"}. Validated
                             through the same validateGpio() the JSON-
                             payload path already uses — a bad pin gets
                             rejected here exactly like it would from
                             the app.
    POST /api/delete     -> remove a role: JSON body {"role"}
    GET  /api/wifi/status  -> JSON {connected, ip, ssid, apIp} — same
                              underlying state CMD_WIFI_STATUS# reports
                              over the TCP channel, exposed here too so
                              the WiFi setup step can be done from
                              either the app OR the browser.
    POST /api/wifi/connect -> JSON body {"ssid","password"}. Reuses the
                              exact same wifiSta_saveCredentials() +
                              wifiSta_connect() the app's CMD_WIFI_STA#
                              path already calls — same ~10s blocking
                              connect attempt, same behavior either way.
    POST /api/wifi/forget  -> clears saved STA credentials, same as
                              CMD_WIFI_FORGET# over TCP.
    GET  /api/export       -> full config as JSON, same schema the
                              phone app's own export already uses
                              (espadProfileExport/profile/roles/
                              pinAssignments) — paste this into the
                              app's "+ New Device" import field, or
                              vice versa.
    POST /api/import       -> replaces the device's current config
                              with an imported one — accepts either
                              the full phone-export shape or a bare
                              roles array. All-or-nothing: any invalid
                              entry aborts the whole import untouched.
    GET  /api/boards        -> JSON list of known boards (key +
                              displayName) for the board picker.
    GET  /api/board         -> which board is currently set for THIS
                              device (defaults to "generic" — chip-
                              level rules only, no board-specific
                              narrowing — until the user picks one).
    POST /api/board         -> sets it: JSON body {"board":"key"}.
    GET  /api/board/pins?type=X -> valid GPIO list for the CURRENT
                              board + the given role type — used to
                              populate the Add Function form's pin
                              dropdown, same idea as the app's own Pin
                              Mapper dropdown filtering.

  BOARD-AWARENESS, added alongside the above: previously pin
  validation here only knew chip-level rules (reserved flash,
  strapping, ADC1) — the same rules for every ESP32-family board, with
  no idea which pins are actually broken out on the SPECIFIC board
  this firmware happens to be running on, or reserved for something
  fixed on it (camera pins on an ESP32-CAM, for instance). See
  board_defs.h — this device has no way to auto-detect its own board,
  so the user sets it once, same as the app's own board picker.

  IMPORTANT LIMITATION, inherited from the existing architecture, not
  introduced here: everything still saves under the hardcoded "train"
  NVS namespace, same as SET/SETV/SETA/GET always have. This device has
  no real concept of "which phone-side profile" it belongs to — it's
  one flat config, always. Fine for a single-device test rig; would
  need real multi-profile awareness on the firmware side to mean
  anything more than that.
*/

#include <WiFi.h>
#include <ArduinoJson.h>
#include <Update.h>

// Forward declarations — these are DEFINED later in the main .ino
// (after webui.h gets #included), but webui_handleTrigger() below
// needs to call them directly rather than duplicate their logic. C++
// needs them declared before use in the same translation unit (Arduino
// concatenates every .ino/.h into one), hence declaring here instead
// of just in the .ino.
void handleSetCommand(Stream& out, const String& line);
void handleSetValueCommand(Stream& out, const String& line);
void handleGetCommand(Stream& out, const String& line);
// handleSetAngleCommand comes from servo_ctrl.h, already included
// before this file, so no forward declaration needed for that one.

// Captures Stream output into a String instead of sending it over
// Serial or a real connection — lets webui_handleTrigger() call the
// exact same handleSetCommand()/handleSetValueCommand()/etc. the TCP
// command channel uses, rather than duplicating their parsing and
// validation logic a second time for the web UI. Reuses the real
// thing; doesn't reimplement it. Stream (not just Print) is required
// since that's what those handlers' signatures expect — the
// available()/read()/peek() overrides are harmless stubs, since this
// is write-only in actual use (we only ever capture what a handler
// prints, never read "input" from it).
class StringPrint : public Stream {
public:
  String buffer;
  size_t write(uint8_t c) override {
    buffer += (char)c;
    return 1;
  }
  size_t write(const uint8_t* data, size_t len) override {
    for (size_t i = 0; i < len; i++) buffer += (char)data[i];
    return len;
  }
  int available() override { return 0; }
  int read() override { return -1; }
  int peek() override { return -1; }
};

WiFiServer webuiServer(8081);

inline String webui_readLine(WiFiClient& client) {
  String line = client.readStringUntil('\n');
  line.trim();
  return line;
}

inline String webui_buildConfigJson() {
  PinRole roles[16];
  size_t count = loadPinConfig("train", roles, 16);

  StaticJsonDocument<2048> doc;
  JsonArray arr = doc.to<JsonArray>();
  for (size_t i = 0; i < count; i++) {
    JsonObject o = arr.createNestedObject();
    o["role"] = roles[i].role;
    o["label"] = roles[i].label;
    o["type"] = roles[i].type;
    o["gpio"] = roles[i].gpio;
  }
  String out;
  serializeJson(doc, out);
  return out;
}

inline void webui_sendJson(WiFiClient& client, const String& body, int status = 200) {
  client.print("HTTP/1.1 "); client.print(status); client.print(status == 200 ? " OK\r\n" : " Error\r\n");
  client.print("Content-Type: application/json\r\n");
  client.print("Access-Control-Allow-Origin: *\r\n");
  client.print("Content-Length: " + String(body.length()) + "\r\n");
  client.print("Connection: close\r\n\r\n");
  client.print(body);
}

inline void webui_handleGetConfig(WiFiClient& client) {
  webui_sendJson(client, webui_buildConfigJson());
}

inline void webui_handlePostConfig(WiFiClient& client, const String& body) {
  StaticJsonDocument<512> doc;
  DeserializationError err = deserializeJson(doc, body);
  if (err) {
    webui_sendJson(client, "{\"error\":\"invalid JSON\"}", 400);
    return;
  }

  const char* role = doc["role"] | "";
  const char* label = doc["label"] | role;
  const char* type = doc["type"] | "DIGITAL_OUTPUT";
  int gpio = doc["gpio"] | -1;

  if (strlen(role) == 0 || gpio < 0) {
    webui_sendJson(client, "{\"error\":\"missing role or gpio\"}", 400);
    return;
  }

  ValidationResult vr = validateGpio(gpio, role, type);
  if (!vr.ok) {
    String err = "{\"error\":\"" + String(vr.reason) + "\"}";
    webui_sendJson(client, err, 400);
    return;
  }
  const BoardDef* currentBoard = board_findByKey(board_getSelectedKey().c_str());
  if (strcmp(type, "AUDIO_SIGNAL") != 0 && strcmp(type, "I2C_MOTOR_DIR") != 0 && strcmp(type, "I2C_MOTOR_SPEED") != 0 && !board_allowsGpio(currentBoard, gpio)) {
    String err = "{\"error\":\"GPIO " + String(gpio) + " isn't available on the selected board (" + String(currentBoard->displayName) + ")\"}";
    webui_sendJson(client, err, 400);
    return;
  }

  // Load existing roles, add-or-replace the one being submitted, resave.
  PinRole existing[16];
  size_t count = loadPinConfig("train", existing, 16);

  // Copy into mutable buffers we can safely mutate/extend — the ones
  // loadPinConfig returns point into its own static pool, which the
  // save call below would otherwise stomp on mid-read.
  String roleStrs[17], labelStrs[17], typeStrs[17];
  uint8_t gpios[17];
  size_t outCount = 0;
  bool replaced = false;

  for (size_t i = 0; i < count; i++) {
    if (strcmp(existing[i].role, role) == 0) {
      roleStrs[outCount] = role;
      labelStrs[outCount] = label;
      typeStrs[outCount] = type;
      gpios[outCount] = (uint8_t)gpio;
      replaced = true;
    } else {
      roleStrs[outCount] = existing[i].role;
      labelStrs[outCount] = existing[i].label;
      typeStrs[outCount] = existing[i].type;
      gpios[outCount] = existing[i].gpio;
    }
    outCount++;
  }
  if (!replaced) {
    if (outCount >= 16) {
      webui_sendJson(client, "{\"error\":\"too many roles (max 16)\"}", 400);
      return;
    }
    roleStrs[outCount] = role;
    labelStrs[outCount] = label;
    typeStrs[outCount] = type;
    gpios[outCount] = (uint8_t)gpio;
    outCount++;
  }

  // Check for GPIO collisions across roles (same rule the JSON-payload
  // path already enforces) — type-aware, since a raw number match
  // alone isn't a real conflict for reinterpreted types (AUDIO_SIGNAL/
  // I2C_MOTOR_DIR/I2C_MOTOR_SPEED each have their own separate value
  // space — found as a real bug on real hardware, where "Motor A CCW"
  // and "Motor A Speed" both happened to encode to 0 for unrelated
  // reasons and got incorrectly rejected as if they shared one pin).
  for (size_t i = 0; i < outCount; i++) {
    for (size_t j = i + 1; j < outCount; j++) {
      if (gpioValuesCollide(gpios[i], typeStrs[i], gpios[j], typeStrs[j])) {
        webui_sendJson(client, "{\"error\":\"that GPIO is already used by another function\"}", 400);
        return;
      }
    }
  }

  PinRole toSave[16];
  for (size_t i = 0; i < outCount; i++) {
    toSave[i].role = roleStrs[i].c_str();
    toSave[i].label = labelStrs[i].c_str();
    toSave[i].type = typeStrs[i].c_str();
    toSave[i].gpio = gpios[i];
  }
  savePinConfig("train", toSave, outCount);

  webui_sendJson(client, webui_buildConfigJson());
}

inline void webui_handlePostDelete(WiFiClient& client, const String& body) {
  StaticJsonDocument<256> doc;
  DeserializationError err = deserializeJson(doc, body);
  if (err) {
    webui_sendJson(client, "{\"error\":\"invalid JSON\"}", 400);
    return;
  }
  const char* role = doc["role"] | "";

  PinRole existing[16];
  size_t count = loadPinConfig("train", existing, 16);

  String roleStrs[16], labelStrs[16], typeStrs[16];
  uint8_t gpios[16];
  size_t outCount = 0;
  for (size_t i = 0; i < count; i++) {
    if (strcmp(existing[i].role, role) == 0) continue; // drop this one
    roleStrs[outCount] = existing[i].role;
    labelStrs[outCount] = existing[i].label;
    typeStrs[outCount] = existing[i].type;
    gpios[outCount] = existing[i].gpio;
    outCount++;
  }

  PinRole toSave[16];
  for (size_t i = 0; i < outCount; i++) {
    toSave[i].role = roleStrs[i].c_str();
    toSave[i].label = labelStrs[i].c_str();
    toSave[i].type = typeStrs[i].c_str();
    toSave[i].gpio = gpios[i];
  }
  savePinConfig("train", toSave, outCount);

  webui_sendJson(client, webui_buildConfigJson());
}

// ── WiFi setup — same underlying state/actions as the app's WiFi tab,
// exposed here too so setup can be done from either side. Nothing new
// implemented here beyond routing to wifi_sta.h's existing functions —
// this is deliberately NOT a second WiFi implementation.

inline String webui_buildWifiStatusJson() {
  StaticJsonDocument<256> doc;
  doc["connected"] = staConnected;
  doc["ip"] = wifiSta_getIp();
  doc["ssid"] = wifiSta_getStoredSsid();
  doc["apIp"] = WiFi.softAPIP().toString();
  String out;
  serializeJson(doc, out);
  return out;
}

inline void webui_handleWifiStatus(WiFiClient& client) {
  webui_sendJson(client, webui_buildWifiStatusJson());
}

inline void webui_handleWifiConnect(WiFiClient& client, const String& body) {
  StaticJsonDocument<256> doc;
  DeserializationError err = deserializeJson(doc, body);
  if (err) {
    webui_sendJson(client, "{\"error\":\"invalid JSON\"}", 400);
    return;
  }
  const char* ssid = doc["ssid"] | "";
  const char* pass = doc["password"] | "";
  if (strlen(ssid) == 0) {
    webui_sendJson(client, "{\"error\":\"missing ssid\"}", 400);
    return;
  }

  wifiSta_saveCredentials(ssid, pass);
  // Same blocking ~10s connect attempt the app's CMD_WIFI_STA# path
  // already does — the browser request will just sit waiting for that
  // long, same UX tradeoff as the app already has, not a new one.
  WiFi.disconnect(true);
  delay(200);
  wifiSta_connect();

  webui_sendJson(client, webui_buildWifiStatusJson());
}

inline void webui_handleWifiForget(WiFiClient& client) {
  wifiSta_saveCredentials("", "");
  WiFi.disconnect(false);
  webui_sendJson(client, webui_buildWifiStatusJson());
}

// ── Export / Import — same JSON schema the phone app's own
// ProfileExportImport.kt already uses (espadProfileExport/profile/
// roles/pinAssignments), so a profile can move between the phone and
// the web UI in either direction: export here, paste into the app's
// "+ New Device" import field, or the reverse. Omits "buttons" —
// Controls buttons are a phone-app-only concept (which on-screen
// widget represents a role); this device has no notion of that at
// all, only role/label/type/gpio. The phone's importer already treats
// a missing "buttons" array as "none," so leaving it out entirely is
// expected, not a partial/broken export.

inline String webui_buildExportJson() {
  PinRole roles[16];
  size_t count = loadPinConfig("train", roles, 16);

  StaticJsonDocument<3072> doc;
  doc["espadProfileExport"] = 1;

  JsonObject profileObj = doc.createNestedObject("profile");
  profileObj["displayName"] = "ESePAD Device";
  profileObj["boardKey"] = ""; // unknown here — device has no board concept; the phone's importer falls back sensibly on an empty/missing key

  JsonArray rolesArr = doc.createNestedArray("roles");
  JsonObject pinsObj = doc.createNestedObject("pinAssignments");
  for (size_t i = 0; i < count; i++) {
    JsonObject r = rolesArr.createNestedObject();
    r["key"] = roles[i].role;
    r["label"] = roles[i].label;
    r["group"] = "Custom";
    r["type"] = roles[i].type;
    pinsObj[roles[i].role] = roles[i].gpio;
  }

  String out;
  serializeJson(doc, out);
  return out;
}

inline void webui_handleGetExport(WiFiClient& client) {
  webui_sendJson(client, webui_buildExportJson());
}

// Accepts EITHER the full phone-export wrapper (an object with a
// "roles" array inside it, "profile"/"pinAssignments" ignored/read as
// needed) OR a bare roles array pasted directly — same forgiving
// two-shapes handling in spirit, though simpler than the app's own
// importer since this device only ever has one flat "train" config to
// replace, not multiple named profiles to create.
//
// All-or-nothing: if ANY entry fails validation, the whole import is
// aborted with an error and nothing already-saved is touched — matches
// the same atomic behavior the JSON-payload and POST /api/config paths
// already use, rather than partially applying a broken import.
inline void webui_handlePostImport(WiFiClient& client, const String& body) {
  StaticJsonDocument<3072> doc;
  DeserializationError err = deserializeJson(doc, body);
  if (err) {
    webui_sendJson(client, "{\"error\":\"invalid JSON\"}", 400);
    return;
  }

  JsonArray rolesArr;
  JsonObject pinsObj;
  if (doc.is<JsonArray>()) {
    rolesArr = doc.as<JsonArray>();
  } else {
    rolesArr = doc["roles"];
    pinsObj = doc["pinAssignments"];
  }

  if (rolesArr.isNull() || rolesArr.size() == 0) {
    webui_sendJson(client, "{\"error\":\"no roles found in that import\"}", 400);
    return;
  }

  String roleStrs[16], labelStrs[16], typeStrs[16];
  uint8_t gpios[16];
  size_t outCount = 0;

  for (JsonObject r : rolesArr) {
    if (outCount >= 16) {
      webui_sendJson(client, "{\"error\":\"too many roles (max 16)\"}", 400);
      return;
    }
    const char* key = r["key"] | "";
    const char* label = r["label"] | key;
    const char* type = r["type"] | "DIGITAL_OUTPUT";
    // gpio can come from the role entry itself (bare-array import,
    // matching this device's own export shape) or from the separate
    // pinAssignments map (the phone app's export shape keeps them apart).
    int gpio = r["gpio"] | -1;
    if (gpio < 0 && !pinsObj.isNull()) {
      gpio = pinsObj[key] | -1;
    }

    if (strlen(key) == 0 || gpio < 0) {
      webui_sendJson(client, "{\"error\":\"malformed entry for role '" + String(key) + "'\"}", 400);
      return;
    }

    ValidationResult vr = validateGpio(gpio, key, type);
    if (!vr.ok) {
      String errMsg = "{\"error\":\"gpio " + String(gpio) + " (role '" + String(key) + "') rejected - " + String(vr.reason) + "\"}";
      webui_sendJson(client, errMsg, 400);
      return;
    }
    const BoardDef* importBoard = board_findByKey(board_getSelectedKey().c_str());
    if (strcmp(type, "AUDIO_SIGNAL") != 0 && strcmp(type, "I2C_MOTOR_DIR") != 0 && strcmp(type, "I2C_MOTOR_SPEED") != 0 && !board_allowsGpio(importBoard, gpio)) {
      String errMsg = "{\"error\":\"gpio " + String(gpio) + " (role '" + String(key) + "') isn't available on the selected board (" + String(importBoard->displayName) + ")\"}";
      webui_sendJson(client, errMsg, 400);
      return;
    }

    roleStrs[outCount] = key;
    labelStrs[outCount] = label;
    typeStrs[outCount] = type;
    gpios[outCount] = (uint8_t)gpio;
    outCount++;
  }

  // Duplicate-GPIO check across the imported set, same rule every
  // other config-writing path already enforces — type-aware, same
  // reasoning and same real bug as the /api/config fix above.
  for (size_t i = 0; i < outCount; i++) {
    for (size_t j = i + 1; j < outCount; j++) {
      if (gpioValuesCollide(gpios[i], typeStrs[i], gpios[j], typeStrs[j])) {
        webui_sendJson(client, "{\"error\":\"gpio " + String(gpios[i]) + " assigned to more than one role in that import\"}", 400);
        return;
      }
    }
  }

  PinRole toSave[16];
  for (size_t i = 0; i < outCount; i++) {
    toSave[i].role = roleStrs[i].c_str();
    toSave[i].label = labelStrs[i].c_str();
    toSave[i].type = typeStrs[i].c_str();
    toSave[i].gpio = gpios[i];
  }
  savePinConfig("train", toSave, outCount); // full replace, not a merge — same one-way model as Sync from Device

  webui_sendJson(client, webui_buildConfigJson());
}

// ── Board awareness — see board_defs.h for the actual pin tables.
// This device can't auto-detect its own board, so it's a one-time
// setting the user picks, same as the app's own board picker.

inline void webui_handleGetBoards(WiFiClient& client) {
  StaticJsonDocument<1024> doc;
  JsonArray arr = doc.to<JsonArray>();
  for (size_t i = 0; i < BOARD_DEFS_COUNT; i++) {
    JsonObject o = arr.createNestedObject();
    o["key"] = BOARD_DEFS[i].key;
    o["displayName"] = BOARD_DEFS[i].displayName;
  }
  String out;
  serializeJson(doc, out);
  webui_sendJson(client, out);
}

inline void webui_handleGetBoard(WiFiClient& client) {
  String key = board_getSelectedKey();
  const BoardDef* board = board_findByKey(key.c_str());
  StaticJsonDocument<256> doc;
  doc["key"] = board->key;
  doc["displayName"] = board->displayName;
  String out;
  serializeJson(doc, out);
  webui_sendJson(client, out);
}

inline void webui_handlePostBoard(WiFiClient& client, const String& body) {
  StaticJsonDocument<256> doc;
  DeserializationError err = deserializeJson(doc, body);
  if (err) {
    webui_sendJson(client, "{\"error\":\"invalid JSON\"}", 400);
    return;
  }
  const char* key = doc["board"] | "";
  if (strlen(key) == 0) {
    webui_sendJson(client, "{\"error\":\"missing board\"}", 400);
    return;
  }
  board_setSelectedKey(key); // board_findByKey already falls back to "generic" for an unrecognized key, so no validation needed here
  webui_handleGetBoard(client);
}

// ── Device name — solves a real gap found while reviewing UDP
// discovery: every device replied with the same hardcoded AP_SSID as
// its "name," so a discovery picker showing 2+ devices had no way to
// tell them apart except by IP. See device_identity.h.
inline void webui_handleGetName(WiFiClient& client) {
  // Raw stored value (possibly blank), same reasoning as CMD_GET_NAME's
  // matching fix — consistent between both front doors rather than one
  // returning "what discovery would show" and the other "what's
  // actually stored."
  StaticJsonDocument<128> doc;
  doc["name"] = device_getName();
  String out;
  serializeJson(doc, out);
  webui_sendJson(client, out);
}

inline void webui_handlePostName(WiFiClient& client, const String& body) {
  StaticJsonDocument<128> doc;
  DeserializationError err = deserializeJson(doc, body);
  if (err) {
    webui_sendJson(client, "{\"error\":\"invalid JSON\"}", 400);
    return;
  }
  const char* name = doc["name"] | "";
  device_setName(String(name));
  webui_handleGetName(client);
}

// I2C bus scanner — the single most definitive diagnostic for "is
// anything responding at all, and at what address," added directly in
// response to a real "shield not responding" report on hardware rather
// than continuing to guess between wiring/power/jumper/address as
// separate individual theories.
inline void webui_handleI2cScan(WiFiClient& client) {
  StaticJsonDocument<256> doc;
  doc["result"] = i2cMotor_scanBus();
  String out;
  serializeJson(doc, out);
  webui_sendJson(client, out);
}

// Valid GPIOs for the CURRENTLY selected board + a given role type —
// both the chip-level rule (pin_validation.h's validateGpio, e.g.
// ADC1-only for analog) AND the board-level rule (board_defs.h's
// board_allowsGpio, e.g. "not broken out on this board" or "reserved
// for the camera") have to pass.
inline void webui_handleGetBoardPins(WiFiClient& client, const String& type) {
  const BoardDef* board = board_findByKey(board_getSelectedKey().c_str());
  StaticJsonDocument<512> doc;
  JsonArray arr = doc.to<JsonArray>();
  for (int gpio = 0; gpio <= 39; gpio++) {
    ValidationResult vr = validateGpio(gpio, "temp", type.c_str());
    if (!vr.ok) continue;
    if (type != "AUDIO_SIGNAL" && type != "I2C_MOTOR_DIR" && type != "I2C_MOTOR_SPEED" && !board_allowsGpio(board, gpio)) continue;
    arr.add(gpio);
  }
  String out;
  serializeJson(doc, out);
  webui_sendJson(client, out);
}

// ── Trigger — fires a real live command (SET/SETV/SETA/GET) from the
// browser. Reuses the EXACT SAME handler functions the TCP command
// channel calls (via the StringPrint capture class above), so behavior
// is identical whether a command comes from the phone app or this web
// page — not a second, parallel implementation of SET/SETV/SETA/GET.
inline void webui_handleTrigger(WiFiClient& client, const String& body) {
  StaticJsonDocument<256> doc;
  DeserializationError err = deserializeJson(doc, body);
  if (err) {
    webui_sendJson(client, "{\"error\":\"invalid JSON\"}", 400);
    return;
  }

  const char* role = doc["role"] | "";
  const char* action = doc["action"] | "set"; // "set" | "setv" | "seta" | "get"
  int value = doc["value"] | 0;

  if (strlen(role) == 0) {
    webui_sendJson(client, "{\"error\":\"missing role\"}", 400);
    return;
  }

  String line;
  if (strcmp(action, "setv") == 0) {
    line = "SETV " + String(role) + " " + String(value);
  } else if (strcmp(action, "seta") == 0) {
    line = "SETA " + String(role) + " " + String(value);
  } else if (strcmp(action, "get") == 0) {
    line = "GET " + String(role);
  } else {
    line = "SET " + String(role) + " " + String(value);
  }

  StringPrint capture;
  if (strcmp(action, "setv") == 0) {
    handleSetValueCommand(capture, line);
  } else if (strcmp(action, "seta") == 0) {
    handleSetAngleCommand(capture, line);
  } else if (strcmp(action, "get") == 0) {
    handleGetCommand(capture, line);
  } else {
    handleSetCommand(capture, line);
  }

  bool ok = !capture.buffer.startsWith("NACK");
  StaticJsonDocument<512> respDoc;
  respDoc["ok"] = ok;
  respDoc["message"] = capture.buffer;
  String out;
  serializeJson(respDoc, out);
  webui_sendJson(client, out, ok ? 200 : 400);
}

inline void webui_handlePage(WiFiClient& client) {
  // Deliberately plain — vanilla JS, no build step, no CDN (the AP has
  // no internet access). Dark theme roughly matching the app.
  const char* html = R"HTMLPAGE(<!DOCTYPE html>
<html><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>ESePAD Device Setup</title>
<style>
body{background:#0A0A0A;color:#E7EBEE;font-family:sans-serif;max-width:640px;margin:0 auto;padding:16px}
h1{color:#00E5FF;font-size:20px}
.row{background:#181D23;padding:12px;border-radius:6px;margin-bottom:8px;display:flex;justify-content:space-between;align-items:center}
.row div.info{flex:1}
.row .label{font-weight:bold}
.row .meta{color:#8A939C;font-size:12px}
button{background:#262D35;color:#E3A458;border:none;padding:8px 12px;border-radius:4px;font-size:13px}
button.danger{color:#E0645C}
input,select{background:#181D23;color:#fff;border:1px solid #333;padding:8px;border-radius:4px;width:100%;box-sizing:border-box;margin-bottom:8px}
.live-btn-wrap{display:flex;flex-direction:column;align-items:center;width:72px}
.live-circle{width:56px;height:56px;border-radius:50%;background:#40121A1F;border:1.5px solid #9000E5FF;color:#E7EBEE;font-size:11px;padding:0;display:flex;align-items:center;justify-content:center;text-align:center;line-height:1.1}
.live-circle.active{background:#8000E5FF;border-color:#00E5FF}
.live-label{font-size:9px;color:#8A939C;margin-top:4px;text-align:center;max-width:72px;overflow:hidden;text-overflow:ellipsis;white-space:nowrap}
.live-slider{width:100%;margin-bottom:0}
#status{color:#8A939C;font-size:12px;min-height:16px;margin-bottom:8px}
form{background:#111;padding:16px;border-radius:6px;margin-top:16px}
</style></head>
<body>
<div style="text-align:center;margin-bottom:8px"><img src="data:image/png;base64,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" style="width:100px;height:100px;border-radius:16px" alt="ESePAD logo"></div>
<h1 style="text-align:center">ESePAD Device Setup</h1>

<div id="boardSection" style="background:#111;padding:16px;border-radius:6px;margin-bottom:16px">
  <h3 style="margin-top:0">Device</h3>
  <div class="meta" style="margin-bottom:8px">A name helps tell this device apart from others when searching for it (e.g. if you have more than one ESePAD device on the network at once) — otherwise they'd all show up looking identical.</div>
  <input id="deviceNameInput" placeholder="Device name (e.g. Train, RC Car)">
  <button id="deviceNameSaveBtn" type="button" style="width:100%;margin-bottom:16px">Save Name</button>
  <div class="meta" style="margin-bottom:8px">This device can't detect its own board — pick it once so pin suggestions only show what's actually usable on it.</div>
  <select id="boardSelect"></select>
  <button id="boardSaveBtn" type="button" style="width:100%">Save Board</button>
</div>

<div id="diagnosticsSection" style="background:#111;padding:16px;border-radius:6px;margin-bottom:16px">
  <h3 style="margin-top:0">Diagnostics</h3>
  <div class="meta" style="margin-bottom:8px">Scans every possible I2C address (1-127) and reports which ones actually respond — the most direct way to tell whether a connected I2C peripheral (like a motor shield) is even reachable at all, separate from whether it's doing what you expect once reached.</div>
  <button id="i2cScanBtn" type="button" style="width:100%">Scan I2C Bus</button>
  <div id="i2cScanResult" class="meta" style="margin-top:8px"></div>
</div>

<div id="wifiSection" style="background:#111;padding:16px;border-radius:6px;margin-bottom:16px">
  <h3 style="margin-top:0">WiFi</h3>
  <div id="wifiStatus" class="meta" style="margin-bottom:8px">Checking...</div>
  <input id="wSsid" placeholder="Router WiFi name (SSID)">
  <input id="wPass" type="password" placeholder="Router WiFi password">
  <div style="display:flex;gap:8px">
    <button id="wConnectBtn" type="button" style="flex:1">Connect</button>
    <button id="wForgetBtn" type="button" class="danger">Forget</button>
  </div>
</div>

<div id="exportImportSection" style="background:#111;padding:16px;border-radius:6px;margin-bottom:16px">
  <h3 style="margin-top:0">Export / Import</h3>
  <button id="exportBtn" type="button" style="width:100%;margin-bottom:12px">Download config file</button>
  <div class="meta" style="margin-bottom:4px">Choose a config file (from this device, or exported from the phone app) to replace what's currently saved:</div>
  <input id="importFile" type="file" accept="application/json,.json" style="margin-bottom:8px">
  <button id="importBtn" type="button" class="danger" style="width:100%">Import (replaces current config)</button>
</div>

<div id="otaSection" style="background:#111;padding:16px;border-radius:6px;margin-bottom:16px">
  <h3 style="margin-top:0">Firmware Update</h3>
  <div class="meta" style="margin-bottom:8px">Flashes a new .bin over WiFi. The device restarts automatically once it finishes. Don't close this page or lose power during the upload.</div>
  <input id="otaFile" type="file" accept=".bin" style="margin-bottom:8px">
  <button id="otaBtn" type="button" class="danger" style="width:100%">Flash Firmware</button>
  <div id="otaStatus" class="meta" style="margin-top:8px"></div>
</div>

<div id="liveControlsSection" style="background:#111;padding:16px;border-radius:6px;margin-bottom:16px">
  <h3 style="margin-top:0">Live Controls</h3>
  <div class="meta" style="margin-bottom:12px">Control this device directly from the browser — one control per function configured below, styled like the app's on-screen gamepad but generated from whatever's actually here, not a fixed set of slots.</div>
  <div id="liveControlsGrid" style="display:flex;flex-wrap:wrap;gap:16px;justify-content:center"></div>
</div>

<div id="status"></div>
<div id="list"></div>
<form id="addForm">
  <h3>Add / Update Function</h3>
  <input id="fLabel" placeholder="Name (e.g. Light)" required>
  <select id="fType">
    <option value="DIGITAL_OUTPUT">On/Off</option>
    <option value="PWM_OUTPUT">PWM (0-255)</option>
    <option value="SERVO">Servo (0-180)</option>
    <option value="ANALOG_INPUT">Analog In</option>
    <option value="AUDIO_SIGNAL">Audio Signal (test tone)</option>
    <option value="I2C_MOTOR_DIR">I2C Motor Direction (encoded, see notes)</option>
    <option value="I2C_MOTOR_SPEED">I2C Motor Speed (encoded, see notes)</option>
  </select>
  <select id="fGpio" required></select>
  <button type="submit">Save</button>
</form>
<script>
function slugify(s){return s.trim().toLowerCase().replace(/[^a-z0-9]+/g,'_').replace(/^_|_$/g,'')||'fn'}
function setStatus(msg,isErr){const el=document.getElementById('status');el.textContent=msg;el.style.color=isErr?'#E0645C':'#8A939C'}
function load(){
  fetch('/api/config').then(r=>r.json()).then(items=>{
    const list=document.getElementById('list');
    list.innerHTML='';
    if(items.length===0){list.innerHTML='<div class="meta">No functions yet — add one below.</div>'}
    items.forEach(it=>{
      const row=document.createElement('div');row.className='row';
      row.innerHTML=`<div class="info"><div class="label">${it.label}</div><div class="meta">${it.type} · GPIO ${it.gpio}</div></div>`;
      const del=document.createElement('button');del.textContent='Delete';del.className='danger';
      del.onclick=()=>{
        fetch('/api/delete',{method:'POST',body:JSON.stringify({role:it.role})})
          .then(r=>r.json()).then(()=>{setStatus('Deleted "'+it.label+'".');load()});
      };
      row.appendChild(del);
      list.appendChild(row);
    });
    renderLiveControls(items);
  }).catch(()=>setStatus('Could not load config.',true));
}

// One control per configured function, styled to match the app's
// on-screen gamepad circles — but NOT a copy of the app's fixed
// A/B/X/Y-mapped-to-a-function abstraction, since that mapping lives
// entirely on the phone (ControllerMapping) and the device has never
// known about it at all. This is the better-fitted equivalent: the
// device already knows its own role list, so one real control per
// configured function needs no new mapping concept at all.
let liveToggleStates = {}; // role -> boolean, DIGITAL_OUTPUT only
function renderLiveControls(items){
  const grid=document.getElementById('liveControlsGrid');
  grid.innerHTML='';
  if(items.length===0){grid.innerHTML='<div class="meta">No functions configured yet — add one below to control it here.</div>';return}
  items.forEach(it=>{
    const wrap=document.createElement('div');
    wrap.className='live-btn-wrap';
    if(it.type==='PWM_OUTPUT' || it.type==='SERVO'){
      wrap.style.width='150px';
      const max=it.type==='SERVO'?180:255;
      const action=it.type==='SERVO'?'seta':'setv';
      const label=document.createElement('div');
      label.className='live-label'; label.textContent=it.label+(it.type==='SERVO'?' (deg)':'');
      const slider=document.createElement('input');
      slider.type='range'; slider.min='0'; slider.max=String(max); slider.value='0';
      slider.className='live-slider';
      slider.addEventListener('change',()=>{
        fetch('/api/trigger',{method:'POST',body:JSON.stringify({role:it.role,action,value:parseInt(slider.value)})})
          .then(r=>r.json()).then(d=>setStatus(d.message||(d.ok?'Sent.':'Failed.'),!d.ok));
      });
      wrap.appendChild(label); wrap.appendChild(slider);
    } else if(it.type==='I2C_MOTOR_SPEED'){
      // Own branch, not folded into PWM_OUTPUT above — same slider
      // shape (0-255) but MUST send action:'setv', same as PWM_OUTPUT.
      // Previously this type fell through to the generic toggle
      // branch below by accident (no explicit check for it existed at
      // all), which would have rendered it as an on/off button sending
      // action:'set' instead — wrong command entirely, and firmware
      // has no guard against a 'set' hitting this role type, so it
      // would have fallen through to a raw digitalWrite on GPIO 0/1
      // (the reinterpreted channel number treated as if it were a real
      // pin) — GPIO 0 is a genuine strapping pin. Caught before this
      // could actually happen on real hardware.
      wrap.style.width='150px';
      const label=document.createElement('div');
      label.className='live-label'; label.textContent=it.label;
      const slider=document.createElement('input');
      slider.type='range'; slider.min='0'; slider.max='255'; slider.value='0';
      slider.className='live-slider';
      slider.addEventListener('change',()=>{
        fetch('/api/trigger',{method:'POST',body:JSON.stringify({role:it.role,action:'setv',value:parseInt(slider.value)})})
          .then(r=>r.json()).then(d=>setStatus(d.message||(d.ok?'Sent.':'Failed.'),!d.ok));
      });
      wrap.appendChild(label); wrap.appendChild(slider);
    } else if(it.type==='ANALOG_INPUT'){
      const btn=document.createElement('button');
      btn.type='button'; btn.className='live-circle'; btn.textContent='↻';
      const label=document.createElement('div');
      label.className='live-label'; label.textContent=it.label+': --';
      btn.addEventListener('click',()=>{
        fetch('/api/trigger',{method:'POST',body:JSON.stringify({role:it.role,action:'get'})})
          .then(r=>r.json()).then(d=>{ label.textContent=it.label+': '+(d.message||'?'); });
      });
      wrap.appendChild(btn); wrap.appendChild(label);
    } else {
      // DIGITAL_OUTPUT, AUDIO_SIGNAL, or I2C_MOTOR_DIR — all three
      // genuinely want the same toggle-button-sending-'set' shape
      // (I2C_MOTOR_DIR explicitly confirmed, not just falling in here
      // by accident: it responds to plain SET the same way a real
      // digital pin does, per handleSetCommand's own I2C_MOTOR_DIR
      // branch).
      const isAudio=it.type==='AUDIO_SIGNAL';
      const btn=document.createElement('button');
      btn.type='button'; btn.className='live-circle';
      btn.textContent=it.label.length>7?it.label.slice(0,6)+'…':it.label;
      const label=document.createElement('div');
      label.className='live-label'; label.textContent=isAudio?'Tap to play':'Tap to toggle';
      btn.addEventListener('click',()=>{
        let value;
        if(isAudio){ value=1; }
        else {
          liveToggleStates[it.role]=!liveToggleStates[it.role];
          value=liveToggleStates[it.role]?1:0;
          btn.classList.toggle('active',liveToggleStates[it.role]);
        }
        fetch('/api/trigger',{method:'POST',body:JSON.stringify({role:it.role,action:'set',value})})
          .then(r=>r.json()).then(d=>setStatus(d.message||(d.ok?'Sent.':'Failed.'),!d.ok));
      });
      wrap.appendChild(btn); wrap.appendChild(label);
    }
    grid.appendChild(wrap);
  });
}

function refreshGpioOptions(){
  const type=document.getElementById('fType').value;
  const sel=document.getElementById('fGpio');
  const previous=sel.value;
  fetch('/api/board/pins?type='+type).then(r=>r.json()).then(pins=>{
    sel.innerHTML='';
    if(pins.length===0){
      const opt=document.createElement('option');
      opt.textContent='No valid pins for this type on the selected board';
      opt.disabled=true;
      sel.appendChild(opt);
      return;
    }
    pins.forEach(p=>{
      const opt=document.createElement('option');
      opt.value=p; opt.textContent='GPIO '+p;
      sel.appendChild(opt);
    });
    if(pins.includes(parseInt(previous))) sel.value=previous;
  }).catch(()=>{});
}
document.getElementById('fType').addEventListener('change',refreshGpioOptions);

document.getElementById('addForm').addEventListener('submit',function(e){
  e.preventDefault();
  const label=document.getElementById('fLabel').value;
  const type=document.getElementById('fType').value;
  const gpio=parseInt(document.getElementById('fGpio').value);
  const role=slugify(label);
  setStatus('Saving...');
  fetch('/api/config',{method:'POST',body:JSON.stringify({role,label,type,gpio})})
    .then(r=>r.json().then(data=>({ok:r.ok,data})))
    .then(({ok,data})=>{
      if(!ok){setStatus('Error: '+(data.error||'unknown'),true);return}
      setStatus('Saved "'+label+'".');
      document.getElementById('addForm').reset();
      refreshGpioOptions();
      load();
    }).catch(()=>setStatus('Save failed — check connection.',true));
});

function loadBoards(){
  fetch('/api/boards').then(r=>r.json()).then(boards=>{
    const sel=document.getElementById('boardSelect');
    sel.innerHTML='';
    boards.forEach(b=>{
      const opt=document.createElement('option');
      opt.value=b.key; opt.textContent=b.displayName;
      sel.appendChild(opt);
    });
    fetch('/api/board').then(r=>r.json()).then(current=>{
      sel.value=current.key;
      refreshGpioOptions();
    });
  }).catch(()=>{});
}
document.getElementById('boardSaveBtn').addEventListener('click',function(){
  const board=document.getElementById('boardSelect').value;
  fetch('/api/board',{method:'POST',body:JSON.stringify({board})})
    .then(r=>r.json()).then(()=>{
      setStatus('Board set — pin suggestions updated.');
      refreshGpioOptions();
    });
});

function loadDeviceName(){
  fetch('/api/name').then(r=>r.json()).then(d=>{
    document.getElementById('deviceNameInput').value=d.name||'';
  }).catch(()=>{});
}
document.getElementById('deviceNameSaveBtn').addEventListener('click',function(){
  const name=document.getElementById('deviceNameInput').value.trim();
  fetch('/api/name',{method:'POST',body:JSON.stringify({name})})
    .then(r=>r.json()).then(()=>setStatus('Device name saved.'))
    .catch(()=>setStatus('Could not save name — check connection.',true));
});

function loadWifiStatus(){
  fetch('/api/wifi/status').then(r=>r.json()).then(s=>{
    const el=document.getElementById('wifiStatus');
    if(s.connected){
      el.textContent='Connected to "'+s.ssid+'" — '+s.ip+' (also reachable via '+s.apIp+')';
      el.style.color='#69FF47';
    } else if(s.ssid){
      el.textContent='Saved network "'+s.ssid+'" — not currently connected. AP: '+s.apIp;
      el.style.color='#E3A458';
    } else {
      el.textContent='No WiFi network saved yet. AP: '+s.apIp;
      el.style.color='#8A939C';
    }
  }).catch(()=>{document.getElementById('wifiStatus').textContent='Could not check WiFi status.'});
}
document.getElementById('wConnectBtn').addEventListener('click',function(){
  const ssid=document.getElementById('wSsid').value;
  const password=document.getElementById('wPass').value;
  if(!ssid){document.getElementById('wifiStatus').textContent='Enter a WiFi name first.';return}
  document.getElementById('wifiStatus').textContent='Connecting... this can take up to 10 seconds.';
  document.getElementById('wifiStatus').style.color='#8A939C';
  fetch('/api/wifi/connect',{method:'POST',body:JSON.stringify({ssid,password})})
    .then(r=>r.json()).then(()=>loadWifiStatus())
    .catch(()=>{document.getElementById('wifiStatus').textContent='Connect request failed — check connection.'});
});
document.getElementById('wForgetBtn').addEventListener('click',function(){
  fetch('/api/wifi/forget',{method:'POST',body:'{}'})
    .then(r=>r.json()).then(()=>{
      document.getElementById('wSsid').value='';
      document.getElementById('wPass').value='';
      loadWifiStatus();
    });
});

document.getElementById('exportBtn').addEventListener('click',function(){
  fetch('/api/export').then(r=>r.text()).then(text=>{
    const blob=new Blob([text],{type:'application/json'});
    const url=URL.createObjectURL(blob);
    const a=document.createElement('a');
    a.href=url; a.download='espad_config.json';
    document.body.appendChild(a); a.click(); document.body.removeChild(a);
    URL.revokeObjectURL(url);
  }).catch(()=>setStatus('Export failed — check connection.',true));
});
document.getElementById('importBtn').addEventListener('click',function(){
  const files=document.getElementById('importFile').files;
  if(!files.length){setStatus('Choose a config file first.',true);return}
  if(!confirm('This replaces every function currently saved on this device. Continue?')) return;
  const reader=new FileReader();
  reader.onload=function(e){
    setStatus('Importing...');
    fetch('/api/import',{method:'POST',body:e.target.result})
      .then(r=>r.json().then(data=>({ok:r.ok,data})))
      .then(({ok,data})=>{
        if(!ok){setStatus('Import failed: '+(data.error||'unknown'),true);return}
        setStatus('Imported successfully.');
        document.getElementById('importFile').value='';
        load();
      }).catch(()=>setStatus('Import failed — check connection.',true));
  };
  reader.onerror=()=>setStatus('Could not read that file.',true);
  reader.readAsText(files[0]);
});

document.getElementById('otaBtn').addEventListener('click',function(){
  const files=document.getElementById('otaFile').files;
  const otaStatus=document.getElementById('otaStatus');
  if(!files.length){otaStatus.textContent='Choose a .bin file first.';otaStatus.style.color='#E0645C';return}
  if(!confirm('This flashes new firmware and restarts the device. Continue?')) return;
  otaStatus.textContent='Uploading... this can take a minute, don\'t close this page.';
  otaStatus.style.color='#8A939C';
  fetch('/api/ota',{method:'POST',body:files[0]})
    .then(r=>r.json().then(data=>({ok:r.ok,data})))
    .then(({ok,data})=>{
      if(!ok){otaStatus.textContent='Flash failed: '+(data.error||'unknown');otaStatus.style.color='#E0645C';return}
      otaStatus.textContent='Flashed successfully — device is restarting.';
      otaStatus.style.color='#69FF47';
    }).catch(()=>{
      // A failed fetch here is actually the EXPECTED outcome on success too —
      // the device restarts and drops the connection before the browser
      // can finish reading the response, so this isn't necessarily an error.
      otaStatus.textContent='Connection dropped — likely means the device is restarting into the new firmware. Reload this page in about 15 seconds to confirm.';
      otaStatus.style.color='#E3A458';
    });
});

document.getElementById('i2cScanBtn').addEventListener('click',function(){
  const resultDiv=document.getElementById('i2cScanResult');
  resultDiv.textContent='Scanning… (this takes a few seconds)';
  fetch('/api/i2cscan').then(r=>r.json()).then(d=>{
    resultDiv.textContent=d.result||'No response from device.';
  }).catch(()=>{ resultDiv.textContent='Scan failed — check connection.'; });
});

loadDeviceName();
loadBoards();
loadWifiStatus();
load();
</script>
</body></html>)HTMLPAGE";

  client.print("HTTP/1.1 200 OK\r\n");
  client.print("Content-Type: text/html\r\n");
  client.print("Content-Length: " + String(strlen(html)) + "\r\n");
  client.print("Connection: close\r\n\r\n");
  client.print(html);
}

// ── OTA — flashes new firmware straight from a browser file picker.
// Deliberately separate from the JSON endpoints' small-buffer body
// reading (a firmware .bin can be megabytes; buffering that into the
// existing 512-byte stack buffer would truncate/corrupt it). Streams
// directly into Update.write() in 4KB chunks instead, same underlying
// approach as ota.h's existing app-facing OTA handler on port 8080 —
// this one just reads a plain Content-Length body (what a browser's
// fetch(url, {body: file}) actually sends) instead of decoding HTTP
// chunked transfer encoding (what the app's own OTA client sends).
//
// SECURITY NOTE, same one already logged in the roadmap: this has no
// authentication, same as the app-facing OTA port. Anyone who can
// reach this page can flash arbitrary firmware. Not fixed here —
// flagged again because adding a second, browser-reachable OTA path
// makes that existing gap more concretely exploitable, not because
// this endpoint introduces a new category of risk beyond what already
// existed on port 8080.
inline void webui_handleOtaUpload(WiFiClient& client, long declaredSize) {
  if (declaredSize <= 0) {
    webui_sendJson(client, "{\"error\":\"missing or invalid Content-Length\"}", 400);
    return;
  }

  bool began = Update.begin(declaredSize);
  if (!began) {
    webui_sendJson(client, "{\"error\":\"not enough space for this firmware\"}", 500);
    return;
  }

  const size_t CHUNK_BUF_SIZE = 4096;
  uint8_t buf[CHUNK_BUF_SIZE];
  long remaining = declaredSize;
  bool writeError = false;

  while (remaining > 0) {
    size_t toRead = remaining > (long)CHUNK_BUF_SIZE ? CHUNK_BUF_SIZE : (size_t)remaining;
    size_t got = 0;
    unsigned long start = millis();
    while (got < toRead) {
      if (client.available()) {
        int n = client.read(buf + got, toRead - got);
        if (n > 0) { got += n; start = millis(); }
      } else if (millis() - start > 10000) {
        writeError = true;
        break;
      }
    }
    if (writeError) break;

    size_t written = Update.write(buf, toRead);
    if (written != toRead) {
      writeError = true;
      break;
    }
    remaining -= toRead;
  }

  if (writeError) {
    Update.abort();
    webui_sendJson(client, "{\"error\":\"upload stalled or failed mid-transfer\"}", 500);
    return;
  }

  bool ok = Update.end(true);
  if (!ok) {
    String err = "{\"error\":\"" + String(Update.errorString()) + "\"}";
    webui_sendJson(client, err, 500);
    return;
  }

  webui_sendJson(client, "{\"ok\":true}");
  client.flush();
  delay(500);
  ESP.restart();
}

inline void webui_poll() {
  WiFiClient client = webuiServer.available();
  if (!client) return;

  unsigned long start = millis();
  while (!client.available() && millis() - start < 3000) delay(10);
  if (!client.available()) { client.stop(); return; }

  String requestLine = webui_readLine(client);
  bool isPost = requestLine.startsWith("POST");
  bool isRoot = requestLine.indexOf(" / ") >= 0 || requestLine.startsWith("GET / ");
  bool isConfig = requestLine.indexOf("/api/config") >= 0;
  bool isDelete = requestLine.indexOf("/api/delete") >= 0;
  bool isWifiStatus = requestLine.indexOf("/api/wifi/status") >= 0;
  bool isWifiConnect = requestLine.indexOf("/api/wifi/connect") >= 0;
  bool isWifiForget = requestLine.indexOf("/api/wifi/forget") >= 0;
  bool isExport = requestLine.indexOf("/api/export") >= 0;
  bool isImport = requestLine.indexOf("/api/import") >= 0;
  bool isBoardPins = requestLine.indexOf("/api/board/pins") >= 0;
  bool isBoards = requestLine.indexOf("/api/boards") >= 0;
  bool isBoard = requestLine.indexOf("/api/board") >= 0 && !isBoardPins && !isBoards; // /api/board/pins and /api/boards both contain "/api/board" as a substring — check those first
  bool isName = requestLine.indexOf("/api/name") >= 0;
  bool isI2cScan = requestLine.indexOf("/api/i2cscan") >= 0;
  bool isOta = requestLine.indexOf("/api/ota") >= 0;
  bool isTrigger = requestLine.indexOf("/api/trigger") >= 0;

  // Pull ?type=X off the request line for /api/board/pins — the only
  // endpoint here that needs a query parameter, so a small inline
  // extraction rather than a general-purpose URL parser.
  String queryType = "DIGITAL_OUTPUT";
  int typeParamIdx = requestLine.indexOf("type=");
  if (typeParamIdx >= 0) {
    int valueStart = typeParamIdx + 5;
    int valueEnd = requestLine.indexOf(' ', valueStart);
    if (valueEnd < 0) valueEnd = requestLine.length();
    int ampIdx = requestLine.indexOf('&', valueStart);
    if (ampIdx >= 0 && ampIdx < valueEnd) valueEnd = ampIdx;
    queryType = requestLine.substring(valueStart, valueEnd);
  }

  long contentLength = 0;
  while (true) {
    String header = webui_readLine(client);
    if (header.length() == 0) break;
    if (header.startsWith("Content-Length:")) {
      contentLength = header.substring(header.indexOf(':') + 1).toInt();
    }
  }

  // OTA streams straight into Update.write() and returns early —
  // never touches the small-buffer body-reading below at all, since a
  // firmware .bin can be megabytes and that buffer is 512 bytes.
  if (isPost && isOta) {
    webui_handleOtaUpload(client, contentLength);
    client.stop();
    return;
  }

  String body = "";
  if (contentLength > 0) {
    char buf[512];
    long toRead = contentLength > 511 ? 511 : contentLength;
    int got = 0;
    unsigned long readStart = millis();
    while (got < toRead && millis() - readStart < 3000) {
      if (client.available()) {
        int n = client.read((uint8_t*)(buf + got), toRead - got);
        if (n > 0) got += n;
      }
    }
    buf[got] = '\0';
    body = String(buf);
  }

  if (!isPost && isRoot) {
    webui_handlePage(client);
  } else if (!isPost && isConfig) {
    webui_handleGetConfig(client);
  } else if (isPost && isConfig) {
    webui_handlePostConfig(client, body);
  } else if (isPost && isDelete) {
    webui_handlePostDelete(client, body);
  } else if (!isPost && isWifiStatus) {
    webui_handleWifiStatus(client);
  } else if (isPost && isWifiConnect) {
    webui_handleWifiConnect(client, body);
  } else if (isPost && isWifiForget) {
    webui_handleWifiForget(client);
  } else if (!isPost && isExport) {
    webui_handleGetExport(client);
  } else if (isPost && isImport) {
    webui_handlePostImport(client, body);
  } else if (!isPost && isBoards) {
    webui_handleGetBoards(client);
  } else if (!isPost && isBoardPins) {
    webui_handleGetBoardPins(client, queryType);
  } else if (!isPost && isBoard) {
    webui_handleGetBoard(client);
  } else if (isPost && isBoard) {
    webui_handlePostBoard(client, body);
  } else if (isPost && isTrigger) {
    webui_handleTrigger(client, body);
  } else if (!isPost && isName) {
    webui_handleGetName(client);
  } else if (isPost && isName) {
    webui_handlePostName(client, body);
  } else if (!isPost && isI2cScan) {
    webui_handleI2cScan(client);
  } else {
    client.print("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n");
  }

  client.stop();
}

inline void webui_setup() {
  webuiServer.begin();
}

#endif
