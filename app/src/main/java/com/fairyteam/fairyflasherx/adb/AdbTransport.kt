package com.fairyteam.fairyflasherx.adb

import com.fairyteam.fairyflasherx.usb.CancelToken
import com.fairyteam.fairyflasherx.usb.UsbLink
import java.io.Closeable
import java.io.EOFException
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** Byte-stream transport underneath [AdbConnection] (USB OTG or Wireless TCP). */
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

/** TCP socket transport for Wireless ADB (`adb connect IP:Port`, e.g. after `adb tcpip 5555`). */
class TcpAdbTransport(
    private val host: String,
    private val port: Int,
    private val cancel: CancelToken
) : AdbTransport {

    private var socket: Socket? = null

    fun open(connectTimeoutMs: Int = 10_000) {
        cancel.check()
        val s = Socket()
        try {
            s.tcpNoDelay = true
            s.connect(InetSocketAddress(host, port), connectTimeoutMs)
            s.soTimeout = 1000
            socket = s
        } catch (t: Throwable) {
            try { s.close() } catch (_: Exception) {}
            throw IOException("Cannot connect to Wireless ADB at $host:$port (${t.message ?: t.javaClass.simpleName})", t)
        }
    }

    override fun write(buf: ByteArray, off: Int, len: Int, timeoutMs: Int) {
        val s = socket ?: throw IOException("Wireless ADB connection is closed")
        cancel.check()
        val os = s.getOutputStream()
        os.write(buf, off, len)
        os.flush()
    }

    override fun readFully(buf: ByteArray, len: Int, totalTimeoutMs: Long) {
        val s = socket ?: throw IOException("Wireless ADB connection is closed")
        val ins = s.getInputStream()
        val deadline = System.currentTimeMillis() + totalTimeoutMs
        var pos = 0
        while (pos < len) {
            cancel.check()
            val remaining = deadline - System.currentTimeMillis()
            if (remaining <= 0L) throw IOException("Wireless ADB read timed out")
            s.soTimeout = minOf(1000L, maxOf(50L, remaining)).toInt()
            try {
                val r = ins.read(buf, pos, len - pos)
                if (r < 0) throw EOFException("Wireless ADB device closed the connection")
                pos += r
            } catch (_: SocketTimeoutException) {
                if (System.currentTimeMillis() >= deadline) throw IOException("Wireless ADB read timed out")
            }
        }
    }

    override fun drain() {
        // Fresh TCP streams have no stale hardware pipe data
    }

    override fun close() {
        val s = socket
        socket = null
        try { s?.close() } catch (_: Exception) {}
    }
}
