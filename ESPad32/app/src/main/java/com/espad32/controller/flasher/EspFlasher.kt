package com.espad32.controller.flasher

import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.util.zip.Deflater

/** Minimal serial transport the flasher needs; implemented over a USB serial port. */
interface SerialLink {
    fun write(data: ByteArray)
    /** Returns bytes read, or 0 on timeout. */
    fun read(buf: ByteArray, timeoutMs: Int): Int
    fun setBaud(baud: Int)
    fun setDtr(on: Boolean)
    fun setRts(on: Boolean)
    /** Throw away anything already received. */
    fun purge()
}

class FlasherException(message: String) : Exception(message)

/**
 * Talks to the ESP32 ROM bootloader over serial (SLIP framed commands, the
 * same protocol esptool uses) and writes one image to flash with zlib
 * compression. ROM mode only, no stub loader, so it is slower than esptool's
 * stub path but has nothing extra to download. Classic ESP32 only for now.
 */
class EspFlasher(private val link: SerialLink, private val log: (String) -> Unit) {

    companion object {
        private const val CMD_FLASH_DEFL_BEGIN = 0x10
        private const val CMD_FLASH_DEFL_DATA = 0x11
        private const val CMD_FLASH_DEFL_END = 0x12
        private const val CMD_SYNC = 0x08
        private const val CMD_READ_REG = 0x0A
        private const val CMD_SPI_SET_PARAMS = 0x0B
        private const val CMD_SPI_ATTACH = 0x0D
        private const val CMD_CHANGE_BAUD = 0x0F
        private const val CMD_SPI_FLASH_MD5 = 0x13

        private const val BLOCK = 0x400          // ROM flash write block (1 KB)
        private const val CHIP_MAGIC_ADDR = 0x40001000
        private const val ESP32_MAGIC = 0x00F01D83L
        const val BASE_BAUD = 115200

        fun chipName(magic: Long): String = when (magic) {
            ESP32_MAGIC -> "ESP32"
            0x000007C6L -> "ESP32-S2"
            0x00000009L -> "ESP32-S3"
            0x6921506FL, 0x1B31506FL -> "ESP32-C3"
            0x2CE0806FL -> "ESP32-C6"
            0xFFF0C101L -> "ESP8266"
            else -> "unknown chip (0x${magic.toString(16)})"
        }

        /** Drops trailing 0xFF padding (merged images are padded to the full flash size). */
        fun trimTrailingFF(image: ByteArray): ByteArray {
            var end = image.size
            while (end > 0 && image[end - 1] == 0xFF.toByte()) end--
            end = (end + 3) and 3.inv()
            if (end > image.size) end = image.size
            return image.copyOf(end)
        }
    }

    private class Resp(val value: Long, val data: ByteArray)

    private val buf = ByteArray(4096)
    private var bufLen = 0
    private var bufPos = 0

    // ── Low-level framing ────────────────────────────────────────────

    private fun nextByte(deadline: Long): Int {
        while (bufPos >= bufLen) {
            if (System.currentTimeMillis() > deadline) return -1
            val n = link.read(buf, 20)
            bufLen = if (n > 0) n else 0
            bufPos = 0
        }
        return buf[bufPos++].toInt() and 0xFF
    }

    private fun readFrame(timeoutMs: Long): ByteArray? {
        val deadline = System.currentTimeMillis() + timeoutMs
        var b: Int
        do {
            b = nextByte(deadline)
            if (b < 0) return null
        } while (b != 0xC0)
        val out = ByteArrayOutputStream()
        while (true) {
            b = nextByte(deadline)
            if (b < 0) return null
            if (b == 0xC0) {
                if (out.size() > 0) return out.toByteArray()
                continue
            }
            if (b == 0xDB) {
                val e = nextByte(deadline)
                if (e < 0) return null
                out.write(if (e == 0xDD) 0xDB else if (e == 0xDC) 0xC0 else e)
            } else {
                out.write(b)
            }
        }
    }

    private fun slipEncode(p: ByteArray): ByteArray {
        val o = ByteArrayOutputStream(p.size + 16)
        o.write(0xC0)
        for (x in p) {
            when (x.toInt() and 0xFF) {
                0xC0 -> { o.write(0xDB); o.write(0xDC) }
                0xDB -> { o.write(0xDB); o.write(0xDD) }
                else -> o.write(x.toInt() and 0xFF)
            }
        }
        o.write(0xC0)
        return o.toByteArray()
    }

