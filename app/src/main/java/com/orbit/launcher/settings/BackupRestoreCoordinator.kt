package com.orbit.launcher.settings

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.widget.Toast
import com.orbit.launcher.AppGraph
import com.orbit.launcher.R
import com.orbit.launcher.SettingsSystemHelper
import com.orbit.launcher.core.NoteAttachmentStore
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitBackupPayload
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.widgets.WidgetBackupRestorer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Shared `.orbit.json` import, decryption, safety-snapshot capture, and silent widget restore
 * coordinator reused by both [com.orbit.launcher.SettingsActivity] and
 * [com.orbit.launcher.onboarding.OnboardingActivity].
 */
internal object BackupRestoreCoordinator {

    data class BackupRestoreOutcome(
        val prefs: OrbitPrefs,
        val layout: OrbitLayout,
        val pageCount: Int,
        val appCount: Int,
        val widgetReport: WidgetBackupRestorer.WidgetRestoreReport,
        val summaryText: String
    )

    fun importFromUri(
        activity: Activity,
        scope: CoroutineScope,
        graph: AppGraph,
        palette: OrbitPalette,
        uri: Uri,
        captureSafetySnapshot: Boolean,
        preserveOnboardingInProgress: Boolean,
        onRestored: (BackupRestoreOutcome) -> Unit
    ) {
        scope.launch {
            val raw = withContext(Dispatchers.IO) {
                SettingsSystemHelper.readBoundedUtf8(
                    activity,
                    uri,
                    OrbitBackupManager.MAX_BACKUP_BYTES * 2
                )
            }
            if (raw == null) {
                Toast.makeText(activity, R.string.backup_invalid_toast, Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (OrbitBackupManager.isEncryptedBackup(raw)) {
                SettingsBackupDialogs.showDecryptPassphraseSheet(activity, palette) { passphrase ->
                    scope.launch {
                        val parsed = withContext(Dispatchers.IO) {
                            try {
                                val existingFiles = NoteAttachmentStore.listExistingFileNames(activity)
                                OrbitBackupManager.decodeEncryptedBackup(
                                    rawEnvelope = raw,
                                    passphrase = passphrase,
                                    existingAttachmentNames = existingFiles
                                )
                            } finally {
                                passphrase.fill('\u0000')
                            }
                        }
                        if (parsed == null) {
                            Toast.makeText(
                                activity,
                                "Wrong passphrase or invalid encrypted backup",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@launch
                        }
                        val outcome = applyParsedBackup(
                            context = activity,
                            graph = graph,
                            parsed = parsed,
                            captureSafetySnapshot = captureSafetySnapshot,
                            preserveOnboardingInProgress = preserveOnboardingInProgress
                        )
                        onRestored(outcome)
                    }
                }
                return@launch
            }
            val parsed = withContext(Dispatchers.IO) {
                val existingFiles = NoteAttachmentStore.listExistingFileNames(activity)
                OrbitBackupManager.decodeBackup(raw, existingAttachmentNames = existingFiles)
            }
            if (parsed == null) {
                Toast.makeText(activity, R.string.backup_invalid_toast, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val outcome = applyParsedBackup(
                context = activity,
                graph = graph,
                parsed = parsed,
                captureSafetySnapshot = captureSafetySnapshot,
                preserveOnboardingInProgress = preserveOnboardingInProgress
            )
            onRestored(outcome)
        }
    }

    suspend fun applyParsedBackup(
        context: Context,
        graph: AppGraph,
        parsed: OrbitBackupPayload,
        captureSafetySnapshot: Boolean,
        preserveOnboardingInProgress: Boolean
    ): BackupRestoreOutcome {
        if (captureSafetySnapshot) {
            withContext(Dispatchers.IO) {
                graph.safetyBackupStore.capture(
                    reason = "Before Backup Restore",
                    backupJson = graph.store.exportBackupJson(includePrivateVault = false)
                )
            }
        }
        val oldWidgetIds = OrbitBackupManager.collectBoundAppWidgetIds(graph.store.layout.value)
        val widgetReport = WidgetBackupRestorer.attemptSilentRestore(
            context = context,
            widgetManager = graph.widgetManager,
            widgetHost = graph.widgetHost,
            layout = parsed.layout
        )
        val finalPayload = parsed.copy(layout = widgetReport.layout)
        graph.store.restoreFromBackup(
            payload = finalPayload,
            preserveOnboardingInProgress = preserveOnboardingInProgress
        )
        val retainedWidgetIds = OrbitBackupManager.collectBoundAppWidgetIds(finalPayload.layout)
        for (widgetId in oldWidgetIds - retainedWidgetIds) {
            runCatching { graph.widgetHost.deleteAppWidgetId(widgetId) }
        }
        graph.edgeFlickController.syncState(previewPulse = false)

        val pages = finalPayload.layout.effectivePages()
        val pageCount = pages.size
        val appCount = pages.sumOf { it.items.size } + finalPayload.layout.dock.size
        val summary = formatSummary(pageCount, appCount, widgetReport)
        return BackupRestoreOutcome(
            prefs = graph.store.prefs.value,
            layout = graph.store.layout.value,
            pageCount = pageCount,
            appCount = appCount,
            widgetReport = widgetReport,
            summaryText = summary
        )
    }

    fun formatSummary(
        pageCount: Int,
        appCount: Int,
        report: WidgetBackupRestorer.WidgetRestoreReport
    ): String {
        val parts = ArrayList<String>(4)
        parts += "$pageCount ${if (pageCount == 1) "screen" else "screens"}"
        parts += "$appCount ${if (appCount == 1) "item" else "items"}"
        val pendingBindOrConfig = report.needsBindCount + report.needsConfigCount
        when {
            report.restoredCount > 0 && pendingBindOrConfig > 0 ->
                parts += "${report.restoredCount} widgets restored, $pendingBindOrConfig pending"
            report.restoredCount > 0 ->
                parts += "${report.restoredCount} ${if (report.restoredCount == 1) "widget" else "widgets"} restored"
            pendingBindOrConfig > 0 ->
                parts += "$pendingBindOrConfig ${if (pendingBindOrConfig == 1) "widget" else "widgets"} ready to restore"
        }
        if (report.missingAppCount > 0) {
            parts += "${report.missingAppCount} missing"
        }
        return parts.joinToString(" • ")
    }
}
