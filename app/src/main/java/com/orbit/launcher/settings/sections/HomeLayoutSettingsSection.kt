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

internal class HomeLayoutSettingsSection(private val host: SettingsHost) {
    private val ctx get() = host.activity
    private val graph get() = host.graph
    private val ui: OrbitSettingsWidgets get() = host.ui
    private val palette get() = host.palette
    private val contentCol get() = host.contentCol

    fun renderHomeLayoutPage(prefs: OrbitPrefs, pageCount: Int) {
        ui.addGridSizeSelector(
            cols = prefs.gridColumns,
            rows = prefs.gridRows,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "layout_grid_size"
        ) { c, r ->
            graph.store.updatePrefs { it.copy(gridColumns = c, gridRows = r) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_widgets,
            title = "Home Screens ($pageCount)",
            subtitle = ctx.getString(R.string.settings_long_press_home_background_to_add_or_manage),
            chipText = if (pageCount > 1) "$pageCount pages" else "1 page",
            chipAccent = pageCount > 1,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "layout_home_screens"
        ) {
            Toast.makeText(ctx, R.string.settings_long_press_empty_home_screen_add_screen_or_s, Toast.LENGTH_SHORT).show()
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_search,
            title = ctx.getString(R.string.settings_bottom_search_pill),
            subtitle = ctx.getString(R.string.settings_show_universal_search_bar_inside_the_dock),
            checked = prefs.showDockSearchPill,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "layout_dock_search_pill"
        ) { on ->
            graph.store.updatePrefs { it.copy(showDockSearchPill = on) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_search,
            title = ctx.getString(R.string.settings_dock_search_provider),
            subtitle = prefs.dockSearchProvider.subtitle,
            chipText = prefs.dockSearchProvider.displayName,
            chipAccent = prefs.showDockSearchPill,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "layout_dock_search_provider"
        ) {
            SettingsUniversalPickersSheet.showDockSearchProviderSheet(ctx, palette, prefs.dockSearchProvider) { chosen ->
                graph.store.updatePrefs { it.copy(dockSearchProvider = chosen) }
                host.rebuildUi()
            }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_apps,
            title = ctx.getString(R.string.settings_recent_app_in_dock),
            subtitle = ctx.getString(R.string.settings_auto_suggest_most_recently_used_app_in_botto),
            checked = prefs.showRecentDockApp,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "layout_recent_dock"
        ) { on ->
            graph.store.updatePrefs { it.copy(showRecentDockApp = on) }
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_tune,
            title = ctx.getString(R.string.settings_haptic_feedback),
            subtitle = ctx.getString(R.string.settings_crisp_tactile_vibration_feedback_on_gestures),
            checked = prefs.hapticsEnabled && prefs.hapticIntensity != HapticIntensity.OFF,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "layout_haptics"
        ) { on ->
            graph.store.updatePrefs {
                it.copy(
                    hapticsEnabled = on,
                    hapticIntensity = if (on && it.hapticIntensity == HapticIntensity.OFF) {
                        HapticIntensity.STANDARD
                    } else if (!on) {
                        HapticIntensity.OFF
                    } else {
                        it.hapticIntensity
                    }
                )
            }
            host.rebuildUi()
        }

        ui.addCollapsibleGroup(
            groupId = "adv_layout",
            title = "Advanced Layout & Feedback",
            subtitle = "Context-aware audio dock & haptic intensity",
            expanded = host.isGroupExpanded("adv_layout"),
            itemCount = 2,
            onToggle = { host.setGroupExpanded("adv_layout", it) }
        ) {
            ui.addSwitch(
                iconRes = R.drawable.ic_headphones,
                title = ctx.getString(R.string.settings_context_aware_audio_dock),
                subtitle = ctx.getString(R.string.settings_surface_your_music_app_in_dock_when_bluetoot),
                checked = prefs.smartAudioDockEnabled,
                pos = OrbitUi.SegmentPos.TOP,
                itemId = "layout_audio_dock"
            ) { on ->
                graph.store.updatePrefs { it.copy(smartAudioDockEnabled = on) }
            }
            ui.addActionRow(
                iconRes = R.drawable.ic_tune,
                title = ctx.getString(R.string.settings_haptic_intensity),
                subtitle = prefs.hapticIntensity.subtitle,
                chipText = if (prefs.hapticsEnabled) prefs.hapticIntensity.displayName else "Off",
                chipAccent = prefs.hapticsEnabled && prefs.hapticIntensity != HapticIntensity.OFF,
                pos = OrbitUi.SegmentPos.BOTTOM,
                itemId = "layout_haptic_intensity"
            ) {
                SettingsUniversalPickersSheet.showHapticIntensitySheet(ctx, palette, prefs.hapticIntensity) { chosen ->
                    graph.store.updatePrefs {
                        it.copy(
                            hapticIntensity = chosen,
                            hapticsEnabled = chosen != HapticIntensity.OFF
                        )
                    }
                    host.rebuildUi()
                }
            }
        }
    }


}
