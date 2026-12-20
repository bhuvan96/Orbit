package com.orbit.launcher.smartspace

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.orbit.launcher.LauncherActivity
import com.orbit.launcher.R
import com.orbit.launcher.core.FocusTimerMode
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.PlatformCapabilities
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

sealed interface TimerSlashCommand {
    data class StartCountdown(val durationMs: Long, val label: String) : TimerSlashCommand
    data class StartPomodoro(val focusMs: Long, val breakMs: Long, val label: String) : TimerSlashCommand
    data class Extend(val deltaMs: Long) : TimerSlashCommand
    data object StartBreak : TimerSlashCommand
    data object TogglePause : TimerSlashCommand
    data object Stop : TimerSlashCommand
}

/**
 * Pure JVM-testable parser and formatter for built-in Smartspace `/timer` and `/pomo` commands.
 */
object FocusTimerParser {

    const val DEFAULT_TIMER_MS = 10L * 60L * 1000L
    const val DEFAULT_POMO_FOCUS_MS = 25L * 60L * 1000L
    const val DEFAULT_POMO_BREAK_MS = 5L * 60L * 1000L
    const val MIN_DURATION_MS = 10_000L
    const val MAX_DURATION_MS = 12L * 60L * 60L * 1000L
    const val MAX_POMO_FOCUS_MS = 3L * 60L * 60L * 1000L
    const val MAX_POMO_BREAK_MS = 60L * 60L * 1000L

    private val HEAD_REGEX = Regex("""^([a-zA-Z]+)(?:\s+(.*))?$""")
    private val EXTEND_PREFIX_REGEX = Regex(
        """^\+\s*(\d{1,4})\s*(h|hr|hrs|hour|hours|m|min|mins|minute|minutes|s|sec|secs|second|seconds)?(?=\s|$)""",
        RegexOption.IGNORE_CASE
    )
    private val LEADING_DURATION_PART_REGEX = Regex(
        """^(\d{1,4})\s*(h|hr|hrs|hour|hours|m|min|mins|minute|minutes|s|sec|secs|second|seconds)(?=\s|$|\d)""",
        RegexOption.IGNORE_CASE
    )
    private val LEADING_BARE_NUMBER_REGEX = Regex("""^(\d{1,4})(?=\s|$)""")
    private val POMO_SPLIT_PREFIX_REGEX = Regex("""^(\d{1,3})\s*/\s*(\d{1,2})(?=\s|$)""")
    private val INVALID_NUMERIC_PREFIX_REGEX = Regex("""^(?:-\s*\d|0+\s*(?:$|/\s*\d|h|hr|hrs|hour|hours|m|min|mins|minute|minutes|s|sec|secs|second|seconds|\s))""", RegexOption.IGNORE_CASE)

    fun parseSlashCommand(rawQuery: String): TimerSlashCommand? {
        val trimmed = rawQuery.trim()
        if (!trimmed.startsWith("/")) return null
        val body = trimmed.removePrefix("/").trim()
        if (body.isEmpty()) return null

        val headMatch = HEAD_REGEX.matchEntire(body) ?: return null
        val head = headMatch.groupValues[1].lowercase(Locale.US)
        val rawArgs = headMatch.groupValues[2].trim()

        return when (head) {
            "timer", "t", "countdown" -> parseTimerArgs(rawArgs)
            "pomo", "pomodoro" -> parsePomodoroArgs(rawArgs)
            else -> null
        }
    }

    private fun unitToMs(value: Long, unit: String): Long = when {
        unit.startsWith("h") -> value * 3_600_000L
        unit.startsWith("s") -> value * 1_000L
        else -> value * 60_000L
    }

