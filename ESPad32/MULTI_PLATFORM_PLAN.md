# ESePAD on every platform: design plan

Status: proposal for discussion. Nothing here is built. Written 2026-12-10.

## Decisions (2026-12-10) - these supersede the web-first parts below

- The browser/web controller is shelved for now. Focus on real apps for
  Android and iOS.
- New private repo `Audi2Audi/ESePAD` for one cross-platform app, built with
  Flutter. Android package name stays `com.esepad.app`. This repo keeps
  working as the shipping Android app until the new one reaches parity.
- GitHub Actions is the compiler (Flutter/Gradle cannot be installed in the
  cloud workspace). Every push builds Android on a Linux runner; iOS builds
  only on demand (macOS minutes cost 10x). Repo is private, so Pro's included
  minutes apply (about 300 macOS minutes a month; check the billing page).
- iOS: unsigned compile checks in CI for now. Pay the Apple Developer fee
  (99 USD a year) later, close to a finished product, to get TestFlight
  builds onto the iPad. TestFlight needs the paid membership; an iPad cannot
  install a downloaded app file like an APK.
- As a sole proprietor the App Store seller name will be the personal legal
  name (Apple does not accept trade names for organizations).
- Play Store: new organization account via D-U-N-S for the sole proprietorship
  (developer name ESPowersoft); emDroid Browser stays on the old account.
- Open: Android-only USB flasher plugin, board data as JSON shared by both
  apps, which boards come first for firmware.

## Goal

A friendly way for people to build projects with their development boards and
easily use a controller with them, reaching as many users as possible:
Android, iOS (iPad/iPhone), Chromebooks, laptops, and classrooms where phones
are not allowed. Keep the native Android app, but stop treating it as the only
front end.

## What exists today (read from the repo)

- Firmware `firmware/ESPad_PinConfig_Test` (v25), ESP32 only, built for
  `esp32:esp32:d1_mini32` by `firmware/build-firmware.sh`.
- App-to-board link: a plain TCP text-line protocol on port 4000 (`SET`,
  `SETV`, `SETA`, `GET`, `GET_CONFIG#`, `CMD_*`, or a JSON config line). One
  client at a time, with stale-client reclaim.
- Everything is dispatched through one transport-neutral function,
  `handleLine(Stream& out, const String& line)`. A new transport only has to
  hand it a line and capture the reply.
- UDP discovery on 4210, OTA on 8080, and a device-hosted web page on 8081
  (profile creator: `/`, `/api/config`, `/api/export`, `/api/wifi/*`, OTA
  upload). It configures roles but does not control them yet.
- Board pin lists, art and tap targets live in the Android app
  (`PinModels.kt`); the firmware has a smaller `board_defs.h`.

## Constraints that shape the design

- Browsers cannot open raw TCP sockets, so a web controller cannot use port
  4000. It needs an HTTP or WebSocket command channel.
- A page loaded over HTTPS (for example from Linode) is blocked from calling a
  plain-HTTP device on the local network. So the controller page must be
  served by the board itself (same origin, HTTP), as the profile creator
  already is.
- Safari (iPad/iPhone) has no Web Serial, so USB flashing cannot be done from
  iOS. Chrome/Edge on Chromebooks and laptops can.
- iOS native needs Xcode (a Mac or cloud Mac builds) and the Apple developer
  program (about $99 USD a year). Android apps on a Chromebook depend on Play
  being enabled, and school-managed devices often block it.
- Flash budget: app partitions are 0x1F0000 (about 1.9 MB) each, so a
  self-contained HTML controller page (no CDN, the AP has no internet) fits
  easily.

## Architecture: one protocol, several front ends

```
Android app --TCP 4000--+
Web controller --HTTP/WebSocket--+--> handleLine() --> pins, PWM, servo, I2C, audio
Future iOS wrapper --HTTP/WS-----+
```

1. Add `POST /api/cmd` on the existing web server. Body is one protocol line,
   response is the lines `handleLine` would have printed (capture with a small
   buffer Stream adapter). Smallest possible change; reuses all validation.
2. Phase 2: a WebSocket endpoint for low-latency controls (sliders, drive
   sticks) and for pushing sensor reads, using the same `handleLine`.
