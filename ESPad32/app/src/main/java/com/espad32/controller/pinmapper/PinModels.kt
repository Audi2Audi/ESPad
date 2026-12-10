package com.espad32.controller.pinmapper

/**
 * What kind of signal a role represents. Determines what UI makes sense
 * for it: a DIGITAL_OUTPUT can back a simple on/off button; PWM_OUTPUT
 * and SERVO need a continuous control (slider) rather than a toggle —
 * not built yet, tracked in the roadmap. AUDIO_SIGNAL and DIGITAL_INPUT
 * exist so those roles are correctly excluded from "add a button" flows.
 */
enum class RoleType {
    DIGITAL_OUTPUT,
    PWM_OUTPUT,
    SERVO,
    DIGITAL_INPUT,
    AUDIO_SIGNAL,
    // A readable analog value (0-3.3V range) — e.g. battery voltage via
    // a voltage divider. Only assignable to ADC1 pins (32/33/34/35/36/39)
    // — ADC2 pins conflict with WiFi on the ESP32 and give unreliable
    // readings whenever the radio is active, which for this app is
    // always. See PinValidation.ADC1_PINS.
    ANALOG_INPUT
}

/** A single assignable function on a device profile (e.g. "motor_dir_a"). */
data class PinRoleDef(
    val key: String,
    val label: String,
    val group: String,
    val type: RoleType = RoleType.DIGITAL_OUTPUT
)

/** Status of a physical GPIO pin on a board header. */
enum class PinStatus(val displayLabel: String) {
    AVAILABLE("Available"),
    STRAPPING("Strapping pin — usable, boot risk"),
    INPUT_ONLY("Input only — no motor/audio output"),
    UART("UART0 — losing this drops Serial debug"),
    RESERVED("Reserved for onboard flash")
}

/** One physical pin position on the board header (left or right row). */
data class BoardPin(
    val silkLabel: String,   // what's printed on the board, e.g. "26", "TX0"
    val gpio: Int?,          // null for GND/EN/VIN/3V3 non-GPIO pads
    val status: PinStatus?   // null for non-GPIO pads
)

/**
 * Describes a physical board's pin layout and restrictions — separate from
 * any particular device built on it. A board is reusable across many
 * DeviceProfiles (a WeMos D1 Mini32 might run a train today, an RC car
 * tomorrow, both sharing this same BoardDef).
 *
 * This is the seam for adding board selection later: registering a new
 * BoardDef in `Boards` is all a new supported board needs on the app side.
 * Each board's rules should stay in sync with its firmware-side
 * pin_validation equivalent, since the app only enforces this as a
 * convenience layer — firmware is the real safety net.
 */
data class BoardDef(
    val key: String,
    val displayName: String,
    val leftHeader: List<BoardPin>,
    val rightHeader: List<BoardPin>,
    // Whether this board has a camera module wired to fixed pins. Not
    // something a pin-role mapping can express — camera pins are a
    // property of the physical board itself (marked RESERVED below on
    // camera-capable boards), not something a user assigns like any
    // other function.
    val supportsCamera: Boolean = false,
    // Which pins are ADC1 (reliable with WiFi active) on THIS chip —
    // genuinely different between chip families, not just a global
    // ESP32 constant. Originally hardcoded as one global set correct
    // only for the original ESP32; that quietly meant Analog Input
    // creation on the S3/C3 boards would reject their actual valid
    // pins, since neither uses the same ADC1 numbering. Defaults to
    // the original ESP32's set for any board that doesn't override it.
    val adc1Pins: Set<Int> = setOf(32, 33, 34, 35, 36, 39),
    // Board manufacturer, used by the two-step board picker (maker menu,
    // then board menu). User-defined boards default to "Custom".
    val maker: String = "Custom",
    // Optional manufacturer pinout drawing (SVG in assets) with the pad
    // geometry needed to lay tap targets over it. Boards without one use
    // the drawn PinoutView.
    val diagram: BoardDiagram? = null,
    // Boards with a second (inner) pad row beside each header, e.g. the D1
    // Mini32 clone: leftHeader / rightHeader are then the OUTER rows and
    // these are the inner rows, same length, listed top to bottom. The
    // diagram must give innerLeftX / innerRightX.
    val leftInner: List<BoardPin> = emptyList(),
    val rightInner: List<BoardPin> = emptyList()
) {
    fun allPins(): List<BoardPin> = leftHeader + rightHeader + leftInner + rightInner
    fun findByGpio(gpio: Int): BoardPin? = allPins().find { it.gpio == gpio }
}

/**
 * A board-art SVG (just the board: no vendor labels or legend) plus its pad
 * geometry, in the SVG's own coordinates (its viewBox). Assumes two pad
 * columns with evenly spaced rows, with leftHeader / rightHeader listed top
 * to bottom, one entry per row. The app draws its own numbered pin dots and
 * function menus over the art.
 */
data class BoardDiagram(
    val asset: String,
    val width: Float,
    val height: Float,
    val leftX: Float,
    val rightX: Float,
    val firstY: Float,
    val pitch: Float,
    val credit: String,
    // True when the board's pins have physical numbers 1..N running down the
    // left header then up the right (Pico style). The pin dot then shows that
    // number and the menu pill carries the GPIO name.
    val physicalNumbers: Boolean = true,
    // True when the art is drawn with the USB end at the bottom but the
    // board's header lists run USB-end first (Pico, XIAO, Feather, Nano).
    // The view then shows the lists rotated half a turn: the left column
    // is the right list read backwards and vice versa.
    val flipped: Boolean = false,
    // Two-row boards: x of the inner pad columns (leftX / rightX are the
    // outer ones). Pads sit on art rows; the app draws two menu pills per
    // row with a short branch line from each pad.
    val innerLeftX: Float? = null,
    val innerRightX: Float? = null
)

