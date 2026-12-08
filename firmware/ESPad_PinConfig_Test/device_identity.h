#ifndef DEVICE_IDENTITY_H
#define DEVICE_IDENTITY_H

/*
  device_identity.h

  A user-settable friendly name for this specific device — solves a
  real gap found while reviewing UDP discovery: every device responded
  with the same hardcoded AP_SSID as its "name," so if two+ devices
  were ever on the network at once, discovery's device picker would
  show entries like "ESPad_Test (192.168.4.1)" / "ESPad_Test
  (192.168.4.2)" — technically distinguishable by IP, but not
  meaningfully by name at all.

  Settable two ways, matching the same "app and web UI are equally
  valid front doors" pattern already used for WiFi/board selection:
    - Web UI: GET/POST /api/name
    - App: CMD_SET_NAME#<name> over the TCP command channel

  Same NVS namespace ("espad_meta") board_defs.h already uses for
  device-level (not pin-level) settings — a genuinely separate header
  since "which board" and "what's this device called" are different
  concepts, even though the storage mechanism is identical.
*/

#include <Preferences.h>

inline String device_getName() {
  Preferences prefs;
  prefs.begin("espad_meta", true);
  String name = prefs.getString("device_name", "");
  prefs.end();
  return name;
}

inline void device_setName(const String& name) {
  Preferences prefs;
  prefs.begin("espad_meta", false);
  prefs.putString("device_name", name);
  prefs.end();
}

// What discovery/anything else displaying "this device's name" should
// actually show — falls back to the AP SSID if no custom name has
// been set yet, rather than showing something blank.
inline String device_getDisplayName(const char* apSsidFallback) {
  String name = device_getName();
  return name.length() > 0 ? name : String(apSsidFallback);
}

#endif
