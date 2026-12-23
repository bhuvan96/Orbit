package com.orbit.launcher.settings

import com.orbit.launcher.R
import com.orbit.launcher.core.AccentPaletteMode
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticIntensity
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.SmartspacePosition
import com.orbit.launcher.core.WallpaperLabelContrast

enum class StarterPresetId {
    CLEAN_ORBIT,
    COMPACT_ONE_HAND,
    FOCUS_CALM,
    POWER_COCKPIT
}

data class StarterPresetSpec(
    val id: StarterPresetId,
    val title: String,
    val tagline: String,
    val subtitle: String,
    val iconRes: Int
)

data class PresetChange(
    val label: String,
    val before: String,
    val after: String
)

/**
 * Curated one-tap Starter Presets for Orbit Settings with pure diffing and safe Undo.
 * Preserves user-curated sets (hidden apps, mindful apps, aliases, quiet digest apps).
 */
object SettingsPresetsEngine {

    fun allPresets(): List<StarterPresetSpec> = listOf(
        StarterPresetSpec(
            id = StarterPresetId.CLEAN_ORBIT,
            title = "Clean Orbit",
            tagline = "4×4 • Color • Auto Blur",
            subtitle = "Balanced universal Android grid, full-color icons, auto blur & calm defaults.",
            iconRes = R.drawable.ic_apps
        ),
        StarterPresetSpec(
            id = StarterPresetId.COMPACT_ONE_HAND,
            title = "Compact One-Hand",
            tagline = "4×5 • Bottom • Light",
            subtitle = "Thumb-friendly layout with bottom Smartspace, compact density & subtle haptics.",
            iconRes = R.drawable.ic_tune
        ),
        StarterPresetSpec(
            id = StarterPresetId.FOCUS_CALM,
            title = "Focus & Calm",
            tagline = "Mono • Minimal • Quiet",
            subtitle = "Monochrome themed icons, icon-only Home, Work Focus & Night Wind-Down.",
            iconRes = R.drawable.ic_shield
        ),
        StarterPresetSpec(
            id = StarterPresetId.POWER_COCKPIT,
            title = "Power Cockpit",
            tagline = "5×5 • Edge • Context",
            subtitle = "Dense 5×5 cockpit, Edge Flick panel, Clipboard chips & Place/Departure briefs.",
            iconRes = R.drawable.ic_sparkle
        )
    )

    fun isProPreset(presetId: StarterPresetId): Boolean =
        presetId == StarterPresetId.FOCUS_CALM || presetId == StarterPresetId.POWER_COCKPIT

    fun apply(
        presetId: StarterPresetId,
        current: OrbitPrefs,
        hasOverlayPermission: Boolean = true,
        hasLocationPermission: Boolean = true,
        hasProAccess: Boolean = true
    ): OrbitPrefs {
        if (!hasProAccess && isProPreset(presetId)) {
            return current
        }
        return when (presetId) {
            StarterPresetId.CLEAN_ORBIT -> current.copy(
                gridColumns = 4,
                gridRows = 4,
                themedIcons = false,
                autoMonochrome = false,
                showHomeLabels = true,
                blurEnabled = true,
                blurStyle = BlurStyle.AUTO,
                accentPaletteMode = AccentPaletteMode.SYSTEM_DYNAMIC,
                wallpaperLabelContrast = WallpaperLabelContrast.AUTO,
                wallpaperParallaxEnabled = true,
                smartspacePosition = SmartspacePosition.TOP,
                focusMode = FocusMode.ALL,
                contextWindDownEnabled = false
            )

            StarterPresetId.COMPACT_ONE_HAND -> current.copy(
                gridColumns = 4,
                gridRows = 5,
                showHomeLabels = true,
                blurEnabled = true,
                blurStyle = BlurStyle.AUTO,
                smartspacePosition = SmartspacePosition.BOTTOM,
                hapticsEnabled = true,
                hapticIntensity = HapticIntensity.LIGHT
            )

            StarterPresetId.FOCUS_CALM -> current.copy(
                themedIcons = true,
                autoMonochrome = true,
                showHomeLabels = false,
                blurEnabled = true,
                focusMode = FocusMode.WORK,
                contextWindDownEnabled = true,
                catchUpCapsuleEnabled = if (hasProAccess) true else current.catchUpCapsuleEnabled
            )

            StarterPresetId.POWER_COCKPIT -> current.copy(
                gridColumns = 5,
                gridRows = 5,
                showHomeLabels = true,
                blurEnabled = true,
                edgeFlickEnabled = if (hasOverlayPermission && hasProAccess) true else current.edgeFlickEnabled,
                clipboardIntentChipEnabled = true,
                instantPlaceCardsEnabled = if (hasLocationPermission) true else current.instantPlaceCardsEnabled,
                pickupRadarEnabled = if (hasProAccess) true else current.pickupRadarEnabled,
                departureCardEnabled = if (hasProAccess) true else current.departureCardEnabled,
                ghostActionsEnabled = if (hasProAccess) true else current.ghostActionsEnabled
            )
        }
    }

