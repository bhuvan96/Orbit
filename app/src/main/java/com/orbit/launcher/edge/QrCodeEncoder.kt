package com.orbit.launcher.edge

import android.graphics.Bitmap
import android.graphics.Color
import kotlin.math.abs

class QrMatrix(
    val size: Int,
    val version: Int,
    private val modules: BooleanArray
) {
    operator fun get(row: Int, col: Int): Boolean = isDark(row, col)

    fun isDark(row: Int, col: Int): Boolean {
        if (row !in 0 until size || col !in 0 until size) return false
        return modules[row * size + col]
    }
}

/**
 * Pure Kotlin ISO/IEC 18004 QR Code encoder (Byte mode, Versions 1..10).
 * Generates 100% offline crisp QR bitmaps for clipboard links, notes, and tokens
 * with zero external dependencies and zero network access.
 */
object QrCodeEncoder {

    private data class VersionSpec(
        val version: Int,
        val ecLevelBits: Int, // ISO format EC indicator: L=1, M=0, Q=3, H=2
        val totalDataCodewords: Int,
        val ecCodewordsPerBlock: Int,
        val group1Blocks: Int,
        val group1DataCodewords: Int,
        val group2Blocks: Int,
        val group2DataCodewords: Int,
        val maxUtf8Bytes: Int
    )

    // Versions 1..10 Level M + Version 10 Level L fallback (up to 271 UTF-8 bytes)
    private val SPECS = listOf(
        VersionSpec(1, 0, 16, 10, 1, 16, 0, 0, 14),
        VersionSpec(2, 0, 28, 16, 1, 28, 0, 0, 26),
        VersionSpec(3, 0, 44, 26, 1, 44, 0, 0, 42),
        VersionSpec(4, 0, 64, 18, 2, 32, 0, 0, 62),
        VersionSpec(5, 0, 86, 24, 2, 43, 0, 0, 84),
        VersionSpec(6, 0, 108, 16, 4, 27, 0, 0, 106),
        VersionSpec(7, 0, 124, 18, 4, 31, 0, 0, 122),
        VersionSpec(8, 0, 154, 22, 2, 38, 2, 39, 152),
        VersionSpec(9, 0, 182, 22, 3, 36, 2, 37, 180),
        VersionSpec(10, 0, 216, 26, 4, 43, 1, 44, 213),
        VersionSpec(10, 1, 274, 18, 2, 68, 2, 69, 271)
    )

    private val ALIGNMENT_POSITIONS = arrayOf(
        intArrayOf(),            // V1
        intArrayOf(6, 18),       // V2
        intArrayOf(6, 22),       // V3
        intArrayOf(6, 26),       // V4
        intArrayOf(6, 30),       // V5
        intArrayOf(6, 34),       // V6
        intArrayOf(6, 22, 38),   // V7
        intArrayOf(6, 24, 42),   // V8
        intArrayOf(6, 26, 46),   // V9
        intArrayOf(6, 28, 50)    // V10
    )

    // GF(256) with primitive polynomial 0x11D (x^8 + x^4 + x^3 + x^2 + 1)
    private val GF_EXP = IntArray(512)
    private val GF_LOG = IntArray(256)

    init {
        var x = 1
        for (i in 0 until 255) {
            GF_EXP[i] = x
            GF_EXP[i + 255] = x
            GF_LOG[x] = i
            x = x shl 1
            if (x and 0x100 != 0) {
                x = x xor 0x11D
            }
        }
    }

    fun encode(text: String): QrMatrix? {
        if (text.isEmpty()) return null
        val payload = text.toByteArray(Charsets.UTF_8)
        val spec = SPECS.firstOrNull { payload.size <= it.maxUtf8Bytes } ?: return null

        val dataCodewords = buildDataCodewords(payload, spec)
        val finalCodewords = interleaveWithEcc(dataCodewords, spec)
        val size = 17 + 4 * spec.version

        val bestModules = buildBestMaskedMatrix(spec.version, spec.ecLevelBits, size, finalCodewords)
        return QrMatrix(size = size, version = spec.version, modules = bestModules)
    }