    private fun parseTimerArgs(rawArgs: String): TimerSlashCommand? {
        if (rawArgs.isEmpty()) {
            return TimerSlashCommand.StartCountdown(DEFAULT_TIMER_MS, "")
        }

        val firstWord = rawArgs.substringBefore(' ').lowercase(Locale.US)
        when (firstWord) {
            "stop", "cancel", "end", "clear", "off" -> return TimerSlashCommand.Stop
            "pause", "resume", "toggle" -> return TimerSlashCommand.TogglePause
            "break" -> return TimerSlashCommand.StartBreak
        }

        if (INVALID_NUMERIC_PREFIX_REGEX.containsMatchIn(rawArgs)) {
            return null
        }

        EXTEND_PREFIX_REGEX.find(rawArgs)?.let { m ->
            val value = m.groupValues[1].toLongOrNull() ?: return null
            if (value <= 0L) return null
            val unit = m.groupValues[2].lowercase(Locale.US)
            val ms = unitToMs(value, unit).coerceIn(MIN_DURATION_MS, 4L * 3_600_000L)
            return TimerSlashCommand.Extend(ms)
        }
        if (rawArgs.startsWith("+")) {
            return null
        }

        var remaining = rawArgs
        var totalMs = 0L
        var matchedAnyDuration = false
        while (remaining.isNotEmpty()) {
            val part = LEADING_DURATION_PART_REGEX.find(remaining) ?: break
            val value = part.groupValues[1].toLongOrNull() ?: return null
            val unit = part.groupValues[2].lowercase(Locale.US)
            totalMs += unitToMs(value, unit)
            matchedAnyDuration = true
            remaining = remaining.substring(part.range.last + 1).trimStart()
        }

        if (!matchedAnyDuration) {
            val bare = LEADING_BARE_NUMBER_REGEX.find(remaining)
            if (bare != null) {
                val mins = bare.groupValues[1].toLongOrNull() ?: return null
                if (mins <= 0L) return null
                totalMs = mins * 60_000L
                matchedAnyDuration = true
                remaining = remaining.substring(bare.range.last + 1).trimStart()
            } else if (remaining.first().isDigit()) {
                // Reject malformed numeric tokens like `10xyz` or `99999s` instead of silently starting 10m
                return null
            }
        }

        if (matchedAnyDuration && totalMs <= 0L) return null
        val durationMs = (if (matchedAnyDuration) totalMs else DEFAULT_TIMER_MS)
            .coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        val label = remaining.trim().take(36)
        return TimerSlashCommand.StartCountdown(durationMs, label)
    }

