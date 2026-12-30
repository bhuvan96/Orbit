package com.orbit.launcher.ui

import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import com.orbit.launcher.R
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.smartspace.AudioRouteKind

/**
 * Shared frosted glass, segmented card, touch ripple, scrim, and audio icon helpers.
 */
object OrbitSurfaces {

    fun frostedSurfaceFill(
        palette: OrbitPalette,
        elevated: Boolean = false,
        blurActive: Boolean = OrbitFeedback.blurEnabled
    ): Int {
        val base = if (elevated) palette.surfaceContainerHighest else palette.surfaceContainerHigh
        val blurStyle = OrbitFeedback.blurStyle
        val alpha = when {
            blurStyle == BlurStyle.SOLID -> 0xFF
            !blurActive || blurStyle == BlurStyle.FROSTED_SCRIM -> if (palette.isNightMode) 0xF2 else 0xF6
            elevated -> if (palette.isNightMode) 0xCF else 0xDC
            else -> if (palette.isNightMode) 0xC2 else 0xD2
        }
        return (alpha shl 24) or (base and 0x00FFFFFF)
    }

    fun frostedStrokeColor(palette: OrbitPalette, subtle: Boolean = false): Int {
        val base = if (palette.isNightMode) palette.onSurface else palette.outlineVariant
        val alpha = when {
            palette.isNightMode && subtle -> 0x1E
            palette.isNightMode -> 0x2B
            subtle -> 0x28
            else -> 0x3A
        }
        return (alpha shl 24) or (base and 0x00FFFFFF)
    }

    fun frostedCard(
        palette: OrbitPalette,
        radiusPx: Float,
        strokePx: Int,
        elevated: Boolean = false,
        blurActive: Boolean = OrbitFeedback.blurEnabled
    ): Drawable = rippleCard(
        fillColor = frostedSurfaceFill(palette, elevated = elevated, blurActive = blurActive),
        radiusPx = radiusPx,
        palette = palette,
        strokeColor = frostedStrokeColor(palette),
        strokePx = strokePx
    )

    fun overlayScrimColor(
        palette: OrbitPalette,
        style: OrbitUi.OverlayScrimStyle,
        blurActive: Boolean = OrbitFeedback.blurEnabled
    ): Int {
        val blurStyle = OrbitFeedback.blurStyle
        val effectiveBlur = blurActive && blurStyle != BlurStyle.FROSTED_SCRIM && blurStyle != BlurStyle.SOLID
        val alpha = when (style) {
            OrbitUi.OverlayScrimStyle.FULL_SHEET -> when {
                blurStyle == BlurStyle.SOLID -> 0xFF
                !effectiveBlur -> if (palette.isNightMode) 0xF0 else 0xF4
                palette.isNightMode -> 0x9C
                else -> 0xA6
            }
            OrbitUi.OverlayScrimStyle.MODAL_CARD -> when {
                !effectiveBlur -> if (palette.isNightMode) 0xCC else 0xBC
                palette.isNightMode -> 0x82
                else -> 0x68
            }
            OrbitUi.OverlayScrimStyle.ANCHORED_POPUP -> when {
                !effectiveBlur -> if (palette.isNightMode) 0x6E else 0x52
                palette.isNightMode -> 0x4E
                else -> 0x38
            }
        }
        return (alpha shl 24) or (palette.surface and 0x00FFFFFF)
    }

    fun frostedPanelDrawable(
        palette: OrbitPalette,
        radiusPx: Float,
        strokePx: Int,
        elevated: Boolean = false,
        blurActive: Boolean = OrbitFeedback.blurEnabled
    ): GradientDrawable = GradientDrawable().apply {
        cornerRadius = radiusPx
        setColor(frostedSurfaceFill(palette, elevated = elevated, blurActive = blurActive))
        if (strokePx > 0) setStroke(strokePx, frostedStrokeColor(palette))
    }

    fun rippleColor(palette: OrbitPalette): ColorStateList {
        val tint = if (palette.isNightMode) {
            (0x28 shl 24) or (palette.onSurface and 0x00FFFFFF)
        } else {
            (0x1E shl 24) or (palette.primary and 0x00FFFFFF)
        }
        return ColorStateList.valueOf(tint)
    }

    fun rippleCard(
        fillColor: Int,
        radiusPx: Float,
        palette: OrbitPalette,
        strokeColor: Int = 0,
        strokePx: Int = 0
    ): Drawable {
        val content = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(fillColor)
            if (strokePx > 0 && strokeColor != 0) setStroke(strokePx, strokeColor)
        }
        val mask = GradientDrawable().apply {
            cornerRadius = radiusPx
            setColor(Color.WHITE)
        }
        return RippleDrawable(rippleColor(palette), content, mask)
    }

    fun segmentedCard(
        fillColor: Int,
        pos: OrbitUi.SegmentPos,
        largePx: Float,
        smallPx: Float,
        palette: OrbitPalette,
        strokeColor: Int = 0,
        strokePx: Int = 0
    ): Drawable {
        val top = if (pos == OrbitUi.SegmentPos.SINGLE || pos == OrbitUi.SegmentPos.TOP) largePx else smallPx
        val bottom = if (pos == OrbitUi.SegmentPos.SINGLE || pos == OrbitUi.SegmentPos.BOTTOM) largePx else smallPx
        val radii = floatArrayOf(top, top, top, top, bottom, bottom, bottom, bottom)

        val content = GradientDrawable().apply {
            cornerRadii = radii
            setColor(fillColor)
            if (strokePx > 0 && strokeColor != 0) setStroke(strokePx, strokeColor)
        }
        val mask = GradientDrawable().apply {
            cornerRadii = radii
            setColor(Color.WHITE)
        }
        return RippleDrawable(rippleColor(palette), content, mask)
    }

    fun audioKindIconRes(kind: AudioRouteKind, deviceName: String = ""): Int = when (kind) {
        AudioRouteKind.PHONE -> R.drawable.ic_phone
        AudioRouteKind.WATCH -> R.drawable.ic_watch
        AudioRouteKind.CAST -> R.drawable.ic_cast
        AudioRouteKind.WIRED -> R.drawable.ic_headphones
        AudioRouteKind.BLUETOOTH_AUDIO -> {
            val lower = deviceName.lowercase()
            if (lower.contains("pod") || lower.contains("bud") ||
                lower.contains("headphone") || lower.contains("ear")
            ) {
                R.drawable.ic_headphones
            } else {
                R.drawable.ic_speaker
            }
        }
    }
}
