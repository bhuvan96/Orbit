package com.orbit.launcher.core

import com.orbit.launcher.smartspace.CalendarEventItem
import java.util.Calendar
import java.util.TimeZone

/**
 * Snapshot of currently active zero-polling Context Modes derived strictly from signals
 * Orbit already observes (Bluetooth/audio route, Calendar meetings, and on-screen time-of-day).
 */
data class ActiveContextModes(
    val audioCommuteActive: Boolean = false,
    val meetingWorkActive: Boolean = false,
    val windDownActive: Boolean = false,
    val effectiveFocusMode: FocusMode = FocusMode.ALL,
    val effectiveAutoMonochrome: Boolean = false,
    val preferAudioDock: Boolean = false,
    val strictMindfulPause: Boolean = false,
    val statusBadge: String? = null
)

/**
 * Pure Kotlin, zero-battery event-driven context mode resolver.
 * Each mode is gated behind its own individual opt-in toggle in [OrbitPrefs].
 */
object ContextModeEngine {

    private const val ALL_DAY_THRESHOLD_MS = 20L * 60L * 60L * 1000L

    fun isHourInWindow(hour24: Int, startHour: Int, endHour: Int): Boolean {
        val h = hour24.coerceIn(0, 23)
        val start = startHour.coerceIn(0, 23)
        val end = endHour.coerceIn(0, 23)
        if (start == end) return false
        return if (start < end) {
            h in start until end
        } else {
            // Overnight window e.g. 22..6
            h >= start || h < end
        }
    }

    fun evaluate(
        prefs: OrbitPrefs,
        nowMs: Long,
        audioConnected: Boolean,
        calendarEvents: List<CalendarEventItem>,
        timeZone: TimeZone = TimeZone.getDefault()
    ): ActiveContextModes {
        val audioActive = prefs.contextAudioModeEnabled && audioConnected
        val meetingActive = prefs.contextMeetingModeEnabled && calendarEvents.any { ev ->
            val durationMs = ev.endMs - ev.startMs
            durationMs in 1L until ALL_DAY_THRESHOLD_MS && nowMs in ev.startMs..ev.endMs
        }
        val cal = Calendar.getInstance(timeZone).apply { timeInMillis = nowMs }
        val hour = cal.get(Calendar.HOUR_OF_DAY)
        val windDownActive = prefs.contextWindDownEnabled &&
            isHourInWindow(hour, prefs.windDownStartHour, prefs.windDownEndHour)

        // Manual Focus Mode always takes precedence if the user already chose a non-ALL mode
        val effectiveFocus = when {
            prefs.focusMode != FocusMode.ALL -> prefs.focusMode
            meetingActive -> FocusMode.WORK
            windDownActive -> FocusMode.EVENING
            else -> FocusMode.ALL
        }

        val badge = when {
            meetingActive -> "In Meeting"
            windDownActive -> "Wind-Down"
            audioActive -> "Audio Mode"
            else -> null
        }

        return ActiveContextModes(
            audioCommuteActive = audioActive,
            meetingWorkActive = meetingActive,
            windDownActive = windDownActive,
            effectiveFocusMode = effectiveFocus,
            effectiveAutoMonochrome = prefs.autoMonochrome || windDownActive,
            preferAudioDock = prefs.smartAudioDockEnabled || audioActive,
            strictMindfulPause = windDownActive,
            statusBadge = badge
        )
    }

    fun nextWindDownBoundaryMs(
        prefs: OrbitPrefs,
        nowMs: Long,
        timeZone: TimeZone = TimeZone.getDefault()
    ): Long? {
        if (!prefs.contextWindDownEnabled) return null
        val start = prefs.windDownStartHour.coerceIn(0, 23)
        val end = prefs.windDownEndHour.coerceIn(0, 23)
        if (start == end) return null

        fun nextOccurrenceOfHour(targetHour: Int): Long {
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
            return cal.timeInMillis
        }

        return minOf(nextOccurrenceOfHour(start), nextOccurrenceOfHour(end))
    }
}
