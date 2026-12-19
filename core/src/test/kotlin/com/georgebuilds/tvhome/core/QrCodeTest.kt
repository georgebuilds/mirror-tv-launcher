package com.georgebuilds.tvhome.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class QrCodeTest {
    private data class ExpectedVersion(
        val version: Int,
        val size: Int,
        val blocks: Int,
        val dataPerBlock: Int,
        val ecPerBlock: Int,
        val alignCenter: Int,
    )

    private val specs = listOf(
        ExpectedVersion(1, 21, 1, 16, 10, 0),
        ExpectedVersion(2, 25, 1, 28, 16, 18),
        ExpectedVersion(3, 29, 1, 44, 26, 22),
        ExpectedVersion(4, 33, 2, 32, 18, 26),
        ExpectedVersion(5, 37, 2, 43, 24, 30),
        ExpectedVersion(6, 41, 4, 27, 16, 34),
    )

    @Test
    fun rejectsEmptyAndOversizedPayloads() {
        assertFailsWith<IllegalArgumentException> { QrCode.encodeByteModeM("") }
        assertFailsWith<IllegalArgumentException> { QrCode.encodeByteModeM("a".repeat(107)) }
        // 54 two-byte UTF-8 chars = 108 bytes > 106.
        assertFailsWith<IllegalArgumentException> { QrCode.encodeByteModeM("é".repeat(54)) }
    }

    @Test
    fun encodesAndDecodesAllVersions1To6WithZeroReedSolomonSyndrome() {
        val samples = listOf(
            1 to "A",
            1 to "0123456789ABCD", // 14 bytes (V1 max)
            2 to "0123456789ABCDE", // 15 bytes (V2 min)
            2 to "a".repeat(26), // 26 bytes (V2 max)
            3 to "a".repeat(27), // 27 bytes (V3 min)
            3 to "b".repeat(42), // 42 bytes (V3 max)
            4 to "http://192.168.1.42:49152/t/k9Xm2vQp8Lz4wR7nJ3cB1A", // 50 bytes (typical LAN URL)
            4 to "http://192.168.255.255:65535/t/k9Xm2vQp8Lz4wR7nJ3cB1A", // 53 bytes
            4 to "c".repeat(62), // 62 bytes (V4 max)
            5 to "d".repeat(63), // 63 bytes (V5 min)
            5 to "http://192.168.255.255:65535/t/k9Xm2vQp8Lz4wR7nJ3cB1A#k=AAECAwQFBgcICQoLDA0ODw", // 78 bytes (max LAN + seal key)
            5 to "d".repeat(84), // 84 bytes (V5 max)
            6 to "e".repeat(85), // 85 bytes (V6 min)
            6 to "http://192.168.255.255:65535/t/k9Xm2vQp8Lz4wR7nJ3cB1A#tab=sync&k=AAECAwQFBgcICQoLDA0ODw", // 87 bytes (max LAN + tab + seal key)
            6 to "f".repeat(106), // 106 bytes (V6 max)
        )
        for ((expectedVersion, text) in samples) {
            val matrix = QrCode.encodeByteModeM(text)
            val spec = specs[expectedVersion - 1]
            assertEquals(spec.size, matrix.size, "Version mismatch for length ${text.length}")
            verifyStructureAndRoundTrip(matrix, spec, text)
        }
    }

    @Test
    fun matchesKnownIsoBchFormatStringsAndTypicalUrlVector() {
        // ISO/IEC 18004 Table C.1 format strings for ECC Level M (00) + mask 0..7.
        val expectedFormats = intArrayOf(
            0x5412, 0x5125, 0x5E7C, 0x5B4B, 0x45F9, 0x40CE, 0x4F97, 0x4AA0,
        )
        for (mask in 0 until 8) {
            assertEquals(expectedFormats[mask], QrCode.formatBitsM(mask), "Format mismatch for mask $mask")
        }

        // Verify exact Version 4-M output for the reference LAN URL from DESIGN.md/page.html.
        val url = "http://192.168.1.42:49152/t/k9Xm2vQp8Lz4wR7nJ3cB1A"
        val matrix = QrCode.encodeByteModeM(url)
        assertEquals(33, matrix.size)
        // Finder top-left 7x7 corners and center.
        assertTrue(matrix.get(0, 0))
        assertTrue(matrix.get(6, 0))
        assertTrue(matrix.get(0, 6))
        assertTrue(matrix.get(6, 6))
        assertTrue(matrix.get(3, 3))
        assertFalse(matrix.get(1, 1))
        assertFalse(matrix.get(7, 7))
        // Dark module at (8, 4 * 4 + 9) = (8, 25).
        assertTrue(matrix.get(8, 25))
        // Alignment center at (26, 26).
        assertTrue(matrix.get(26, 26))
        assertFalse(matrix.get(25, 25))
        assertTrue(matrix.get(24, 24))
    }

    private fun verifyStructureAndRoundTrip(matrix: QrMatrix, spec: ExpectedVersion, expectedText: String) {
        val size = spec.size
        // Check dark module at (8, 4*v + 9).
        assertTrue(matrix.get(8, 4 * spec.version + 9))

        // Check timing patterns.
        for (i in 8 until size - 8) {
            assertEquals((i and 1) == 0, matrix.get(i, 6), "Horizontal timing at $i")
            assertEquals((i and 1) == 0, matrix.get(6, i), "Vertical timing at $i")
        }

        // Check format information copy 1 and copy 2 match and decode to valid ECC M mask.
        var fmt1 = 0
        for (i in 0..5) if (matrix.get(8, i)) fmt1 = fmt1 or (1 shl i)
        if (matrix.get(8, 7)) fmt1 = fmt1 or (1 shl 6)
        if (matrix.get(8, 8)) fmt1 = fmt1 or (1 shl 7)
        if (matrix.get(7, 8)) fmt1 = fmt1 or (1 shl 8)
        for (i in 9..14) if (matrix.get(14 - i, 8)) fmt1 = fmt1 or (1 shl i)

        var fmt2 = 0
        for (i in 0..7) if (matrix.get(size - 1 - i, 8)) fmt2 = fmt2 or (1 shl i)
        for (i in 8..14) if (matrix.get(8, size - 15 + i)) fmt2 = fmt2 or (1 shl i)

        assertEquals(fmt1, fmt2, "Format info copies differ")
        val rawFmt = fmt1 xor 0x5412
        val eccBits = (rawFmt ushr 13) and 0x3
        val mask = (rawFmt ushr 10) and 0x7
        assertEquals(0, eccBits, "Expected ECC level M (00)")
        assertEquals(QrCode.formatBitsM(mask), fmt1)

        // Build function mask to extract unmasked codewords.
        val isFunc = BooleanArray(size * size)
        for (y in 0..8) for (x in 0..8) isFunc[y * size + x] = true
        for (y in 0..8) for (x in size - 8 until size) isFunc[y * size + x] = true
        for (y in size - 8 until size) for (x in 0..8) isFunc[y * size + x] = true
        for (i in 0 until size) {
            isFunc[6 * size + i] = true
            isFunc[i * size + 6] = true
        }
        if (spec.alignCenter > 0) {
            val c = spec.alignCenter
            for (dy in -2..2) for (dx in -2..2) {
                isFunc[(c + dy) * size + (c + dx)] = true
            }
        }

        val totalCodewords = spec.blocks * (spec.dataPerBlock + spec.ecPerBlock)
        val cw = IntArray(totalCodewords)
        var bitIndex = 0
        var right = size - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right--
            for (step in 0 until size) {
                val y = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val x = right - dx
                    if (!isFunc[y * size + x]) {
                        if (bitIndex < totalCodewords * 8) {
                            val masked = matrix.get(x, y)
                            val unmasked = if (maskBit(mask, x, y)) !masked else masked
                            if (unmasked) {
                                cw[bitIndex ushr 3] = cw[bitIndex ushr 3] or (1 shl (7 - (bitIndex and 7)))
                            }
                        }
                        bitIndex++
                    }
                }
            }
            upward = !upward
            right -= 2
        }

        // De-interleave blocks and verify Reed-Solomon syndrome == 0 at all roots alpha^0..alpha^(ecLen-1).
        val dataBytes = mutableListOf<Int>()
        for (b in 0 until spec.blocks) {
            val block = IntArray(spec.dataPerBlock + spec.ecPerBlock)
            for (i in 0 until spec.dataPerBlock) {
                val value = cw[i * spec.blocks + b]
                block[i] = value
                dataBytes += value
            }
            val ecOffset = spec.blocks * spec.dataPerBlock
            for (i in 0 until spec.ecPerBlock) {
                block[spec.dataPerBlock + i] = cw[ecOffset + i * spec.blocks + b]
            }
            var alpha = 1
            for (r in 0 until spec.ecPerBlock) {
                var syndrome = 0
                for (coeff in block) {
                    syndrome = QrCode.gfMul(syndrome, alpha) xor coeff
                }
                assertEquals(0, syndrome, "Non-zero RS syndrome for V${spec.version} block $b root $r")
                alpha = QrCode.gfMul(alpha, 2)
            }
        }

        // Decode Byte-mode bit stream back to UTF-8 string.
        val mode = (dataBytes[0] ushr 4) and 0x0F
        assertEquals(0x04, mode, "Expected Byte mode indicator 0100")
        val length = ((dataBytes[0] and 0x0F) shl 4) or ((dataBytes[1] ushr 4) and 0x0F)
        val decoded = ByteArray(length)
        for (i in 0 until length) {
            decoded[i] = (((dataBytes[i + 1] and 0x0F) shl 4) or ((dataBytes[i + 2] ushr 4) and 0x0F)).toByte()
        }
        assertEquals(expectedText, decoded.toString(Charsets.UTF_8))
    }

    private fun maskBit(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> ((y / 2) + (x / 3)) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
    }
}