    private fun le32(v: Long): ByteArray = byteArrayOf(
        (v and 0xFF).toByte(), ((v shr 8) and 0xFF).toByte(),
        ((v shr 16) and 0xFF).toByte(), ((v shr 24) and 0xFF).toByte()
    )

    private fun pack(vararg words: Long): ByteArray {
        val o = ByteArrayOutputStream()
        for (w in words) o.write(le32(w))
        return o.toByteArray()
    }

    private fun checksum(data: ByteArray): Int {
        var c = 0xEF
        for (x in data) c = c xor (x.toInt() and 0xFF)
        return c
    }

    private fun command(op: Int, data: ByteArray, chk: Int = 0, timeoutMs: Long = 3000): Resp {
        val pkt = ByteArray(8 + data.size)
        pkt[0] = 0
        pkt[1] = op.toByte()
        pkt[2] = (data.size and 0xFF).toByte()
        pkt[3] = ((data.size shr 8) and 0xFF).toByte()
        pkt[4] = (chk and 0xFF).toByte()
        pkt[5] = 0; pkt[6] = 0; pkt[7] = 0
        System.arraycopy(data, 0, pkt, 8, data.size)
        link.write(slipEncode(pkt))

        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            val f = readFrame(maxOf(50L, deadline - System.currentTimeMillis())) ?: break
            if (f.size < 8) continue
            if (f[0].toInt() != 1 || (f[1].toInt() and 0xFF) != op) continue
            val size = (f[2].toInt() and 0xFF) or ((f[3].toInt() and 0xFF) shl 8)
            val value = (f[4].toLong() and 0xFF) or ((f[5].toLong() and 0xFF) shl 8) or
                ((f[6].toLong() and 0xFF) shl 16) or ((f[7].toLong() and 0xFF) shl 24)
            val end = minOf(f.size, 8 + size)
            return Resp(value, f.copyOfRange(8, end))
        }
        throw FlasherException("No response from the chip to command 0x%02X".format(op))
    }

    /** For commands whose reply is just status bytes: byte 0 = status, byte 1 = error code. */
    private fun checkStatus(name: String, r: Resp) {
        if (r.data.size >= 2 && r.data[0].toInt() != 0) {
            throw FlasherException("$name failed (error 0x%02X)".format(r.data[1].toInt() and 0xFF))
        }
    }

    // ── Reset and connect ────────────────────────────────────────────

    private fun sleep(ms: Long) = Thread.sleep(ms)

    /** DTR -> GPIO0, RTS -> EN (CP210x / CH340 dev boards). */
    private fun resetClassic() {
        link.setDtr(false)
        link.setRts(true)
        sleep(100)
        link.setDtr(true)
        link.setRts(false)
        sleep(50)
        link.setDtr(false)
    }

    /** Boards whose USB goes straight to the chip (S3, C3, C6). */
    private fun resetUsbJtag() {
        link.setRts(false); link.setDtr(false); sleep(100)
        link.setDtr(true); link.setRts(false); sleep(100)
        link.setRts(true); link.setDtr(false); link.setRts(true); sleep(100)
        link.setRts(false); link.setDtr(false)
    }

    fun hardReset() {
        link.setDtr(false)
        link.setRts(true)
        sleep(100)
        link.setRts(false)
    }

    private fun drain() {
        while (readFrame(100) != null) { /* discard extra sync replies */ }
    }

    private fun sync(attempts: Int): Boolean {
        val d = ByteArray(36)
        d[0] = 0x07; d[1] = 0x07; d[2] = 0x12; d[3] = 0x20
        for (i in 4 until 36) d[i] = 0x55
        for (i in 0 until attempts) {
            try {
                command(CMD_SYNC, d, 0, 150)
                drain()
                return true
            } catch (e: FlasherException) {
                // try again
            }
        }
        return false
    }

    /** Resets the chip into its download mode and syncs. Returns the chip name. */
    fun connect(): String {
        var connected = false
        for (attempt in 0 until 3) {
            when (attempt) {
                0 -> { log("Resetting board (auto-reset)…"); resetClassic() }
                1 -> { log("Trying native-USB reset…"); resetUsbJtag() }
                else -> log("Trying again without reset (hold BOOT if it has one)…")
            }
            link.purge()
            bufLen = 0; bufPos = 0
            if (sync(if (attempt == 2) 20 else 8)) { connected = true; break }
        }
        if (!connected) {
            throw FlasherException(
                "Couldn't reach the chip's bootloader. Hold the BOOT button while tapping Flash, " +
                "then release it once progress starts. Also check the USB cable carries data."
            )
        }
        val magic = command(CMD_READ_REG, pack(CHIP_MAGIC_ADDR.toLong())).value
        return chipName(magic)
    }

    fun isEsp32(chip: String) = chip == "ESP32"

    // ── Flashing ─────────────────────────────────────────────────────

    /**
     * Writes [rawImage] at [offset]. Trailing 0xFF padding is dropped first.
     * [progress] gets 0..100. Returns true if the on-chip MD5 matched.
     */
    fun flash(rawImage: ByteArray, offset: Long, baud: Int, flashSize: Long, progress: (Int) -> Unit): Boolean {
        val image = trimTrailingFF(rawImage)
        if (image.isEmpty()) throw FlasherException("Firmware image is empty")
        log("Image: ${image.size / 1024} KB (trimmed from ${rawImage.size / 1024} KB)")

        checkStatus("SPI attach", command(CMD_SPI_ATTACH, ByteArray(8)))
        checkStatus(
            "SPI params",
            command(CMD_SPI_SET_PARAMS, pack(0, flashSize, 0x10000, 0x1000, 0x100, 0xFFFF))
        )

        if (baud != BASE_BAUD) {
            try {
                command(CMD_CHANGE_BAUD, pack(baud.toLong(), 0))
                link.setBaud(baud)
                sleep(60)
                link.purge()
                bufLen = 0; bufPos = 0
                drain()
                log("Link speed: $baud baud")
            } catch (e: FlasherException) {
                log("Speed change refused, staying at $BASE_BAUD baud (slower)")
                link.setBaud(BASE_BAUD)
            }
        }

        val deflater = Deflater(9)
        deflater.setInput(image)
        deflater.finish()
        val comp = ByteArrayOutputStream()
        val tmp = ByteArray(65536)
        while (!deflater.finished()) {
            val n = deflater.deflate(tmp)
            comp.write(tmp, 0, n)
        }
        deflater.end()
        val packed = comp.toByteArray()
        log("Compressed to ${packed.size / 1024} KB")

        val numBlocks = (packed.size + BLOCK - 1) / BLOCK
        val eraseBlocks = (image.size + BLOCK - 1) / BLOCK
        val writeSize = eraseBlocks.toLong() * BLOCK
        val beginTimeout = maxOf(3000L, 30_000L * image.size / 1_000_000L + 3000L)
        log("Erasing flash…")
        checkStatus(
            "Flash begin",
            command(CMD_FLASH_DEFL_BEGIN, pack(writeSize, numBlocks.toLong(), BLOCK.toLong(), offset), 0, beginTimeout)
        )

        log("Writing…")
        progress(0)
        for (seq in 0 until numBlocks) {
            val start = seq * BLOCK
            val end = minOf(packed.size, start + BLOCK)
            val block = packed.copyOfRange(start, end)
            val o = ByteArrayOutputStream()
            o.write(pack(block.size.toLong(), seq.toLong(), 0, 0))
            o.write(block)
            checkStatus(
                "Flash write (block $seq)",
                command(CMD_FLASH_DEFL_DATA, o.toByteArray(), checksum(block), 6000)
            )
            progress(((seq + 1) * 100L / numBlocks).toInt())
        }

        var verified = false
        try {
            val md5Resp = command(
                CMD_SPI_FLASH_MD5,
                pack(offset, image.size.toLong(), 0, 0),
                0,
                maxOf(3000L, 8_000L * image.size / 1_000_000L + 3000L)
            )
            if (md5Resp.data.size >= 32) {
                val chipMd5 = String(md5Resp.data, 0, 32, Charsets.US_ASCII).lowercase()
                val ours = MessageDigest.getInstance("MD5").digest(image)
                    .joinToString("") { "%02x".format(it) }
                verified = chipMd5 == ours
                log(if (verified) "Verified OK (MD5 matches)" else "MD5 MISMATCH: chip=$chipMd5 expected=$ours")
            }
        } catch (e: FlasherException) {
            log("Verify skipped: ${e.message}")
        }

        try {
            command(CMD_FLASH_DEFL_END, pack(1), 0, 2000)
        } catch (e: FlasherException) {
            // the chip may already be leaving flash mode
        }
        return verified
    }
}