/** A device profile: train, RC car, etc. Mirrors the firmware profile concept. */
data class DeviceProfile(
    val key: String,
    val displayName: String,
    val boardKey: String,  // which BoardDef (in Boards.ALL) this profile targets
    val roles: List<PinRoleDef>,
    val defaults: Map<String, Int>,
    val connectionIp: String? = null
)

object Boards {
    // WeMos D1 Mini32 clone (Canaduino "D1 Mini ESP32 Minikit"): two pad rows
    // per side, 10 rows, USB end at the bottom. Read from the board's own
    // silkscreen (back-of-board photo) and the seller's pinout sheet. Left /
    // right are as seen from the top; leftHeader / rightHeader are the OUTER
    // rows and leftInner / rightInner the inner rows (the inner rows are the
    // original Wemos header). VERIFY outer vs inner against your board.
    // Flash pins SD0-SD3, CMD and CLK are on the headers but unusable.
    val D1_MINI32 = BoardDef(
        key = "d1_mini32",
        maker = "WeMos / LOLIN",
        displayName = "WeMos D1 Mini32",
        leftHeader = listOf(
            x("GND"), x("NC"), BoardPin("VN", 39, PinStatus.INPUT_ONLY),
            BoardPin("35", 35, PinStatus.INPUT_ONLY), BoardPin("33", 33, PinStatus.AVAILABLE),
            BoardPin("34", 34, PinStatus.INPUT_ONLY), BoardPin("14 (TMS)", 14, PinStatus.AVAILABLE),
            x("NC"), BoardPin("SD2", 9, PinStatus.RESERVED), BoardPin("CMD", 11, PinStatus.RESERVED)
        ),
        leftInner = listOf(
            x("RST"), BoardPin("VP", 36, PinStatus.INPUT_ONLY), BoardPin("26", 26, PinStatus.AVAILABLE),
            BoardPin("18", 18, PinStatus.AVAILABLE), BoardPin("19", 19, PinStatus.AVAILABLE),
            BoardPin("23", 23, PinStatus.AVAILABLE), BoardPin("5", 5, PinStatus.AVAILABLE),
            x("3V3"), BoardPin("13 (TCK)", 13, PinStatus.AVAILABLE), BoardPin("SD3", 10, PinStatus.RESERVED)
        ),
        rightInner = listOf(
            BoardPin("TX0", 1, PinStatus.UART), BoardPin("RX0", 3, PinStatus.UART),
            BoardPin("22", 22, PinStatus.AVAILABLE), BoardPin("21", 21, PinStatus.AVAILABLE),
            BoardPin("17", 17, PinStatus.AVAILABLE), BoardPin("16", 16, PinStatus.AVAILABLE),
            x("GND"), x("VCC (5V)"), BoardPin("15 (TDO)", 15, PinStatus.STRAPPING),
            BoardPin("SD0", 7, PinStatus.RESERVED)
        ),
        rightHeader = listOf(
            x("GND"), BoardPin("27", 27, PinStatus.AVAILABLE), BoardPin("25", 25, PinStatus.AVAILABLE),
            BoardPin("32", 32, PinStatus.AVAILABLE), BoardPin("12 (TDI)", 12, PinStatus.STRAPPING),
            BoardPin("4", 4, PinStatus.AVAILABLE), BoardPin("0", 0, PinStatus.STRAPPING),
            BoardPin("2", 2, PinStatus.STRAPPING), BoardPin("SD1", 8, PinStatus.RESERVED),
            BoardPin("CLK", 6, PinStatus.RESERVED)
        ),
        diagram = BoardDiagram(
            asset = "pinouts/d1_mini32.svg",
            width = 420f, height = 1260f, leftX = 40f, rightX = 380f,
            firstY = 160f, pitch = 100f, credit = "", physicalNumbers = false,
            innerLeftX = 110f, innerRightX = 310f
        )
    )

