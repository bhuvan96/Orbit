package com.orbit.launcher.core

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.core.widget.NestedScrollView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.orbit.launcher.R
import com.orbit.launcher.smartspace.AudioRouteKind
import kotlin.math.roundToInt

/**
 * Shared Material 3 Expressive visual helpers: segmented card shapes, touch ripples,
 * unified rounded BottomSheetDialog builder, and vector audio icon resolver.
 */
object OrbitUi {

    @Volatile
    var hapticsEnabled: Boolean = true

    @Volatile
    var hapticIntensity: HapticIntensity = HapticIntensity.STANDARD

    @Volatile
    var blurEnabled: Boolean = true

    @Volatile
    var blurStyle: BlurStyle = BlurStyle.AUTO

    fun applyFeedbackPrefs(hapticsEnabled: Boolean, hapticIntensity: HapticIntensity) {
        this.hapticsEnabled = hapticsEnabled && hapticIntensity != HapticIntensity.OFF
        this.hapticIntensity = if (!hapticsEnabled) HapticIntensity.OFF else hapticIntensity
    }

    fun haptic(view: View, feedbackConstant: Int): Boolean {
        if (!hapticsEnabled || hapticIntensity == HapticIntensity.OFF) return false
        val effective = if (hapticIntensity == HapticIntensity.LIGHT) {
            android.view.HapticFeedbackConstants.CLOCK_TICK
        } else {
            feedbackConstant
        }
        return view.performHapticFeedback(effective)
    }

    fun haptic(view: View, preset: HapticPreset): Boolean {
        if (!hapticsEnabled || hapticIntensity == HapticIntensity.OFF) return false
        return view.performHapticFeedback(
            PlatformCapabilities.resolveHapticConstant(preset, hapticIntensity)
        )
    }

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

    /**
     * Computes frosted-glass fill color with automatic contrast boost when blur is off or solid mode is selected.
     */
    fun frostedSurfaceFill(
        palette: OrbitPalette,
        elevated: Boolean = false,
        blurActive: Boolean = blurEnabled
    ): Int {
        val base = if (elevated) palette.surfaceContainerHighest else palette.surfaceContainerHigh
        val alpha = when {
            blurStyle == BlurStyle.SOLID -> 0xFF
            !blurActive || blurStyle == BlurStyle.FROSTED_SCRIM -> if (palette.isNightMode) 0xF2 else 0xF6
            elevated -> if (palette.isNightMode) 0xCF else 0xDC
            else -> if (palette.isNightMode) 0xC2 else 0xD2
        }
        return (alpha shl 24) or (base and 0x00FFFFFF)
    }

