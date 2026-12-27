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

internal class GesturesSettingsSection(private val host: SettingsHost) {
    private val ctx get() = host.activity
    private val graph get() = host.graph
    private val ui: OrbitSettingsWidgets get() = host.ui
    private val palette get() = host.palette
    private val contentCol get() = host.contentCol

    fun renderGesturesPage(prefs: OrbitPrefs) {
        val slots = HomeGestureSlot.values()
        slots.forEachIndexed { idx, slot ->
            val resolvedAction = HomeGestureResolver.resolve(prefs, slot)
            val summary = HomeGestureResolver.actionSummary(prefs, slot) { key -> host.resolveAppLabel(key) }
            ui.addActionRow(
                iconRes = gestureSlotIconRes(slot),
                title = slot.displayName,
                subtitle = gestureSlotDescription(slot),
                chipText = summary,
                chipAccent = resolvedAction != HomeGestureAction.NONE,
                pos = OrbitUi.SegmentPos.forIndex(idx, slots.size),
                itemId = if (idx == 0) "gestures_home_bindings" else null
            ) {
                showGestureActionPicker(slot, prefs)
            }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_video_call,
            title = ctx.getString(R.string.pip_guide_title),
            subtitle = ctx.getString(R.string.settings_android_gesture_pip_guide_app_pip_permission),
            chipText = ctx.getString(R.string.settings_guide),
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "gestures_pip_guide"
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            host.showPipHelperSheet()
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_reorder,
            title = ctx.getString(R.string.settings_reset_gestures_to_defaults),
            subtitle = ctx.getString(R.string.settings_restore_orbit_s_recommended_bindings_for_all),
            chipText = ctx.getString(R.string.settings_reset),
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { HomeGestureResolver.resetToDefaults(it) }
            Toast.makeText(ctx, R.string.settings_home_gestures_reset_to_defaults, Toast.LENGTH_SHORT).show()
            host.rebuildUi()
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = ctx.getString(R.string.settings_pinned_app_shortcuts),
            subtitle = ctx.getString(R.string.settings_long_press_any_app_icon_to_pin_quick_shortcu),
            chipText = ctx.getString(R.string.settings_tip),
            chipAccent = false,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            Toast.makeText(ctx, R.string.settings_long_press_any_app_icon_to_pin_shortcuts_to, Toast.LENGTH_SHORT).show()
        }

        renderEdgeFlickSection(prefs)
    }

