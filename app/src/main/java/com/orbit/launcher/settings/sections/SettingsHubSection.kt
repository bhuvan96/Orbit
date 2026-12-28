package com.orbit.launcher.settings.sections

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.snackbar.Snackbar
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import com.orbit.launcher.SettingsSystemHelper
import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticIntensity
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.HomeGestureAction
import com.orbit.launcher.core.HomeGestureResolver
import com.orbit.launcher.core.HomeGestureSlot
import com.orbit.launcher.core.OemCompatProfile
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SmartspacePosition
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.edge.EdgeFlickPolicy
import com.orbit.launcher.edge.EdgeSide
import com.orbit.launcher.keepactive.KeepActiveLaunchSheet
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.search.SnippetManagerSheet
import com.orbit.launcher.search.UniversalAppRouter
import com.orbit.launcher.settings.SettingsCategory
import com.orbit.launcher.settings.SettingsDeviceHealthSheet
import com.orbit.launcher.settings.SettingsHost
import com.orbit.launcher.settings.SettingsPage
import com.orbit.launcher.settings.SettingsPresetsEngine
import com.orbit.launcher.settings.SettingsSearchEngine
import com.orbit.launcher.settings.SettingsSearchItem
import com.orbit.launcher.settings.SettingsUniversalPickersSheet
import com.orbit.launcher.settings.StarterPresetId
import com.orbit.launcher.settings.StarterPresetSpec
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.ui.OrbitRadii
import com.orbit.launcher.ui.OrbitSettingsWidgets
import com.orbit.launcher.ui.OrbitSpacing
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.PermissionDisclosureSpec
import com.orbit.launcher.ui.dp
import com.orbit.launcher.workspace.AppPickerSheet
import kotlinx.coroutines.launch

internal class SettingsHubSection(private val host: SettingsHost) {
    private val ctx get() = host.activity
    private val graph get() = host.graph
    private val ui: OrbitSettingsWidgets get() = host.ui
    private val palette get() = host.palette
    private val contentCol get() = host.contentCol

