#!/bin/bash
# Build the ESPad firmware and write a merged flashable .bin + manifest.json
# to firmware/dist/. Works on Linode or in GitHub Actions (needs arduino-cli,
# the esp32 core 3.x, and the libraries below).
#
# Usage: bash firmware/build-firmware.sh [fqbn]   (default: d1_mini32)
set -e
cd "$(dirname "$0")"

FQBN="${1:-esp32:esp32:d1_mini32}"
CHIP="esp32"
SKETCH="ESPad_PinConfig_Test"
URL="https://espressif.github.io/arduino-esp32/package_esp32_index.json"

echo "==> Installing core and libraries (no-op if present)..."
arduino-cli core update-index --additional-urls "$URL"
arduino-cli core install esp32:esp32 --additional-urls "$URL"
arduino-cli lib install "ArduinoJson@6.21.5" "ESP32Servo"

echo "==> Compiling $SKETCH for $FQBN..."
rm -rf build dist
arduino-cli compile --fqbn "$FQBN" --export-binaries --output-dir build "$SKETCH"

MERGED="build/$SKETCH.ino.merged.bin"
[ -f "$MERGED" ] || { echo "ERROR: merged bin not found: $MERGED"; ls build; exit 1; }

VERSION=$(grep -oP '#define FW_VERSION "\K[^"]+' "$SKETCH/$SKETCH.ino")
mkdir -p dist
OUT="espad-fw-v${VERSION}-${CHIP}.bin"
cp "$MERGED" "dist/$OUT"
SHA=$(sha256sum "dist/$OUT" | cut -d' ' -f1)
SIZE=$(stat -c%s "dist/$OUT")

# "offset": 0 because this is a merged image (bootloader + partition table
# + boot_app0 + app), written at flash address 0 for a USB first-flash.
# For a WiFi OTA update, use build/$SKETCH.ino.bin (app only) instead.
cp "build/$SKETCH.ino.bin" "dist/espad-fw-v${VERSION}-${CHIP}-app.bin"
cat > dist/manifest.json <<JSON
{
  "name": "ESePAD",
  "version": "$VERSION",
  "builds": [
    {
      "chip": "$CHIP",
      "fqbn": "$FQBN",
      "file": "$OUT",
      "offset": 0,
      "size": $SIZE,
      "sha256": "$SHA",
      "ota_file": "espad-fw-v${VERSION}-${CHIP}-app.bin"
    }
  ]
}
JSON

echo ""
echo "DONE: $(pwd)/dist/"
ls -la dist

# Keep the app's bundled "Flash Default" firmware in sync with this build.
ASSET="../ESPad32/app/src/main/assets/espad_default_firmware.bin"
cp "dist/espad-fw-v${VERSION}-${CHIP}-app.bin" "$ASSET"
echo "Updated bundled asset: $ASSET (v$VERSION)"
bash ./make-usb-asset.sh
