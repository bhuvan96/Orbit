package com.orbit.launcher.settings

import android.content.Intent
import android.widget.LinearLayout
import android.widget.ScrollView
import androidx.appcompat.app.AppCompatActivity
import com.orbit.launcher.AppGraph
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitSettingsWidgets
import com.orbit.launcher.ui.PermissionDisclosureSpec
import com.orbit.launcher.workspace.PrivateVaultController

/**
 * Navigation route identifiers shared across SettingsActivity and its section renderers.
 */
enum class SettingsPage(val title: String, val routeKey: String) {
    HUB("Orbit Settings", "hub"),
    APPEARANCE("Icons & Appearance", "appearance"),
    HOME_LAYOUT("Home & Layout", "layout"),
    GESTURES("Gestures & Edge Flick", "gestures"),
    SMARTSPACE("Smartspace & Feed", "smartspace"),
    FOCUS_MINDFUL("Focus & Mindful Pause", "focus"),
    PERMISSIONS("Permissions & Privacy", "permissions"),
    BACKUP("Vault, Snippets & Backup", "backup"),
    POWER_TOOLS("Power Tools", "power_tools");

    companion object {
        fun fromRouteKey(raw: String?): SettingsPage = when (raw?.lowercase()) {
            "backup" -> BACKUP
            "gestures" -> GESTURES
            "appearance" -> APPEARANCE
            "layout" -> HOME_LAYOUT
            "focus" -> FOCUS_MINDFUL
            "permissions" -> PERMISSIONS
            "smartspace" -> SMARTSPACE
            "power_tools" -> POWER_TOOLS
            else -> HUB
        }

        fun forCategory(category: SettingsCategory): SettingsPage = when (category) {
            SettingsCategory.APPEARANCE -> APPEARANCE
            SettingsCategory.HOME_LAYOUT -> HOME_LAYOUT
            SettingsCategory.GESTURES -> GESTURES
            SettingsCategory.SMARTSPACE -> SMARTSPACE
            SettingsCategory.FOCUS_MINDFUL -> FOCUS_MINDFUL
            SettingsCategory.PERMISSIONS -> PERMISSIONS
            SettingsCategory.BACKUP -> BACKUP
            SettingsCategory.POWER_TOOLS -> POWER_TOOLS
        }
    }
}

/**
 * Host contract passed to each modular Settings section renderer under `settings/sections/`.
 */
interface SettingsHost {
    val activity: AppCompatActivity
    val graph: AppGraph
    val ui: OrbitSettingsWidgets
    val palette: OrbitPalette
    val rootContainer: LinearLayout
    val contentCol: LinearLayout
    val rootScroll: ScrollView
    val placeAndLocationSheets: SettingsPlaceAndLocationSheets
    val privateVaultController: PrivateVaultController

    fun rebuildUi()
    fun syncIconPipelineStyle()
    fun requestDefaultHome()
    fun requestPermissions(permissions: Array<String>)
    fun requestLocationPermissionForWeather()
    fun launchExportBackup(suggestedName: String = "orbit-backup.orbit.json")
    fun launchImportBackup()
    fun launchRestorePendingWidgets()
    fun openAppUpdatesSheet()
    fun captureSafetySnapshot(reason: String)
    fun restoreSafetySnapshot(snapshotId: String)
    fun startSettingsActivity(intent: Intent)
    fun navigateTo(page: SettingsPage, highlightItemId: String? = null)
    fun currentSearchQuery(): String
    fun setSearchQuery(query: String, notify: Boolean = true)
    fun resolveAppLabel(key: AppKey): String?
    fun categoryIconRes(category: SettingsCategory): Int
    fun showPipHelperSheet()
    fun openWithDisclosureIfNeeded(
        alreadyGranted: Boolean,
        spec: PermissionDisclosureSpec,
        onProceed: () -> Unit
    )
    fun openOverlayWithDisclosure()
    fun openUsageWithDisclosure(alreadyGranted: Boolean)
    fun openBluetoothWithDisclosure(alsoScan: Boolean)
    fun openAccessibilityWithDisclosure(alreadyGranted: Boolean)
    fun openMediaReadWithDisclosure()
    fun isGroupExpanded(groupId: String): Boolean
    fun setGroupExpanded(groupId: String, expanded: Boolean)
}