    fun renderBitmap(
        matrix: QrMatrix,
        targetSizePx: Int,
        quietZoneModules: Int = 4
    ): Bitmap {
        val totalModules = matrix.size + quietZoneModules * 2
        val modulePx = (targetSizePx / totalModules).coerceAtLeast(2)
        val bitmapSize = totalModules * modulePx
        val pixels = IntArray(bitmapSize * bitmapSize) { Color.WHITE }

        for (r in 0 until matrix.size) {
            val yStart = (r + quietZoneModules) * modulePx
            for (c in 0 until matrix.size) {
                if (!matrix.isDark(r, c)) continue
                val xStart = (c + quietZoneModules) * modulePx
                for (dy in 0 until modulePx) {
                    val rowOffset = (yStart + dy) * bitmapSize + xStart
                    for (dx in 0 until modulePx) {
                        pixels[rowOffset + dx] = Color.BLACK
                    }
                }
            }
        }

        val bmp = Bitmap.createBitmap(bitmapSize, bitmapSize, Bitmap.Config.ARGB_8888)
        bmp.setPixels(pixels, 0, bitmapSize, 0, 0, bitmapSize, bitmapSize)
        return bmp
    }

    internal fun computeReedSolomon(data: ByteArray, ecCount: Int): ByteArray {
        val gen = rsGeneratorPoly(ecCount)
        val remainder = IntArray(ecCount)
        for (b in data) {
            val factor = (b.toInt() and 0xFF) xor remainder[0]
            System.arraycopy(remainder, 1, remainder, 0, ecCount - 1)
            remainder[ecCount - 1] = 0
            if (factor != 0) {
                for (j in 0 until ecCount) {
                    remainder[j] = remainder[j] xor gfMul(gen[j + 1], factor)
                }
            }
        }
        return ByteArray(ecCount) { i -> remainder[i].toByte() }
    }

    private fun gfMul(a: Int, b: Int): Int {
        if (a == 0 || b == 0) return 0
        return GF_EXP[GF_LOG[a] + GF_LOG[b]]
    }

    private fun rsGeneratorPoly(degree: Int): IntArray {
        var poly = intArrayOf(1)
        for (i in 0 until degree) {
            val next = IntArray(poly.size + 1)
            val root = GF_EXP[i]
            for (j in poly.indices) {
                next[j] = next[j] xor poly[j]
                next[j + 1] = next[j + 1] xor gfMul(poly[j], root)
            }
            poly = next
        }
        return poly
    }

    private fun buildDataCodewords(payload: ByteArray, spec: VersionSpec): ByteArray {
        val totalBitsCapacity = spec.totalDataCodewords * 8
        val bits = BitBuffer(totalBitsCapacity)

        // Byte mode indicator = 0100
        bits.append(0b0100, 4)

        // Character count indicator: 8 bits (V1..V9) or 16 bits (V10)
        val countBits = if (spec.version <= 9) 8 else 16
        bits.append(payload.size, countBits)

        for (b in payload) {
            bits.append(b.toInt() and 0xFF, 8)
        }

        // Terminator up to 4 zero bits
        val remainingBits = totalBitsCapacity - bits.bitLength
        if (remainingBits > 0) {
            bits.append(0, minOf(4, remainingBits))
        }

        // Pad to byte boundary
        val alignBits = (8 - (bits.bitLength % 8)) % 8
        if (alignBits > 0) {
            bits.append(0, alignBits)
        }

        // Alternating 0xEC / 0x11 pad bytes
        var toggle = true
        while (bits.bitLength < totalBitsCapacity) {
            bits.append(if (toggle) 0xEC else 0x11, 8)
            toggle = !toggle
        }

        return bits.toByteArray()
    }

