#ifndef AUDIO_SIGNAL_H
#define AUDIO_SIGNAL_H

/*
  audio_signal.h

  First real test of a "driver beyond simple GPIO" role type — plays a
  single embedded PCM clip over I2S to a MAX98357A. Deliberately scoped
  down from a general audio system: ONE FIXED, embedded clip (baked
  into firmware flash), not dynamically loadable sounds — that would
  need SD card support first (see PIN_MAPPER_ROADMAP.md's driver-
  abstraction entry), which is a separate, larger piece of work. This
  is specifically a test of the pattern, not the full generalized
  system.

  Uses the MODERN driver/i2s_std.h API (i2s_new_channel /
  i2s_channel_init_std_mode / i2s_channel_write) — NOT the legacy
  driver/i2s.h, which is deprecated as of Arduino-ESP32 core 3.x /
  ESP-IDF 5.1+. Confirmed against ESP-IDF's own official docs before
  writing this, not guessed — this firmware already relies on core
  3.x's simplified ledcAttach() elsewhere, so the legacy I2S driver
  was never actually an option here even though it looks simpler in
  older tutorials.

  PLACEHOLDER PINS — a real, working MAX98357A wiring example (not
  arbitrary numbers), but NOT independently verified against THIS
  Train build's actual physical wiring. Check against your real wiring
  before relying on these, same caveat as every other board-pin
  assumption in this project:
    BCLK  -> GPIO 26
    LRCLK -> GPIO 25 (also called WS / LRC)
    DIN   -> GPIO 22

  AUDIO_SIGNAL roles don't have a real "pin" the way DIGITAL_OUTPUT/
  PWM_OUTPUT/SERVO/ANALOG_INPUT do — the I2S pins above are FIXED
  firmware constants, not user-assignable via Pin Mapper or the web
  UI, for this first test. The role's stored "gpio" value is instead
  REINTERPRETED as a clip index (there's only one clip right now,
  index 0) — see the app-side Audio Signal handling for the matching
  reinterpretation there. This is a deliberate, documented shortcut to
  avoid a pin_store.h schema change for a first test — not something
  that should quietly become permanent without revisiting.

  PLACEHOLDER CLIP: WHISTLE_CLIP (see whistle_clip.h) is a synthesized
  descending tone sweep (900Hz->450Hz, 0.6s), NOT a real train whistle
  recording — purely to prove the playback mechanism works end to end.
  Swap in a real recording later by regenerating that same byte array
  from an actual WAV file.
*/

#include <Arduino.h>
#include "driver/i2s_std.h"
#include "whistle_clip.h"

const int AUDIO_BCLK_PIN = 26;
const int AUDIO_LRCLK_PIN = 25;
const int AUDIO_DIN_PIN = 22;

i2s_chan_handle_t audioTxHandle = NULL;
bool audioI2sReady = false;

inline bool audio_setup() {
  i2s_chan_config_t chanCfg = I2S_CHANNEL_DEFAULT_CONFIG(I2S_NUM_0, I2S_ROLE_MASTER);
  if (i2s_new_channel(&chanCfg, &audioTxHandle, NULL) != ESP_OK) { // NULL rx handle - TX only, no mic input needed
    Serial.println("[Audio] i2s_new_channel failed.");
    return false;
  }

  i2s_std_config_t stdCfg = {
    .clk_cfg = I2S_STD_CLK_DEFAULT_CONFIG(WHISTLE_SAMPLE_RATE),
    .slot_cfg = I2S_STD_PHILIPS_SLOT_DEFAULT_CONFIG(I2S_DATA_BIT_WIDTH_16BIT, I2S_SLOT_MODE_MONO),
    .gpio_cfg = {
      .mclk = I2S_GPIO_UNUSED,
      .bclk = (gpio_num_t)AUDIO_BCLK_PIN,
      .ws   = (gpio_num_t)AUDIO_LRCLK_PIN,
      .dout = (gpio_num_t)AUDIO_DIN_PIN,
      .din  = I2S_GPIO_UNUSED,
      .invert_flags = {
        .mclk_inv = false,
        .bclk_inv = false,
        .ws_inv = false,
      },
    },
  };

  if (i2s_channel_init_std_mode(audioTxHandle, &stdCfg) != ESP_OK) {
    Serial.println("[Audio] i2s_channel_init_std_mode failed.");
    return false;
  }
  if (i2s_channel_enable(audioTxHandle) != ESP_OK) {
    Serial.println("[Audio] i2s_channel_enable failed.");
    return false;
  }

  audioI2sReady = true;
  Serial.println("[Audio] I2S ready (BCLK=26, LRCLK=25, DIN=22 - verify against your wiring).");
  return true;
}

// Blocking — plays the whole clip before returning (~0.6s for the
// current placeholder clip). A non-blocking/background version that
// streams across multiple loop() iterations would be a nice follow-up
// but isn't needed to prove the mechanism works.
inline bool audio_playClip(int clipIndex) {
  if (!audioI2sReady) return false;
  if (clipIndex != 0) return false; // only one clip exists right now

  const size_t CHUNK_SIZE = 512;
  size_t offset = 0;
  size_t bytesWritten = 0;

  // WHISTLE_CLIP is PROGMEM, but on ESP32 (unlike AVR) PROGMEM data is
  // directly memory-mapped and readable like normal RAM — no special
  // pgm_read_byte()-style accessor needed here.
  while (offset < WHISTLE_CLIP_LEN) {
    size_t toWrite = min(CHUNK_SIZE, (size_t)(WHISTLE_CLIP_LEN - offset));
    esp_err_t err = i2s_channel_write(audioTxHandle, WHISTLE_CLIP + offset, toWrite, &bytesWritten, portMAX_DELAY);
    if (err != ESP_OK) {
      Serial.println("[Audio] i2s_channel_write failed mid-clip.");
      return false;
    }
    offset += bytesWritten;
  }
  return true;
}

#endif