    // Common 38-pin DOIT ESP32 DEVKIT V1 layout. Same WROOM-32 chip and
    // GPIO restrictions as the D1 Mini32, but breaks out more pins —
    // including the flash pins (6-11), which are physically present as
    // header pins on this board but still reserved/unusable.
    // NOTE: pinout varies by seller/silkscreen — verify against the
    // specific board in hand before relying on this for a real build.
    val ESP32_DEVKIT_V1 = BoardDef(
        key = "esp32_devkit_v1",
        maker = "DOIT",
        displayName = "ESP32 DevKit V1 (38-pin)",
        leftHeader = listOf(
            BoardPin("3V3", null, null),
            BoardPin("EN", null, null),
            BoardPin("VP", 36, PinStatus.INPUT_ONLY),
            BoardPin("VN", 39, PinStatus.INPUT_ONLY),
            BoardPin("34", 34, PinStatus.INPUT_ONLY),
            BoardPin("35", 35, PinStatus.INPUT_ONLY),
            BoardPin("32", 32, PinStatus.AVAILABLE),
            BoardPin("33", 33, PinStatus.AVAILABLE),
            BoardPin("25", 25, PinStatus.AVAILABLE),
            BoardPin("26", 26, PinStatus.AVAILABLE),
            BoardPin("27", 27, PinStatus.AVAILABLE),
            BoardPin("14", 14, PinStatus.AVAILABLE),
            BoardPin("12", 12, PinStatus.STRAPPING),
            BoardPin("GND", null, null),
            BoardPin("13", 13, PinStatus.AVAILABLE),
            BoardPin("D2", 9, PinStatus.RESERVED),
            BoardPin("D3", 10, PinStatus.RESERVED),
            BoardPin("CMD", 11, PinStatus.RESERVED),
            BoardPin("5V", null, null)
        ),
        rightHeader = listOf(
            BoardPin("GND", null, null),
            BoardPin("23", 23, PinStatus.AVAILABLE),
            BoardPin("22", 22, PinStatus.AVAILABLE),
            BoardPin("TX0", 1, PinStatus.UART),
            BoardPin("RX0", 3, PinStatus.UART),
            BoardPin("21", 21, PinStatus.AVAILABLE),
            BoardPin("GND", null, null),
            BoardPin("19", 19, PinStatus.AVAILABLE),
            BoardPin("18", 18, PinStatus.AVAILABLE),
            BoardPin("5", 5, PinStatus.AVAILABLE),
            BoardPin("17", 17, PinStatus.AVAILABLE),
            BoardPin("16", 16, PinStatus.AVAILABLE),
            BoardPin("4", 4, PinStatus.AVAILABLE),
            BoardPin("0", 0, PinStatus.STRAPPING),
            BoardPin("2", 2, PinStatus.STRAPPING),
            BoardPin("15", 15, PinStatus.STRAPPING),
            BoardPin("D1", 8, PinStatus.RESERVED),
            BoardPin("D0", 7, PinStatus.RESERVED),
            BoardPin("CLK", 6, PinStatus.RESERVED)
        ),
        diagram = BoardDiagram(
            asset = "pinouts/doit_esp32_devkit_v1.svg",
            width = 960f, height = 1960f, leftX = 64f, rightX = 896f,
            firstY = 60f, pitch = 100f, credit = "", physicalNumbers = false
        )
    )

    // Future boards get added here as their own BoardDef entries, e.g.:
    // val ESP32_S3_DEVKIT = BoardDef(key = "esp32_s3_devkit",
    //     maker = "Espressif", ...)
    // val ESP32_C3        = BoardDef(key = "esp32_c3", ...)

    // AI-Thinker ESP32-CAM. Unlike every other board here, most of its
    // pins aren't general-purpose at all — they're hardwired to the
    // camera module itself and marked RESERVED, the same status used
    // for the DevKit's onboard-flash pins. A camera isn't something a
    // pin role can express (there's no "assign this GPIO to be a
    // camera" — the wiring is fixed by the board), so this is handled
    // as a board-level property instead: supportsCamera = true.
    // NOTE: this board exposes very few free GPIOs beyond the camera
    // itself (most are consumed by the camera interface) — verify
    // against your specific board/schematic before relying on this.
    val ESP32_CAM_AI_THINKER = BoardDef(
        key = "esp32_cam_ai_thinker",
        maker = "AI-Thinker",
        displayName = "ESP32-CAM (AI-Thinker)",
        supportsCamera = true,
        // The real 8+8 header, camera end at the top, viewed from the camera
        // side (pin order and sides per AI-Thinker's datasheet and the Last
        // Minute Engineers pinout). Camera data pins are not on the header,
        // so they are not listed.
        leftHeader = listOf(
            x("5V"), x("GND"), g("12", 12, PinStatus.STRAPPING), g("13", 13),
            g("15", 15, PinStatus.STRAPPING), g("14", 14),
            g("2", 2, PinStatus.STRAPPING), g("4 (flash LED)", 4)
        ),
        rightHeader = listOf(
            x("3V3"), g("16", 16, PinStatus.RESERVED), g("0", 0, PinStatus.RESERVED),
            x("GND"), x("VCC"), g("U0R", 3, PinStatus.UART), g("U0T", 1, PinStatus.UART), x("GND")
        ),
        diagram = BoardDiagram(
            asset = "pinouts/esp32_cam_ai_thinker.svg",
            width = 900f, height = 1200f, leftX = 124f, rightX = 776f,
            firstY = 250f, pitch = 100f, credit = "", physicalNumbers = false
        )
    )

    // ESP32 DevKit V1, the common 30-pin version (15 pins per side, no flash
    // pins and no GPIO0 on the header). USB end at the bottom; order from the
    // published DOIT / Last Minute Engineers tables.
    val ESP32_DEVKIT_30 = BoardDef(
        key = "esp32_devkit_30pin",
        displayName = "ESP32 DevKit V1 (30-pin)",
        maker = "DOIT",
        leftHeader = listOf(
            x("EN"), g("VP", 36, PinStatus.INPUT_ONLY), g("VN", 39, PinStatus.INPUT_ONLY),
            g("34", 34, PinStatus.INPUT_ONLY), g("35", 35, PinStatus.INPUT_ONLY),
            g("32", 32), g("33", 33), g("25", 25), g("26", 26), g("27", 27), g("14", 14),
            g("12", 12, PinStatus.STRAPPING), g("13", 13), x("GND"), x("VIN")
        ),
        rightHeader = listOf(
            g("23", 23), g("22", 22), g("TX0", 1, PinStatus.UART), g("RX0", 3, PinStatus.UART),
            g("21", 21), g("19", 19), g("18", 18), g("5", 5),
            g("TX2 (17)", 17), g("RX2 (16)", 16), g("4", 4),
            g("2", 2, PinStatus.STRAPPING), g("15", 15, PinStatus.STRAPPING), x("GND"), x("3V3")
        ),
        diagram = BoardDiagram(
            asset = "pinouts/doit_esp32_devkit_30pin.svg",
            width = 1000f, height = 1725f, leftX = 124f, rightX = 876f,
            firstY = 140f, pitch = 100f, credit = "", physicalNumbers = false
        )
    )

