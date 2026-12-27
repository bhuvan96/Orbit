package com.orbit.launcher.smartspace

import android.app.Notification
import android.app.Person
import android.os.Build
import android.os.Bundle
import android.service.notification.NotificationListenerService.Ranking
import android.service.notification.StatusBarNotification
import java.lang.reflect.Method
import java.util.Calendar
import java.util.TimeZone

/**
 * Pure extraction, snapshot pruning, snooze duration math, and throttle helpers
 * used by [OrbitNotificationListener].
 */
internal object NotificationSummaryBuilder {
    const val NAV_CAPTURE_THROTTLE_MS = 20_000L
    const val REBIND_DEBOUNCE_MS: Long = 60_000L

    data class ExtractedNotificationContent(
        val title: String,
        val text: String,
        val expandedText: String? = null,
        val otpCandidates: List<String> = emptyList(),
        val isolatedOtpLines: List<String> = emptyList(),
        val actionTitles: List<String> = emptyList()
    )

    private val getShortCriticalTextMethod: Method? by lazy {
        if (Build.VERSION.SDK_INT < 36) return@lazy null
        runCatching {
            Notification::class.java.getMethod("getShortCriticalText")
        }.getOrNull()
    }

    private val getSummarizationMethod: Method? by lazy {
        if (Build.VERSION.SDK_INT < 36) return@lazy null
        runCatching {
            Ranking::class.java.getMethod("getSummarization")
        }.getOrNull()
    }

    fun shouldRecordNavMemoryUpdate(
        prevTitle: String?,
        newTitle: String,
        prevCapturedAtMs: Long,
        nowMs: Long
    ): Boolean {
        if (prevCapturedAtMs <= 0L) return true
        if ((nowMs - prevCapturedAtMs) >= NAV_CAPTURE_THROTTLE_MS) return true
        val prevClean = prevTitle?.trim().orEmpty()
        val newClean = newTitle.trim()
        return newClean.isNotEmpty() && !newClean.equals(prevClean, ignoreCase = true)
    }

    fun shouldRequestRebind(
        isNotificationAccessEnabled: Boolean,
        isListenerConnected: Boolean,
        lastAttemptMs: Long,
        nowMs: Long
    ): Boolean {
        if (!isNotificationAccessEnabled || isListenerConnected) return false
        if (lastAttemptMs > 0L && (nowMs - lastAttemptMs) < REBIND_DEBOUNCE_MS) return false
        return true
    }

    fun removeAllFromSnapshot(current: NotificationSnapshot, keys: Set<String>): NotificationSnapshot {
        if (keys.isEmpty()) return current
        val removed = ArrayList<ActiveNotificationItem>()
        val remaining = ArrayList<ActiveNotificationItem>(current.notifications.size)
        for (item in current.notifications) {
            if (item.key in keys) removed += item else remaining += item
        }
        val removedLive = ArrayList<LiveActivityItem>()
        val remainingLive = ArrayList<LiveActivityItem>(current.liveActivities.size)
        for (live in current.liveActivities) {
            if (live.key in keys) removedLive += live else remainingLive += live
        }
        if (removed.isEmpty() && removedLive.isEmpty()) return current

        val updatedCounts = HashMap(current.badgeCounts)
        for (item in removed) {
            val prevCount = updatedCounts[item.packageName] ?: 0
            if (prevCount <= 1) {
                updatedCounts.remove(item.packageName)
            } else {
                updatedCounts[item.packageName] = prevCount - 1
            }
        }
        for (live in removedLive) {
            if (!live.isOngoing) {
                val prevCount = updatedCounts[live.packageName] ?: 0
                if (prevCount <= 1) {
                    updatedCounts.remove(live.packageName)
                } else {
                    updatedCounts[live.packageName] = prevCount - 1
                }
            }
        }

        val remainingPackages = remaining.mapTo(HashSet()) { it.packageName }
        val updatedSummaries = current.packageSystemSummaries.filterKeys { it in remainingPackages }

        return current.copy(
            badgeCounts = updatedCounts,
            notifications = remaining,
            liveActivities = remainingLive,
            packageSystemSummaries = updatedSummaries
        )
    }

    fun collectDismissKeysForPackage(
        current: NotificationSnapshot,
        packageName: String,
        fallbackKey: String? = null
    ): Set<String> {
        val out = LinkedHashSet<String>()
        if (packageName.isNotBlank()) {
            for (item in current.notifications) {
                if (item.packageName == packageName &&
                    (item.autoCancel || item.isClearable) &&
                    item.key.isNotBlank()
                ) {
                    out += item.key
                }
            }
        }
        if (!fallbackKey.isNullOrBlank()) {
            val matched = current.notifications.firstOrNull { it.key == fallbackKey }
            if (matched == null || matched.autoCancel || matched.isClearable) {
                out += fallbackKey
            }
        }
        return out
    }

