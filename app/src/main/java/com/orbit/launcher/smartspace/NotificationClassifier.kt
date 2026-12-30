package com.orbit.launcher.smartspace

import android.app.Notification
import android.app.NotificationManager

/**
 * Pure classification helpers for notification priority curation, conferencing/call detection,
 * live-activity promotion eligibility, and package/channel noise filtering.
 */
internal object NotificationClassifier {
    const val FLAG_PROMOTED_ONGOING = 0x00010000

    val sportsPackages = setOf(
        "com.cricbuzz.android",
        "com.july.cricinfo",
        "com.espn.score_center",
        "in.startv.hotstar",
        "com.jio.media.ondemand",
        "com.willow.tv"
    )
    val clockPackages = setOf(
        "com.google.android.deskclock",
        "com.android.deskclock",
        "com.sec.android.app.clockpackage",
        "com.oneplus.deskclock"
    )
    private val conferencingPackages = setOf(
        "com.cisco.wx2.android",
        "com.cisco.wx2",
        "com.cisco.webex.meetings",
        "com.cisco.webex.teams",
        "us.zoom.videomeetings",
        "com.microsoft.teams",
        "com.google.android.apps.tachyon",
        "com.google.android.apps.meetings",
        "com.slack",
        "com.discord",
        "com.whatsapp",
        "com.whatsapp.w4b",
        "org.thoughtcrime.securesms",
        "org.telegram.messenger",
        "org.telegram.messenger.web",
        "com.ringcentral.android",
        "com.gotomeeting",
        "com.skype.raider"
    )
    val systemNoisePackages = setOf(
        "android",
        "com.android.systemui",
        "com.android.vending",
        "com.google.android.gms"
    )
    private val communicationPackagePrefixes = listOf(
        "com.cisco.wx2",
        "com.microsoft.teams",
        "com.slack",
        "com.whatsapp",
        "org.telegram",
        "org.thoughtcrime.securesms",
        "com.discord",
        "com.google.android.apps.messaging",
        "com.google.android.apps.dynamite",
        "com.google.android.gm",
        "com.microsoft.office.outlook",
        "us.zoom.videomeetings",
        "com.snapchat.android",
        "com.facebook.orca"
    )
    private val scorePattern = Regex("""\b\d{1,3}/\d{1,2}\b|\b\d{1,3}-\d{1,2}\b""")

    fun isOngoingNoiseChannel(channelId: String): Boolean {
        val chanLower = channelId.lowercase()
        return chanLower.contains("vpn") ||
            chanLower.contains("charging") ||
            chanLower.contains("battery") ||
            chanLower.contains("usb") ||
            chanLower == "ime" ||
            chanLower.startsWith("ime_") ||
            chanLower.endsWith("_ime") ||
            chanLower.contains("input_method") ||
            chanLower.contains("keyboard") ||
            chanLower.contains("foreground_service") ||
            chanLower.contains("download")
    }

    fun isConferencingPackage(packageName: String): Boolean {
        val lower = packageName.lowercase()
        return lower in conferencingPackages ||
            lower.startsWith("com.cisco.wx2") ||
            lower.startsWith("com.cisco.webex")
    }

    fun isActiveMeetingOrCallNotification(
        packageName: String,
        category: String,
        channelId: String,
        template: String,
        title: String,
        text: String
    ): Boolean {
        if (title.isBlank() && text.isBlank()) return false
        if (packageName in systemNoisePackages) return false
        if (template.contains("MediaStyle", ignoreCase = true)) return false

        val catLower = category.lowercase()
        if (catLower == Notification.CATEGORY_CALL || template.contains("CallStyle", ignoreCase = true)) {
            return true
        }

        val chanLower = channelId.lowercase()
        val combined = "$title $text".lowercase()
        val hasExplicitReturnPhrase = combined.contains("return to call") ||
            combined.contains("return to meeting") ||
            combined.contains("tap to return") ||
            combined.contains("ongoing call") ||
            combined.contains("call in progress") ||
            combined.contains("in a meeting") ||
            combined.contains("active meeting") ||
            combined.contains("meeting in progress")
        if (hasExplicitReturnPhrase) {
            return true
        }

        if (isConferencingPackage(packageName)) {
            val hasActiveMeetingText = combined.contains("meeting") ||
                combined.contains("in a call") ||
                combined.contains("active call") ||
                combined.contains("video call") ||
                combined.contains("audio call") ||
                combined.contains("huddle") ||
                combined.contains("voice connected") ||
                combined.contains("sharing screen") ||
                combined.contains("screen share") ||
                combined.contains("on hold") ||
                combined.contains("call muted") ||
                combined.contains("speaking")
            if (hasActiveMeetingText) {
                return true
            }
            val isNonCallNoiseChannel = chanLower.contains("vpn") ||
                chanLower.contains("charging") ||
                chanLower.contains("battery") ||
                chanLower.contains("usb") ||
                chanLower.contains("download") ||
                chanLower.contains("sync") ||
                chanLower.contains("backup") ||
                chanLower.contains("push") ||
                chanLower.contains("keepalive")
            if (!isNonCallNoiseChannel && (
                    chanLower.contains("call") ||
                        chanLower.contains("meeting") ||
                        chanLower.contains("conference") ||
                        chanLower.contains("huddle") ||
                        chanLower.contains("voice") ||
                        chanLower.contains("screenshare") ||
                        chanLower.contains("screen_share")
                    )
            ) {
                return true
            }
        }
        return false
    }