    private fun interleaveWithEcc(data: ByteArray, spec: VersionSpec): ByteArray {
        val totalBlocks = spec.group1Blocks + spec.group2Blocks
        val dataBlocks = ArrayList<ByteArray>(totalBlocks)
        val ecBlocks = ArrayList<ByteArray>(totalBlocks)

        var offset = 0
        repeat(spec.group1Blocks) {
            val block = data.copyOfRange(offset, offset + spec.group1DataCodewords)
            offset += spec.group1DataCodewords
            dataBlocks += block
            ecBlocks += computeReedSolomon(block, spec.ecCodewordsPerBlock)
        }
        repeat(spec.group2Blocks) {
            val block = data.copyOfRange(offset, offset + spec.group2DataCodewords)
            offset += spec.group2DataCodewords
            dataBlocks += block
            ecBlocks += computeReedSolomon(block, spec.ecCodewordsPerBlock)
        }

        val maxDataLen = maxOf(spec.group1DataCodewords, spec.group2DataCodewords)
        val totalOut = spec.totalDataCodewords + totalBlocks * spec.ecCodewordsPerBlock
        val out = ByteArray(totalOut)
        var outIdx = 0

        for (i in 0 until maxDataLen) {
            for (block in dataBlocks) {
                if (i < block.size) {
                    out[outIdx++] = block[i]
                }
            }
        }
        for (i in 0 until spec.ecCodewordsPerBlock) {
            for (ec in ecBlocks) {
                out[outIdx++] = ec[i]
            }
        }
        return out
    }

    private fun buildBestMaskedMatrix(
        version: Int,
        ecLevelBits: Int,
        size: Int,
        codewords: ByteArray
    ): BooleanArray {
        val baseModules = BooleanArray(size * size)
        val isFunction = BooleanArray(size * size)

        placeFunctionPatterns(version, size, baseModules, isFunction)
        placeDataBits(size, codewords, baseModules, isFunction)

        var bestPenalty = Int.MAX_VALUE
        var bestGrid = baseModules

        for (mask in 0 until 8) {
            val candidate = baseModules.copyOf()
            applyMask(size, candidate, isFunction, mask)
            drawFormatInfo(size, ecLevelBits, mask, candidate)
            if (version >= 7) {
                drawVersionInfo(version, size, candidate)
            }
            val penalty = computePenaltyScore(size, candidate)
            if (penalty < bestPenalty) {
                bestPenalty = penalty
                bestGrid = candidate
            }
        }
        return bestGrid
    }

    private fun placeFunctionPatterns(
        version: Int,
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray
    ) {
        fun setFunc(r: Int, c: Int, dark: Boolean) {
            val idx = r * size + c
            modules[idx] = dark
            isFunction[idx] = true
        }

        // Three 7x7 finder patterns + 1-module white separator
        fun drawFinderWithSeparator(topRow: Int, leftCol: Int) {
            for (dr in -1..7) {
                for (dc in -1..7) {
                    val r = topRow + dr
                    val c = leftCol + dc
                    if (r !in 0 until size || c !in 0 until size) continue
                    val insideFinder = dr in 0..6 && dc in 0..6
                    val dark = insideFinder && (
                        dr == 0 || dr == 6 || dc == 0 || dc == 6 ||
                            (dr in 2..4 && dc in 2..4)
                        )
                    setFunc(r, c, dark)
                }
            }
        }
        drawFinderWithSeparator(0, 0)
        drawFinderWithSeparator(0, size - 7)
        drawFinderWithSeparator(size - 7, 0)

        // Alignment patterns (V2+)
        val alignCoords = ALIGNMENT_POSITIONS[version - 1]
        for (r in alignCoords) {
            for (c in alignCoords) {
                val overlapsFinder = (r == 6 && c == 6) ||
                    (r == 6 && c == size - 7) ||
                    (r == size - 7 && c == 6)
                if (overlapsFinder) continue
                for (dr in -2..2) {
                    for (dc in -2..2) {
                        val dark = abs(dr) == 2 || abs(dc) == 2 || (dr == 0 && dc == 0)
                        setFunc(r + dr, c + dc, dark)
                    }
                }
            }
        }

        // Timing patterns along row 6 and col 6
        for (i in 8 until size - 8) {
            val dark = (i % 2 == 0)
            if (!isFunction[6 * size + i]) setFunc(6, i, dark)
            if (!isFunction[i * size + 6]) setFunc(i, 6, dark)
        }

        // Fixed dark module at (4 * V + 9, 8)
        setFunc(4 * version + 9, 8, true)

        // Reserve format info cells (values written per-mask later)
        for (i in 0..8) {
            if (i != 6) {
                isFunction[8 * size + i] = true
                isFunction[i * size + 8] = true
            }
        }
        for (i in 0 until 8) {
            isFunction[8 * size + (size - 1 - i)] = true
        }
        for (i in 0 until 7) {
            isFunction[(size - 1 - i) * size + 8] = true
        }

        // Reserve version info cells (V7+)
        if (version >= 7) {
            for (a in 0 until 6) {
                for (b in 0 until 3) {
                    isFunction[a * size + (size - 11 + b)] = true
                    isFunction[(size - 11 + b) * size + a] = true
                }
            }
        }
    }

