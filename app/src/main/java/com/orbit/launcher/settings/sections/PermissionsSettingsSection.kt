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

internal class PermissionsSettingsSection(private val host: SettingsHost) {
    private val ctx get() = host.activity
    private val graph get() = host.graph
    private val ui: OrbitSettingsWidgets get() = host.ui
    private val palette get() = host.palette
    private val contentCol get() = host.contentCol

    fun renderPermissionsPage(prefs: OrbitPrefs) {
        val deviceSnapshot = OemCompatProfile.current(ctx)
        ui.addSectionHeader(ctx.getString(R.string.settings_device_compatibility_health))
        ui.addActionRow(
            iconRes = R.drawable.ic_battery,
            title = ctx.getString(R.string.settings_device_compatibility_battery_health),
            subtitle = "${deviceSnapshot.family.displayName} • ${if (deviceSnapshot.isBatteryUnrestricted) "Battery Unrestricted" else "View 2-step background guide"}",
            chipText = if (deviceSnapshot.isBatteryUnrestricted) "Healthy" else "Guide",
            chipAccent = !deviceSnapshot.isBatteryUnrestricted,
            pos = OrbitUi.SegmentPos.SINGLE,
            itemId = "perm_device_health"
        ) {
            SettingsDeviceHealthSheet.show(
                context = ctx,
                palette = palette,
                onRequestDefaultHome = { host.requestDefaultHome() },
                onOpenPipGuide = { host.showPipHelperSheet() }
            )
        }

        // ---- Opt-In Online Features & Passive Coarse Location (Default OFF) ----
        ui.addSectionHeader(ctx.getString(R.string.settings_online_features_passive_location_opt_in))
        val locationGranted = SettingsSystemHelper.hasPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) ||
            SettingsSystemHelper.hasPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        val cachedWeather = graph.store.weatherCache.value
        val weatherSubtitle = when {
            !prefs.onlineFeaturesEnabled -> "Enable Online Features above to fetch Open-Meteo weather"
            !prefs.onlineWeatherEnabled -> ctx.getString(R.string.settings_open_meteo_45m_cache_shown_directly_above_th)
            cachedWeather != null -> {
                val tempStr = if (prefs.weatherUseFahrenheit) {
                    "${kotlin.math.round(cachedWeather.temperatureC * 9.0 / 5.0 + 32.0).toInt()}°F"
                } else {
                    "${kotlin.math.round(cachedWeather.temperatureC).toInt()}°C"
                }
                val citySuffix = cachedWeather.locationLabel.takeIf { it.isNotBlank() }?.let { " • $it" }.orEmpty()
                "Showing $tempStr$citySuffix (45m cache)"
            }
            prefs.manualWeatherLat == null && (!prefs.passiveLocationEnabled || !locationGranted) ->
                "Enable Passive Location or set a Manual Weather City below"
            else -> ctx.getString(R.string.settings_open_meteo_45m_cache_shown_directly_above_th)
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_weather,
            title = ctx.getString(R.string.settings_enable_online_features),
            subtitle = ctx.getString(R.string.settings_default_off_keyless_https_only_for_weather_f),
            checked = prefs.onlineFeaturesEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "perm_online_master"
        ) { on ->
            graph.store.updatePrefs { current ->
                current.copy(
                    onlineFeaturesEnabled = on,
                    passiveLocationEnabled = if (on && locationGranted && current.manualWeatherLat == null && !current.passiveLocationEnabled) {
                        true
                    } else {
                        current.passiveLocationEnabled
                    }
                )
            }
            if (on && graph.store.prefs.value.onlineWeatherEnabled) {
                ctx.lifecycleScope.launch {
                    graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = true)
                    host.rebuildUi()
                }
            }
            host.rebuildUi()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_weather,
            title = ctx.getString(R.string.settings_weather_above_day_date),
            subtitle = weatherSubtitle,
            checked = prefs.onlineWeatherEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "perm_online_weather"
        ) { on ->
            graph.store.updatePrefs { current ->
                current.copy(
                    onlineWeatherEnabled = on,
                    onlineFeaturesEnabled = if (on) true else current.onlineFeaturesEnabled,
                    passiveLocationEnabled = if (on && locationGranted && current.manualWeatherLat == null) {
                        true
                    } else {
                        current.passiveLocationEnabled
                    }
                )
            }
            if (on) {
                ctx.lifecycleScope.launch {
                    graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = true)
                    host.rebuildUi()
                }
            }
            host.rebuildUi()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = ctx.getString(R.string.settings_temperature_unit),
            subtitle = ctx.getString(R.string.settings_display_header_weather_in_fahrenheit_or_cels),
            chipText = if (prefs.weatherUseFahrenheit) "°F" else "°C",
            chipAccent = prefs.onlineFeaturesEnabled && prefs.onlineWeatherEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            graph.store.updatePrefs { it.copy(weatherUseFahrenheit = !it.weatherUseFahrenheit) }
            host.rebuildUi()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_weather,
            title = ctx.getString(R.string.settings_passive_coarse_location),
            subtitle = if (locationGranted) {
                "Uses fused/network coarse location only (~1 km rounded, zero GPS wake)"
            } else {
                "Optional: allow coarse location for automatic local weather (never uses GPS)"
            },
            checked = prefs.passiveLocationEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { current ->
                current.copy(
                    passiveLocationEnabled = on,
                    onlineFeaturesEnabled = if (on) true else current.onlineFeaturesEnabled,
                    onlineWeatherEnabled = if (on) true else current.onlineWeatherEnabled
                )
            }
            if (on && !locationGranted) {
                host.openWithDisclosureIfNeeded(
                    alreadyGranted = false,
                    spec = PermissionDisclosureSpec(
                        iconRes = R.drawable.ic_weather,
                        title = ctx.getString(R.string.settings_passive_location_for_weather),
                        whatItEnables = ctx.getString(R.string.settings_reads_os_cached_coarse_location_when_home_op),
                        privacyGuarantee = ctx.getString(R.string.settings_rounded_coordinates_are_used_only_on_demand),
                        ifDeclined = ctx.getString(R.string.settings_weather_continues_working_if_you_set_a_manua)
                    )
                ) {
                    host.requestPermissions(arrayOf(Manifest.permission.ACCESS_COARSE_LOCATION))
                }
            } else if (on) {
                ctx.lifecycleScope.launch {
                    graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = true)
                    host.rebuildUi()
                }
            }
            host.rebuildUi()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_search,
            title = ctx.getString(R.string.settings_manual_weather_city),
            subtitle = prefs.manualWeatherCity.ifBlank { "Set a city if you prefer zero location permissions" },
            chipText = if (prefs.manualWeatherCity.isBlank()) "Set City" else "Change",
            chipAccent = prefs.onlineFeaturesEnabled && prefs.onlineWeatherEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            host.placeAndLocationSheets.showManualCitySheet(prefs)
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.settings_google_suggestions_live_currency),
            subtitle = ctx.getString(R.string.settings_live_google_search_suggestions_for_prompt_or),
            checked = prefs.onlineAnswersEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) { on ->
            graph.store.updatePrefs { it.copy(onlineAnswersEnabled = on) }
        }

        ui.addSectionHeader(ctx.getString(R.string.settings_usage_access_optional))
        val usageGranted = UsageAccessSource.hasPermission(ctx)
        ui.addSwitch(
            iconRes = R.drawable.ic_timer,
            title = ctx.getString(R.string.settings_real_screen_time_smart_mru_dock),
            subtitle = ctx.getString(R.string.settings_shows_today_s_real_usage_in_mindful_pause_im),
            checked = prefs.usageAccessEnabled,
            pos = OrbitUi.SegmentPos.TOP
        ) { on ->
            graph.store.updatePrefs { it.copy(usageAccessEnabled = on) }
            if (on && !usageGranted) {
                host.openUsageWithDisclosure(alreadyGranted = false)
            }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = ctx.getString(R.string.settings_usage_access_permission),
            subtitle = if (usageGranted) "Granted — queried only on Mindful Pause & Home resume" else "Tap Allow to enable Android Usage Access for Orbit",
            chipText = if (usageGranted) "Granted" else "Allow",
            chipAccent = !usageGranted,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "perm_usage_access"
        ) {
            host.openUsageWithDisclosure(alreadyGranted = usageGranted)
        }

        ui.addSectionHeader(ctx.getString(R.string.settings_system_permissions))
        val isHome = SettingsSystemHelper.isDefaultHome(ctx)
        ui.addActionRow(
            iconRes = R.drawable.ic_apps,
            title = ctx.getString(R.string.settings_default_home_launcher),
            subtitle = if (isHome) "Orbit is your active Home app" else "Required for Home button & app shortcuts",
            chipText = if (isHome) "Active" else "Set Default",
            chipAccent = !isHome,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "perm_default_home"
        ) {
            host.requestDefaultHome()
        }

        val notifOn = OrbitNotificationListener.isEnabled(ctx)
        ui.addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.settings_notification_access),
            subtitle = ctx.getString(R.string.settings_powers_live_activities_smartspace_alerts_med),
            chipText = if (notifOn) "Granted" else "Enable",
            chipAccent = !notifOn,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "perm_notifications"
        ) {
            host.openWithDisclosureIfNeeded(
                alreadyGranted = notifOn,
                spec = PermissionDisclosureSpec(
                    iconRes = R.drawable.ic_sparkle,
                    title = ctx.getString(R.string.settings_notification_access),
                    whatItEnables = ctx.getString(R.string.settings_displays_unread_icon_badges_smartspace_otp_p),
                    privacyGuarantee = ctx.getString(R.string.settings_notification_text_is_processed_100_locally_i),
                    ifDeclined = ctx.getString(R.string.settings_orbit_still_works_normally_as_a_home_launche)
                )
            ) {
                host.startSettingsActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
        }

        val overlayOn = Settings.canDrawOverlays(ctx)
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = ctx.getString(R.string.settings_display_over_other_apps),
            subtitle = ctx.getString(R.string.settings_enables_edge_flick_floating_pins_mindful_kee),
            chipText = if (overlayOn) "Granted" else "Allow",
            chipAccent = !overlayOn,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "perm_overlay"
        ) {
            host.openOverlayWithDisclosure()
        }

        val calGranted = SettingsSystemHelper.hasPermission(ctx, Manifest.permission.READ_CALENDAR)
        ui.addActionRow(
            iconRes = R.drawable.ic_calendar,
            title = ctx.getString(R.string.settings_calendar_access),
            subtitle = ctx.getString(R.string.settings_reads_local_calendar_instances_for_upcoming),
            chipText = if (calGranted) "Granted" else "Allow",
            chipAccent = !calGranted,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "perm_calendar_contacts_bt"
        ) {
            host.openWithDisclosureIfNeeded(
                alreadyGranted = calGranted,
                spec = PermissionDisclosureSpec(
                    iconRes = R.drawable.ic_calendar,
                    title = ctx.getString(R.string.settings_calendar_access),
                    whatItEnables = ctx.getString(R.string.settings_shows_upcoming_meeting_countdowns_1_tap_meet),
                    privacyGuarantee = ctx.getString(R.string.settings_orbit_queries_local_android_calendar_instanc),
                    ifDeclined = ctx.getString(R.string.settings_calendar_cards_stay_hidden_all_other_home_an)
                )
            ) {
                host.requestPermissions(arrayOf(Manifest.permission.READ_CALENDAR))
            }
        }

        val contactsGranted = SettingsSystemHelper.hasPermission(ctx, Manifest.permission.READ_CONTACTS)
        ui.addActionRow(
            iconRes = R.drawable.ic_phone,
            title = ctx.getString(R.string.settings_contacts_access),
            subtitle = ctx.getString(R.string.settings_enables_instant_people_search_in_command_pal),
            chipText = if (contactsGranted) "Granted" else "Allow",
            chipAccent = !contactsGranted,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            host.openWithDisclosureIfNeeded(
                alreadyGranted = contactsGranted,
                spec = PermissionDisclosureSpec(
                    iconRes = R.drawable.ic_phone,
                    title = ctx.getString(R.string.settings_contacts_access),
                    whatItEnables = ctx.getString(R.string.settings_lets_you_search_saved_people_in_command_pale),
                    privacyGuarantee = ctx.getString(R.string.settings_contacts_are_queried_locally_only_when_you_t),
                    ifDeclined = ctx.getString(R.string.settings_people_results_won_t_appear_in_command_palet)
                )
            ) {
                host.requestPermissions(arrayOf(Manifest.permission.READ_CONTACTS))
            }
        }

        val btGranted = SettingsSystemHelper.hasPermission(ctx, Manifest.permission.BLUETOOTH_CONNECT) &&
            SettingsSystemHelper.hasPermission(ctx, Manifest.permission.BLUETOOTH_SCAN)
        ui.addActionRow(
            iconRes = R.drawable.ic_bluetooth,
            title = ctx.getString(R.string.settings_bluetooth_devices),
            subtitle = ctx.getString(R.string.settings_enables_1_tap_audio_output_switching_parked),
            chipText = if (btGranted) "Granted" else "Allow",
            chipAccent = !btGranted,
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            if (btGranted) {
                host.requestPermissions(
                    arrayOf(
                        Manifest.permission.BLUETOOTH_CONNECT,
                        Manifest.permission.BLUETOOTH_SCAN
                    )
                )
            } else {
                host.openBluetoothWithDisclosure(alsoScan = true)
            }
        }
    }


}
