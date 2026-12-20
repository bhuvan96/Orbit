package com.orbit.launcher.widgets

import com.orbit.launcher.core.FocusMode
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * Semantic role of a widget inside a multi-widget Smart Stack, used for deterministic,
 * zero-network context-aware auto-rotation.
 */
enum class SmartWidgetRole {
    CALENDAR,
    MEDIA,
    WEATHER,
    CLOCK,
    PRODUCTIVITY,
    FITNESS,
    ESSENTIALS
}

data class SmartStackWidgetDescriptor(
    val appWidgetId: Int,
    val role: SmartWidgetRole
)

data class SmartStackContextSignals(
    val nowMs: Long = System.currentTimeMillis(),
    val imminentOrActiveMeetingId: Long? = null,
    val mediaPlayingPackage: String? = null,
    val bluetoothAudioConnected: Boolean = false,
    val hasRainOrWeatherAlert: Boolean = false,
    val focusMode: FocusMode = FocusMode.ALL,
    val timeZone: TimeZone = TimeZone.getDefault()
) {
    val hasUrgentMeeting: Boolean get() = imminentOrActiveMeetingId != null
    val hasUrgentAudio: Boolean get() = !mediaPlayingPackage.isNullOrBlank() || bluetoothAudioConnected

    fun urgentTriggerKeyFor(role: SmartWidgetRole): String? = when (role) {
        SmartWidgetRole.CALENDAR -> imminentOrActiveMeetingId?.let { "meeting:$it" }
        SmartWidgetRole.MEDIA -> when {
            !mediaPlayingPackage.isNullOrBlank() -> "media:$mediaPlayingPackage"
            bluetoothAudioConnected -> "audio:bt"
            else -> null
        }
        else -> null
    }
}

data class SmartStackDecision(
    val targetIndex: Int,
    val isUrgent: Boolean,
    val urgentTriggerKey: String?,
    val reason: String
)

data class StackManualOverride(
    val pinnedIndex: Int,
    val pinnedAtMs: Long,
    val suppressedUrgentKeys: Set<String> = emptySet()
)

/**
 * Pure JVM-testable scoring and hysteresis engine for Auto-Rotating Smart Widget Stacks.
 */
object SmartWidgetStackEngine {

    const val MANUAL_OVERRIDE_COOLDOWN_MS = 30L * 60L * 1000L
    const val MEETING_PRE_LEAD_MS = 30L * 60L * 1000L
    private const val MIN_SWITCH_MARGIN = 15

    private val CALENDAR_TOKENS = listOf(
        "calendar", "agenda", "caldav", "acalendar", "businesscalendar", "fantastical", "event"
    )
    private val WEATHER_TOKENS = listOf(
        "weather", "forecast", "breezy", "overdrop", "carrot", "accuweather", "metoffice", "rain"
    )
    private val CLOCK_TOKENS = listOf(
        "clock", "alarm", "timer", "stopwatch", "deskclock", "worldclock"
    )
    private val MEDIA_TOKENS = listOf(
        "music", "spotify", "youtube", "podcast", "audio", "radio", "soundcloud", "audible",
        "tidal", "applemusic", "pocketcasts", "antenna", "player", "media"
    )
    private val PRODUCTIVITY_TOKENS = listOf(
        "keep", "note", "task", "todo", "ticktick", "todoist", "notion", "obsidian", "gmail",
        "mail", "outlook", "slack", "teams", "docs", "drive", "sheets", "habit", "reminder"
    )
    private val FITNESS_TOKENS = listOf(
        "fit", "fitness", "health", "step", "garmin", "strava", "whoop", "oura", "samsunghealth",
        "workout", "run", "sleep"
    )