    /**
     * Crisp 1dp specular hairline stroke for frosted glass cards and sheets.
     */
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
        blurActive: Boolean = blurEnabled
    ): Drawable = rippleCard(
        fillColor = frostedSurfaceFill(palette, elevated = elevated, blurActive = blurActive),
        radiusPx = radiusPx,
        palette = palette,
        strokeColor = frostedStrokeColor(palette),
        strokePx = strokePx
    )

    enum class OverlayScrimStyle {
        FULL_SHEET,
        MODAL_CARD,
        ANCHORED_POPUP
    }

    /**
     * Unified scrim fill for all full-screen and modal overlays so App Drawer, Command Palette,
     * Folders, Popup Widgets, Mindful Pause, Page Manager, Widget Studio, and Smartspace
     * expansion share cohesive translucent contrast across hardware blur, frosted scrim, and solid modes.
     */
    fun overlayScrimColor(
        palette: OrbitPalette,
        style: OverlayScrimStyle,
        blurActive: Boolean = blurEnabled
    ): Int {
        val effectiveBlur = blurActive && blurStyle != BlurStyle.FROSTED_SCRIM && blurStyle != BlurStyle.SOLID
        val alpha = when (style) {
            OverlayScrimStyle.FULL_SHEET -> when {
                blurStyle == BlurStyle.SOLID -> 0xFF
                !effectiveBlur -> if (palette.isNightMode) 0xF0 else 0xF4
                palette.isNightMode -> 0x9C
                else -> 0xA6
            }
            OverlayScrimStyle.MODAL_CARD -> when {
                !blurActive -> if (palette.isNightMode) 0xCC else 0xBC
                palette.isNightMode -> 0x82
                else -> 0x68
            }
            OverlayScrimStyle.ANCHORED_POPUP -> when {
                !blurActive -> if (palette.isNightMode) 0x6E else 0x52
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
        blurActive: Boolean = blurEnabled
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
        pos: SegmentPos,
        largePx: Float,
        smallPx: Float,
        palette: OrbitPalette,
        strokeColor: Int = 0,
        strokePx: Int = 0
    ): Drawable {
        val top = if (pos == SegmentPos.SINGLE || pos == SegmentPos.TOP) largePx else smallPx
        val bottom = if (pos == SegmentPos.SINGLE || pos == SegmentPos.BOTTOM) largePx else smallPx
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

    fun createBottomSheet(
        context: Context,
        palette: OrbitPalette,
        title: String,
        subtitle: String? = null,
        scrollable: Boolean = true,
        build: (BottomSheetDialog, LinearLayout) -> Unit
    ): BottomSheetDialog {
        fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

        val dialog = BottomSheetDialog(context)
        val sheetRadius = dp(28).toFloat()
        val sheetBlurSupported = blurEnabled && PlatformCapabilities.isCrossWindowBlurSupported(context)

        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(10), dp(16), dp(18))
            background = GradientDrawable().apply {
                cornerRadius = sheetRadius
                setColor(frostedSurfaceFill(palette, elevated = false, blurActive = sheetBlurSupported))
                setStroke(dp(1), frostedStrokeColor(palette))
            }
            outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
            clipToOutline = true
        }

        val handle = View(context).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(2).toFloat()
                setColor((0x66 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
            }
        }
        root.addView(
            handle,
            LinearLayout.LayoutParams(dp(36), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(14)
            }
        )

        val titleView = TextView(context).apply {
            text = title
            textSize = 20f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
            setPadding(dp(4), 0, dp(4), if (subtitle.isNullOrBlank()) dp(12) else dp(2))
        }
        root.addView(titleView)

        if (!subtitle.isNullOrBlank()) {
            val subView = TextView(context).apply {
                text = subtitle
                textSize = 13f
                setTextColor(palette.onSurfaceVariant)
                setPadding(dp(4), 0, dp(4), dp(12))
            }
            root.addView(subView)
        }

        val contentCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }

        build(dialog, contentCol)

        if (scrollable) {
            val scroll = NestedScrollView(context).apply {
                overScrollMode = View.OVER_SCROLL_NEVER
                isVerticalScrollBarEnabled = false
                addView(
                    contentCol,
                    ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
            root.addView(
                scroll,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        } else {
            root.addView(
                contentCol,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        val sheetHost = FrameLayout(context).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setPadding(dp(4), 0, dp(4), dp(6))
            clipChildren = false
            clipToPadding = false
            addView(
                root,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }

        dialog.setOnShowListener {
            dialog.window?.let { win ->
                if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.VANILLA_ICE_CREAM) {
                    @Suppress("DEPRECATION")
                    win.navigationBarColor = Color.TRANSPARENT
                }
                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.Q) {
                    win.isNavigationBarContrastEnforced = false
                }
            }
            dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)?.let { sheet ->
                sheet.background = null
                if (sheet is ViewGroup) {
                    sheet.clipChildren = false
                    sheet.clipToPadding = false
                }
                // Android 17 large-screen/foldable resizability: cap sheet width neatly on wide windows
                val maxWidthPx = dp(600)
                if (sheet.width > maxWidthPx) {
                    val lp = sheet.layoutParams
                    lp.width = maxWidthPx
                    if (lp is androidx.coordinatorlayout.widget.CoordinatorLayout.LayoutParams) {
                        lp.gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    }
                    sheet.layoutParams = lp
                }
            }
            PlatformCapabilities.applyWindowBlurBehind(
                context = context,
                window = dialog.window,
                blurRadiusPx = 76,
                dimAmount = 0.24f,
                enabled = blurEnabled
            )
            dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
            dialog.behavior.skipCollapsed = true
        }
        dialog.setContentView(sheetHost)
        return dialog
    }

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
    ): LinearLayout {
        fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = segmentedCard(
                fillColor = palette.surfaceContainerHighest,
                pos = pos,
                largePx = dp(20).toFloat(),
                smallPx = dp(6).toFloat(),
                palette = palette
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                bottomMargin = dp(bottomMarginDp)
            }
            setOnClickListener { onClick() }
        }

        val badgeBg = if (tintPrimary) palette.primaryContainer else palette.surface
        val badgeFg = if (tintPrimary) palette.onPrimaryContainer else palette.primary

        val badge = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(badgeBg)
            }
        }
        val icon = ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, iconRes))
            setColorFilter(badgeFg)
        }
        badge.addView(icon, FrameLayout.LayoutParams(dp(20), dp(20), Gravity.CENTER))
        row.addView(
            badge,
            LinearLayout.LayoutParams(dp(38), dp(38)).apply { marginEnd = dp(12) }
        )

        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val titleTv = TextView(context).apply {
            text = title
            textSize = 15f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setTextColor(palette.onSurface)
        }
        col.addView(titleTv)

        if (!subtitle.isNullOrBlank()) {
            val subTv = TextView(context).apply {
                text = subtitle
                textSize = 12.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setTextColor(palette.onSurfaceVariant)
            }
            col.addView(subTv)
        }
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        if (showChevron) {
            val chevron = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_chevron_right))
                setColorFilter(palette.onSurfaceVariant)
            }
            row.addView(chevron, LinearLayout.LayoutParams(dp(18), dp(18)).apply { marginStart = dp(8) })
        }

        return row
    }

    fun sheetQuickTile(
        context: Context,
        palette: OrbitPalette,
        iconRes: Int,
        title: String,
        subtitle: String,
        accent: Boolean = false,
        onClick: () -> Unit
    ): LinearLayout {
        fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()

        val tileBg = if (accent) palette.primaryContainer else palette.surfaceContainerHighest
        val titleColor = if (accent) palette.onPrimaryContainer else palette.onSurface
        val subColor = if (accent) palette.onPrimaryContainer else palette.onSurfaceVariant
        val iconCircleBg = if (accent) palette.primary else palette.surface
        val iconColor = if (accent) palette.onPrimary else palette.primary

        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = rippleCard(tileBg, dp(20).toFloat(), palette)
            setOnClickListener { onClick() }

            val badge = FrameLayout(context).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(iconCircleBg)
                }
            }
            val icon = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, iconRes))
                setColorFilter(iconColor)
            }
            badge.addView(icon, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
            addView(badge, LinearLayout.LayoutParams(dp(36), dp(36)).apply { bottomMargin = dp(10) })

            val titleTv = TextView(context).apply {
                text = title
                textSize = 14.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(titleColor)
            }
            val subTv = TextView(context).apply {
                text = subtitle
                textSize = 12f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                alpha = if (accent) 0.85f else 1f
                setTextColor(subColor)
            }
            addView(titleTv)
            addView(subTv)
        }
    }
}
