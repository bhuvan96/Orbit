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

internal class AppearanceSettingsSection(private val host: SettingsHost) {
    private val ctx get() = host.activity
    private val graph get() = host.graph
    private val ui: OrbitSettingsWidgets get() = host.ui
    private val palette get() = host.palette
    private val contentCol get() = host.contentCol

    fun renderAppearancePage(prefs: OrbitPrefs) {
        ui.addIconShapePicker(
            active = prefs.iconShape,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "appearance_icon_shape"
        ) { shape ->
            graph.store.updatePrefs { it.copy(iconShape = shape) }
            host.syncIconPipelineStyle()
        }

        var themedSwitchRef: MaterialSwitch? = null
        var autoMonoSwitchRef: MaterialSwitch? = null
        var syncingSwitches = false

        themedSwitchRef = ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.settings_material_you_themed_icons),
            subtitle = ctx.getString(R.string.settings_tint_icons_with_your_live_wallpaper_palette),
            checked = prefs.themedIcons,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_themed_icons"
        ) { on ->
            if (syncingSwitches) return@addSwitch
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(themedIcons = on) }
            host.syncIconPipelineStyle()
            autoMonoSwitchRef?.alpha = if (on) 1f else 0.55f
        }

        autoMonoSwitchRef = ui.addSwitch(
            iconRes = R.drawable.ic_apps,
            title = ctx.getString(R.string.settings_universal_auto_monochrome),
            subtitle = ctx.getString(R.string.settings_extract_crisp_monochrome_glyphs_for_apps_wit),
            checked = prefs.autoMonochrome,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_auto_monochrome"
        ) { on ->
            if (syncingSwitches) return@addSwitch
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            val enableThemed = on && !graph.store.prefs.value.themedIcons
            graph.store.updatePrefs {
                it.copy(
                    autoMonochrome = on,
                    themedIcons = if (enableThemed) true else it.themedIcons
                )
            }
            if (enableThemed) {
                syncingSwitches = true
                themedSwitchRef?.isChecked = true
                syncingSwitches = false
                autoMonoSwitchRef?.alpha = 1f
            }
            host.syncIconPipelineStyle()
        }
        autoMonoSwitchRef.alpha = if (prefs.themedIcons) 1f else 0.55f

        ui.addSwitch(
            iconRes = R.drawable.ic_tune,
            title = ctx.getString(R.string.settings_show_home_app_labels),
            subtitle = ctx.getString(R.string.settings_turn_off_for_a_clean_minimalist_icon_only_ho),
            checked = prefs.showHomeLabels,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_home_labels"
        ) { on ->
            OrbitUi.haptic(contentCol, HapticPreset.TAP)
            graph.store.updatePrefs { it.copy(showHomeLabels = on) }
        }

        ui.addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.settings_accent_palette),
            subtitle = prefs.accentPaletteMode.subtitle,
            chipText = prefs.accentPaletteMode.displayName,
            chipAccent = true,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "appearance_accent_palette"
        ) {
            SettingsUniversalPickersSheet.showAccentPaletteSheet(ctx, palette, prefs.accentPaletteMode) { chosen ->
                graph.store.updatePrefs { it.copy(accentPaletteMode = chosen) }
                OrbitTheme.configure(chosen, graph.store.prefs.value.wallpaperLabelContrast)
                host.syncIconPipelineStyle()
                host.rebuildUi()
            }
        }

        ui.addDockSearchActionPicker(
            active = prefs.dockSearchAction,
            pos = OrbitUi.SegmentPos.BOTTOM,
            itemId = "appearance_dock_chip"
        ) { action ->
            graph.store.updatePrefs { it.copy(dockSearchAction = action) }
        }

        ui.addCollapsibleGroup(
            groupId = "adv_appearance",
            title = "Advanced Visuals",
            subtitle = "Auto-monochrome, label contrast, parallax & blur style",
            expanded = host.isGroupExpanded("adv_appearance"),
            itemCount = 4,
            onToggle = { host.setGroupExpanded("adv_appearance", it) }
        ) {
            ui.addActionRow(
                iconRes = R.drawable.ic_wallpaper,
                title = ctx.getString(R.string.settings_home_label_contrast),
                subtitle = prefs.wallpaperLabelContrast.subtitle,
                chipText = prefs.wallpaperLabelContrast.displayName,
                chipAccent = false,
                pos = OrbitUi.SegmentPos.TOP,
                itemId = "appearance_label_contrast"
            ) {
                SettingsUniversalPickersSheet.showLabelContrastSheet(ctx, palette, prefs.wallpaperLabelContrast) { chosen ->
                    graph.store.updatePrefs { it.copy(wallpaperLabelContrast = chosen) }
                    OrbitTheme.configure(graph.store.prefs.value.accentPaletteMode, chosen)
                    host.rebuildUi()
                }
            }

            ui.addSwitch(
                iconRes = R.drawable.ic_wallpaper,
                title = ctx.getString(R.string.settings_wallpaper_parallax_depth),
                subtitle = ctx.getString(R.string.settings_continuous_wallpaper_glide_across_screens_zo),
                checked = prefs.wallpaperParallaxEnabled,
                pos = OrbitUi.SegmentPos.MIDDLE,
                itemId = "appearance_parallax"
            ) { on ->
                OrbitUi.haptic(contentCol, HapticPreset.TAP)
                graph.store.updatePrefs { it.copy(wallpaperParallaxEnabled = on) }
            }

            ui.addSwitch(
                iconRes = R.drawable.ic_sparkle,
                title = ctx.getString(R.string.settings_frosted_glass_blur_effects),
                subtitle = ctx.getString(R.string.settings_translucent_surfaces_hardware_blur_behind_se),
                checked = prefs.blurEnabled,
                pos = OrbitUi.SegmentPos.MIDDLE,
                itemId = "appearance_blur"
            ) { on ->
                OrbitUi.haptic(contentCol, HapticPreset.TAP)
                graph.store.updatePrefs { it.copy(blurEnabled = on) }
                host.rebuildUi()
            }

            ui.addActionRow(
                iconRes = R.drawable.ic_tune,
                title = ctx.getString(R.string.settings_surface_blur_style),
                subtitle = prefs.blurStyle.subtitle,
                chipText = prefs.blurStyle.displayName.substringBefore(" ("),
                chipAccent = prefs.blurEnabled,
                pos = OrbitUi.SegmentPos.BOTTOM,
                itemId = "appearance_blur_style"
            ) {
                val oemTier = OemCompatProfile.current(ctx).blurTier
                SettingsUniversalPickersSheet.showBlurStyleSheet(ctx, palette, prefs.blurStyle, oemTier) { chosen ->
                    graph.store.updatePrefs { it.copy(blurStyle = chosen) }
                    host.rebuildUi()
                }
            }
        }
    }


}