    private fun parsePomodoroArgs(rawArgs: String): TimerSlashCommand? {
        if (rawArgs.isEmpty()) {
            return TimerSlashCommand.StartPomodoro(DEFAULT_POMO_FOCUS_MS, DEFAULT_POMO_BREAK_MS, "")
        }

        val firstWord = rawArgs.substringBefore(' ').lowercase(Locale.US)
        when (firstWord) {
            "stop", "cancel", "end", "clear", "off" -> return TimerSlashCommand.Stop
            "pause", "resume", "toggle" -> return TimerSlashCommand.TogglePause
            "break" -> return TimerSlashCommand.StartBreak
        }

        if (INVALID_NUMERIC_PREFIX_REGEX.containsMatchIn(rawArgs)) {
            return null
        }

        POMO_SPLIT_PREFIX_REGEX.find(rawArgs)?.let { m ->
            val focusMin = m.groupValues[1].toLongOrNull() ?: return null
            val breakMin = m.groupValues[2].toLongOrNull() ?: return null
            if (focusMin <= 0L || breakMin <= 0L) return null
            val focusMs = (focusMin * 60_000L).coerceIn(MIN_DURATION_MS, MAX_POMO_FOCUS_MS)
            val breakMs = (breakMin * 60_000L).coerceIn(MIN_DURATION_MS, MAX_POMO_BREAK_MS)
            val label = rawArgs.substring(m.range.last + 1).trim().take(36)
            return TimerSlashCommand.StartPomodoro(focusMs, breakMs, label)
        }

        var remaining = rawArgs
        var totalFocusMs = 0L
        var matchedDuration = false
        while (remaining.isNotEmpty()) {
            val part = LEADING_DURATION_PART_REGEX.find(remaining) ?: break
            val value = part.groupValues[1].toLongOrNull() ?: return null
            val unit = part.groupValues[2].lowercase(Locale.US)
            totalFocusMs += unitToMs(value, unit)
            matchedDuration = true
            remaining = remaining.substring(part.range.last + 1).trimStart()
        }

        if (matchedDuration) {
            if (totalFocusMs <= 0L) return null
            val focusMs = totalFocusMs.coerceIn(MIN_DURATION_MS, MAX_POMO_FOCUS_MS)
            val label = remaining.trim().take(36)
            return TimerSlashCommand.StartPomodoro(focusMs, DEFAULT_POMO_BREAK_MS, label)
        }

        LEADING_BARE_NUMBER_REGEX.find(rawArgs)?.let { bare ->
            val mins = bare.groupValues[1].toLongOrNull() ?: return null
            if (mins <= 0L) return null
            val focusMs = (mins * 60_000L).coerceIn(MIN_DURATION_MS, MAX_POMO_FOCUS_MS)
            val label = rawArgs.substring(bare.range.last + 1).trim().take(36)
            return TimerSlashCommand.StartPomodoro(focusMs, DEFAULT_POMO_BREAK_MS, label)
        }

        if (rawArgs.first().isDigit() || rawArgs.startsWith("+")) {
            return null
        }

        val label = rawArgs.trim().take(36)
        return TimerSlashCommand.StartPomodoro(DEFAULT_POMO_FOCUS_MS, DEFAULT_POMO_BREAK_MS, label)
    }

