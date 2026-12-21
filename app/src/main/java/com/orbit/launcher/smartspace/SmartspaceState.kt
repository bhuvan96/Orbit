package com.orbit.launcher.smartspace

import android.app.PendingIntent
import com.orbit.launcher.core.CachedFxRates
import com.orbit.launcher.core.CachedWeatherSnapshot
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusTimerMode
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.LiveProgressInfo
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.edge.ClipboardIntentAction
import com.orbit.launcher.edge.ClipboardIntentResolver
import com.orbit.launcher.keepactive.KeepActiveSession
import com.orbit.launcher.keepactive.KeepActiveStatus
import com.orbit.launcher.mindful.MindfulTimerSession
import com.orbit.launcher.screenshot.FreshScreenshotItem
import com.orbit.launcher.search.ClipboardItem
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

sealed interface SmartspaceCard {
    val priorityRank: Int
    val id: String

    data class KeepActiveCard(
        val packageName: String,
        val appLabel: String,
        val expiresAtMs: Long,
        val remainingMinutes: Int,
        val status: KeepActiveStatus,
        val shieldActive: Boolean
    ) : SmartspaceCard {
        override val priorityRank: Int = 0
        override val id: String = "keep_active_$packageName"
    }

    data class MindfulTimerCard(
        val packageName: String,
        val appLabel: String,
        val expiresAtMs: Long,
        val remainingMinutes: Int
    ) : SmartspaceCard {
        override val priorityRank: Int = 0
        override val id: String = "mindful_$packageName"
    }

    data class MeetingNowCard(
        val eventId: Long,
        val title: String,
        val startMs: Long,
        val endMs: Long,
        val meetingLink: MeetingLink?,
        val relativeLabel: String = ""
    ) : SmartspaceCard {
        override val priorityRank: Int = 1
        override val id: String = "meeting_$eventId"
    }

    data class FocusTimerCard(
        val mode: FocusTimerMode,
        val label: String,
        val durationMs: Long,
        val endsAtMs: Long,
        val pausedRemainingMs: Long,
        val isPaused: Boolean,
        val isCompleted: Boolean,
        val breakDurationMs: Long,
        val completedPomodoros: Int
    ) : SmartspaceCard {
        override val priorityRank: Int = when {
            isCompleted -> 1
            isPaused -> 2
            else -> 0
        }
        override val id: String = "focus_timer_card"
    }

    data class LiveActivityCard(
        val key: String,
        val packageName: String,
        val appLabel: String,
        val title: String,
        val text: String,
        val chipText: String = "LIVE",
        val contentIntent: PendingIntent? = null,
        val progress: LiveProgressInfo? = null,
        val isCallOrMeeting: Boolean = false,
        val kind: LiveActivityKind = LiveActivityKind.GENERIC,
        val copyableCode: CopyableLiveCode? = null,
        val isOngoing: Boolean = true,
        val isClearable: Boolean = false
    ) : SmartspaceCard {
        override val priorityRank: Int = 1
        override val id: String = "live_$key"
    }

    data class MediaCard(
        val title: String,
        val artist: String,
        val isPlaying: Boolean,
        val outputDeviceName: String = "Phone",
        val outputKind: AudioRouteKind = AudioRouteKind.PHONE,
        val packageName: String = "",
        val sessionActivity: PendingIntent? = null
    ) : SmartspaceCard {
        override val priorityRank: Int = 2
        override val id: String = "media_session"
    }

    data class LiveNotificationCard(
        val key: String,
        val packageName: String = "",
        val appLabel: String,
        val title: String,
        val text: String,
        val contentIntent: PendingIntent? = null,
        val autoCancel: Boolean = true,
        val isClearable: Boolean = true,
        val postTimeMs: Long = 0L,
        val extraCount: Int = 0,
        val priority: NotificationPriority = NotificationPriority.NORMAL,
        val hasAnyClearable: Boolean = isClearable || autoCancel,
        val canReply: Boolean = false,
        val otpCode: String? = null,
        val isFreshOtp: Boolean = false
    ) : SmartspaceCard {
        override val priorityRank: Int = if (isFreshOtp && !otpCode.isNullOrBlank()) 1 else 3
        override val id: String = when {
            isFreshOtp && !otpCode.isNullOrBlank() -> "notif_otp_${packageName.ifBlank { key }}_$otpCode"
            packageName.isNotBlank() -> "notif_pkg_$packageName"
            else -> "notif_$key"
        }
    }

