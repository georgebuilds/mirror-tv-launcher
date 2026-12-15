package com.georgebuilds.tvhome.core

import kotlin.math.abs

class QrMatrix(
    val size: Int,
    val modules: BooleanArray,
) {
    fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

object QrCode {
    const val MAX_BYTE_LENGTH = 106

    private class VersionSpec(
        val version: Int,
        val size: Int,
        val maxBytes: Int,
        val blocks: Int,
        val dataPerBlock: Int,
        val ecPerBlock: Int,
        val alignCenter: Int,
    )

    private val VERSIONS = arrayOf(
        VersionSpec(version = 1, size = 21, maxBytes = 14, blocks = 1, dataPerBlock = 16, ecPerBlock = 10, alignCenter = 0),
        VersionSpec(version = 2, size = 25, maxBytes = 26, blocks = 1, dataPerBlock = 28, ecPerBlock = 16, alignCenter = 18),
        VersionSpec(version = 3, size = 29, maxBytes = 42, blocks = 1, dataPerBlock = 44, ecPerBlock = 26, alignCenter = 22),
        VersionSpec(version = 4, size = 33, maxBytes = 62, blocks = 2, dataPerBlock = 32, ecPerBlock = 18, alignCenter = 26),
        VersionSpec(version = 5, size = 37, maxBytes = 84, blocks = 2, dataPerBlock = 43, ecPerBlock = 24, alignCenter = 30),
        VersionSpec(version = 6, size = 41, maxBytes = 106, blocks = 4, dataPerBlock = 27, ecPerBlock = 16, alignCenter = 34),
    )

    private val FINDER_PATTERN_A = booleanArrayOf(true, false, true, true, true, false, true, false, false, false, false)
    private val FINDER_PATTERN_B = booleanArrayOf(false, false, false, false, true, false, true, true, true, false, true)

    fun encodeByteModeM(text: String): QrMatrix {
        val payload = text.toByteArray(Charsets.UTF_8)
        require(payload.isNotEmpty() && payload.size <= MAX_BYTE_LENGTH) {
            "QR payload length must be between 1 and $MAX_BYTE_LENGTH UTF-8 bytes."
        }
        val spec = selectVersion(payload.size)
        val dataCodewords = encodeDataCodewords(payload, spec)
        val allCodewords = interleaveWithEcc(dataCodewords, spec)
        val size = spec.size
        val baseModules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)
        drawFunctionPatterns(baseModules, isFunction, spec)
        placeCodewords(baseModules, isFunction, size, allCodewords)

        var bestPenalty = Int.MAX_VALUE
        var bestModules = baseModules
        for (mask in 0 until 8) {
            val candidate = baseModules.copyOf()
            applyMask(candidate, isFunction, size, mask)
            drawFormatBits(candidate, isFunction, size, mask)
            val penalty = computePenalty(candidate, size)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestModules = candidate
            }
        }
        return QrMatrix(size, bestModules)
    }

    private fun selectVersion(byteLength: Int): VersionSpec {
        for (i in 0 until VERSIONS.size - 1) {
            if (byteLength <= VERSIONS[i].maxBytes) return VERSIONS[i]
        }
        return VERSIONS[VERSIONS.size - 1]
    }

    private fun encodeDataCodewords(payload: ByteArray, spec: VersionSpec): IntArray {
        val totalData = spec.blocks * spec.dataPerBlock
        val cw = IntArray(totalData)
        val len = payload.size
        // 4-bit Byte mode (0100) + 8-bit length + 8*len data bits + 4-bit terminator (0000).
        cw[0] = (0x04 shl 4) or (len ushr 4)
        cw[1] = ((len and 0x0F) shl 4) or ((payload[0].toInt() and 0xFF) ushr 4)
        for (i in 1 until len) {
            cw[i + 1] = ((payload[i - 1].toInt() and 0x0F) shl 4) or ((payload[i].toInt() and 0xFF) ushr 4)
        }
        cw[len + 1] = (payload[len - 1].toInt() and 0x0F) shl 4
        var padIndex = 0
        for (i in len + 2 until totalData) {
            cw[i] = if ((padIndex and 1) == 0) 0xEC else 0x11
            padIndex++
        }
        return cw
    }

    private fun interleaveWithEcc(dataCodewords: IntArray, spec: VersionSpec): IntArray {
        val dataBlocks = Array(spec.blocks) { b ->
            IntArray(spec.dataPerBlock) { i -> dataCodewords[b * spec.dataPerBlock + i] }
        }
        val gen = rsGenerator(spec.ecPerBlock)
        val ecBlocks = Array(spec.blocks) { b -> rsRemainder(dataBlocks[b], gen) }
        val out = IntArray(spec.blocks * (spec.dataPerBlock + spec.ecPerBlock))
        var pos = 0
        for (i in 0 until spec.dataPerBlock) {
            for (b in 0 until spec.blocks) {
                out[pos++] = dataBlocks[b][i]
            }
        }
        for (i in 0 until spec.ecPerBlock) {
            for (b in 0 until spec.blocks) {
                out[pos++] = ecBlocks[b][i]
            }
        }
        return out
    }

    internal fun gfMul(a: Int, b: Int): Int {
        var res = 0
        var x = a
        var y = b
        for (i in 0 until 8) {
            if ((y and 1) != 0) res = res xor x
            val carry = (x and 0x80) != 0
            x = (x shl 1) and 0xFF
            if (carry) x = x xor 0x1D
            y = y ushr 1
        }
        return res
    }

    private fun rsGenerator(degree: Int): IntArray {
        val gen = IntArray(degree)
        gen[degree - 1] = 1
        var root = 1
        for (i in 0 until degree) {
            for (j in 0 until degree) {
                gen[j] = gfMul(gen[j], root)
                if (j + 1 < degree) {
                    gen[j] = gen[j] xor gen[j + 1]
                }
            }
            root = gfMul(root, 2)
        }
        return gen
    }

    internal fun rsRemainder(data: IntArray, gen: IntArray): IntArray {
        val ecLen = gen.size
        val rem = IntArray(ecLen)
        for (b in data) {
            val factor = b xor rem[0]
            for (i in 0 until ecLen - 1) {
                rem[i] = rem[i + 1] xor gfMul(gen[i], factor)
            }
            rem[ecLen - 1] = gfMul(gen[ecLen - 1], factor)
        }
        return rem
    }

    private fun setFunction(modules: BooleanArray, isFunction: BooleanArray, size: Int, x: Int, y: Int, dark: Boolean) {
        val idx = y * size + x
        modules[idx] = dark
        isFunction[idx] = true
    }

    private fun drawFunctionPatterns(modules: BooleanArray, isFunction: BooleanArray, spec: VersionSpec) {
        val size = spec.size
        drawFinder(modules, isFunction, size, 3, 3)
        drawFinder(modules, isFunction, size, size - 4, 3)
        drawFinder(modules, isFunction, size, 3, size - 4)
        for (i in 8 until size - 8) {
            val dark = (i and 1) == 0
            setFunction(modules, isFunction, size, i, 6, dark)
            setFunction(modules, isFunction, size, 6, i, dark)
        }
        if (spec.alignCenter > 0) {
            val c = spec.alignCenter
            for (dy in -2..2) {
                for (dx in -2..2) {
                    val dist = maxOf(abs(dx), abs(dy))
                    setFunction(modules, isFunction, size, c + dx, c + dy, dist != 1)
                }
            }
        }
        // Reserve format information cells and dark module (8, 4 * version + 9).
        drawFormatBits(modules, isFunction, size, mask = 0)
    }

    private fun drawFinder(modules: BooleanArray, isFunction: BooleanArray, size: Int, cx: Int, cy: Int) {
        for (dy in -4..4) {
            val y = cy + dy
            if (y < 0 || y >= size) continue
            for (dx in -4..4) {
                val x = cx + dx
                if (x < 0 || x >= size) continue
                val dist = maxOf(abs(dx), abs(dy))
                setFunction(modules, isFunction, size, x, y, dist != 2 && dist != 4)
            }
        }
    }

    internal fun formatBitsM(mask: Int): Int {
        // ECC level M indicator is 00, so 5-bit data equals mask (0..7).
        var rem = mask shl 10
        for (i in 14 downTo 10) {
            if ((rem and (1 shl i)) != 0) {
                rem = rem xor (0x537 shl (i - 10))
            }
        }
        return ((mask shl 10) or rem) xor 0x5412
    }

    private fun drawFormatBits(modules: BooleanArray, isFunction: BooleanArray, size: Int, mask: Int) {
        val bits = formatBitsM(mask)
        for (i in 0..5) setFunction(modules, isFunction, size, 8, i, ((bits ushr i) and 1) != 0)
        setFunction(modules, isFunction, size, 8, 7, ((bits ushr 6) and 1) != 0)
        setFunction(modules, isFunction, size, 8, 8, ((bits ushr 7) and 1) != 0)
        setFunction(modules, isFunction, size, 7, 8, ((bits ushr 8) and 1) != 0)
        for (i in 9..14) setFunction(modules, isFunction, size, 14 - i, 8, ((bits ushr i) and 1) != 0)

        for (i in 0..7) setFunction(modules, isFunction, size, size - 1 - i, 8, ((bits ushr i) and 1) != 0)
        for (i in 8..14) setFunction(modules, isFunction, size, 8, size - 15 + i, ((bits ushr i) and 1) != 0)
        setFunction(modules, isFunction, size, 8, size - 8, true)
    }

    private fun placeCodewords(modules: BooleanArray, isFunction: BooleanArray, size: Int, codewords: IntArray) {
        val totalBits = codewords.size * 8
        var bitIndex = 0
        var right = size - 1
        var upward = true
        while (right >= 1) {
            if (right == 6) right--
            for (step in 0 until size) {
                val y = if (upward) size - 1 - step else step
                for (dx in 0..1) {
                    val x = right - dx
                    val idx = y * size + x
                    if (!isFunction[idx]) {
                        val dark = if (bitIndex < totalBits) {
                            ((codewords[bitIndex ushr 3] ushr (7 - (bitIndex and 7))) and 1) != 0
                        } else {
                            false
                        }
                        modules[idx] = dark
                        bitIndex++
                    }
                }
            }
            upward = !upward
            right -= 2
        }
    }

    private fun applyMask(modules: BooleanArray, isFunction: BooleanArray, size: Int, mask: Int) {
        for (y in 0 until size) {
            for (x in 0 until size) {
                val idx = y * size + x
                if (!isFunction[idx] && maskCondition(mask, x, y)) {
                    modules[idx] = !modules[idx]
                }
            }
        }
    }

    private fun maskCondition(mask: Int, x: Int, y: Int): Boolean = when (mask) {
        0 -> (x + y) % 2 == 0
        1 -> y % 2 == 0
        2 -> x % 3 == 0
        3 -> (x + y) % 3 == 0
        4 -> ((y / 2) + (x / 3)) % 2 == 0
        5 -> (x * y) % 2 + (x * y) % 3 == 0
        6 -> ((x * y) % 2 + (x * y) % 3) % 2 == 0
        else -> ((x + y) % 2 + (x * y) % 3) % 2 == 0
    }

    private fun computePenalty(modules: BooleanArray, size: Int): Int {
        var penalty = 0
        // N1 + N3 on rows and columns.
        for (a in 0 until size) {
            var rowRunColor = modules[a * size]
            var rowRunLen = 1
            var colRunColor = modules[a]
            var colRunLen = 1
            for (b in 1 until size) {
                val rc = modules[a * size + b]
                if (rc == rowRunColor) {
                    rowRunLen++
                } else {
                    if (rowRunLen >= 5) penalty += rowRunLen - 2
                    rowRunColor = rc
                    rowRunLen = 1
                }
                val cc = modules[b * size + a]
                if (cc == colRunColor) {
                    colRunLen++
                } else {
                    if (colRunLen >= 5) penalty += colRunLen - 2
                    colRunColor = cc
                    colRunLen = 1
                }
            }
            if (rowRunLen >= 5) penalty += rowRunLen - 2
            if (colRunLen >= 5) penalty += colRunLen - 2

            for (b in 0 until size - 10) {
                if (matchesPatternRow(modules, size, a, b, FINDER_PATTERN_A) ||
                    matchesPatternRow(modules, size, a, b, FINDER_PATTERN_B)
                ) {
                    penalty += 40
                }
                if (matchesPatternCol(modules, size, a, b, FINDER_PATTERN_A) ||
                    matchesPatternCol(modules, size, a, b, FINDER_PATTERN_B)
                ) {
                    penalty += 40
                }
            }
        }
        // N2: 2x2 blocks of identical color.
        for (y in 0 until size - 1) {
            for (x in 0 until size - 1) {
                val c = modules[y * size + x]
                if (c == modules[y * size + x + 1] &&
                    c == modules[(y + 1) * size + x] &&
                    c == modules[(y + 1) * size + x + 1]
                ) {
                    penalty += 3
                }
            }
        }
        // N4: balance of dark modules.
        var darkCount = 0
        for (m in modules) {
            if (m) darkCount++
        }
        val total = size * size
        val k = abs(darkCount * 20 - total * 10) / total
        penalty += k * 10
        return penalty
    }

    private fun matchesPatternRow(
        modules: BooleanArray,
        size: Int,
        row: Int,
        startCol: Int,
        pattern: BooleanArray,
    ): Boolean {
        val base = row * size + startCol
        for (i in 0 until 11) {
            if (modules[base + i] != pattern[i]) return false
        }
        return true
    }

    private fun matchesPatternCol(
        modules: BooleanArray,
        size: Int,
        col: Int,
        startRow: Int,
        pattern: BooleanArray,
    ): Boolean {
        for (i in 0 until 11) {
            if (modules[(startRow + i) * size + col] != pattern[i]) return false
        }
        return true
    }
}