    fun formatMmSs(remainingMs: Long): String {
        val totalSec = ((remainingMs.coerceAtLeast(0L) + 999L) / 1000L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    fun formatDurationCompact(durationMs: Long): String {
        val totalSec = (durationMs.coerceAtLeast(0L) / 1000L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return when {
            hours > 0L && mins > 0L -> "${hours}h ${mins}m"
            hours > 0L -> "${hours}h"
            mins > 0L && secs > 0L -> "${mins}m ${secs}s"
            mins > 0L -> "${mins}m"
            else -> "${secs}s"
        }
    }

    fun encodeCommandPayload(cmd: TimerSlashCommand): String = when (cmd) {
        is TimerSlashCommand.StartCountdown -> "timer_start:${cmd.durationMs}:${cmd.label}"
        is TimerSlashCommand.StartPomodoro -> "pomo_start:${cmd.focusMs}:${cmd.breakMs}:${cmd.label}"
        is TimerSlashCommand.Extend -> "timer_extend:${cmd.deltaMs}"
        TimerSlashCommand.StartBreak -> "pomo_break"
        TimerSlashCommand.TogglePause -> "timer_pause"
        TimerSlashCommand.Stop -> "timer_stop"
    }

    fun decodeCommandPayload(commandId: String): TimerSlashCommand? {
        return when {
            commandId == "timer_stop" -> TimerSlashCommand.Stop
            commandId == "timer_pause" -> TimerSlashCommand.TogglePause
            commandId == "pomo_break" -> TimerSlashCommand.StartBreak
            commandId.startsWith("timer_extend:") -> {
                val ms = commandId.removePrefix("timer_extend:").toLongOrNull() ?: return null
                TimerSlashCommand.Extend(ms)
            }
            commandId.startsWith("timer_start:") -> {
                val rest = commandId.removePrefix("timer_start:")
                val sep = rest.indexOf(':')
                if (sep <= 0) return null
                val dur = rest.substring(0, sep).toLongOrNull() ?: return null
                val label = rest.substring(sep + 1)
                TimerSlashCommand.StartCountdown(dur, label)
            }
            commandId.startsWith("pomo_start:") -> {
                val rest = commandId.removePrefix("pomo_start:")
                val parts = rest.split(":", limit = 3)
                if (parts.size < 3) return null
                val focusMs = parts[0].toLongOrNull() ?: return null
                val breakMs = parts[1].toLongOrNull() ?: return null
                TimerSlashCommand.StartPomodoro(focusMs, breakMs, parts[2])
            }
            else -> null
        }
    }
}

/**
 * Timestamp-driven Focus & Countdown timer controller backed by [OrbitStore].
 * Zero background polling or foreground services: uses a single one-shot [AlarmManager]
 * wakeup for completion alerts when the user is away or the screen is off, cancelled
 * silently on pause, stop, or backup restore.
 */
class FocusTimerController(
    private val store: OrbitStore,
    context: Context? = null
) {
    private val appContext: Context? = context?.applicationContext
    val session: StateFlow<FocusTimerSession?> = store.focusTimer

    @Volatile
    private var homeVisible: Boolean = false

    fun setHomeVisible(visible: Boolean) {
        homeVisible = visible
        if (visible) {
            dismissCompletionNotification()
        }
    }

    fun startCountdown(
        durationMs: Long,
        label: String = "",
        nowMs: Long = System.currentTimeMillis()
    ) {
        val clamped = durationMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, FocusTimerParser.MAX_DURATION_MS)
        val next = FocusTimerSession(
            mode = FocusTimerMode.COUNTDOWN,
            label = label.trim().take(36),
            durationMs = clamped,
            endsAtMs = nowMs + clamped,
            pausedRemainingMs = 0L,
            isPaused = false
        )
        store.setFocusTimer(next)
        dismissCompletionNotification()
        scheduleCompletionAlarm(next, clamped)
    }

    fun startPomodoro(
        focusMs: Long = FocusTimerParser.DEFAULT_POMO_FOCUS_MS,
        breakMs: Long = FocusTimerParser.DEFAULT_POMO_BREAK_MS,
        label: String = "",
        nowMs: Long = System.currentTimeMillis()
    ) {
        val clampedFocus = focusMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, FocusTimerParser.MAX_POMO_FOCUS_MS)
        val clampedBreak = breakMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, FocusTimerParser.MAX_POMO_BREAK_MS)
        val next = FocusTimerSession(
            mode = FocusTimerMode.POMODORO_FOCUS,
            label = label.trim().take(36),
            durationMs = clampedFocus,
            endsAtMs = nowMs + clampedFocus,
            pausedRemainingMs = 0L,
            isPaused = false,
            focusDurationMs = clampedFocus,
            breakDurationMs = clampedBreak,
            completedPomodoros = 0
        )
        store.setFocusTimer(next)
        dismissCompletionNotification()
        scheduleCompletionAlarm(next, clampedFocus)
    }

