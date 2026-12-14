package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import kotlin.math.roundToInt

/**
 * Compact horizontal page indicator pill bar shown above the persistent Dock
 * whenever Orbit has more than one Home screen. Tapping a dot jumps to that screen.
 */
class PageIndicatorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private var pageCount = 1
    private var selectedIndex = 0
    private var palette: OrbitPalette = OrbitTheme.resolve(context)

    var onPageSelected: ((Int) -> Unit)? = null

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        setPadding(dp(8), dp(4), dp(8), dp(6))
        visibility = GONE
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        rebuild()
    }

    fun setState(count: Int, selected: Int) {
        val safeCount = count.coerceAtLeast(1)
        val safeSel = selected.coerceIn(0, safeCount - 1)
        if (safeCount == pageCount && safeSel == selectedIndex) return
        pageCount = safeCount
        selectedIndex = safeSel
        rebuild()
    }

    private fun rebuild() {
        if (pageCount <= 1) {
            visibility = GONE
            removeAllViews()
            return
        }
        visibility = VISIBLE
        removeAllViews()

        val activeColor = if (palette.isDarkWallpaperText) palette.primary else Color.WHITE
        val inactiveColor = if (palette.isDarkWallpaperText) {
            (0x55 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF)
        } else {
            0x66FFFFFF
        }

        for (i in 0 until pageCount) {
            val isCurrent = i == selectedIndex
            val dot = View(context).apply {
                layoutParams = LayoutParams(
                    if (isCurrent) dp(18) else dp(6),
                    dp(6)
                ).apply {
                    if (i > 0) marginStart = dp(8)
                }
                background = GradientDrawable().apply {
                    cornerRadius = dp(4).toFloat()
                    setColor(if (isCurrent) activeColor else inactiveColor)
                }
                setOnClickListener { onPageSelected?.invoke(i) }
            }
            addView(dot)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
