package com.orbit.launcher.apps

import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * Deterministic, offline, off-UI-thread silhouette extractor for Universal Auto-Monochrome icons.
 *
 * Operates on raw ARGB pixel arrays so the algorithm is 100% deterministic, zero-network, and
 * directly verifiable on the JVM without Android Bitmap allocations.
 */
object AutoMonochromeEngine {

    /**
     * Extracts a clean single-channel alpha mask (`0..255` per pixel) representing the foreground
     * glyph of an app icon, isolating it from solid or gradient backgrounds.
     */
    fun extractSilhouetteAlpha(pixels: IntArray, width: Int, height: Int): IntArray {
        val total = width * height
        if (total <= 0 || pixels.size < total) return IntArray(0)

        // 1. Sample 8 border probes inset by 10% to inspect whether the source already has
        //    a transparent background (typical of AdaptiveIconDrawable.foreground layers).
        val insetX = (width * 0.10f).roundToInt().coerceIn(0, (width - 1).coerceAtLeast(0))
        val insetY = (height * 0.10f).roundToInt().coerceIn(0, (height - 1).coerceAtLeast(0))
        val midX = width / 2
        val midY = height / 2
        val probeCoords = arrayOf(
            insetX to insetY,
            (width - 1 - insetX) to insetY,
            insetX to (height - 1 - insetY),
            (width - 1 - insetX) to (height - 1 - insetY),
            midX to insetY,
            midX to (height - 1 - insetY),
            insetX to midY,
            (width - 1 - insetX) to midY
        )

        var bgAlphaSum = 0
        var bgR = 0.0
        var bgG = 0.0
        var bgB = 0.0
        var opaqueProbes = 0
        for ((px, py) in probeCoords) {
            val c = pixels[py * width + px]
            val a = (c ushr 24) and 0xFF
            bgAlphaSum += a
            if (a >= 120) {
                bgR += ((c ushr 16) and 0xFF)
                bgG += ((c ushr 8) and 0xFF)
                bgB += (c and 0xFF)
                opaqueProbes++
            }
        }
        val avgBorderAlpha = bgAlphaSum / probeCoords.size

        // Case A: Transparent-background foreground layer (most modern adaptive foregrounds).
        if (avgBorderAlpha < 84) {
            val out = IntArray(total)
            var opaqueCount = 0
            for (i in 0 until total) {
                val a = (pixels[i] ushr 24) and 0xFF
                out[i] = a
                if (a >= 96) opaqueCount++
            }
            val coverage = opaqueCount.toFloat() / total.toFloat()
            if (coverage in 0.04f..0.72f) {
                return out
            }
            // If an adaptive foreground fills almost the whole box (some apps draw opaque plates
            // inside foreground), fall through to background-separation extraction below.
        }

        // Case B: Solid or gradient background — separate foreground emblem via perceptual
        // color distance from border background + luminance fallback.
        val refR = if (opaqueProbes > 0) (bgR / opaqueProbes) else 128.0
        val refG = if (opaqueProbes > 0) (bgG / opaqueProbes) else 128.0
        val refB = if (opaqueProbes > 0) (bgB / opaqueProbes) else 128.0

        val distances = FloatArray(total)
        val luminances = FloatArray(total)
        var maxDist = 0f
        var lumSum = 0.0
        var visibleCount = 0

        for (i in 0 until total) {
            val c = pixels[i]
            val a = (c ushr 24) and 0xFF
            if (a < 24) {
                distances[i] = 0f
                luminances[i] = -1f
                continue
            }
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            val dr = r - refR
            val dg = g - refG
            val db = b - refB
            val dist = sqrt(0.30 * dr * dr + 0.59 * dg * dg + 0.11 * db * db).toFloat()
            distances[i] = dist
            if (dist > maxDist) maxDist = dist

            val lum = (0.299f * r + 0.587f * g + 0.114f * b)
            luminances[i] = lum
            lumSum += lum
            visibleCount++
        }

        val out = IntArray(total)
        if (maxDist >= 26f) {
            val lowBand = (maxDist * 0.22f).coerceIn(18f, 44f)
            val highBand = (maxDist * 0.44f).coerceIn(lowBand + 14f, 96f)
            var fgCount = 0
            for (i in 0 until total) {
                val srcA = (pixels[i] ushr 24) and 0xFF
                if (srcA < 24) {
                    out[i] = 0
                    continue
                }
                val t = smoothStep(lowBand, highBand, distances[i])
                val alpha = (t * srcA).roundToInt().coerceIn(0, 255)
                out[i] = alpha
                if (alpha >= 110) fgCount++
            }
            val coverage = fgCount.toFloat() / total.toFloat()
            if (coverage in 0.04f..0.76f) {
                return out
            }
        }

        // Case C: Fallback high-contrast luminance split (for photo/gradient icons where corners
        // vary widely) — pick whichever polarity (bright vs dark) yields a crisp 10%-60% glyph.
        val meanLum = if (visibleCount > 0) (lumSum / visibleCount).toFloat() else 128f
        val brightMask = IntArray(total)
        val darkMask = IntArray(total)
        var brightCount = 0
        var darkCount = 0

        for (i in 0 until total) {
            val lum = luminances[i]
            if (lum < 0f) continue
            val srcA = (pixels[i] ushr 24) and 0xFF
            val bT = smoothStep(meanLum + 8f, meanLum + 38f, lum)
            val dT = smoothStep(meanLum - 8f, meanLum - 38f, lum)
            val bA = (bT * srcA).roundToInt().coerceIn(0, 255)
            val dA = (dT * srcA).roundToInt().coerceIn(0, 255)
            brightMask[i] = bA
            darkMask[i] = dA
            if (bA >= 110) brightCount++
            if (dA >= 110) darkCount++
        }

        val brightCov = brightCount.toFloat() / total.toFloat()
        val darkCov = darkCount.toFloat() / total.toFloat()
        val targetCov = 0.28f
        return if (abs(brightCov - targetCov) <= abs(darkCov - targetCov) && brightCov > 0.03f) {
            brightMask
        } else if (darkCov > 0.03f) {
            darkMask
        } else {
            // Absolute fallback: preserve source alpha cleanly
            IntArray(total) { i -> ((pixels[i] ushr 24) and 0xFF) }
        }
    }

    /**
     * Tints an alpha silhouette array into ARGB pixels using [glyphColor].
     */
    fun tintMask(alphaMask: IntArray, glyphColor: Int): IntArray {
        val rgb = glyphColor and 0x00FFFFFF
        return IntArray(alphaMask.size) { i ->
            val a = alphaMask[i].coerceIn(0, 255)
            (a shl 24) or rgb
        }
    }

    private fun smoothStep(edge0: Float, edge1: Float, x: Float): Float {
        if (edge0 == edge1) return if (x >= edge1) 1f else 0f
        val t = ((x - edge0) / (edge1 - edge0)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }
}
