package com.espad32.controller.flasher

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Typeface
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.espad32.controller.UiStyle
import com.espad32.controller.roundedBg
import com.hoho.android.usbserial.driver.UsbSerialDriver
import com.hoho.android.usbserial.driver.UsbSerialPort
import com.hoho.android.usbserial.driver.UsbSerialProber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** USB serial transport for [EspFlasher], backed by usb-serial-for-android. */
class UsbSerialLink(private val port: UsbSerialPort) : SerialLink {
    override fun write(data: ByteArray) { port.write(data, 3000) }
    override fun read(buf: ByteArray, timeoutMs: Int): Int = port.read(buf, timeoutMs)
    override fun setBaud(baud: Int) {
        port.setParameters(baud, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
    }
    override fun setDtr(on: Boolean) { port.setDTR(on) }
    override fun setRts(on: Boolean) { port.setRTS(on) }
    override fun purge() {
        try { port.purgeHwBuffers(true, true) } catch (e: Exception) { /* not supported on every chip */ }
        val tmp = ByteArray(512)
        var n: Int
        do { n = try { port.read(tmp, 10) } catch (e: Exception) { 0 } } while (n > 0)
    }
}

/**
 * First-install screen: flashes the bundled firmware onto an ESP32 plugged
 * into the phone with a USB-OTG cable, then (optionally) sends the home
 * WiFi credentials over the same cable so the board joins the network.
 */
class FlasherActivity : AppCompatActivity() {

    companion object {
        private const val ACTION_USB_PERMISSION = "com.esepad.app.USB_PERMISSION"
        private const val ASSET_NAME = "espad_firmware_esp32_merged.bin"
        private const val FLASH_BAUD = 460800
        private const val FLASH_SIZE = 0x400000L // 4 MB, matches partitions.csv
    }

    private lateinit var usbManager: UsbManager
    private lateinit var tvUsb: TextView
    private lateinit var tvFirmware: TextView
    private lateinit var tvStatus: TextView
    private lateinit var tvLog: TextView
    private lateinit var logScroll: ScrollView
    private lateinit var progress: ProgressBar
    private lateinit var etSsid: EditText
    private lateinit var etPass: EditText
    private lateinit var btnFlash: Button
    private lateinit var btnWifi: Button

    private var busy = false
    private var pendingAction: (() -> Unit)? = null

    private val permissionReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (intent.action != ACTION_USB_PERMISSION) return
            val granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
            val action = pendingAction
            pendingAction = null
            if (granted && action != null) action()
            else setStatus("USB permission was declined.", UiStyle.WARN)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        usbManager = getSystemService(Context.USB_SERVICE) as UsbManager
        buildUi()
        ContextCompat.registerReceiver(
            this, permissionReceiver, IntentFilter(ACTION_USB_PERMISSION),
            ContextCompat.RECEIVER_NOT_EXPORTED
        )
    }

    override fun onResume() {
        super.onResume()
        refreshDevice()
        refreshFirmwareInfo()
    }

    override fun onDestroy() {
        try { unregisterReceiver(permissionReceiver) } catch (e: Exception) { }
        super.onDestroy()
    }

    // ── UI ────────────────────────────────────────────────────────────

    private fun dp(v: Float) = UiStyle.dp(this, v)

