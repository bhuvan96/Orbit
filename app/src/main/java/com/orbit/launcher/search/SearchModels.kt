package com.orbit.launcher.search

import android.app.PendingIntent
import android.content.pm.ShortcutInfo
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.TextSnippet
import com.orbit.launcher.settings.SettingsSearchItem
import com.orbit.launcher.smartspace.CalendarEventItem

data class NotificationEntry(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val title: String,
    val text: String,
    val contentIntent: PendingIntent?,
    val systemSummary: String? = null,
    val autoCancel: Boolean = true
)

sealed interface SearchResult {
    val id: String
    val sectionRank: Int

    data class Calculation(
        override val id: String,
        val query: String,
        val formattedResult: String,
        val subtitle: String
    ) : SearchResult {
        override val sectionRank: Int = 0
    }

    data class TimerAction(
        override val id: String,
        val title: String,
        val subtitle: String,
        val isTimer: Boolean,
        val durationSeconds: Int = 0,
        val hour24: Int = 0,
        val minute: Int = 0
    ) : SearchResult {
        override val sectionRank: Int = 0
    }

    data class QuickCaptureAction(
        override val id: String,
        val text: String,
        val isTask: Boolean
    ) : SearchResult {
        override val sectionRank: Int = 0
    }

    data class AppBangAction(
        override val id: String,
        val bangId: String,
        val appTitle: String,
        val query: String,
        val targetUri: String,
        val preferredPackage: String? = null
    ) : SearchResult {
        override val sectionRank: Int = 0
    }

    data class SnippetResult(
        override val id: String,
        val snippet: TextSnippet
    ) : SearchResult {
        override val sectionRank: Int = 0
    }

    data class SystemCommand(
        override val id: String,
        val title: String,
        val subtitle: String,
        val commandId: String,
        val isSlashCommand: Boolean = false
    ) : SearchResult {
        override val sectionRank: Int = if (isSlashCommand) 0 else 1
    }

    data class SettingResult(
        override val id: String,
        val item: SettingsSearchItem,
        val toggleChecked: Boolean? = null
    ) : SearchResult {
        override val sectionRank: Int = 1
    }

    data class AppResult(
        override val id: String,
        val entry: AppEntry,
        val score: Int
    ) : SearchResult {
        override val sectionRank: Int = 2
    }

    data class ShortcutResult(
        override val id: String,
        val shortcut: ShortcutInfo,
        val label: String,
        val appLabel: String,
        val userSerial: Long = 0L
    ) : SearchResult {
        override val sectionRank: Int = 3
    }

    data class NotificationResult(
        override val id: String,
        val packageName: String = "",
        val title: String,
        val subtitle: String,
        val contentIntent: PendingIntent?,
        val systemSummary: String? = null,
        val notificationKey: String = "",
        val autoCancel: Boolean = true,
        val isMatchedApp: Boolean = false,
        val isLowPriority: Boolean = false,
        val priorityTag: String? = null,
        val latestPostTimeMs: Long = 0L
    ) : SearchResult {
        override val sectionRank: Int = 4
    }

    data class NotificationGroup(
        override val id: String,
        val packageName: String,
        val appLabel: String,
        val entries: List<NotificationEntry>,
        val systemSummary: String? = null,
        val isMatchedApp: Boolean = false,
        val isLowPriority: Boolean = false,
        val priorityTag: String? = null,
        val latestPostTimeMs: Long = 0L
    ) : SearchResult {
        override val sectionRank: Int = 4
    }

    data class ContactResult(
        override val id: String,
        val displayName: String,
        val phoneNumber: String
    ) : SearchResult {
        override val sectionRank: Int = 5
    }

    data class CalendarEventResult(
        override val id: String,
        val event: CalendarEventItem
    ) : SearchResult {
        override val sectionRank: Int = 5
    }

    data class NoteResult(
        override val id: String,
        val note: QuickNote
    ) : SearchResult {
        override val sectionRank: Int = 6
    }

    data class WebSearch(
        override val id: String,
        val query: String,
        val prioritized: Boolean = false
    ) : SearchResult {
        override val sectionRank: Int = if (prioritized) 0 else 7
    }

    data class WebSuggestion(
        override val id: String,
        val query: String,
        val subtitle: String? = null,
        val url: String? = null,
        val isDirectAnswer: Boolean = false
    ) : SearchResult {
        override val sectionRank: Int = 7
    }
}
