package com.orbit.launcher.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.widget.LinearLayout
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.HapticIntensity
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.smartspace.AudioRouteKind

/**
 * Unified entry facade over [OrbitFeedback], [OrbitSurfaces], and [OrbitSheets].
 */
object OrbitUi {

    var hapticsEnabled: Boolean
        get() = OrbitFeedback.hapticsEnabled
        set(value) { OrbitFeedback.hapticsEnabled = value }

    var hapticIntensity: HapticIntensity
        get() = OrbitFeedback.hapticIntensity
        set(value) { OrbitFeedback.hapticIntensity = value }

    var blurEnabled: Boolean
        get() = OrbitFeedback.blurEnabled
        set(value) { OrbitFeedback.blurEnabled = value }

    var blurStyle: BlurStyle
        get() = OrbitFeedback.blurStyle
        set(value) { OrbitFeedback.blurStyle = value }

    fun applyFeedbackPrefs(hapticsEnabled: Boolean, hapticIntensity: HapticIntensity) =
        OrbitFeedback.applyFeedbackPrefs(hapticsEnabled, hapticIntensity)

    fun haptic(view: View, feedbackConstant: Int): Boolean =
        OrbitFeedback.haptic(view, feedbackConstant)

    fun haptic(view: View, preset: HapticPreset): Boolean =
        OrbitFeedback.haptic(view, preset)

    enum class SegmentPos {
        SINGLE,
        TOP,
        MIDDLE,
        BOTTOM;

        companion object {
            fun forIndex(index: Int, size: Int): SegmentPos = when {
                size <= 1 -> SINGLE
                index == 0 -> TOP
                index >= size - 1 -> BOTTOM
                else -> MIDDLE
            }
        }
    }

    enum class OverlayScrimStyle {
        FULL_SHEET,
        MODAL_CARD,
        ANCHORED_POPUP
    }

    fun frostedSurfaceFill(
        palette: OrbitPalette,
        elevated: Boolean = false,
        blurActive: Boolean = OrbitFeedback.blurEnabled
    ): Int = OrbitSurfaces.frostedSurfaceFill(palette, elevated, blurActive)

    fun frostedStrokeColor(palette: OrbitPalette, subtle: Boolean = false): Int =
        OrbitSurfaces.frostedStrokeColor(palette, subtle)

    fun frostedCard(
        palette: OrbitPalette,
        radiusPx: Float,
        strokePx: Int,
        elevated: Boolean = false,
        blurActive: Boolean = OrbitFeedback.blurEnabled
    ): Drawable = OrbitSurfaces.frostedCard(palette, radiusPx, strokePx, elevated, blurActive)

    fun overlayScrimColor(
        palette: OrbitPalette,
        style: OverlayScrimStyle,
        blurActive: Boolean = OrbitFeedback.blurEnabled
    ): Int = OrbitSurfaces.overlayScrimColor(palette, style, blurActive)

    fun frostedPanelDrawable(
        palette: OrbitPalette,
        radiusPx: Float,
        strokePx: Int,
        elevated: Boolean = false,
        blurActive: Boolean = OrbitFeedback.blurEnabled
    ): GradientDrawable = OrbitSurfaces.frostedPanelDrawable(palette, radiusPx, strokePx, elevated, blurActive)

    fun rippleColor(palette: OrbitPalette): ColorStateList =
        OrbitSurfaces.rippleColor(palette)

    fun rippleCard(
        fillColor: Int,
        radiusPx: Float,
        palette: OrbitPalette,
        strokeColor: Int = 0,
        strokePx: Int = 0
    ): Drawable = OrbitSurfaces.rippleCard(fillColor, radiusPx, palette, strokeColor, strokePx)

    fun segmentedCard(
        fillColor: Int,
        pos: SegmentPos,
        largePx: Float,
        smallPx: Float,
        palette: OrbitPalette,
        strokeColor: Int = 0,
        strokePx: Int = 0
    ): Drawable = OrbitSurfaces.segmentedCard(fillColor, pos, largePx, smallPx, palette, strokeColor, strokePx)

    fun audioKindIconRes(kind: AudioRouteKind, deviceName: String = ""): Int =
        OrbitSurfaces.audioKindIconRes(kind, deviceName)

    fun createBottomSheet(
        context: Context,
        palette: OrbitPalette,
        title: String,
        subtitle: String? = null,
        scrollable: Boolean = true,
        build: (BottomSheetDialog, LinearLayout) -> Unit
    ): BottomSheetDialog = OrbitSheets.createBottomSheet(context, palette, title, subtitle, scrollable, build)

    fun sheetActionRow(
        context: Context,
        palette: OrbitPalette,
        iconRes: Int,
        title: String,
        subtitle: String? = null,
        pos: SegmentPos = SegmentPos.SINGLE,
        tintPrimary: Boolean = false,
        showChevron: Boolean = false,
        bottomMarginDp: Int = 2,
        onClick: () -> Unit
    ): LinearLayout = OrbitSheets.sheetActionRow(
        context, palette, iconRes, title, subtitle, pos, tintPrimary, showChevron, bottomMarginDp, onClick
    )

    fun sheetQuickTile(
        context: Context,
        palette: OrbitPalette,
        iconRes: Int,
        title: String,
        subtitle: String,
        accent: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout = OrbitSheets.sheetQuickTile(context, palette, iconRes, title, subtitle, accent, onClick)
}