    private fun label(text: String, size: Float = 13f, color: Int = UiStyle.TEXT, bold: Boolean = false) =
        TextView(this).apply {
            this.text = text; textSize = size; setTextColor(color)
            if (bold) setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8f) }
        }

    private fun button(text: String, filled: Boolean) = Button(this).apply {
        this.text = text; textSize = 15f; isAllCaps = false
        setTextColor(if (filled) UiStyle.ON_ACCENT else UiStyle.TEXT)
        UiStyle.pill(this, filled = filled)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(56f)
        ).apply { topMargin = dp(6f); bottomMargin = dp(6f) }
    }

    private fun field(hint: String, password: Boolean) = EditText(this).apply {
        this.hint = hint; textSize = 15f
        setTextColor(UiStyle.TEXT); setHintTextColor(UiStyle.MUTED)
        setPadding(dp(16f), dp(10f), dp(16f), dp(10f))
        roundedBg(UiStyle.SURFACE, 16f)
        isSingleLine = true
        inputType = if (password) InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
                    else InputType.TYPE_CLASS_TEXT
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, dp(52f)
        ).apply { bottomMargin = dp(8f) }
    }

    private fun buildUi() {
        window.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(UiStyle.BG))
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18f), dp(18f), dp(18f), dp(24f))
        }

        root.addView(label("Install firmware over USB", 22f, UiStyle.TEXT, bold = true))
        root.addView(label(
            "For a brand-new board, or one that doesn't respond over WiFi. Plug the board into " +
            "your phone with a USB-OTG adapter and tap Flash.", 13f, UiStyle.MUTED
        ))

        tvUsb = label("", 14f, UiStyle.LABEL)
        tvFirmware = label("", 13f, UiStyle.MUTED)
        root.addView(tvUsb)
        root.addView(tvFirmware)

        btnFlash = button("⚡  Flash ESePAD firmware", filled = true)
        root.addView(btnFlash)

        progress = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(UiStyle.ACCENT)
            visibility = View.INVISIBLE
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(14f)
            ).apply { topMargin = dp(4f); bottomMargin = dp(8f) }
        }
        root.addView(progress)

        tvStatus = label("Ready.", 14f, UiStyle.TEXT)
        root.addView(tvStatus)

        root.addView(label("HOME WIFI (optional)", 12f, UiStyle.LABEL, bold = true).apply {
            (layoutParams as LinearLayout.LayoutParams).topMargin = dp(14f)
        })
        root.addView(label(
            "Fill these in and the board joins your WiFi right after flashing, so there's nothing " +
            "else to set up. You can also use this on its own on a board that's already flashed.",
            12f, UiStyle.MUTED
        ))
        etSsid = field("WiFi name", false)
        etPass = field("WiFi password", true)
        root.addView(etSsid)
        root.addView(etPass)
        btnWifi = button("📶  Send WiFi to board", filled = false)
        root.addView(btnWifi)

        tvLog = TextView(this).apply {
            textSize = 11f; typeface = Typeface.MONOSPACE
            setTextColor(UiStyle.MUTED)
            setPadding(dp(12f), dp(10f), dp(12f), dp(10f))
        }
        logScroll = ScrollView(this).apply {
            roundedBg(UiStyle.LOG_BG, 16f)
            addView(tvLog)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(180f)
            ).apply { topMargin = dp(10f) }
        }
        root.addView(logScroll)

        val back = button("Back", filled = false)
        back.setOnClickListener { finish() }
        root.addView(back)

        setContentView(ScrollView(this).apply { addView(root) })

        UiStyle.fitSystemBars(this)
        btnFlash.setOnClickListener { startFlash() }
        btnWifi.setOnClickListener { startWifiOnly() }
    }

    private fun runUi(block: () -> Unit) { runOnUiThread { block() } }

    private fun setStatus(text: String, color: Int = UiStyle.TEXT) = runUi {
        tvStatus.text = text; tvStatus.setTextColor(color)
    }

    private fun appendLog(line: String) = runUi {
        tvLog.append(line + "\n")
        logScroll.post { logScroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun setBusy(b: Boolean) = runUi {
        busy = b
        btnFlash.isEnabled = !b
        btnWifi.isEnabled = !b
        btnFlash.alpha = if (b) 0.5f else 1f
        btnWifi.alpha = if (b) 0.5f else 1f
        progress.visibility = if (b) View.VISIBLE else View.INVISIBLE
        if (b) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    // ── Device and firmware discovery ─────────────────────────────────

    private fun findDriver(): UsbSerialDriver? =
        UsbSerialProber.getDefaultProber().findAllDrivers(usbManager).firstOrNull()

    private fun refreshDevice() {
        val d = findDriver()
        if (d == null) {
            tvUsb.text = "No USB board found. Plug the board in with a USB-OTG adapter."
            tvUsb.setTextColor(UiStyle.WARN)
        } else {
            val chip = d.javaClass.simpleName.removeSuffix("SerialDriver")
            tvUsb.text = "USB board found: $chip (%04X:%04X)".format(d.device.vendorId, d.device.productId)
            tvUsb.setTextColor(UiStyle.ACCENT)
        }
    }

    private fun refreshFirmwareInfo() {
        try {
            val size = assets.openFd(ASSET_NAME).use { it.length }
            tvFirmware.text = "Bundled firmware: ESP32 build, ${size / 1024} KB image (D1 Mini32 verified)."
            tvFirmware.setTextColor(UiStyle.MUTED)
        } catch (e: Exception) {
            try {
                val size = assets.open(ASSET_NAME).use { it.available() }
                tvFirmware.text = "Bundled firmware: ESP32 build, ${size / 1024} KB image (D1 Mini32 verified)."
                tvFirmware.setTextColor(UiStyle.MUTED)
            } catch (e2: Exception) {
                tvFirmware.text = "This app build doesn't include the USB firmware image ($ASSET_NAME)."
                tvFirmware.setTextColor(UiStyle.WARN)
            }
        }
    }

    // ── Permission ────────────────────────────────────────────────────

    private fun withPermission(driver: UsbSerialDriver, action: () -> Unit) {
        val device: UsbDevice = driver.device
        if (usbManager.hasPermission(device)) { action(); return }
        pendingAction = action
        val flags = if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        val pi = PendingIntent.getBroadcast(
            this, 0, Intent(ACTION_USB_PERMISSION).setPackage(packageName), flags
        )
        setStatus("Approve the USB access prompt…")
        usbManager.requestPermission(device, pi)
    }

    /** Opens the first USB serial port, runs [block], and always closes it. */
    private fun <T> usePort(driver: UsbSerialDriver, block: (UsbSerialPort) -> T): T {
        val connection = usbManager.openDevice(driver.device)
            ?: throw FlasherException("Couldn't open the USB device (permission?)")
        val port = driver.ports[0]
        try {
            port.open(connection)
            port.setParameters(EspFlasher.BASE_BAUD, 8, UsbSerialPort.STOPBITS_1, UsbSerialPort.PARITY_NONE)
            try { port.setDTR(false); port.setRTS(false) } catch (e: Exception) { }
            return block(port)
        } finally {
            try { port.close() } catch (e: Exception) { }
        }
    }

    // ── Flash ─────────────────────────────────────────────────────────

    private fun startFlash() {
        if (busy) return
        val driver = findDriver()
        if (driver == null) {
            setStatus("No USB board found. Plug it in with a USB-OTG adapter.", UiStyle.WARN)
            return
        }
        val ssid = etSsid.text.toString()
        val pass = etPass.text.toString()
        if (ssid.contains('#')) {
            setStatus("The WiFi name can't contain a # character.", UiStyle.WARN)
            return
        }
        withPermission(driver) { doFlash(driver, ssid, pass) }
    }

    private fun doFlash(driver: UsbSerialDriver, ssid: String, pass: String) {
        setBusy(true)
        tvLog.text = ""
        setStatus("Connecting…")
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val image = try {
                    assets.open(ASSET_NAME).use { it.readBytes() }
                } catch (e: Exception) {
                    throw FlasherException("Firmware image missing from this app build ($ASSET_NAME).")
                }

                usePort(driver) { port ->
                    val link = UsbSerialLink(port)
                    val flasher = EspFlasher(link) { appendLog(it) }
                    val chip = flasher.connect()
                    appendLog("Chip: $chip")
                    if (!flasher.isEsp32(chip)) {
                        throw FlasherException(
                            "This is an $chip. The bundled firmware is for the classic ESP32 only."
                        )
                    }
                    setStatus("Flashing… keep the cable connected.")
                    val verified = flasher.flash(image, 0, FLASH_BAUD, FLASH_SIZE) { pct ->
                        runUi { progress.progress = pct }
                    }
                    link.setBaud(EspFlasher.BASE_BAUD)
                    flasher.hardReset()
                    appendLog("Board restarted.")
                    if (!verified) appendLog("Note: couldn't confirm the write with MD5.")
                }

                if (ssid.isNotEmpty()) {
                    setStatus("Flashed. Waiting for the board to start…")
                    delay(3000)
                    sendWifi(driver, ssid, pass, resetFirst = false)
                } else {
                    setStatus(
                        "✓ Firmware installed. The board's WiFi is called ESePAD (password ESePAD1234).",
                        UiStyle.ACCENT
                    )
                }
            } catch (e: Exception) {
                appendLog("ERROR: ${e.message}")
                setStatus("✗ ${e.message}", UiStyle.WARN)
            } finally {
                setBusy(false)
                refreshDevice()
            }
        }
    }

    // ── WiFi credentials over serial ──────────────────────────────────

    private fun startWifiOnly() {
        if (busy) return
        val ssid = etSsid.text.toString()
        val pass = etPass.text.toString()
        if (ssid.isEmpty()) { setStatus("Enter the WiFi name first.", UiStyle.WARN); return }
        if (ssid.contains('#')) { setStatus("The WiFi name can't contain a # character.", UiStyle.WARN); return }
        val driver = findDriver()
        if (driver == null) {
            setStatus("No USB board found. Plug it in with a USB-OTG adapter.", UiStyle.WARN)
            return
        }
        withPermission(driver) {
            setBusy(true)
            tvLog.text = ""
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    sendWifi(driver, ssid, pass, resetFirst = true)
                } catch (e: Exception) {
                    appendLog("ERROR: ${e.message}")
                    setStatus("✗ ${e.message}", UiStyle.WARN)
                } finally {
                    setBusy(false)
                    refreshDevice()
                }
            }
        }
    }

    /** Sends CMD_WIFI_STA over the serial line and waits for the board's answer. */
    private suspend fun sendWifi(driver: UsbSerialDriver, ssid: String, pass: String, resetFirst: Boolean) {
        withContext(Dispatchers.IO) {
            setStatus("Sending WiFi details to the board…")
            usePort(driver) { port ->
                val link = UsbSerialLink(port)
                if (resetFirst) {
                    EspFlasher(link) { appendLog(it) }.hardReset()
                    Thread.sleep(3000)
                }
                link.purge()
                val cmd = "CMD_WIFI_STA#$ssid#$pass\n".toByteArray()
                link.write(cmd)
                appendLog("Sent WiFi details, waiting for the board…")

                val text = StringBuilder()
                val buf = ByteArray(512)
                val deadline = System.currentTimeMillis() + 30_000
                var resent = false
                val sentAt = System.currentTimeMillis()
                while (System.currentTimeMillis() < deadline) {
                    val n = link.read(buf, 200)
                    if (n > 0) text.append(String(buf, 0, n, Charsets.UTF_8))
                    val s = text.toString()
                    val ok = Regex("CMD_WIFI_OK#([0-9.]+)").find(s)
                    if (ok != null) {
                        val ip = ok.groupValues[1]
                        getSharedPreferences("ESPad32Prefs", MODE_PRIVATE).edit().putString("ip", ip).apply()
                        appendLog("Board joined the network at $ip")
                        setStatus("✓ Board is on your WiFi at $ip. The app will use this address.", UiStyle.ACCENT)
                        return@usePort
                    }
                    if (s.contains("CMD_WIFI_FAIL#")) {
                        throw FlasherException("The board couldn't join that network. Check the name and password.")
                    }
                    // The board may still have been booting when the first line arrived.
                    if (!resent && !s.contains("CMD_WIFI_TRYING#") && System.currentTimeMillis() - sentAt > 5000) {
                        resent = true
                        link.write(cmd)
                        appendLog("No answer yet, sending again…")
                    }
                }
                throw FlasherException("No answer from the board. Try again, or set WiFi in the app's Settings.")
            }
        }
    }
}