    fun classifyRole(
        packageName: String,
        appName: String,
        widgetLabel: String,
        appCategory: Int = -1
    ): SmartWidgetRole {
        val hay = "${packageName.lowercase()} ${appName.lowercase()} ${widgetLabel.lowercase()}"
        return when {
            CALENDAR_TOKENS.any { it in hay } -> SmartWidgetRole.CALENDAR
            WEATHER_TOKENS.any { it in hay } -> SmartWidgetRole.WEATHER
            appCategory == WidgetCategoryClassifier.APP_CAT_AUDIO ||
                appCategory == WidgetCategoryClassifier.APP_CAT_VIDEO ||
                MEDIA_TOKENS.any { it in hay } -> SmartWidgetRole.MEDIA
            FITNESS_TOKENS.any { it in hay } -> SmartWidgetRole.FITNESS
            appCategory == WidgetCategoryClassifier.APP_CAT_PRODUCTIVITY ||
                PRODUCTIVITY_TOKENS.any { it in hay } -> SmartWidgetRole.PRODUCTIVITY
            CLOCK_TOKENS.any { it in hay } -> SmartWidgetRole.CLOCK
            else -> SmartWidgetRole.ESSENTIALS
        }
    }

    fun evaluateStack(
        widgets: List<SmartStackWidgetDescriptor>,
        currentIndex: Int,
        smartRotateEnabled: Boolean,
        signals: SmartStackContextSignals,
        manualOverride: StackManualOverride? = null
    ): SmartStackDecision? {
        if (!smartRotateEnabled || widgets.size < 2) return null
        val safeCur = currentIndex.coerceIn(0, widgets.lastIndex)

        val cal = Calendar.getInstance(signals.timeZone).apply { timeInMillis = signals.nowMs }
        val hour = cal.get(Calendar.HOUR_OF_DAY)

        var bestIdx = safeCur
        var bestScore = Int.MIN_VALUE
        var bestUrgent = false
        var bestTriggerKey: String? = null
        var bestReason = ""
        var currentScore = Int.MIN_VALUE

        widgets.forEachIndexed { idx, descriptor ->
            val scored = scoreRole(descriptor.role, hour, signals)
            if (idx == safeCur) {
                currentScore = scored.score
            }
            if (scored.score > bestScore) {
                bestScore = scored.score
                bestIdx = idx
                bestUrgent = scored.isUrgent
                bestTriggerKey = scored.urgentTriggerKey
                bestReason = scored.reason
            }
        }

        if (bestIdx == safeCur) return null
        if (!bestUrgent && (bestScore - currentScore) < MIN_SWITCH_MARGIN) return null

        // Respect 30-minute manual swipe lock unless a NEW urgent trigger has arrived
        if (manualOverride != null) {
            val elapsed = signals.nowMs - manualOverride.pinnedAtMs
            val inCooldown = elapsed in 0L until MANUAL_OVERRIDE_COOLDOWN_MS
            if (inCooldown) {
                val triggerKey = bestTriggerKey
                val isNewUrgentTrigger = bestUrgent &&
                    triggerKey != null &&
                    triggerKey !in manualOverride.suppressedUrgentKeys
                if (!isNewUrgentTrigger) {
                    return null
                }
            }
        }

        return SmartStackDecision(
            targetIndex = bestIdx,
            isUrgent = bestUrgent,
            urgentTriggerKey = bestTriggerKey,
            reason = bestReason
        )
    }

    private data class RoleScore(
        val score: Int,
        val isUrgent: Boolean,
        val urgentTriggerKey: String?,
        val reason: String
    )