    fun startNextPomodoroPhase(nowMs: Long = System.currentTimeMillis()) {
        val current = store.focusTimer.value
        if (current == null) {
            startPomodoro(nowMs = nowMs)
            return
        }
        val wasCompleted = current.isCompleted(nowMs)
        val next = when (current.mode) {
            FocusTimerMode.POMODORO_FOCUS -> {
                val breakDur = current.breakDurationMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, FocusTimerParser.MAX_POMO_BREAK_MS)
                current.copy(
                    mode = FocusTimerMode.POMODORO_BREAK,
                    durationMs = breakDur,
                    endsAtMs = nowMs + breakDur,
                    pausedRemainingMs = 0L,
                    isPaused = false,
                    completedPomodoros = if (wasCompleted) current.completedPomodoros + 1 else current.completedPomodoros
                )
            }
            FocusTimerMode.POMODORO_BREAK -> {
                val focusDur = current.focusDurationMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, FocusTimerParser.MAX_POMO_FOCUS_MS)
                current.copy(
                    mode = FocusTimerMode.POMODORO_FOCUS,
                    durationMs = focusDur,
                    endsAtMs = nowMs + focusDur,
                    pausedRemainingMs = 0L,
                    isPaused = false
                )
            }
            FocusTimerMode.COUNTDOWN -> {
                val dur = current.durationMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, FocusTimerParser.MAX_DURATION_MS)
                current.copy(
                    endsAtMs = nowMs + dur,
                    pausedRemainingMs = 0L,
                    isPaused = false
                )
            }
        }
        store.setFocusTimer(next)
        dismissCompletionNotification()
        scheduleCompletionAlarm(next, next.durationMs)
    }

    fun togglePause(nowMs: Long = System.currentTimeMillis()) {
        val current = store.focusTimer.value ?: return
        if (current.isCompleted(nowMs)) return
        if (current.isPaused) {
            val rem = current.pausedRemainingMs.coerceIn(1_000L, current.durationMs.coerceAtLeast(1_000L))
            val resumed = current.copy(
                endsAtMs = nowMs + rem,
                pausedRemainingMs = 0L,
                isPaused = false
            )
            store.setFocusTimer(resumed)
            dismissCompletionNotification()
            scheduleCompletionAlarm(resumed, rem)
        } else {
            val rem = current.remainingMs(nowMs).coerceAtLeast(1_000L)
            store.setFocusTimer(
                current.copy(
                    pausedRemainingMs = rem,
                    isPaused = true
                )
            )
            cancelScheduledAlarm()
            dismissCompletionNotification()
        }
    }

    fun extendBy(deltaMs: Long = 5L * 60L * 1000L, nowMs: Long = System.currentTimeMillis()) {
        val current = store.focusTimer.value ?: return
        val add = deltaMs.coerceAtLeast(FocusTimerParser.MIN_DURATION_MS)
        if (current.isPaused) {
            val nextRem = (current.pausedRemainingMs + add).coerceAtMost(FocusTimerParser.MAX_DURATION_MS)
            store.setFocusTimer(
                current.copy(
                    durationMs = maxOf(current.durationMs, nextRem),
                    pausedRemainingMs = nextRem
                )
            )
        } else {
            val baseEnd = maxOf(current.endsAtMs, nowMs)
            val nextEnd = baseEnd + add
            val nextRem = (nextEnd - nowMs).coerceAtMost(FocusTimerParser.MAX_DURATION_MS)
            val updated = current.copy(
                durationMs = maxOf(current.durationMs, nextRem),
                endsAtMs = nowMs + nextRem,
                isPaused = false
            )
            store.setFocusTimer(updated)
            dismissCompletionNotification()
            scheduleCompletionAlarm(updated, nextRem)
        }
    }

    fun stop() {
        cancelScheduledAlarm()
        dismissCompletionNotification()
        store.setFocusTimer(null)
    }

    fun onCompletionAlarmFired(
        expectedEndsAtMs: Long,
        modeName: String?,
        labelExtra: String?,
        breakDurationMsExtra: Long = FocusTimerParser.DEFAULT_POMO_BREAK_MS
    ) {
        val cur = store.focusTimer.value
        val now = System.currentTimeMillis()
        // If store already hydrated and timer was paused, stopped, or extended, ignore stale alarm.
        if (cur != null) {
            if (cur.isPaused || cur.endsAtMs > now + 2_000L) return
            if (expectedEndsAtMs > 0L && cur.endsAtMs != expectedEndsAtMs && cur.endsAtMs > now) return
        } else if (expectedEndsAtMs <= 0L) {
            return
        }
        // When user is already viewing Orbit Home, Smartspace handles completion with live card + confirm haptic.
        if (homeVisible) return

        val mode = cur?.mode ?: runCatching { modeName?.let { FocusTimerMode.valueOf(it) } }.getOrNull() ?: FocusTimerMode.COUNTDOWN
        val label = cur?.label?.ifBlank { null } ?: labelExtra?.ifBlank { null }
        val breakMs = cur?.breakDurationMs ?: breakDurationMsExtra.coerceAtLeast(FocusTimerParser.MIN_DURATION_MS)
        postCompletionNotification(mode, label, breakMs)
    }

    fun cancelScheduledAlarm() {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        val pi = PendingIntent.getBroadcast(
            ctx,
            REQ_COMPLETED_ALARM,
            Intent(ctx, FocusTimerReceiver::class.java).apply {
                action = FocusTimerReceiver.ACTION_FOCUS_TIMER_COMPLETED
            },
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
        )
        if (pi != null) {
            runCatching { am.cancel(pi) }
            pi.cancel()
        }
    }

    fun dismissCompletionNotification() {
        val ctx = appContext ?: return
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        runCatching { nm.cancel(NOTIFICATION_ID) }
    }

    private fun scheduleCompletionAlarm(session: FocusTimerSession, delayMs: Long) {
        val ctx = appContext ?: return
        val am = ctx.getSystemService(AlarmManager::class.java) ?: return
        cancelScheduledAlarm()
        val intent = Intent(ctx, FocusTimerReceiver::class.java).apply {
            action = FocusTimerReceiver.ACTION_FOCUS_TIMER_COMPLETED
            putExtra(EXTRA_ENDS_AT_MS, session.endsAtMs)
            putExtra(EXTRA_MODE, session.mode.name)
            putExtra(EXTRA_LABEL, session.label)
            putExtra(EXTRA_BREAK_MS, session.breakDurationMs)
        }
        val pi = PendingIntent.getBroadcast(
            ctx,
            REQ_COMPLETED_ALARM,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val triggerElapsed = SystemClock.elapsedRealtime() + delayMs.coerceAtLeast(1_000L)
        runCatching {
            am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerElapsed, pi)
        }
    }

    private fun postCompletionNotification(mode: FocusTimerMode, label: String?, breakDurationMs: Long) {
        val ctx = appContext ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS)
            != PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        val nm = ctx.getSystemService(NotificationManager::class.java) ?: return
        ensureNotificationChannel(nm)

        val title = when (mode) {
            FocusTimerMode.POMODORO_FOCUS -> if (!label.isNullOrBlank()) "$label complete" else "Pomodoro focus complete"
            FocusTimerMode.POMODORO_BREAK -> "Break complete"
            FocusTimerMode.COUNTDOWN -> if (!label.isNullOrBlank()) "$label timer done" else "Timer finished"
        }
        val breakMin = (breakDurationMs / 60_000L).coerceAtLeast(1L)
        val body = when (mode) {
            FocusTimerMode.POMODORO_FOCUS -> "Great session — ready for a ${breakMin}m break?"
            FocusTimerMode.POMODORO_BREAK -> "Ready to start your next focus block."
            FocusTimerMode.COUNTDOWN -> "Your Orbit Smartspace countdown finished."
        }

        val creatorOpts = PlatformCapabilities.createBalCreatorOptionsBundle()
        val homeIntent = Intent(ctx, LauncherActivity::class.java).apply {
            action = Intent.ACTION_MAIN
            addCategory(Intent.CATEGORY_HOME)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        }
        val contentPi = PendingIntent.getActivity(
            ctx,
            REQ_CONTENT_HOME,
            homeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            creatorOpts
        )
        val nextActionLabel = when (mode) {
            FocusTimerMode.POMODORO_FOCUS -> "${breakMin}m Break"
            FocusTimerMode.POMODORO_BREAK -> "Next Focus"
            FocusTimerMode.COUNTDOWN -> "+5 min"
        }
        val nextActionIntent = Intent(ctx, FocusTimerReceiver::class.java).apply {
            action = if (mode == FocusTimerMode.COUNTDOWN) {
                FocusTimerReceiver.ACTION_FOCUS_TIMER_EXTEND_5M
            } else {
                FocusTimerReceiver.ACTION_FOCUS_TIMER_NEXT_PHASE
            }
        }
        val nextActionPi = PendingIntent.getBroadcast(
            ctx,
            REQ_NEXT_ACTION,
            nextActionIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopPi = PendingIntent.getBroadcast(
            ctx,
            REQ_STOP_ACTION,
            Intent(ctx, FocusTimerReceiver::class.java).apply {
                action = FocusTimerReceiver.ACTION_FOCUS_TIMER_STOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_timer)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setAutoCancel(true)
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_SOUND)
            .setContentIntent(contentPi)
            .addAction(0, nextActionLabel, nextActionPi)
            .addAction(0, "Done", stopPi)
            .build()

        runCatching { nm.notify(NOTIFICATION_ID, notification) }
    }

    private fun ensureNotificationChannel(nm: NotificationManager) {
        if (nm.getNotificationChannel(CHANNEL_ID) != null) return
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Focus & Countdown Timers",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Alerts when your Smartspace Pomodoro or countdown timer finishes"
            enableVibration(true)
        }
        nm.createNotificationChannel(channel)
    }

    fun execute(command: TimerSlashCommand, nowMs: Long = System.currentTimeMillis()): String = when (command) {
        is TimerSlashCommand.StartCountdown -> {
            startCountdown(command.durationMs, command.label, nowMs)
            val dur = FocusTimerParser.formatDurationCompact(command.durationMs)
            if (command.label.isNotBlank()) "Timer set: $dur (${command.label})" else "Timer set: $dur"
        }
        is TimerSlashCommand.StartPomodoro -> {
            startPomodoro(command.focusMs, command.breakMs, command.label, nowMs)
            val f = FocusTimerParser.formatDurationCompact(command.focusMs)
            val b = FocusTimerParser.formatDurationCompact(command.breakMs)
            if (command.label.isNotBlank()) "Pomodoro started: $f / $b (${command.label})" else "Pomodoro started: $f / $b"
        }
        is TimerSlashCommand.Extend -> {
            if (store.focusTimer.value == null) {
                startCountdown(command.deltaMs, "", nowMs)
                "Timer set: ${FocusTimerParser.formatDurationCompact(command.deltaMs)}"
            } else {
                extendBy(command.deltaMs, nowMs)
                "Extended timer by ${FocusTimerParser.formatDurationCompact(command.deltaMs)}"
            }
        }
        TimerSlashCommand.StartBreak -> {
            val cur = store.focusTimer.value
            if (cur != null && cur.mode == FocusTimerMode.POMODORO_FOCUS) {
                startNextPomodoroPhase(nowMs)
            } else {
                startCountdown(FocusTimerParser.DEFAULT_POMO_BREAK_MS, "Break", nowMs)
            }
            "Break timer started"
        }
        TimerSlashCommand.TogglePause -> {
            val cur = store.focusTimer.value
            when {
                cur == null -> "No active timer"
                cur.isCompleted(nowMs) -> "Timer already finished"
                else -> {
                    val willResume = cur.isPaused
                    togglePause(nowMs)
                    if (willResume) "Timer resumed" else "Timer paused"
                }
            }
        }
        TimerSlashCommand.Stop -> {
            stop()
            "Timer stopped"
        }
    }

    companion object {
        const val CHANNEL_ID = "orbit_focus_timer_alerts"
        const val NOTIFICATION_ID = 4901
        private const val REQ_COMPLETED_ALARM = 4910
        private const val REQ_CONTENT_HOME = 4911
        private const val REQ_NEXT_ACTION = 4912
        private const val REQ_STOP_ACTION = 4913

        const val EXTRA_ENDS_AT_MS = "extra_focus_ends_at_ms"
        const val EXTRA_MODE = "extra_focus_mode"
        const val EXTRA_LABEL = "extra_focus_label"
        const val EXTRA_BREAK_MS = "extra_focus_break_ms"
    }
}