    // Espressif's ESP32-DevKitC V4 (WROOM-32E and friends): the same 19+19
    // header as the DOIT DevKit V1, per Espressif's J2/J3 tables, so it reuses
    // that layout and art. On the WROVER-E variant GPIO16/17 are used by the
    // PSRAM and must not be assigned.
    val ESP32_DEVKITC_V4 = ESP32_DEVKIT_V1.copy(
        key = "esp32_devkitc_v4",
        displayName = "ESP32-DevKitC V4",
        maker = "Espressif"
    )

    // Freenove ESP32-WROVER board (from the Freenove 4WD Car Kit): the board
    // that ships with the kit, USB-C uploader, camera ribbon connector, 20 pins
    // per side. Header order read from the board's own labels (USB end at the
    // bottom). WROVER's PSRAM uses GPIO16/17, so those are not broken out.
    // GPIOs the OV2640 camera uses are marked RESERVED, as on the ESP32-CAM;
    // that leaves 0, 2, 12, 13, 14, 15, 32, 33 (the pins the car itself uses
    // for I2C, ultrasonic, buzzer, IR and battery). The bundled firmware has
    // no camera support for this pin map. VERIFY the three 3V3 pads on the left
    // (one label spans three pads on the photo).
    val FREENOVE_ESP32_WROVER = BoardDef(
        key = "freenove_esp32_wrover",
        displayName = "Freenove ESP32-WROVER",
        maker = "Freenove",
        leftHeader = listOf(
            x("3V3"), x("EN"), g("VP", 36, PinStatus.RESERVED), g("VN", 39, PinStatus.RESERVED),
            g("34", 34, PinStatus.RESERVED), g("35", 35, PinStatus.RESERVED),
            g("32", 32), g("33", 33),
            g("25", 25, PinStatus.RESERVED), g("26", 26, PinStatus.RESERVED), g("27", 27, PinStatus.RESERVED),
            g("14", 14), g("12", 12, PinStatus.STRAPPING), x("GND"), g("13", 13),
            x("3V3"), x("3V3"), x("3V3"), x("5V"), x("5V")
        ),
        rightHeader = listOf(
            x("GND"), g("23", 23, PinStatus.RESERVED), g("22", 22, PinStatus.RESERVED),
            g("TX", 1, PinStatus.UART), g("RX", 3, PinStatus.UART),
            g("21", 21, PinStatus.RESERVED), x("GND"),
            g("19", 19, PinStatus.RESERVED), g("18", 18, PinStatus.RESERVED), g("5", 5, PinStatus.RESERVED),
            x("GND"), x("GND"),
            g("4", 4, PinStatus.RESERVED), g("0", 0, PinStatus.STRAPPING), g("2", 2, PinStatus.STRAPPING),
            g("15", 15, PinStatus.STRAPPING),
            x("GND"), x("GND"), x("GND"), x("GND")
        ),
        diagram = BoardDiagram(
            asset = "pinouts/freenove_esp32_wrover.svg",
            width = 1000f, height = 2235f, leftX = 124f, rightX = 876f,
            firstY = 140f, pitch = 100f, credit = "", physicalNumbers = false
        )
    )