    fun describeChanges(
        presetId: StarterPresetId,
        current: OrbitPrefs,
        hasOverlayPermission: Boolean = true,
        hasLocationPermission: Boolean = true,
        hasProAccess: Boolean = true
    ): List<PresetChange> {
        val next = apply(
            presetId = presetId,
            current = current,
            hasOverlayPermission = hasOverlayPermission,
            hasLocationPermission = hasLocationPermission,
            hasProAccess = hasProAccess
        )
        val changes = ArrayList<PresetChange>()

        if (current.gridColumns != next.gridColumns || current.gridRows != next.gridRows) {
            changes += PresetChange(
                label = "Home Grid",
                before = "${current.gridColumns}×${current.gridRows}",
                after = "${next.gridColumns}×${next.gridRows}"
            )
        }
        if (current.themedIcons != next.themedIcons || current.autoMonochrome != next.autoMonochrome) {
            changes += PresetChange(
                label = "Icon Theme",
                before = iconStyleLabel(current),
                after = iconStyleLabel(next)
            )
        }
        if (current.accentPaletteMode != next.accentPaletteMode) {
            changes += PresetChange(
                label = "Accent Palette",
                before = current.accentPaletteMode.displayName,
                after = next.accentPaletteMode.displayName
            )
        }
        if (current.wallpaperLabelContrast != next.wallpaperLabelContrast) {
            changes += PresetChange(
                label = "Home Label Contrast",
                before = current.wallpaperLabelContrast.displayName,
                after = next.wallpaperLabelContrast.displayName
            )
        }
        if (current.showHomeLabels != next.showHomeLabels) {
            changes += PresetChange(
                label = "Home Icon Labels",
                before = onOff(current.showHomeLabels),
                after = onOff(next.showHomeLabels)
            )
        }
        if (current.blurEnabled != next.blurEnabled || current.blurStyle != next.blurStyle) {
            changes += PresetChange(
                label = "Surface Blur",
                before = if (current.blurEnabled) current.blurStyle.displayName else "Off",
                after = if (next.blurEnabled) next.blurStyle.displayName else "Off"
            )
        }
        if (current.hapticsEnabled != next.hapticsEnabled || current.hapticIntensity != next.hapticIntensity) {
            changes += PresetChange(
                label = "Haptic Intensity",
                before = if (current.hapticsEnabled) current.hapticIntensity.displayName else "Off",
                after = if (next.hapticsEnabled) next.hapticIntensity.displayName else "Off"
            )
        }
        if (current.smartspacePosition != next.smartspacePosition) {
            changes += PresetChange(
                label = "Smartspace Position",
                before = current.smartspacePosition.displayName,
                after = next.smartspacePosition.displayName
            )
        }
        if (current.focusMode != next.focusMode) {
            changes += PresetChange(
                label = "Focus Mode",
                before = FocusModeFilter.label(current.focusMode),
                after = FocusModeFilter.label(next.focusMode)
            )
        }
        if (current.contextWindDownEnabled != next.contextWindDownEnabled) {
            changes += PresetChange(
                label = "Night Wind-Down",
                before = onOff(current.contextWindDownEnabled),
                after = onOff(next.contextWindDownEnabled)
            )
        }
        if (current.catchUpCapsuleEnabled != next.catchUpCapsuleEnabled) {
            changes += PresetChange(
                label = "Catch-Up Focus Digest",
                before = onOff(current.catchUpCapsuleEnabled),
                after = onOff(next.catchUpCapsuleEnabled)
            )
        }
        if (current.edgeFlickEnabled != next.edgeFlickEnabled) {
            changes += PresetChange(
                label = "Edge Flick Overlay",
                before = onOff(current.edgeFlickEnabled),
                after = onOff(next.edgeFlickEnabled)
            )
        }
        if (current.clipboardIntentChipEnabled != next.clipboardIntentChipEnabled) {
            changes += PresetChange(
                label = "Intent Clipboard Actions",
                before = onOff(current.clipboardIntentChipEnabled),
                after = onOff(next.clipboardIntentChipEnabled)
            )
        }
        if (current.instantPlaceCardsEnabled != next.instantPlaceCardsEnabled) {
            changes += PresetChange(
                label = "Instant Place Cards",
                before = onOff(current.instantPlaceCardsEnabled),
                after = onOff(next.instantPlaceCardsEnabled)
            )
        }
        if (current.pickupRadarEnabled != next.pickupRadarEnabled) {
            changes += PresetChange(
                label = "Pickup Code Radar",
                before = onOff(current.pickupRadarEnabled),
                after = onOff(next.pickupRadarEnabled)
            )
        }
        if (current.departureCardEnabled != next.departureCardEnabled) {
            changes += PresetChange(
                label = "Before You Leave Brief",
                before = onOff(current.departureCardEnabled),
                after = onOff(next.departureCardEnabled)
            )
        }
        if (current.ghostActionsEnabled != next.ghostActionsEnabled) {
            changes += PresetChange(
                label = "Contextual Ghost Actions",
                before = onOff(current.ghostActionsEnabled),
                after = onOff(next.ghostActionsEnabled)
            )
        }
        return changes
    }

    private fun iconStyleLabel(prefs: OrbitPrefs): String = when {
        prefs.themedIcons && prefs.autoMonochrome -> "Universal Mono"
        prefs.themedIcons -> "Themed"
        else -> "Full Color"
    }

    private fun onOff(value: Boolean): String = if (value) "On" else "Off"
}
