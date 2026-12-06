package com.fairyteam.fairyflasherx.io

import com.fairyteam.fairyflasherx.usb.CancelToken
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.tukaani.xz.XZInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

class PayloadExtent(val startBlock: Long, val numBlocks: Long)

class PayloadOperation(
    val type: Int,
    val dataOffset: Long,
    val dataLength: Long,
    val dstExtents: List<PayloadExtent>
)

class PayloadPartition(
    val name: String,
    val size: Long,
    val sha256: ByteArray,
    val operations: List<PayloadOperation>
)

class PayloadManifest(
    val blockSize: Int,
    val dataOffset: Long,
    val partitions: List<PayloadPartition>
)

/**
 * Pure-Kotlin Android A/B OTA `payload.bin` (CrAU v2) reader and partition extractor.
 * Works directly on a standalone `payload.bin` or on an uncompressed `payload.bin` entry inside an OTA `.zip`.
 */
object PayloadExtractor {
    private const val MAGIC = 0x43724155 // "CrAU" big-endian

    // InstallOperation.Type from AOSP update_metadata.proto
    const val OP_REPLACE = 0
    const val OP_REPLACE_BZ = 1
    const val OP_ZERO = 6
    const val OP_DISCARD = 7
    const val OP_REPLACE_XZ = 8
    const val OP_ZSTD = 14

    fun isPayload(src: ImageSource): Boolean {
        if (src.size < 24L) return false
        val b = ByteArray(4)
        src.readFullyAt(0, b, 0, 4)
        return ByteBuffer.wrap(b).order(ByteOrder.BIG_ENDIAN).getInt() == MAGIC
    }

    fun parseManifest(src: ImageSource): PayloadManifest {
        if (src.size < 24L) throw IOException("File is too small to be a payload.bin")
        val hdr = ByteArray(24)
        src.readFullyAt(0, hdr, 0, 24)
        val bb = ByteBuffer.wrap(hdr).order(ByteOrder.BIG_ENDIAN)
        if (bb.getInt() != MAGIC) throw IOException("Not an Android payload.bin (missing CrAU header)")
        val version = bb.getLong()
        if (version != 2L) throw IOException("Unsupported payload.bin version: $version (expected 2)")
        val manifestSize = bb.getLong()
        val metaSigSize = bb.getInt().toLong() and 0xFFFFFFFFL
        if (manifestSize <= 0L || manifestSize > 64L * 1024 * 1024) {
            throw IOException("Invalid payload manifest size: $manifestSize")
        }
        val dataOffset = 24L + manifestSize + metaSigSize
        if (dataOffset > src.size) throw IOException("Truncated payload.bin (manifest exceeds file size)")
        val raw = ByteArray(manifestSize.toInt())
        src.readFullyAt(24L, raw, 0, raw.size)
        return decodeManifest(raw, dataOffset)
    }