    private fun placeDataBits(
        size: Int,
        codewords: ByteArray,
        modules: BooleanArray,
        isFunction: BooleanArray
    ) {
        var bitIdx = 0
        val totalBits = codewords.size * 8
        var upward = true
        var col = size - 1

        while (col >= 1) {
            if (col == 6) col-- // Skip vertical timing column
            for (step in 0 until size) {
                val row = if (upward) size - 1 - step else step
                for (offset in 0..1) {
                    val c = col - offset
                    val idx = row * size + c
                    if (!isFunction[idx]) {
                        val bit = if (bitIdx < totalBits) {
                            val cw = codewords[bitIdx ushr 3].toInt() and 0xFF
                            ((cw ushr (7 - (bitIdx and 7))) and 1) == 1
                        } else {
                            false
                        }
                        modules[idx] = bit
                        bitIdx++
                    }
                }
            }
            col -= 2
            upward = !upward
        }
    }

    private fun applyMask(
        size: Int,
        modules: BooleanArray,
        isFunction: BooleanArray,
        mask: Int
    ) {
        for (r in 0 until size) {
            for (c in 0 until size) {
                val idx = r * size + c
                if (isFunction[idx]) continue
                val invert = when (mask) {
                    0 -> (r + c) % 2 == 0
                    1 -> r % 2 == 0
                    2 -> c % 3 == 0
                    3 -> (r + c) % 3 == 0
                    4 -> ((r / 2) + (c / 3)) % 2 == 0
                    5 -> ((r * c) % 2 + (r * c) % 3) == 0
                    6 -> (((r * c) % 2 + (r * c) % 3) % 2) == 0
                    else -> (((r + c) % 2 + (r * c) % 3) % 2) == 0
                }
                if (invert) {
                    modules[idx] = !modules[idx]
                }
            }
        }
    }

    private fun drawFormatInfo(
        size: Int,
        ecLevelBits: Int,
        mask: Int,
        modules: BooleanArray
    ) {
        val data = (ecLevelBits shl 3) or mask
        var rem = data shl 10
        val poly = 0b10100110111
        for (bit in 14 downTo 10) {
            if ((rem and (1 shl bit)) != 0) {
                rem = rem xor (poly shl (bit - 10))
            }
        }
        val bits = ((data shl 10) or rem) xor 0b101010000010010

        for (i in 0 until 15) {
            val dark = ((bits ushr i) and 1) == 1
            // Bit 0 is placed at top/right ends; bit 14 at left/bottom ends per ISO 18004
            when {
                i < 6 -> modules[i * size + 8] = dark
                i == 6 -> modules[7 * size + 8] = dark
                i == 7 -> modules[8 * size + 8] = dark
                i == 8 -> modules[8 * size + 7] = dark
                else -> modules[8 * size + (14 - i)] = dark
            }
            when {
                i < 8 -> modules[8 * size + (size - 1 - i)] = dark
                else -> modules[(size - 15 + i) * size + 8] = dark
            }
        }
    }

