package com.fairyteam.fairyflasherx

import com.fairyteam.fairyflasherx.fastboot.CHUNK_HEADER_SIZE
import com.fairyteam.fairyflasherx.fastboot.FastbootClient
import com.fairyteam.fairyflasherx.fastboot.HEADER_SIZE
import com.fairyteam.fairyflasherx.fastboot.Sparse
import com.fairyteam.fairyflasherx.io.HashUtil
import com.fairyteam.fairyflasherx.io.ImageSource
import com.fairyteam.fairyflasherx.io.PartitionGuess
import com.fairyteam.fairyflasherx.io.PayloadExtractor
import com.fairyteam.fairyflasherx.io.VbmetaPatchImageSource
import com.fairyteam.fairyflasherx.io.ZipSupport
import com.fairyteam.fairyflasherx.io.readFullyAt
import com.fairyteam.fairyflasherx.script.FbFlash
import com.fairyteam.fairyflasherx.script.FbRaw
import com.fairyteam.fairyflasherx.script.FbSetActive
import com.fairyteam.fairyflasherx.script.FbWipeSuper
import com.fairyteam.fairyflasherx.script.FlashScriptParser
import com.fairyteam.fairyflasherx.ui.LOGO_ASPECT
import com.fairyteam.fairyflasherx.ui.LOGO_CONTOURS
import com.fairyteam.fairyflasherx.usb.CancelToken
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorOutputStream
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.tukaani.xz.LZMA2Options
import org.tukaani.xz.XZOutputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files
import java.security.MessageDigest
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

private class ByteArrayImageSource(private val data: ByteArray) : ImageSource {
    override val size: Long = data.size.toLong()
    override fun readAt(pos: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (pos < 0 || pos >= size) return -1
        val n = minOf(len.toLong(), size - pos).toInt()
        System.arraycopy(data, pos.toInt(), buf, off, n)
        return n
    }
    override fun close() {}
}

class FlasherUnitTest {

    @Test
    fun formatSizeHandlesNegativeAndUsLocale() {
        assertEquals("-", formatSize(-1L))
        assertEquals("0 B", formatSize(0L))
        assertEquals("1.0 KB", formatSize(1024L))
        assertEquals("1.0 MB", formatSize(1024L * 1024L))
        assertEquals("1.50 GB", formatSize((1.5 * 1024 * 1024 * 1024).toLong()))
    }

    @Test
    fun fastbootSizeParserHandlesHexBareHexAndDecimal() {
        assertEquals(0x20000000L, FastbootClient.parseFastbootSize("0x20000000"))
        assertEquals(0x08000000L, FastbootClient.parseFastbootSize("08000000"))
        assertEquals(0x10000000L, FastbootClient.parseFastbootSize("10000000"))
        assertEquals(0x20000000L, FastbootClient.parseFastbootSize("20000000"))
        assertEquals(0x0C000000L, FastbootClient.parseFastbootSize("c000000"))
        assertEquals(268_435_456L, FastbootClient.parseFastbootSize("268435456"))
        assertEquals(536_870_912L, FastbootClient.parseFastbootSize("536870912"))
        assertEquals(0L, FastbootClient.parseFastbootSize(""))
    }

    @Test
    fun partitionGuessCleanliness() {
        assertFalse(PartitionGuess.isFlashable("rom.tar"))
        assertTrue(PartitionGuess.isFlashable("boot.img"))
        assertEquals(PartitionGuess.COMMON.size, PartitionGuess.COMMON.toSet().size)
        assertFalse(PartitionGuess.COMMON.contains("vbmeta_a"))
        assertEquals("modem", PartitionGuess.guess("NON-HLOS.bin"))
        assertEquals("recovery", PartitionGuess.guess("twrp-3.7.0.img"))
        assertEquals("preloader", PartitionGuess.guess("preloader_duchamp.bin"))
    }