    data class PinnedNoteCard(
        val noteId: String,
        val text: String,
        val isTask: Boolean,
        val done: Boolean
    ) : SmartspaceCard {
        override val priorityRank: Int = 3
        override val id: String = "pinned_note_$noteId"
    }

    data class WeatherCard(
        val locationLabel: String,
        val temperatureLabel: String,
        val conditionLabel: String,
        val detailLabel: String,
        val fetchedAtMs: Long
    ) : SmartspaceCard {
        override val priorityRank: Int = 4
        override val id: String = "weather_card"
    }

    data class UpcomingEventCard(
        val eventId: Long,
        val title: String,
        val startMs: Long,
        val location: String?,
        val meetingLink: MeetingLink?,
        val relativeLabel: String = ""
    ) : SmartspaceCard {
        override val priorityRank: Int = 4
        override val id: String = "upcoming_$eventId"
    }

    data class NextAlarmCard(
        val triggerTimeMs: Long
    ) : SmartspaceCard {
        override val priorityRank: Int = 4
        override val id: String = "next_alarm_$triggerTimeMs"
    }

    data class BtBatteryCard(
        val deviceName: String,
        val batteryPercent: Int
    ) : SmartspaceCard {
        override val priorityRank: Int = 5
        override val id: String = "bt_$deviceName"
    }

    data class BatteryStatusCard(
        val percent: Int,
        val isCharging: Boolean,
        val chargeTimeRemainingMs: Long = -1L
    ) : SmartspaceCard {
        override val priorityRank: Int = 5
        override val id: String = if (isCharging) "batt_charging" else "batt_low"
    }

    data class AmbientSongCard(
        val songText: String
    ) : SmartspaceCard {
        override val priorityRank: Int = 6
        override val id: String = "ambient_song"
    }

    data class ParkedCarCard(
        val parkedAtMs: Long,
        val deviceName: String,
        val note: String,
        val hasPhoto: Boolean,
        val meterEndsAtMs: Long,
        val elapsedLabel: String,
        val meterLabel: String?,
        val meterUrgent: Boolean
    ) : SmartspaceCard {
        override val priorityRank: Int = if (meterUrgent) 1 else 3
        override val id: String = "parked_car_$parkedAtMs"
    }

    data class ClipboardActionCard(
        val clipText: String,
        val title: String,
        val subtitle: String,
        val chipLabel: String,
        val action: ClipboardIntentAction,
        val capturedAtMs: Long
    ) : SmartspaceCard {
        override val priorityRank: Int = 2
        override val id: String = "clip_action_${clipText.hashCode()}"
    }

    data class DepartureCard(
        val brief: DepartureBrief
    ) : SmartspaceCard {
        override val priorityRank: Int =
            if (brief.reason == DepartureTriggerReason.EVENT_DEPARTURE) 1 else 2
        override val id: String = "departure_${brief.triggerId}"
    }

    data class PlacePassCard(
        val match: ActivePlaceMatch
    ) : SmartspaceCard {
        override val priorityRank: Int = 1
        override val id: String = "place_pass_${match.card.id}"
    }

    data class PickupCodeCard(
        val item: PickupCodeItem
    ) : SmartspaceCard {
        override val priorityRank: Int = 1
        override val id: String = "pickup_${item.key}"
    }

    data class ScreenshotRadarCard(
        val item: FreshScreenshotItem
    ) : SmartspaceCard {
        override val priorityRank: Int = 2
        override val id: String = "screenshot_${item.mediaId}"
    }

    data class GhostActionCard(
        val brief: GhostActionBrief
    ) : SmartspaceCard {
        override val priorityRank: Int = when (brief.kind) {
            GhostContextKind.TRAVEL_EVENT -> 2
            GhostContextKind.AUDIO_CONNECTED -> 4
            GhostContextKind.WORK_FOCUS -> 5
        }
        override val id: String = "ghost_${brief.id}"
    }
}

