#ifndef WIFI_STA_H
#define WIFI_STA_H

#include <WiFi.h>
#include <Preferences.h>

static char staSsid[64] = "";
static char staPass[64] = "";
bool staConnected = false;

inline void wifiSta_loadCredentials() {
  Preferences prefs;
  prefs.begin("espad_wifi", true);
  String s = prefs.getString("sta_ssid", "");
  String p = prefs.getString("sta_pass", "");
  prefs.end();
  s.toCharArray(staSsid, sizeof(staSsid));
  p.toCharArray(staPass, sizeof(staPass));
}

inline void wifiSta_saveCredentials(const char* ssid, const char* pass) {
  Preferences prefs;
  prefs.begin("espad_wifi", false);
  prefs.putString("sta_ssid", ssid);
  prefs.putString("sta_pass", pass);
  prefs.end();
  wifiSta_loadCredentials();
}

inline String wifiSta_getStoredSsid() {
  Preferences prefs;
  prefs.begin("espad_wifi", true);
  String s = prefs.getString("sta_ssid", "");
  prefs.end();
  return s;
}

inline String wifiSta_getIp() {
  if (WiFi.status() == WL_CONNECTED) return WiFi.localIP().toString();
  return "";
}

inline bool wifiSta_connect() {
  if (strlen(staSsid) == 0) {
    staConnected = false;
    return false;
  }
  WiFi.begin(staSsid, staPass);
  WiFi.setAutoReconnect(true);
  int timeout = 20;
  while (WiFi.status() != WL_CONNECTED && timeout-- > 0) {
    delay(500);
  }
  staConnected = (WiFi.status() == WL_CONNECTED);
  return staConnected;
}

inline void wifiSta_setup() {
  wifiSta_loadCredentials();
  if (strlen(staSsid) > 0) {
    WiFi.mode(WIFI_AP_STA);
    wifiSta_connect();
  }
}

#endif
