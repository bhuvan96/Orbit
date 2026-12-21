package com.orbit.launcher

import android.app.Notification
import android.app.NotificationManager
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusTimerMode
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.WidgetStackConfig
import com.orbit.launcher.search.SlashCommandRegistry
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.FocusTimerParser
import com.orbit.launcher.smartspace.LiveActivityClassifier
import com.orbit.launcher.smartspace.LiveActivityItem
import com.orbit.launcher.smartspace.LiveActivityKind
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartspaceBoundaryScheduler
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import com.orbit.launcher.smartspace.TimerSlashCommand
import com.orbit.launcher.widgets.SmartStackContextSignals
import com.orbit.launcher.widgets.SmartStackOverrideTracker
import com.orbit.launcher.widgets.SmartStackWidgetDescriptor
import com.orbit.launcher.widgets.SmartWidgetRole
import com.orbit.launcher.widgets.SmartWidgetStackEngine
import com.orbit.launcher.workspace.HomeCellGrid
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class SmartStacksAndLiveActivitiesTest {

    private fun timeAt(hour: Int, minute: Int = 0): Long {
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC")).apply {
            set(2026, Calendar.MAY, 12, hour, minute, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return cal.timeInMillis
    }

    // ─── Auto-Rotating Smart Widget Stacks ──────────────────────────────────────

    @Test
    fun smartStackRoleClassificationUsesWordBoundariesAndRecognizesCommonWidgets() {
        assertEquals(
            SmartWidgetRole.CALENDAR,
            SmartWidgetStackEngine.classifyRole("com.google.android.calendar", "Calendar", "Schedule")
        )
        assertEquals(
            SmartWidgetRole.WEATHER,
            SmartWidgetStackEngine.classifyRole("org.breezyweather", "Breezy Weather", "Daily Forecast")
        )
        assertEquals(
            SmartWidgetRole.MEDIA,
            SmartWidgetStackEngine.classifyRole("com.spotify.music", "Spotify", "Now Playing")
        )
        assertEquals(
            SmartWidgetRole.PRODUCTIVITY,
            SmartWidgetStackEngine.classifyRole("com.google.android.keep", "Keep Notes", "Quick list")
        )
        assertEquals(
            SmartWidgetRole.FITNESS,
            SmartWidgetStackEngine.classifyRole("com.strava", "Strava", "Weekly Run")
        )
        // Unanchored substrings must NOT trigger false roles
        assertEquals(
            SmartWidgetRole.ESSENTIALS,
            SmartWidgetStackEngine.classifyRole("com.transit.train", "Train Tracker", "Prevent Delays")
        )
    }

    @Test
    fun smartStackRotatesByTimeOfDayAndFocusContextWithNonOverlappingHour10() {
        val stack = listOf(
            SmartStackWidgetDescriptor(1, SmartWidgetRole.WEATHER),
            SmartStackWidgetDescriptor(2, SmartWidgetRole.PRODUCTIVITY),
            SmartStackWidgetDescriptor(3, SmartWidgetRole.MEDIA)
        )
        val utc = TimeZone.getTimeZone("UTC")

        // Morning (07:30) favors Weather over Productivity
        val morningDecision = SmartWidgetStackEngine.evaluateStack(
            widgets = stack,
            currentIndex = 1,
            smartRotateEnabled = true,
            signals = SmartStackContextSignals(nowMs = timeAt(7, 30), timeZone = utc)
        )
        assertNotNull(morningDecision)
        assertEquals(0, morningDecision!!.targetIndex)
        assertFalse(morningDecision.isUrgent)

        // Hour 10:00 is strictly Workday (not Morning), favoring Productivity over Weather
        val tenAmDecision = SmartWidgetStackEngine.evaluateStack(
            widgets = stack,
            currentIndex = 0,
            smartRotateEnabled = true,
            signals = SmartStackContextSignals(nowMs = timeAt(10, 0), timeZone = utc)
        )
        assertNotNull(tenAmDecision)
        assertEquals(1, tenAmDecision!!.targetIndex)

        // Workday (14:00) with FocusMode.WORK favors Productivity
        val workDecision = SmartWidgetStackEngine.evaluateStack(
            widgets = stack,
            currentIndex = 0,
            smartRotateEnabled = true,
            signals = SmartStackContextSignals(nowMs = timeAt(14, 0), focusMode = FocusMode.WORK, timeZone = utc)
        )
        assertNotNull(workDecision)
        assertEquals(1, workDecision!!.targetIndex)
    }

    @Test
    fun smartStackSuppressedUrgentTriggerDoesNotMaskSimultaneousNewUrgentTrigger() {
        val stack = listOf(
            SmartStackWidgetDescriptor(1, SmartWidgetRole.WEATHER),
            SmartStackWidgetDescriptor(2, SmartWidgetRole.CALENDAR),
            SmartStackWidgetDescriptor(3, SmartWidgetRole.MEDIA, packageName = "com.spotify.music")
        )
        val utc = TimeZone.getTimeZone("UTC")
        val now = timeAt(14, 0)

        // Disabled toggle never auto-flips even with an imminent meeting
        assertNull(
            SmartWidgetStackEngine.evaluateStack(
                widgets = stack,
                currentIndex = 0,
                smartRotateEnabled = false,
                signals = SmartStackContextSignals(nowMs = now, imminentOrActiveMeetingId = 99L, timeZone = utc)
            )
        )

        // User manually swipes away from active meeting 99 to Weather (index 0)
        val tracker = SmartStackOverrideTracker()
        val signalsWithMeeting99 = SmartStackContextSignals(
            nowMs = now,
            imminentOrActiveMeetingId = 99L,
            timeZone = utc
        )
        tracker.recordManualSwipe("stack_1", signals = signalsWithMeeting99, nowMs = now)

        // 10 minutes later, same meeting 99 must NOT snap back
        val tenMinLater = now + 10L * 60_000L
        assertNull(
            SmartWidgetStackEngine.evaluateStack(
                widgets = stack,
                currentIndex = 0,
                smartRotateEnabled = true,
                signals = signalsWithMeeting99.copy(nowMs = tenMinLater),
                manualOverride = tracker.getOverride("stack_1", tenMinLater)
            )
        )

        // 12 minutes later, meeting 99 is STILL active (higher raw score 120) AND Spotify starts playing (114).
        // Suppressed meeting 99 must NOT mask the brand-new Spotify trigger!
        val twelveMinLater = now + 12L * 60_000L
        val simultaneousSignals = SmartStackContextSignals(
            nowMs = twelveMinLater,
            imminentOrActiveMeetingId = 99L,
            mediaPlayingPackage = "com.spotify.music",
            timeZone = utc
        )
        val urgentDecision = SmartWidgetStackEngine.evaluateStack(
            widgets = stack,
            currentIndex = 0,
            smartRotateEnabled = true,
            signals = simultaneousSignals,
            manualOverride = tracker.getOverride("stack_1", twelveMinLater)
        )
        assertNotNull(urgentDecision)
        assertTrue(urgentDecision!!.isUrgent)
        assertEquals(2, urgentDecision.targetIndex)

        // Active override signature & expiry delay + serialization/restore across process restart
        val freshSig = tracker.activeOverrideSignature(listOf("stack_1"), twelveMinLater)
        assertTrue(freshSig.startsWith("stack_1="))
        val delayMs = tracker.nextOverrideExpiryDelayMs(listOf("stack_1"), twelveMinLater)
        assertEquals(SmartWidgetStackEngine.MANUAL_OVERRIDE_COOLDOWN_MS - 12L * 60_000L, delayMs)

        val serialized = tracker.serialize(twelveMinLater)
        assertTrue(serialized.isNotEmpty())
        val restored = SmartStackOverrideTracker()
        restored.restore(serialized, twelveMinLater)
        assertEquals(freshSig, restored.activeOverrideSignature(listOf("stack_1"), twelveMinLater))
        assertEquals(
            tracker.getOverride("stack_1", twelveMinLater)?.suppressedUrgentKeys,
            restored.getOverride("stack_1", twelveMinLater)?.suppressedUrgentKeys
        )

        // After 30 minutes, manual override expires automatically
        val afterCooldown = now + SmartWidgetStackEngine.MANUAL_OVERRIDE_COOLDOWN_MS + 1_000L
        assertNull(tracker.getOverride("stack_1", afterCooldown))

        // Expired serialized entries are ignored on restore
        val restoredAfterExpiry = SmartStackOverrideTracker()
        restoredAfterExpiry.restore(serialized, afterCooldown)
        assertEquals("", restoredAfterExpiry.activeOverrideSignature(listOf("stack_1"), afterCooldown))
        assertNull(restoredAfterExpiry.nextOverrideExpiryDelayMs(listOf("stack_1"), afterCooldown))
    }

    @Test
    fun widgetLabelBandNeverOverflowsCompactBottomInset() {
        val density = 3f
        // Normal cell with plenty of bottom inset (24dp) reserves 22dp label band
        assertEquals(66, HomeCellGrid.computeWidgetLabelBandPx(bottomInsetPx = 72, density = density))
        // Dense grid / Edit Mode minimum bottom inset (8dp) hides label band cleanly instead of overflowing 18dp below cell
        assertEquals(0, HomeCellGrid.computeWidgetLabelBandPx(bottomInsetPx = 24, density = density))
    }

    @Test
    fun smartStackDuplicateRoleUrgentTieDoesNotFlipAndActiveMediaPackageBreaksTie() {
        val stack = listOf(
            SmartStackWidgetDescriptor(10, SmartWidgetRole.MEDIA, packageName = "com.spotify.music"),
            SmartStackWidgetDescriptor(11, SmartWidgetRole.MEDIA, packageName = "com.google.android.apps.youtube.music")
        )
        val utc = TimeZone.getTimeZone("UTC")
        val now = timeAt(15, 0)

        // Generic Bluetooth audio connected while user is already on index 1 -> equal score (102 == 102) -> DO NOT flip!
        assertNull(
            SmartWidgetStackEngine.evaluateStack(
                widgets = stack,
                currentIndex = 1,
                smartRotateEnabled = true,
                signals = SmartStackContextSignals(nowMs = now, bluetoothAudioConnected = true, timeZone = utc)
            )
        )

        // When Spotify actively starts playing, Spotify widget gets tie-breaker (114 > 110) -> switches to index 0!
        val spotifyDecision = SmartWidgetStackEngine.evaluateStack(
            widgets = stack,
            currentIndex = 1,
            smartRotateEnabled = true,
            signals = SmartStackContextSignals(
                nowMs = now,
                mediaPlayingPackage = "com.spotify.music",
                bluetoothAudioConnected = true,
                timeZone = utc
            )
        )
        assertNotNull(spotifyDecision)
        assertEquals(0, spotifyDecision!!.targetIndex)
    }

    @Test
    fun legacyWidgetStackMigrationAndLegacyJsonDecodePreserveSmartRotateEnabled() {
        val page = HomePage(
            id = "p0",
            widgetStack = WidgetStackConfig(widgetIds = listOf(10, 11), activeIndex = 1, smartRotateEnabled = false)
        )
        val migrated = page.effectiveWidgets(cols = 4, rows = 5)
        assertEquals(1, migrated.size)
        assertFalse(migrated.first().smartRotateEnabled)

        val toggled = page.copy(widgets = migrated).setWidgetSmartRotate(migrated.first().id, true, cols = 4, rows = 5)
        assertTrue(toggled.widgets.first().smartRotateEnabled)

        // Legacy JSON missing `smartRotateEnabled` decodes cleanly with default true
        val json = Json { ignoreUnknownKeys = true }
        val decoded = json.decodeFromString(
            HomeWidgetItem.serializer(),
            """{"id":"w1","widgetIds":[10,11],"activeIndex":0,"col":0,"row":0,"colSpan":4,"rowSpan":2}"""
        )
        assertTrue(decoded.smartRotateEnabled)
    }

    // ─── Rich Live Activity Classifier, Privacy & Non-Ongoing Guards ────────────

    @Test
    fun liveActivityClassifierRecognizesDomainsMarksSensitivePinsAndRejectsFalseCodes() {
        val ride = LiveActivityClassifier.classify(
            packageName = "com.ubercab",
            channelId = "trip_updates",
            title = "Alex is arriving in 3 min",
            text = "White Toyota Prius • Ride PIN: 2026",
            isCallOrMeeting = false,
            isTimer = false,
            isSports = false,
            shortCriticalText = null,
            nativeProgress = null
        )
        assertEquals(LiveActivityKind.RIDE, ride.kind)
        assertEquals("3 min", ride.chipText)
        assertNotNull(ride.inferredProgress)
        // Explicit 4-digit ride PIN in 1900..2099 IS valid and marked sensitive
        assertEquals("2026", ride.copyableCode?.code)
        assertEquals("PIN 2026", ride.copyableCode?.chipLabel)
        assertTrue(ride.copyableCode?.isSensitive == true)

        val delivery = LiveActivityClassifier.classify(
            packageName = "com.dd.doordash",
            channelId = "order_status",
            title = "Dasher is approaching with your order",
            text = "Arriving in 6 min • Delivery PIN 7391",
            isCallOrMeeting = false,
            isTimer = false,
            isSports = false,
            shortCriticalText = null,
            nativeProgress = null
        )
        assertEquals(LiveActivityKind.DELIVERY, delivery.kind)
        assertEquals("6 min", delivery.chipText)
        assertEquals(90, delivery.inferredProgress?.progress)
        assertEquals("7391", delivery.copyableCode?.code)
        assertTrue(delivery.copyableCode?.isSensitive == true)

        val flight = LiveActivityClassifier.classify(
            packageName = "com.united.mobile.android",
            channelId = "flight_status",
            title = "UA 412 Now Boarding",
            text = "Gate B14 • Confirmation K7M9P2",
            isCallOrMeeting = false,
            isTimer = false,
            isSports = false,
            shortCriticalText = null,
            nativeProgress = null
        )
        assertEquals(LiveActivityKind.FLIGHT, flight.kind)
        assertEquals("Gate B14", flight.chipText)
        assertEquals("K7M9P2", flight.copyableCode?.code)
        assertFalse(flight.copyableCode?.isSensitive == true)

        // Duration / ordinal tokens must NEVER match as order codes
        assertNull(
            LiveActivityClassifier.extractCopyableCode("Order 20m", "Pickup 15min • Order 2nd", LiveActivityKind.DELIVERY)
        )
        // Earlier non-code words like "Order confirmed" must NOT shadow a real later code
        assertEquals(
            "A482",
            LiveActivityClassifier.extractCopyableCode("Order confirmed", "Order #A482", LiveActivityKind.DELIVERY)?.code
        )
        // "reminder" / "admin" must NOT match as ETA on ride/delivery apps
        assertNull(
            LiveActivityClassifier.detectDomainKind("com.ubercab", "general", "Account reminder", "Admin update")
        )
        // Promotions stay blocked
        assertNull(
            LiveActivityClassifier.detectDomainKind(
                packageName = "com.dd.doordash",
                channelId = "marketing_deals",
                title = "50% off your next order!",
                text = "Use promo code today for free delivery on your next meal"
            )
        )
        // GENERIC live activities must NOT expose sensitive PIN chips
        assertNull(
            LiveActivityClassifier.extractCopyableCode("Security check", "Use PIN 4821 to continue", LiveActivityKind.GENERIC)
        )
        // NBSP normalized, URLs and email addresses stripped before extracting PIN/code
        assertNull(
            LiveActivityClassifier.extractCopyableCode(
                "Delivery update",
                "Help\u00A0at https://example.com/pin/9876 or pin1234@example.com",
                LiveActivityKind.DELIVERY
            )
        )
        assertEquals(
            "4829",
            LiveActivityClassifier.extractCopyableCode(
                "Ride update",
                "Driver arriving • Ride\u00A0PIN:\u00A04829",
                LiveActivityKind.RIDE
            )?.code
        )
    }

    @Test
    fun nonOngoingLiveActivityExcludesChatEmailLowImportanceAndSupportsDismissAndCallSorting() {
        assertFalse(
            OrbitNotificationListener.isEligibleForNonOngoingLiveActivity(
                packageName = "com.whatsapp",
                category = Notification.CATEGORY_MESSAGE,
                template = "android.app.Notification\$MessagingStyle",
                importance = NotificationManager.IMPORTANCE_HIGH,
                isMessagingStyle = true,
                hasReplyAction = true
            )
        )
        assertFalse(
            OrbitNotificationListener.isEligibleForNonOngoingLiveActivity(
                packageName = "com.google.android.gm",
                category = Notification.CATEGORY_EMAIL,
                template = "",
                importance = NotificationManager.IMPORTANCE_DEFAULT,
                isMessagingStyle = false,
                hasReplyAction = false
            )
        )
        assertFalse(
            OrbitNotificationListener.isEligibleForNonOngoingLiveActivity(
                packageName = "com.amazon.mShop.android.shopping",
                category = "",
                template = "",
                importance = NotificationManager.IMPORTANCE_MIN,
                isMessagingStyle = false,
                hasReplyAction = false
            )
        )
        assertTrue(
            OrbitNotificationListener.isEligibleForNonOngoingLiveActivity(
                packageName = "com.amazon.mShop.android.shopping",
                category = "",
                template = "",
                importance = NotificationManager.IMPORTANCE_DEFAULT,
                isMessagingStyle = false,
                hasReplyAction = false
            )
        )

        // Active calls sort ahead of newer delivery alerts
        val olderCall = LiveActivityItem(
            key = "call_1",
            packageName = "com.google.android.dialer",
            appLabel = "Phone",
            title = "Ongoing call",
            text = "",
            chipText = "Return",
            postTimeMs = 1_000L,
            contentIntent = null,
            isCallOrMeeting = true,
            kind = LiveActivityKind.CALL_OR_MEETING
        )
        val newerDelivery = LiveActivityItem(
            key = "deliv_1",
            packageName = "com.dd.doordash",
            appLabel = "DoorDash",
            title = "Order arriving",
            text = "",
            chipText = "2 min",
            postTimeMs = 5_000L,
            contentIntent = null,
            isCallOrMeeting = false,
            kind = LiveActivityKind.DELIVERY,
            isOngoing = false,
            isClearable = true
        )
        val sorted = OrbitNotificationListener.sortLiveActivities(listOf(newerDelivery, olderCall))
        assertEquals("call_1", sorted.first().key)

        // removeAllFromSnapshot prunes liveActivities AND decrements badgeCounts for non-ongoing items
        val snap = NotificationSnapshot(
            badgeCounts = mapOf("com.dd.doordash" to 1),
            liveActivities = listOf(olderCall, newerDelivery)
        )
        val pruned = OrbitNotificationListener.removeAllFromSnapshot(snap, setOf("deliv_1"))
        assertEquals(1, pruned.liveActivities.size)
        assertEquals("call_1", pruned.liveActivities.first().key)
        assertTrue(pruned.badgeCounts.isEmpty())
    }

    @Test
    fun smartspaceFiltersPrivateVaultHiddenAppsAndQuietDigestFromLiveActivities() {
        val now = 1_700_000_000_000L
        val hiddenRide = LiveActivityItem(
            key = "hidden_ride",
            packageName = "com.ubercab",
            appLabel = "Uber",
            title = "Driver arriving",
            text = "PIN 4829",
            chipText = "2 min",
            postTimeMs = now,
            contentIntent = null,
            kind = LiveActivityKind.RIDE
        )
        val digestPkg = LiveActivityItem(
            key = "digest_pkg",
            packageName = "com.amazon.mShop.android.shopping",
            appLabel = "Amazon",
            title = "2 stops away",
            text = "",
            chipText = "2 stops",
            postTimeMs = now,
            contentIntent = null,
            kind = LiveActivityKind.PACKAGE,
            isOngoing = false,
            isClearable = true,
            expiresAtMs = now + 60_000L
        )
        val hiddenNotif = ActiveNotificationItem(
            key = "hidden_notif",
            packageName = "com.ubercab",
            appLabel = "Uber",
            title = "Receipt",
            text = "Trip summary",
            postTimeMs = now,
            contentIntent = null
        )

        val prefs = OrbitPrefs(
            hiddenApps = setOf("com.ubercab/com.ubercab.MainActivity#0"),
            digestOnlyPackages = setOf("com.amazon.mShop.android.shopping")
        )
        val cards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(
                notifications = listOf(hiddenNotif),
                liveActivities = listOf(hiddenRide, digestPkg)
            ),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList()
        )
        assertTrue(cards.filterIsInstance<SmartspaceCard.LiveActivityCard>().isEmpty())
        assertTrue(cards.filterIsInstance<SmartspaceCard.LiveNotificationCard>().isEmpty())
    }

    // ─── Built-In Pomodoro & Countdown Timer Edge Cases ─────────────────────────

    @Test
    fun focusTimerParserHandlesEdgeCasesAndRejectsInvalidDurations() {
        val pasta = FocusTimerParser.parseSlashCommand("/timer 10m pasta") as TimerSlashCommand.StartCountdown
        assertEquals(10L * 60_000L, pasta.durationMs)
        assertEquals("pasta", pasta.label)

        // Spaced unit tokens and glued compound tokens
        val spacedSec = FocusTimerParser.parseSlashCommand("/timer 30 s") as TimerSlashCommand.StartCountdown
        assertEquals(30_000L, spacedSec.durationMs)
        assertEquals("", spacedSec.label)

        val glued = FocusTimerParser.parseSlashCommand("/timer 1h30m roast") as TimerSlashCommand.StartCountdown
        assertEquals(90L * 60_000L, glued.durationMs)
        assertEquals("roast", glued.label)

        val thousandSec = FocusTimerParser.parseSlashCommand("/timer 1000s") as TimerSlashCommand.StartCountdown
        assertEquals(1_000_000L, thousandSec.durationMs)

        val spacedExtend = FocusTimerParser.parseSlashCommand("/timer +30 s") as TimerSlashCommand.Extend
        assertEquals(30_000L, spacedExtend.deltaMs)

        // Seconds in /pomo MUST stay seconds (NOT 30 minutes!)
        val pomoSec = FocusTimerParser.parseSlashCommand("/pomo 30s") as TimerSlashCommand.StartPomodoro
        assertEquals(30_000L, pomoSec.focusMs)

        // Spaced split in /pomo
        val pomoSpaced = FocusTimerParser.parseSlashCommand("/pomo 50 / 10 deep work") as TimerSlashCommand.StartPomodoro
        assertEquals(50L * 60_000L, pomoSpaced.focusMs)
        assertEquals(10L * 60_000L, pomoSpaced.breakMs)
        assertEquals("deep work", pomoSpaced.label)

        // Invalid negative/zero durations return null instead of silent 10m fallback
        assertNull(FocusTimerParser.parseSlashCommand("/timer -5m"))
        assertNull(FocusTimerParser.parseSlashCommand("/timer 0m"))
        assertNull(FocusTimerParser.parseSlashCommand("/pomo 0/5"))

        // Backward wall-clock jump clamps remainingMs <= durationMs
        val session = FocusTimerSession(durationMs = 60_000L, endsAtMs = 200_000L, isPaused = false)
        assertEquals(60_000L, session.remainingMs(nowMs = 10_000L))

        // No duplicate static `/timer 10m` row when typing `/timer 5m` or `/timer stop`
        val matches5m = SlashCommandRegistry.match("/timer 5m")
        assertEquals(1, matches5m.size)
        assertTrue(matches5m.first().title.contains("5m"))
        val matchesStop = SlashCommandRegistry.match("/timer stop")
        assertEquals(1, matchesStop.size)
        assertTrue(matchesStop.first().title.contains("Stop"))
    }

    @Test
    fun focusTimerPriorityStalenessAndLiveActivityExpiryWakeup() {
        val now = 1_700_000_000_000L
        val activeCall = LiveActivityItem(
            key = "call_1",
            packageName = "com.google.android.dialer",
            appLabel = "Phone",
            title = "Active call",
            text = "",
            chipText = "Return",
            postTimeMs = now,
            contentIntent = null,
            isCallOrMeeting = true,
            kind = LiveActivityKind.CALL_OR_MEETING
        )
        val nonOngoingPackage = LiveActivityItem(
            key = "pkg_1",
            packageName = "com.amazon.mShop.android.shopping",
            appLabel = "Amazon",
            title = "3 stops away",
            text = "",
            chipText = "3 stops",
            postTimeMs = now,
            contentIntent = null,
            kind = LiveActivityKind.PACKAGE,
            isOngoing = false,
            isClearable = true,
            expiresAtMs = now + 300_000L
        )

        // Paused timer (rank 2) must NOT outrank active call (rank 1)
        val pausedTimer = FocusTimerSession(
            mode = FocusTimerMode.POMODORO_FOCUS,
            durationMs = 25L * 60_000L,
            endsAtMs = now + 600_000L,
            pausedRemainingMs = 600_000L,
            isPaused = true
        )
        val cardsPaused = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = OrbitPrefs(),
            notifSnapshot = NotificationSnapshot(liveActivities = listOf(activeCall, nonOngoingPackage)),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            focusTimerSession = pausedTimer
        )
        assertTrue(cardsPaused.first() is SmartspaceCard.LiveActivityCard)

        // Stale completed timer (> 60m old) is suppressed
        val staleDone = FocusTimerSession(
            mode = FocusTimerMode.COUNTDOWN,
            durationMs = 60_000L,
            endsAtMs = now - SmartspacePrioritizer.COMPLETED_FOCUS_TIMER_MAX_AGE_MS - 1_000L,
            isPaused = false
        )
        val cardsStale = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = OrbitPrefs(),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            focusTimerSession = staleDone
        )
        assertTrue(cardsStale.filterIsInstance<SmartspaceCard.FocusTimerCard>().isEmpty())

        // Boundary scheduler schedules non-ongoing live activity expiry wakeup
        val wakeup = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = now,
            prefs = OrbitPrefs(),
            notifSnapshot = NotificationSnapshot(liveActivities = listOf(nonOngoingPackage)),
            calendarEvents = emptyList(),
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertEquals(nonOngoingPackage.expiresAtMs + 1L, wakeup)
    }
}
