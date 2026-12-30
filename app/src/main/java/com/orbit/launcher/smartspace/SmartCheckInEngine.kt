package com.orbit.launcher.smartspace

import android.app.PendingIntent
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.core.QuickNote
import kotlinx.serialization.Serializable
import java.util.Calendar
import java.util.TimeZone

enum class SmartCheckInKind(val priorityOrder: Int) {
    EXPIRED_PARKING_METER(0),
    STALE_PARKED_CAR(1),
    HANGING_NOTIFICATION(2),
    STALE_PINNED_NOTE(3),
    LATE_NIGHT_WORK_FOCUS(4)
}

@Serializable
data class SmartCheckInSnoozeState(
    val snoozes: Map<String, Long> = emptyMap(),
    val globalQuietUntilMs: Long = 0L
) {
    fun pruned(nowMs: Long, maxEntries: Int = SmartCheckInEngine.MAX_SNOOZE_ENTRIES): SmartCheckInSnoozeState {
        val active = snoozes.entries
            .asSequence()
            .filter { it.key.isNotBlank() && it.value > nowMs }
            .sortedByDescending { it.value }
            .take(maxEntries.coerceAtLeast(1))
            .associate { it.key to it.value }
        val quiet = if (globalQuietUntilMs > nowMs) globalQuietUntilMs else 0L
        return SmartCheckInSnoozeState(snoozes = active, globalQuietUntilMs = quiet)
    }

    fun isItemSnoozed(id: String, nowMs: Long): Boolean {
        val exp = snoozes[id] ?: return false
        return nowMs < exp
    }

    fun withSnooze(
        id: String,
        snoozeUntilMs: Long,
        globalQuietUntilMs: Long,
        nowMs: Long,
        maxEntries: Int = SmartCheckInEngine.MAX_SNOOZE_ENTRIES
    ): SmartCheckInSnoozeState {
        if (id.isBlank()) return pruned(nowMs, maxEntries)
        val merged = LinkedHashMap<String, Long>(snoozes.size + 1)
        snoozes.forEach { (k, v) -> if (v > nowMs) merged[k] = v }
        if (snoozeUntilMs > nowMs) {
            merged[id] = maxOf(merged[id] ?: 0L, snoozeUntilMs)
        }
        val nextGlobal = maxOf(this.globalQuietUntilMs, globalQuietUntilMs)
        return SmartCheckInSnoozeState(snoozes = merged, globalQuietUntilMs = nextGlobal)
            .pruned(nowMs, maxEntries)
    }
}

data class SmartCheckInPrompt(
    val id: String,
    val kind: SmartCheckInKind,
    val confidence: Int,
    val promptText: String,
    val yesContentDesc: String,
    val noContentDesc: String,
    val notificationKey: String? = null,
    val packageName: String? = null,
    val contentIntent: PendingIntent? = null,
    val noteId: String? = null,
    val parkedAtMs: Long? = null
)

/**
 * Pure-Kotlin, zero-polling high-confidence Smart Check-In evaluator.
 *
 * Only emits a prompt when a single candidate clears the strict [MIN_CONFIDENCE] (85/100) bar,
 * is not snoozed, and the global anti-nag cooldown is inactive.
 */
object SmartCheckInEngine {

    const val MIN_CONFIDENCE = 85
    const val MAX_SNOOZE_ENTRIES = 32

    const val GLOBAL_QUIET_COOLDOWN_MS = 30L * 60_000L
    const val EXPIRED_METER_GRACE_MS = 15L * 60_000L
    const val EXPIRED_METER_SNOOZE_MS = 60L * 60_000L

    const val PARKED_CAR_STALE_MS = 10L * 60L * 60_000L
    const val PARKED_CAR_VERY_STALE_MS = 16L * 60L * 60_000L
    const val PARKED_CAR_OVERNIGHT_MIN_MS = 8L * 60L * 60_000L
    const val PARKED_CAR_OVERNIGHT_MORNING_HOUR = 7
    const val PARKED_CAR_SNOOZE_MS = 12L * 60L * 60_000L

    const val HANGING_NOTIF_MIN_AGE_MS = 2L * 60L * 60_000L
    const val HANGING_NOTIF_HIGH_AGE_MS = 4L * 60L * 60_000L
    const val HANGING_NOTIF_MAX_AGE_MS = 36L * 60L * 60_000L
    const val HANGING_NOTIF_SNOOZE_MS = 4L * 60L * 60_000L
    const val HANGING_NOTIF_YES_SUPPRESS_MS = 2L * 60L * 60_000L