3. Decide how web and app clients coexist. Today the TCP port serves one
   client; the web channel should be allowed alongside it, with last write
   wins per role, or an explicit "controller lock".

## Web controller

- A Control tab on the existing 8081 page. It reads `/api/config` and renders
  one control per role (digital, PWM, servo, analog read, audio, I2C motor),
  sending commands through `/api/cmd`.
- Works on iPad Safari, Chromebooks and laptops: join the board's WiFi, open
  its address. Nothing to install, no store review.
- Pin picker in the browser can reuse the same board data if it is exported
  as JSON from one source (see "Board data" below).

## Boards and firmware tiers

| Tier | Boards | Work needed |
|------|--------|-------------|
| A | ESP32 classic: D1 Mini32, DOIT DevKit V1 (30/38), DevKitC V4, Freenove WROVER, ESP32-CAM | Same firmware; per-board entry in `board_defs.h`; FQBN per board |
| B | ESP32-S2/S3/C3/C6, XIAO C3/S3, Nano ESP32, Feather S3 | Same Arduino-ESP32 core, but `pin_validation.h` must become chip-aware (ADC1 sets, flash/PSRAM/USB/strapping pins differ), plus a build matrix |
| C | Pico W / Pico 2 W, ESP8266 NodeMCU / D1 Mini | Separate firmware ports (Arduino-Pico, ESP8266 core) implementing the same protocol; they are pin references only today |
| D | micro:bit V2 | No WiFi: needs a BLE link and its own firmware; separate project |

Candidate FQBNs for the build matrix (verify each before relying on it):
`esp32:esp32:d1_mini32`, `esp32:esp32:esp32` (DevKit V1/V4),
`esp32:esp32:esp32wrover`, `esp32:esp32:esp32cam`, `esp32:esp32:esp32s3`,
`esp32:esp32:esp32c3`, `esp32:esp32:esp32c6`, `esp32:esp32:esp32s2`,
`esp32:esp32:nano_nora`, `esp32:esp32:XIAO_ESP32C3`,
`esp32:esp32:XIAO_ESP32S3`, `esp32:esp32:adafruit_feather_esp32s3`.

## Board data: one source of truth

Today the app and firmware each hold their own board knowledge. Export the
board list (keys, pin labels, GPIOs, status) as JSON generated from
`PinModels.kt`, and let the firmware's `board_defs.h` and the web page consume
it, so a new board is added once.

## Flashing

- Android: existing USB flasher (hardware test still pending) and WiFi OTA.
- Chromebook/laptop: a Web Serial flasher page on Linode (Chrome/Edge only).
- iPad/iPhone: cannot flash over USB; use another device, then control over
  WiFi.

## iOS

- Phase A: no app. iPad Safari opens the board's own page.
- Phase B, only if the demand is real: a thin native wrapper around the same
  page (needs a Mac or cloud Mac, the developer fee, and the local-network
  permission string). A full Swift rewrite is not planned.

## Distribution

- Android: Google Play. New organization account under the sole
  proprietorship once the D-U-N-S number is issued; developer name
  ESPowersoft; emDroid Browser stays on the old account under a renamed
  developer name. An organization account avoids the 12-tester / 14-day rule.
- Web: served by the board, nothing to publish.

## Security and housekeeping to settle before classrooms

- Default hotspot SSID and password are fixed (ESePAD / ESePAD1234), shared by
  every board. Needs a unique per-device name and password, and a first-run
  WiFi screen.
- The HTTP channel has no authentication; OTA and `/api/cmd` need a plan
  (per-device password at minimum).
- Remove inert settings; reflash the Train I2C shield.

## Suggested order

1. Decide which boards students will actually use (sets tier A/B priority).
2. `POST /api/cmd` plus a minimal Control tab; test on iPad Safari and a
   Chromebook.
3. Board data export, chip-aware validation, FQBN build matrix (tier B).
4. Web flasher on Linode.
5. WebSocket channel; per-device hotspot credentials; OTA auth.
6. Tier C firmware ports as demand appears; revisit iOS wrapper and micro:bit.

## Open questions

- Which devices may the students use in the classroom (Chromebooks, laptops,
  iPads, nothing)?
- Which boards come first?
- Should web and app be able to control the same board at once?