    // ESP32-S3-DevKitC-1 — newer chip, more GPIOs, native USB. S3 dev
    // boards vary more between variants (plain WROOM-1 vs octal-PSRAM
    // versions use different flash/PSRAM pin counts) than the original
    // ESP32 does, so this is a reasonable common-case layout — verify
    // against your specific board/schematic before relying on it,
    // same caveat as the other boards here.
    val ESP32_S3_DEVKIT = BoardDef(
        key = "esp32_s3_devkit",
        maker = "Espressif",
        displayName = "ESP32-S3 DevKitC-1",
        leftHeader = listOf(
            x("3V3"), x("3V3"), x("RST"),
            g("4", 4), g("5", 5), g("6", 6), g("7", 7),
            g("15", 15), g("16", 16), g("17", 17), g("18", 18),
            g("8", 8), g("3", 3, PinStatus.STRAPPING), g("46", 46, PinStatus.STRAPPING),
            g("9", 9), g("10", 10), g("11", 11), g("12", 12), g("13", 13), g("14", 14),
            x("5V"), x("GND")
        ),
        rightHeader = listOf(
            x("GND"), g("43 (TX0)", 43, PinStatus.UART), g("44 (RX0)", 44, PinStatus.UART),
            g("1", 1), g("2", 2), g("42", 42), g("41", 41), g("40", 40), g("39", 39), g("38", 38),
            g("37", 37, PinStatus.RESERVED), // often PSRAM on octal variants
            g("36", 36, PinStatus.RESERVED), // often PSRAM on octal variants
            g("35", 35, PinStatus.RESERVED), // often PSRAM on octal variants
            g("0", 0, PinStatus.STRAPPING), g("45", 45, PinStatus.STRAPPING),
            g("48", 48), g("47", 47), g("21", 21),
            g("20 (USB D+)", 20, PinStatus.STRAPPING), // native USB if used - risky to repurpose
            g("19 (USB D-)", 19, PinStatus.STRAPPING), // native USB if used - risky to repurpose
            x("GND"), x("GND")
        ),
        // S3's ADC1 is GPIO1-10, unlike the original ESP32.
        adc1Pins = setOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10),
        diagram = BoardDiagram(
            asset = "pinouts/esp32_s3_devkitc_1.svg",
            width = 1000f, height = 2260f, leftX = 64f, rightX = 936f,
            firstY = 60f, pitch = 100f, credit = "", physicalNumbers = false
        )
    )

    // ESP32-C3-DevKitM-1 — RISC-V, single core, fewer pins, cheaper.
    // Good fit for simple single-function builds. Same verify-against-
    // your-board caveat as above; C3 boards are a newer, less
    // standardized family than the original ESP32.
    val ESP32_C3_DEVKIT = BoardDef(
        key = "esp32_c3_devkit",
        maker = "Espressif",
        displayName = "ESP32-C3 DevKitM-1",
        // J1 / J3 as in Espressif's header tables. IO18/IO19 are native USB.
        leftHeader = listOf(
            x("GND"), x("3V3"), x("3V3"), g("2", 2, PinStatus.STRAPPING), g("3", 3),
            x("GND"), x("RST"), x("GND"), g("0", 0), g("1", 1), g("10", 10),
            x("GND"), x("5V"), x("5V"), x("GND")
        ),
        rightHeader = listOf(
            x("GND"), g("21 (TX0)", 21, PinStatus.UART), g("20 (RX0)", 20, PinStatus.UART), x("GND"),
            g("9", 9, PinStatus.STRAPPING), g("8", 8, PinStatus.STRAPPING), x("GND"),
            g("7", 7), g("6", 6), g("5", 5), g("4", 4), x("GND"),
            g("18 (USB D-)", 18, PinStatus.STRAPPING), g("19 (USB D+)", 19, PinStatus.STRAPPING), x("GND")
        ),
        // C3's ADC1 is GPIO0-4.
        adc1Pins = setOf(0, 1, 2, 3, 4),
        diagram = BoardDiagram(
            asset = "pinouts/esp32_c3_devkitm_1.svg",
            width = 860f, height = 1560f, leftX = 64f, rightX = 796f,
            firstY = 60f, pitch = 100f, credit = "", physicalNumbers = false
        )
    )


    // ---------------------------------------------------------------
    // Added Dec 2026: more boards. Pin lists come from each vendor's
    // published pinout (Arduino docs, Seeed wiki, Espressif dev-kit
    // guides, Raspberry Pi datasheet, WeMos wiki). Entries marked
    // VERIFY were assembled from partial sources — check against your
    // exact board revision before trusting them, same caveat as the
    // original boards. NOTE: the bundled firmware targets ESP32-family
    // chips; RP2040/RP2350 (Pico W) and ESP8266 boards are pin
    // references only until a firmware port exists.
    // ---------------------------------------------------------------
    private fun g(label: String, gpio: Int, s: PinStatus = PinStatus.AVAILABLE) = BoardPin(label, gpio, s)
    private fun x(label: String) = BoardPin(label, null, null)
    private val S3_ADC1 = setOf(1, 2, 3, 4, 5, 6, 7, 8, 9, 10)

    // Arduino Nano ESP32 (ESP32-S3). Labels are the Arduino names; the
    // GPIO numbers are the real ESP32-S3 ones (D2 = GPIO5, A0 = GPIO1...).
    // Select "by GPIO number" pin numbering in the Arduino IDE so roles
    // match these GPIOs. Lists run USB-end first: JP1 (left) D13..VIN,
    // JP2 (right) D12..D1/TX, 15 pins each, per Arduino's ABX00083 pinout.
    val ARDUINO_NANO_ESP32 = BoardDef(
        key = "arduino_nano_esp32",
        displayName = "Nano ESP32 (ESP32-S3)",
        maker = "Arduino",
        leftHeader = listOf(
            g("D13", 48), x("3V3"), g("B0", 46, PinStatus.STRAPPING),
            g("A0", 1), g("A1", 2), g("A2", 3), g("A3", 4),
            g("A4", 11), g("A5", 12), g("A6", 13), g("A7", 14),
            x("VBUS"), g("B1", 0, PinStatus.STRAPPING), x("GND"), x("VIN")
        ),
        rightHeader = listOf(
            g("D12", 47), g("D11", 38), g("D10", 21), g("D9", 18), g("D8", 17),
            g("D7", 10), g("D6", 9), g("D5", 8), g("D4", 7), g("D3", 6), g("D2", 5),
            x("GND"), x("RST"), g("D0/RX", 44, PinStatus.UART), g("D1/TX", 43, PinStatus.UART)
        ),
        adc1Pins = S3_ADC1,
        diagram = BoardDiagram(
            asset = "pinouts/arduino_nano_esp32.svg",
            width = 720f, height = 1560f, leftX = 60f, rightX = 660f,
            firstY = 60f, pitch = 100f, credit = "", physicalNumbers = false, flipped = true
        )
    )

    // Seeed XIAO ESP32-C3: labels are D0-D10, GPIO numbers differ.
    val XIAO_ESP32_C3 = BoardDef(
        key = "xiao_esp32_c3",
        displayName = "XIAO ESP32-C3",
        maker = "Seeed Studio",
        leftHeader = listOf(
            g("D0", 2, PinStatus.STRAPPING), g("D1", 3), g("D2", 4), g("D3", 5), g("D4", 6), g("D5", 7),
            g("D6/TX", 21, PinStatus.UART)
        ),
        rightHeader = listOf(
            x("5V"), x("GND"), x("3V3"),
            g("D10", 10), g("D9", 9, PinStatus.STRAPPING), g("D8", 8, PinStatus.STRAPPING),
            g("D7/RX", 20, PinStatus.UART)
        ),
        adc1Pins = setOf(0, 1, 2, 3, 4),
        diagram = BoardDiagram(
            asset = "pinouts/xiao_esp32_c3.svg",
            width = 700f, height = 840f, leftX = 60f, rightX = 640f,
            firstY = 80f, pitch = 100f, credit = "", physicalNumbers = false, flipped = true
        )
    )

    // Seeed XIAO ESP32-S3 (also the Sense variant's edge pins).
    val XIAO_ESP32_S3 = BoardDef(
        key = "xiao_esp32_s3",
        displayName = "XIAO ESP32-S3",
        maker = "Seeed Studio",
        leftHeader = listOf(
            g("D0", 1), g("D1", 2), g("D2", 3), g("D3", 4), g("D4", 5), g("D5", 6),
            g("D6/TX", 43, PinStatus.UART)
        ),
        rightHeader = listOf(
            x("5V"), x("GND"), x("3V3"),
            g("D10", 9), g("D9", 8), g("D8", 7),
            g("D7/RX", 44, PinStatus.UART)
        ),
        adc1Pins = S3_ADC1,
        diagram = BoardDiagram(
            asset = "pinouts/xiao_esp32_s3.svg",
            width = 700f, height = 840f, leftX = 60f, rightX = 640f,
            firstY = 80f, pitch = 100f, credit = "", physicalNumbers = false, flipped = true
        )
    )

    // ESP32-C6-DevKitC-1 (Wi-Fi 6). Strapping: GPIO4, 5, 8, 9, 15.
    // GPIO12/13 are native USB. GPIO16/17 are the UART0 pair.
    val ESP32_C6_DEVKIT = BoardDef(
        key = "esp32_c6_devkit",
        displayName = "ESP32-C6 DevKitC-1",
        maker = "Espressif",
        leftHeader = listOf(
            x("3V3"), x("RST"), g("4", 4, PinStatus.STRAPPING), g("5", 5, PinStatus.STRAPPING),
            g("6", 6), g("7", 7), g("0", 0), g("1", 1), g("8", 8, PinStatus.STRAPPING),
            g("10", 10), g("11", 11), g("2", 2), g("3", 3), x("5V"), x("GND"), x("NC")
        ),
        rightHeader = listOf(
            x("GND"), g("TX (16)", 16, PinStatus.UART), g("RX (17)", 17, PinStatus.UART),
            g("15", 15, PinStatus.STRAPPING), g("23", 23), g("22", 22), g("21", 21), g("20", 20),
            g("19", 19), g("18", 18), g("9", 9, PinStatus.STRAPPING), x("GND"),
            g("13 (USB D+)", 13, PinStatus.STRAPPING), g("12 (USB D-)", 12, PinStatus.STRAPPING), x("GND"), x("NC")
        ),
        adc1Pins = setOf(0, 1, 2, 3, 4, 5, 6),
        diagram = BoardDiagram(
            asset = "pinouts/esp32_c6_devkitc_1.svg",
            width = 960f, height = 1660f, leftX = 64f, rightX = 896f,
            firstY = 60f, pitch = 100f, credit = "", physicalNumbers = false
        )
    )

    // ESP32-S2-DevKitM-1. Header order and the 21+21 count match Espressif's J1/J3 tables.
    // Strapping: GPIO0, 45, 46 (46 is input-only). USB: GPIO19/20.
    val ESP32_S2_DEVKIT = BoardDef(
        key = "esp32_s2_devkit",
        displayName = "ESP32-S2 DevKitM-1",
        maker = "Espressif",
        leftHeader = listOf(
            x("3V3"), g("0", 0, PinStatus.STRAPPING), g("1", 1), g("2", 2), g("3", 3), g("4", 4),
            g("5", 5), g("6", 6), g("7", 7), g("8", 8), g("9", 9), g("10", 10), g("11", 11),
            g("12", 12), g("13", 13), g("14", 14), g("15", 15), g("16", 16), g("17", 17), x("5V"), x("GND")
        ),
        rightHeader = listOf(
            x("GND"), x("RST"), g("46", 46, PinStatus.INPUT_ONLY), g("45", 45, PinStatus.STRAPPING),
            g("44 (RX0)", 44, PinStatus.UART), g("43 (TX0)", 43, PinStatus.UART),
            g("42", 42), g("41", 41), g("40", 40), g("39", 39), g("38", 38), g("37", 37),
            g("36", 36), g("35", 35), g("34", 34), g("33", 33), g("26", 26), g("21", 21),
            g("20 (USB D+)", 20, PinStatus.STRAPPING), g("19 (USB D-)", 19, PinStatus.STRAPPING), g("18", 18)
        ),
        adc1Pins = S3_ADC1,
        diagram = BoardDiagram(
            asset = "pinouts/esp32_s2_devkitm_1.svg",
            width = 920f, height = 2160f, leftX = 64f, rightX = 856f,
            firstY = 60f, pitch = 100f, credit = "", physicalNumbers = false
        )
    )

    // Adafruit ESP32-S3 Feather. Labels are the silkscreen names; GPIOs are
    // the real S3 numbers (same Feather pin map as the ESP32-S2 Feather).
    // Lists run USB-end first: the 16-pin header (left) and 12-pin header
    // (right). VERIFY the two NC slots on the 16-pin header on your board.
    val ADAFRUIT_FEATHER_ESP32_S3 = BoardDef(
        key = "adafruit_feather_esp32_s3",
        displayName = "Feather ESP32-S3",
        maker = "Adafruit",
        leftHeader = listOf(
            x("RST"), x("3V3"), x("NC"), x("GND"),
            g("A0", 18), g("A1", 17), g("A2", 16), g("A3", 15), g("A4", 14), g("A5", 8),
            g("SCK", 36), g("MOSI", 35), g("MISO", 37),
            g("RX", 38, PinStatus.UART), g("TX", 39, PinStatus.UART), x("NC")
        ),
        rightHeader = listOf(
            x("BAT"), x("EN"), x("USB"),
            g("D13", 13), g("D12", 12), g("D11", 11), g("D10", 10), g("D9", 9),
            g("D6", 6), g("D5", 5), g("SCL", 4), g("SDA", 3)
        ),
        adc1Pins = S3_ADC1,
        diagram = BoardDiagram(
            asset = "pinouts/feather_esp32_s3.svg",
            width = 900f, height = 1820f, leftX = 64f, rightX = 836f,
            firstY = 140f, pitch = 100f, credit = "", physicalNumbers = false, flipped = true
        )
    )

    // Raspberry Pi Pico W / Pico 2 W share one 40-pin layout. GP23/24/25/29
    // drive the onboard Wi-Fi chip and are not broken out. NOTE: pin
    // reference only — no firmware port yet (RP2040/RP2350, not ESP32).
    private val PICO_LEFT = listOf(
        g("GP0", 0), g("GP1", 1), x("GND"), g("GP2", 2), g("GP3", 3), g("GP4", 4), g("GP5", 5), x("GND"),
        g("GP6", 6), g("GP7", 7), g("GP8", 8), g("GP9", 9), x("GND"), g("GP10", 10), g("GP11", 11),
        g("GP12", 12), g("GP13", 13), x("GND"), g("GP14", 14), g("GP15", 15)
    )
    private val PICO_RIGHT = listOf(
        x("VBUS"), x("VSYS"), x("GND"), x("3V3_EN"), x("3V3"), x("ADC_VREF"), g("GP28", 28), x("AGND"),
        g("GP27", 27), g("GP26", 26), x("RUN"), g("GP22", 22), x("GND"), g("GP21", 21), g("GP20", 20),
        g("GP19", 19), g("GP18", 18), x("GND"), g("GP17", 17), g("GP16", 16)
    )
    val PICO_W = BoardDef(
        key = "pico_w", displayName = "Pico W (RP2040)", maker = "Raspberry Pi",
        leftHeader = PICO_LEFT, rightHeader = PICO_RIGHT, adc1Pins = setOf(26, 27, 28),
        diagram = BoardDiagram(
            asset = "pinouts/pico_w.svg",
            width = 828f, height = 2020f, leftX = 64f, rightX = 764f,
            firstY = 60f, pitch = 100f, credit = "", flipped = true
        )
    )
    val PICO_2_W = BoardDef(
        key = "pico_2_w", displayName = "Pico 2 W (RP2350)", maker = "Raspberry Pi",
        leftHeader = PICO_LEFT, rightHeader = PICO_RIGHT, adc1Pins = setOf(26, 27, 28),
        diagram = BoardDiagram(
            asset = "pinouts/pico2w-board.svg",
            width = 159f, height = 392f,
            leftX = 15.0f, rightX = 143.93f,
            firstY = 28.17f, pitch = 18.4224f,
            credit = "Board artwork: Raspberry Pi Ltd (CC BY-SA 4.0)"
        )
    )

    // WeMos / LOLIN D1 Mini (ESP8266). Pin reference only — the bundled
    // firmware is ESP32. D0/GPIO16 has no PWM. A0 is the single 10-bit
    // analog input (0-3.2 V), modelled here as virtual GPIO 17.
    val D1_MINI_ESP8266 = BoardDef(
        key = "d1_mini_esp8266",
        displayName = "D1 Mini (ESP8266)",
        maker = "WeMos / LOLIN",
        leftHeader = listOf(
            x("RST"), g("A0", 17, PinStatus.INPUT_ONLY), g("D0", 16), g("D5", 14), g("D6", 12),
            g("D7", 13), g("D8", 15, PinStatus.STRAPPING), x("3V3")
        ),
        rightHeader = listOf(
            g("TX", 1, PinStatus.UART), g("RX", 3, PinStatus.UART), g("D1", 5), g("D2", 4),
            g("D3", 0, PinStatus.STRAPPING), g("D4", 2, PinStatus.STRAPPING), x("GND"), x("5V")
        ),
        adc1Pins = setOf(17),
        diagram = BoardDiagram(
            asset = "pinouts/d1mini-board.svg",
            width = 72.567f, height = 96.945f,
            leftX = 3.885f, rightX = 68.685f,
            firstY = 20.6f, pitch = 7.2f,
            credit = "Board artwork: Fritzing (CC BY-SA 3.0)",
            physicalNumbers = false
        )
    )

    // NodeMCU v3 / DevKit (ESP8266). Pin reference only. SD0-SD3/CMD/CLK
    // are the onboard flash lines (GPIO6-11): not usable.
    val NODEMCU_ESP8266 = BoardDef(
        key = "nodemcu_esp8266",
        displayName = "NodeMCU (ESP8266)",
        maker = "NodeMCU",
        leftHeader = listOf(
            g("A0", 17, PinStatus.INPUT_ONLY), x("RSV"), x("RSV"),
            g("SD3", 10, PinStatus.RESERVED), g("SD2", 9, PinStatus.RESERVED), g("SD1", 8, PinStatus.RESERVED),
            g("CMD", 11, PinStatus.RESERVED), g("SD0", 7, PinStatus.RESERVED), g("CLK", 6, PinStatus.RESERVED),
            x("GND"), x("3V3"), x("EN"), x("RST"), x("GND"), x("VIN")
        ),
        rightHeader = listOf(
            g("D0", 16), g("D1", 5), g("D2", 4), g("D3", 0, PinStatus.STRAPPING),
            g("D4", 2, PinStatus.STRAPPING), x("3V3"), x("GND"),
            g("D5", 14), g("D6", 12), g("D7", 13), g("D8", 15, PinStatus.STRAPPING),
            g("RX", 3, PinStatus.UART), g("TX", 1, PinStatus.UART), x("GND"), x("3V3")
        ),
        adc1Pins = setOf(17),
        diagram = BoardDiagram(
            asset = "pinouts/nodemcu-board.svg",
            width = 70.3f, height = 138.1f,
            leftX = 3.083f, rightX = 67.36f,
            firstY = 17.37f, pitch = 7.16f,
            credit = "Board artwork: Fritzing (CC BY-SA 3.0)",
            physicalNumbers = false
        )
    )

    val ALL = listOf(
        D1_MINI32, ESP32_DEVKIT_V1, ESP32_DEVKIT_30, ESP32_DEVKITC_V4, FREENOVE_ESP32_WROVER, ESP32_CAM_AI_THINKER, ESP32_S3_DEVKIT, ESP32_C3_DEVKIT,
        ESP32_C6_DEVKIT, ESP32_S2_DEVKIT,
        ARDUINO_NANO_ESP32, XIAO_ESP32_C3, XIAO_ESP32_S3, ADAFRUIT_FEATHER_ESP32_S3,
        PICO_W, PICO_2_W, D1_MINI_ESP8266, NODEMCU_ESP8266
    )

    /** Board makers in menu order; "Custom" last, only when custom boards exist. */
    val MAKER_ORDER = listOf("Espressif", "Arduino", "Seeed Studio", "Adafruit", "Raspberry Pi", "WeMos / LOLIN", "DOIT", "Freenove", "AI-Thinker", "NodeMCU")

    // Populated by BoardResolver.allBoards(context) as a side effect —
    // lets byKey() (which has no Context available, since Boards is a
    // plain object) resolve custom boards too, as long as
    // allBoards(context) has run at least once this session (which
    // every screen's board-tab-building already does). Avoids a much
    // larger refactor threading Context through every byKey() call
    // site throughout the app.
    internal val customBoardsCache = mutableListOf<BoardDef>()

    fun byKey(key: String): BoardDef = (ALL + customBoardsCache).find { it.key == key } ?: D1_MINI32

    // Which board(s) the bundled espad_default_firmware.bin ("Flash
    // Default") was actually compiled for and verified against — NOT
    // every board this app can define pin layouts for. D1 Mini32 and
    // ESP32 DevKit V1/ESP32-CAM share the same underlying chip (so the
    // binary would technically boot on those too), but its pin
    // assumptions (I2S at 26/25/22, wherever the compiled role config
    // points) reflect the D1 Mini32 specifically — conservative here
    // rather than assuming "same chip" means "same binary is fine."
    // ESP32-S3/C3 are genuinely different chip architectures the
    // binary won't even run on correctly (S3) or boot on at all (C3,
    // RISC-V) — see PIN_MAPPER_ROADMAP.md.
    val DEFAULT_FIRMWARE_SUPPORTED_BOARDS = setOf("d1_mini32")
}

