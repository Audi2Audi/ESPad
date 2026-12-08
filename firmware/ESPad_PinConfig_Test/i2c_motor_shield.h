#ifndef I2C_MOTOR_SHIELD_H
#define I2C_MOTOR_SHIELD_H

/*
  i2c_motor_shield.h

  Driver for the WeMos-protocol I2C motor shield (TB6612FNG + an
  onboard microcontroller that does the actual driving — confirmed
  from the CANADUINO/Universal-Solder packaging photo this is a clone/
  rebrand of the genuine WeMos D1 Mini Motor Shield, not a plain
  direct-GPIO TB6612FNG breakout). This is a genuinely different kind
  of peripheral than anything else in this firmware — the shield's
  own onboard microcontroller (an STM32F030, per public teardowns)
  receives commands over I2C and handles the actual TB6612FNG signals
  itself; there's no way to reach AIN1/AIN2/PWMA directly from other
  ESP32 GPIOs at all, unlike the plain breakout used elsewhere in this
  project.

  PROTOCOL — confirmed directly from WeMos's own official library
  source (github.com/wemos/WEMOS_Motor_Shield_Arduino_Library,
  WEMOS_Motor.cpp/.h), not guessed or reverse-engineered:

    Set motor (4 bytes):
      byte0 = channel | 0x10        (channel: 0 = Motor A, 1 = Motor B)
      byte1 = direction             (0 SHORT_BRAKE, 1 CCW, 2 CW, 3 STOP, 4 STANDBY)
      byte2 = (speedScaled >> 8)    (speedScaled = speedPercent * 100, 0.00-100.00% -> 0-10000, clamped)
      byte3 = speedScaled & 0xFF

    Set PWM frequency (4 bytes, optional — sent once at setup here):
      byte0 = (freq >> 16) & 0x0F
      byte1 = (freq >> 16) & 0xFF
      byte2 = (freq >> 8) & 0xFF
      byte3 = freq & 0xFF

  Default I2C address 0x30. Fixed I2C pins on the D1 Mini for this
  shield — D1 (GPIO5) = SCL, D2 (GPIO4) = SDA — these are fixed by the
  shield's own physical stacking design, not user-configurable, so
  they're firmware constants here rather than assignable roles, same
  reasoning as audio_signal.h's fixed I2S pins.

  KNOWN RISK, worth carrying forward rather than discovering the hard
  way: the ORIGINAL WeMos factory firmware on this class of shield has
  a well-documented bug where the I2C bus can hard-lock, requiring a
  full power cycle to recover — this isn't something our ESP32-side
  code can fix, since the bug lives in the shield's OWN onboard
  microcontroller's firmware. If this turns out to be unreliable in
  practice, the community rewrite (github.com/pbugalski/wemos_motor_shield)
  is a known fix, but reflashing the shield's own STM32F030 is a
  separate project (needs its own UART/bootloader access), not
  something this firmware can do for you.
*/

#include <Arduino.h>
#include <Wire.h>

const uint8_t I2C_MOTOR_ADDRESS = 0x30;
const int I2C_MOTOR_SDA_PIN = 4;  // D2
const int I2C_MOTOR_SCL_PIN = 5;  // D1

const uint8_t I2C_MOTOR_CHANNEL_A = 0;
const uint8_t I2C_MOTOR_CHANNEL_B = 1;

const uint8_t I2C_MOTOR_DIR_SHORT_BRAKE = 0;
const uint8_t I2C_MOTOR_DIR_CCW = 1;
const uint8_t I2C_MOTOR_DIR_CW = 2;
const uint8_t I2C_MOTOR_DIR_STOP = 3;
const uint8_t I2C_MOTOR_DIR_STANDBY = 4;

inline void i2cMotor_setup() {
  Wire.begin(I2C_MOTOR_SDA_PIN, I2C_MOTOR_SCL_PIN);
  // Sets a reasonable default PWM frequency once at boot — 1kHz is a
  // safe, commonly-used value for small DC motors, well below the
  // shield's stated 100kHz ceiling. Sent as its own I2C transaction,
  // matching the reference library's setfreq() exactly.
  uint32_t freq = 1000;
  Wire.beginTransmission(I2C_MOTOR_ADDRESS);
  Wire.write(((uint8_t)(freq >> 16)) & (uint8_t)0x0F);
  Wire.write((uint8_t)(freq >> 16));
  Wire.write((uint8_t)(freq >> 8));
  Wire.write((uint8_t)freq);
  Wire.endTransmission();
  delay(100); // matches the reference library's own post-write delay
}

