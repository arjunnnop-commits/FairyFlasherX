package com.fairyteam.fairyflasherx.io

import com.fairyteam.fairyflasherx.usb.CancelToken
import java.security.MessageDigest

class FileHashes(val sha256: String, val md5: String, val size: Long) {
    /** Compares a user-pasted hash (SHA-256 or MD5, case/whitespace insensitive). Returns null if empty. */
    fun matches(expected: String): Boolean? {
        val clean = expected.trim().lowercase().replace(Regex("\\s+"), "")
        if (clean.isEmpty()) return null
        return clean == sha256 || clean == md5
    }
}

object HashUtil {
    fun compute(
        src: ImageSource,
        cancel: CancelToken,
        onProgress: (Long, Long) -> Unit
    ): FileHashes {
        val sha = MessageDigest.getInstance("SHA-256")
        val md5 = MessageDigest.getInstance("MD5")
        val buf = ByteArray(512 * 1024)
        var pos = 0L
        val total = src.size
        while (pos < total) {
            cancel.check()
            val want = minOf(buf.size.toLong(), total - pos).toInt()
            val r = src.readAt(pos, buf, 0, want)
            if (r <= 0) break
            sha.update(buf, 0, r)
            md5.update(buf, 0, r)
            pos += r
            onProgress(pos, total)
        }
        return FileHashes(toHex(sha.digest()), toHex(md5.digest()), total)
    }

    private fun toHex(bytes: ByteArray): String {
        val hex = "0123456789abcdef"
        val sb = StringBuilder(bytes.size * 2)
        for (b in bytes) {
            val v = b.toInt() and 0xFF
            sb.append(hex[v ushr 4]).append(hex[v and 0x0F])
        }
        return sb.toString()
    }
}
