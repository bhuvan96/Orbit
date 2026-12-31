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
import com.orbit.launcher.core.AutoMindfulScope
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

internal class FocusSettingsSection(private val host: SettingsHost) {
    private val ctx get() = host.activity
    private val graph get() = host.graph
    private val ui: OrbitSettingsWidgets get() = host.ui
    private val palette get() = host.palette
    private val contentCol get() = host.contentCol

    fun renderFocusPage(prefs: OrbitPrefs) {
        ui.addFocusModeCard(
            active = prefs.focusMode,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "focus_mode_selector"
        ) { mode ->
            graph.store.updatePrefs { it.copy(focusMode = mode) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Mindful Pause Apps (${prefs.mindfulPackages.size})",
            subtitle = ctx.getString(R.string.settings_show_a_2_second_breathing_check_in_timed_unl),
            chipText = ctx.getString(R.string.settings_choose),
            chipAccent = true,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "focus_mindful_apps"
        ) {
            val allApps = graph.catalog.snapshot.value.apps
            val preselected = allApps.filter { it.key.packageName in prefs.mindfulPackages }.mapTo(LinkedHashSet()) { it.key }
            AppPickerSheet.show(
                context = ctx,
                title = ctx.getString(R.string.settings_mindful_pause_apps),
                actionLabel = "Save",
                apps = allApps,
                iconPipeline = graph.iconPipeline,
                showTitleInput = false,
                preselectedKeys = preselected,
                allowEmptyConfirm = true
            ) { _, picked ->
                val pkgs = picked.mapTo(HashSet()) { it.packageName }
                graph.store.updatePrefs { it.copy(mindfulPackages = pkgs) }
                if (pkgs.isNotEmpty() &&
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU &&
                    ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
                    != android.content.pm.PackageManager.PERMISSION_GRANTED
                ) {
                    host.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS))
                }
                host.rebuildUi()
            }
        }
        val usageGranted = UsageAccessSource.hasPermission(ctx)
        val effectiveLimit = prefs.autoMindfulDailyLimitMinutes.coerceIn(
            com.orbit.launcher.mindful.CompulsiveCheckDetector.MIN_DAILY_LIMIT_MINUTES,
            com.orbit.launcher.mindful.CompulsiveCheckDetector.MAX_DAILY_LIMIT_MINUTES
        )
        val limitLabel = com.orbit.launcher.mindful.CompulsiveCheckDetector.formatMinutes(effectiveLimit)
        val scopeLabel = prefs.autoMindfulScope.displayLabel
        ui.addSwitch(
            iconRes = R.drawable.ic_shield,
            title = ctx.getString(R.string.settings_smart_auto_mindful),
            subtitle = if (usageGranted) {
                "Auto-pause $scopeLabel after $limitLabel+ spent today (excludes utilities, Search & Maps)"
            } else {
                "Auto-pause $scopeLabel after $limitLabel+ today — needs Usage Access"
            },
            checked = prefs.compulsiveCheckGuardEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "focus_auto_mindful"
        ) { on ->
            graph.store.updatePrefs { cur ->
                cur.copy(
                    compulsiveCheckGuardEnabled = on,
                    usageAccessEnabled = if (on) true else cur.usageAccessEnabled
                )
            }
            if (on && !UsageAccessSource.hasPermission(ctx)) {
                UsageAccessSource.openSettings(ctx)
            }
            host.rebuildUi()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = "Auto-Mindful Scope",
            subtitle = if (prefs.autoMindfulScope == AutoMindfulScope.DISTRACTION_APPS) {
                "Applies to Social, Video & Games apps only"
            } else {
                "Applies to all non-utility apps (excludes Search, Maps & system tools)"
            },
            chipText = scopeLabel,
            chipAccent = prefs.compulsiveCheckGuardEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "focus_auto_mindful_scope"
        ) {
            val next = if (graph.store.prefs.value.autoMindfulScope == AutoMindfulScope.DISTRACTION_APPS) {
                AutoMindfulScope.ALL_NON_UTILITY
            } else {
                AutoMindfulScope.DISTRACTION_APPS
            }
            graph.store.updatePrefs { it.copy(autoMindfulScope = next) }
            host.rebuildUi()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = ctx.getString(R.string.settings_daily_single_app_limit),
            subtitle = ctx.getString(R.string.settings_trigger_mindful_pause_once_you_spend_this_lo),
            chipText = limitLabel,
            chipAccent = prefs.compulsiveCheckGuardEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "focus_auto_mindful_limit"
        ) {
            val cur = graph.store.prefs.value.autoMindfulDailyLimitMinutes.let {
                if (it in setOf(15, 30, 45, 60)) it else 30
            }
            val next = when (cur) {
                15 -> 30
                30 -> 45
                45 -> 60
                else -> 15
            }
            graph.store.updatePrefs { it.copy(autoMindfulDailyLimitMinutes = next) }
            host.rebuildUi()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Auto-Mindful Exempt Apps (${prefs.autoMindfulExemptPackages.size})",
            subtitle = "Apps that will never trigger automatic daily-limit pauses",
            chipText = ctx.getString(R.string.settings_choose),
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "focus_auto_mindful_exempt"
        ) {
            val allApps = graph.catalog.snapshot.value.apps
            val preselected = allApps.filter { it.key.packageName in prefs.autoMindfulExemptPackages }
                .mapTo(LinkedHashSet()) { it.key }
            AppPickerSheet.show(
                context = ctx,
                title = "Auto-Mindful Exempt Apps",
                actionLabel = "Save",
                apps = allApps,
                iconPipeline = graph.iconPipeline,
                showTitleInput = false,
                preselectedKeys = preselected,
                allowEmptyConfirm = true
            ) { _, picked ->
                val pkgs = picked.mapTo(HashSet()) { it.packageName }
                graph.store.updatePrefs { it.copy(autoMindfulExemptPackages = pkgs) }
                host.rebuildUi()
            }
        }
        val overlayOn = Settings.canDrawOverlays(ctx)
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = ctx.getString(R.string.settings_blurred_in_app_mindful_check_in),
            subtitle = if (overlayOn) {
                "Active — blurs timed apps when time's up & catches deep links/Recents"
            } else {
                "Enable 'Display over other apps' to blur apps on time's up & deep links instead of notifying"
            },
            chipText = if (overlayOn) "Active" else "Enable",
            chipAccent = !overlayOn,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "focus_blurred_overlay"
        ) {
            host.openOverlayWithDisclosure()
        }

        ui.addSectionHeader(ctx.getString(R.string.settings_context_modes_zero_polling))
        ui.addSwitch(
            iconRes = R.drawable.ic_headphones,
            title = ctx.getString(R.string.settings_audio_commute_mode),
            subtitle = ctx.getString(R.string.settings_surface_audio_media_apps_in_smart_dock_when),
            checked = prefs.contextAudioModeEnabled,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "focus_context_audio"
        ) { on ->
            graph.store.updatePrefs { it.copy(contextAudioModeEnabled = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_calendar,
            title = ctx.getString(R.string.settings_meeting_work_focus_mode),
            subtitle = ctx.getString(R.string.settings_auto_activate_work_focus_during_active_calen),
            checked = prefs.contextMeetingModeEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) { on ->
            graph.store.updatePrefs { it.copy(contextMeetingModeEnabled = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_shield,
            title = ctx.getString(R.string.settings_night_wind_down_mode),
            subtitle = ctx.getString(R.string.settings_auto_monochrome_icons_stricter_mindful_pause),
            checked = prefs.contextWindDownEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "focus_wind_down"
        ) { on ->
            graph.store.updatePrefs { it.copy(contextWindDownEnabled = on) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_alarm,
            title = ctx.getString(R.string.settings_wind_down_schedule),
            subtitle = "Active between ${formatHour24(prefs.windDownStartHour)} and ${formatHour24(prefs.windDownEndHour)}",
            chipText = "${prefs.windDownStartHour}:00–${prefs.windDownEndHour}:00",
            chipAccent = prefs.contextWindDownEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE
        ) {
            showWindDownScheduleSheet(prefs)
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_ride,
            title = ctx.getString(R.string.settings_before_you_leave_card),
            subtitle = ctx.getString(R.string.settings_morning_unplug_15m_pre_event_departure_brief),
            checked = prefs.departureCardEnabled,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "focus_departure_card"
        ) { on ->
            graph.store.updatePrefs { it.copy(departureCardEnabled = on) }
        }
    }


    private fun showWindDownScheduleSheet(prefs: OrbitPrefs) {
        var selectedStart = prefs.windDownStartHour
        var selectedEnd = prefs.windDownEndHour
        val startOptions = listOf(20, 21, 22, 23, 0)
        val endOptions = listOf(5, 6, 7, 8)
        val startButtons = ArrayList<TextView>(startOptions.size)
        val endButtons = ArrayList<TextView>(endOptions.size)

        fun styleChips() {
            startOptions.forEachIndexed { idx, hour ->
                val active = hour == selectedStart
                startButtons[idx].apply {
                    background = OrbitUi.rippleCard(
                        fillColor = if (active) palette.primaryContainer else palette.surfaceContainerHighest,
                        radiusPx = ctx.dp(OrbitRadii.CHIP).toFloat(),
                        palette = palette
                    )
                    setTextColor(if (active) palette.onPrimaryContainer else palette.onSurfaceVariant)
                }
            }
            endOptions.forEachIndexed { idx, hour ->
                val active = hour == selectedEnd
                endButtons[idx].apply {
                    background = OrbitUi.rippleCard(
                        fillColor = if (active) palette.primaryContainer else palette.surfaceContainerHighest,
                        radiusPx = ctx.dp(OrbitRadii.CHIP).toFloat(),
                        palette = palette
                    )
                    setTextColor(if (active) palette.onPrimaryContainer else palette.onSurfaceVariant)
                }
            }
        }

        OrbitUi.createBottomSheet(
            context = ctx,
            palette = palette,
            title = ctx.getString(R.string.settings_wind_down_schedule),
            subtitle = ctx.getString(R.string.settings_choose_start_and_end_hours_independently)
        ) { sheet, col ->
            fun addHourSection(label: String, hours: List<Int>, isStart: Boolean, buttons: MutableList<TextView>) {
                col.addView(TextView(ctx).apply {
                    text = label
                    textSize = 11.5f
                    letterSpacing = 0.08f
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setTextColor(palette.primary)
                    setPadding(ctx.dp(4), ctx.dp(4), ctx.dp(4), ctx.dp(8))
                })
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                hours.forEachIndexed { idx, hour ->
                    val btn = TextView(ctx).apply {
                        text = formatHour24(hour).replace(":00 ", "\n")
                        textSize = 12f
                        gravity = Gravity.CENTER
                        minHeight = ctx.dp(OrbitSpacing.MIN_TOUCH_DP)
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        setPadding(ctx.dp(6), ctx.dp(8), ctx.dp(6), ctx.dp(8))
                        setOnClickListener {
                            OrbitUi.haptic(this, HapticPreset.TAP)
                            if (isStart) selectedStart = hour else selectedEnd = hour
                            styleChips()
                        }
                    }
                    buttons += btn
                    row.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx < hours.lastIndex) marginEnd = ctx.dp(6)
                    })
                }
                col.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = ctx.dp(14)
                })
            }

            addHourSection("START HOUR", startOptions, isStart = true, buttons = startButtons)
            addHourSection("END HOUR", endOptions, isStart = false, buttons = endButtons)
            styleChips()

            val saveBtn = TextView(ctx).apply {
                text = ctx.getString(R.string.settings_save_schedule)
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
                    graph.store.updatePrefs {
                        it.copy(windDownStartHour = selectedStart, windDownEndHour = selectedEnd)
                    }
                    host.rebuildUi()
                }
            }
            col.addView(saveBtn)
        }.show()
    }

    private fun formatHour24(hour: Int): String {
        val h = hour.coerceIn(0, 23)
        return when {
            h == 0 -> "12:00 AM"
            h < 12 -> "$h:00 AM"
            h == 12 -> "12:00 PM"
            else -> "${h - 12}:00 PM"
        }
    }


}