object SmartspaceSelection {
    fun resolveIndex(
        previousCard: SmartspaceCard?,
        newCards: List<SmartspaceCard>,
        userManuallySelected: Boolean,
        previousCardIds: Set<String> = emptySet(),
        previousMediaPlaying: Boolean = false,
        previousIndex: Int = 0
    ): Int {
        if (newCards.isEmpty()) return 0
        if (!userManuallySelected || previousCard == null) return 0
        val top = newCards.first()
        val isNewlyArrivedUrgent = top.priorityRank <= 1 &&
            top.id != previousCard.id &&
            top.id !in previousCardIds
        val isNewlyPlayingMedia = top is SmartspaceCard.MediaCard &&
            top.isPlaying &&
            top.id != previousCard.id &&
            (!previousMediaPlaying || top.id !in previousCardIds)
        if (isNewlyArrivedUrgent || isNewlyPlayingMedia) return 0
        val kept = newCards.indexOfFirst { it.id == previousCard.id }
        if (kept >= 0) return kept
        return previousIndex.coerceIn(0, newCards.lastIndex)
    }
}

object SmartspaceSwipeMath {
    fun shouldInterceptHorizontal(dx: Float, dy: Float, touchSlopPx: Float): Boolean {
        val absDx = kotlin.math.abs(dx)
        val absDy = kotlin.math.abs(dy)
        return absDx > touchSlopPx * 0.5f && absDx > absDy * 1.05f
    }

    fun shouldCommitSwipe(
        dx: Float,
        velocityX: Float,
        minDistancePx: Float,
        minFlickDistancePx: Float,
        minFlickVelocityPxPerSec: Float = 420f
    ): Boolean {
        val absDx = kotlin.math.abs(dx)
        if (absDx >= minDistancePx) return true
        val velocityAgrees = (velocityX > 0f && dx > 0f) || (velocityX < 0f && dx < 0f)
        return velocityAgrees && kotlin.math.abs(velocityX) >= minFlickVelocityPxPerSec && absDx >= minFlickDistancePx
    }
}

enum class NotificationCurationSection(val title: String) {
    IMPORTANT("Important"),
    NEWS("News"),
    SUGGESTED("Suggested"),
    PROMOTIONS("Promotions"),
    OTHER("Other");

    companion object {
        fun fromPriority(priority: NotificationPriority): NotificationCurationSection = when (priority) {
            NotificationPriority.COMMUNICATION, NotificationPriority.NORMAL -> IMPORTANT
            NotificationPriority.NEWS -> NEWS
            NotificationPriority.SUGGESTED -> SUGGESTED
            NotificationPriority.PROMO -> PROMOTIONS
            NotificationPriority.LOW -> OTHER
        }
    }
}

data class CuratedNotificationGroup(
    val section: NotificationCurationSection,
    val items: List<ActiveNotificationItem>
)

data class CuratedAppNotifications(
    val packageName: String,
    val appLabel: String,
    val totalCount: Int,
    val groups: List<CuratedNotificationGroup>,
    val showSectionHeaders: Boolean
)

object SmartspaceNotificationCurator {

    fun sortItems(
        items: List<ActiveNotificationItem>,
        nowMs: Long = System.currentTimeMillis()
    ): List<ActiveNotificationItem> =
        items.sortedWith(
            compareByDescending<ActiveNotificationItem> { SmartspacePrioritizer.isFreshOtpCandidate(it, nowMs) }
                .thenBy { it.priority.curationRank }
                .thenByDescending { it.postTimeMs }
        )

    fun curateForPackage(
        notifications: List<ActiveNotificationItem>,
        packageName: String,
        nowMs: Long = System.currentTimeMillis()
    ): CuratedAppNotifications? {
        val matching = if (packageName.isNotBlank()) {
            notifications.filter { it.packageName == packageName }
        } else {
            notifications
        }
        if (matching.isEmpty()) return null
        val sorted = sortItems(matching, nowMs)
        val bySection = LinkedHashMap<NotificationCurationSection, MutableList<ActiveNotificationItem>>()
        for (item in sorted) {
            val sec = NotificationCurationSection.fromPriority(item.priority)
            bySection.getOrPut(sec) { ArrayList() }.add(item)
        }
        val orderedGroups = NotificationCurationSection.entries.mapNotNull { sec ->
            val list = bySection[sec]
            if (list.isNullOrEmpty()) null else CuratedNotificationGroup(sec, list)
        }
        val showHeaders = orderedGroups.size > 1 ||
            (orderedGroups.size == 1 && orderedGroups.first().section != NotificationCurationSection.IMPORTANT)
        val label = sorted.first().appLabel.ifBlank { packageName }
        return CuratedAppNotifications(
            packageName = packageName,
            appLabel = label,
            totalCount = sorted.size,
            groups = orderedGroups,
            showSectionHeaders = showHeaders
        )
    }
}