    fun isLiveActivityNotification(
        packageName: String,
        category: String,
        channelId: String,
        template: String,
        title: String,
        text: String,
        flags: Int,
        shortCriticalText: String?,
        skipDomainCheck: Boolean = false,
        skipCallCheck: Boolean = false
    ): Boolean {
        if (title.isBlank() && text.isBlank() && shortCriticalText.isNullOrBlank()) return false
        if (template.contains("MediaStyle", ignoreCase = true)) return false
        if (packageName in systemNoisePackages) return false

        // Check active calls/meetings BEFORE the generic foreground_service filter
        // because apps like Webex/Zoom/Teams often post active meetings on foreground-service channels.
        if (!skipCallCheck && isActiveMeetingOrCallNotification(
                packageName = packageName,
                category = category,
                channelId = channelId,
                template = template,
                title = title,
                text = text
            )
        ) {
            return true
        }

        if (isOngoingNoiseChannel(channelId)) {
            return false
        }
        val chanLower = channelId.lowercase()

        if ((flags and FLAG_PROMOTED_ONGOING) != 0 ||
            !shortCriticalText.isNullOrBlank() ||
            template.contains("ProgressStyle", ignoreCase = true)
        ) {
            return true
        }
        if (packageName in sportsPackages) {
            return true
        }

        if (!skipDomainCheck && LiveActivityClassifier.detectDomainKind(packageName, channelId, title, text) != null) {
            return true
        }

        val combined = "$title $text".lowercase()
        if (packageName == "com.google.android.googlequicksearchbox") {
            if (chanLower.contains("sport") ||
                chanLower.contains("score") ||
                chanLower.contains("live") ||
                chanLower.contains("match") ||
                chanLower.contains("cricket") ||
                chanLower.contains("game")
            ) {
                return true
            }
            if (scorePattern.containsMatchIn(combined) ||
                combined.contains(" vs ") ||
                combined.contains("overs") ||
                combined.contains("innings") ||
                combined.contains("wickets") ||
                combined.contains("target")
            ) {
                return true
            }
        }

        if (packageName in clockPackages &&
            (chanLower.contains("timer") || chanLower.contains("stopwatch") || combined.contains("timer") || combined.contains("stopwatch") || combined.contains(":"))
        ) {
            return true
        }

        val catLower = category.lowercase()
        return catLower == Notification.CATEGORY_PROGRESS ||
            catLower == Notification.CATEGORY_TRANSPORT ||
            catLower == Notification.CATEGORY_NAVIGATION ||
            catLower == Notification.CATEGORY_STOPWATCH ||
            catLower == Notification.CATEGORY_CALL ||
            catLower == Notification.CATEGORY_ALARM
    }

    private fun isKnownCommunicationPackage(pkg: String): Boolean {
        if (pkg.isBlank()) return false
        val lower = pkg.lowercase()
        return communicationPackagePrefixes.any { lower == it || lower.startsWith("$it.") }
    }

    fun isEligibleForNonOngoingLiveActivity(
        packageName: String,
        category: String,
        template: String,
        importance: Int,
        isMessagingStyle: Boolean,
        hasReplyAction: Boolean
    ): Boolean {
        if (isMessagingStyle || hasReplyAction) return false
        if (template.contains("MediaStyle", ignoreCase = true)) return false
        if (importance <= NotificationManager.IMPORTANCE_MIN) return false
        val catLower = category.lowercase()
        if (catLower == Notification.CATEGORY_MESSAGE ||
            catLower == Notification.CATEGORY_EMAIL ||
            catLower == Notification.CATEGORY_SOCIAL
        ) {
            return false
        }
        if (isKnownCommunicationPackage(packageName)) return false
        return true
    }

    fun sortLiveActivities(items: List<LiveActivityItem>): List<LiveActivityItem> =
        items.sortedWith(
            compareByDescending<LiveActivityItem> { it.isCallOrMeeting }
                .thenByDescending { it.postTimeMs }
        )

    fun classifyPriority(
        category: String,
        channelId: String,
        groupKey: String,
        overrideGroupKey: String,
        importance: Int,
        isMessagingStyle: Boolean,
        packageName: String = ""
    ): NotificationPriority {
        val cat = category.lowercase()
        val chan = channelId.lowercase()
        val combinedGroup = "${groupKey.lowercase()}|${overrideGroupKey.lowercase()}"

        if (chan == "android.app.promotions" ||
            combinedGroup.contains("promotions") ||
            cat == Notification.CATEGORY_PROMO
        ) {
            return NotificationPriority.PROMO
        }
        if (chan == "android.app.news" ||
            combinedGroup.contains("newssection") ||
            chan == "news" ||
            chan.startsWith("news_") ||
            chan.endsWith("_news") ||
            chan.contains("breaking_news")
        ) {
            return NotificationPriority.NEWS
        }
        if (chan == "android.app.recs" ||
            combinedGroup.contains("recssection") ||
            cat == Notification.CATEGORY_RECOMMENDATION
        ) {
            return NotificationPriority.SUGGESTED
        }
        if (isMessagingStyle ||
            cat == Notification.CATEGORY_EMAIL ||
            cat == Notification.CATEGORY_CALL ||
            cat == Notification.CATEGORY_EVENT ||
            cat == Notification.CATEGORY_REMINDER ||
            cat == Notification.CATEGORY_ALARM ||
            (cat == Notification.CATEGORY_MESSAGE && importance >= NotificationManager.IMPORTANCE_DEFAULT) ||
            (isKnownCommunicationPackage(packageName) && importance >= NotificationManager.IMPORTANCE_DEFAULT)
        ) {
            return NotificationPriority.COMMUNICATION
        }
        if (chan == "android.app.social" ||
            combinedGroup.contains("socialsection") ||
            importance <= NotificationManager.IMPORTANCE_LOW
        ) {
            return NotificationPriority.LOW
        }
        return NotificationPriority.NORMAL
    }
}
