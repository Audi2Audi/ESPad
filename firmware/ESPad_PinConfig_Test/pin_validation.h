/*
  pin_validation.h

  GPIO validation rules specific to the WeMos D1 Mini32 (ESP32).
  This runs on the FIRMWARE side as the safety net — the app should
  also validate before sending, but firmware must never trust that
  blindly. If a bad payload gets through, we reject here and keep
  whatever was last saved to NVS.

  v11: now takes the role's TYPE as a real parameter, closing a
  previously-flagged gap — this firmware used to have no way to
  independently enforce the ADC1-only restriction for ANALOG_INPUT
  roles (the JSON payload never carried type info before v11), so the
  app was the ONLY thing enforcing it. Now that type flows through
  (both the phone's JSON payload and the web UI's POST /api/config),
  firmware checks it directly too — replaces the old placeholder
  roleRequiresOutput() heuristic (which just matched specific
  hardcoded role NAME strings like "battery_adc", predating the real
  type system entirely).

  Reference: ESP32 technical reference manual + WeMos D1 Mini32
  pinout. Restrictions below are the common, well-documented ones —
  double check against your specific board revision before relying
  on this for anything safety-critical.
*/

#ifndef PIN_VALIDATION_H
#define PIN_VALIDATION_H

#include <Arduino.h>

struct ValidationResult {
  bool ok;
  const char* reason;
};

// GPIOs reserved for the onboard SPI flash — never expose these,
// using them will likely crash or brick the boot process.
const int RESERVED_FLASH_PINS[] = {6, 7, 8, 9, 10, 11};
const size_t RESERVED_FLASH_COUNT = 6;

// Strapping pins — used during boot to select boot mode. Usable at
// runtime but risky to assign to always-driven roles (e.g. motor
// standby held high/low at boot could prevent flashing).
const int STRAPPING_PINS[] = {0, 2, 12, 15};
const size_t STRAPPING_COUNT = 4;

// Input-only pins — no PWM, no digital output. Reject for any output
// role, but fine for ANALOG_INPUT (which is a read, not a drive).
const int INPUT_ONLY_PINS[] = {34, 35, 36, 39};
const size_t INPUT_ONLY_COUNT = 4;

// UART0 TX/RX — usable, but taking these means losing Serial debug
// output over USB. Warn rather than hard-reject, since some setups
// are fine without serial debugging post-development.
const int UART0_PINS[] = {1, 3};
const size_t UART0_COUNT = 2;

// ADC1 pins — the only ones that read reliably with WiFi active (ADC2
// shares circuitry with the radio). Matches the app's
// PinValidation.ADC1_PINS exactly.
const int ADC1_PINS[] = {32, 33, 34, 35, 36, 39};
const size_t ADC1_COUNT = 6;

inline bool isInList(int gpio, const int* list, size_t count) {
  for (size_t i = 0; i < count; i++) {
    if (list[i] == gpio) return true;
  }
  return false;
}

