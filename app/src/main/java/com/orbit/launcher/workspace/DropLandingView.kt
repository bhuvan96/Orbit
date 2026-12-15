package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Instant-snap landing indicator hosted inside the Home card's coordinate space.
 * - For 1×1 icons/folders: renders a translucent silhouette (42% alpha) of the dragged icon
 *   centered inside a crisp 2dp Material 3 accent ring matching the icon's squircle geometry.
 * - For multi-cell widgets & 2×2 Large Folders: renders a crisp translucent glass footprint
 *   with a sharp Material 3 accent outline matching the exact span.
 */
internal class DropLandingView(context: Context) : View(context) {

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var silhouetteBitmap: Bitmap? = null
    private var multiCellMode: Boolean = false

    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val silhouettePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        alpha = 108 // ~42% translucent silhouette
    }
    private val outerRect = RectF()
    private val iconRect = RectF()

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        applyPalette(palette)
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val fillAlpha = if (palette.isNightMode) 0x20 else 0x1A
        fillPaint.color = (fillAlpha shl 24) or (palette.primary and 0x00FFFFFF)
        ringPaint.color = (0xE6 shl 24) or (palette.primary and 0x00FFFFFF)
        ringPaint.strokeWidth = dp(2).toFloat()
        invalidate()
    }

    fun setSilhouette(bitmap: Bitmap?, isMultiCell: Boolean) {
        silhouetteBitmap = bitmap
        multiCellMode = isMultiCell
        invalidate()
    }

    fun clearSilhouette() {
        silhouetteBitmap = null
        multiCellMode = false
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 2f || h <= 2f) return

        val strokeHalf = ringPaint.strokeWidth * 0.5f
        if (multiCellMode) {
            outerRect.set(strokeHalf, strokeHalf, w - strokeHalf, h - strokeHalf)
            val radius = dp(24).toFloat()
            canvas.drawRoundRect(outerRect, radius, radius, fillPaint)
            canvas.drawRoundRect(outerRect, radius, radius, ringPaint)
            val bmp = silhouetteBitmap
            if (bmp != null && !bmp.isRecycled) {
                val pad = dp(8).toFloat()
                val availW = (w - pad * 2f).coerceAtLeast(1f)
                val availH = (h - pad * 2f).coerceAtLeast(1f)
                val scale = min(availW / bmp.width.coerceAtLeast(1), availH / bmp.height.coerceAtLeast(1))
                val drawW = bmp.width * scale
                val drawH = bmp.height * scale
                iconRect.set(
                    (w - drawW) * 0.5f,
                    (h - drawH) * 0.5f,
                    (w + drawW) * 0.5f,
                    (h + drawH) * 0.5f
                )
                silhouettePaint.alpha = 84
                canvas.drawBitmap(bmp, null, iconRect, silhouettePaint)
            }
            return
        }

        // 1×1 icon/folder cell: align the squircle ring tightly with the 59dp icon region
        val iconRingSide = min(w - dp(4), min(h - dp(4), dp(64).toFloat())).coerceAtLeast(dp(44).toFloat())
        val left = (w - iconRingSide) * 0.5f
        val top = dp(4).toFloat().coerceAtMost((h - iconRingSide).coerceAtLeast(0f) * 0.5f)
        outerRect.set(
            left + strokeHalf,
            top + strokeHalf,
            left + iconRingSide - strokeHalf,
            top + iconRingSide - strokeHalf
        )
        val radius = iconRingSide * 0.30f
        canvas.drawRoundRect(outerRect, radius, radius, fillPaint)

        val bmp = silhouetteBitmap
        if (bmp != null && !bmp.isRecycled) {
            val inset = dp(4).toFloat()
            val innerSide = (iconRingSide - inset * 2f).coerceAtLeast(16f)
            val scale = min(innerSide / bmp.width.coerceAtLeast(1), innerSide / bmp.height.coerceAtLeast(1))
            val drawW = bmp.width * scale
            val drawH = bmp.height * scale
            val cx = outerRect.centerX()
            val cy = outerRect.centerY()
            iconRect.set(cx - drawW * 0.5f, cy - drawH * 0.5f, cx + drawW * 0.5f, cy + drawH * 0.5f)
            silhouettePaint.alpha = 112
            canvas.drawBitmap(bmp, null, iconRect, silhouettePaint)
        }

        canvas.drawRoundRect(outerRect, radius, radius, ringPaint)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