    fun renderEdgeFlickSection(prefs: OrbitPrefs) {
        ui.addSectionHeader(ctx.getString(R.string.settings_edge_flick_overlay_over_any_app))
        val overlayGranted = Settings.canDrawOverlays(ctx)
        ui.addSwitch(
            iconRes = R.drawable.ic_chevron_right,
            title = ctx.getString(R.string.settings_edge_flick_overlay),
            subtitle = if (overlayGranted) {
                "Flick inward or tap the slim edge pill in any app for instant Search, OTPs & Clipboard"
            } else {
                "Requires Display Over Other Apps permission to float over any app"
            },
            checked = prefs.edgeFlickEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "gestures_edge_flick_toggle"
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickEnabled = on) }
            if (on && !Settings.canDrawOverlays(ctx)) {
                host.openOverlayWithDisclosure()
            } else {
                graph.edgeFlickController.syncState(previewPulse = on)
            }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_reorder,
            title = ctx.getString(R.string.settings_edge_side),
            subtitle = ctx.getString(R.string.settings_which_screen_edge_hosts_the_subtle_trigger_p),
            chipText = if (prefs.edgeFlickSide == EdgeSide.RIGHT) "Right" else "Left",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "gestures_edge_side"
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val curSide = graph.store.prefs.value.edgeFlickSide
            val next = if (curSide == EdgeSide.RIGHT) EdgeSide.LEFT else EdgeSide.RIGHT
            graph.store.updatePrefs { it.copy(edgeFlickSide = next) }
            graph.edgeFlickController.syncState(previewPulse = true)
            host.rebuildUi()
        }

        val posLabel = when {
            prefs.edgeFlickVerticalPercent <= 25 -> "Top (${prefs.edgeFlickVerticalPercent}%)"
            prefs.edgeFlickVerticalPercent <= 38 -> "Upper (${prefs.edgeFlickVerticalPercent}%)"
            prefs.edgeFlickVerticalPercent <= 54 -> "Middle (${prefs.edgeFlickVerticalPercent}%)"
            else -> "Lower (${prefs.edgeFlickVerticalPercent}%)"
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = ctx.getString(R.string.settings_handle_position),
            subtitle = ctx.getString(R.string.settings_keep_clear_of_android_s_back_gesture_edge_or),
            chipText = posLabel,
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val curPos = graph.store.prefs.value.edgeFlickVerticalPercent
            val nextPos = when (curPos) {
                in 0..25 -> 32
                in 26..38 -> 48
                in 39..54 -> 64
                else -> 22
            }
            graph.store.updatePrefs { it.copy(edgeFlickVerticalPercent = nextPos) }
            graph.edgeFlickController.syncState(previewPulse = true)
            host.rebuildUi()
        }

        val sizeLabel = when {
            prefs.edgeFlickHeightDp <= 64 -> "Compact (${prefs.edgeFlickHeightDp}dp)"
            prefs.edgeFlickHeightDp <= 90 -> "Standard (${prefs.edgeFlickHeightDp}dp)"
            else -> "Tall (${prefs.edgeFlickHeightDp}dp)"
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_widgets,
            title = ctx.getString(R.string.settings_handle_size),
            subtitle = ctx.getString(R.string.settings_vertical_touch_length_of_the_edge_trigger_pi),
            chipText = sizeLabel,
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val curSize = graph.store.prefs.value.edgeFlickHeightDp
            val nextSize = when (curSize) {
                in 0..64 -> 78
                in 65..90 -> 104
                else -> 60
            }
            graph.store.updatePrefs { it.copy(edgeFlickHeightDp = nextSize) }
            graph.edgeFlickController.syncState(previewPulse = true)
            host.rebuildUi()
        }

        val opacityLabel = when {
            prefs.edgeFlickOpacityPercent <= 38 -> "Subtle (${prefs.edgeFlickOpacityPercent}%)"
            prefs.edgeFlickOpacityPercent <= 62 -> "Medium (${prefs.edgeFlickOpacityPercent}%)"
            else -> "Bold (${prefs.edgeFlickOpacityPercent}%)"
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.settings_handle_visibility),
            subtitle = ctx.getString(R.string.settings_resting_translucency_of_the_edge_pill_over_o),
            chipText = opacityLabel,
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val curOpacity = graph.store.prefs.value.edgeFlickOpacityPercent
            val nextOpacity = when (curOpacity) {
                in 0..38 -> 52
                in 39..62 -> 76
                else -> 32
            }
            graph.store.updatePrefs { it.copy(edgeFlickOpacityPercent = nextOpacity) }
            graph.edgeFlickController.syncState(previewPulse = true)
            host.rebuildUi()
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_apps,
            title = "Pinned Quick Apps (${prefs.edgeFlickPinnedApps.size}/${EdgeFlickPolicy.MAX_PINNED_APPS})",
            subtitle = ctx.getString(R.string.settings_pin_up_to_5_favorite_apps_remaining_slots_fi),
            chipText = ctx.getString(R.string.settings_choose),
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "gestures_edge_pinned_apps"
        ) {
            val allApps = graph.catalog.snapshot.value.apps
            val pinned = graph.store.prefs.value.edgeFlickPinnedApps
            val preselected = allApps
                .filter { it.key.storageKey in pinned }
                .mapTo(LinkedHashSet()) { it.key }
            AppPickerSheet.show(
                context = ctx,
                title = ctx.getString(R.string.settings_edge_flick_quick_apps),
                actionLabel = "Save",
                apps = allApps,
                iconPipeline = graph.iconPipeline,
                showTitleInput = false,
                preselectedKeys = preselected,
                allowEmptyConfirm = true
            ) { _, picked ->
                val keys = picked.map { it.storageKey }
                if (keys.size > EdgeFlickPolicy.MAX_PINNED_APPS) {
                    Toast.makeText(
                        ctx,
                        "Capped to ${EdgeFlickPolicy.MAX_PINNED_APPS} pinned apps",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                val capped = keys.take(EdgeFlickPolicy.MAX_PINNED_APPS)
                graph.store.updatePrefs { it.copy(edgeFlickPinnedApps = capped) }
                host.rebuildUi()
            }
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_visibility_off,
            title = ctx.getString(R.string.settings_auto_hide_in_landscape),
            subtitle = ctx.getString(R.string.settings_hide_edge_pill_during_fullscreen_videos_game),
            checked = prefs.edgeFlickHideInLandscape,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickHideInLandscape = on) }
            graph.edgeFlickController.syncState()
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_next,
            title = ctx.getString(R.string.settings_flick_up_cmd_tab),
            subtitle = ctx.getString(R.string.settings_flick_up_or_diagonally_inward_up_on_the_edge),
            checked = prefs.edgeFlickCmdTabEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "gestures_edge_cmd_tab"
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickCmdTabEnabled = on) }
            graph.edgeFlickController.syncState()
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_copy,
            title = ctx.getString(R.string.settings_intent_aware_clipboard_actions),
            subtitle = ctx.getString(R.string.settings_surface_1_tap_clean_share_calc_temp_maps_pin),
            checked = prefs.clipboardIntentChipEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "gestures_clipboard_actions"
        ) { on ->
            graph.store.updatePrefs { it.copy(clipboardIntentChipEnabled = on) }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_open_in_new,
            title = ctx.getString(R.string.settings_preview_edge_panel),
            subtitle = ctx.getString(R.string.settings_open_the_floating_edge_panel_right_now_to_te),
            chipText = ctx.getString(R.string.settings_try_now),
            chipAccent = true,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            if (Settings.canDrawOverlays(ctx)) {
                graph.edgeFlickController.openPanel(fromPreview = true)
            } else {
                host.openOverlayWithDisclosure()
            }
        }
    }


    private fun showGestureActionPicker(slot: HomeGestureSlot, prefs: OrbitPrefs) {
        val activeAction = HomeGestureResolver.resolve(prefs, slot)
        val actions = HomeGestureAction.values().toList()
        val sheet = OrbitUi.createBottomSheet(
            context = ctx,
            palette = palette,
            title = slot.displayName,
            subtitle = "Choose what happens on ${gestureSlotDescription(slot).lowercase()}",
            scrollable = true
        ) { dialog, col ->
            actions.forEachIndexed { idx, action ->
                val isSelected = action == activeAction
                val subtitle = gestureActionSubtitle(action, isSelected, prefs, slot)
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    isClickable = true
                    isFocusable = true
                    setPadding(ctx.dp(14), ctx.dp(11), ctx.dp(14), ctx.dp(11))
                    val pos = OrbitUi.SegmentPos.forIndex(idx, actions.size)
                    background = OrbitUi.segmentedCard(
                        fillColor = if (isSelected) palette.primaryContainer else palette.surfaceContainerHighest,
                        pos = pos,
                        largePx = ctx.dp(20).toFloat(),
                        smallPx = ctx.dp(6).toFloat(),
                        palette = palette
                    )
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply {
                        bottomMargin = if (idx == actions.lastIndex) 0 else ctx.dp(2)
                    }
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticPreset.TAP)
                        dialog.dismiss()
                        if (action == HomeGestureAction.OPEN_APP) {
                            val currentTarget = HomeGestureResolver.appTargetKey(prefs, slot)
                            AppPickerSheet.show(
                                context = ctx,
                                title = "Launch App on ${slot.displayName}",
                                actionLabel = "Assign",
                                apps = graph.catalog.snapshot.value.apps,
                                iconPipeline = graph.iconPipeline,
                                preselectedKeys = setOfNotNull(currentTarget),
                                singleSelect = true
                            ) { _, picked ->
                                val target = picked.firstOrNull() ?: return@show
                                graph.store.updatePrefs {
                                    HomeGestureResolver.withGesture(it, slot, HomeGestureAction.OPEN_APP, target)
                                }
                                host.rebuildUi()
                            }
                        } else {
                            graph.store.updatePrefs {
                                HomeGestureResolver.withGesture(it, slot, action)
                            }
                            host.rebuildUi()
                        }
                    }
                }
                val icon = ImageView(ctx).apply {
                    setImageDrawable(ContextCompat.getDrawable(ctx, gestureActionIconRes(action)))
                    setColorFilter(if (isSelected) palette.onPrimaryContainer else palette.primary)
                }
                val textCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                textCol.addView(TextView(ctx).apply {
                    text = action.displayName
                    textSize = 15f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setTextColor(if (isSelected) palette.onPrimaryContainer else palette.onSurface)
                })
                textCol.addView(TextView(ctx).apply {
                    text = subtitle
                    textSize = 12f
                    setTextColor(if (isSelected) palette.onPrimaryContainer else palette.onSurfaceVariant)
                })
                row.addView(icon, LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20)).apply { marginEnd = ctx.dp(12) })
                row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                if (isSelected) {
                    val check = ImageView(ctx).apply {
                        setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_check))
                        setColorFilter(palette.onPrimaryContainer)
                    }
                    row.addView(check, LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20)).apply { marginStart = ctx.dp(8) })
                }
                col.addView(row)
            }
        }
        sheet.show()
    }


    private fun gestureSlotDescription(slot: HomeGestureSlot): String = when (slot) {
        HomeGestureSlot.SWIPE_UP -> "Single-finger swipe up on Home"
        HomeGestureSlot.SWIPE_DOWN -> "Single-finger swipe down on Home"
        HomeGestureSlot.DOUBLE_TAP -> "Double-tap empty Home space"
        HomeGestureSlot.TWO_FINGER_DOWN -> "Two-finger swipe down on Home"
        HomeGestureSlot.TWO_FINGER_UP -> "Two-finger swipe up on Home"
        HomeGestureSlot.PINCH_IN -> "Two-finger pinch inward on Home"
    }

    private fun gestureSlotIconRes(slot: HomeGestureSlot): Int = when (slot) {
        HomeGestureSlot.SWIPE_UP -> R.drawable.ic_chevron_up
        HomeGestureSlot.SWIPE_DOWN -> R.drawable.ic_search
        HomeGestureSlot.DOUBLE_TAP -> R.drawable.ic_lock
        HomeGestureSlot.TWO_FINGER_DOWN -> R.drawable.ic_tune
        HomeGestureSlot.TWO_FINGER_UP -> R.drawable.ic_shield
        HomeGestureSlot.PINCH_IN -> R.drawable.ic_reorder
    }

    private fun gestureActionIconRes(action: HomeGestureAction): Int = when (action) {
        HomeGestureAction.NONE -> R.drawable.ic_close
        HomeGestureAction.APP_DRAWER -> R.drawable.ic_apps
        HomeGestureAction.COMMAND_PALETTE -> R.drawable.ic_search
        HomeGestureAction.NOTIFICATION_SHADE -> R.drawable.ic_sparkle
        HomeGestureAction.QUICK_SETTINGS -> R.drawable.ic_tune
        HomeGestureAction.LOCK_SCREEN -> R.drawable.ic_lock
        HomeGestureAction.RECENT_APPS -> R.drawable.ic_widgets
        HomeGestureAction.TAKE_SCREENSHOT -> R.drawable.ic_wallpaper
        HomeGestureAction.TOGGLE_FLASHLIGHT -> R.drawable.ic_flashlight
        HomeGestureAction.AUDIO_OUTPUT -> R.drawable.ic_speaker
        HomeGestureAction.VOICE_SEARCH -> R.drawable.ic_mic
        HomeGestureAction.GOOGLE_LENS -> R.drawable.ic_lens
        HomeGestureAction.EDIT_MODE -> R.drawable.ic_reorder
        HomeGestureAction.CYCLE_FOCUS_MODE -> R.drawable.ic_shield
        HomeGestureAction.ORBIT_SETTINGS -> R.drawable.ic_settings
        HomeGestureAction.OPEN_PRIVATE_VAULT -> R.drawable.ic_lock
        HomeGestureAction.OPEN_APP -> R.drawable.ic_apps
    }

    private fun gestureActionSubtitle(
        action: HomeGestureAction,
        isSelected: Boolean,
        prefs: OrbitPrefs,
        slot: HomeGestureSlot
    ): String = if (action == HomeGestureAction.OPEN_APP) {
        val chosen = if (isSelected) HomeGestureResolver.appTargetKey(prefs, slot)?.let(host::resolveAppLabel) else null
        if (!chosen.isNullOrBlank()) "Currently launches $chosen (tap to change)" else action.subtitle
    } else {
        action.subtitle
    }


}