    const val STALE_TASK_MIN_AGE_MS = 18L * 60L * 60_000L
    const val STALE_TASK_HIGH_AGE_MS = 36L * 60L * 60_000L
    const val STALE_TASK_SNOOZE_MS = 24L * 60L * 60_000L

    const val LATE_NIGHT_WORK_START_HOUR = 22
    const val LATE_NIGHT_WORK_END_HOUR = 5
    const val LATE_NIGHT_WORK_SNOOZE_MS = 6L * 60L * 60_000L

    fun snoozeDurationFor(kind: SmartCheckInKind): Long = when (kind) {
        SmartCheckInKind.EXPIRED_PARKING_METER -> EXPIRED_METER_SNOOZE_MS
        SmartCheckInKind.STALE_PARKED_CAR -> PARKED_CAR_SNOOZE_MS
        SmartCheckInKind.HANGING_NOTIFICATION -> HANGING_NOTIF_SNOOZE_MS
        SmartCheckInKind.STALE_PINNED_NOTE -> STALE_TASK_SNOOZE_MS
        SmartCheckInKind.LATE_NIGHT_WORK_FOCUS -> LATE_NIGHT_WORK_SNOOZE_MS
    }

    private data class Candidate(
        val prompt: SmartCheckInPrompt,
        val tieBreakAgeMs: Long
    )