    /**
     * Extracts [part] into [outFile], verifies its SHA-256 if present in the manifest, and reports progress.
     */
    fun extractToFile(
        src: ImageSource,
        manifest: PayloadManifest,
        part: PayloadPartition,
        outFile: File,
        cancel: CancelToken,
        onProgress: (Long, Long) -> Unit
    ) {
        val bs = manifest.blockSize.toLong()
        val totalOut = part.size
        val parent = outFile.parentFile
        if (parent != null) {
            parent.mkdirs()
            if (parent.usableSpace < totalOut + 32L * 1024 * 1024) {
                throw IOException("Not enough free storage to extract ${part.name}.img (needs ${(totalOut / 1048576) + 32} MB)")
            }
        }
        var writtenBytes = 0L
        val ioBuf = ByteArray(256 * 1024)
        val zeroBuf = ByteArray(64 * 1024)
        try {
            RandomAccessFile(outFile, "rw").use { raf ->
                raf.setLength(totalOut)
                for (op in part.operations) {
                    cancel.check()
                    when (op.type) {
                        OP_REPLACE -> {
                            val inStream = SliceInputStream(src, manifest.dataOffset + op.dataOffset, op.dataLength)
                            writeExtents(inStream, raf, op.dstExtents, bs, ioBuf, cancel) { n ->
                                writtenBytes += n
                                onProgress(minOf(writtenBytes, totalOut), maxOf(totalOut, 1L))
                            }
                        }
                        OP_REPLACE_XZ -> {
                            val rawIn = SliceInputStream(src, manifest.dataOffset + op.dataOffset, op.dataLength)
                            XZInputStream(rawIn).use { xz ->
                                writeExtents(xz, raf, op.dstExtents, bs, ioBuf, cancel) { n ->
                                    writtenBytes += n
                                    onProgress(minOf(writtenBytes, totalOut), maxOf(totalOut, 1L))
                                }
                            }
                        }
                        OP_REPLACE_BZ -> {
                            val rawIn = SliceInputStream(src, manifest.dataOffset + op.dataOffset, op.dataLength)
                            BZip2CompressorInputStream(rawIn).use { bz ->
                                writeExtents(bz, raf, op.dstExtents, bs, ioBuf, cancel) { n ->
                                    writtenBytes += n
                                    onProgress(minOf(writtenBytes, totalOut), maxOf(totalOut, 1L))
                                }
                            }
                        }
                        OP_ZERO, OP_DISCARD -> {
                            for (ext in op.dstExtents) {
                                cancel.check()
                                raf.seek(ext.startBlock * bs)
                                var left = ext.numBlocks * bs
                                while (left > 0L) {
                                    val n = minOf(zeroBuf.size.toLong(), left).toInt()
                                    raf.write(zeroBuf, 0, n)
                                    left -= n
                                    writtenBytes += n
                                }
                                onProgress(minOf(writtenBytes, totalOut), maxOf(totalOut, 1L))
                            }
                        }
                        OP_ZSTD -> throw IOException("ZSTD-compressed payload operations are not yet supported for ${part.name}")
                        else -> throw IOException(
                            "Unsupported payload operation type ${op.type} in ${part.name}. " +
                                "Only full OTA packages can be extracted (incremental/delta OTAs need the base image)."
                        )
                    }
                }
                if (raf.length() != totalOut) raf.setLength(totalOut)
            }
            if (part.sha256.isNotEmpty()) {
                val md = MessageDigest.getInstance("SHA-256")
                RandomAccessFile(outFile, "r").use { raf ->
                    var rem = totalOut
                    while (rem > 0L) {
                        cancel.check()
                        val n = raf.read(ioBuf, 0, minOf(ioBuf.size.toLong(), rem).toInt())
                        if (n <= 0) break
                        md.update(ioBuf, 0, n)
                        rem -= n
                    }
                }
                if (!md.digest().contentEquals(part.sha256)) {
                    throw IOException("SHA-256 verification failed for extracted ${part.name}.img (corrupt payload)")
                }
            }
        } catch (t: Throwable) {
            outFile.delete()
            throw t
        }
    }

    /** Copies [file] into [out] and closes nothing (caller owns [out]). */
    fun copyFileToStream(file: File, out: OutputStream, cancel: CancelToken) {
        val buf = ByteArray(256 * 1024)
        file.inputStream().use { ins ->
            while (true) {
                cancel.check()
                val r = ins.read(buf)
                if (r <= 0) break
                out.write(buf, 0, r)
            }
        }
    }

    private fun writeExtents(
        ins: InputStream,
        raf: RandomAccessFile,
        extents: List<PayloadExtent>,
        blockSize: Long,
        buf: ByteArray,
        cancel: CancelToken,
        onBytes: (Int) -> Unit
    ) {
        for (ext in extents) {
            raf.seek(ext.startBlock * blockSize)
            var left = ext.numBlocks * blockSize
            while (left > 0L) {
                cancel.check()
                val want = minOf(buf.size.toLong(), left).toInt()
                val r = ins.read(buf, 0, want)
                if (r <= 0) {
                    // Pad trailing bytes in the final block with zeros if data ends on a non-block boundary
                    val pad = ByteArray(want)
                    raf.write(pad)
                    left -= want
                    onBytes(want)
                    break
                }
                raf.write(buf, 0, r)
                left -= r
                onBytes(r)
            }
        }
    }

