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

internal class PowerToolsSettingsSection(private val host: SettingsHost) {
    private val ctx get() = host.activity
    private val graph get() = host.graph
    private val ui: OrbitSettingsWidgets get() = host.ui
    private val palette get() = host.palette
    private val contentCol get() = host.contentCol

    fun renderPowerToolsPage(prefs: OrbitPrefs) {
        ui.addSectionHeader(ctx.getString(R.string.settings_screenshot_automation))
        ui.addSwitch(
            iconRes = R.drawable.ic_wallpaper,
            title = ctx.getString(R.string.settings_screenshot_quick_actions),
            subtitle = ctx.getString(R.string.settings_show_copy_and_copy_delete_notification_actio),
            checked = prefs.screenshotActionsEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "power_screenshot_actions"
        ) { on ->
            graph.store.updatePrefs { it.copy(screenshotActionsEnabled = on) }
            graph.screenshotWatcher.syncRegistration()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_image,
            title = ctx.getString(R.string.settings_smart_screenshot_radar),
            subtitle = ctx.getString(R.string.settings_show_a_quick_action_pill_on_home_return_for),
            checked = prefs.screenshotRadarEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(screenshotRadarEnabled = on) }
            if (on && android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                !ScreenshotHelper.hasMediaReadPermission(ctx)
            ) {
                host.openMediaReadWithDisclosure()
            }
        }

        ui.addSectionHeader(ctx.getString(R.string.settings_accessibility_power_actions))
        ui.addSwitch(
            iconRes = R.drawable.ic_split_screen,
            title = ctx.getString(R.string.settings_smart_split_screen_nudge),
            subtitle = ctx.getString(R.string.settings_offer_1_tap_split_screen_inside_edge_panel_w),
            checked = prefs.edgeFlickSplitNudgeEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "power_split_nudge"
        ) { on ->
            graph.store.updatePrefs { it.copy(edgeFlickSplitNudgeEnabled = on) }
            graph.edgeFlickController.syncState()
        }
        val accOn = OrbitAccessibilityService.isEnabled(ctx)
        ui.addSwitch(
            iconRes = R.drawable.ic_timer,
            title = ctx.getString(R.string.settings_auto_return_home_on_timer_end),
            subtitle = if (accOn) {
                "Fallback if Blurred Check-In is off: automatically return to Orbit Home"
            } else {
                "Requires Orbit Accessibility (used only if Blurred Check-In is off)"
            },
            checked = prefs.mindfulAutoReturnHome,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "power_mindful_auto_home"
        ) { on ->
            graph.store.updatePrefs { it.copy(mindfulAutoReturnHome = on) }
            graph.mindfulTimer.syncAutoReturnHomePreference(on)
            if (on && !OrbitAccessibilityService.isEnabled(ctx)) {
                host.openAccessibilityWithDisclosure(OrbitAccessibilityService.isEnabled(ctx))
            }
        }