    /**
     * Computes the duration until 8:00 PM tonight (or 9:00 AM tomorrow if already past 7:30 PM).
     */
    fun computeTonightSnoozeMs(
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val evening = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, 20)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val minGapMs = 30L * 60L * 1000L
        val targetMs = if (evening.timeInMillis - nowMs >= minGapMs) {
            evening.timeInMillis
        } else {
            cal.apply {
                add(Calendar.DAY_OF_YEAR, 1)
                set(Calendar.HOUR_OF_DAY, 9)
                set(Calendar.MINUTE, 0)
                set(Calendar.SECOND, 0)
                set(Calendar.MILLISECOND, 0)
            }.timeInMillis
        }
        return (targetMs - nowMs).coerceIn(15L * 60L * 1000L, 16L * 60L * 60L * 1000L)
    }

    fun prettifyPackageName(pkg: String): String {
        val segment = pkg.substringAfterLast('.').trim()
        if (segment.isEmpty()) return pkg
        return segment.split('_', '-')
            .filter { it.isNotBlank() }
            .joinToString(" ") { part ->
                part.replaceFirstChar { ch ->
                    if (ch.isLowerCase()) ch.titlecase() else ch.toString()
                }
            }
            .ifBlank { pkg }
    }

    fun extractShortCriticalText(notification: Notification): String? {
        val method = getShortCriticalTextMethod ?: return null
        return runCatching {
            (method.invoke(notification) as? String)?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    fun extractSummarization(ranking: Ranking): String? {
        val method = getSummarizationMethod ?: return null
        return runCatching {
            (method.invoke(ranking) as? CharSequence)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()
    }

    fun groupBucketId(sbn: StatusBarNotification): String {
        val g = sbn.groupKey.orEmpty()
        return "${sbn.user.hashCode()}|${sbn.packageName}|$g"
    }

    @Suppress("DEPRECATION")
    fun extractNotificationContent(
        extras: Bundle?,
        actions: Array<Notification.Action>? = null
    ): ExtractedNotificationContent {
        val actionTitles = actions
            ?.mapNotNull { it?.title?.toString()?.trim()?.takeIf { t -> t.isNotEmpty() } }
            .orEmpty()
        if (extras == null) {
            return ExtractedNotificationContent("", "", null, emptyList(), emptyList(), actionTitles)
        }
        val convTitle = extras.getCharSequence(Notification.EXTRA_CONVERSATION_TITLE)?.toString()?.trim().orEmpty()
        val rawTitle = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val rawText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()
        val summaryText = extras.getCharSequence(Notification.EXTRA_SUMMARY_TEXT)?.toString()?.trim().orEmpty()

        var messagingSender = ""
        var messagingText = ""
        val recentMessages = ArrayList<String>(2)
        val rawMessages = runCatching {
            extras.getParcelableArray(Notification.EXTRA_MESSAGES)
        }.getOrNull()
        if (!rawMessages.isNullOrEmpty()) {
            for (i in rawMessages.lastIndex downTo 0) {
                val msgBundle = rawMessages[i] as? Bundle ?: continue
                val body = msgBundle.getCharSequence("text")?.toString()?.trim().orEmpty()
                if (body.isNotEmpty()) {
                    if (messagingText.isEmpty()) {
                        messagingText = body
                        val personName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                            runCatching {
                                (msgBundle.getParcelable("sender_person") as? Person)?.name?.toString()?.trim()
                            }.getOrNull().orEmpty()
                        } else {
                            ""
                        }
                        messagingSender = personName.ifEmpty {
                            msgBundle.getCharSequence("sender")?.toString()?.trim().orEmpty()
                        }
                    }
                    if (recentMessages.size < 2) {
                        recentMessages += body
                    } else {
                        break
                    }
                }
            }
        }

        val inboxLines = ArrayList<String>(4)
        val lines = runCatching {
            extras.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)
        }.getOrNull()
        if (!lines.isNullOrEmpty()) {
            for (i in lines.lastIndex downTo 0) {
                val line = lines[i]?.toString()?.trim().orEmpty()
                if (line.isNotEmpty()) {
                    inboxLines += line
                    if (inboxLines.size >= 4) break
                }
            }
        }
        val inboxLine = inboxLines.firstOrNull().orEmpty()

        val title = convTitle.ifEmpty {
            rawTitle.ifEmpty {
                messagingSender.ifEmpty { subText }
            }
        }

        val formattedMessaging = when {
            messagingText.isEmpty() -> ""
            messagingSender.isNotEmpty() && !messagingSender.equals(title, ignoreCase = true) ->
                "$messagingSender: $messagingText"
            else -> messagingText
        }

        val text = rawText.ifEmpty {
            bigText.ifEmpty {
                formattedMessaging.ifEmpty {
                    inboxLine.ifEmpty {
                        if (subText.isNotEmpty() && subText != title) subText else ""
                    }
                }
            }
        }

        val expandedText = when {
            bigText.isNotEmpty() && bigText != text -> bigText
            inboxLines.size > 1 -> inboxLines.asReversed().joinToString("\n")
            formattedMessaging.isNotEmpty() && formattedMessaging != text -> formattedMessaging
            else -> null
        }

        val otpCandidates = ArrayList<String>(6)
        if (bigText.isNotEmpty()) otpCandidates += bigText
        if (rawText.isNotEmpty()) otpCandidates += rawText
        if (convTitle.isNotEmpty()) otpCandidates += convTitle
        if (rawTitle.isNotEmpty()) otpCandidates += rawTitle
        if (subText.isNotEmpty()) otpCandidates += subText
        if (summaryText.isNotEmpty()) otpCandidates += summaryText

        val isolatedOtpLines = ArrayList<String>(recentMessages.size + inboxLines.size)
        for (msg in recentMessages) isolatedOtpLines += msg
        for (line in inboxLines) isolatedOtpLines += line

        return ExtractedNotificationContent(
            title = title,
            text = text,
            expandedText = expandedText,
            otpCandidates = otpCandidates,
            isolatedOtpLines = isolatedOtpLines,
            actionTitles = actionTitles
        )
    }
}
