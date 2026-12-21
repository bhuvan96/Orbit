package com.orbit.launcher.smartspace

import com.orbit.launcher.core.CachedWeatherSnapshot
import com.orbit.launcher.core.OrbitPrefs
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone
import kotlin.math.roundToInt

enum class DepartureTriggerReason {
    MORNING_UNPLUG,
    EVENT_DEPARTURE
}

data class DepartureBrief(
    val triggerId: String,
    val reason: DepartureTriggerReason,
    val headline: String,
    val summaryLine: String,
    val phoneBatteryPct: Int?,
    val accessoryBatteries: List<Pair<String, Int>>,
    val weatherLabel: String?,
    val hasWeatherAlert: Boolean,
    val nextEventId: Long?,
    val nextEventTitle: String?,
    val nextEventLocation: String?,
    val nextEventStartMs: Long?,
    val nextEventRelativeLabel: String?,
    val expiresAtMs: Long
)

/**
 * Pure Kotlin, zero-polling synthesizer for the "Before You Leave" Departure Card.
 * Triggers strictly on morning charger unplug (5:00–11:59 local time for 30m) or
 * within 15 minutes before a calendar event with a physical street/venue location.
 */
object DepartureCardEngine {

    const val EVENT_DEPARTURE_LEAD_MS = 15L * 60L * 1000L
    const val UNPLUG_CARD_TTL_MS = 30L * 60L * 1000L
    const val MORNING_START_HOUR = 5
    const val MORNING_END_HOUR = 11
    private const val MORNING_EVENT_LOOKAHEAD_MS = 3L * 60L * 60L * 1000L

    fun isPhysicalLocation(location: String?): Boolean {
        val clean = location?.trim() ?: return false
        if (clean.isEmpty()) return false
        val lower = clean.lowercase(Locale.US)
        if (lower.startsWith("http://") || lower.startsWith("https://")) return false
        if (lower.contains("zoom.us") ||
            lower.contains("meet.google.com") ||
            lower.contains("teams.microsoft.com") ||
            lower.contains("webex.com")
        ) {
            return false
        }
        return true
    }

    fun isWeatherAlert(weather: CachedWeatherSnapshot): Boolean =
        weather.weatherCode in 51..99 || (weather.precipitationProbPct ?: 0) >= 30

    fun evaluate(
        nowMs: Long,
        prefs: OrbitPrefs,
        battery: BatteryStatusInfo?,
        lastUnpluggedAtMs: Long,
        btDevices: List<BluetoothDeviceBattery>,
        weather: CachedWeatherSnapshot?,
        calendarEvents: List<CalendarEventItem>,
        dismissedTriggerId: String? = null,
        timeZone: TimeZone = TimeZone.getDefault()
    ): DepartureBrief? {
        if (!prefs.departureCardEnabled) return null

        val imminentLocatedEvent = calendarEvents.firstOrNull { ev ->
            isPhysicalLocation(ev.location) && (ev.startMs - nowMs) in 1L..EVENT_DEPARTURE_LEAD_MS
        }

        val localHour = Calendar.getInstance(timeZone).apply {
            timeInMillis = nowMs
        }.get(Calendar.HOUR_OF_DAY)

        val isMorningUnplug = lastUnpluggedAtMs > 0L &&
            (nowMs - lastUnpluggedAtMs) in 0L..UNPLUG_CARD_TTL_MS &&
            localHour in MORNING_START_HOUR..MORNING_END_HOUR

        val reason: DepartureTriggerReason
        val triggerId: String
        val expiresAtMs: Long
        val targetEvent: CalendarEventItem?

        if (imminentLocatedEvent != null) {
            reason = DepartureTriggerReason.EVENT_DEPARTURE
            triggerId = "event_${imminentLocatedEvent.eventId}"
            expiresAtMs = imminentLocatedEvent.startMs
            targetEvent = imminentLocatedEvent
        } else if (isMorningUnplug) {
            reason = DepartureTriggerReason.MORNING_UNPLUG
            triggerId = "unplug_$lastUnpluggedAtMs"
            expiresAtMs = lastUnpluggedAtMs + UNPLUG_CARD_TTL_MS
            targetEvent = calendarEvents.firstOrNull {
                (it.startMs - nowMs) in 1L..MORNING_EVENT_LOOKAHEAD_MS && isPhysicalLocation(it.location)
            } ?: calendarEvents.firstOrNull {
                (it.startMs - nowMs) in 1L..MORNING_EVENT_LOOKAHEAD_MS
            }
        } else {
            return null
        }

        if (triggerId == dismissedTriggerId) return null

        val phonePct = battery?.percent
        val accessories = btDevices.take(2).map { it.name to it.batteryPercent }

        val freshWeather = weather?.takeIf {
            prefs.onlineWeatherEnabled &&
                (nowMs - it.fetchedAtMs) in 0L..SmartspacePrioritizer.WEATHER_MAX_AGE_MS
        }
        val weatherAlert = freshWeather?.let { isWeatherAlert(it) } == true
        val weatherLabel = freshWeather?.let { w ->
            val tempLabel = if (prefs.weatherUseFahrenheit) {
                "${(w.temperatureC * 9.0 / 5.0 + 32.0).roundToInt()}°F"
            } else {
                "${w.temperatureC.roundToInt()}°C"
            }
            val cond = if (weatherAlert) {
                w.precipitationProbPct?.takeIf { it > 0 }?.let { "Rain $it%" }
                    ?: SmartspacePrioritizer.weatherCodeLabel(w.weatherCode)
            } else {
                SmartspacePrioritizer.weatherCodeLabel(w.weatherCode)
            }
            "$tempLabel • $cond"
        }

        val eventLocation = targetEvent?.location?.trim()?.takeIf { isPhysicalLocation(it) }
        val eventRel = targetEvent?.let { ev ->
            if ((ev.startMs - nowMs) <= SmartspacePrioritizer.MEETING_NOW_LEAD_MS) {
                SmartspacePrioritizer.formatMeetingRelative(nowMs, ev.startMs, ev.endMs)
            } else {
                SmartspacePrioritizer.formatUpcomingRelative(nowMs, ev.startMs)
            }
        }

        val headline = if (reason == DepartureTriggerReason.EVENT_DEPARTURE && targetEvent != null) {
            "Before You Leave • ${targetEvent.title}"
        } else {
            "Before You Leave"
        }

        val parts = ArrayList<String>(4)
        phonePct?.let { parts += "Phone $it%" }
        if (accessories.isNotEmpty()) {
            parts += accessories.joinToString(", ") { (name, pct) -> "$name $pct%" }
        }
        weatherLabel?.let { parts += it }
        if (targetEvent != null && eventRel != null) {
            if (reason == DepartureTriggerReason.EVENT_DEPARTURE) {
                parts += listOfNotNull(eventRel, eventLocation).joinToString(" • ")
            } else {
                parts += "${targetEvent.title} ($eventRel)"
            }
        }
        val summaryLine = parts.joinToString(" • ").ifBlank { "Ready to head out" }

        return DepartureBrief(
            triggerId = triggerId,
            reason = reason,
            headline = headline,
            summaryLine = summaryLine,
            phoneBatteryPct = phonePct,
            accessoryBatteries = accessories,
            weatherLabel = weatherLabel,
            hasWeatherAlert = weatherAlert,
            nextEventId = targetEvent?.eventId,
            nextEventTitle = targetEvent?.title,
            nextEventLocation = eventLocation,
            nextEventStartMs = targetEvent?.startMs,
            nextEventRelativeLabel = eventRel,
            expiresAtMs = expiresAtMs
        )
    }
}