// direction: one of I2C_MOTOR_DIR_* above.
// speedPercent: 0.0-100.0 — clamped to the shield's own max internally.
inline bool i2cMotor_setMotor(uint8_t channel, uint8_t direction, float speedPercent) {
  uint16_t speedScaled = (uint16_t)(speedPercent * 100.0f);
  if (speedScaled > 10000) speedScaled = 10000;

  Wire.beginTransmission(I2C_MOTOR_ADDRESS);
  Wire.write(channel | (uint8_t)0x10);
  Wire.write(direction);
  Wire.write((uint8_t)(speedScaled >> 8));
  Wire.write((uint8_t)speedScaled);
  uint8_t result = Wire.endTransmission();
  delay(5); // small settle delay, shorter than setup's since this runs far more often

  return result == 0; // 0 = success, matches Wire's own convention
}

// The shield's protocol needs direction AND speed sent TOGETHER in one
// write — genuinely different from our normal SET/SETV model, where a
// direction toggle and a PWM value are two completely independent
// commands. Rather than invent a new combined command verb (which
// would need real app-side changes to send), this tracks per-channel
// state firmware-side and recomputes+resends the full combined
// command whenever EITHER the direction roles or the speed role
// changes — meaning the app can keep sending plain SET/SETV exactly
// as it already does for any other role, with no changes needed there
// (a real app-side "channel picker" UI for creating these roles in
// the first place is still separate follow-up work — this only
// covers what happens once they exist).
struct I2cMotorChannelState {
  bool ccwOn = false;
  bool cwOn = false;
  float speedPercent = 0.0f;
};
I2cMotorChannelState i2cMotorState[2]; // index 0 = channel A, index 1 = channel B

// Returns whether the I2C write actually succeeded — previously this
// was void and the result of i2cMotor_setMotor() was silently
// discarded, meaning a failed I2C transmission (nothing at the
// address, bus locked up, wiring issue) and a genuinely successful one
// looked identical to every caller — "OK" either way, with zero
// diagnostic signal when something was actually wrong. Found and fixed
// while troubleshooting a real "no voltage on the output" report on
// hardware, where this turned out to be exactly the missing piece of
// information needed to narrow down the actual cause.
inline bool i2cMotor_recomputeAndSend(uint8_t channel) {
  if (channel > 1) return false;
  I2cMotorChannelState& st = i2cMotorState[channel];
  uint8_t dir;
  // Both-on is a contradiction a well-behaved pair of toggles
  // shouldn't produce, but STOP is the safe default if it somehow
  // happens, rather than guessing which one "wins."
  if (st.ccwOn && !st.cwOn) dir = I2C_MOTOR_DIR_CCW;
  else if (st.cwOn && !st.ccwOn) dir = I2C_MOTOR_DIR_CW;
  else dir = I2C_MOTOR_DIR_STOP;
  return i2cMotor_setMotor(channel, dir, st.speedPercent);
}

// "gpio" reinterpretation for I2C_MOTOR_DIR roles — there's no real
// pin here at all, same shortcut precedent as audio_signal.h's clip
// index. Packed as (channel << 4) | directionSlot: directionSlot 0
// means "this role being ON means CCW," 1 means "this role being ON
// means CW." Two roles per physical motor channel, matching the
// existing two-toggle Bidirectional Drive model exactly so nothing
// upstream of this needs to change.
inline bool i2cMotor_handleDirSet(uint8_t encodedGpio, bool on) {
  uint8_t channel = (encodedGpio >> 4) & 0x0F;
  uint8_t directionSlot = encodedGpio & 0x0F;
  if (channel > 1) return false;
  if (directionSlot == 0) i2cMotorState[channel].ccwOn = on;
  else i2cMotorState[channel].cwOn = on;
  return i2cMotor_recomputeAndSend(channel);
}

// "gpio" reinterpretation for I2C_MOTOR_SPEED roles — just the
// channel (0 or 1), no direction bit needed.
inline bool i2cMotor_handleSpeedSet(uint8_t encodedGpio, int value0to255) {
  uint8_t channel = encodedGpio & 0x0F;
  if (channel > 1) return false;
  i2cMotorState[channel].speedPercent = (value0to255 / 255.0f) * 100.0f;
  return i2cMotor_recomputeAndSend(channel);
}

// Scans every possible 7-bit I2C address (1-127) and returns which
// ones actually ACK — the single most definitive answer to "is
// anything on this bus responding at all, and at what address,"
// rather than continuing to guess between wiring/power/jumper/address
// as separate individual theories. Returns a comma-separated string of
// hex addresses found (e.g. "0x30, 0x3C"), or an explicit "none found"
// string, not just a boolean, since a completely silent bus is itself
// diagnostic information distinct from a wrong-address one.
inline String i2cMotor_scanBus() {
  String found = "";
  int count = 0;
  for (uint8_t addr = 1; addr < 127; addr++) {
    Wire.beginTransmission(addr);
    uint8_t result = Wire.endTransmission();
    if (result == 0) {
      if (count > 0) found += ", ";
      char buf[8];
      snprintf(buf, sizeof(buf), "0x%02X", addr);
      found += buf;
      count++;
    }
  }
  if (count == 0) {
    return "none found — nothing on the I2C bus is responding at all (check wiring/seating/power, not just the expected device's address)";
  }
  return found;
}

#endif
