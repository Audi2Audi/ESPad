#ifndef BOARD_DEFS_H
#define BOARD_DEFS_H

/*
  board_defs.h

  Board-level pin knowledge, separate from pin_validation.h's chip-
  level rules (reserved flash, strapping, input-only, ADC1). Chip-level
  rules apply to EVERY ESP32-family board; board-level rules are about
  which of those chip pins are actually broken out/usable on ONE
  specific physical board, or reserved for something fixed on it (e.g.
  camera pins on the AI-Thinker ESP32-CAM).

  This device has no way to auto-detect which board it's running on —
  the user sets it once (persisted in NVS), same mental model as the
  app's own board picker. Defaults to GENERIC (chip-level rules only,
  no board-specific narrowing) until set, so validation doesn't
  silently get MORE restrictive than before for anyone who hasn't set
  this yet.

  CAVEAT, same as the app-side board definitions: pin availability
  below is a reasonable approximation for each board family, not
  independently re-verified against every vendor's exact silkscreen —
  double check against your specific board/schematic before relying on
  this for anything safety-critical. The one exception is the
  ESP32-CAM's camera-pin reservations, which are well-documented and
  consistent across AI-Thinker boards specifically.
*/

#include <Arduino.h>

struct BoardDef {
  const char* key;
  const char* displayName;
  const int* availableGpios;   // pins actually broken out / usable on this board
  size_t availableCount;
  const int* reservedGpios;    // subset of the chip's pins reserved for something fixed on THIS board (e.g. camera)
  size_t reservedCount;
};

// D1 Mini32 — compact module, roughly half the DevKit V1's pin count broken out.
const int D1_MINI32_AVAILABLE[] = {0, 1, 2, 3, 4, 5, 12, 13, 14, 15, 16, 17, 18, 19, 21, 22, 23, 25, 26, 27, 32, 33, 34, 35, 36, 39};

// ESP32 DevKit V1 — generic 30/38-pin dev board, most GPIOs broken out.
const int DEVKIT_V1_AVAILABLE[] = {0, 1, 2, 3, 4, 5, 12, 13, 14, 15, 16, 17, 18, 19, 21, 22, 23, 25, 26, 27, 32, 33, 34, 35, 36, 39};

// ESP32-CAM (AI-Thinker) — camera reservations are well-documented and
// consistent across boards specifically labeled "AI-Thinker".
const int ESP32_CAM_AVAILABLE[] = {0, 1, 2, 3, 4, 12, 13, 14, 15, 16};
const int ESP32_CAM_RESERVED[] = {5, 18, 19, 21, 22, 23, 25, 26, 27, 32, 34, 35, 36, 39}; // camera data/clock/sync lines

// ESP32-S3 DevKitC-1 — more GPIOs, native USB.
const int ESP32_S3_AVAILABLE[] = {1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 17, 18, 21, 38, 39, 40, 41, 42, 47, 48};

// ESP32-C3 DevKitM-1 — RISC-V, fewer pins.
const int ESP32_C3_AVAILABLE[] = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 18, 19, 20, 21};

const BoardDef BOARD_DEFS[] = {
  { "generic",         "Generic (chip rules only)", nullptr, 0, nullptr, 0 },
  { "d1_mini32",       "D1 Mini32",       D1_MINI32_AVAILABLE,   sizeof(D1_MINI32_AVAILABLE)/sizeof(int),   nullptr, 0 },
  { "esp32_devkit_v1", "ESP32 DevKit V1", DEVKIT_V1_AVAILABLE,   sizeof(DEVKIT_V1_AVAILABLE)/sizeof(int),   nullptr, 0 },
  { "esp32_cam",       "ESP32-CAM (AI-Thinker)", ESP32_CAM_AVAILABLE, sizeof(ESP32_CAM_AVAILABLE)/sizeof(int), ESP32_CAM_RESERVED, sizeof(ESP32_CAM_RESERVED)/sizeof(int) },
  { "esp32_s3_devkit", "ESP32-S3 DevKit", ESP32_S3_AVAILABLE,    sizeof(ESP32_S3_AVAILABLE)/sizeof(int),    nullptr, 0 },
  { "esp32_c3_devkit", "ESP32-C3 DevKit", ESP32_C3_AVAILABLE,    sizeof(ESP32_C3_AVAILABLE)/sizeof(int),    nullptr, 0 }
};
const size_t BOARD_DEFS_COUNT = sizeof(BOARD_DEFS) / sizeof(BoardDef);

inline const BoardDef* board_findByKey(const char* key) {
  for (size_t i = 0; i < BOARD_DEFS_COUNT; i++) {
    if (strcmp(BOARD_DEFS[i].key, key) == 0) return &BOARD_DEFS[i];
  }
  return &BOARD_DEFS[0]; // "generic" fallback
}

// True if this gpio is fine on this board specifically — separate from
// (and in addition to) pin_validation.h's chip-level canAssign check.
// "generic" (nothing set yet) always returns true — board-level
// narrowing only kicks in once the user has actually picked a board.
inline bool board_allowsGpio(const BoardDef* board, int gpio) {
  if (strcmp(board->key, "generic") == 0) return true;

  bool found = false;
  for (size_t i = 0; i < board->availableCount; i++) {
    if (board->availableGpios[i] == gpio) { found = true; break; }
  }
  if (!found) return false;

  for (size_t i = 0; i < board->reservedCount; i++) {
    if (board->reservedGpios[i] == gpio) return false;
  }
  return true;
}

#include <Preferences.h>

inline String board_getSelectedKey() {
  Preferences prefs;
  prefs.begin("espad_meta", true);
  String key = prefs.getString("board", "generic");
  prefs.end();
  return key;
}

inline void board_setSelectedKey(const char* key) {
  Preferences prefs;
  prefs.begin("espad_meta", false);
  prefs.putString("board", key);
  prefs.end();
}

#endif
