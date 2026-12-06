package com.fairyteam.fairyflasherx.fastboot

import com.fairyteam.fairyflasherx.formatSize
import com.fairyteam.fairyflasherx.io.ImageSource
import com.fairyteam.fairyflasherx.usb.CancelToken
import com.fairyteam.fairyflasherx.usb.StopRequestedException
import java.io.IOException

object FastbootFlasher {

    /**
     * Works out which partitions a "flash <name>" really targets, like the desktop fastboot tool:
     * "boot_ab" means both slots, slotted partitions get the current (or requested) slot suffix.
     */
    fun resolvePartitions(fb: FastbootClient, name: String, slot: String?): List<String> {
        if (name.endsWith("_ab")) {
            val base = name.removeSuffix("_ab")
            return listOf(base + "_a", base + "_b")
        }
        if (name.endsWith("_a") || name.endsWith("_b")) return listOf(name)
        val hasSlot = fb.getvar("has-slot:$name")
        if (hasSlot == "yes") {
            // scripts write --slot=a, --slot=_a, --slot=all or --slot=other
            val wanted = slot?.trim()?.lowercase()?.removePrefix("_")
            if (wanted == "all") return listOf(name + "_a", name + "_b")
            val current = fb.currentSlot() ?: "a"
            val s = when (wanted) {
                null, "" -> current
                "other" -> if (current == "a") "b" else "a"
                else -> wanted
            }
            return listOf(name + "_" + s)
        }
        return listOf(name)
    }

    /**
     * Logical partitions (system, vendor, product ... inside super) can only be flashed from fastbootd.
     * Like the desktop fastboot tool, reboot into fastbootd first when the device is in the bootloader.
     * [reconnect] must return a client connected after the reboot. Returns the client to keep using.
     */
    fun ensureFastbootdFor(
        fb: FastbootClient,
        partition: String,
        log: (String) -> Unit,
        reconnect: (() -> FastbootClient)?
    ): FastbootClient {
        if (fb.isUserspace()) return fb
        val base = partition.removeSuffix("_ab")
        var logical = fb.isLogical(base)
        if (!logical && !base.endsWith("_a") && !base.endsWith("_b")) {
            logical = fb.isLogical(base + "_" + (fb.currentSlot() ?: "a"))
        }
        if (!logical) return fb
        if (reconnect == null) {
            throw FastbootException(
                "$partition is a logical partition (inside super). Reboot to FastbootD first, then flash it again."
            )
        }
        log("   $partition is a logical partition - rebooting to fastbootd first")
        fb.reboot("fastboot")
        val next = reconnect()
        if (!next.isUserspace()) {
            throw FastbootException("The device did not come back in fastbootd mode; cannot flash $partition")
        }
        return next
    }

    private class Piece(val size: Long, val writer: ((ByteArray, Int, Int) -> Unit) -> Unit)

    private const val MIN_LIMIT = 2L * 1024 * 1024
    private const val MAX_RECONNECTS = 10

    private fun wholePiece(src: ImageSource, buffer: ByteArray): Piece {
        return Piece(src.size) { sink ->
            var pos = 0L
            while (pos < src.size) {
                val n = minOf(buffer.size.toLong(), src.size - pos).toInt()
                var done = 0
                while (done < n) {
                    val r = src.readAt(pos + done, buffer, done, n - done)
                    if (r <= 0) throw IOException("Unexpected end of image file")
                    done += r
                }
                sink(buffer, 0, n)
                pos += n
            }
        }
    }

    /** True for a dropped / failing USB link (as opposed to the device answering FAIL, or the user pressing Stop). */
    private fun isUsbFailure(e: IOException): Boolean {
        return e !is StopRequestedException && e !is FastbootException
    }

    private const val STAGE_SIZE = 1024 * 1024

    /**
     * Sends one download piece. Many small writes (a 28 byte sparse header, 12 byte chunk headers)
     * are gathered into big 1 MB USB writes first: some bootloaders choke when a download starts with
     * tiny short packets, while a flat image (which already goes out in big writes) is fine.
     */
    private fun sendPiece(
        fb: FastbootClient,
        partition: String,
        piece: Piece,
        stage: ByteArray,
        progressBase: Long,
        overall: Long,
        progress: (Long, Long) -> Unit
    ) {
        var fill = 0
        var sentTotal = 0L
        fun flushStage() {
            if (fill > 0) {
                fb.sendData(stage, 0, fill)
                sentTotal += fill
                fill = 0
                progress(progressBase + sentTotal, overall)
            }
        }
        try {
            fb.beginDownload(piece.size)
            piece.writer { buf, off, len ->
                var o = off
                var l = len
                while (l > 0) {
                    val n = minOf(l, stage.size - fill)
                    System.arraycopy(buf, o, stage, fill, n)
                    fill += n
                    o += n
                    l -= n
                    if (fill == stage.size) flushStage()
                }
            }
            flushStage()
        } catch (e: IOException) {
            if (e is StopRequestedException || e is FastbootException) throw e
            throw IOException(
                (e.message ?: "USB error") + " [after " + formatSize(sentTotal) + " of " + formatSize(piece.size) +
                    " in this part]",
                e
            )
        }
        fb.endDownload()
        fb.command("flash:$partition", 15L * 60_000L)
    }

