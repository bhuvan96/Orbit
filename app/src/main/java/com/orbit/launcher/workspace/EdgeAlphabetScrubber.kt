package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.util.AttributeSet
import android.util.TypedValue
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import kotlin.math.roundToInt

/**
 * Niagara-inspired thumb-zone edge alphabet scrubber (`★ A..Z #`).
 */
class EdgeAlphabetScrubber @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    private var sections: List<Char> = listOf('★') + ('A'..'Z').toList() + '#'
    private var activeIndex = -1
    private var palette: OrbitPalette = OrbitTheme.resolve(context)

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10.5f, resources.displayMetrics)
    }
    private val activePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        textSize = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 12f, resources.displayMetrics)
    }

    var onSectionSelected: ((Char, Float) -> Unit)? = null
    var onScrubEnded: (() -> Unit)? = null

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        textPaint.color = palette.onSurfaceVariant
        activePaint.color = palette.primary
        invalidate()
    }

    fun setAvailableSections(available: List<Char>) {
        if (available.isNotEmpty()) {
            sections = available
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (sections.isEmpty()) return

        val topPad = paddingTop.toFloat()
        val usableH = (height - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
        val step = usableH / sections.size
        val cx = width / 2f

        for (i in sections.indices) {
            val ch = sections[i]
            val p = if (i == activeIndex) activePaint else textPaint
            val cy = topPad + step * i + step * 0.5f - (p.descent() + p.ascent()) / 2f
            canvas.drawText(ch.toString(), cx, cy, p)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (sections.isEmpty()) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_MOVE -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val usableH = (height - paddingTop - paddingBottom).coerceAtLeast(1).toFloat()
                val relY = (event.y - paddingTop).coerceIn(0f, usableH - 1f)
                val idx = ((relY / usableH) * sections.size).toInt().coerceIn(0, sections.lastIndex)
                if (idx != activeIndex) {
                    activeIndex = idx
                    OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                    invalidate()
                }
                onSectionSelected?.invoke(sections[idx], event.y)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                activeIndex = -1
                invalidate()
                onScrubEnded?.invoke()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
