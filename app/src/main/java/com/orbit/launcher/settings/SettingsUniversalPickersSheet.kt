package com.orbit.launcher.settings

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import com.orbit.launcher.R
import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.BlurCapabilityTier
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.HapticIntensity
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitAccentSeeds
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.WallpaperLabelContrast
import com.orbit.launcher.search.UniversalAppRouter
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.dp

/**
 * Modular Material 3 Expressive bottom-sheet pickers for universal Android customization:
 * Accent Palette Seeds, Wallpaper Label Contrast, Blur Style, Haptic Intensity,
 * Dock Search Provider, and Preferred Weather App.
 */
internal object SettingsUniversalPickersSheet {

    fun showAccentPaletteSheet(
        context: Context,
        palette: OrbitPalette,
        current: AccentPaletteMode,
        onSelect: (AccentPaletteMode) -> Unit
    ) {
        val modes = AccentPaletteMode.values()
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Accent Palette",
            subtitle = "Use your phone's Material You wallpaper colors or pick a curated Orbit accent"
        ) { dialog, col ->
            modes.forEachIndexed { idx, mode ->
                val selected = mode == current
                val pos = OrbitUi.SegmentPos.forIndex(idx, modes.size)
                val seedColor = OrbitAccentSeeds.tokensFor(mode, palette.isNightMode)?.primary
                    ?: palette.primary

                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
                    contentDescription = "${mode.displayName}. ${mode.subtitle}"
                    setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
                    background = OrbitUi.segmentedCard(
                        fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                        pos = pos,
                        largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                        smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                        palette = palette
                    )
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        dialog.dismiss()
                        onSelect(mode)
                    }
                }