inline ValidationResult validateGpio(int gpio, const char* role, const char* type = "DIGITAL_OUTPUT") {
  // AUDIO_SIGNAL reinterprets "gpio" as a clip index, not a real pin —
  // see audio_signal.h. Chip-level pin rules (reserved flash,
  // strapping, etc.) don't apply at all; only clip-index bounds
  // matter, checked by audio_playClip() itself at trigger time. Bypass
  // entirely here rather than let a future 2nd/3rd clip index
  // accidentally land on a number that LOOKS like a reserved GPIO and
  // gets hard-rejected for a reason that has nothing to do with audio.
  if (strcmp(type, "AUDIO_SIGNAL") == 0) {
    if (gpio < 0 || gpio > 15) { // generous upper bound for future clip count, not a real pin range
      return { false, "clip index out of range" };
    }
    return { true, "" };
  }

  // I2C_MOTOR_DIR/I2C_MOTOR_SPEED reinterpret "gpio" as an encoded
  // channel (and, for DIR, a direction-slot bit) — see
  // i2c_motor_shield.h. Same reasoning as AUDIO_SIGNAL above: this
  // isn't a real pin at all, so chip-level GPIO rules don't apply, and
  // applying them anyway risks a channel/slot value that happens to
  // look like a reserved GPIO number getting rejected for a reason
  // that has nothing to do with I2C.
  if (strcmp(type, "I2C_MOTOR_DIR") == 0) {
    if (gpio != 0x00 && gpio != 0x01 && gpio != 0x10 && gpio != 0x11) {
      return { false, "invalid I2C motor channel/direction encoding" };
    }
    return { true, "" };
  }
  if (strcmp(type, "I2C_MOTOR_SPEED") == 0) {
    if (gpio != 0 && gpio != 1) {
      return { false, "invalid I2C motor channel" };
    }
    return { true, "" };
  }

  if (gpio < 0 || gpio > 39) {
    return { false, "gpio out of range (0-39)" };
  }

  if (isInList(gpio, RESERVED_FLASH_PINS, RESERVED_FLASH_COUNT)) {
    return { false, "reserved for onboard flash (GPIO 6-11)" };
  }

  bool isAnalogInput = strcmp(type, "ANALOG_INPUT") == 0;

  if (isAnalogInput) {
    if (!isInList(gpio, ADC1_PINS, ADC1_COUNT)) {
      return { false, "analog input needs an ADC1 pin (32/33/34/35/36/39) - other ADC pins conflict with WiFi" };
    }
    return { true, "" }; // ADC1 pins include input-only ones (34/35/36/39) - fine for a read, so skip the output check below
  }

  if (isInList(gpio, INPUT_ONLY_PINS, INPUT_ONLY_COUNT)) {
    return { false, "input-only pin, cannot drive output (GPIO 34/35/36/39)" };
  }

  if (isInList(gpio, STRAPPING_PINS, STRAPPING_COUNT)) {
    // Not a hard rejection — just something the app UI should flag
    // as "usable but risky" rather than blocking outright. Firmware
    // allows it since some valid configs legitimately need these.
    // If you want this to be a hard reject instead, change 'ok' to false.
  }

  return { true, "" };
}

// Whether two roles' stored "gpio" values genuinely collide — NOT the
// same as just comparing the raw numbers, which was a real bug found
// on real hardware: AUDIO_SIGNAL/I2C_MOTOR_DIR/I2C_MOTOR_SPEED all
// reinterpret "gpio" as something that isn't a real pin (a clip index,
// an encoded channel+direction, a plain channel), and each has its OWN
// separate value space — a clip index of 0 and an I2C motor channel of
// 0 don't represent the same physical resource at all, even though
// they're the same number. A collision is only real when both roles
// represent the SAME KIND of resource: either both are genuine GPIO-
// based types (any combination — two things can't share one real
// pin), or both are the exact same reinterpreted type (two roles both
// claiming the identical encoded meaning, e.g. two I2C_MOTOR_DIR roles
// both meaning "channel A CCW").
inline bool isRealGpioType(const String& type) {
  return type == "DIGITAL_OUTPUT" || type == "PWM_OUTPUT" || type == "SERVO" || type == "ANALOG_INPUT";
}

inline bool gpioValuesCollide(uint8_t gpioA, const String& typeA, uint8_t gpioB, const String& typeB) {
  if (gpioA != gpioB) return false;
  bool aReal = isRealGpioType(typeA);
  bool bReal = isRealGpioType(typeB);
  if (aReal && bReal) return true;              // both real pins, same number -> genuine conflict
  if (!aReal && !bReal && typeA == typeB) return true; // same reinterpreted type, same encoded value -> genuine conflict
  return false; // real vs. reinterpreted, or two DIFFERENT reinterpreted types -> never a real conflict
}

#endif

