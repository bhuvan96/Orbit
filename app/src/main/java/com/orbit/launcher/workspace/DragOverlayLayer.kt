package com.orbit.launcher.workspace

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.LinearInterpolator
import android.widget.FrameLayout
import android.widget.TextView
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.dp

/**
 * Edge hover indicator pill drawn on the left/right edges during cross-page dragging.
 */
internal class EdgeFlipPillView(
    context: Context,
    private val isLeftEdge: Boolean
) : FrameLayout(context) {
    private val progressFill = View(context)
    private val labelView = TextView(context)
    private var progress: Float = 0f
    private var palette: OrbitPalette = OrbitTheme.resolve(context)

    init {
        clipChildren = true
        clipToOutline = true
        addView(progressFill, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        labelView.apply {
            textSize = 11.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(4), context.dp(12), context.dp(4), context.dp(12))
        }
        addView(labelView, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        applyPalette(palette)
    }

    fun setLabel(text: String) {
        labelView.text = text
    }

    fun setProgress(value: Float) {
        progress = value.coerceIn(0f, 1f)
        progressFill.pivotY = height.toFloat()
        progressFill.scaleY = progress
        progressFill.alpha = if (progress > 0.01f) 0.55f else 0f
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        val bgColor = (0xCC shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val r = context.dp(18).toFloat()
        val radii = if (isLeftEdge) {
            floatArrayOf(0f, 0f, r, r, r, r, 0f, 0f)
        } else {
            floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
        }
        background = GradientDrawable().apply {
            cornerRadii = radii
            setColor(bgColor)
            setStroke(context.dp(1), (0x88 shl 24) or (palette.primary and 0x00FFFFFF))
        }
        progressFill.setBackgroundColor(palette.primary)
        labelView.setTextColor(palette.onSurface)
    }
}

/**
 * Generates composite drag-ghost bitmaps for multi-item batch stacks and new widget previews.
 */
internal object DragOverlayBitmaps {
    fun buildBatchStackBitmap(
        context: Context,
        palette: OrbitPalette,
        lead: Bitmap,
        count: Int
    ): Bitmap {
        val pad = context.dp(12)
        val outW = lead.width + pad * 2
        val outH = lead.height + pad * 2
        val out = Bitmap.createBitmap(outW, outH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val cardPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (0xCC shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        }
        val r = context.dp(18).toFloat()
        canvas.save()
        canvas.rotate(-7f, outW * 0.5f, outH * 0.5f)
        canvas.drawRoundRect(RectF(pad * 0.4f, pad * 0.7f, outW - pad * 1.4f, outH - pad * 0.9f), r, r, cardPaint)
        canvas.restore()

        canvas.save()
        canvas.rotate(6f, outW * 0.5f, outH * 0.5f)
        canvas.drawRoundRect(RectF(pad * 1.3f, pad * 0.9f, outW - pad * 0.5f, outH - pad * 0.7f), r, r, cardPaint)
        canvas.restore()

        canvas.drawBitmap(lead, pad.toFloat(), pad.toFloat(), null)

        val badgeR = context.dp(12).toFloat()
        val cx = outW - badgeR - context.dp(2)
        val cy = badgeR + context.dp(2)
        val badgeBg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = palette.primary }
        canvas.drawCircle(cx, cy, badgeR, badgeBg)
        val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = palette.onPrimary
            textSize = context.dp(12).toFloat()
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            textAlign = Paint.Align.CENTER
        }
        val baseline = cy - (txtPaint.descent() + txtPaint.ascent()) * 0.5f
        canvas.drawText(count.toString(), cx, baseline, txtPaint)
        return out
    }

    fun buildNewWidgetGhostBitmap(
        context: Context,
        palette: OrbitPalette,
        preview: Bitmap?,
        w: Int,
        h: Int,
        colSpan: Int,
        rowSpan: Int
    ): Bitmap {
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        val radius = context.dp(24).toFloat()
        val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = (0xE8 shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        }
        val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = context.dp(2).toFloat()
            color = palette.primary
        }
        val insetStroke = context.dp(2).toFloat()
        val rect = RectF(insetStroke, insetStroke, w - insetStroke, h - insetStroke)
        canvas.drawRoundRect(rect, radius, radius, bgPaint)
        if (preview != null && !preview.isRecycled) {
            val inset = context.dp(8).toFloat()
            val availW = (w - inset * 2).coerceAtLeast(1f)
            val availH = (h - inset * 2).coerceAtLeast(1f)
            val scale = minOf(availW / preview.width.coerceAtLeast(1), availH / preview.height.coerceAtLeast(1))
            val dw = preview.width * scale
            val dh = preview.height * scale
            val dst = RectF((w - dw) * 0.5f, (h - dh) * 0.5f, (w + dw) * 0.5f, (h + dh) * 0.5f)
            canvas.drawBitmap(preview, null, dst, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        } else {
            val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = palette.onSurface
                textSize = context.dp(14).toFloat()
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                textAlign = Paint.Align.CENTER
            }
            val cy = h * 0.5f - (txtPaint.descent() + txtPaint.ascent()) * 0.5f
            canvas.drawText("${colSpan}×${rowSpan} Widget", w * 0.5f, cy, txtPaint)
        }
        canvas.drawRoundRect(rect, radius, radius, strokePaint)
        return out
    }
}

/**
 * Manages the horizontal edge auto-scroll pill hints and progress animation for cross-screen drags.
 */
internal class DragAutoScrollHelper(
    private val leftPill: EdgeFlipPillView,
    private val rightPill: EdgeFlipPillView
) {
    private var progressAnim: ValueAnimator? = null

    fun hideAll() {
        cancelProgress()
        leftPill.visibility = FrameLayout.GONE
        rightPill.visibility = FrameLayout.GONE
    }

    fun showDirection(dir: Int, rightLabel: String?, durationMs: Long) {
        cancelProgress()
        leftPill.visibility = if (dir < 0) FrameLayout.VISIBLE else FrameLayout.GONE
        if (dir > 0) {
            if (rightLabel != null) rightPill.setLabel(rightLabel)
            rightPill.visibility = FrameLayout.VISIBLE
        } else {
            rightPill.visibility = FrameLayout.GONE
        }
        if (dir != 0) {
            val target = if (dir < 0) leftPill else rightPill
            target.setProgress(0f)
            progressAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = durationMs.coerceAtLeast(120L)
                interpolator = LinearInterpolator()
                addUpdateListener { va -> target.setProgress(va.animatedValue as Float) }
                start()
            }
        }
    }

    fun cancelProgress() {
        progressAnim?.cancel()
        progressAnim = null
        leftPill.setProgress(0f)
        rightPill.setProgress(0f)
    }
}
