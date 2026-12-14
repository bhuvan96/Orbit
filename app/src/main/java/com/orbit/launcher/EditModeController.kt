package com.orbit.launcher

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import kotlin.math.roundToInt

/**
 * Pure JVM-testable bounded LIFO undo stack for Home screen edit mode sessions.
 */
internal class EditModeUndoStack(
    private val maxSnapshots: Int = DEFAULT_MAX_SNAPSHOTS
) {
    private val deque = ArrayDeque<OrbitLayout>()

    val canUndo: Boolean get() = deque.isNotEmpty()
    val size: Int get() = deque.size

    fun push(snapshot: OrbitLayout) {
        if (maxSnapshots <= 0) return
        deque.addLast(snapshot)
        while (deque.size > maxSnapshots) {
            deque.removeFirst()
        }
    }

    fun pop(): OrbitLayout? = deque.removeLastOrNull()

    fun clear() {
        deque.clear()
    }

    companion object {
        const val DEFAULT_MAX_SNAPSHOTS = 15
    }
}

/**
 * Floating bottom action bar shown in place of the Dock during Home edit mode.
 */
internal class EditModeBottomBar(
    private val context: Context,
    private val onAddApps: () -> Unit,
    private val onAddWidgets: () -> Unit,
    private val onWallpaperAndStyle: () -> Unit
) {
    private val actionViews = ArrayList<Triple<LinearLayout, ImageView, TextView>>(3)

    val view: LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(10), dp(8), dp(10), dp(8))
        visibility = View.GONE
    }

    init {
        val actions = listOf(
            Triple(R.drawable.ic_apps, "Add apps", onAddApps),
            Triple(R.drawable.ic_widgets, "Add widgets", onAddWidgets),
            Triple(R.drawable.ic_wallpaper, "Wallpaper & Style", onWallpaperAndStyle)
        )

        actions.forEach { (iconRes, title, onClick) ->
            val btn = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(6), dp(9), dp(6), dp(9))
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                    onClick()
                }
            }
            val icon = ImageView(context).apply {
                setImageResource(iconRes)
            }
            val label = TextView(context).apply {
                text = title
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            btn.addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)))
            btn.addView(
                label,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = dp(5)
                }
            )
            view.addView(
                btn,
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginStart = dp(3)
                    marginEnd = dp(3)
                }
            )
            actionViews += Triple(btn, icon, label)
        }

        applyPalette(OrbitTheme.resolve(context))
    }

    fun applyPalette(palette: OrbitPalette) {
        val dockAlpha = if (palette.isNightMode) 0xB8 else 0xD2
        view.background = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            setColor((dockAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            setStroke(dp(1), (0x28 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        actionViews.forEachIndexed { idx, (btn, icon, label) ->
            val tint = if (idx == 0) palette.primary else palette.onSurface
            val cardColor = (0x1A shl 24) or (tint and 0x00FFFFFF)
            btn.background = OrbitUi.rippleCard(cardColor, dp(18).toFloat(), palette)
            icon.setColorFilter(tint)
            label.setTextColor(palette.onSurface)
        }
    }

    fun syncChromeVisibility(
        placingWidget: Boolean,
        inEditMode: Boolean,
        dockView: View,
        pageIndicatorView: View
    ) {
        when {
            placingWidget -> {
                dockView.visibility = View.GONE
                view.visibility = View.GONE
                pageIndicatorView.visibility = View.GONE
            }
            inEditMode -> {
                dockView.visibility = View.GONE
                view.visibility = View.VISIBLE
                pageIndicatorView.visibility = View.VISIBLE
            }
            else -> {
                dockView.visibility = View.VISIBLE
                view.visibility = View.GONE
                pageIndicatorView.visibility = View.VISIBLE
            }
        }
    }

    private fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()
}
