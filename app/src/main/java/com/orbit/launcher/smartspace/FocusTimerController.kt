package com.orbit.launcher.smartspace

import com.orbit.launcher.core.FocusTimerMode
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.OrbitStore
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

    private val DURATION_TOKEN_REGEX = Regex("""^(\d{1,3})\s*(h|hr|hrs|hour|hours|m|min|mins|minute|minutes|s|sec|secs|second|seconds)$""", RegexOption.IGNORE_CASE)
    private val BARE_NUMBER_REGEX = Regex("""^(\d{1,3})$""")
    private val POMO_SPLIT_REGEX = Regex("""^(\d{1,3})\s*/\s*(\d{1,2})$""")
    private val EXTEND_REGEX = Regex("""^\+(\d{1,3})\s*(h|m|min|mins|s|sec)?$""", RegexOption.IGNORE_CASE)

    fun parseSlashCommand(rawQuery: String): TimerSlashCommand? {
        val trimmed = rawQuery.trim()
        if (!trimmed.startsWith("/")) return null
        val body = trimmed.removePrefix("/").trim()
        if (body.isEmpty()) return null

        val parts = body.split(Regex("""\s+"""))
        val head = parts.first().lowercase(Locale.US)
        val args = parts.drop(1)

        return when (head) {
            "timer", "t", "countdown" -> parseTimerArgs(args)
            "pomo", "pomodoro" -> parsePomodoroArgs(args)
            else -> null
        }
    }

    private fun parseTimerArgs(args: List<String>): TimerSlashCommand {
        if (args.isEmpty()) {
            return TimerSlashCommand.StartCountdown(DEFAULT_TIMER_MS, "")
        }
        val first = args.first().lowercase(Locale.US)
        when (first) {
            "stop", "cancel", "end", "clear", "off" -> return TimerSlashCommand.Stop
            "pause", "resume", "toggle" -> return TimerSlashCommand.TogglePause
            "break" -> return TimerSlashCommand.StartBreak
        }
        EXTEND_REGEX.matchEntire(first)?.let { m ->
            val value = m.groupValues[1].toLongOrNull() ?: 5L
            val unit = m.groupValues[2].lowercase(Locale.US)
            val ms = when {
                unit.startsWith("h") -> value * 3_600_000L
                unit.startsWith("s") -> value * 1_000L
                else -> value * 60_000L
            }.coerceIn(MIN_DURATION_MS, 4L * 3_600_000L)
            return TimerSlashCommand.Extend(ms)
        }

        var totalMs = 0L
        var consumed = 0
        for (i in args.indices) {
            val token = args[i]
            val durMatch = DURATION_TOKEN_REGEX.matchEntire(token)
            if (durMatch != null) {
                val value = durMatch.groupValues[1].toLongOrNull() ?: 0L
                val unit = durMatch.groupValues[2].lowercase(Locale.US)
                totalMs += when {
                    unit.startsWith("h") -> value * 3_600_000L
                    unit.startsWith("s") -> value * 1_000L
                    else -> value * 60_000L
                }
                consumed = i + 1
                continue
            }
            if (i == 0) {
                val bare = BARE_NUMBER_REGEX.matchEntire(token)?.groupValues?.get(1)?.toLongOrNull()
                if (bare != null && bare > 0L) {
                    totalMs = bare * 60_000L
                    consumed = 1
                    continue
                }
            }
            break
        }

        val clamped = (if (totalMs > 0L) totalMs else DEFAULT_TIMER_MS).coerceIn(MIN_DURATION_MS, MAX_DURATION_MS)
        val label = args.drop(consumed).joinToString(" ").trim().take(36)
        return TimerSlashCommand.StartCountdown(clamped, label)
    }

    private fun parsePomodoroArgs(args: List<String>): TimerSlashCommand {
        if (args.isEmpty()) {
            return TimerSlashCommand.StartPomodoro(DEFAULT_POMO_FOCUS_MS, DEFAULT_POMO_BREAK_MS, "")
        }
        val first = args.first().lowercase(Locale.US)
        when (first) {
            "stop", "cancel", "end", "clear", "off" -> return TimerSlashCommand.Stop
            "pause", "resume", "toggle" -> return TimerSlashCommand.TogglePause
            "break" -> return TimerSlashCommand.StartBreak
        }
        POMO_SPLIT_REGEX.matchEntire(first)?.let { m ->
            val focusMin = (m.groupValues[1].toLongOrNull() ?: 25L).coerceIn(5L, 180L)
            val breakMin = (m.groupValues[2].toLongOrNull() ?: 5L).coerceIn(1L, 60L)
            val label = args.drop(1).joinToString(" ").trim().take(36)
            return TimerSlashCommand.StartPomodoro(focusMin * 60_000L, breakMin * 60_000L, label)
        }
        val customFocusMin = DURATION_TOKEN_REGEX.matchEntire(first)?.let { m ->
            val value = m.groupValues[1].toLongOrNull() ?: 25L
            val unit = m.groupValues[2].lowercase(Locale.US)
            if (unit.startsWith("h")) value * 60L else value
        } ?: BARE_NUMBER_REGEX.matchEntire(first)?.groupValues?.get(1)?.toLongOrNull()

        return if (customFocusMin != null && customFocusMin > 0L) {
            val focusMs = (customFocusMin.coerceIn(5L, 180L)) * 60_000L
            val label = args.drop(1).joinToString(" ").trim().take(36)
            TimerSlashCommand.StartPomodoro(focusMs, DEFAULT_POMO_BREAK_MS, label)
        } else {
            val label = args.joinToString(" ").trim().take(36)
            TimerSlashCommand.StartPomodoro(DEFAULT_POMO_FOCUS_MS, DEFAULT_POMO_BREAK_MS, label)
        }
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
 * Zero background polling or foreground services: remaining time is derived strictly
 * from wall-clock timestamps when Home or Feed is visibly resumed.
 */
class FocusTimerController(
    private val store: OrbitStore
) {
    val session: StateFlow<FocusTimerSession?> = store.focusTimer

    fun startCountdown(
        durationMs: Long,
        label: String = "",
        nowMs: Long = System.currentTimeMillis()
    ) {
        val clamped = durationMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, FocusTimerParser.MAX_DURATION_MS)
        store.setFocusTimer(
            FocusTimerSession(
                mode = FocusTimerMode.COUNTDOWN,
                label = label.trim().take(36),
                durationMs = clamped,
                endsAtMs = nowMs + clamped,
                pausedRemainingMs = 0L,
                isPaused = false
            )
        )
    }

    fun startPomodoro(
        focusMs: Long = FocusTimerParser.DEFAULT_POMO_FOCUS_MS,
        breakMs: Long = FocusTimerParser.DEFAULT_POMO_BREAK_MS,
        label: String = "",
        nowMs: Long = System.currentTimeMillis()
    ) {
        val clampedFocus = focusMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, FocusTimerParser.MAX_DURATION_MS)
        val clampedBreak = breakMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, 2L * 3_600_000L)
        store.setFocusTimer(
            FocusTimerSession(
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
        )
    }

    fun startNextPomodoroPhase(nowMs: Long = System.currentTimeMillis()) {
        val current = store.focusTimer.value
        if (current == null) {
            startPomodoro(nowMs = nowMs)
            return
        }
        when (current.mode) {
            FocusTimerMode.POMODORO_FOCUS -> {
                val breakDur = current.breakDurationMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, 2L * 3_600_000L)
                store.setFocusTimer(
                    current.copy(
                        mode = FocusTimerMode.POMODORO_BREAK,
                        durationMs = breakDur,
                        endsAtMs = nowMs + breakDur,
                        pausedRemainingMs = 0L,
                        isPaused = false,
                        completedPomodoros = current.completedPomodoros + 1
                    )
                )
            }
            FocusTimerMode.POMODORO_BREAK -> {
                val focusDur = current.focusDurationMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, FocusTimerParser.MAX_DURATION_MS)
                store.setFocusTimer(
                    current.copy(
                        mode = FocusTimerMode.POMODORO_FOCUS,
                        durationMs = focusDur,
                        endsAtMs = nowMs + focusDur,
                        pausedRemainingMs = 0L,
                        isPaused = false
                    )
                )
            }
            FocusTimerMode.COUNTDOWN -> {
                val dur = current.durationMs.coerceIn(FocusTimerParser.MIN_DURATION_MS, FocusTimerParser.MAX_DURATION_MS)
                store.setFocusTimer(
                    current.copy(
                        endsAtMs = nowMs + dur,
                        pausedRemainingMs = 0L,
                        isPaused = false
                    )
                )
            }
        }
    }

    fun togglePause(nowMs: Long = System.currentTimeMillis()) {
        val current = store.focusTimer.value ?: return
        if (current.isCompleted(nowMs)) return
        if (current.isPaused) {
            val rem = current.pausedRemainingMs.coerceAtLeast(1_000L)
            store.setFocusTimer(
                current.copy(
                    endsAtMs = nowMs + rem,
                    pausedRemainingMs = 0L,
                    isPaused = false
                )
            )
        } else {
            val rem = current.remainingMs(nowMs).coerceAtLeast(1_000L)
            store.setFocusTimer(
                current.copy(
                    pausedRemainingMs = rem,
                    isPaused = true
                )
            )
        }
    }

    fun extendBy(deltaMs: Long = 5L * 60L * 1000L, nowMs: Long = System.currentTimeMillis()) {
        val current = store.focusTimer.value ?: return
        val add = deltaMs.coerceAtLeast(10_000L)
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
            store.setFocusTimer(
                current.copy(
                    durationMs = maxOf(current.durationMs, nextRem),
                    endsAtMs = nowMs + nextRem,
                    isPaused = false
                )
            )
        }
    }

    fun stop() {
        store.setFocusTimer(null)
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
            if (cur == null) {
                "No active timer"
            } else {
                val willResume = cur.isPaused
                togglePause(nowMs)
                if (willResume) "Timer resumed" else "Timer paused"
            }
        }
        TimerSlashCommand.Stop -> {
            stop()
            "Timer stopped"
        }
    }
}