object SmartspacePrioritizer {

    const val MEETING_NOW_LEAD_MS = 15 * 60 * 1000L
    const val AMBIENT_SONG_TTL_MS = 10 * 60 * 1000L
    const val CLIPBOARD_ACTION_TTL_MS = 2 * 60 * 1000L
    const val OTP_URGENT_WINDOW_MS = 10 * 60 * 1000L
    const val NEXT_ALARM_WINDOW_MS = 12L * 60L * 60L * 1000L
    const val WEATHER_MAX_AGE_MS = 6L * 60L * 60L * 1000L
    const val COMPLETED_FOCUS_TIMER_MAX_AGE_MS = 60L * 60L * 1000L
    const val LOW_BATTERY_THRESHOLD = 15
    const val MAX_NOTIFICATION_APP_CARDS = 3

    internal fun extractHiddenPackages(hiddenApps: Set<String>): Set<String> {
        if (hiddenApps.isEmpty()) return emptySet()
        return hiddenApps.mapNotNullTo(HashSet(hiddenApps.size)) { key ->
            key.substringBefore('/').substringBefore('|').trim().takeIf { it.isNotEmpty() }
        }
    }

    internal fun isFreshOtpCandidate(item: ActiveNotificationItem, nowMs: Long): Boolean =
        !item.otpCode.isNullOrBlank() &&
            (item.priority == NotificationPriority.COMMUNICATION || item.priority == NotificationPriority.NORMAL) &&
            (nowMs - item.postTimeMs) <= OTP_URGENT_WINDOW_MS

    private data class RankedAppGroup(
        val lead: ActiveNotificationItem,
        val count: Int,
        val newestMs: Long,
        val hasAnyClearable: Boolean,
        val isFreshOtp: Boolean
    )