    private fun scoreRole(
        role: SmartWidgetRole,
        hourOfDay: Int,
        signals: SmartStackContextSignals
    ): RoleScore {
        // Tier 1: Urgent live triggers (override 30m manual lock when newly triggered)
        if (role == SmartWidgetRole.CALENDAR && signals.hasUrgentMeeting) {
            return RoleScore(
                score = 120,
                isUrgent = true,
                urgentTriggerKey = signals.urgentTriggerKeyFor(SmartWidgetRole.CALENDAR),
                reason = "Upcoming meeting"
            )
        }
        if (role == SmartWidgetRole.MEDIA && signals.hasUrgentAudio) {
            val isPlaying = !signals.mediaPlayingPackage.isNullOrBlank()
            return RoleScore(
                score = if (isPlaying) 110 else 102,
                isUrgent = true,
                urgentTriggerKey = signals.urgentTriggerKeyFor(SmartWidgetRole.MEDIA),
                reason = if (isPlaying) "Media playing" else "Audio connected"
            )
        }

        // Tier 2: Contextual time-of-day, weather & focus mode relevance
        val isMorning = hourOfDay in 5..10
        val isWorkday = hourOfDay in 10..17
        val isEvening = hourOfDay in 18..23
        val isLateNight = hourOfDay in 0..4

        val base = when (role) {
            SmartWidgetRole.WEATHER -> when {
                isMorning && signals.hasRainOrWeatherAlert -> 82
                isMorning -> 74
                signals.hasRainOrWeatherAlert -> 68
                else -> 36
            }
            SmartWidgetRole.CALENDAR -> when {
                signals.focusMode == FocusMode.WORK -> 78
                isWorkday -> 68
                isMorning -> 62
                else -> 32
            }
            SmartWidgetRole.PRODUCTIVITY -> when {
                signals.focusMode == FocusMode.WORK -> 80
                isWorkday -> 72
                else -> 34
            }
            SmartWidgetRole.FITNESS -> when {
                isEvening -> 70
                isMorning -> 54
                else -> 38
            }
            SmartWidgetRole.MEDIA -> when {
                isEvening || signals.focusMode == FocusMode.EVENING -> 64
                signals.focusMode == FocusMode.PERSONAL -> 56
                else -> 34
            }
            SmartWidgetRole.CLOCK -> when {
                isLateNight -> 70
                isMorning -> 52
                else -> 30
            }
            SmartWidgetRole.ESSENTIALS -> 30
        }

        val reason = when {
            role == SmartWidgetRole.WEATHER && isMorning -> "Morning forecast"
            role == SmartWidgetRole.WEATHER && signals.hasRainOrWeatherAlert -> "Rain alert"
            role == SmartWidgetRole.PRODUCTIVITY && (isWorkday || signals.focusMode == FocusMode.WORK) -> "Work focus"
            role == SmartWidgetRole.CALENDAR && (isWorkday || signals.focusMode == FocusMode.WORK) -> "Day agenda"
            role == SmartWidgetRole.FITNESS && isEvening -> "Evening activity"
            role == SmartWidgetRole.MEDIA && isEvening -> "Evening media"
            else -> "Smart context"
        }

        return RoleScore(score = base, isUrgent = false, urgentTriggerKey = null, reason = reason)
    }
}

/**
 * In-memory coordinator tracking per-stack 30-minute manual swipe locks so auto-rotation never
 * fights the user while still honoring brand-new urgent triggers.
 */
class SmartStackOverrideTracker {
    private val overrides = ConcurrentHashMap<String, StackManualOverride>()

    fun recordManualSwipe(
        stackId: String,
        pinnedIndex: Int,
        signals: SmartStackContextSignals,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val activeUrgent = LinkedHashSet<String>(2)
        signals.urgentTriggerKeyFor(SmartWidgetRole.CALENDAR)?.let { activeUrgent += it }
        signals.urgentTriggerKeyFor(SmartWidgetRole.MEDIA)?.let { activeUrgent += it }
        overrides[stackId] = StackManualOverride(
            pinnedIndex = pinnedIndex,
            pinnedAtMs = nowMs,
            suppressedUrgentKeys = activeUrgent
        )
    }

    fun clearOverride(stackId: String) {
        overrides.remove(stackId)
    }

    fun getOverride(stackId: String, nowMs: Long = System.currentTimeMillis()): StackManualOverride? {
        val current = overrides[stackId] ?: return null
        if (nowMs - current.pinnedAtMs >= SmartWidgetStackEngine.MANUAL_OVERRIDE_COOLDOWN_MS) {
            overrides.remove(stackId, current)
            return null
        }
        return current
    }
}