    fun renderHub(prefs: OrbitPrefs, pageCount: Int) {
        if (host.currentSearchQuery().isNotBlank()) {
            renderSearchResults()
            return
        }

        if (!SettingsSystemHelper.isDefaultHome(ctx)) {
            ui.addActionRow(
                iconRes = R.drawable.ic_apps,
                title = ctx.getString(R.string.ws_set_orbit_as_default_home),
                subtitle = ctx.getString(R.string.settings_required_for_home_button_seamless_gestures),
                chipText = ctx.getString(R.string.settings_set_default),
                chipAccent = true,
                pos = OrbitUi.SegmentPos.SINGLE
            ) {
                host.requestDefaultHome()
            }
        }

        renderStarterPresetsStrip(prefs)

        ui.addSectionHeader(ctx.getString(R.string.settings_categories))
        val grantedCount = SettingsSystemHelper.countGrantedPermissions(ctx)
        val totalPermissionsCount = SettingsSystemHelper.totalPermissionCount()
        val themeSummary = when {
            prefs.themedIcons && prefs.autoMonochrome -> "Universal themed"
            prefs.themedIcons -> "Themed icons"
            else -> "Full color"
        }
        val categories = buildList {
            add(
                HubCategory(
                    page = SettingsPage.APPEARANCE,
                    iconRes = R.drawable.ic_wallpaper,
                    title = ctx.getString(R.string.settings_icons_appearance),
                    subtitle = "${SettingsSystemHelper.iconShapeLabel(prefs.iconShape)} • $themeSummary • ${if (prefs.blurEnabled) "Frosted blur" else "Solid"}"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.HOME_LAYOUT,
                    iconRes = R.drawable.ic_apps,
                    title = ctx.getString(R.string.settings_home_layout),
                    subtitle = "${prefs.gridColumns}×${prefs.gridRows} grid • $pageCount screens • ${if (prefs.showHomeLabels) "Labels on" else "Icon-only"}"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.GESTURES,
                    iconRes = R.drawable.ic_tune,
                    title = ctx.getString(R.string.settings_gestures_edge_flick),
                    subtitle = "Home gestures • ${if (prefs.edgeFlickEnabled) "Edge Flick ON" else "Edge Flick OFF"} • Clipboard chips"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.SMARTSPACE,
                    iconRes = R.drawable.ic_sparkle,
                    title = ctx.getString(R.string.settings_smartspace_feed),
                    subtitle = ctx.getString(R.string.settings_calendar_media_otp_place_cards_parked_car_fe)
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.FOCUS_MINDFUL,
                    iconRes = R.drawable.ic_shield,
                    title = ctx.getString(R.string.settings_focus_mindful_pause),
                    subtitle = "Mode: ${FocusModeFilter.label(prefs.focusMode)} • ${prefs.mindfulPackages.size} Mindful apps"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.PERMISSIONS,
                    iconRes = R.drawable.ic_lock,
                    title = ctx.getString(R.string.settings_permissions_online_privacy),
                    subtitle = "$grantedCount/$totalPermissionsCount active • ${if (prefs.onlineFeaturesEnabled) "Online opt-in ON" else "100% offline"}"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.BACKUP,
                    iconRes = R.drawable.ic_share,
                    title = ctx.getString(R.string.settings_vault_snippets_backup),
                    subtitle = "${prefs.hiddenApps.size} hidden • ${graph.store.snippets.value.size} snippets • .orbit.json"
                )
            )
            add(
                HubCategory(
                    page = SettingsPage.POWER_TOOLS,
                    iconRes = R.drawable.ic_sparkle,
                    title = ctx.getString(R.string.settings_power_tools),
                    subtitle = ctx.getString(R.string.settings_keep_active_screenshot_radar_split_screen_ac),
                    accentPrimary = true
                )
            )
        }

        categories.forEachIndexed { idx, cat ->
            ui.addHubRow(
                iconRes = cat.iconRes,
                title = cat.title,
                subtitle = cat.subtitle,
                pos = OrbitUi.SegmentPos.forIndex(idx, categories.size),
                accentPrimary = cat.accentPrimary
            ) {
                host.navigateTo(cat.page)
            }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.onboarding_run_setup_guide),
            subtitle = ctx.getString(R.string.onboarding_run_setup_subtitle),
            chipText = ctx.getString(R.string.action_open),
            chipAccent = false,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "hub_onboarding"
        ) {
            host.startSettingsActivity(
                Intent(ctx, com.orbit.launcher.onboarding.OnboardingActivity::class.java).apply {
                    putExtra(com.orbit.launcher.onboarding.OnboardingActivity.EXTRA_FRESH_START, true)
                    putExtra(com.orbit.launcher.onboarding.OnboardingActivity.EXTRA_FROM_SETTINGS, true)
                }
            )
        }
        val updateState = graph.appUpdateEngine.state.value
        val (updateSub, updateChip, updateAccent) = when (updateState) {
            is com.orbit.launcher.updates.AppUpdateState.Available -> Triple(
                ctx.getString(R.string.updates_hub_subtitle_available, updateState.release.versionName),
                ctx.getString(R.string.updates_banner_action),
                true
            )
            is com.orbit.launcher.updates.AppUpdateState.ReadyToInstall -> Triple(
                ctx.getString(R.string.updates_hub_subtitle_ready, updateState.release.versionName),
                "Install",
                true
            )
            else -> Triple(
                ctx.getString(R.string.updates_hub_subtitle_idle, graph.appUpdateEngine.currentVersionName),
                "Check",
                false
            )
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_chevron_up,
            title = ctx.getString(R.string.updates_hub_title),
            subtitle = updateSub,
            chipText = updateChip,
            chipAccent = updateAccent,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "hub_app_updates"
        ) {
            host.openAppUpdatesSheet()
        }
    }

    fun renderSearchResults() {
        val results = SettingsSearchEngine.search(host.currentSearchQuery())
        if (results.isEmpty()) {
            ui.addSectionHeader(ctx.getString(R.string.settings_no_matching_settings))
            val emptyCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(ctx.dp(16), ctx.dp(16), ctx.dp(16), ctx.dp(16))
                background = OrbitUi.segmentedCard(
                    fillColor = palette.surfaceContainerHigh,
                    pos = OrbitUi.SegmentPos.SINGLE,
                    largePx = ctx.dp(OrbitRadii.CARD_OUTER).toFloat(),
                    smallPx = ctx.dp(OrbitRadii.CARD_INNER).toFloat(),
                    palette = palette
                )
            }
            emptyCard.addView(TextView(ctx).apply {
                text = "Nothing matched \"${host.currentSearchQuery().trim()}\""
                textSize = 15f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onSurface)
            })
            emptyCard.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.settings_try_one_of_these_popular_topics)
                textSize = 12.5f
                setTextColor(palette.onSurfaceVariant)
                setPadding(0, ctx.dp(4), 0, ctx.dp(10))
            })
            val chipScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            val chipRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            SettingsSearchEngine.SUGGESTED_QUERIES.forEachIndexed { idx, suggestion ->
                val chip = TextView(ctx).apply {
                    text = suggestion
                    textSize = 13f
                    minHeight = ctx.dp(OrbitSpacing.MIN_TOUCH_DP)
                    gravity = Gravity.CENTER
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setPadding(ctx.dp(14), ctx.dp(8), ctx.dp(14), ctx.dp(8))
                    setTextColor(palette.onPrimaryContainer)
                    background = OrbitUi.rippleCard(
                        fillColor = palette.primaryContainer,
                        radiusPx = ctx.dp(OrbitRadii.CHIP).toFloat(),
                        palette = palette
                    )
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        host.setSearchQuery(suggestion, notify = true)
                    }
                }
                chipRow.addView(
                    chip,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        if (idx < SettingsSearchEngine.SUGGESTED_QUERIES.lastIndex) marginEnd = ctx.dp(8)
                    }
                )
            }
            chipScroll.addView(chipRow)
            emptyCard.addView(chipScroll)
            contentCol.addView(emptyCard)
            return
        }

        ui.addSectionHeader("Matching Settings (${results.size})")
        results.forEachIndexed { idx, item ->
            ui.addActionRow(
                iconRes = host.categoryIconRes(item.category),
                title = item.title,
                subtitle = "${item.category.title} • ${item.subtitle}",
                chipText = ctx.getString(R.string.action_open),
                chipAccent = false,
                pos = OrbitUi.SegmentPos.forIndex(idx, results.size)
            ) {
                host.setSearchQuery("", notify = false)
                val targetPage = SettingsPage.forCategory(item.category)
                host.navigateTo(targetPage, highlightItemId = item.id)
            }
        }
    }

    fun renderStarterPresetsStrip(prefs: OrbitPrefs) {
        ui.addSectionHeader(ctx.getString(R.string.settings_starter_presets))
        val scroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        val strip = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, 0, 0, ctx.dp(4))
        }
        val presets = SettingsPresetsEngine.allPresets()
        presets.forEachIndexed { idx, spec ->
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = ctx.dp(60)
                setPadding(ctx.dp(12), ctx.dp(10), ctx.dp(14), ctx.dp(10))
                background = OrbitUi.frostedCard(
                    palette = palette,
                    radiusPx = ctx.dp(OrbitRadii.CARD_OUTER).toFloat(),
                    strokePx = ctx.dp(1),
                    elevated = false
                )
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    showStarterPresetSheet(spec, prefs)
                }
            }
            val badge = android.widget.FrameLayout(ctx).apply {
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(palette.primaryContainer)
                }
                addView(
                    ImageView(ctx).apply {
                        setImageDrawable(ContextCompat.getDrawable(ctx, spec.iconRes))
                        setColorFilter(palette.onPrimaryContainer)
                    },
                    android.widget.FrameLayout.LayoutParams(ctx.dp(17), ctx.dp(17), Gravity.CENTER)
                )
            }
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(ctx).apply {
                text = spec.title
                textSize = 14f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onSurface)
            })
            col.addView(TextView(ctx).apply {
                text = spec.tagline
                textSize = 11.5f
                setTextColor(palette.onSurfaceVariant)
            })
            card.addView(badge, LinearLayout.LayoutParams(ctx.dp(34), ctx.dp(34)).apply { marginEnd = ctx.dp(10) })
            card.addView(col, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))

            strip.addView(
                card,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx < presets.lastIndex) marginEnd = ctx.dp(8)
                }
            )
        }
        scroll.addView(strip)
        contentCol.addView(
            scroll,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = ctx.dp(4)
            }
        )
    }

    private fun showStarterPresetSheet(spec: StarterPresetSpec, currentPrefs: OrbitPrefs) {
        val hasOverlay = Settings.canDrawOverlays(ctx)
        val hasLocation = SettingsSystemHelper.hasPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) ||
            SettingsSystemHelper.hasPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        val changes = SettingsPresetsEngine.describeChanges(
            presetId = spec.id,
            current = currentPrefs,
            hasOverlayPermission = hasOverlay,
            hasLocationPermission = hasLocation
        )
        OrbitUi.createBottomSheet(
            context = ctx,
            palette = palette,
            title = spec.title,
            subtitle = spec.subtitle
        ) { sheet, col ->
            if (changes.isEmpty()) {
                col.addView(TextView(ctx).apply {
                    text = "Your current setup already matches ${spec.title}."
                    textSize = 14f
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(ctx.dp(4), ctx.dp(4), ctx.dp(4), ctx.dp(14))
                })
            } else {
                changes.forEachIndexed { idx, diff ->
                    val pos = OrbitUi.SegmentPos.forIndex(idx, changes.size)
                    val row = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(ctx.dp(14), ctx.dp(10), ctx.dp(14), ctx.dp(10))
                        background = OrbitUi.segmentedCard(
                            fillColor = palette.surfaceContainerHighest,
                            pos = pos,
                            largePx = ctx.dp(OrbitRadii.CARD_OUTER).toFloat(),
                            smallPx = ctx.dp(OrbitRadii.CARD_INNER).toFloat(),
                            palette = palette
                        )
                    }
                    row.addView(TextView(ctx).apply {
                        text = diff.label
                        textSize = 14f
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        setTextColor(palette.onSurface)
                    }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(TextView(ctx).apply {
                        text = "${diff.before} → ${diff.after}"
                        textSize = 12.5f
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        setTextColor(palette.primary)
                    })
                    col.addView(
                        row,
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = if (idx == changes.lastIndex) ctx.dp(14) else ctx.dp(2)
                        }
                    )
                }
            }

            if (spec.id == StarterPresetId.POWER_COCKPIT && (!hasOverlay || !hasLocation)) {
                val skipped = buildList {
                    if (!hasOverlay) add("Edge Flick (needs Display over other apps)")
                    if (!hasLocation) add("Instant Place Cards (needs Location permission)")
                }.joinToString(" and ")
                col.addView(TextView(ctx).apply {
                    text = "Optional features left off until permission is granted in Settings: $skipped."
                    textSize = 12.5f
                    setTextColor(palette.onSurfaceVariant)
                    setPadding(ctx.dp(4), 0, ctx.dp(4), ctx.dp(12))
                })
            }

            fun applyPresetNow() {
                host.captureSafetySnapshot("Before ${spec.title}")
                val previousPrefs = graph.store.prefs.value
                graph.store.updatePrefs {
                    SettingsPresetsEngine.apply(
                        presetId = spec.id,
                        current = it,
                        hasOverlayPermission = hasOverlay,
                        hasLocationPermission = hasLocation
                    )
                }
                host.rebuildUi()
                host.syncIconPipelineStyle()
                graph.edgeFlickController.syncState(previewPulse = false)
                Snackbar.make(host.rootContainer, "Applied ${spec.title}", Snackbar.LENGTH_LONG)
                    .setAction("Undo") {
                        graph.store.updatePrefs { previousPrefs }
                        host.rebuildUi()
                        host.syncIconPipelineStyle()
                        graph.edgeFlickController.syncState(previewPulse = false)
                    }
                    .show()
            }

            val applyBtn = TextView(ctx).apply {
                text = if (changes.isEmpty()) "Done" else "Apply ${spec.title}"
                textSize = 14.5f
                gravity = Gravity.CENTER
                minHeight = ctx.dp(OrbitSpacing.MIN_TOUCH_DP)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(
                    fillColor = palette.primaryContainer,
                    radiusPx = ctx.dp(OrbitRadii.PILL).toFloat(),
                    palette = palette
                )
                setPadding(ctx.dp(16), ctx.dp(12), ctx.dp(16), ctx.dp(12))
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    sheet.dismiss()
                    if (changes.isNotEmpty()) {
                        applyPresetNow()
                    }
                }
            }
            col.addView(applyBtn)
        }.show()
    }


    private data class HubCategory(
        val page: SettingsPage,
        val iconRes: Int,
        val title: String,
        val subtitle: String,
        val accentPrimary: Boolean = false
    )

}
