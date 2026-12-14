package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.annotation.DrawableRes
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import kotlin.math.roundToInt

enum class TopDropAction {
    REMOVE,
    APP_INFO,
    UNINSTALL
}

/**
 * Floating top action bar shown during active drags so users can drop an item onto
 * Remove, App Info, or Uninstall while keeping the bottom Dock visible and unobstructed.
 */
class TopDragDropZoneBar @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : LinearLayout(context, attrs) {

    private data class PillSlot(
        val action: TopDropAction,
        val container: LinearLayout,
        val iconView: ImageView,
        val labelView: TextView,
        val isDestructive: Boolean
    )

    private val pills = ArrayList<PillSlot>(3)
    private val removeSlot: PillSlot
    private val appInfoSlot: PillSlot
    private val uninstallSlot: PillSlot

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var hoveredAction: TopDropAction? = null
    private var topInsetPx: Int = 0
    private var isShown: Boolean = false
    private val winLoc = IntArray(2)

    init {
        orientation = HORIZONTAL
        gravity = Gravity.CENTER
        clipChildren = false
        clipToPadding = false
        visibility = GONE
        alpha = 0f
        elevation = dp(24).toFloat()
        setPadding(dp(12), dp(8), dp(12), dp(8))

        removeSlot = createPill(TopDropAction.REMOVE, R.drawable.ic_close, "Remove", isDestructive = true)
        appInfoSlot = createPill(TopDropAction.APP_INFO, R.drawable.ic_info, "App Info", isDestructive = false)
        uninstallSlot = createPill(TopDropAction.UNINSTALL, R.drawable.ic_delete, "Uninstall", isDestructive = true)

        pills += removeSlot
        pills += appInfoSlot
        pills += uninstallSlot

        pills.forEachIndexed { idx, slot ->
            addView(
                slot.container,
                LayoutParams(LayoutParams.WRAP_CONTENT, dp(48)).apply {
                    if (idx > 0) marginStart = dp(10)
                }
            )
        }
        applyPalette(palette)
    }

    private fun createPill(
        action: TopDropAction,
        @DrawableRes iconRes: Int,
        label: String,
        isDestructive: Boolean
    ): PillSlot {
        val box = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER
            minimumHeight = dp(48)
            setPadding(dp(14), dp(8), dp(16), dp(8))
            contentDescription = label
        }
        val iv = ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, iconRes)?.mutate())
            scaleType = ImageView.ScaleType.CENTER_INSIDE
        }
        val tv = TextView(context).apply {
            text = label
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            maxLines = 1
        }
        box.addView(iv, LayoutParams(dp(18), dp(18)).apply { marginEnd = dp(6) })
        box.addView(tv, LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        return PillSlot(action, box, iv, tv, isDestructive)
    }

    fun applyTopInset(insetPx: Int) {
        topInsetPx = insetPx
        setPadding(dp(12), insetPx + dp(8), dp(12), dp(8))
    }

    fun applyPalette(newPalette: OrbitPalette) {
        palette = newPalette
        renderPillStyles()
    }

    fun show(
        showRemove: Boolean = true,
        showAppInfo: Boolean = false,
        showUninstall: Boolean = false,
        removeLabel: String = "Remove"
    ) {
        removeSlot.labelView.text = removeLabel
        removeSlot.container.contentDescription = removeLabel
        removeSlot.container.visibility = if (showRemove) VISIBLE else GONE
        appInfoSlot.container.visibility = if (showAppInfo) VISIBLE else GONE
        uninstallSlot.container.visibility = if (showUninstall) VISIBLE else GONE

        val anyVisible = showRemove || showAppInfo || showUninstall
        if (!anyVisible) {
            hide()
            return
        }

        hoveredAction = null
        renderPillStyles()
        if (!isShown) {
            isShown = true
            visibility = VISIBLE
            translationY = -dp(44).toFloat()
            alpha = 0f
            SpringPhysics.animate(
                this,
                DynamicAnimation.TRANSLATION_Y,
                0f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
            SpringPhysics.animate(
                this,
                DynamicAnimation.ALPHA,
                1f,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
        }
    }

    fun hide() {
        if (!isShown && visibility != VISIBLE) return
        isShown = false
        hoveredAction = null
        pills.forEach { slot ->
            SpringPhysics.cancel(slot.container, DynamicAnimation.SCALE_X)
            SpringPhysics.cancel(slot.container, DynamicAnimation.SCALE_Y)
            slot.container.scaleX = 1f
            slot.container.scaleY = 1f
        }
        SpringPhysics.cancel(this, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(this, DynamicAnimation.ALPHA)
        visibility = GONE
        alpha = 0f
        translationY = 0f
    }

    fun currentHoveredAction(): TopDropAction? = hoveredAction

    fun updateHover(windowX: Float, windowY: Float): TopDropAction? {
        if (!isShown || visibility != VISIBLE) return null
        getLocationInWindow(winLoc)
        val barTop = winLoc[1] - dp(12)
        val barBottom = winLoc[1] + height + dp(24)
        var nextHovered: TopDropAction? = null

        if (windowY in barTop.toFloat()..barBottom.toFloat()) {
            val padX = dp(10).toFloat()
            for (slot in pills) {
                if (slot.container.visibility != VISIBLE) continue
                slot.container.getLocationInWindow(winLoc)
                val left = winLoc[0] - padX
                val right = winLoc[0] + slot.container.width + padX
                if (windowX in left..right) {
                    nextHovered = slot.action
                    break
                }
            }
        }

        if (nextHovered != hoveredAction) {
            hoveredAction = nextHovered
            if (nextHovered != null) {
                OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
            }
            renderPillStyles()
        }
        return hoveredAction
    }

    private fun renderPillStyles() {
        val idleBg = (0xE6 shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF)
        val idleStroke = (0x50 shl 24) or (palette.outlineVariant and 0x00FFFFFF)

        for (slot in pills) {
            val hovered = slot.action == hoveredAction
            val fill = when {
                hovered && slot.isDestructive -> palette.errorContainer
                hovered -> palette.primaryContainer
                else -> idleBg
            }
            val fg = when {
                hovered && slot.isDestructive -> palette.onErrorContainer
                hovered -> palette.onPrimaryContainer
                slot.isDestructive -> palette.error
                else -> palette.onSurface
            }
            val stroke = when {
                hovered && slot.isDestructive -> palette.error
                hovered -> palette.primary
                else -> idleStroke
            }
            slot.container.background = GradientDrawable().apply {
                cornerRadius = dp(24).toFloat()
                setColor(fill)
                setStroke(dp(if (hovered) 2 else 1), stroke)
            }
            slot.labelView.setTextColor(fg)
            slot.iconView.setColorFilter(fg)
            val targetScale = if (hovered) 1.07f else 1f
            SpringPhysics.animate(
                slot.container,
                DynamicAnimation.SCALE_X,
                targetScale,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
            SpringPhysics.animate(
                slot.container,
                DynamicAnimation.SCALE_Y,
                targetScale,
                dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                stiffness = SpringForce.STIFFNESS_MEDIUM
            )
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()
}