    @Test
    fun vbmetaPatchSetsAvb0Flags() {
        val raw = ByteArray(512)
        raw[0] = 'A'.code.toByte()
        raw[1] = 'V'.code.toByte()
        raw[2] = 'B'.code.toByte()
        raw[3] = '0'.code.toByte()
        raw[300] = 0x5A

        VbmetaPatchImageSource(ByteArrayImageSource(raw), disableVerity = true, disableVerification = true).use { src ->
            assertTrue(src.wasPatched)
            val out = ByteArray(512)
            src.readFullyAt(0, out, 0, 512)
            val flags = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN).getInt(120)
            assertEquals(3, flags)
            assertEquals(0x5A.toByte(), out[300])
        }

        // Non-AVB0 image must remain untouched
        val nonAvb = ByteArray(512) { 0x11 }
        VbmetaPatchImageSource(ByteArrayImageSource(nonAvb), disableVerity = true, disableVerification = true).use { src ->
            assertFalse(src.wasPatched)
            val out = ByteArray(512)
            src.readFullyAt(0, out, 0, 512)
            assertArrayEquals(nonAvb, out)
        }
    }

    @Test
    fun scriptParserHandlesVariablesFlagsWrappersAndWipeSuper() {
        val bat = """
            @echo off
            set FB=platform-tools\fastboot.exe
            %FB% flash --disable-verity --disable-verification vbmeta %~dp0images\vbmeta.img || @echo "err" && exit /B 1
            if exist images\boot.img fastboot flash -S 512M boot images\boot.img
            fastboot --set-active a
            fastboot wipe-super images\super_empty.img
            fastboot oem unlock-go
        """.trimIndent()
        val batSteps = FlashScriptParser.parse(bat, true)
        assertEquals(5, batSteps.size)

        val s0 = batSteps[0] as FbFlash
        assertEquals("vbmeta", s0.partition)
        assertTrue(s0.disableVerity)
        assertTrue(s0.disableVerification)

        val s1 = batSteps[1] as FbFlash
        assertEquals("boot", s1.partition)
        assertEquals("images\\boot.img", s1.file)

        val s2 = batSteps[2] as FbSetActive
        assertEquals("a", s2.slot)

        val s3 = batSteps[3] as FbWipeSuper
        assertEquals("images\\super_empty.img", s3.file)

        val s4 = batSteps[4] as FbRaw
        assertEquals("oem unlock-go", s4.command)
        assertTrue(s4.lockChange)

        val sh = """
            #!/bin/sh
            export TOOL=./fastboot
            if [ -f images/init_boot.img ]; then ${'$'}TOOL flash init_boot images/init_boot.img; fi
        """.trimIndent()
        val shSteps = FlashScriptParser.parse(sh, false)
        assertEquals(1, shSteps.size)
        val f = shSteps[0] as FbFlash
        assertEquals("init_boot", f.partition)
        assertEquals("images/init_boot.img", f.file)
    }

    @Test
    fun sparseRoundTripAndMalformedRejection() {
        val raw = ByteArray(4096 * 5) { (it * 31 and 0xFF).toByte() }
        val layout = Sparse.rawLayout(raw.size.toLong(), 4096)
        val pieces = Sparse.plan(layout, (HEADER_SIZE + CHUNK_HEADER_SIZE * 4 + 4096 * 2).toLong())
        assertEquals(3, pieces.size)

        val firstOut = ByteArrayOutputStream()
        Sparse.writePiece(pieces[0], ByteArrayImageSource(raw), ByteArray(4096)) { b, o, l ->
            firstOut.write(b, o, l)
        }
        val firstBytes = firstOut.toByteArray()
        assertEquals(pieces[0].size, firstBytes.size.toLong())
        val parsed = Sparse.parse(ByteArrayImageSource(firstBytes))
        assertEquals(5L, parsed.totalBlocks)
        assertEquals(1, parsed.chunks.size)
        assertEquals(2L, parsed.chunks[0].blocks)

        // Malformed sparse with zero chunk totalSz must fail
        val bad = firstBytes.copyOf()
        val bb = ByteBuffer.wrap(bad).order(ByteOrder.LITTLE_ENDIAN)
        bb.putInt(HEADER_SIZE + 8, 0)
        try {
            Sparse.parse(ByteArrayImageSource(bad))
            fail("Expected IOException for malformed sparse chunk size")
        } catch (expected: IOException) {
            // ok
        }
    }

    @Test
    fun zipSupportValidatesCrcAndHandlesStoredAndDeflated() {
        val payloadA = "hello stored world".toByteArray()
        val payloadB = ByteArray(10000) { (it % 251).toByte() }

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            zos.setComment("test zip comment")
            val stored = ZipEntry("images/a.img")
            stored.method = ZipEntry.STORED
            stored.size = payloadA.size.toLong()
            stored.compressedSize = payloadA.size.toLong()
            val crc = CRC32().apply { update(payloadA) }
            stored.crc = crc.value
            zos.putNextEntry(stored)
            zos.write(payloadA)
            zos.closeEntry()

            val deflated = ZipEntry("images/b.img")
            deflated.method = ZipEntry.DEFLATED
            zos.putNextEntry(deflated)
            zos.write(payloadB)
            zos.closeEntry()
        }
        val zipBytes = baos.toByteArray()
        val tmpDir = Files.createTempDirectory("fairy_test").toFile()
        try {
            val entries = ZipSupport.list(ByteArrayImageSource(zipBytes))
            assertEquals(2, entries.size)

            ZipSupport.open(ByteArrayImageSource(zipBytes), entries[0], tmpDir, {}, { _, _ -> }).use { src ->
                val out = ByteArray(payloadA.size)
                src.readFullyAt(0, out, 0, out.size)
                assertArrayEquals(payloadA, out)
            }
            ZipSupport.open(ByteArrayImageSource(zipBytes), entries[1], tmpDir, {}, { _, _ -> }).use { src ->
                val out = ByteArray(payloadB.size)
                src.readFullyAt(0, out, 0, out.size)
                assertArrayEquals(payloadB, out)
            }

            // Corrupt CRC32 in central directory entry for deflated file -> must reject
            val badRef = com.fairyteam.fairyflasherx.io.ZipEntryRef(
                entries[1].name, entries[1].method, entries[1].compSize, entries[1].size,
                entries[1].localOffset, entries[1].crc32 xor 0xFFL, false
            )
            try {
                ZipSupport.open(ByteArrayImageSource(zipBytes), badRef, tmpDir, {}, { _, _ -> }).close()
                fail("Expected IOException on CRC32 mismatch")
            } catch (expected: IOException) {
                assertTrue(expected.message!!.contains("CRC32"))
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun hashUtilComputesExactSha256AndMd5() {
        val h = HashUtil.compute(ByteArrayImageSource("abc".toByteArray()), CancelToken()) { _, _ -> }
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", h.sha256)
        assertEquals("900150983cd24fb0d6963f7d28e17f72", h.md5)
        assertEquals(true, h.matches("BA7816BF 8F01CFEA 414140DE 5DAE2223 B00361A3 96177A9C B410FF61 F20015AD"))
        assertEquals(true, h.matches(h.md5.uppercase()))
        assertEquals(false, h.matches("deadbeef"))
        assertNull(h.matches("   "))
    }

    @Test
    fun transferMeterComputesSpeedAndEta() {
        val m = TransferMeter()
        val total = 100L * 1024 * 1024
        assertEquals("", m.format(1024 * 1024, total, 1000L))
        val text = m.format(11L * 1024 * 1024, total, 2000L) // 10 MB/s, 89 MB left -> ~8s
        assertTrue("Expected MB/s in '$text'", text.contains("MB/s"))
        assertTrue("Expected left in '$text'", text.contains("left"))
        assertEquals("1m 5s", formatDuration(65L))
    }

    @Test
    fun scriptGuardsDetectCodenameAndAntiRollback() {
        val xiaomiBat = """
            fastboot %* getvar product 2>&1 | findstr /r /c:"^product: *duchamp" || exit /B 1
            set CURRENT_ANTI_VER=4
            fastboot %* flash boot %~dp0images\boot.img
        """.trimIndent()
        val g1 = FlashScriptParser.extractGuards(xiaomiBat)
        assertEquals(listOf("duchamp"), g1.expectedProducts)
        assertEquals(4, g1.expectedAnti)

        val sh = """
            if [ "${'$'}product" != "mondrian" ]; then exit 1; fi
            CURRENT_ANTI_VER=2
        """.trimIndent()
        val g2 = FlashScriptParser.extractGuards(sh)
        assertEquals(listOf("mondrian"), g2.expectedProducts)
        assertEquals(2, g2.expectedAnti)
    }

    // Helper protobuf encoder for constructing a real CrAU v2 payload.bin in unit tests
    private fun writeVarint(out: ByteArrayOutputStream, value: Long) {
        var v = value
        while ((v and -128L) != 0L) {
            out.write(((v and 0x7FL) or 0x80L).toInt())
            v = v ushr 7
        }
        out.write((v and 0x7FL).toInt())
    }

    private fun writeTagVarint(out: ByteArrayOutputStream, field: Int, value: Long) {
        writeVarint(out, ((field shl 3) or 0).toLong())
        writeVarint(out, value)
    }

    private fun writeTagBytes(out: ByteArrayOutputStream, field: Int, bytes: ByteArray) {
        writeVarint(out, ((field shl 3) or 2).toLong())
        writeVarint(out, bytes.size.toLong())
        out.write(bytes)
    }

    @Test
    fun payloadExtractorExtractsRawZeroXzAndBzip2AndVerifiesSha256() {
        val bs = 4096
        // Partition 1: 1 RAW block + 1 ZERO block
        val bootRaw = ByteArray(bs * 2)
        for (i in 0 until bs) bootRaw[i] = ((i * 7 + 3) and 0xFF).toByte()
        // Partition 2: 2 XZ-compressed blocks
        val initBootRaw = ByteArray(bs * 2) { ((it * 13) and 0xFF).toByte() }
        val initBootXz = ByteArrayOutputStream().apply {
            XZOutputStream(this, LZMA2Options(1)).use { it.write(initBootRaw) }
        }.toByteArray()
        // Partition 3: 1 BZip2-compressed block
        val vbmetaRaw = ByteArray(bs) { ((it * 19 + 5) and 0xFF).toByte() }
        val vbmetaBz = ByteArrayOutputStream().apply {
            BZip2CompressorOutputStream(this).use { it.write(vbmetaRaw) }
        }.toByteArray()

        val dataBlobs = ByteArrayOutputStream()
        val bootOff = 0L
        dataBlobs.write(bootRaw, 0, bs)
        val xzOff = dataBlobs.size().toLong()
        dataBlobs.write(initBootXz)
        val bzOff = dataBlobs.size().toLong()
        dataBlobs.write(vbmetaBz)

        fun sha256(b: ByteArray) = MessageDigest.getInstance("SHA-256").digest(b)
        fun extent(start: Long, num: Long) = ByteArrayOutputStream().apply {
            writeTagVarint(this, 1, start)
            writeTagVarint(this, 2, num)
        }.toByteArray()
        fun op(type: Int, off: Long, len: Long, ext: ByteArray) = ByteArrayOutputStream().apply {
            writeTagVarint(this, 1, type.toLong())
            if (len > 0) {
                writeTagVarint(this, 2, off)
                writeTagVarint(this, 3, len)
            }
            writeTagBytes(this, 6, ext)
        }.toByteArray()
        fun partMsg(name: String, expected: ByteArray, ops: List<ByteArray>) = ByteArrayOutputStream().apply {
            writeTagBytes(this, 1, name.toByteArray())
            val info = ByteArrayOutputStream().apply {
                writeTagVarint(this, 1, expected.size.toLong())
                writeTagBytes(this, 2, sha256(expected))
            }.toByteArray()
            writeTagBytes(this, 7, info)
            for (o in ops) writeTagBytes(this, 8, o)
        }.toByteArray()

        val manifestBytes = ByteArrayOutputStream().apply {
            writeTagVarint(this, 3, bs.toLong())
            writeTagBytes(
                this, 13, partMsg(
                    "boot", bootRaw, listOf(
                        op(PayloadExtractor.OP_REPLACE, bootOff, bs.toLong(), extent(0, 1)),
                        op(PayloadExtractor.OP_ZERO, 0, 0, extent(1, 1))
                    )
                )
            )
            writeTagBytes(
                this, 13, partMsg(
                    "init_boot", initBootRaw, listOf(
                        op(PayloadExtractor.OP_REPLACE_XZ, xzOff, initBootXz.size.toLong(), extent(0, 2))
                    )
                )
            )
            writeTagBytes(
                this, 13, partMsg(
                    "vbmeta", vbmetaRaw, listOf(
                        op(PayloadExtractor.OP_REPLACE_BZ, bzOff, vbmetaBz.size.toLong(), extent(0, 1))
                    )
                )
            )
        }.toByteArray()

        val payload = ByteArrayOutputStream().apply {
            val hdr = ByteBuffer.allocate(24).order(ByteOrder.BIG_ENDIAN)
            hdr.put("CrAU".toByteArray(Charsets.US_ASCII))
            hdr.putLong(2L)
            hdr.putLong(manifestBytes.size.toLong())
            hdr.putInt(0) // metadata sig size
            write(hdr.array())
            write(manifestBytes)
            write(dataBlobs.toByteArray())
        }.toByteArray()

        val src = ByteArrayImageSource(payload)
        assertTrue(PayloadExtractor.isPayload(src))
        val manifest = PayloadExtractor.parseManifest(src)
        assertEquals(4096, manifest.blockSize)
        assertEquals(3, manifest.partitions.size)

        val tmpDir = Files.createTempDirectory("fairy_pl_test").toFile()
        try {
            val expectedMap = mapOf("boot" to bootRaw, "init_boot" to initBootRaw, "vbmeta" to vbmetaRaw)
            for (p in manifest.partitions) {
                val out = File(tmpDir, "${p.name}.img")
                PayloadExtractor.extractToFile(src, manifest, p, out, CancelToken()) { _, _ -> }
                assertArrayEquals("Mismatch for ${p.name}", expectedMap[p.name], out.readBytes())
            }

            // Flip 1 byte in raw payload data -> SHA-256 verification must reject!
            val badPayload = payload.copyOf()
            badPayload[24 + manifestBytes.size + 10] = (badPayload[24 + manifestBytes.size + 10].toInt() xor 0xFF).toByte()
            val badSrc = ByteArrayImageSource(badPayload)
            val badOut = File(tmpDir, "bad_boot.img")
            try {
                PayloadExtractor.extractToFile(badSrc, manifest, manifest.partitions[0], badOut, CancelToken()) { _, _ -> }
                fail("Expected SHA-256 verification failure")
            } catch (expected: IOException) {
                assertTrue(expected.message!!.contains("SHA-256"))
                assertFalse(badOut.exists())
            }
        } finally {
            tmpDir.deleteRecursively()
        }
    }

    @Test
    fun logoPathContoursAreValidAndNormalized() {
        assertTrue(LOGO_ASPECT in 0.5f..2.0f)
        assertTrue("Expected multiple traced contours", LOGO_CONTOURS.size >= 15)
        for (c in LOGO_CONTOURS) {
            assertTrue("Contour must have even x,y pairs", c.size >= 6 && c.size % 2 == 0)
            for (v in c) {
                assertTrue("Coord out of [0,1]: $v", v in 0f..1f)
            }
        }
    }
}
