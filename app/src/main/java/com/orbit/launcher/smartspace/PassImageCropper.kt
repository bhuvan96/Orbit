package com.orbit.launcher.smartspace

import android.graphics.Bitmap
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Axis-aligned bounding box in pixel coordinates.
 */
data class CropBox(
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
}

/**
 * Zero-dependency, pure-Kotlin detector that isolates QR codes and high-contrast
 * barcodes inside captured pass screenshots so they render cleanly at full size
 * in Orbit's Wallet-style pass viewer without status-bar or bottom-nav chrome.
 */
object PassImageCropper {

    private const val SCAN_MAX_DIM_PX = 240
    private const val DARK_LUMA_THRESHOLD = 110
    private const val LIGHT_LUMA_THRESHOLD = 175
    private const val QUIET_ZONE_PADDING_FRAC = 0.12f

    /**
     * Scans an 8-bit grayscale [luma] buffer (`width * height`) and returns the
     * tight bounding box (+ quiet zone) of the dominant high-contrast QR/barcode block,
     * or `null` when no clear code block is found.
     */
    fun detectCodeRegion(luma: ByteArray, width: Int, height: Int): CropBox? {
        if (width < 48 || height < 48 || luma.size < width * height) return null

        val roiLeft = (width * 0.04f).roundToInt().coerceIn(0, width - 1)
        val roiRight = (width * 0.96f).roundToInt().coerceIn(roiLeft + 1, width)
        val roiTop = (height * 0.08f).roundToInt().coerceIn(0, height - 1)
        val roiBottom = (height * 0.88f).roundToInt().coerceIn(roiTop + 1, height)

        val cellSize = max(4, min(width, height) / 36)
        val gridCols = ((roiRight - roiLeft) + cellSize - 1) / cellSize
        val gridRows = ((roiBottom - roiTop) + cellSize - 1) / cellSize
        if (gridCols < 3 || gridRows < 3) return null

        val candidate = BooleanArray(gridCols * gridRows)
        val cellTransitions = IntArray(gridCols * gridRows)

        for (gr in 0 until gridRows) {
            val yStart = roiTop + gr * cellSize
            val yEnd = min(roiBottom, yStart + cellSize)
            for (gc in 0 until gridCols) {
                val xStart = roiLeft + gc * cellSize
                val xEnd = min(roiRight, xStart + cellSize)

                var count = 0
                var dark = 0
                var light = 0
                var transitions = 0

                for (y in yStart until yEnd) {
                    val rowOff = y * width
                    var prevDark = false
                    var prevLight = false
                    for (x in xStart until xEnd) {
                        val v = luma[rowOff + x].toInt() and 0xFF
                        val isDark = v <= DARK_LUMA_THRESHOLD
                        val isLight = v >= LIGHT_LUMA_THRESHOLD
                        if (isDark) dark++
                        if (isLight) light++
                        if (x > xStart && ((isDark && prevLight) || (isLight && prevDark))) {
                            transitions++
                        }
                        if (y > yStart) {
                            val above = luma[(y - 1) * width + x].toInt() and 0xFF
                            if ((isDark && above >= LIGHT_LUMA_THRESHOLD) ||
                                (isLight && above <= DARK_LUMA_THRESHOLD)
                            ) {
                                transitions++
                            }
                        }
                        prevDark = isDark
                        prevLight = isLight
                        count++
                    }
                }

                if (count <= 0) continue
                val darkFrac = dark.toFloat() / count
                val lightFrac = light.toFloat() / count
                val transitionDensity = transitions.toFloat() / (count * 2f)
                val idx = gr * gridCols + gc
                if (darkFrac in 0.12f..0.88f &&
                    lightFrac in 0.12f..0.88f &&
                    transitionDensity >= 0.12f
                ) {
                    candidate[idx] = true
                    cellTransitions[idx] = transitions
                }
            }
        }

        // 8-connected BFS across candidate blocks
        val visited = BooleanArray(gridCols * gridRows)
        val queue = IntArray(gridCols * gridRows)
        var bestScore = -1f
        var bestBox: CropBox? = null

        for (startIdx in candidate.indices) {
            if (!candidate[startIdx] || visited[startIdx]) continue
            var head = 0
            var tail = 0
            queue[tail++] = startIdx
            visited[startIdx] = true

            var minGc = Int.MAX_VALUE
            var maxGc = Int.MIN_VALUE
            var minGr = Int.MAX_VALUE
            var maxGr = Int.MIN_VALUE
            var totalTrans = 0
            var cellCount = 0

            while (head < tail) {
                val cur = queue[head++]
                val gr = cur / gridCols
                val gc = cur % gridCols
                if (gc < minGc) minGc = gc
                if (gc > maxGc) maxGc = gc
                if (gr < minGr) minGr = gr
                if (gr > maxGr) maxGr = gr
                totalTrans += cellTransitions[cur]
                cellCount++

                for (dr in -1..1) {
                    for (dc in -1..1) {
                        if (dr == 0 && dc == 0) continue
                        val nr = gr + dr
                        val nc = gc + dc
                        if (nr !in 0 until gridRows || nc !in 0 until gridCols) continue
                        val nIdx = nr * gridCols + nc
                        if (candidate[nIdx] && !visited[nIdx]) {
                            visited[nIdx] = true
                            queue[tail++] = nIdx
                        }
                    }
                }
            }

            if (cellCount < 4) continue
            val rawLeft = roiLeft + minGc * cellSize
            val rawTop = roiTop + minGr * cellSize
            val rawRight = min(roiRight, roiLeft + (maxGc + 1) * cellSize)
            val rawBottom = min(roiBottom, roiTop + (maxGr + 1) * cellSize)
            val boxW = rawRight - rawLeft
            val boxH = rawBottom - rawTop

            if (boxW < width * 0.22f || boxH < height * 0.10f) continue

            val aspect = boxW.toFloat() / max(1, boxH).toFloat()
            val shapeBonus = when {
                aspect in 0.65f..1.55f -> 1.6f
                aspect in 1.55f..4.50f -> 1.25f
                else -> 0.55f
            }

            val cx = (rawLeft + rawRight) * 0.5f / width.toFloat()
            val cy = (rawTop + rawBottom) * 0.5f / height.toFloat()
            val centerDist = abs(cx - 0.5f) + abs(cy - 0.45f)
            val centerBonus = (1.35f - centerDist).coerceIn(0.6f, 1.35f)

            val padX = (boxW * QUIET_ZONE_PADDING_FRAC).roundToInt()
            val padY = (boxH * QUIET_ZONE_PADDING_FRAC).roundToInt()
            val paddedLeft = (rawLeft - padX).coerceIn(0, width - 1)
            val paddedTop = (rawTop - padY).coerceIn(0, height - 1)
            val paddedRight = (rawRight + padX).coerceIn(paddedLeft + 1, width)
            val paddedBottom = (rawBottom + padY).coerceIn(paddedTop + 1, height)

            val areaFrac = ((paddedRight - paddedLeft) * (paddedBottom - paddedTop)).toFloat() /
                (width * height).toFloat()
            if (areaFrac < 0.05f || areaFrac > 0.72f) continue

            val score = totalTrans * shapeBonus * centerBonus
            if (score > bestScore) {
                bestScore = score
                bestBox = CropBox(paddedLeft, paddedTop, paddedRight, paddedBottom)
            }
        }

        return bestBox
    }

