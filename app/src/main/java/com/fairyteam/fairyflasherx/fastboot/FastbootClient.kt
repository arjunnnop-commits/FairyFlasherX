package com.fairyteam.fairyflasherx.fastboot

import com.fairyteam.fairyflasherx.usb.StopRequestedException
import com.fairyteam.fairyflasherx.usb.UsbLink
import java.io.IOException

class FastbootException(message: String) : IOException(message)

/** Fastboot protocol over USB: ASCII commands, INFO/OKAY/FAIL/DATA replies. */
class FastbootClient(private val link: UsbLink, private val log: (String) -> Unit) {

    private val rbuf = ByteArray(4096)
    private var cachedMaxDownload: Long = -1L

    private class Reply(val tag: String, val msg: String)

    private fun readReply(timeoutMs: Long): Reply {
        val n = link.readTransfer(rbuf, 0, rbuf.size, timeoutMs)
        if (n < 4) return Reply("", "")
        // Some bootloaders pad fastboot responses with NUL bytes; Kotlin's trim() does not strip '\u0000'.
        var end = 4
        while (end < n && rbuf[end] != 0.toByte()) end++
        return Reply(String(rbuf, 0, 4, Charsets.US_ASCII), String(rbuf, 4, end - 4, Charsets.UTF_8))
    }

    private fun sendText(cmd: String) {
        val bytes = cmd.toByteArray(Charsets.UTF_8)
        if (bytes.size > 4096) throw FastbootException("Fastboot command is too long (${bytes.size} bytes)")
        link.write(bytes, 0, bytes.size, 10_000)
    }

