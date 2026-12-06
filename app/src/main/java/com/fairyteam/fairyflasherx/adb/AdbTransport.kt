package com.fairyteam.fairyflasherx.adb

import com.fairyteam.fairyflasherx.usb.UsbLink
import java.io.Closeable

/** Byte-stream transport underneath [AdbConnection] over USB OTG. */
interface AdbTransport : Closeable {
    fun write(buf: ByteArray, off: Int, len: Int, timeoutMs: Int = 30000)
    fun readFully(buf: ByteArray, len: Int, totalTimeoutMs: Long)
    fun drain()
}

class UsbAdbTransport(private val link: UsbLink) : AdbTransport {
    override fun write(buf: ByteArray, off: Int, len: Int, timeoutMs: Int) {
        link.write(buf, off, len, timeoutMs)
    }

    override fun readFully(buf: ByteArray, len: Int, totalTimeoutMs: Long) {
        link.readFully(buf, len, totalTimeoutMs)
    }

    override fun drain() {
        link.drain()
    }

    override fun close() {
        link.close()
    }
}
