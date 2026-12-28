package com.orbit.launcher.onboarding

import android.Manifest
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.SettingsSystemHelper
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.settings.SettingsPresetsEngine
import com.orbit.launcher.settings.StarterPresetId
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

/**
 * Material 3 Expressive view builders for each step of the 3-step first-run onboarding wizard.
 */
internal object OnboardingStepViews {

    fun buildPresetStep(
        ctx: Context,
        palette: OrbitPalette,
        selectedPreset: StarterPresetId,
        useRestoredBackup: Boolean = false,
        restoredBackupSummary: String? = null,
        onImportBackup: () -> Unit = {},
        onSelect: (StarterPresetId) -> Unit
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addHeader(
            ctx = ctx,
            palette = palette,
            title = ctx.getString(R.string.onboarding_preset_title),
            subtitle = ctx.getString(R.string.onboarding_preset_subtitle)
        )

        addActionCard(
            ctx = ctx,
            palette = palette,
            iconRes = if (useRestoredBackup) R.drawable.ic_check else R.drawable.ic_tune,
            title = if (useRestoredBackup) {
                ctx.getString(R.string.onboarding_backup_restored_title)
            } else {
                ctx.getString(R.string.onboarding_import_title)
            },
            subtitle = if (useRestoredBackup && !restoredBackupSummary.isNullOrBlank()) {
                restoredBackupSummary
            } else {
                ctx.getString(R.string.onboarding_import_subtitle)
            },
            chipText = if (useRestoredBackup) "Replace" else ctx.getString(R.string.onboarding_import_button),
            chipAccent = !useRestoredBackup,
            pos = OrbitUi.SegmentPos.SINGLE,
            onClick = onImportBackup
        )

        addSectionLabel(ctx, palette, "Or start fresh with a preset")

        val presets = SettingsPresetsEngine.allPresets()
        presets.forEachIndexed { idx, spec ->
            val selected = !useRestoredBackup && spec.id == selectedPreset
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(ctx.dp(14), ctx.dp(14), ctx.dp(14), ctx.dp(14))
                background = OrbitUi.segmentedCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHigh,
                    pos = OrbitUi.SegmentPos.forIndex(idx, presets.size),
                    largePx = ctx.dp(OrbitRadii.CARD_OUTER).toFloat(),
                    smallPx = ctx.dp(OrbitRadii.CARD_INNER).toFloat(),
                    palette = palette
                )
                setOnClickListener {
                    OrbitUi.haptic(it, HapticPreset.TAP)
                    onSelect(spec.id)
                }
            }
            val badge = FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(if (selected) palette.primary else palette.surfaceContainerHighest)
                }
                addView(
                    ImageView(ctx).apply {
                        setImageDrawable(ContextCompat.getDrawable(ctx, spec.iconRes))
                        setColorFilter(if (selected) palette.onPrimary else palette.onSurfaceVariant)
                    },
                    FrameLayout.LayoutParams(ctx.dp(20), ctx.dp(20), Gravity.CENTER)
                )
            }
            val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            textCol.addView(TextView(ctx).apply {
                text = spec.title
                textSize = 15.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurface)
            })
            textCol.addView(TextView(ctx).apply {
                text = "${spec.tagline} • ${spec.subtitle}"
                textSize = 12.5f
                setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            })
            card.addView(badge, LinearLayout.LayoutParams(ctx.dp(40), ctx.dp(40)).apply {
                marginEnd = ctx.dp(12)
            })
            card.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            if (selected) {
                card.addView(
                    ImageView(ctx).apply {
                        setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_check))
                        setColorFilter(palette.onPrimaryContainer)
                    },
                    LinearLayout.LayoutParams(ctx.dp(22), ctx.dp(22)).apply {
                        marginStart = ctx.dp(8)
                    }
                )
            }
            addView(
                card,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = ctx.dp(4) }
            )
        }
    }

    fun buildSearchStep(
        ctx: Context,
        palette: OrbitPalette,
        selectedProvider: DockSearchProvider,
        selectedAction: DockSearchAction,
        onSelectProvider: (DockSearchProvider) -> Unit,
        onSelectAction: (DockSearchAction) -> Unit
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addHeader(
            ctx = ctx,
            palette = palette,
            title = ctx.getString(R.string.onboarding_search_title),
            subtitle = ctx.getString(R.string.onboarding_search_subtitle)
        )

        addSectionLabel(ctx, palette, "Dock Search Provider")
        val providers = DockSearchProvider.entries
        providers.forEachIndexed { idx, provider ->
            val selected = provider == selectedProvider
            addOptionCard(
                ctx = ctx,
                palette = palette,
                title = provider.displayName,
                subtitle = provider.subtitle,
                selected = selected,
                pos = OrbitUi.SegmentPos.forIndex(idx, providers.size)
            ) { onSelectProvider(provider) }
        }

        addSectionLabel(ctx, palette, "Quick Assistant Shortcut")
        val actions = DockSearchAction.entries
        actions.forEachIndexed { idx, action ->
            val selected = action == selectedAction
            addOptionCard(
                ctx = ctx,
                palette = palette,
                title = action.displayName,
                subtitle = SettingsSystemHelper.dockActionLabel(action),
                selected = selected,
                pos = OrbitUi.SegmentPos.forIndex(idx, actions.size)
            ) { onSelectAction(action) }
        }
    }

    fun buildHomeAndPermissionsStep(
        ctx: Context,
        palette: OrbitPalette,
        useRestoredBackup: Boolean = false,
        restoredBackupSummary: String? = null,
        pendingRestorableWidgets: Int = 0,
        missingWidgetAppCount: Int = 0,
        onRestorePendingWidgets: () -> Unit = {},
        onRequestDefaultHome: () -> Unit,
        onOpenNotificationAccess: () -> Unit,
        onRequestCalendar: () -> Unit,
        showWeatherLocationCard: Boolean = false,
        onRequestLocation: (() -> Unit)? = null
    ): LinearLayout = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        addHeader(
            ctx = ctx,
            palette = palette,
            title = ctx.getString(R.string.onboarding_home_title),
            subtitle = ctx.getString(R.string.onboarding_home_subtitle)
        )

        if (useRestoredBackup) {
            val backupSub = restoredBackupSummary?.takeIf { it.isNotBlank() }
                ?: "Your screens, apps & settings are ready."
            val withMissing = if (missingWidgetAppCount > 0 && !backupSub.contains("missing")) {
                "$backupSub • $missingWidgetAppCount missing"
            } else {
                backupSub
            }
            addActionCard(
                ctx = ctx,
                palette = palette,
                iconRes = R.drawable.ic_check,
                title = ctx.getString(R.string.onboarding_backup_restored_title),
                subtitle = withMissing,
                chipText = "Ready",
                chipAccent = false,
                pos = OrbitUi.SegmentPos.SINGLE,
                onClick = {}
            )
        }

        val isDefault = SettingsSystemHelper.isDefaultHome(ctx)
        val hasWidgetRestoreCard = pendingRestorableWidgets > 0
        addActionCard(
            ctx = ctx,
            palette = palette,
            iconRes = R.drawable.ic_apps,
            title = if (isDefault) {
                ctx.getString(R.string.onboarding_default_home_active)
            } else {
                ctx.getString(R.string.onboarding_set_default_home)
            },
            subtitle = if (isDefault) {
                "Orbit is ready as your default Home launcher."
            } else {
                "Recommended for instant Home gestures and app transitions."
            },
            chipText = if (isDefault) "Active" else "Set",
            chipAccent = !isDefault,
            pos = if (hasWidgetRestoreCard) OrbitUi.SegmentPos.TOP else OrbitUi.SegmentPos.SINGLE,
            onClick = { if (!isDefault) onRequestDefaultHome() }
        )

        if (hasWidgetRestoreCard) {
            addActionCard(
                ctx = ctx,
                palette = palette,
                iconRes = R.drawable.ic_widgets,
                title = ctx.getString(R.string.onboarding_restore_widgets_title, pendingRestorableWidgets),
                subtitle = ctx.getString(R.string.onboarding_restore_widgets_subtitle),
                chipText = "Restore",
                chipAccent = true,
                pos = OrbitUi.SegmentPos.BOTTOM,
                onClick = onRestorePendingWidgets
            )
        }

        addSectionLabel(ctx, palette, "Optional Smartspace Permissions")
        val hasNotif = OrbitNotificationListener.isEnabled(ctx)
        addActionCard(
            ctx = ctx,
            palette = palette,
            iconRes = R.drawable.ic_sparkle,
            title = "Notification Access",
            subtitle = "Enables media controls, OTP copy pills, and alert search locally.",
            chipText = if (hasNotif) "Enabled" else "Enable",
            chipAccent = !hasNotif,
            pos = OrbitUi.SegmentPos.TOP,
            onClick = { if (!hasNotif) onOpenNotificationAccess() }
        )
        val hasCalendar = SettingsSystemHelper.hasPermission(ctx, Manifest.permission.READ_CALENDAR)
        addActionCard(
            ctx = ctx,
            palette = palette,
            iconRes = R.drawable.ic_calendar,
            title = "Calendar Events",
            subtitle = "Shows upcoming meetings in Smartspace and Command Palette search.",
            chipText = if (hasCalendar) "Enabled" else "Allow",
            chipAccent = !hasCalendar,
            pos = if (showWeatherLocationCard) OrbitUi.SegmentPos.MIDDLE else OrbitUi.SegmentPos.BOTTOM,
            onClick = { if (!hasCalendar) onRequestCalendar() }
        )
        if (showWeatherLocationCard) {
            val hasLocation = SettingsSystemHelper.hasPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ||
                SettingsSystemHelper.hasPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
            addActionCard(
                ctx = ctx,
                palette = palette,
                iconRes = R.drawable.ic_weather,
                title = "Location for Weather",
                subtitle = "Allows automatic local weather above Day & Date (coarse only, zero GPS wake).",
                chipText = if (hasLocation) "Enabled" else "Allow",
                chipAccent = !hasLocation,
                pos = OrbitUi.SegmentPos.BOTTOM,
                onClick = { if (!hasLocation) onRequestLocation?.invoke() }
            )
        }
    }

    private fun LinearLayout.addHeader(
        ctx: Context,
        palette: OrbitPalette,
        title: String,
        subtitle: String
    ) {
        addView(TextView(ctx).apply {
            text = title
            textSize = 24f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
            setPadding(ctx.dp(2), ctx.dp(4), ctx.dp(2), ctx.dp(6))
        })
        addView(TextView(ctx).apply {
            text = subtitle
            textSize = 14f
            setTextColor(palette.onSurfaceVariant)
            setPadding(ctx.dp(2), 0, ctx.dp(2), ctx.dp(18))
        })
    }

    private fun LinearLayout.addSectionLabel(
        ctx: Context,
        palette: OrbitPalette,
        label: String
    ) {
        addView(TextView(ctx).apply {
            text = label
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.primary)
            setPadding(ctx.dp(4), ctx.dp(14), ctx.dp(4), ctx.dp(6))
        })
    }

    private fun LinearLayout.addOptionCard(
        ctx: Context,
        palette: OrbitPalette,
        title: String,
        subtitle: String,
        selected: Boolean,
        pos: OrbitUi.SegmentPos,
        onClick: () -> Unit
    ) {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dp(OrbitSpacing.MIN_TOUCH_DP)
            setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
            background = OrbitUi.segmentedCard(
                fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHigh,
                pos = pos,
                largePx = ctx.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = ctx.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TAP)
                onClick()
            }
        }
        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(ctx).apply {
            text = title
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurface)
        })
        textCol.addView(TextView(ctx).apply {
            text = subtitle
            textSize = 12f
            setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
        })
        card.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (selected) {
            card.addView(
                ImageView(ctx).apply {
                    setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_check))
                    setColorFilter(palette.onPrimaryContainer)
                },
                LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20)).apply {
                    marginStart = ctx.dp(8)
                }
            )
        }
        addView(
            card,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = ctx.dp(3) }
        )
    }

    private fun LinearLayout.addActionCard(
        ctx: Context,
        palette: OrbitPalette,
        iconRes: Int,
        title: String,
        subtitle: String,
        chipText: String,
        chipAccent: Boolean,
        pos: OrbitUi.SegmentPos,
        onClick: () -> Unit
    ) {
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = ctx.dp(OrbitSpacing.MIN_TOUCH_DP)
            setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = ctx.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = ctx.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            setOnClickListener {
                OrbitUi.haptic(it, HapticPreset.TAP)
                onClick()
            }
        }
        card.addView(
            ImageView(ctx).apply {
                setImageDrawable(ContextCompat.getDrawable(ctx, iconRes))
                setColorFilter(palette.primary)
            },
            LinearLayout.LayoutParams(ctx.dp(22), ctx.dp(22)).apply {
                marginEnd = ctx.dp(12)
            }
        )
        val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(ctx).apply {
            text = title
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        textCol.addView(TextView(ctx).apply {
            text = subtitle
            textSize = 12f
            setTextColor(palette.onSurfaceVariant)
        })
        card.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(
            TextView(ctx).apply {
                text = chipText
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(if (chipAccent) palette.onPrimaryContainer else palette.onSurfaceVariant)
                background = OrbitUi.rippleCard(
                    fillColor = if (chipAccent) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = ctx.dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setPadding(ctx.dp(12), ctx.dp(6), ctx.dp(12), ctx.dp(6))
            },
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = ctx.dp(8) }
        )
        addView(
            card,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = ctx.dp(3) }
        )
    }
}