                val swatch = View(context).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(seedColor)
                        setStroke(
                            context.dp(2),
                            if (selected) palette.onPrimaryContainer else palette.outlineVariant
                        )
                    }
                }
                row.addView(
                    swatch,
                    LinearLayout.LayoutParams(context.dp(26), context.dp(26)).apply {
                        marginEnd = context.dp(14)
                    }
                )

                val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                textCol.addView(TextView(context).apply {
                    text = mode.displayName
                    textSize = 15f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurface)
                })
                textCol.addView(TextView(context).apply {
                    text = mode.subtitle
                    textSize = 12.5f
                    setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
                    alpha = if (selected) 0.85f else 1f
                })
                row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                if (selected) {
                    row.addView(TextView(context).apply {
                        text = "Active"
                        textSize = 12f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(palette.onPrimaryContainer)
                        setPadding(context.dp(8), 0, 0, 0)
                    })
                }

                col.addView(
                    row,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = if (idx == modes.lastIndex) 0 else context.dp(2)
                    }
                )
            }
        }.show()
    }

    fun showLabelContrastSheet(
        context: Context,
        palette: OrbitPalette,
        current: WallpaperLabelContrast,
        onSelect: (WallpaperLabelContrast) -> Unit
    ) {
        val options = WallpaperLabelContrast.values()
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Home Label Contrast",
            subtitle = "Keep Home icon titles & Smartspace legible over any wallpaper or live theme"
        ) { dialog, col ->
            options.forEachIndexed { idx, option ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_wallpaper,
                        title = option.displayName,
                        subtitle = option.subtitle,
                        pos = OrbitUi.SegmentPos.forIndex(idx, options.size),
                        tintPrimary = option == current,
                        bottomMarginDp = if (idx == options.lastIndex) 0 else 2
                    ) {
                        OrbitUi.haptic(col, HapticPreset.TAP)
                        dialog.dismiss()
                        onSelect(option)
                    }.apply { minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP) }
                )
            }
        }.show()
    }

    fun showBlurStyleSheet(
        context: Context,
        palette: OrbitPalette,
        current: BlurStyle,
        oemTier: BlurCapabilityTier,
        onSelect: (BlurStyle) -> Unit
    ) {
        val options = BlurStyle.values()
        val tierNote = when (oemTier) {
            BlurCapabilityTier.FULL_HARDWARE_BLUR -> "This device supports smooth hardware blur."
            BlurCapabilityTier.FROSTED_SCRIM_ONLY -> "Auto uses Frosted Scrim for smooth 60–120fps on this device."
            BlurCapabilityTier.PERFORMANCE_LIGHT -> "Auto uses lightweight surfaces for low-RAM responsiveness."
        }
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Surface Blur Style",
            subtitle = tierNote
        ) { dialog, col ->
            options.forEachIndexed { idx, style ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_sparkle,
                        title = style.displayName,
                        subtitle = style.subtitle,
                        pos = OrbitUi.SegmentPos.forIndex(idx, options.size),
                        tintPrimary = style == current,
                        bottomMarginDp = if (idx == options.lastIndex) 0 else 2
                    ) {
                        OrbitUi.haptic(col, HapticPreset.TAP)
                        dialog.dismiss()
                        onSelect(style)
                    }.apply { minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP) }
                )
            }
        }.show()
    }

    fun showHapticIntensitySheet(
        context: Context,
        palette: OrbitPalette,
        current: HapticIntensity,
        onSelect: (HapticIntensity) -> Unit
    ) {
        val options = HapticIntensity.values()
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Haptic Feedback Intensity",
            subtitle = "Tune tactile response to match your phone's vibration motor"
        ) { dialog, col ->
            options.forEachIndexed { idx, intensity ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_tune,
                        title = intensity.displayName,
                        subtitle = intensity.subtitle,
                        pos = OrbitUi.SegmentPos.forIndex(idx, options.size),
                        tintPrimary = intensity == current,
                        bottomMarginDp = if (idx == options.lastIndex) 0 else 2
                    ) {
                        OrbitUi.applyFeedbackPrefs(
                            hapticsEnabled = intensity != HapticIntensity.OFF,
                            hapticIntensity = intensity
                        )
                        if (intensity != HapticIntensity.OFF) {
                            OrbitUi.haptic(col, HapticPreset.TAP)
                        }
                        dialog.dismiss()
                        onSelect(intensity)
                    }.apply { minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP) }
                )
            }
        }.show()
    }

    fun showDockSearchProviderSheet(
        context: Context,
        palette: OrbitPalette,
        current: DockSearchProvider,
        onSelect: (DockSearchProvider) -> Unit
    ) {
        val options = DockSearchProvider.values()
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Dock Search Provider",
            subtitle = "Choose what opens when you tap the Dock search bar"
        ) { dialog, col ->
            options.forEachIndexed { idx, provider ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_search,
                        title = provider.displayName,
                        subtitle = provider.subtitle,
                        pos = OrbitUi.SegmentPos.forIndex(idx, options.size),
                        tintPrimary = provider == current,
                        bottomMarginDp = if (idx == options.lastIndex) 0 else 2
                    ) {
                        OrbitUi.haptic(col, HapticPreset.TAP)
                        dialog.dismiss()
                        onSelect(provider)
                    }.apply { minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP) }
                )
            }
        }.show()
    }

    fun showWeatherAppPickerSheet(
        context: Context,
        palette: OrbitPalette,
        currentPackage: String,
        onSelect: (String) -> Unit
    ) {
        val discovered = UniversalAppRouter.discoverWeatherApps(context)
        val entries: List<Triple<String, String, String>> = buildList {
            add(
                Triple(
                    "",
                    "Auto-Detect Weather App",
                    "Opens your installed OEM or third-party weather app, or web forecast fallback"
                )
            )
            discovered.forEach { app ->
                add(Triple(app.packageName, app.label, app.packageName))
            }
        }

        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Preferred Weather App",
            subtitle = if (discovered.isEmpty()) {
                "No standalone weather apps detected — Orbit will open a live browser forecast"
            } else {
                "Choose which weather app opens when tapping Smartspace weather"
            }
        ) { dialog, col ->
            entries.forEachIndexed { idx, (pkg, title, subtitle) ->
                val selected = currentPackage == pkg
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_weather,
                        title = title,
                        subtitle = subtitle,
                        pos = OrbitUi.SegmentPos.forIndex(idx, entries.size),
                        tintPrimary = selected,
                        bottomMarginDp = if (idx == entries.lastIndex) 0 else 2
                    ) {
                        OrbitUi.haptic(col, HapticPreset.TAP)
                        dialog.dismiss()
                        onSelect(pkg)
                    }.apply { minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP) }
                )
            }
        }.show()
    }
}
