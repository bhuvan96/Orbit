package com.orbit.launcher.smartspace

import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.OrbitPrefs
import java.util.Locale

enum class GhostContextKind {
    TRAVEL_EVENT,
    AUDIO_CONNECTED,
    WORK_FOCUS
}

data class GhostActionBrief(
    val id: String,
    val kind: GhostContextKind,
    val title: String,
    val subtitle: String,
    val primaryLabel: String,
    val primaryPackage: String? = null,
    val linkedPlaceCardId: String? = null,
    val eventId: Long? = null
)

/**
 * Pure Kotlin resolver for zero-polling Contextual "Ghost" Actions derived exclusively
 * from active Calendar events, Bluetooth/wired audio routes, and Work Focus state.
 */
object GhostActionEngine {

    const val TRAVEL_LEAD_MS = 3L * 60L * 60L * 1000L // 3 hours

    private val TRAVEL_KEYWORDS = arrayOf(
        "flight",
        "airport",
        "boarding",
        "hotel",
        "check-in",
        "concert",
        "ticket",
        "terminal",
        "amtrak",
        "train"
    )

    fun isTravelEvent(event: CalendarEventItem): Boolean {
        val hay = "${event.title} ${event.location.orEmpty()}".lowercase(Locale.US)
        return TRAVEL_KEYWORDS.any { hay.contains(it) }
    }

    fun evaluate(
        prefs: OrbitPrefs,
        nowMs: Long,
        calendarEvents: List<CalendarEventItem>,
        placeCards: List<InstantPlaceCard>,
        audioOutput: AudioOutputSnapshot,
        media: MediaInfo?,
        effectiveFocusMode: FocusMode,
        dismissedIds: Set<String> = emptySet()
    ): GhostActionBrief? {
        if (!prefs.ghostActionsEnabled) return null

        // 1. Travel / Concert / Flight event up to 3h ahead
        val travelEvent = calendarEvents.firstOrNull { ev ->
            nowMs in (ev.startMs - TRAVEL_LEAD_MS)..ev.endMs && isTravelEvent(ev)
        }
        if (travelEvent != null) {
            val id = "travel_${travelEvent.eventId}"
            if (id !in dismissedIds) {
                val hay = "${travelEvent.title} ${travelEvent.location.orEmpty()}".lowercase(Locale.US)
                val linkedCard = placeCards.firstOrNull { card ->
                    if (!card.enabled) return@firstOrNull false
                    val kws = card.calendarKeywords.map { it.trim().lowercase(Locale.US) }.filter { it.isNotEmpty() }
                    if (kws.isNotEmpty()) {
                        kws.any { hay.contains(it) }
                    } else {
                        val name = card.name.trim().lowercase(Locale.US)
                        name.length >= 4 && hay.contains(name)
                    }
                }
                return GhostActionBrief(
                    id = id,
                    kind = GhostContextKind.TRAVEL_EVENT,
                    title = travelEvent.title.ifBlank { "Upcoming Trip" },
                    subtitle = travelEvent.location?.takeIf { it.isNotBlank() }
                        ?: SmartspacePrioritizer.formatUpcomingRelative(nowMs, travelEvent.startMs),
                    primaryLabel = if (linkedCard != null) "Open Pass" else "Open Event",
                    linkedPlaceCardId = linkedCard?.id,
                    eventId = travelEvent.eventId
                )
            }
        }

        // 2. Headphones / Earbuds connected with no active media playing
        val isHeadphoneRoute = audioOutput.activeKind == AudioRouteKind.BLUETOOTH_AUDIO ||
            audioOutput.activeKind == AudioRouteKind.WIRED
        if (media == null &&
            isHeadphoneRoute &&
            !ParkedCarPolicy.matchesCarDevice(audioOutput.activeDeviceName, prefs.parkedCarDeviceName)
        ) {
            val deviceSlug = audioOutput.activeDeviceName.trim().lowercase(Locale.US).ifBlank { "headphones" }
            val id = "audio_$deviceSlug"
            if (id !in dismissedIds) {
                return GhostActionBrief(
                    id = id,
                    kind = GhostContextKind.AUDIO_CONNECTED,
                    title = "Audio Connected",
                    subtitle = audioOutput.activeDeviceName.takeIf { it.isNotBlank() } ?: "Headphones ready",
                    primaryLabel = "Resume Audio"
                )
            }
        }

        // 3. Work Focus active -> surface 1-tap Catch-Up Capsule jump
        if (effectiveFocusMode == FocusMode.WORK) {
            val id = "work_focus"
            if (id !in dismissedIds) {
                return GhostActionBrief(
                    id = id,
                    kind = GhostContextKind.WORK_FOCUS,
                    title = "Work Focus Active",
                    subtitle = "Catch-Up Capsule holding distractions",
                    primaryLabel = "Open Capsule"
                )
            }
        }

        return null
    }
}
