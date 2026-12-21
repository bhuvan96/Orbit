package com.orbit.launcher.widgets

import com.orbit.launcher.core.FocusMode
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Calendar
import java.util.Locale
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
    val role: SmartWidgetRole,
    val packageName: String = ""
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

    private val CALENDAR_TOKENS = setOf(
        "calendar", "agenda", "caldav", "acalendar", "businesscalendar", "fantastical", "event", "events", "schedule"
    )
    private val WEATHER_TOKENS = setOf(
        "weather", "forecast", "breezy", "breezyweather", "overdrop", "carrot", "accuweather", "metoffice", "rain", "radar"
    )
    private val CLOCK_TOKENS = setOf(
        "clock", "alarm", "alarms", "timer", "stopwatch", "deskclock", "worldclock"
    )
    private val MEDIA_TOKENS = setOf(
        "music", "spotify", "youtube", "podcast", "podcasts", "audio", "radio", "soundcloud", "audible",
        "tidal", "applemusic", "pocketcasts", "antennapod", "player", "media"
    )
    private val PRODUCTIVITY_TOKENS = setOf(
        "keep", "note", "notes", "task", "tasks", "todo", "ticktick", "todoist", "notion", "obsidian",
        "gmail", "mail", "outlook", "slack", "teams", "docs", "drive", "sheets", "habit", "habits", "reminder", "reminders"
    )
    private val FITNESS_TOKENS = setOf(
        "fit", "fitness", "health", "step", "steps", "garmin", "strava", "whoop", "oura", "samsunghealth",
        "workout", "workouts", "run", "running", "sleep"
    )

    private val CAMEL_BOUNDARY_REGEX = Regex("""(?<=[a-z])(?=[A-Z])|(?<=[A-Z])(?=[A-Z][a-z])""")
    private val NON_ALNUM_REGEX = Regex("""[^a-z0-9]+""")

    private fun tokenize(vararg inputs: String): Set<String> {
        val out = HashSet<String>(16)
        for (input in inputs) {
            if (input.isBlank()) continue
            val splitCamel = CAMEL_BOUNDARY_REGEX.replace(input, " ")
            for (part in NON_ALNUM_REGEX.split(splitCamel.lowercase(Locale.US))) {
                if (part.isNotEmpty()) out += part
            }
        }
        return out
    }

    fun classifyRole(
        packageName: String,
        appName: String,
        widgetLabel: String,
        appCategory: Int = -1
    ): SmartWidgetRole {
        val tokens = tokenize(packageName, appName, widgetLabel)
        return when {
            tokens.any { it in CALENDAR_TOKENS } -> SmartWidgetRole.CALENDAR
            tokens.any { it in WEATHER_TOKENS } -> SmartWidgetRole.WEATHER
            appCategory == WidgetCategoryClassifier.APP_CAT_AUDIO ||
                appCategory == WidgetCategoryClassifier.APP_CAT_VIDEO ||
                tokens.any { it in MEDIA_TOKENS } -> SmartWidgetRole.MEDIA
            tokens.any { it in FITNESS_TOKENS } -> SmartWidgetRole.FITNESS
            appCategory == WidgetCategoryClassifier.APP_CAT_PRODUCTIVITY ||
                tokens.any { it in PRODUCTIVITY_TOKENS } -> SmartWidgetRole.PRODUCTIVITY
            tokens.any { it in CLOCK_TOKENS } -> SmartWidgetRole.CLOCK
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
        val inCooldown = manualOverride != null &&
            (signals.nowMs - manualOverride.pinnedAtMs) in 0L until MANUAL_OVERRIDE_COOLDOWN_MS
        val suppressed = if (inCooldown) manualOverride!!.suppressedUrgentKeys else emptySet()

        var bestIdx = -1
        var bestScore = Int.MIN_VALUE
        var bestUrgent = false
        var bestTriggerKey: String? = null
        var bestReason = ""
        var currentScore = Int.MIN_VALUE

        widgets.forEachIndexed { idx, descriptor ->
            val scored = scoreRole(descriptor, hour, signals)
            if (idx == safeCur) {
                currentScore = scored.score
            }
            // During 30-minute manual swipe cooldown, only brand-new (non-suppressed) urgent triggers may win
            if (inCooldown) {
                val triggerKey = scored.urgentTriggerKey
                val isNewUrgent = scored.isUrgent && triggerKey != null && triggerKey !in suppressed
                if (!isNewUrgent) return@forEachIndexed
            }
            if (scored.score > bestScore) {
                bestScore = scored.score
                bestIdx = idx
                bestUrgent = scored.isUrgent
                bestTriggerKey = scored.urgentTriggerKey
                bestReason = scored.reason
            }
        }

        if (bestIdx < 0 || bestIdx == safeCur) return null
        if (bestScore <= currentScore) return null
        if (!bestUrgent && (bestScore - currentScore) < MIN_SWITCH_MARGIN) return null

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
        descriptor: SmartStackWidgetDescriptor,
        hourOfDay: Int,
        signals: SmartStackContextSignals
    ): RoleScore {
        val role = descriptor.role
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
            val playingPkg = signals.mediaPlayingPackage
            val isPlaying = !playingPkg.isNullOrBlank()
            val matchesActivePlayer = isPlaying &&
                descriptor.packageName.isNotEmpty() &&
                descriptor.packageName == playingPkg
            return RoleScore(
                score = when {
                    matchesActivePlayer -> 114
                    isPlaying -> 110
                    else -> 102
                },
                isUrgent = true,
                urgentTriggerKey = signals.urgentTriggerKeyFor(SmartWidgetRole.MEDIA),
                reason = if (isPlaying) "Media playing" else "Audio connected"
            )
        }

        // Tier 2: Non-overlapping time-of-day, weather & focus mode relevance
        val isMorning = hourOfDay in 5..9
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
    @Serializable
    private data class PersistedOverride(
        val stackId: String,
        val pinnedAtMs: Long,
        val suppressedUrgentKeys: Set<String> = emptySet()
    )

    private val overrides = ConcurrentHashMap<String, StackManualOverride>()
    private val json = Json { ignoreUnknownKeys = true }

    fun recordManualSwipe(
        stackId: String,
        signals: SmartStackContextSignals,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val activeUrgent = LinkedHashSet<String>(2)
        signals.urgentTriggerKeyFor(SmartWidgetRole.CALENDAR)?.let { activeUrgent += it }
        signals.urgentTriggerKeyFor(SmartWidgetRole.MEDIA)?.let { activeUrgent += it }
        overrides[stackId] = StackManualOverride(
            pinnedAtMs = nowMs,
            suppressedUrgentKeys = activeUrgent
        )
    }

    fun clearOverride(stackId: String) {
        overrides.remove(stackId)
    }

    fun pruneRetaining(activeStackIds: Set<String>) {
        overrides.keys.removeIf { it !in activeStackIds }
    }

    fun getOverride(stackId: String, nowMs: Long = System.currentTimeMillis()): StackManualOverride? {
        val current = overrides[stackId] ?: return null
        if (nowMs - current.pinnedAtMs >= SmartWidgetStackEngine.MANUAL_OVERRIDE_COOLDOWN_MS) {
            overrides.remove(stackId, current)
            return null
        }
        return current
    }

    fun activeOverrideSignature(
        stackIds: Collection<String>,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val active = ArrayList<String>(stackIds.size)
        for (id in stackIds) {
            val ov = getOverride(id, nowMs) ?: continue
            active += "$id=${ov.pinnedAtMs}"
        }
        if (active.isEmpty()) return ""
        active.sort()
        return active.joinToString(",")
    }

    fun nextOverrideExpiryDelayMs(
        stackIds: Collection<String>,
        nowMs: Long = System.currentTimeMillis()
    ): Long? {
        var minDelay: Long? = null
        for (id in stackIds) {
            val ov = getOverride(id, nowMs) ?: continue
            val remaining = (ov.pinnedAtMs + SmartWidgetStackEngine.MANUAL_OVERRIDE_COOLDOWN_MS - nowMs)
                .coerceAtLeast(1L)
            if (minDelay == null || remaining < minDelay) {
                minDelay = remaining
            }
        }
        return minDelay
    }

    fun serialize(nowMs: Long = System.currentTimeMillis()): String {
        val active = overrides.entries
            .asSequence()
            .filter { nowMs - it.value.pinnedAtMs < SmartWidgetStackEngine.MANUAL_OVERRIDE_COOLDOWN_MS }
            .sortedBy { it.key }
            .map { (id, ov) ->
                PersistedOverride(
                    stackId = id,
                    pinnedAtMs = ov.pinnedAtMs,
                    suppressedUrgentKeys = ov.suppressedUrgentKeys
                )
            }
            .toList()
        if (active.isEmpty()) return ""
        return runCatching { json.encodeToString(active) }.getOrDefault("")
    }

    fun restore(serialized: String?, nowMs: Long = System.currentTimeMillis()) {
        overrides.clear()
        if (serialized.isNullOrBlank()) return
        val decoded = runCatching {
            json.decodeFromString<List<PersistedOverride>>(serialized)
        }.getOrNull() ?: return
        for (entry in decoded) {
            if (entry.stackId.isBlank()) continue
            if (nowMs - entry.pinnedAtMs >= SmartWidgetStackEngine.MANUAL_OVERRIDE_COOLDOWN_MS) continue
            if (entry.pinnedAtMs > nowMs + 60_000L) continue
            overrides[entry.stackId] = StackManualOverride(
                pinnedAtMs = entry.pinnedAtMs,
                suppressedUrgentKeys = entry.suppressedUrgentKeys
            )
        }
    }
}
