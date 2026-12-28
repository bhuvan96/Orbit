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
import com.orbit.launcher.search.BangManagerSheet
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
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal class BackupSettingsSection(private val host: SettingsHost) {
    private val ctx get() = host.activity
    private val graph get() = host.graph
    private val ui: OrbitSettingsWidgets get() = host.ui
    private val palette get() = host.palette
    private val contentCol get() = host.contentCol

    fun renderBackupPage(prefs: OrbitPrefs) {
        val privateNotesCount = graph.store.notes.value.count { it.isPrivate }

        ui.addSectionHeader(ctx.getString(R.string.settings_private_vault_snippets_quiet_digest))
        ui.addActionRow(
            iconRes = R.drawable.ic_lock,
            title = ctx.getString(R.string.settings_open_private_vault),
            subtitle = "Biometric-locked hidden apps (${prefs.hiddenApps.size}) & private notes ($privateNotesCount)",
            chipText = ctx.getString(R.string.settings_unlock),
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "backup_private_vault"
        ) {
            host.privateVaultController.requestUnlock()
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_note,
            title = "Text Snippets (${graph.store.snippets.value.size})",
            subtitle = ctx.getString(R.string.settings_manage_reusable_trigger_snippets_for_command),
            chipText = ctx.getString(R.string.settings_manage),
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "backup_snippets"
        ) {
            SnippetManagerSheet.show(ctx, palette, graph.store)
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_open_in_new,
            title = "Custom Search Bangs (${prefs.customAppBangs.size})",
            subtitle = "Define custom !prefix search shortcuts for Command Palette",
            chipText = ctx.getString(R.string.settings_manage),
            chipAccent = false,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "backup_custom_bangs"
        ) {
            BangManagerSheet.show(ctx, palette, graph.store)
        }
        ui.addSwitch(
            iconRes = R.drawable.ic_sparkle,
            title = ctx.getString(R.string.settings_catch_up_capsule_focus_digest),
            subtitle = ctx.getString(R.string.settings_group_non_urgent_alerts_in_feed_during_work),
            checked = prefs.catchUpCapsuleEnabled,
            pos = OrbitUi.SegmentPos.MIDDLE,
            itemId = "backup_catch_up_capsule"
        ) { on ->
            graph.store.updatePrefs { it.copy(catchUpCapsuleEnabled = on) }
        }
        ui.addActionRow(
            iconRes = R.drawable.ic_sparkle,
            title = "Quiet Digest Apps (${prefs.digestOnlyPackages.size})",
            subtitle = ctx.getString(R.string.settings_apps_routed_quietly_to_feed_instead_of_smart),
            chipText = if (prefs.digestOnlyPackages.isEmpty()) "None" else "Clear All",
            chipAccent = prefs.digestOnlyPackages.isNotEmpty(),
            pos = OrbitUi.SegmentPos.BOTTOM
        ) {
            if (prefs.digestOnlyPackages.isNotEmpty()) {
                graph.store.updatePrefs { it.copy(digestOnlyPackages = emptySet()) }
                Toast.makeText(ctx, R.string.settings_quiet_digest_apps_restored_to_smartspace, Toast.LENGTH_SHORT).show()
                host.rebuildUi()
            } else {
                Toast.makeText(ctx, R.string.settings_long_press_a_smartspace_alert_tap_digest_to, Toast.LENGTH_SHORT).show()
            }
        }

        ui.addSectionHeader(ctx.getString(R.string.settings_backup_restore))
        ui.addActionRow(
            iconRes = R.drawable.ic_share,
            title = ctx.getString(R.string.settings_export_orbit_backup),
            subtitle = "Standard .orbit.json or password-encrypted AES-256 backup",
            chipText = ctx.getString(R.string.settings_export),
            chipAccent = true,
            pos = OrbitUi.SegmentPos.TOP,
            itemId = "backup_export"
        ) {
            host.launchExportBackup()
        }
        val pendingWidgets = com.orbit.launcher.widgets.WidgetBackupRestorer.summarizePendingWidgets(
            context = ctx,
            widgetManager = graph.widgetManager,
            layout = graph.store.layout.value
        )
        val restorableCount = pendingWidgets.totalRestorable
        val hasPendingRow = restorableCount > 0
        ui.addActionRow(
            iconRes = R.drawable.ic_tune,
            title = ctx.getString(R.string.settings_restore_orbit_backup),
            subtitle = "Restore standard or AES-256 encrypted .orbit.json backups",
            chipText = ctx.getString(R.string.settings_import),
            chipAccent = false,
            pos = if (hasPendingRow) OrbitUi.SegmentPos.MIDDLE else OrbitUi.SegmentPos.BOTTOM,
            itemId = "backup_restore"
        ) {
            host.launchImportBackup()
        }
        if (hasPendingRow) {
            ui.addActionRow(
                iconRes = R.drawable.ic_widgets,
                title = ctx.getString(R.string.onboarding_restore_widgets_title, restorableCount),
                subtitle = ctx.getString(R.string.onboarding_restore_widgets_subtitle),
                chipText = "Restore",
                chipAccent = true,
                pos = OrbitUi.SegmentPos.BOTTOM,
                itemId = "backup_restore_widgets"
            ) {
                host.launchRestorePendingWidgets()
            }
        }

        ui.addSectionHeader("Local Safety Snapshots")
        val snapshots = graph.safetyBackupStore.list()
        val totalRows = snapshots.size + 1
        ui.addActionRow(
            iconRes = R.drawable.ic_shield,
            title = "Save Safety Snapshot",
            subtitle = "Keeps the latest 3 on-device snapshots (excluded from cloud backup)",
            chipText = "Save",
            chipAccent = false,
            pos = OrbitUi.SegmentPos.forIndex(0, totalRows),
            itemId = "backup_safety_snapshots"
        ) {
            host.captureSafetySnapshot("Manual Snapshot")
        }
        if (snapshots.isEmpty()) {
            val emptyHint = TextView(ctx).apply {
                text = "No safety snapshots yet. Orbit automatically saves one before restores and preset changes."
                textSize = 12.5f
                setTextColor(palette.onSurfaceVariant)
                setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(4))
            }
            contentCol.addView(emptyHint)
        } else {
            val timeFmt = SimpleDateFormat("MMM d, h:mm a", Locale.getDefault())
            snapshots.forEachIndexed { idx, meta ->
                val kb = (meta.byteSize / 1024.0).coerceAtLeast(0.1)
                val sizeLabel = String.format(Locale.US, "%.1f KB", kb)
                ui.addActionRow(
                    iconRes = R.drawable.ic_shield,
                    title = meta.reason,
                    subtitle = "${timeFmt.format(Date(meta.createdAtMs))} • $sizeLabel",
                    chipText = "Restore",
                    chipAccent = true,
                    pos = OrbitUi.SegmentPos.forIndex(idx + 1, totalRows)
                ) {
                    host.restoreSafetySnapshot(meta.id)
                }
            }
        }

        ui.addSectionHeader(ctx.getString(R.string.updates_hub_title))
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
            pos = OrbitUi.SegmentPos.SINGLE,
            itemId = "backup_app_updates"
        ) {
            host.openAppUpdatesSheet()
        }
    }
}
