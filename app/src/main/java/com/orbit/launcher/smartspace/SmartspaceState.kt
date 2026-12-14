package com.orbit.launcher.smartspace

import android.app.PendingIntent
import com.orbit.launcher.core.LiveProgressInfo
import com.orbit.launcher.core.OrbitPrefs
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

sealed interface SmartspaceCard {
    val priorityRank: Int
    val id: String

    data class OtpCard(
        val code: String,
        val sourceApp: String
    ) : SmartspaceCard {
        override val priorityRank: Int = 0
        override val id: String = "otp_$code"
    }

    data class MeetingNowCard(
        val eventId: Long,
        val title: String,
        val startMs: Long,
        val endMs: Long,
        val meetingLink: MeetingLink?
    ) : SmartspaceCard {
        override val priorityRank: Int = 1
        override val id: String = "meeting_$eventId"
    }

    data class LiveActivityCard(
        val key: String,
        val packageName: String,
        val appLabel: String,
        val title: String,
        val text: String,
        val chipText: String = "LIVE",
        val contentIntent: PendingIntent? = null,
        val progress: LiveProgressInfo? = null
    ) : SmartspaceCard {
        override val priorityRank: Int = 1
        override val id: String = "live_$key"
    }

    data class MediaCard(
        val title: String,
        val artist: String,
        val isPlaying: Boolean,
        val outputDeviceName: String = "Phone",
        val outputKind: AudioRouteKind = AudioRouteKind.PHONE
    ) : SmartspaceCard {
        override val priorityRank: Int = 2
        override val id: String = "media_${title}_$artist"
    }

    data class LiveNotificationCard(
        val key: String,
        val packageName: String = "",
        val appLabel: String,
        val title: String,
        val text: String,
        val contentIntent: PendingIntent? = null,
        val autoCancel: Boolean = true
    ) : SmartspaceCard {
        override val priorityRank: Int = 3
        override val id: String = "notif_$key"
    }

    data class UpcomingEventCard(
        val eventId: Long,
        val title: String,
        val startMs: Long,
        val location: String?,
        val meetingLink: MeetingLink?
    ) : SmartspaceCard {
        override val priorityRank: Int = 4
        override val id: String = "upcoming_$eventId"
    }

    data class BtBatteryCard(
        val deviceName: String,
        val batteryPercent: Int
    ) : SmartspaceCard {
        override val priorityRank: Int = 5
        override val id: String = "bt_$deviceName"
    }

    data class AmbientDateCard(
        val dateText: String,
        val ambientSong: String? = null
    ) : SmartspaceCard {
        override val priorityRank: Int = 6
        override val id: String = "ambient_date"
    }
}

object SmartspaceSelection {
    fun resolveIndex(
        previousCard: SmartspaceCard?,
        newCards: List<SmartspaceCard>,
        userManuallySelected: Boolean
    ): Int {
        if (newCards.isEmpty()) return 0
        if (!userManuallySelected || previousCard == null) return 0
        val top = newCards.first()
        if (top.priorityRank <= 1 && top.id != previousCard.id) return 0
        val kept = newCards.indexOfFirst { it.id == previousCard.id }
        return if (kept >= 0) kept else 0
    }
}

object SmartspacePrioritizer {

    const val MEETING_NOW_LEAD_MS = 15 * 60 * 1000L
    const val AMBIENT_SONG_TTL_MS = 10 * 60 * 1000L

    fun buildCards(
        nowMs: Long,
        prefs: OrbitPrefs,
        notifSnapshot: NotificationSnapshot,
        calendarEvents: List<CalendarEventItem>,
        media: MediaInfo?,
        btDevices: List<BluetoothDeviceBattery>,
        audioOutput: AudioOutputSnapshot = AudioOutputSnapshot()
    ): List<SmartspaceCard> {
        val cards = ArrayList<SmartspaceCard>(6)

        // 1. Unexpired OTP alert
        val otp = notifSnapshot.otpAlert
        if (prefs.smartspaceShowNotifications && otp != null &&
            nowMs - otp.capturedAtMs <= OrbitNotificationListener.OTP_TTL_MS
        ) {
            cards += SmartspaceCard.OtpCard(otp.code, otp.sourceApp)
        }

        // 1b. Android Live Activities & Live Sports Scores (e.g., Google / Cricbuzz / Hotstar / rides)
        if (prefs.smartspaceShowNotifications && notifSnapshot.liveActivities.isNotEmpty()) {
            for (live in notifSnapshot.liveActivities.take(2)) {
                cards += SmartspaceCard.LiveActivityCard(
                    key = live.key,
                    packageName = live.packageName,
                    appLabel = live.appLabel,
                    title = live.title,
                    text = live.text,
                    chipText = live.chipText,
                    contentIntent = live.contentIntent,
                    progress = live.progress
                )
            }
        }

        // 2 & 5. Calendar: active/imminent meeting vs upcoming event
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
                    meetingLink = imminentOrActive.meetingLink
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
                    meetingLink = nextLater.meetingLink
                )
            }
        }

        // 3. Active MediaSession
        if (prefs.smartspaceShowMedia && media != null) {
            cards += SmartspaceCard.MediaCard(
                title = media.title,
                artist = media.artist,
                isPlaying = media.isPlaying,
                outputDeviceName = audioOutput.activeDeviceName,
                outputKind = audioOutput.activeKind
            )
        }

        // 4. Most recent actionable notification (prefer important non-promo alerts)
        if (prefs.smartspaceShowNotifications && notifSnapshot.notifications.isNotEmpty()) {
            val latest = notifSnapshot.notifications.firstOrNull { !it.priority.isLowPriority }
                ?: notifSnapshot.notifications.first()
            cards += SmartspaceCard.LiveNotificationCard(
                key = latest.key,
                packageName = latest.packageName,
                appLabel = latest.appLabel,
                title = latest.title.ifBlank { latest.appLabel },
                text = latest.text,
                contentIntent = latest.contentIntent,
                autoCancel = latest.autoCancel
            )
        }

        // 6. Connected Bluetooth accessory battery
        if (prefs.smartspaceShowBluetooth && btDevices.isNotEmpty()) {
            val primaryBt = btDevices.first()
            cards += SmartspaceCard.BtBatteryCard(primaryBt.name, primaryBt.batteryPercent)
        }

        // 7. Always include ambient date fallback (plus Pixel Now Playing if fresh)
        val song = notifSnapshot.nowPlaying
            ?.takeIf { nowMs - it.capturedAtMs <= AMBIENT_SONG_TTL_MS }
            ?.let { if (it.subtitle.isNotBlank()) "${it.title} • ${it.subtitle}" else it.title }

        val dateFmt = SimpleDateFormat("EEE, MMM d", Locale.getDefault()).format(Date(nowMs))
        cards += SmartspaceCard.AmbientDateCard(dateText = dateFmt, ambientSong = song)

        return cards.sortedBy { it.priorityRank }
    }
}
