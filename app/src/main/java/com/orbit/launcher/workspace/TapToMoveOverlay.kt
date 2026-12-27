package com.orbit.launcher.workspace

import com.orbit.launcher.R
import com.orbit.launcher.ui.dp
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import kotlin.math.roundToInt

/**
 * Android 17-inspired Tap-to-Move precision placement overlay.
 * Renders glowing open-cell targets directly over the current Home screen grid
 * plus a bottom Page Jump Pill Strip (Screen 1..N, + New, Dock) so users can move
 * a single item or multi-select batch across screens with effortless single taps.
 */
class TapToMoveOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private val headerBar = LinearLayout(context)
    private val headerTitle = TextView(context)
    private val cancelBtn = TextView(context)
    private val cellLayer = FrameLayout(context)
    private val pageStripScroll = HorizontalScrollView(context)
    private val pageStripRow = LinearLayout(context)

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var topInsetPx: Int = 0
    private var bottomInsetPx: Int = 0
    private var active: Boolean = false
    private var allowDockTarget: Boolean = true
    private var activePageIndex: Int = 0
    private var pageCount: Int = 1

    var onSelectSlot: ((pageIndex: Int, slotIndex: Int) -> Unit)? = null
    var onSelectDock: (() -> Unit)? = null
    var onSwitchPage: ((targetPageIndex: Int, createNew: Boolean) -> Unit)? = null
    var onCancel: (() -> Unit)? = null

    val isActive: Boolean get() = active

    init {
        visibility = GONE
        isClickable = true
        isFocusable = true
        elevation = dp(24).toFloat()

        addView(cellLayer, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        headerBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(16), dp(10), dp(12), dp(10))
            elevation = dp(8).toFloat()
        }
        headerTitle.apply {
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
        }
        cancelBtn.apply {
            text = context.getString(R.string.action_cancel)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minimumWidth = dp(48)
            minimumHeight = dp(48)
            setPadding(dp(14), dp(8), dp(14), dp(8))
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                dismiss()
                onCancel?.invoke()
            }
        }
        headerBar.addView(
            headerTitle,
            LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = dp(8) }
        )
        headerBar.addView(
            cancelBtn,
            LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(40))
        )
        addView(
            headerBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
            }
        )

        pageStripScroll.apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
            setPadding(dp(16), dp(8), dp(16), dp(8))
        }
        pageStripRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        pageStripScroll.addView(
            pageStripRow,
            LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT)
        )
        addView(
            pageStripScroll,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        )

        applyPalette(palette)
    }

    fun applyInsets(topPx: Int, bottomPx: Int) {
        topInsetPx = topPx
        bottomInsetPx = bottomPx
        (headerBar.layoutParams as LayoutParams).topMargin = topPx + dp(10)
        (pageStripScroll.layoutParams as LayoutParams).bottomMargin = bottomPx + dp(16)
        requestLayout()
    }

    fun applyPalette(newPalette: OrbitPalette) {
        palette = newPalette
        setBackgroundColor(if (palette.isNightMode) 0x38000000 else 0x22000000)
        headerBar.background = GradientDrawable().apply {
            cornerRadius = dp(24).toFloat()
            setColor((0xEE shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            setStroke(dp(1), (0x55 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        headerTitle.setTextColor(palette.onSurface)
        cancelBtn.background = OrbitUi.rippleCard(
            fillColor = palette.surfaceContainerHighest,
            radiusPx = dp(20).toFloat(),
            palette = palette
        )
        cancelBtn.setTextColor(palette.onSurface)
        if (active) {
            renderPageStrip()
        }
    }

    fun show(
        label: String,
        currentPageIndex: Int,
        totalPages: Int,
        allowDock: Boolean,
        openSlots: List<Pair<Int, DragSlotRect>>,
        allCellSlots: List<Pair<Int, DragSlotRect>>
    ) {
        active = true
        activePageIndex = currentPageIndex
        pageCount = totalPages
        allowDockTarget = allowDock
        headerTitle.text = "Tap an open spot to place $label"

        renderOpenCells(openSlots.ifEmpty { allCellSlots }, isFallbackAll = openSlots.isEmpty())
        renderPageStrip()

        if (visibility != VISIBLE) {
            visibility = VISIBLE
            alpha = 0f
            SpringPhysics.animate(this, DynamicAnimation.ALPHA, 1f, stiffness = SpringForce.STIFFNESS_MEDIUM)
        }
        bringToFront()
    }

    fun updateGridSlots(
        currentPageIndex: Int,
        totalPages: Int,
        openSlots: List<Pair<Int, DragSlotRect>>,
        allCellSlots: List<Pair<Int, DragSlotRect>>
    ) {
        if (!active) return
        activePageIndex = currentPageIndex
        pageCount = totalPages
        renderOpenCells(openSlots.ifEmpty { allCellSlots }, isFallbackAll = openSlots.isEmpty())
        renderPageStrip()
    }

    fun dismiss() {
        if (!active && visibility != VISIBLE) return
        active = false
        cellLayer.removeAllViews()
        visibility = GONE
        alpha = 0f
    }

    private fun renderOpenCells(slots: List<Pair<Int, DragSlotRect>>, isFallbackAll: Boolean) {
        cellLayer.removeAllViews()
        val overlayLoc = IntArray(2)
        getLocationInWindow(overlayLoc)
        val inset = dp(6)
        val fill = (0x24 shl 24) or (palette.primary and 0x00FFFFFF)
        val stroke = (0xCC shl 24) or (palette.primary and 0x00FFFFFF)

        for ((slotIdx, winRect) in slots) {
            val left = (winRect.left - overlayLoc[0]).roundToInt() + inset
            val top = (winRect.top - overlayLoc[1]).roundToInt() + inset
            val w = (winRect.width - inset * 2).roundToInt().coerceAtLeast(dp(48))
            val h = (winRect.height - inset * 2).roundToInt().coerceAtLeast(dp(48))

            val cellTarget = TextView(context).apply {
                text = if (isFallbackAll) "Swap" else "+"
                textSize = if (isFallbackAll) 12f else 22f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                setTextColor(palette.primary)
                contentDescription = "Place in slot ${slotIdx + 1}"
                background = GradientDrawable().apply {
                    cornerRadius = dp(20).toFloat()
                    setColor(fill)
                    setStroke(dp(2), stroke, dp(6).toFloat(), dp(4).toFloat())
                }
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val targetPage = activePageIndex
                    dismiss()
                    onSelectSlot?.invoke(targetPage, slotIdx)
                }
            }
            cellLayer.addView(
                cellTarget,
                LayoutParams(w, h).apply {
                    leftMargin = left
                    topMargin = top
                }
            )
        }
    }

    private fun renderPageStrip() {
        pageStripRow.removeAllViews()
        for (i in 0 until pageCount) {
            val isCurrent = i == activePageIndex
            val chip = buildStripPill(
                label = "Screen ${i + 1}",
                highlighted = isCurrent
            ) {
                if (i != activePageIndex) {
                    OrbitUi.haptic(pageStripRow, HapticFeedbackConstants.CLOCK_TICK)
                    onSwitchPage?.invoke(i, false)
                }
            }
            pageStripRow.addView(
                chip,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
                    if (i > 0) marginStart = dp(8)
                }
            )
        }

        if (pageCount < OrbitLayout.MAX_HOME_PAGES) {
            val addPageChip = buildStripPill(label = "+ New Screen", highlighted = false) {
                OrbitUi.haptic(pageStripRow, HapticFeedbackConstants.KEYBOARD_TAP)
                onSwitchPage?.invoke(pageCount, true)
            }
            pageStripRow.addView(
                addPageChip,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
                    marginStart = dp(8)
                }
            )
        }

        if (allowDockTarget) {
            val dockChip = buildStripPill(label = "Pin to Dock", highlighted = false, accentOutline = true) {
                OrbitUi.haptic(pageStripRow, HapticFeedbackConstants.KEYBOARD_TAP)
                dismiss()
                onSelectDock?.invoke()
            }
            pageStripRow.addView(
                dockChip,
                LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
                    marginStart = dp(10)
                }
            )
        }
    }

    private fun buildStripPill(
        label: String,
        highlighted: Boolean,
        accentOutline: Boolean = false,
        onClick: () -> Unit
    ): TextView {
        val fill = if (highlighted) palette.primary else (0xEE shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val fg = if (highlighted) palette.onPrimary else palette.onSurface
        val stroke = when {
            highlighted -> palette.primary
            accentOutline -> palette.primary
            else -> (0x55 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
        }
        return TextView(context).apply {
            text = label
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setTextColor(fg)
            setPadding(dp(16), dp(8), dp(16), dp(8))
            background = OrbitUi.rippleCard(
                fillColor = fill,
                radiusPx = dp(24).toFloat(),
                palette = palette,
                strokeColor = stroke,
                strokePx = dp(if (highlighted || accentOutline) 2 else 1)
            )
            setOnClickListener { onClick() }
        }
    }

}
