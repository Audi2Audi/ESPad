#ifndef OTA_H
#define OTA_H

#include <WiFi.h>
#include <Update.h>

WiFiServer otaServer(8080);

inline bool ota_readExact(WiFiClient& client, uint8_t* buf, size_t len) {
  size_t got = 0;
  unsigned long start = millis();
  while (got < len) {
    if (client.available()) {
      int n = client.read(buf + got, len - got);
      if (n > 0) { got += n; start = millis(); }
    } else if (millis() - start > 10000) {
      return false;
    }
  }
  return true;
}

inline String ota_readLine(WiFiClient& client) {
  String line = client.readStringUntil('\n');
  line.trim();
  return line;
}

inline void ota_handleStatus(WiFiClient& client) {
  String body = "OK";
  client.print("HTTP/1.1 200 OK\r\n");
  client.print("Content-Type: text/plain\r\n");
  client.print("Content-Length: " + String(body.length()) + "\r\n");
  client.print("Connection: close\r\n\r\n");
  client.print(body);
}

inline void ota_handleUpload(WiFiClient& client, long declaredSize) {
  Serial.println("[OTA] Starting update...");
  bool began = declaredSize > 0
    ? Update.begin(declaredSize)
    : Update.begin(UPDATE_SIZE_UNKNOWN);

  if (!began) {
    Serial.println("[OTA] Update.begin() failed — not enough space?");
    client.print("HTTP/1.1 500 Internal Server Error\r\n");
    client.print("Content-Length: 0\r\n\r\n");
    return;
  }

  const size_t CHUNK_BUF_SIZE = 4096;
  uint8_t buf[CHUNK_BUF_SIZE];
  size_t totalWritten = 0;
  bool writeError = false;

  while (true) {
    String sizeLine = ota_readLine(client);
    if (sizeLine.length() == 0) continue;

    int semicolon = sizeLine.indexOf(';');
    String hexSize = semicolon >= 0 ? sizeLine.substring(0, semicolon) : sizeLine;
    long chunkSize = strtol(hexSize.c_str(), nullptr, 16);

    if (chunkSize == 0) {
      ota_readLine(client);
      break;
    }

    size_t remaining = (size_t)chunkSize;
    while (remaining > 0) {
      size_t toRead = remaining > CHUNK_BUF_SIZE ? CHUNK_BUF_SIZE : remaining;
      if (!ota_readExact(client, buf, toRead)) {
        Serial.println("[OTA] Connection stalled mid-chunk.");
        writeError = true;
        break;
      }
      size_t written = Update.write(buf, toRead);
      if (written != toRead) {
        Serial.println("[OTA] Update.write() short write — flash full or corrupt?");
        writeError = true;
        break;
      }
      totalWritten += toRead;
      remaining -= toRead;
    }
    if (writeError) break;

    ota_readLine(client);

    if (totalWritten % (CHUNK_BUF_SIZE * 20) == 0) {
      Serial.print("[OTA] ");
      Serial.print(totalWritten / 1024);
      Serial.println("KB written...");
    }
  }

  if (writeError) {
    Update.abort();
    client.print("HTTP/1.1 500 Internal Server Error\r\n");
    client.print("Content-Length: 0\r\n\r\n");
    return;
  }

  Serial.print("[OTA] Total written: ");
  Serial.print(totalWritten / 1024);
  Serial.println("KB. Finalizing...");

  bool ok = Update.end(true);
  if (!ok) {
    Serial.print("[OTA] Update.end() failed: ");
    Serial.println(Update.errorString());
    client.print("HTTP/1.1 500 Internal Server Error\r\n");
    client.print("Content-Length: " + String(strlen(Update.errorString())) + "\r\n\r\n");
    client.print(Update.errorString());
    return;
  }

  Serial.println("[OTA] Success — rebooting into new firmware.");
  String body = "OK";
  client.print("HTTP/1.1 200 OK\r\n");
  client.print("Content-Type: text/plain\r\n");
  client.print("Content-Length: " + String(body.length()) + "\r\n");
  client.print("Connection: close\r\n\r\n");
  client.print(body);
  client.flush();
  delay(500);
  ESP.restart();
}

inline void ota_poll() {
  WiFiClient client = otaServer.available();
  if (!client) return;

  unsigned long start = millis();
  while (!client.available() && millis() - start < 3000) delay(10);
  if (!client.available()) { client.stop(); return; }

  String requestLine = ota_readLine(client);
  bool isPost = requestLine.startsWith("POST");
  bool isStatus = requestLine.indexOf("/ota/status") >= 0;
  bool isUpload = requestLine.indexOf("/ota/upload") >= 0;

  long declaredSize = -1;
  bool chunked = false;

  while (true) {
    String header = ota_readLine(client);
    if (header.length() == 0) break;
    if (header.startsWith("X-Firmware-Size:")) {
      declaredSize = header.substring(header.indexOf(':') + 1).toInt();
    }
    if (header.indexOf("chunked") >= 0) {
      chunked = true;
    }
  }

  if (!isPost && isStatus) {
    ota_handleStatus(client);
  } else if (isPost && isUpload && chunked) {
    ota_handleUpload(client, declaredSize);
  } else {
    client.print("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\n\r\n");
  }

  client.stop();
}

inline void ota_setup() {
  otaServer.begin();
}

#endif