        ui.addSectionHeader(ctx.getString(R.string.settings_keep_active_mode_pocket_safe))
        ui.addActionRow(
            iconRes = R.drawable.ic_timer,
            title = ctx.getString(R.string.settings_start_keep_active_for_an_app),
            subtitle = ctx.getString(R.string.settings_pick_webex_teams_or_any_app_to_keep_active_o),
            chipText = ctx.getString(R.string.settings_launch),
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "power_keep_active_launch"
        ) {
            val allApps = graph.catalog.snapshot.value.apps
            AppPickerSheet.show(
                context = ctx,
                title = ctx.getString(R.string.settings_choose_app_to_keep_active),
                actionLabel = "Continue",
                apps = allApps,
                iconPipeline = graph.iconPipeline,
                showTitleInput = false,
                preselectedKeys = emptySet(),
                allowEmptyConfirm = false,
                singleSelect = true
            ) { _, picked ->
                val key = picked.firstOrNull() ?: return@show
                val entry = allApps.firstOrNull { it.key == key } ?: return@show
                KeepActiveLaunchSheet.show(ctx, entry, graph.store)
            }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = ctx.getString(R.string.settings_micro_scroll_pulse_interval),
            subtitle = ctx.getString(R.string.settings_gentle_zero_tap_scroll_frequency_while_targe),
            chipText = "Every ${prefs.keepActivePulseIntervalMinutes}m",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            val next = when (prefs.keepActivePulseIntervalMinutes) {
                1 -> 2
                2 -> 3
                3 -> 4
                else -> 1
            }
            graph.store.updatePrefs { it.copy(keepActivePulseIntervalMinutes = next) }
            host.rebuildUi()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_shield,
            title = ctx.getString(R.string.settings_pocket_touch_lock_shield),
            subtitle = if (Settings.canDrawOverlays(ctx)) {
                "OLED pure-black overlay blocks accidental pocket touches"
            } else {
                "Requires Display Over Other Apps permission"
            },
            checked = prefs.keepActivePocketShield,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(keepActivePocketShield = on) }
            if (on && !Settings.canDrawOverlays(ctx)) {
                host.openOverlayWithDisclosure()
            }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.settings_gentle_micro_scroll_pulse),
            subtitle = ctx.getString(R.string.settings_briefly_pulses_the_active_app_so_status_stay),
            checked = prefs.keepActiveMicroScroll,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(keepActiveMicroScroll = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_lock,
            title = ctx.getString(R.string.settings_auto_lock_screen_when_done),
            subtitle = ctx.getString(R.string.settings_returns_home_locks_screen_safely_at_0_00_ide),
            checked = prefs.keepActiveLockOnFinish,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(keepActiveLockOnFinish = on) }
        }

        ui.addSectionHeader(ctx.getString(R.string.settings_power_permissions))
        ui.addActionRow(
            iconRes = R.drawable.ic_lock,
            title = ctx.getString(R.string.settings_orbit_accessibility_service),
            subtitle = if (accOn) {
                "Active — enables global lock, split-screen, app-switch & Save Place screen capture"
            } else {
                "Optional system actions without reading private screen content"
            },
            chipText = if (accOn) "Active" else "Enable",
            chipAccent = !accOn,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "power_accessibility_perm"
        ) {
            host.openAccessibilityWithDisclosure(alreadyGranted = accOn)
        }
        val screenshotGranted = ScreenshotHelper.hasScreenshotPermissions(ctx)
        ui.addActionRow(
            iconRes = R.drawable.ic_wallpaper,
            title = ctx.getString(R.string.settings_screenshot_storage_access),
            subtitle = if (screenshotGranted) {
                "Granted — detects fresh screenshots for Copy & Copy & Delete"
            } else {
                "Allow media photo & notification access to watch new screenshots"
            },
            chipText = if (screenshotGranted) "Granted" else "Allow",
            chipAccent = !screenshotGranted,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "power_screenshot_perm"
        ) {
            host.openWithDisclosureIfNeeded(
                alreadyGranted = screenshotGranted,
                spec = PermissionDisclosureSpec(
                    iconRes = R.drawable.ic_wallpaper,
                    title = ctx.getString(R.string.settings_screenshot_storage_access),
                    whatItEnables = ctx.getString(R.string.settings_detects_new_screenshots_so_orbit_can_offer_i),
                    privacyGuarantee = ctx.getString(R.string.settings_screenshot_inspection_runs_strictly_locally),
                    ifDeclined = ctx.getString(R.string.settings_automatic_screenshot_actions_stay_off_you_ca)
                )
            ) {
                host.requestPermissions(
                    arrayOf(
                        Manifest.permission.READ_MEDIA_IMAGES,
                        Manifest.permission.POST_NOTIFICATIONS
                    )
                )
            }
        }

        val silentDeleteOn = ScreenshotHelper.hasSilentDeleteAccess(ctx)
        ui.addActionRow(
            iconRes = R.drawable.ic_delete,
            title = ctx.getString(R.string.settings_silent_screenshot_delete),
            subtitle = if (silentDeleteOn) {
                "Copy & Delete removes screenshots immediately in 1 tap"
            } else {
                "Allow media management to delete screenshots without prompting"
            },
            chipText = if (silentDeleteOn) "Granted" else "Enable",
            chipAccent = !silentDeleteOn,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            host.openWithDisclosureIfNeeded(
                alreadyGranted = silentDeleteOn,
                spec = PermissionDisclosureSpec(
                    iconRes = R.drawable.ic_delete,
                    title = ctx.getString(R.string.settings_silent_screenshot_delete),
                    whatItEnables = ctx.getString(R.string.settings_lets_the_copy_delete_button_trash_temporary),
                    privacyGuarantee = ctx.getString(R.string.settings_orbit_only_deletes_the_specific_screenshot_y),
                    ifDeclined = ctx.getString(R.string.settings_android_shows_a_quick_system_confirmation_di)
                )
            ) {
                runCatching {
                    host.startSettingsActivity(
                        Intent(
                            Settings.ACTION_REQUEST_MANAGE_MEDIA,
                            Uri.parse("package:${ctx.packageName}")
                        )
                    )
                }.onFailure {
                    Toast.makeText(ctx, R.string.settings_open_apps_special_app_access_media_managemen, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }


}