    private class SliceInputStream(
        private val src: ImageSource,
        private val start: Long,
        private val length: Long
    ) : InputStream() {
        private var pos = 0L
        private val one = ByteArray(1)

        override fun read(): Int {
            val r = read(one, 0, 1)
            return if (r <= 0) -1 else (one[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (pos >= length) return -1
            val want = minOf(len.toLong(), length - pos).toInt()
            if (want <= 0) return 0
            val r = src.readAt(start + pos, b, off, want)
            if (r > 0) pos += r
            return r
        }
    }

    // -------------------------------------------------------- minimal protobuf wire decoder

    private class ProtoReader(private val data: ByteArray, private var pos: Int = 0, private val end: Int = data.size) {
        fun hasMore(): Boolean = pos < end

        fun readVarint(): Long {
            var result = 0L
            var shift = 0
            while (pos < end) {
                val b = data[pos++].toInt() and 0xFF
                result = result or ((b and 0x7F).toLong() shl shift)
                if ((b and 0x80) == 0) return result
                shift += 7
                if (shift > 63) throw IOException("Malformed protobuf varint")
            }
            throw IOException("Unexpected end of protobuf manifest")
        }

        fun readBytes(): ByteArray {
            val rawLen = readVarint()
            if (rawLen < 0L || rawLen > (end - pos).toLong()) throw IOException("Malformed protobuf length-delimited field")
            val len = rawLen.toInt()
            val out = data.copyOfRange(pos, pos + len)
            pos += len
            return out
        }

        fun subReader(): ProtoReader {
            val rawLen = readVarint()
            if (rawLen < 0L || rawLen > (end - pos).toLong()) throw IOException("Malformed protobuf sub-message")
            val len = rawLen.toInt()
            val sub = ProtoReader(data, pos, pos + len)
            pos += len
            return sub
        }

        fun skip(wireType: Int) {
            when (wireType) {
                0 -> readVarint()
                1 -> pos += 8
                2 -> {
                    val rawLen = readVarint()
                    if (rawLen < 0L || rawLen > (end - pos).toLong()) throw IOException("Malformed protobuf skip")
                    pos += rawLen.toInt()
                }
                5 -> pos += 4
                else -> throw IOException("Unsupported protobuf wire type: $wireType")
            }
            if (pos > end) throw IOException("Protobuf field extends past message end")
        }
    }

    private fun decodeManifest(raw: ByteArray, dataOffset: Long): PayloadManifest {
        val r = ProtoReader(raw)
        var blockSize = 4096
        val partitions = ArrayList<PayloadPartition>()
        while (r.hasMore()) {
            val tag = r.readVarint()
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when {
                field == 3 && wire == 0 -> blockSize = r.readVarint().toInt()
                field == 13 && wire == 2 -> partitions.add(decodePartition(r.subReader()))
                else -> r.skip(wire)
            }
        }
        if (blockSize <= 0) blockSize = 4096
        return PayloadManifest(blockSize, dataOffset, partitions)
    }

    private fun decodePartition(r: ProtoReader): PayloadPartition {
        var name = ""
        var newSize = 0L
        var newHash = ByteArray(0)
        val ops = ArrayList<PayloadOperation>()
        while (r.hasMore()) {
            val tag = r.readVarint()
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when {
                field == 1 && wire == 2 -> name = String(r.readBytes(), Charsets.UTF_8)
                field == 7 && wire == 2 -> {
                    val info = r.subReader()
                    while (info.hasMore()) {
                        val itag = info.readVarint()
                        val ifield = (itag ushr 3).toInt()
                        val iwire = (itag and 7L).toInt()
                        when {
                            ifield == 1 && iwire == 0 -> newSize = info.readVarint()
                            ifield == 2 && iwire == 2 -> newHash = info.readBytes()
                            else -> info.skip(iwire)
                        }
                    }
                }
                field == 8 && wire == 2 -> ops.add(decodeOperation(r.subReader()))
                else -> r.skip(wire)
            }
        }
        return PayloadPartition(name, newSize, newHash, ops)
    }

    private fun decodeOperation(r: ProtoReader): PayloadOperation {
        var type = 0
        var dataOff = 0L
        var dataLen = 0L
        val dstExtents = ArrayList<PayloadExtent>()
        while (r.hasMore()) {
            val tag = r.readVarint()
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when {
                field == 1 && wire == 0 -> type = r.readVarint().toInt()
                field == 2 && wire == 0 -> dataOff = r.readVarint()
                field == 3 && wire == 0 -> dataLen = r.readVarint()
                field == 6 && wire == 2 -> dstExtents.add(decodeExtent(r.subReader()))
                else -> r.skip(wire)
            }
        }
        return PayloadOperation(type, dataOff, dataLen, dstExtents)
    }

    private fun decodeExtent(r: ProtoReader): PayloadExtent {
        var start = 0L
        var num = 0L
        while (r.hasMore()) {
            val tag = r.readVarint()
            val field = (tag ushr 3).toInt()
            val wire = (tag and 7L).toInt()
            when {
                field == 1 && wire == 0 -> start = r.readVarint()
                field == 2 && wire == 0 -> num = r.readVarint()
                else -> r.skip(wire)
            }
        }
        return PayloadExtent(start, num)
    }
}