    /**
     * Detects and crops the QR/barcode region from [source], returning a newly allocated cropped
     * bitmap or `null` if no isolated code region is found (caller owns recycling the returned bitmap).
     */
    fun cropPassCodeBitmap(source: Bitmap): Bitmap? {
        if (source.isRecycled || source.width < 64 || source.height < 64) return null

        val maxDim = max(source.width, source.height)
        val scale = if (maxDim > SCAN_MAX_DIM_PX) {
            SCAN_MAX_DIM_PX.toFloat() / maxDim.toFloat()
        } else {
            1f
        }
        val scanW = (source.width * scale).roundToInt().coerceAtLeast(48)
        val scanH = (source.height * scale).roundToInt().coerceAtLeast(48)

        val scanBmp = if (scanW == source.width && scanH == source.height) {
            source
        } else {
            Bitmap.createScaledBitmap(source, scanW, scanH, true)
        }

        return try {
            val pixels = IntArray(scanW * scanH)
            scanBmp.getPixels(pixels, 0, scanW, 0, 0, scanW, scanH)
            val luma = ByteArray(pixels.size)
            for (i in pixels.indices) {
                val c = pixels[i]
                val r = (c ushr 16) and 0xFF
                val g = (c ushr 8) and 0xFF
                val b = c and 0xFF
                luma[i] = ((r * 77 + g * 150 + b * 29) ushr 8).toByte()
            }
            val box = detectCodeRegion(luma, scanW, scanH) ?: return null
            val scaleX = source.width.toFloat() / scanW.toFloat()
            val scaleY = source.height.toFloat() / scanH.toFloat()
            val left = (box.left * scaleX).roundToInt().coerceIn(0, source.width - 2)
            val top = (box.top * scaleY).roundToInt().coerceIn(0, source.height - 2)
            val right = (box.right * scaleX).roundToInt().coerceIn(left + 1, source.width)
            val bottom = (box.bottom * scaleY).roundToInt().coerceIn(top + 1, source.height)
            Bitmap.createBitmap(source, left, top, right - left, bottom - top)
        } finally {
            if (scanBmp !== source && !scanBmp.isRecycled) {
                scanBmp.recycle()
            }
        }
    }
}
