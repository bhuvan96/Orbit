package com.orbit.launcher.settings

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.R
import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.BlurCapabilityTier
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.HapticIntensity
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitAccentSeeds
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.WallpaperLabelContrast
import com.orbit.launcher.search.InstalledAssistantApp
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
            title = context.getString(R.string.settings_accent_palette),
            subtitle = context.getString(R.string.settings_use_your_phone_s_material_you_wallpaper_colo)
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
                        text = context.getString(R.string.settings_active)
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
            title = context.getString(R.string.settings_home_label_contrast),
            subtitle = context.getString(R.string.settings_keep_home_icon_titles_smartspace_legible_ove)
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
            title = context.getString(R.string.settings_surface_blur_style),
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
            title = context.getString(R.string.settings_haptic_feedback_intensity),
            subtitle = context.getString(R.string.settings_tune_tactile_response_to_match_your_phone_s)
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
            title = context.getString(R.string.settings_dock_search_provider),
            subtitle = context.getString(R.string.settings_choose_what_opens_when_you_tap_the_dock_sear)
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
            title = context.getString(R.string.settings_preferred_weather_app),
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

    /**
     * Clean Material 3 Expressive picker shown when multiple assistants (e.g. Gemini, Muse,
     * Claude, ChatGPT) are installed, replacing Android's raw chooser that labels Gemini as "Google".
     */
    fun showAssistantPickerSheet(
        context: Context,
        palette: OrbitPalette,
        assistants: List<InstalledAssistantApp>,
        currentPreferredId: String,
        onSelect: (assistant: InstalledAssistantApp, rememberChoice: Boolean) -> Unit,
        onClearRemembered: (() -> Unit)? = null
    ) {
        if (assistants.isEmpty()) return
        var rememberChoice = currentPreferredId.isNotBlank()

        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = context.getString(R.string.settings_choose_assistant),
            subtitle = context.getString(R.string.settings_tap_an_assistant_to_open_long_press_the_dock)
        ) { dialog, col ->
            val pm = context.packageManager

            assistants.forEachIndexed { idx, app ->
                val isDefault = currentPreferredId.isNotBlank() &&
                    (currentPreferredId == app.id || currentPreferredId == app.packageName)
                val pos = OrbitUi.SegmentPos.forIndex(idx, assistants.size)

                val row = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
                    contentDescription = app.label
                    setPadding(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
                    background = OrbitUi.segmentedCard(
                        fillColor = if (isDefault) palette.primaryContainer else palette.surfaceContainerHighest,
                        pos = pos,
                        largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                        smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                        palette = palette
                    )
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        dialog.dismiss()
                        onSelect(app, rememberChoice)
                    }
                }

                val appIconDrawable = runCatching {
                    if (app.isGemini) {
                        runCatching { pm.getApplicationIcon(com.orbit.launcher.search.GoogleSearchHelper.GEMINI_APP_PACKAGE) }.getOrNull()
                    } else {
                        pm.getApplicationIcon(app.packageName)
                    }
                }.getOrNull()

                val iconView = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    if (appIconDrawable != null) {
                        setImageDrawable(appIconDrawable)
                    } else {
                        setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_gemini))
                        setColorFilter(if (isDefault) palette.onPrimaryContainer else palette.primary)
                        setPadding(context.dp(4), context.dp(4), context.dp(4), context.dp(4))
                    }
                }
                row.addView(
                    iconView,
                    LinearLayout.LayoutParams(context.dp(34), context.dp(34)).apply {
                        marginEnd = context.dp(14)
                    }
                )

                val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                textCol.addView(TextView(context).apply {
                    text = app.label
                    textSize = 15.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(if (isDefault) palette.onPrimaryContainer else palette.onSurface)
                })
                if (app.isGemini) {
                    textCol.addView(TextView(context).apply {
                        text = context.getString(R.string.settings_google_gemini)
                        textSize = 12f
                        setTextColor(if (isDefault) palette.onPrimaryContainer else palette.onSurfaceVariant)
                        alpha = if (isDefault) 0.85f else 1f
                    })
                }
                row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

                if (isDefault) {
                    row.addView(TextView(context).apply {
                        text = context.getString(R.string.settings_default)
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
                        bottomMargin = if (idx == assistants.lastIndex) context.dp(10) else context.dp(2)
                    }
                )
            }

            // Remember choice toggle row
            val rememberRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
                setPadding(context.dp(14), context.dp(6), context.dp(10), context.dp(6))
                background = OrbitUi.rippleCard(
                    fillColor = palette.surfaceContainerHighest,
                    radiusPx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                    palette = palette
                )
            }
            val switchView = MaterialSwitch(context).apply {
                isChecked = rememberChoice
                contentDescription = context.getString(R.string.settings_remember_my_choice)
                setOnCheckedChangeListener { _, checked ->
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    rememberChoice = checked
                    if (!checked && currentPreferredId.isNotBlank()) {
                        onClearRemembered?.invoke()
                    }
                }
            }
            rememberRow.addView(
                TextView(context).apply {
                    text = context.getString(R.string.settings_remember_my_choice)
                    textSize = 14f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            )
            rememberRow.addView(switchView)
            rememberRow.setOnClickListener { switchView.isChecked = !switchView.isChecked }

            col.addView(
                rememberRow,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            )
        }.show()
    }
}