    private fun waitFinal(timeoutMs: Long, quiet: Boolean, sink: ((String) -> Unit)?): String {
        var deadline = System.currentTimeMillis() + timeoutMs
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) throw FastbootException("Timed out waiting for the device")
            val r = readReply(remaining)
            when (r.tag) {
                "INFO" -> {
                    if (sink != null) sink(r.msg)
                    if (!quiet) log("(bootloader) " + r.msg)
                    deadline = System.currentTimeMillis() + timeoutMs
                }
                "TEXT" -> {
                    if (!quiet) log(r.msg)
                    deadline = System.currentTimeMillis() + timeoutMs
                }
                "OKAY" -> return r.msg
                "FAIL" -> throw FastbootException(if (r.msg.isEmpty()) "FAIL" else r.msg)
                "DATA" -> return "DATA" + r.msg
                "" -> {}
                else -> throw FastbootException("Unexpected reply from device: " + r.tag + r.msg)
            }
        }
    }

    /** Sends [cmd] and returns the text that follows the final OKAY. */
    fun command(
        cmd: String,
        timeoutMs: Long = 120_000L,
        quiet: Boolean = false,
        sink: ((String) -> Unit)? = null
    ): String {
        sendText(cmd)
        return waitFinal(timeoutMs, quiet, sink)
    }

    /**
     * Called right after (re)connecting: discards stale replies and checks the device answers
     * commands again. If the bootloader is still waiting for the rest of an interrupted download it
     * will not answer, and the person has to re-enter bootloader mode.
     */
    fun resync(recover: Boolean = false) {
        link.drain()
        if (probeWithRetries()) return
        if (recover) {
            // Only after a failed transfer: the bootloader may still be waiting for the rest of a
            // download. Finish it with zeros (nothing is flashed without a "flash:" command).
            log("Device is waiting for the rest of an interrupted download - finishing it...")
            finishInterruptedDownload()
            link.drain()
            if (probeWithRetries()) return
        }
        // Do not abort here: some bootloaders (seen on Snapdragon) do not answer the probe but work
        // fine for real commands. If the device is really stuck, the actual command fails with a
        // clear error and the person can Retry.
        log("Warning: device did not answer the connection check - continuing anyway")
    }

    private fun probeWithRetries(): Boolean {
        // Qualcomm bootloaders can need a moment after USB enumeration before they answer the
        // first command, so try a few times before assuming the device is stuck.
        for (round in 0 until 3) {
            if (probe()) return true
            if (round < 2) {
                link.drain()
                try {
                    Thread.sleep(600L)
                } catch (e: InterruptedException) {
                    throw StopRequestedException()
                }
            }
        }
        return false
    }

    /**
     * True when the device answers ANY command with a valid fastboot reply. A "FAIL" (for example
     * "unknown variable" on Qualcomm/Xiaomi bootloaders that do not know getvar:version) still proves
     * the device is alive and not waiting for download data, so it must not count as "stuck".
     */
    private fun probe(): Boolean {
        for (v in PROBE_VARS) {
            try {
                sendText("getvar:$v")
                val deadline = System.currentTimeMillis() + 5_000L
                while (true) {
                    val remaining = deadline - System.currentTimeMillis()
                    if (remaining <= 0) break
                    val r = readReply(remaining)
                    when (r.tag) {
                        "OKAY", "FAIL", "DATA" -> return true
                        "INFO", "TEXT" -> {}
                        "" -> {}
                        else -> {
                            log("Connection check getvar:$v: unexpected reply " + r.tag)
                            break
                        }
                    }
                }
            } catch (e: StopRequestedException) {
                throw e
            } catch (e: IOException) {
                log("Connection check getvar:$v: " + (e.message ?: e.javaClass.simpleName))
            }
        }
        return false
    }

    private fun finishInterruptedDownload() {
        val zeros = ByteArray(256 * 1024)
        val limit = 288L * 1024 * 1024
        var sent = 0L
        try {
            while (sent < limit) {
                link.write(zeros, 0, zeros.size, 5_000)
                sent += zeros.size
                if (sent % (1L * 1024 * 1024) == 0L) {
                    try {
                        val n = link.readTransfer(rbuf, 0, rbuf.size, 250L)
                        if (n >= 4) return // OKAY (or FAIL): the device is out of the download
                    } catch (e: StopRequestedException) {
                        throw e
                    } catch (e: IOException) {
                        // no reply yet, keep sending
                    }
                }
            }
        } catch (e: StopRequestedException) {
            throw e
        } catch (e: IOException) {
            // the device does not accept data any more
        }
    }

    fun getvar(name: String): String? {
        return try {
            command("getvar:$name", 10_000L, true).trim()
        } catch (e: FastbootException) {
            null
        }
    }

    /** True when the device runs fastbootd (userspace fastboot) instead of the bootloader. */
    fun isUserspace(): Boolean = getvar("is-userspace") == "yes"

    /** True when [partition] is a logical partition inside super (only flashable from fastbootd). */
    fun isLogical(partition: String): Boolean = getvar("is-logical:$partition") == "yes"

    fun getAllVars(): List<String> {
        val lines = ArrayList<String>()
        command("getvar:all", 60_000L, true) { lines.add(it) }
        return lines
    }

    fun getMaxDownload(): Long {
        if (cachedMaxDownload > 0) return cachedMaxDownload
        val raw = getvar("max-download-size")?.trim() ?: ""
        var v = parseFastbootSize(raw)
        if (v <= 0L) v = 256L * 1024 * 1024
        if (v > 256L * 1024 * 1024) v = 256L * 1024 * 1024
        cachedMaxDownload = v
        return v
    }

    fun currentSlot(): String? {
        val s = getvar("current-slot")?.trim() ?: return null
        val t = s.removePrefix("_")
        return if (t.isEmpty()) null else t
    }

    // ------------------------------------------------------------ data transfer

    fun beginDownload(size: Long) {
        if (size <= 0L || size > 0xFFFFFFFFL) throw FastbootException("Invalid download size: $size")
        sendText("download:" + String.format(java.util.Locale.ROOT, "%08x", size))
        var deadline = System.currentTimeMillis() + 30_000L
        while (true) {
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0) throw FastbootException("Device did not accept the download")
            val r = readReply(remaining)
            when (r.tag) {
                "DATA" -> {
                    val hex = r.msg.filter { it.isDigit() || it in 'a'..'f' || it in 'A'..'F' }
                    val n = hex.toLongOrNull(16) ?: -1L
                    if (n != size) throw FastbootException("Device announced a different download size")
                    return
                }
                "INFO", "TEXT" -> {
                    log("(bootloader) " + r.msg)
                    deadline = System.currentTimeMillis() + 30_000L
                }
                "FAIL" -> throw FastbootException(if (r.msg.isEmpty()) "FAIL" else r.msg)
                "OKAY" -> throw FastbootException("Device answered OKAY instead of DATA")
                "" -> {}
                else -> throw FastbootException("Unexpected reply to download: " + r.tag + r.msg)
            }
        }
    }

    fun sendData(buf: ByteArray, off: Int, len: Int) {
        link.write(buf, off, len, 60_000)
    }

    fun endDownload() {
        waitFinal(180_000L, false, null)
    }

    // ------------------------------------------------------------ convenience

    fun reboot(target: String) {
        val cmd = when (target) {
            "" -> "reboot"
            "bootloader" -> "reboot-bootloader"
            "recovery" -> "reboot-recovery"
            "fastboot" -> "reboot-fastboot"
            else -> "reboot-$target"
        }
        try {
            command(cmd, 15_000L)
        } catch (e: FastbootException) {
            throw e
        } catch (e: IOException) {
            // the device disconnects while rebooting
        }
    }

    companion object {
        private val PROBE_VARS = listOf("version", "product", "max-download-size", "current-slot")

        /**
         * Parses `max-download-size`, which bootloaders report either as `0x...`, bare hex
         * (e.g. `08000000`, `10000000`, `c000000`), or a decimal 4 KiB-aligned byte count.
         */
        internal fun parseFastbootSize(raw: String): Long {
            val s = raw.trim()
            if (s.isEmpty()) return 0L
            if (s.startsWith("0x") || s.startsWith("0X")) {
                return s.substring(2).toLongOrNull(16) ?: 0L
            }
            if (s.startsWith("0") && s.length > 1) {
                return s.toLongOrNull(16) ?: 0L
            }
            val dec = s.toLongOrNull()
            if (dec != null && dec > 0L && dec % 4096L == 0L) return dec
            return s.toLongOrNull(16) ?: dec ?: 0L
        }
    }
}
