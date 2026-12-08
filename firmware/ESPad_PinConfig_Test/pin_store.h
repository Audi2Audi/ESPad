/*
  pin_store.h

  v11: extends the original role->gpio storage with `label` and `type`
  per role — needed so the web UI (and GET_CONFIG) can report a
  complete, self-describing function list, not just bare GPIO numbers.
  Previously the device only ever knew "this role name uses this pin";
  it had no idea a role was PWM vs. servo vs. plain digital, or what a
  human-friendly label for it should be — that lived exclusively in the
  phone app's own local storage.

  Storage shape per namespace (profile name, e.g. "train"):
    "count"       -> uint32, number of roles saved
    "role0"       -> string, role key for index 0
    "gpio0"       -> uchar,  gpio for index 0
    "label0"      -> string, human-friendly label (NEW)
    "type0"       -> string, one of DIGITAL_OUTPUT/PWM_OUTPUT/SERVO/
                     ANALOG_INPUT — matches the app's RoleType enum
                     name exactly, sent as a string rather than a raw
                     ordinal so the two sides can never silently
                     desync if either enum is ever reordered (NEW)
    "role1" / "gpio1" / "label1" / "type1" ... etc.

  BACKWARD COMPATIBILITY: configs saved by pre-v11 firmware (or by an
  app/payload that only sends role+gpio) simply won't have label/type
  keys in NVS — loadPinConfig() defaults type to "DIGITAL_OUTPUT" and
  label to the role key itself when those keys are missing, rather
  than failing or requiring a migration step.
*/

#ifndef PIN_STORE_H
#define PIN_STORE_H

#include <Preferences.h>

struct PinRole {
  const char* role;
  uint8_t gpio;
  const char* label; // human-friendly display name
  const char* type;  // DIGITAL_OUTPUT / PWM_OUTPUT / SERVO / ANALOG_INPUT
};

inline void savePinConfig(const char* profile, PinRole* roles, size_t count) {
  Preferences prefs;
  prefs.begin(profile, false); // read-write

  // Clear out anything longer than the new count from a previous save,
  // so stale roles don't linger if this config has fewer entries.
  uint32_t oldCount = prefs.getUInt("count", 0);
  for (uint32_t i = count; i < oldCount; i++) {
    char roleKey[16], gpioKey[16], labelKey[16], typeKey[16];
    snprintf(roleKey, sizeof(roleKey), "role%u", i);
    snprintf(gpioKey, sizeof(gpioKey), "gpio%u", i);
    snprintf(labelKey, sizeof(labelKey), "label%u", i);
    snprintf(typeKey, sizeof(typeKey), "type%u", i);
    prefs.remove(roleKey);
    prefs.remove(gpioKey);
    prefs.remove(labelKey);
    prefs.remove(typeKey);
  }

  prefs.putUInt("count", (uint32_t)count);
  for (size_t i = 0; i < count; i++) {
    char roleKey[16], gpioKey[16], labelKey[16], typeKey[16];
    snprintf(roleKey, sizeof(roleKey), "role%u", (unsigned)i);
    snprintf(gpioKey, sizeof(gpioKey), "gpio%u", (unsigned)i);
    snprintf(labelKey, sizeof(labelKey), "label%u", (unsigned)i);
    snprintf(typeKey, sizeof(typeKey), "type%u", (unsigned)i);
    prefs.putString(roleKey, roles[i].role);
    prefs.putUChar(gpioKey, roles[i].gpio);
    prefs.putString(labelKey, roles[i].label);
    prefs.putString(typeKey, roles[i].type);
  }

  prefs.putBool("configured", true);
  prefs.end();
}

// Loads saved roles into the caller-provided array (capacity = maxRoles).
// Returns the number of roles actually loaded.
// NOTE: role/label/type strings returned point into static buffer
// pools that are only valid until the next call to loadPinConfig —
// copy them out (e.g. with strdup) if you need them to persist longer.
inline size_t loadPinConfig(const char* profile, PinRole* outRoles, size_t maxRoles) {
  static char roleBuf[16][32];
  static char labelBuf[16][32];
  static char typeBuf[16][20]; // "DIGITAL_OUTPUT" etc — longest is 14 chars

  Preferences prefs;
  prefs.begin(profile, true); // read-only

  uint32_t count = prefs.getUInt("count", 0);
  if (count > maxRoles) count = maxRoles;
  if (count > 16) count = 16; // buffer pool capacity

  for (uint32_t i = 0; i < count; i++) {
    char roleKey[16], gpioKey[16], labelKey[16], typeKey[16];
    snprintf(roleKey, sizeof(roleKey), "role%u", i);
    snprintf(gpioKey, sizeof(gpioKey), "gpio%u", i);
    snprintf(labelKey, sizeof(labelKey), "label%u", i);
    snprintf(typeKey, sizeof(typeKey), "type%u", i);

    String r = prefs.getString(roleKey, "");
    r.toCharArray(roleBuf[i], 32);
    outRoles[i].role = roleBuf[i];
    outRoles[i].gpio = prefs.getUChar(gpioKey, 0);

    // Backward-compat defaults: pre-v11 saves (or a minimal payload
    // that only ever sent role+gpio) won't have these keys at all.
    String lbl = prefs.getString(labelKey, "");
    if (lbl.length() == 0) lbl = r; // fall back to the role key itself
    lbl.toCharArray(labelBuf[i], 32);
    outRoles[i].label = labelBuf[i];

    String typ = prefs.getString(typeKey, "DIGITAL_OUTPUT");
    typ.toCharArray(typeBuf[i], 20);
    outRoles[i].type = typeBuf[i];
  }

  prefs.end();
  return count;
}

// Convenience: resolve a single role to its GPIO, with a fallback if
// unconfigured. This is what driver init code should call.
inline uint8_t getPin(const char* profile, const char* role, uint8_t fallback) {
  PinRole roles[16];
  size_t count = loadPinConfig(profile, roles, 16);
  for (size_t i = 0; i < count; i++) {
    if (strcmp(roles[i].role, role) == 0) {
      return roles[i].gpio;
    }
  }
  return fallback;
}

// Resolve a role's TYPE (DIGITAL_OUTPUT/PWM_OUTPUT/SERVO/ANALOG_INPUT/
// AUDIO_SIGNAL) — used by command handlers that need to branch on role
// type before deciding what the "gpio" value actually means (e.g.
// AUDIO_SIGNAL reinterprets it as a clip index, not a real pin).
// Copies the type string out into a fresh String immediately, since
// loadPinConfig's returned strings point into its own static buffer
// pool that a LATER call to loadPinConfig (e.g. via getPin) would
// otherwise silently overwrite out from under the caller.
inline String getRoleType(const char* profile, const char* role, const char* fallback = "DIGITAL_OUTPUT") {
  PinRole roles[16];
  size_t count = loadPinConfig(profile, roles, 16);
  for (size_t i = 0; i < count; i++) {
    if (strcmp(roles[i].role, role) == 0) {
      return String(roles[i].type);
    }
  }
  return String(fallback);
}

#endif
