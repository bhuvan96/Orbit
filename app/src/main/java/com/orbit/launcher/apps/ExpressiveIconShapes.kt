package com.orbit.launcher.apps

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.RectF
import android.graphics.drawable.Drawable
import com.orbit.launcher.core.IconShape
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sign
import kotlin.math.sin

/**
 * Material 3 Expressive parametric icon shape geometry & cached Path builder.
 *
 * Pure polygon sampling ([sampleOutline]) runs on standard JVM without Android graphics bindings
 * so unit tests can verify closed geometry, bounds, and symmetry across all 6 expressive shapes.
 */
object ExpressiveIconShapes {

    private data class PathKey(val shape: IconShape, val sizePx: Int)

    private val pathCache = ConcurrentHashMap<PathKey, Path>()

    /**
     * Returns a cached closed [Path] matching [shape] cleanly fitted inside `[0..sizePx]`.
     * Always returns a safe copy or immutable cached instance for concurrent off-UI-thread reads.
     */
    fun getPath(shape: IconShape, sizePx: Int): Path {
        val safeSize = sizePx.coerceIn(16, 512)
        val key = PathKey(shape, safeSize)
        val cached = pathCache.getOrPut(key) { buildPath(shape, safeSize.toFloat()) }
        return Path(cached)
    }

    fun trimMemory() {
        pathCache.clear()
    }

    /**
     * Generates an ordered closed polygon outline `(x, y)` strictly inside `[0f, sizePx]`
     * for any [IconShape]. Used both for vector [Path] construction and JVM geometry tests.
     */
    fun sampleOutline(shape: IconShape, sizePx: Float, samples: Int = 96): List<Pair<Float, Float>> {
        val s = sizePx.coerceAtLeast(1f)
        val half = s * 0.5f
        val count = samples.coerceAtLeast(24)

        return when (shape) {
            IconShape.CIRCLE -> List(count) { i ->
                val theta = (2.0 * PI * i) / count
                val x = (half + half * cos(theta)).toFloat().coerceIn(0f, s)
                val y = (half + half * sin(theta)).toFloat().coerceIn(0f, s)
                x to y
            }

            IconShape.SQUIRCLE -> {
                // Soft continuous superellipse (n = 3.3) matching Orbit's classic 0.315x squircle silhouette
                val exp = 2.0 / 3.3
                List(count) { i ->
                    val theta = (2.0 * PI * i) / count
                    val c = cos(theta)
                    val sn = sin(theta)
                    val x = (half + half * sign(c) * abs(c).pow(exp)).toFloat().coerceIn(0f, s)
                    val y = (half + half * sign(sn) * abs(sn).pow(exp)).toFloat().coerceIn(0f, s)
                    x to y
                }
            }

            IconShape.COOKIE_4 -> {
                // Material 3 Expressive 4-sided scalloped cookie
                List(count) { i ->
                    val theta = (2.0 * PI * i) / count
                    val r = half * (0.915 + 0.085 * cos(4.0 * theta))
                    val x = (half + r * cos(theta)).toFloat().coerceIn(0f, s)
                    val y = (half + r * sin(theta)).toFloat().coerceIn(0f, s)
                    x to y
                }
            }

            IconShape.COOKIE_7 -> {
                // Material 3 Expressive 7-sided scalloped cookie symmetrically anchored at top
                List(count) { i ->
                    val theta = (2.0 * PI * i) / count
                    val r = half * (0.92 + 0.08 * cos(7.0 * (theta + PI / 2.0)))
                    val x = (half + r * cos(theta)).toFloat().coerceIn(0f, s)
                    val y = (half + r * sin(theta)).toFloat().coerceIn(0f, s)
                    x to y
                }
            }

            IconShape.CLOVER -> {
                // Material 3 Expressive 4-leaf organic clover rotated 45 deg
                List(count) { i ->
                    val theta = (2.0 * PI * i) / count
                    val r = half * (0.84 + 0.16 * cos(4.0 * (theta - PI / 4.0)))
                    val x = (half + r * cos(theta)).toFloat().coerceIn(0f, s)
                    val y = (half + r * sin(theta)).toFloat().coerceIn(0f, s)
                    x to y
                }
            }

            IconShape.ARCH -> {
                // Semicircular top dome + softly rounded bottom corners
                val out = ArrayList<Pair<Float, Float>>(count)
                val topSteps = (count * 0.55f).toInt().coerceAtLeast(16)
                // Top semicircle from left (PI) across top (3*PI/2) to right (2*PI)
                for (i in 0..topSteps) {
                    val theta = PI + (PI * i) / topSteps
                    val x = (half + half * cos(theta)).toFloat().coerceIn(0f, s)
                    val y = (half + half * sin(theta)).toFloat().coerceIn(0f, s)
                    out += (x to y)
                }
                val br = s * 0.16f
                // Bottom-right quarter arc
                val cornerSteps = 8
                for (i in 0..cornerSteps) {
                    val theta = (PI / 2.0) * i / cornerSteps
                    val x = ((s - br) + br * cos(theta)).toFloat().coerceIn(0f, s)
                    val y = ((s - br) + br * sin(theta)).toFloat().coerceIn(0f, s)
                    out += (x to y)
                }
                // Bottom-left quarter arc
                for (i in 0..cornerSteps) {
                    val theta = (PI / 2.0) + (PI / 2.0) * i / cornerSteps
                    val x = (br + br * cos(theta)).toFloat().coerceIn(0f, s)
                    val y = ((s - br) + br * sin(theta)).toFloat().coerceIn(0f, s)
                    out += (x to y)
                }
                out
            }
        }
    }