    fun evaluate(
        prefs: OrbitPrefs,
        nowMs: Long,
        parkedCar: ParkedCarSession?,
        notifications: List<ActiveNotificationItem>,
        liveActivityPackages: Set<String> = emptySet(),
        notes: List<QuickNote>,
        calendarEvents: List<CalendarEventItem> = emptyList(),
        effectiveFocusMode: FocusMode = prefs.focusMode,
        isWindDownActive: Boolean = false,
        snoozeState: SmartCheckInSnoozeState = SmartCheckInSnoozeState(),
        recentAppForegroundMs: Map<String, Long> = emptyMap(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): SmartCheckInPrompt? {
        if (!prefs.smartCheckInEnabled) return null
        if (nowMs < snoozeState.globalQuietUntilMs) return null

        val candidates = ArrayList<Candidate>(4)

        // 1. Expired parking meter (15m+ past expiration)
        if (prefs.parkedCarEnabled && parkedCar != null && parkedCar.meterEndsAtMs > 0L) {
            val expiredByMs = nowMs - parkedCar.meterEndsAtMs
            if (expiredByMs >= EXPIRED_METER_GRACE_MS) {
                val id = "meter_${parkedCar.parkedAtMs}_${parkedCar.meterEndsAtMs}"
                if (!snoozeState.isItemSnoozed(id, nowMs)) {
                    val confidence = if (expiredByMs >= 60L * 60_000L) 96 else 92
                    val age = formatCompactAge(expiredByMs)
                    candidates += Candidate(
                        prompt = SmartCheckInPrompt(
                            id = id,
                            kind = SmartCheckInKind.EXPIRED_PARKING_METER,
                            confidence = confidence,
                            promptText = "Meter expired $age ago — clear car?",
                            yesContentDesc = "Yes, clear parked car card",
                            noContentDesc = "No, keep parked car card",
                            parkedAtMs = parkedCar.parkedAtMs
                        ),
                        tieBreakAgeMs = expiredByMs
                    )
                }
            }
        }

        // 2. Stale parked car (10h+ with no active running meter, or overnight >= 8h at/after 7 AM)
        if (prefs.parkedCarEnabled && parkedCar != null) {
            val hasRunningMeter = parkedCar.meterEndsAtMs > nowMs
            val ageMs = (nowMs - parkedCar.parkedAtMs).coerceAtLeast(0L)
            if (!hasRunningMeter) {
                val isOvernight = isOvernightParked(parkedCar.parkedAtMs, nowMs, timeZone) &&
                    ageMs >= PARKED_CAR_OVERNIGHT_MIN_MS
                val confidence = when {
                    ageMs >= PARKED_CAR_VERY_STALE_MS -> 96
                    isOvernight -> 92
                    ageMs >= PARKED_CAR_STALE_MS -> 88
                    else -> 35
                }
                if (confidence >= MIN_CONFIDENCE) {
                    val id = "parked_${parkedCar.parkedAtMs}"
                    if (!snoozeState.isItemSnoozed(id, nowMs)) {
                        val age = formatCompactAge(ageMs)
                        candidates += Candidate(
                            prompt = SmartCheckInPrompt(
                                id = id,
                                kind = SmartCheckInKind.STALE_PARKED_CAR,
                                confidence = confidence,
                                promptText = "Parked $age ago — clear it?",
                                yesContentDesc = "Yes, clear parked car card",
                                noContentDesc = "No, keep parked car card",
                                parkedAtMs = parkedCar.parkedAtMs
                            ),
                            tieBreakAgeMs = ageMs
                        )
                    }
                }
            }
        }

        // 3. Hanging important notification (COMMUNICATION / VIP / missed call / replyable, 2h..36h untouched)
        if (prefs.smartspaceShowNotifications && notifications.isNotEmpty()) {
            val hiddenPackages = SmartspacePrioritizer.extractHiddenPackages(prefs.hiddenApps)
            val bestNotif = findBestHangingNotification(
                notifications = notifications,
                prefs = prefs,
                hiddenPackages = hiddenPackages,
                liveActivityPackages = liveActivityPackages,
                effectiveFocusMode = effectiveFocusMode,
                isWindDownActive = isWindDownActive,
                snoozeState = snoozeState,
                recentAppForegroundMs = recentAppForegroundMs,
                nowMs = nowMs
            )
            if (bestNotif != null) {
                candidates += bestNotif
            }
        }

        // 4. Day-old pinned task (QuickNote.isTask == true only; non-task reference notes never nag)
        val bestTask = notes
            .asSequence()
            .filter { it.pinned && it.isTask && !it.done && !it.isPrivate }
            .mapNotNull { note ->
                val ageMs = (nowMs - note.createdAtMs).coerceAtLeast(0L)
                if (ageMs < STALE_TASK_MIN_AGE_MS) return@mapNotNull null
                val id = "note_${note.id}"
                if (snoozeState.isItemSnoozed(id, nowMs)) return@mapNotNull null
                val confidence = if (ageMs >= STALE_TASK_HIGH_AGE_MS) 94 else 88
                val snippet = cleanSnippet(note.text, maxChars = 22)
                if (snippet.isEmpty()) return@mapNotNull null
                Candidate(
                    prompt = SmartCheckInPrompt(
                        id = id,
                        kind = SmartCheckInKind.STALE_PINNED_NOTE,
                        confidence = confidence,
                        promptText = "Done with '$snippet'?",
                        yesContentDesc = "Yes, mark task $snippet done",
                        noContentDesc = "No, keep task $snippet pinned",
                        noteId = note.id
                    ),
                    tieBreakAgeMs = ageMs
                )
            }
            .maxWithOrNull(compareBy<Candidate> { it.prompt.confidence }.thenBy { it.tieBreakAgeMs })
        if (bestTask != null) {
            candidates += bestTask
        }

        // 5. Lingering manual Work Focus late at night (10 PM .. 5 AM) with no active calendar meeting
        if (prefs.focusMode == FocusMode.WORK && isLateNightHour(nowMs, timeZone)) {
            val hasOngoingMeeting = calendarEvents.any { ev -> nowMs in ev.startMs..ev.endMs }
            if (!hasOngoingMeeting) {
                val id = "work_focus_${localNightKey(nowMs, timeZone)}"
                if (!snoozeState.isItemSnoozed(id, nowMs)) {
                    candidates += Candidate(
                        prompt = SmartCheckInPrompt(
                            id = id,
                            kind = SmartCheckInKind.LATE_NIGHT_WORK_FOCUS,
                            confidence = 86,
                            promptText = "Turn off Work Focus for the night?",
                            yesContentDesc = "Yes, turn off Work Focus",
                            noContentDesc = "No, keep Work Focus active"
                        ),
                        tieBreakAgeMs = 0L
                    )
                }
            }
        }

        return candidates
            .asSequence()
            .filter { it.prompt.confidence >= MIN_CONFIDENCE }
            .sortedWith(
                compareBy<Candidate> { it.prompt.kind.priorityOrder }
                    .thenByDescending { it.prompt.confidence }
                    .thenByDescending { it.tieBreakAgeMs }
            )
            .firstOrNull()
            ?.prompt
    }

    /**
     * Computes the earliest future timestamp (for Home-only in-process wakeup) when Smart Check-In
     * eligibility can change (crossing a threshold, exiting a snooze/cooldown, or hitting 10 PM / 7 AM).
     */
    fun nextThresholdWakeupMs(
        prefs: OrbitPrefs,
        nowMs: Long,
        parkedCar: ParkedCarSession?,
        notifications: List<ActiveNotificationItem>,
        liveActivityPackages: Set<String> = emptySet(),
        notes: List<QuickNote>,
        snoozeState: SmartCheckInSnoozeState = SmartCheckInSnoozeState(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long {
        if (!prefs.smartCheckInEnabled) return Long.MAX_VALUE

        var earliest = Long.MAX_VALUE
        fun consider(ts: Long) {
            if (ts > nowMs && ts < earliest) earliest = ts
        }

        if (snoozeState.globalQuietUntilMs > nowMs) {
            consider(snoozeState.globalQuietUntilMs + 1L)
        }
        snoozeState.snoozes.values.forEach { exp ->
            if (exp > nowMs) consider(exp + 1L)
        }

        if (prefs.parkedCarEnabled && parkedCar != null) {
            if (parkedCar.meterEndsAtMs > 0L) {
                consider(parkedCar.meterEndsAtMs + EXPIRED_METER_GRACE_MS + 1L)
            }
            consider(parkedCar.parkedAtMs + PARKED_CAR_STALE_MS + 1L)
            val overnightThreshold = nextMorningThresholdMs(parkedCar.parkedAtMs, timeZone)
            val overnightMin = parkedCar.parkedAtMs + PARKED_CAR_OVERNIGHT_MIN_MS + 1L
            consider(maxOf(overnightThreshold, overnightMin))
        }

        if (prefs.smartspaceShowNotifications) {
            val hiddenPackages = SmartspacePrioritizer.extractHiddenPackages(prefs.hiddenApps)
            for (n in notifications) {
                if (!isEligibleNotificationCandidate(n, prefs, hiddenPackages, liveActivityPackages)) continue
                consider(n.postTimeMs + HANGING_NOTIF_MIN_AGE_MS + 1L)
                consider(n.postTimeMs + HANGING_NOTIF_MAX_AGE_MS + 1L)
            }
        }

        for (note in notes) {
            if (note.pinned && note.isTask && !note.done && !note.isPrivate) {
                consider(note.createdAtMs + STALE_TASK_MIN_AGE_MS + 1L)
            }
        }

        if (prefs.focusMode == FocusMode.WORK) {
            consider(nextHourBoundaryMs(nowMs, LATE_NIGHT_WORK_START_HOUR, timeZone))
            consider(nextHourBoundaryMs(nowMs, LATE_NIGHT_WORK_END_HOUR, timeZone))
        }

        return earliest
    }

    private fun findBestHangingNotification(
        notifications: List<ActiveNotificationItem>,
        prefs: OrbitPrefs,
        hiddenPackages: Set<String>,
        liveActivityPackages: Set<String>,
        effectiveFocusMode: FocusMode,
        isWindDownActive: Boolean,
        snoozeState: SmartCheckInSnoozeState,
        recentAppForegroundMs: Map<String, Long>,
        nowMs: Long
    ): Candidate? {
        val suppressNonVipForFocus = effectiveFocusMode == FocusMode.WORK || isWindDownActive
        var best: Candidate? = null

        for (n in notifications) {
            if (!isEligibleNotificationCandidate(n, prefs, hiddenPackages, liveActivityPackages)) continue
            val ageMs = nowMs - n.postTimeMs
            if (ageMs < HANGING_NOTIF_MIN_AGE_MS || ageMs > HANGING_NOTIF_MAX_AGE_MS) continue

            val isVip = n.packageName in prefs.catchUpVipPackages
            if (suppressNonVipForFocus && !isVip) continue

            // If Usage Access is granted and shows the user opened this app AFTER the notification arrived, skip!
            val lastForeground = recentAppForegroundMs[n.packageName] ?: 0L
            if (lastForeground >= n.postTimeMs && lastForeground > 0L) continue

            val id = "notif_${n.key}"
            if (snoozeState.isItemSnoozed(id, nowMs)) continue

            val isMissedCall = isMissedCallNotification(n)
            val confidence = (86 +
                (if (isVip) 4 else 0) +
                (if (isMissedCall) 3 else 0) +
                (if (n.canReply) 2 else 0) +
                (if (ageMs >= HANGING_NOTIF_HIGH_AGE_MS) 3 else 0))
                .coerceAtMost(95)

            val sender = cleanSnippet(
                raw = n.title.ifBlank { n.appLabel },
                maxChars = 20
            ).ifEmpty { "message" }
            val age = formatCompactAge(ageMs)
            val promptText = if (isMissedCall) {
                "Missed call: $sender ($age) — open?"
            } else {
                "Unread from $sender ($age) — open?"
            }

            val candidate = Candidate(
                prompt = SmartCheckInPrompt(
                    id = id,
                    kind = SmartCheckInKind.HANGING_NOTIFICATION,
                    confidence = confidence,
                    promptText = promptText,
                    yesContentDesc = "Yes, open $sender",
                    noContentDesc = "No, snooze check-in for $sender",
                    notificationKey = n.key,
                    packageName = n.packageName,
                    contentIntent = n.contentIntent
                ),
                tieBreakAgeMs = ageMs
            )
            if (best == null ||
                candidate.prompt.confidence > best.prompt.confidence ||
                (candidate.prompt.confidence == best.prompt.confidence && candidate.tieBreakAgeMs > best.tieBreakAgeMs)
            ) {
                best = candidate
            }
        }
        return best
    }

    private fun isEligibleNotificationCandidate(
        n: ActiveNotificationItem,
        prefs: OrbitPrefs,
        hiddenPackages: Set<String>,
        liveActivityPackages: Set<String>
    ): Boolean {
        if (!n.isClearable) return false
        if (n.isGroupSummary) return false
        if (!n.otpCode.isNullOrBlank()) return false
        if (n.packageName.isBlank()) return false
        if (n.packageName in hiddenPackages) return false
        if (n.packageName in prefs.digestOnlyPackages) return false
        if (n.packageName in liveActivityPackages) return false
        if (n.priority.isLowPriority) return false

        val isVip = n.packageName in prefs.catchUpVipPackages
        val isComm = n.priority == NotificationPriority.COMMUNICATION
        val isMissedCall = isMissedCallNotification(n)
        return isVip || isComm || n.canReply || isMissedCall
    }

    private fun isMissedCallNotification(n: ActiveNotificationItem): Boolean {
        val t = n.title
        val body = n.text
        return t.contains("missed call", ignoreCase = true) ||
            body.contains("missed call", ignoreCase = true)
    }

    internal fun isOvernightParked(
        parkedAtMs: Long,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        if (nowMs <= parkedAtMs) return false
        val parkedCal = Calendar.getInstance(timeZone).apply { timeInMillis = parkedAtMs }
        val nowCal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val parkedDay = parkedCal.get(Calendar.YEAR) * 1000 + parkedCal.get(Calendar.DAY_OF_YEAR)
        val nowDay = nowCal.get(Calendar.YEAR) * 1000 + nowCal.get(Calendar.DAY_OF_YEAR)
        return nowDay > parkedDay && nowCal.get(Calendar.HOUR_OF_DAY) >= PARKED_CAR_OVERNIGHT_MORNING_HOUR
    }

    internal fun isLateNightHour(
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Boolean {
        val hour = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }.get(Calendar.HOUR_OF_DAY)
        return hour >= LATE_NIGHT_WORK_START_HOUR || hour < LATE_NIGHT_WORK_END_HOUR
    }

    internal fun localNightKey(
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        if (cal.get(Calendar.HOUR_OF_DAY) < LATE_NIGHT_WORK_END_HOUR) {
            cal.add(Calendar.DAY_OF_YEAR, -1)
        }
        return "${cal.get(Calendar.YEAR)}_${cal.get(Calendar.DAY_OF_YEAR)}"
    }

    private fun nextMorningThresholdMs(parkedAtMs: Long, timeZone: TimeZone): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = parkedAtMs
            add(Calendar.DAY_OF_YEAR, 1)
            set(Calendar.HOUR_OF_DAY, PARKED_CAR_OVERNIGHT_MORNING_HOUR)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis + 1L
    }

    private fun nextHourBoundaryMs(nowMs: Long, targetHour: Int, timeZone: TimeZone): Long {
        val cal = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
            set(Calendar.HOUR_OF_DAY, targetHour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= nowMs) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis + 1L
    }

    fun formatCompactAge(ageMs: Long): String {
        val totalMins = (ageMs.coerceAtLeast(0L) / 60_000L).toInt()
        if (totalMins < 60) return "${totalMins.coerceAtLeast(1)}m"
        val hours = totalMins / 60
        if (hours < 48) return "${hours}h"
        val days = hours / 24
        return "${days}d"
    }

    private val WHITESPACE_REGEX = Regex("\\s+")

    private fun cleanSnippet(raw: String, maxChars: Int): String {
        val normalized = raw
            .replace('\n', ' ')
            .replace('\r', ' ')
            .replace(WHITESPACE_REGEX, " ")
            .trim()
        if (normalized.length <= maxChars) return normalized
        return normalized.take((maxChars - 1).coerceAtLeast(1)).trimEnd() + "…"
    }
}
