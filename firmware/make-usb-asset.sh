#!/bin/bash
# Copies the merged first-flash image from dist/ into the app's assets with
# trailing 0xFF padding removed (the full image is 4 MB, the real content ~1.2 MB).
# The in-app USB flasher reads this file. build-firmware.sh calls this
# automatically; run it by hand to reuse an existing dist/ build.
set -e
cd "$(dirname "$0")"
SRC=$(ls -t dist/espad-fw-v*-esp32.bin 2>/dev/null | grep -v -- '-app.bin' | head -1)
[ -n "$SRC" ] || { echo "ERROR: no merged image in dist/ - run build-firmware.sh first"; exit 1; }
DEST="../ESPad32/app/src/main/assets/espad_firmware_esp32_merged.bin"
python3 - "$SRC" "$DEST" <<'PY'
import sys
data = open(sys.argv[1], 'rb').read()
end = len(data)
while end > 0 and data[end-1] == 0xFF:
    end -= 1
end = min((end + 3) & ~3, len(data))
open(sys.argv[2], 'wb').write(data[:end])
print("Wrote %s (%d KB, trimmed from %d KB)" % (sys.argv[2], end // 1024, len(data) // 1024))
PY