    private fun drawVersionInfo(version: Int, size: Int, modules: BooleanArray) {
        var rem = version shl 12
        val poly = 0b1111100100101
        for (bit in 17 downTo 12) {
            if ((rem and (1 shl bit)) != 0) {
                rem = rem xor (poly shl (bit - 12))
            }
        }
        val bits = (version shl 12) or rem
        for (i in 0 until 18) {
            val dark = ((bits ushr i) and 1) == 1
            val a = i / 3
            val b = i % 3
            modules[a * size + (size - 11 + b)] = dark
            modules[(size - 11 + b) * size + a] = dark
        }
    }

    private fun computePenaltyScore(size: Int, modules: BooleanArray): Int {
        var penalty = 0

        // N1: 5+ same-color modules in row or column
        for (r in 0 until size) {
            var runColor = modules[r * size]
            var runLen = 1
            for (c in 1 until size) {
                val color = modules[r * size + c]
                if (color == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = color
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }
        for (c in 0 until size) {
            var runColor = modules[c]
            var runLen = 1
            for (r in 1 until size) {
                val color = modules[r * size + c]
                if (color == runColor) {
                    runLen++
                } else {
                    if (runLen >= 5) penalty += 3 + (runLen - 5)
                    runColor = color
                    runLen = 1
                }
            }
            if (runLen >= 5) penalty += 3 + (runLen - 5)
        }

        // N2: 2x2 same-color blocks
        for (r in 0 until size - 1) {
            for (c in 0 until size - 1) {
                val v = modules[r * size + c]
                if (modules[r * size + c + 1] == v &&
                    modules[(r + 1) * size + c] == v &&
                    modules[(r + 1) * size + c + 1] == v
                ) {
                    penalty += 3
                }
            }
        }

        // N3: finder-like 1:1:3:1:1 with 4 light modules on either side
        for (r in 0 until size) {
            for (c in 0..size - 11) {
                if (matchesFinderLikeRow(size, modules, r, c)) penalty += 40
            }
        }
        for (c in 0 until size) {
            for (r in 0..size - 11) {
                if (matchesFinderLikeCol(size, modules, r, c)) penalty += 40
            }
        }

        // N4: dark ratio deviation from 50%
        var darkCount = 0
        for (m in modules) {
            if (m) darkCount++
        }
        val total = size * size
        val k = abs(darkCount * 20 - total * 10) / total
        penalty += k * 10

        return penalty
    }

    private fun matchesFinderLikeRow(size: Int, m: BooleanArray, r: Int, c: Int): Boolean {
        val base = r * size + c
        val a = m[base] && !m[base + 1] && m[base + 2] && m[base + 3] && m[base + 4] &&
            !m[base + 5] && m[base + 6] && !m[base + 7] && !m[base + 8] && !m[base + 9] && !m[base + 10]
        val b = !m[base] && !m[base + 1] && !m[base + 2] && !m[base + 3] && m[base + 4] &&
            !m[base + 5] && m[base + 6] && m[base + 7] && m[base + 8] && !m[base + 9] && m[base + 10]
        return a || b
    }

    private fun matchesFinderLikeCol(size: Int, m: BooleanArray, r: Int, c: Int): Boolean {
        fun at(dr: Int) = m[(r + dr) * size + c]
        val a = at(0) && !at(1) && at(2) && at(3) && at(4) &&
            !at(5) && at(6) && !at(7) && !at(8) && !at(9) && !at(10)
        val b = !at(0) && !at(1) && !at(2) && !at(3) && at(4) &&
            !at(5) && at(6) && at(7) && at(8) && !at(9) && at(10)
        return a || b
    }

    private class BitBuffer(capacityBits: Int) {
        private val bytes = ByteArray((capacityBits + 7) / 8)
        var bitLength: Int = 0
            private set

        fun append(value: Int, count: Int) {
            for (i in count - 1 downTo 0) {
                if (((value ushr i) and 1) == 1) {
                    val idx = bitLength ushr 3
                    bytes[idx] = (bytes[idx].toInt() or (1 shl (7 - (bitLength and 7)))).toByte()
                }
                bitLength++
            }
        }

        fun toByteArray(): ByteArray = bytes
    }
}
