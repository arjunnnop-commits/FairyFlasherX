package com.fairyteam.fairyflasherx.io

import android.content.ContentResolver
import android.net.Uri
import java.io.Closeable
import java.io.EOFException
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/** Random access, read-only file. */
interface ImageSource : Closeable {
    val size: Long
    fun readAt(pos: Long, buf: ByteArray, off: Int, len: Int): Int
}

fun ImageSource.readFullyAt(pos: Long, buf: ByteArray, off: Int, len: Int) {
    var done = 0
    while (done < len) {
        val r = readAt(pos + done, buf, off + done, len - done)
        if (r <= 0) throw EOFException("Unexpected end of file")
        done += r
    }
}

/** A file picked through the Storage Access Framework. */
class UriImageSource(cr: ContentResolver, uri: Uri) : ImageSource {
    private val pfd = cr.openFileDescriptor(uri, "r")
        ?: throw IOException("Cannot open the selected file")
    private val fis = FileInputStream(pfd.fileDescriptor)
    private val channel: FileChannel = fis.channel

    override val size: Long

    init {
        size = try {
            val chSize = channel.size()
            if (chSize >= 0L) chSize else pfd.statSize.coerceAtLeast(0L)
        } catch (t: Throwable) {
            close()
            throw IOException("This file cannot be read randomly. Copy it to local phone storage first.", t)
        }
    }

    override fun readAt(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
        return channel.read(ByteBuffer.wrap(buf, off, len), pos)
    }

    override fun close() {
        try {
            channel.close()
        } catch (e: Exception) {
        }
        try {
            fis.close()
        } catch (e: Exception) {
        }
        try {
            pfd.close()
        } catch (e: Exception) {
        }
    }
}

/**
 * Wraps a vbmeta image to apply desktop fastboot's `--disable-verity` and/or `--disable-verification`
 * flags in memory (AVB0 header uint32 big-endian `flags` at offset 120).
 */
class VbmetaPatchImageSource(
    private val parent: ImageSource,
    disableVerity: Boolean,
    disableVerification: Boolean
) : ImageSource {
    override val size: Long = parent.size
    private val patchedHeader: ByteArray?

    init {
        var hdr: ByteArray? = null
        if ((disableVerity || disableVerification) && parent.size >= 256L) {
            val b = ByteArray(256)
            parent.readFullyAt(0, b, 0, 256)
            if (b[0] == 'A'.code.toByte() && b[1] == 'V'.code.toByte() &&
                b[2] == 'B'.code.toByte() && b[3] == '0'.code.toByte()
            ) {
                val bb = ByteBuffer.wrap(b).order(java.nio.ByteOrder.BIG_ENDIAN)
                var flags = bb.getInt(120)
                if (disableVerity) flags = flags or 1 // AVB_VBMETA_IMAGE_FLAGS_HASHTREE_DISABLED
                if (disableVerification) flags = flags or 2 // AVB_VBMETA_IMAGE_FLAGS_VERIFICATION_DISABLED
                bb.putInt(120, flags)
                hdr = b
            }
        }
        patchedHeader = hdr
    }

    val wasPatched: Boolean get() = patchedHeader != null

    override fun readAt(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
        val hdr = patchedHeader ?: return parent.readAt(pos, buf, off, len)
        if (pos >= size) return -1
        if (pos < hdr.size) {
            val n = minOf(len, hdr.size - pos.toInt())
            System.arraycopy(hdr, pos.toInt(), buf, off, n)
            return n
        }
        return parent.readAt(pos, buf, off, len)
    }

    override fun close() {
        parent.close()
    }
}