    /**
     * Downloads [src] and runs "flash:<partition>". Large images are split into sparse pieces.
     *
     * If the USB link drops (cable, power, phone-to-phone OTG quirks), and [reconnect] is given, the
     * flash reconnects, halves the part size and resumes after the last part that finished, so a
     * multi-GB super.img does not have to start over. Returns the fastboot client to keep using,
     * because a reconnect replaces it.
     */
    fun flash(
        fb: FastbootClient,
        partition: String,
        src: ImageSource,
        maxDownload: Long,
        cancel: CancelToken,
        progress: (Long, Long) -> Unit,
        log: (String) -> Unit,
        reconnect: (() -> FastbootClient)? = null
    ): FastbootClient {
        val buffer = ByteArray(512 * 1024)
        val stage = ByteArray(STAGE_SIZE)
        var client = fb
        var limit = maxDownload
        val inputIsSparse = Sparse.isSparse(src)
        var useWhole = src.size <= limit
        var startBlock = 0L
        var completedBytes = 0L
        var attempt = 0
        var layout: SparseLayout? = null

        while (true) {
            try {
                if (useWhole) {
                    cancel.check()
                    sendPiece(client, partition, wholePiece(src, buffer), stage, 0L, src.size, progress)
                    return client
                }
                val full = layout ?: (if (inputIsSparse) Sparse.parse(src) else Sparse.rawLayout(src.size))
                layout = full
                val rest = Sparse.trimFrom(full, startBlock)
                if (rest.chunks.isEmpty() && startBlock > 0L) return client
                val plan = Sparse.plan(rest, limit)
                val sized = plan.map { p -> Piece(p.size) { sink -> Sparse.writePiece(p, src, buffer, sink) } }
                var remainingBytes = 0L
                for (p in sized) remainingBytes += p.size
                val overall = completedBytes + remainingBytes
                var done = completedBytes
                for ((index, piece) in sized.withIndex()) {
                    cancel.check()
                    if (sized.size > 1) log("  part " + (index + 1) + " of " + sized.size)
                    sendPiece(client, partition, piece, stage, done, overall, progress)
                    done += piece.size
                    completedBytes = done
                    val last = plan[index].chunks.lastOrNull()
                    if (last != null) startBlock = last.startBlock + last.blocks
                }
                return client
            } catch (e: IOException) {
                if (e is StopRequestedException) throw e
                if (reconnect == null || !isUsbFailure(e) || attempt >= MAX_RECONNECTS) throw e
                attempt++
                // Only split into smaller sparse pieces if the image is already sparse or exceeds maxDownload.
                // Never wrap a small raw firmware image (boot, xbl, abl, preloader, vbmeta...) in a sparse
                // header on retry: many bootloaders reject sparse format on raw partitions or flash it verbatim.
                if (inputIsSparse || !useWhole) {
                    val base = if (useWhole) minOf(limit, src.size) else limit
                    limit = maxOf(MIN_LIMIT, base / 2)
                    useWhole = false
                    log(
                        "   USB problem (" + (e.message ?: "unknown") + "), reconnecting and continuing with parts of " +
                            formatSize(limit) + " (retry " + attempt + ")"
                    )
                } else {
                    log(
                        "   USB problem (" + (e.message ?: "unknown") + "), reconnecting and retrying image (retry " +
                            attempt + ")"
                    )
                }
                client = reconnect()
            }
        }
    }

    /** Downloads [src] and boots it once ("fastboot boot"). */
    fun bootImage(fb: FastbootClient, src: ImageSource, cancel: CancelToken, progress: (Long, Long) -> Unit) {
        val buffer = ByteArray(512 * 1024)
        val total = src.size
        val max = fb.getMaxDownload()
        if (total > max) {
            throw FastbootException(
                "Image is " + formatSize(total) + " but the device accepts at most " + formatSize(max) + " for boot"
            )
        }
        fb.beginDownload(total)
        var pos = 0L
        while (pos < total) {
            cancel.check()
            val n = minOf(buffer.size.toLong(), total - pos).toInt()
            var done = 0
            while (done < n) {
                val r = src.readAt(pos + done, buffer, done, n - done)
                if (r <= 0) throw IOException("Unexpected end of image file")
                done += r
            }
            fb.sendData(buffer, 0, n)
            pos += n
            progress(pos, total)
        }
        fb.endDownload()
        fb.command("boot", 60_000L)
    }
}
