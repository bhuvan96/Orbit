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

internal class SmartspaceSettingsSection(private val host: SettingsHost) {
    private val ctx get() = host.activity
    private val graph get() = host.graph
    private val ui: OrbitSettingsWidgets get() = host.ui
    private val palette get() = host.palette
    private val contentCol get() = host.contentCol

    fun renderSmartspacePage(prefs: OrbitPrefs) {
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = ctx.getString(R.string.settings_smartspace_position),
            subtitle = if (prefs.smartspacePosition == SmartspacePosition.BOTTOM) {
                "Anchored right above Dock for one-handed thumb reach"
            } else {
                "Classic top-of-screen placement"
            },
            chipText = prefs.smartspacePosition.displayName,
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "smartspace_position"
        ) {
            val next = if (prefs.smartspacePosition == SmartspacePosition.TOP) {
                SmartspacePosition.BOTTOM
            } else {
                SmartspacePosition.TOP
            }
            graph.store.updatePrefs { it.copy(smartspacePosition = next) }
            host.rebuildUi()
        }

        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.settings_dashboard_feed_page),
            subtitle = ctx.getString(R.string.settings_swipe_left_from_home_for_media_agenda_notes),
            checked = prefs.showFeedPage,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_feed_page"
        ) { on ->
            graph.store.updatePrefs { it.copy(showFeedPage = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_calendar,
            title = ctx.getString(R.string.settings_calendar_smartspace),
            subtitle = ctx.getString(R.string.settings_live_meeting_countdowns_with_instant_meet_te),
            checked = prefs.smartspaceShowCalendar,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_calendar"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowCalendar = on) }
        }
        val oemCompat = OemCompatProfile.current(ctx)
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = ctx.getString(R.string.settings_media_now_playing),
            subtitle = if (oemCompat.hasAmbientSongDetection) {
                "Active playback controls + ambient song detection"
            } else {
                "Active playback controls for Spotify, YouTube Music & media apps"
            },
            checked = prefs.smartspaceShowMedia,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_media"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowMedia = on) }
        }
        val weatherLabel = if (prefs.preferredWeatherPackage.isBlank()) {
            "Auto-detect"
        } else {
            UniversalAppRouter.discoverWeatherApps(ctx)
                .firstOrNull { it.packageName == prefs.preferredWeatherPackage }
                ?.label ?: prefs.preferredWeatherPackage
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_weather,
            title = ctx.getString(R.string.settings_preferred_weather_app),
            subtitle = ctx.getString(R.string.settings_choose_which_installed_weather_app_opens_whe),
            chipText = weatherLabel,
            chipAccent = prefs.preferredWeatherPackage.isNotBlank(),
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_weather_app"
        ) {
            SettingsUniversalPickersSheet.showWeatherAppPickerSheet(ctx, palette, prefs.preferredWeatherPackage) { pkg ->
                graph.store.updatePrefs { it.copy(preferredWeatherPackage = pkg) }
                host.rebuildUi()
            }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.settings_live_activities_priority_alerts),
            subtitle = ctx.getString(R.string.settings_rides_sports_timers_calls_top_2_dismissable),
            checked = prefs.smartspaceShowNotifications,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_notifications"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowNotifications = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_alarm,
            title = ctx.getString(R.string.settings_next_alarm),
            subtitle = ctx.getString(R.string.settings_show_upcoming_alarm_within_the_next_12_hours),
            checked = prefs.smartspaceShowAlarm,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_alarm"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowAlarm = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_battery,
            title = ctx.getString(R.string.settings_charging_eta_low_battery),
            subtitle = ctx.getString(R.string.settings_surface_charge_time_remaining_or_low_battery),
            checked = prefs.smartspaceShowBattery,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_battery"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowBattery = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_bluetooth,
            title = ctx.getString(R.string.settings_bluetooth_accessory_battery),
            subtitle = ctx.getString(R.string.settings_earbuds_watch_battery_level_when_connected),
            checked = prefs.smartspaceShowBluetooth,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(smartspaceShowBluetooth = on) }
        }

        ui.addSectionHeader(ctx.getString(R.string.settings_contextual_intelligence_zero_battery))
        ui.addSwitch(
            iconRes = R.drawable.ic_qr_code,
            title = ctx.getString(R.string.settings_instant_place_cards),
            subtitle = ctx.getString(R.string.settings_surface_costco_gym_apps_or_offline_full_brig),
            checked = prefs.instantPlaceCardsEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "smartspace_place_cards"
        ) { on ->
            graph.store.updatePrefs { it.copy(instantPlaceCardsEnabled = on) }
            graph.smartspace.refreshPassiveLocation()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_pin,
            title = "Manage Place Cards (${graph.store.placeCards.value.size})",
            subtitle = ctx.getString(R.string.settings_add_memberships_qr_codes_or_pass_images_for),
            chipText = ctx.getString(R.string.settings_manage),
            chipAccent = true,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_manage_places"
        ) {
            host.placeAndLocationSheets.showPlaceCardsManagerSheet()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_delivery,
            title = ctx.getString(R.string.settings_pickup_locker_code_radar),
            subtitle = ctx.getString(R.string.settings_extract_locker_pins_order_pickup_s_flight_ga),
            checked = prefs.pickupRadarEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_pickup_radar"
        ) { on ->
            graph.store.updatePrefs { it.copy(pickupRadarEnabled = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_flight,
            title = ctx.getString(R.string.settings_contextual_ghost_actions),
            subtitle = ctx.getString(R.string.settings_temporary_1_tap_cards_for_travel_events_conn),
            checked = prefs.ghostActionsEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "smartspace_ghost_actions"
        ) { on ->
            graph.store.updatePrefs { it.copy(ghostActionsEnabled = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.settings_smart_check_in),
            subtitle = ctx.getString(R.string.settings_quiet_yes_no_strip_below_smartspace_only_whe),
            checked = prefs.smartCheckInEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "smartspace_smart_check_in"
        ) { on ->
            graph.store.updatePrefs { it.copy(smartCheckInEnabled = on) }
        }

        ui.addSectionHeader(ctx.getString(R.string.settings_smart_parked_car_zero_gps))
        ui.addSwitch(
            iconRes = R.drawable.ic_ride,
            title = ctx.getString(R.string.settings_auto_detect_parked_car),
            subtitle = ctx.getString(R.string.settings_drops_a_parked_card_when_your_car_bluetooth),
            checked = prefs.parkedCarEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "smartspace_parked_car"
        ) { on ->
            graph.store.updatePrefs { it.copy(parkedCarEnabled = on) }
            if (on && !graph.parkedCarController.hasBluetoothPermission()) {
                host.openBluetoothWithDisclosure(alsoScan = false)
            }
            graph.parkedCarController.syncRegistration()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_bluetooth,
            title = ctx.getString(R.string.settings_car_bluetooth_device),
            subtitle = ctx.getString(R.string.settings_filter_which_paired_bluetooth_device_trigger),
            chipText = prefs.parkedCarDeviceName.ifBlank { "Auto-detect" },
            chipAccent = prefs.parkedCarDeviceName.isNotBlank(),
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            if (!graph.parkedCarController.hasBluetoothPermission()) {
                host.openBluetoothWithDisclosure(alsoScan = false)
                return@addActionRow
            }
            val bonded = graph.parkedCarController.listBondedBluetoothDeviceNames()
            val curDevice = graph.store.prefs.value.parkedCarDeviceName
            val currentPalette = OrbitTheme.resolve(ctx)
            OrbitUi.createBottomSheet(
                context = ctx,
                palette = currentPalette,
                title = ctx.getString(R.string.settings_car_bluetooth_device),
                subtitle = ctx.getString(R.string.settings_choose_your_car_bluetooth_or_keep_auto_detec)
            ) { dialog, col ->
                val options = listOf("" to "Auto-detect Any Car Bluetooth") + bonded.map { it to it }
                options.forEachIndexed { idx, (storedVal, label) ->
                    val pos = when {
                        options.size == 1 -> OrbitUi.SegmentPos.SINGLE
                        idx == 0 -> OrbitUi.SegmentPos.TOP
                        idx == options.lastIndex -> OrbitUi.SegmentPos.BOTTOM
                        else -> OrbitUi.SegmentPos.MIDDLE
                    }
                    col.addView(
                        OrbitUi.sheetActionRow(
                            context = ctx,
                            palette = currentPalette,
                            iconRes = R.drawable.ic_bluetooth,
                            title = label,
                            pos = pos,
                            tintPrimary = curDevice == storedVal,
                            bottomMarginDp = if (idx == options.lastIndex) 0 else 2
                        ) {
                            dialog.dismiss()
                            graph.store.updatePrefs { it.copy(parkedCarDeviceName = storedVal) }
                            graph.parkedCarController.syncRegistration()
                            host.rebuildUi()
                        }
                    )
                }
            }.show()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_add,
            title = ctx.getString(R.string.settings_drop_test_parked_card),
            subtitle = ctx.getString(R.string.settings_test_level_pillar_notes_photo_snap_and_meter),
            chipText = ctx.getString(R.string.settings_drop),
            chipAccent = true,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            val deviceLabel = graph.store.prefs.value.parkedCarDeviceName.ifBlank { "My Car" }
            if (!graph.store.prefs.value.parkedCarEnabled) {
                graph.store.updatePrefs { it.copy(parkedCarEnabled = true) }
            }
            graph.parkedCarController.recordCarParked(deviceLabel)
            Toast.makeText(ctx, R.string.settings_parked_card_added_to_smartspace_feed, Toast.LENGTH_SHORT).show()
            host.rebuildUi()
        }
    }


}
