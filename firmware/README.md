# ESPad firmware

Source of truth for the firmware (previously delivered as zips and built by
hand in Arduino IDE). `ESPad_PinConfig_Test/` is v24.

Build: `bash firmware/build-firmware.sh` (needs arduino-cli). Output goes to
`firmware/dist/`: a merged `.bin` for a USB first-flash at address 0, an
app-only `-app.bin` for WiFi OTA, and `manifest.json`.

The app's bundled `assets/espad_default_firmware.bin` should be the
`-app.bin` from this build, so it never drifts from this source.
Build settings are unverified until the first Linode or CI run.
