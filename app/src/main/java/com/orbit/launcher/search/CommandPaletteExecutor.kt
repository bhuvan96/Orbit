package com.orbit.launcher.search

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.view.View
import android.widget.Toast
import com.orbit.launcher.SettingsActivity
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.AppLauncher
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.PendingIntentHelper
import com.orbit.launcher.smartspace.FocusTimerParser
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.TimerSlashCommand

/**
 * Pure selection and action execution coordinator for Command Palette results and clipboard clips.
 */
internal class CommandPaletteExecutor(
    private val context: Context,
    private val appLauncherProvider: () -> AppLauncher?,
    private val quickCaptureStoreProvider: () -> QuickCaptureStore?,
    private val appCatalogProvider: () -> AppCatalog?,
    private val onClose: () -> Unit,
    private val onToggleNotificationGroup: (groupId: String) -> Unit,
    private val onOpenAudioOutputProvider: () -> (() -> Unit)?,
    private val onSelectFocusModeProvider: () -> ((FocusMode) -> Unit)?,
    private val onCycleFocusModeProvider: () -> (() -> Unit)? = { null },
    private val onToggleEditModeProvider: () -> (() -> Unit)? = { null },
    private val onJumpToPageProvider: () -> ((Int) -> Unit)? = { null },
    private val onOpenFeedProvider: () -> (() -> Unit)? = { null },
    private val onOpenDrawerProvider: () -> (() -> Unit)? = { null },
    private val onOpenPrivateVaultProvider: () -> (() -> Unit)? = { null },
    private val onManageSnippetsProvider: () -> (() -> Unit)? = { null },
    private val onManageBangsProvider: () -> (() -> Unit)? = { null },
    private val onLaunchAppProvider: () -> ((AppEntry, View) -> Unit)?,
    private val onExecuteTimerCommandProvider: () -> ((TimerSlashCommand) -> String)? = { null },
    private val closeOnOpenDrawer: Boolean = true
) {

    fun findAppByPackage(packageName: String, userSerial: Long? = null): AppEntry? {
        if (packageName.isBlank()) return null
        val snapshot = appCatalogProvider()?.snapshot?.value ?: return null
        if (userSerial == null) {
            return snapshot.firstAppByPackage[packageName]
        }
        snapshot.apps.firstOrNull { it.key.packageName == packageName && it.key.userSerial == userSerial }?.let { return it }
        return snapshot.firstAppByPackage[packageName]
    }

    fun executeResult(item: SearchResult, anchor: View) {
        val appLauncher = appLauncherProvider()
        when (item) {
            is SearchResult.Calculation -> {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("Calculation", item.formattedResult))
                Toast.makeText(context, "Copied ${item.formattedResult}", Toast.LENGTH_SHORT).show()
                onClose()
            }
            is SearchResult.TimerAction -> {
                val intent = if (item.isTimer) {
                    Intent(AlarmClock.ACTION_SET_TIMER).apply {
                        putExtra(AlarmClock.EXTRA_LENGTH, item.durationSeconds)
                        putExtra(AlarmClock.EXTRA_SKIP_UI, false)
                    }
                } else {
                    Intent(AlarmClock.ACTION_SET_ALARM).apply {
                        putExtra(AlarmClock.EXTRA_HOUR, item.hour24)
                        putExtra(AlarmClock.EXTRA_MINUTES, item.minute)
                    }
                }
                appLauncher?.safeStartIntent(intent)
                onClose()
            }
            is SearchResult.QuickCaptureAction -> {
                quickCaptureStoreProvider()?.commitCapture(item)
                Toast.makeText(
                    context,
                    if (item.isTask) "Task saved" else "Note saved",
                    Toast.LENGTH_SHORT
                ).show()
                onClose()
            }
            is SearchResult.AppBangAction -> {
                val uri = Uri.parse(item.targetUri)
                val launchedDirect = item.preferredPackage?.let { pkg ->
                    val targeted = Intent(Intent.ACTION_VIEW, uri).apply {
                        setPackage(pkg)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    runCatching {
                        context.startActivity(targeted)
                        true
                    }.getOrDefault(false)
                } ?: false
                if (!launchedDirect) {
                    appLauncher?.safeStartIntent(Intent(Intent.ACTION_VIEW, uri))
                }
                onClose()
            }
            is SearchResult.SnippetResult -> {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText(item.snippet.label, item.snippet.body))
                Toast.makeText(context, "Copied ;${item.snippet.trigger}", Toast.LENGTH_SHORT).show()
                onClose()
            }
            is SearchResult.SystemCommand -> {
                val timerCmd = FocusTimerParser.decodeCommandPayload(item.commandId)
                val jumpIdx = SlashCommandRegistry.parseJumpPageIndex(item.commandId)
                when {
                    timerCmd != null -> {
                        val msg = onExecuteTimerCommandProvider()?.invoke(timerCmd)
                        if (!msg.isNullOrBlank()) {
                            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                        }
                    }
                    jumpIdx != null -> onJumpToPageProvider()?.invoke(jumpIdx)
                    item.commandId == SlashCommandRegistry.CMD_FOCUS_CYCLE -> onCycleFocusModeProvider()?.invoke()
                    item.commandId == SlashCommandRegistry.CMD_TOGGLE_EDIT -> onToggleEditModeProvider()?.invoke()
                    item.commandId == SlashCommandRegistry.CMD_OPEN_FEED -> onOpenFeedProvider()?.invoke()
                    item.commandId == SlashCommandRegistry.CMD_OPEN_DRAWER -> onOpenDrawerProvider()?.invoke()
                    item.commandId == SlashCommandRegistry.CMD_OPEN_VAULT -> onOpenPrivateVaultProvider()?.invoke()
                    item.commandId == SlashCommandRegistry.CMD_MANAGE_SNIPPETS -> onManageSnippetsProvider()?.invoke()
                    item.commandId == SlashCommandRegistry.CMD_MANAGE_BANGS -> onManageBangsProvider()?.invoke()
                    item.commandId == "audio_output" -> onOpenAudioOutputProvider()?.invoke() ?: SystemCommands.execute(context, item.commandId)
                    item.commandId == "focus_all" -> onSelectFocusModeProvider()?.invoke(FocusMode.ALL)
                    item.commandId == "focus_work" -> onSelectFocusModeProvider()?.invoke(FocusMode.WORK)
                    item.commandId == "focus_personal" -> onSelectFocusModeProvider()?.invoke(FocusMode.PERSONAL)
                    item.commandId == "focus_evening" -> onSelectFocusModeProvider()?.invoke(FocusMode.EVENING)
                    else -> SystemCommands.execute(context, item.commandId)
                }
                if (item.commandId != SlashCommandRegistry.CMD_OPEN_DRAWER || closeOnOpenDrawer) {
                    onClose()
                }
            }
            is SearchResult.AppResult -> {
                val launchHandler = onLaunchAppProvider()
                if (launchHandler != null) {
                    onClose()
                    launchHandler(item.entry, anchor)
                } else {
                    appLauncher?.launch(item.entry, anchor)
                    onClose()
                }
            }
            is SearchResult.ShortcutResult -> {
                appLauncher?.launchShortcut(item.shortcut, anchor)
                findAppByPackage(item.shortcut.`package`, item.userSerial)?.let { appLauncher?.recordLaunch(it) }
                onClose()
            }
            is SearchResult.NotificationResult -> {
                val launched = PendingIntentHelper.sendOrLaunchPackage(context, item.contentIntent, item.packageName)
                if (launched) {
                    findAppByPackage(item.packageName)?.let { appLauncher?.recordLaunch(it) }
                    if (item.packageName.isNotBlank()) {
                        OrbitNotificationListener.dismissPackageNotifications(
                            packageName = item.packageName,
                            fallbackKey = item.notificationKey.takeIf { item.autoCancel && it.isNotBlank() }
                        )
                    } else if (item.autoCancel && item.notificationKey.isNotBlank()) {
                        OrbitNotificationListener.dismissNotification(item.notificationKey)
                    }
                }
                onClose()
            }
            is SearchResult.NotificationGroup -> {
                onToggleNotificationGroup(item.id)
            }
            is SearchResult.ContactResult -> {
                val dial = Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(item.phoneNumber)}"))
                appLauncher?.safeStartIntent(dial)
                onClose()
            }
            is SearchResult.SettingResult -> {
                val intent = Intent(context, SettingsActivity::class.java).apply {
                    putExtra(SettingsActivity.EXTRA_INITIAL_PAGE, item.item.category.routeKey)
                    putExtra(SettingsActivity.EXTRA_HIGHLIGHT_ITEM_ID, item.item.id)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appLauncher?.safeStartIntent(intent)
                onClose()
            }
            is SearchResult.CalendarEventResult -> {
                val ev = item.event
                val eventUri = android.content.ContentUris.withAppendedId(
                    CalendarContract.Events.CONTENT_URI,
                    ev.eventId
                )
                val opened = runCatching {
                    context.startActivity(
                        Intent(Intent.ACTION_VIEW, eventUri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    )
                    true
                }.getOrDefault(false)
                if (!opened) {
                    val timeUri = CalendarContract.CONTENT_URI.buildUpon()
                        .appendPath("time")
                        .appendPath(ev.startMs.toString())
                        .build()
                    appLauncher?.safeStartIntent(Intent(Intent.ACTION_VIEW, timeUri))
                }
                onClose()
            }
            is SearchResult.NoteResult -> {
                val cm = context.getSystemService(ClipboardManager::class.java)
                cm?.setPrimaryClip(ClipData.newPlainText("Note", item.note.text))
                Toast.makeText(context, "Copied note", Toast.LENGTH_SHORT).show()
                onClose()
            }
            is SearchResult.WebSearch -> {
                GoogleSearchHelper.searchQuery(context, item.query)
                onClose()
            }
            is SearchResult.WebSuggestion -> {
                when {
                    item.isDirectAnswer -> {
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        cm?.setPrimaryClip(ClipData.newPlainText("Google Answer", item.query))
                        Toast.makeText(context, "Copied ${item.query}", Toast.LENGTH_SHORT).show()
                    }
                    !item.url.isNullOrBlank() -> {
                        appLauncher?.safeStartIntent(Intent(Intent.ACTION_VIEW, Uri.parse(item.url)))
                    }
                    else -> {
                        GoogleSearchHelper.searchQuery(context, item.query)
                    }
                }
                onClose()
            }
        }
    }

    fun executeExpandedNotification(entry: NotificationEntry, groupDismissKeys: List<String>) {
        val appLauncher = appLauncherProvider()
        val launched = PendingIntentHelper.sendOrLaunchPackage(context, entry.contentIntent, entry.packageName)
        if (launched) {
            findAppByPackage(entry.packageName)?.let { appLauncher?.recordLaunch(it) }
            if (entry.packageName.isNotBlank()) {
                OrbitNotificationListener.dismissPackageNotifications(
                    packageName = entry.packageName,
                    fallbackKey = entry.key.takeIf { entry.autoCancel && it.isNotBlank() }
                )
            }
            if (groupDismissKeys.isNotEmpty()) {
                OrbitNotificationListener.dismissNotifications(groupDismissKeys)
            }
        }
        onClose()
    }

    fun handleClipTap(clip: ClipboardItem) {
        val appLauncher = appLauncherProvider()
        when (clip.kind) {
            ClipKind.LINK -> {
                val url = if (clip.text.startsWith("http", ignoreCase = true)) clip.text else "https://${clip.text}"
                appLauncher?.safeStartIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                onClose()
            }
            ClipKind.PHONE -> {
                appLauncher?.safeStartIntent(Intent(Intent.ACTION_DIAL, Uri.parse("tel:${Uri.encode(clip.text)}")))
                onClose()
            }
            ClipKind.CODE, ClipKind.TEXT -> {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Clip", clip.text))
                Toast.makeText(context, "Copied to clipboard", Toast.LENGTH_SHORT).show()
                onClose()
            }
        }
    }

    companion object {
        fun selectPrimaryGoResult(results: List<SearchResult>): SearchResult? {
            val instant = results.firstOrNull { it.sectionRank == 0 }
            if (instant != null) return instant
            return results.firstOrNull { it is SearchResult.AppResult }
                ?: results.firstOrNull()
        }
    }
}
