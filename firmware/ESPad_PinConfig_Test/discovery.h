#ifndef DISCOVERY_H
#define DISCOVERY_H

#include <WiFiUdp.h>

extern const char* AP_SSID;

const uint16_t DISCOVERY_PORT = 4210;
WiFiUDP discoveryUdp;

inline void discovery_setup() {
  discoveryUdp.begin(DISCOVERY_PORT);
}

inline void discovery_poll() {
  int packetSize = discoveryUdp.parsePacket();
  if (packetSize <= 0) return;

  char buf[64];
  int len = discoveryUdp.read(buf, sizeof(buf) - 1);
  buf[len > 0 ? len : 0] = '\0';

  String msg = String(buf);
  msg.trim();
  if (msg != "ESPAD_DISCOVER") return;

  String bestIp = staConnected ? wifiSta_getIp() : WiFi.softAPIP().toString();
  // Was always AP_SSID here — identical on every device flashed from
  // this same firmware, so a discovery picker showing 2+ devices had
  // no way to actually distinguish them by name. Now uses the user-
  // settable name if one's been set (device_identity.h), falling back
  // to AP_SSID only if it hasn't.
  String reply = "ESPAD_HERE#" + bestIp + "#" + device_getDisplayName(AP_SSID);

  discoveryUdp.beginPacket(discoveryUdp.remoteIP(), discoveryUdp.remotePort());
  discoveryUdp.print(reply);
  discoveryUdp.endPacket();
}

#endif