    fun formatMeetingRelative(nowMs: Long, startMs: Long, endMs: Long): String {
        return when {
            nowMs < startMs -> {
                val mins = ((startMs - nowMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                if (mins <= 1L) "Starting now" else "Starts in ${mins}m"
            }

            else -> {
                val leftMins = ((endMs - nowMs + 59_999L) / 60_000L).coerceAtLeast(1L)
                "Now • ${leftMins}m left"
            }
        }
    }

    fun formatUpcomingRelative(nowMs: Long, startMs: Long): String {
        val diffMs = startMs - nowMs
        val timeFmt = SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(startMs))
        if (diffMs in 60_000L..(2L * 60L * 60L * 1000L)) {
            val mins = ((diffMs + 59_999L) / 60_000L).coerceAtLeast(1L)
            return if (mins < 60L) "In ${mins}m • $timeFmt" else "At $timeFmt"
        }
        return "At $timeFmt"
    }

    fun weatherCodeLabel(code: Int): String = when (code) {
        0 -> "Clear"
        1 -> "Mainly clear"
        2 -> "Partly cloudy"
        3 -> "Overcast"
        45, 48 -> "Foggy"
        51, 53, 55, 56, 57 -> "Drizzle"
        61, 63, 65, 66, 67 -> "Rain"
        71, 73, 75, 77 -> "Snow"
        80, 81, 82 -> "Showers"
        85, 86 -> "Snow showers"
        95, 96, 99 -> "Thunderstorm"
        else -> "Weather"
    }

    fun buildCards(
        nowMs: Long,
        prefs: OrbitPrefs,
        notifSnapshot: NotificationSnapshot,
        calendarEvents: List<CalendarEventItem>,
        media: MediaInfo?,
        btDevices: List<BluetoothDeviceBattery>,
        audioOutput: AudioOutputSnapshot = AudioOutputSnapshot(),
        mindfulSession: MindfulTimerSession? = null,
        keepActiveSession: KeepActiveSession? = null,
        nextAlarm: NextAlarmInfo? = null,
        batteryStatus: BatteryStatusInfo? = null,
        quickNotes: List<QuickNote> = emptyList(),
        weatherSnapshot: CachedWeatherSnapshot? = null,
        focusTimerSession: FocusTimerSession? = null,
        parkedCar: ParkedCarSession? = null,
        effectiveFocusMode: FocusMode = prefs.focusMode,
        lastUnpluggedAtMs: Long = 0L,
        dismissedDepartureId: String? = null,
        latestClipboardItem: ClipboardItem? = null,
        dismissedClipboardText: String? = null,
        fxRates: CachedFxRates? = null,
        placeCards: List<InstantPlaceCard> = emptyList(),
        passiveLocation: PassiveLocationFix? = null,
        dismissedPlaceCardIds: Set<String> = emptySet(),
        dismissedPickupKeys: Set<String> = emptySet(),
        freshScreenshot: FreshScreenshotItem? = null,
        dismissedGhostIds: Set<String> = emptySet(),
        navMemory: NavigationDestinationMemory? = null,
        nearbyBrandHit: NearbyBrandHit? = null
    ): List<SmartspaceCard> {
        val cards = ArrayList<SmartspaceCard>(10)

        // 0a. Active Keep-Active presence session
        if (keepActiveSession != null && keepActiveSession.expiresAtMs > nowMs) {
            val remMin = ((keepActiveSession.remainingMs(nowMs) + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
            cards += SmartspaceCard.KeepActiveCard(
                packageName = keepActiveSession.packageName,
                appLabel = keepActiveSession.appLabel,
                expiresAtMs = keepActiveSession.expiresAtMs,
                remainingMinutes = remMin,
                status = keepActiveSession.status,
                shieldActive = keepActiveSession.shieldActive
            )
        }

        // 0b. Active Mindful Pause countdown timer
        if (mindfulSession != null && mindfulSession.expiresAtMs > nowMs) {
            val remMin = ((mindfulSession.remainingMs(nowMs) + 59_999L) / 60_000L).toInt().coerceAtLeast(1)
            cards += SmartspaceCard.MindfulTimerCard(
                packageName = mindfulSession.packageName,
                appLabel = mindfulSession.appLabel,
                expiresAtMs = mindfulSession.expiresAtMs,
                remainingMinutes = remMin
            )
        }

        // 0c. Built-in Smartspace Pomodoro & Countdown Timer (suppress stale completed timers > 60m)
        if (focusTimerSession != null && focusTimerSession.durationMs > 0L) {
            val completed = focusTimerSession.isCompleted(nowMs)
            val isStaleCompleted = completed &&
                (nowMs - focusTimerSession.endsAtMs) > COMPLETED_FOCUS_TIMER_MAX_AGE_MS
            if (!isStaleCompleted) {
                cards += SmartspaceCard.FocusTimerCard(
                    mode = focusTimerSession.mode,
                    label = focusTimerSession.label,
                    durationMs = focusTimerSession.durationMs,
                    endsAtMs = focusTimerSession.endsAtMs,
                    pausedRemainingMs = focusTimerSession.pausedRemainingMs,
                    isPaused = focusTimerSession.isPaused,
                    isCompleted = completed,
                    breakDurationMs = focusTimerSession.breakDurationMs,
                    completedPomodoros = focusTimerSession.completedPomodoros
                )
            }
        }

        val hiddenPackages = extractHiddenPackages(prefs.hiddenApps)
        val digestSet = prefs.digestOnlyPackages

        // 1a. Live Activities: Rides, Deliveries, Flights, Packages, Sports Scores, Timers & Calls
        //     Respect Private Vault (hiddenApps), Quiet Digest, and non-ongoing TTL expiration.
        if (prefs.smartspaceShowNotifications && notifSnapshot.liveActivities.isNotEmpty()) {
            val eligibleLive = notifSnapshot.liveActivities
                .asSequence()
                .filter { live ->
                    live.packageName !in hiddenPackages &&
                        live.packageName !in digestSet &&
                        (live.expiresAtMs <= 0L || nowMs <= live.expiresAtMs)
                }
                .take(3)
            for (live in eligibleLive) {
                cards += SmartspaceCard.LiveActivityCard(
                    key = live.key,
                    packageName = live.packageName,
                    appLabel = live.appLabel,
                    title = live.title,
                    text = live.text,
                    chipText = live.chipText,
                    contentIntent = live.contentIntent,
                    progress = live.progress,
                    isCallOrMeeting = live.isCallOrMeeting,
                    kind = live.kind,
                    copyableCode = live.copyableCode,
                    isOngoing = live.isOngoing,
                    isClearable = live.isClearable
                )
            }
        }

        // 1b & 4a. Calendar: active/imminent meeting vs upcoming event
        if (prefs.smartspaceShowCalendar && calendarEvents.isNotEmpty()) {
            val imminentOrActive = calendarEvents.firstOrNull {
                nowMs in (it.startMs - MEETING_NOW_LEAD_MS)..it.endMs
            }
            if (imminentOrActive != null) {
                cards += SmartspaceCard.MeetingNowCard(
                    eventId = imminentOrActive.eventId,
                    title = imminentOrActive.title,
                    startMs = imminentOrActive.startMs,
                    endMs = imminentOrActive.endMs,
                    meetingLink = imminentOrActive.meetingLink,
                    relativeLabel = formatMeetingRelative(nowMs, imminentOrActive.startMs, imminentOrActive.endMs)
                )
            }
            val nextLater = calendarEvents.firstOrNull { it != imminentOrActive && it.startMs > nowMs }
                ?: if (imminentOrActive == null) calendarEvents.firstOrNull() else null
            if (nextLater != null) {
                cards += SmartspaceCard.UpcomingEventCard(
                    eventId = nextLater.eventId,
                    title = nextLater.title,
                    startMs = nextLater.startMs,
                    location = nextLater.location,
                    meetingLink = nextLater.meetingLink,
                    relativeLabel = formatUpcomingRelative(nowMs, nextLater.startMs)
                )
            }
        }

        // 1c. Instant Place Card (Saved branches -> Nav memory -> Calendar -> Any Branch Online)
        if (prefs.instantPlaceCardsEnabled && placeCards.isNotEmpty()) {
            InstantPlaceCardEngine.evaluate(
                cards = placeCards,
                location = passiveLocation,
                calendarEvents = calendarEvents,
                nowMs = nowMs,
                dismissedCardIds = dismissedPlaceCardIds,
                navMemory = navMemory,
                nearbyBrandHit = nearbyBrandHit
            )?.let { match ->
                cards += SmartspaceCard.PlacePassCard(match)
            }
        }

        // 1d. Pickup / Locker / Gate Code Radar
        if (prefs.pickupRadarEnabled &&
            prefs.smartspaceShowNotifications &&
            notifSnapshot.notifications.isNotEmpty()
        ) {
            PickupCodeRadarEngine.extract(
                notifications = notifSnapshot.notifications,
                hiddenPackages = hiddenPackages + digestSet,
                nowMs = nowMs,
                dismissedKeys = dismissedPickupKeys
            )?.let { pickup ->
                cards += SmartspaceCard.PickupCodeCard(pickup)
            }
        }

        // 2. Active MediaSession
        if (prefs.smartspaceShowMedia && media != null) {
            cards += SmartspaceCard.MediaCard(
                title = media.title,
                artist = media.artist,
                isPlaying = media.isPlaying,
                outputDeviceName = audioOutput.activeDeviceName,
                outputKind = audioOutput.activeKind,
                packageName = media.packageName,
                sessionActivity = media.sessionActivity
            )
        }

        // 2b. "Before You Leave" Departure Card (morning unplug or 15m before located event)
        DepartureCardEngine.evaluate(
            nowMs = nowMs,
            prefs = prefs,
            battery = batteryStatus,
            lastUnpluggedAtMs = lastUnpluggedAtMs,
            btDevices = btDevices,
            weather = weatherSnapshot,
            calendarEvents = calendarEvents,
            dismissedTriggerId = dismissedDepartureId
        )?.let { brief ->
            cards += SmartspaceCard.DepartureCard(brief)
        }

        // 2c. Intent-Aware Clipboard Contextual Chip (foreground-only, 2-min TTL)
        if (prefs.clipboardIntentChipEnabled &&
            latestClipboardItem != null &&
            latestClipboardItem.text != dismissedClipboardText &&
            (nowMs - latestClipboardItem.timestampMs) in 0L..CLIPBOARD_ACTION_TTL_MS
        ) {
            ClipboardIntentResolver.resolve(latestClipboardItem, fxRates)?.let { resolved ->
                cards += SmartspaceCard.ClipboardActionCard(
                    clipText = latestClipboardItem.text,
                    title = resolved.title,
                    subtitle = resolved.subtitle,
                    chipLabel = resolved.chipLabel,
                    action = resolved.action,
                    capturedAtMs = latestClipboardItem.timestampMs
                )
            }
        }

        // 2d. Foreground-only Fresh Screenshot Radar (<= 90s old)
        if (com.orbit.launcher.core.OrbitCapabilities.canUseScreenshotStorage &&
            prefs.screenshotRadarEnabled &&
            freshScreenshot != null
        ) {
            val ageMs = nowMs - freshScreenshot.capturedAtMs
            if (ageMs in -5_000L..(90L * 1000L)) {
                cards += SmartspaceCard.ScreenshotRadarCard(freshScreenshot)
            }
        }

        // 3a. Up to 3 distinct apps as swipeable notification cards, excluding Quiet Digest & Catch-Up Capsule packages,
        //     curated strictly by Important (Communication -> Normal) -> News -> Suggested -> Promotions -> Other.
        if (prefs.smartspaceShowNotifications && notifSnapshot.notifications.isNotEmpty()) {
            val partition = CatchUpCapsuleEngine.partition(
                notifications = notifSnapshot.notifications,
                prefs = prefs,
                effectiveFocusMode = effectiveFocusMode,
                nowMs = nowMs
            )
            val groupedByApp = LinkedHashMap<String, MutableList<ActiveNotificationItem>>()
            for (item in partition.urgentNotifications) {
                val bucket = item.packageName.ifBlank { item.key }
                groupedByApp.getOrPut(bucket) { ArrayList() }.add(item)
            }
            val rankedApps = groupedByApp.values
                .map { appItems ->
                    val sorted = SmartspaceNotificationCurator.sortItems(appItems, nowMs)
                    val freshOtpItem = sorted
                        .filter { isFreshOtpCandidate(it, nowMs) }
                        .maxByOrNull { it.postTimeMs }
                    val lead = freshOtpItem ?: sorted.first()
                    val newestMs = sorted.maxOf { it.postTimeMs }
                    val anyClearable = sorted.any { it.isClearable || it.autoCancel }
                    RankedAppGroup(lead, sorted.size, newestMs, anyClearable, freshOtpItem != null)
                }
                .sortedWith(
                    compareByDescending<RankedAppGroup> { it.isFreshOtp }
                        .thenBy { it.lead.priority.curationRank }
                        .thenByDescending { it.lead.postTimeMs }
                        .thenByDescending { it.newestMs }
                )
                .take(MAX_NOTIFICATION_APP_CARDS)

            for (group in rankedApps) {
                val lead = group.lead
                cards += SmartspaceCard.LiveNotificationCard(
                    key = lead.key,
                    packageName = lead.packageName,
                    appLabel = lead.appLabel,
                    title = lead.title.ifBlank { lead.appLabel },
                    text = lead.text,
                    contentIntent = lead.contentIntent,
                    autoCancel = lead.autoCancel,
                    isClearable = lead.isClearable,
                    postTimeMs = lead.postTimeMs,
                    extraCount = (group.count - 1).coerceAtLeast(0),
                    priority = lead.priority,
                    hasAnyClearable = group.hasAnyClearable,
                    canReply = lead.canReply,
                    otpCode = lead.otpCode,
                    isFreshOtp = group.isFreshOtp
                )
            }
        }

        // 3b. Pinned Quick Note / Checklist Card (non-private, including photo-only pinned notes)
        val pinnedNote = quickNotes.firstOrNull {
            it.pinned && !it.isPrivate && (it.text.isNotBlank() || it.attachmentPaths.isNotEmpty())
        }
        if (pinnedNote != null) {
            cards += SmartspaceCard.PinnedNoteCard(
                noteId = pinnedNote.id,
                text = pinnedNote.text.ifBlank { "Pinned photo note" },
                isTask = pinnedNote.isTask,
                done = pinnedNote.done
            )
        }

        // 3c. Zero-GPS Smart Parked Car Card (visible until car BT reconnects or user dismisses)
        if (prefs.parkedCarEnabled && parkedCar != null) {
            val meterLabel = ParkedCarPolicy.formatMeterRemaining(parkedCar.meterEndsAtMs, nowMs)
            val meterUrgent = ParkedCarPolicy.isMeterUrgent(parkedCar.meterEndsAtMs, nowMs)
            cards += SmartspaceCard.ParkedCarCard(
                parkedAtMs = parkedCar.parkedAtMs,
                deviceName = parkedCar.deviceName,
                note = parkedCar.note,
                hasPhoto = !parkedCar.photoFileName.isNullOrBlank(),
                meterEndsAtMs = parkedCar.meterEndsAtMs,
                elapsedLabel = ParkedCarPolicy.formatParkedElapsed(parkedCar.parkedAtMs, nowMs),
                meterLabel = meterLabel,
                meterUrgent = meterUrgent
            )
        }

        // 4a. Opt-in cached Weather header (suppressed if stale > 6h)
        if (
            prefs.onlineFeaturesEnabled &&
            prefs.onlineWeatherEnabled &&
            weatherSnapshot != null &&
            (nowMs - weatherSnapshot.fetchedAtMs) <= WEATHER_MAX_AGE_MS
        ) {
            val tempVal = if (prefs.weatherUseFahrenheit) {
                "${(weatherSnapshot.temperatureC * 9.0 / 5.0 + 32.0).roundToInt()}°F"
            } else {
                "${weatherSnapshot.temperatureC.roundToInt()}°C"
            }
            val cond = weatherCodeLabel(weatherSnapshot.weatherCode)
            val details = weatherSnapshot.precipitationProbPct
                ?.takeIf { it > 0 }
                ?.let { "Rain $it%" }
                .orEmpty()
            cards += SmartspaceCard.WeatherCard(
                locationLabel = weatherSnapshot.locationLabel,
                temperatureLabel = tempVal,
                conditionLabel = cond,
                detailLabel = details,
                fetchedAtMs = weatherSnapshot.fetchedAtMs
            )
        }

        // 4b. Next Alarm within 12 hours
        if (prefs.smartspaceShowAlarm && nextAlarm != null) {
            val delta = nextAlarm.triggerTimeMs - nowMs
            if (delta in 1L..NEXT_ALARM_WINDOW_MS) {
                cards += SmartspaceCard.NextAlarmCard(triggerTimeMs = nextAlarm.triggerTimeMs)
            }
        }

        // 5a. Connected Bluetooth accessory battery
        if (prefs.smartspaceShowBluetooth && btDevices.isNotEmpty()) {
            val primaryBt = btDevices.first()
            cards += SmartspaceCard.BtBatteryCard(primaryBt.name, primaryBt.batteryPercent)
        }

        // 5b. Charging ETA or Low Battery (<= 15%)
        if (prefs.smartspaceShowBattery && batteryStatus != null) {
            if (batteryStatus.isCharging || batteryStatus.percent <= LOW_BATTERY_THRESHOLD) {
                cards += SmartspaceCard.BatteryStatusCard(
                    percent = batteryStatus.percent,
                    isCharging = batteryStatus.isCharging,
                    chargeTimeRemainingMs = batteryStatus.chargeTimeRemainingMs
                )
            }
        }

        // 6. Fresh Pixel Now Playing song only (no static "Orbit Ready" fallback!)
        val song = notifSnapshot.nowPlaying
            ?.takeIf { nowMs - it.capturedAtMs <= AMBIENT_SONG_TTL_MS }
            ?.let { if (it.subtitle.isNotBlank()) "${it.title} • ${it.subtitle}" else it.title }
        if (!song.isNullOrBlank()) {
            cards += SmartspaceCard.AmbientSongCard(songText = song)
        }

        // 7. Contextual Ghost Actions (travel event, audio connected, work focus)
        if (prefs.ghostActionsEnabled) {
            GhostActionEngine.evaluate(
                prefs = prefs,
                nowMs = nowMs,
                calendarEvents = calendarEvents,
                placeCards = placeCards,
                audioOutput = audioOutput,
                media = media,
                effectiveFocusMode = effectiveFocusMode,
                dismissedIds = dismissedGhostIds
            )?.let { ghost ->
                cards += SmartspaceCard.GhostActionCard(ghost)
            }
        }

        return cards.sortedBy { it.priorityRank }
    }
}