    private fun buildPath(shape: IconShape, sizePx: Float): Path {
        val path = Path()
        when (shape) {
            IconShape.CIRCLE -> {
                val r = sizePx * 0.5f
                path.addCircle(r, r, r, Path.Direction.CW)
            }

            IconShape.ARCH -> {
                val br = sizePx * 0.16f
                path.moveTo(0f, sizePx * 0.5f)
                path.arcTo(RectF(0f, 0f, sizePx, sizePx), 180f, 180f, false)
                path.lineTo(sizePx, sizePx - br)
                path.arcTo(RectF(sizePx - br * 2f, sizePx - br * 2f, sizePx, sizePx), 0f, 90f, false)
                path.lineTo(br, sizePx)
                path.arcTo(RectF(0f, sizePx - br * 2f, br * 2f, sizePx), 90f, 90f, false)
                path.close()
            }

            else -> {
                val pts = sampleOutline(shape, sizePx, samples = 112)
                if (pts.isNotEmpty()) {
                    path.moveTo(pts[0].first, pts[0].second)
                    for (i in 1 until pts.size) {
                        path.lineTo(pts[i].first, pts[i].second)
                    }
                    path.close()
                }
            }
        }
        return path
    }

    /**
     * Renders a crisp vector preview [Drawable] of any [IconShape] for Settings pickers and badges.
     */
    fun previewDrawable(
        shape: IconShape,
        fillColor: Int,
        strokeColor: Int = 0,
        strokeWidthPx: Float = 0f
    ): Drawable = object : Drawable() {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = fillColor
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = strokeColor
            strokeWidth = strokeWidthPx
        }

        override fun draw(canvas: Canvas) {
            val b = bounds
            val side = minOf(b.width(), b.height()).coerceAtLeast(16)
            val inset = if (strokeWidthPx > 0f) strokeWidthPx else 0f
            val innerSide = (side - inset * 2f).toInt().coerceAtLeast(12)
            val path = getPath(shape, innerSide)
            canvas.save()
            canvas.translate(
                b.left + (b.width() - innerSide) * 0.5f,
                b.top + (b.height() - innerSide) * 0.5f
            )
            canvas.drawPath(path, fillPaint)
            if (strokeWidthPx > 0f && strokeColor != 0) {
                canvas.drawPath(path, strokePaint)
            }
            canvas.restore()
        }

        override fun setAlpha(alpha: Int) {
            fillPaint.alpha = alpha
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            fillPaint.colorFilter = colorFilter
        }

        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