// Merges built-in boards with user-defined ones (CustomBoardStorage)
// for anywhere that needs "every board that exists" — New Device's
// board picker, the Guided Setup wizard, and Pin Mapper's board-switch
// tabs within an existing profile. Also refreshes Boards.customBoardsCache
// as a side effect, so plain Boards.byKey() calls elsewhere in the same
// screen correctly resolve custom boards too.
object BoardResolver {
    fun allBoards(context: android.content.Context): List<BoardDef> {
        val custom = CustomBoardStorage(context).loadBoards().map { it.toBoardDef() }
        Boards.customBoardsCache.clear()
        Boards.customBoardsCache.addAll(custom)
        return Boards.ALL + custom
    }
}

// Profiles.TRAIN and Profiles.RC_CAR are now just fallback KEY/BOARD
// constants for code that needs a sensible default before real data has
// loaded (e.g. ActiveProfile's fallback). The actual profiles — their
// functions, defaults, everything — are seeded into CustomProfileStorage/
// CustomRoleStorage once on first run (see ProfileResolver.kt) and from
// then on are indistinguishable from any other user-created device:
// renamable, and now genuinely DELETABLE, same as their individual
// functions. See PIN_MAPPER_ROADMAP.md for why this changed.
object Profiles {
    val TRAIN = DeviceProfile(
        key = "train",
        displayName = "Train (TB6612FNG + MAX98357A)",
        boardKey = Boards.D1_MINI32.key,
        roles = emptyList(),
        defaults = emptyMap()
    )

    val RC_CAR = DeviceProfile(
        key = "rc_car",
        displayName = "RC Car",
        boardKey = Boards.D1_MINI32.key,
        roles = emptyList(),
        defaults = emptyMap()
    )
}
