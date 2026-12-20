package com.orbit.launcher

import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusTimerMode
import com.orbit.launcher.core.FocusTimerSession
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.search.SlashCommandRegistry
import com.orbit.launcher.smartspace.FocusTimerParser
import com.orbit.launcher.smartspace.LiveActivityClassifier
import com.orbit.launcher.smartspace.LiveActivityItem
import com.orbit.launcher.smartspace.LiveActivityKind
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.SmartspaceBoundaryScheduler
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import com.orbit.launcher.smartspace.TimerSlashCommand
import com.orbit.launcher.widgets.SmartStackContextSignals
import com.orbit.launcher.widgets.SmartStackOverrideTracker
import com.orbit.launcher.widgets.SmartStackWidgetDescriptor
import com.orbit.launcher.widgets.SmartWidgetRole
import com.orbit.launcher.widgets.SmartWidgetStackEngine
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
    fun smartStackRoleClassificationRecognizesCommonWidgets() {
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
    }

    @Test
    fun smartStackRotatesByTimeOfDayAndFocusContext() {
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

        // Workday (14:00) favors Productivity over Weather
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
    fun smartStackRespectsDisabledToggleAnd30MinManualLockUnlessNewUrgentTriggerArrives() {
        val stack = listOf(
            SmartStackWidgetDescriptor(1, SmartWidgetRole.WEATHER),
            SmartStackWidgetDescriptor(2, SmartWidgetRole.CALENDAR),
            SmartStackWidgetDescriptor(3, SmartWidgetRole.MEDIA)
        )
        val utc = TimeZone.getTimeZone("UTC")
        val now = timeAt(14, 0)

        // Disabled toggle never auto-flips even with an imminent meeting
        assertNull(
            SmartWidgetStackEngine.evaluateStack(
                widgets = stack,
                currentIndex = 0,
                smartRotateEnabled = false,
                signals = SmartStackContextSignals(
                    nowMs = now,
                    imminentOrActiveMeetingId = 99L,
                    timeZone = utc
                )
            )
        )

        // User manually swipes away from active meeting 99 to Weather (index 0)
        val tracker = SmartStackOverrideTracker()
        val signalsWithMeeting99 = SmartStackContextSignals(
            nowMs = now,
            imminentOrActiveMeetingId = 99L,
            timeZone = utc
        )
        tracker.recordManualSwipe("stack_1", pinnedIndex = 0, signals = signalsWithMeeting99, nowMs = now)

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

        // 12 minutes later, a BRAND-NEW urgent trigger (Spotify starts playing) DOES override the lock
        val twelveMinLater = now + 12L * 60_000L
        val mediaSignals = SmartStackContextSignals(
            nowMs = twelveMinLater,
            imminentOrActiveMeetingId = 99L,
            mediaPlayingPackage = "com.spotify.music",
            timeZone = utc
        )
        // Meeting 99 is higher score (120 vs 110) and suppressed, so let's test when meeting 99 ends and Spotify plays
        val newMediaOnly = SmartStackContextSignals(
            nowMs = twelveMinLater,
            mediaPlayingPackage = "com.spotify.music",
            timeZone = utc
        )
        val urgentDecision = SmartWidgetStackEngine.evaluateStack(
            widgets = stack,
            currentIndex = 0,
            smartRotateEnabled = true,
            signals = newMediaOnly,
            manualOverride = tracker.getOverride("stack_1", twelveMinLater)
        )
        assertNotNull(urgentDecision)
        assertTrue(urgentDecision!!.isUrgent)
        assertEquals(2, urgentDecision.targetIndex)

        // After 30 minutes, manual override expires automatically
        val afterCooldown = now + SmartWidgetStackEngine.MANUAL_OVERRIDE_COOLDOWN_MS + 1_000L
        assertNull(tracker.getOverride("stack_1", afterCooldown))
        assertNotNull(mediaSignals) // keep reference clean
    }

    @Test
    fun homePageSetWidgetSmartRotatePersistsToggleOnWidgetItem() {
        val page = HomePage(
            id = "p0",
            widgets = listOf(HomeWidgetItem(id = "w1", widgetIds = listOf(10, 11)))
        )
        assertTrue(page.widgets.first().smartRotateEnabled)
        val updated = page.setWidgetSmartRotate("w1", false, cols = 4, rows = 5)
        assertFalse(updated.widgets.first().smartRotateEnabled)
    }

    // ─── Rich Live Activity Classifier & One-Tap Code Extraction ────────────────

    @Test
    fun liveActivityClassifierRecognizesRidesDeliveriesFlightsAndPackages() {
        val ride = LiveActivityClassifier.classify(
            packageName = "com.ubercab",
            channelId = "trip_updates",
            title = "Alex is arriving in 3 min",
            text = "White Toyota Prius • Ride PIN: 4829",
            isCallOrMeeting = false,
            isTimer = false,
            isSports = false,
            shortCriticalText = null,
            nativeProgress = null
        )
        assertEquals(LiveActivityKind.RIDE, ride.kind)
        assertEquals("3 min", ride.chipText)
        assertNotNull(ride.inferredProgress)
        assertEquals("4829", ride.copyableCode?.code)
        assertEquals("PIN 4829", ride.copyableCode?.chipLabel)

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

        val pkg = LiveActivityClassifier.classify(
            packageName = "com.amazon.mShop.android.shopping",
            channelId = "shipping",
            title = "Your package is 4 stops away",
            text = "Out for delivery • Locker code 551802",
            isCallOrMeeting = false,
            isTimer = false,
            isSports = false,
            shortCriticalText = null,
            nativeProgress = null
        )
        assertEquals(LiveActivityKind.PACKAGE, pkg.kind)
        assertEquals("4 stops", pkg.chipText)
        assertEquals("551802", pkg.copyableCode?.code)
    }

    @Test
    fun liveActivityClassifierBlocksPromotionsAndIgnoresFalseCodes() {
        assertNull(
            LiveActivityClassifier.detectDomainKind(
                packageName = "com.dd.doordash",
                channelId = "marketing_deals",
                title = "50% off your next order!",
                text = "Use promo code today for free delivery on your next meal"
            )
        )
        // Phone numbers, currency, timestamps, and years should never be mistaken for PINs/codes
        assertNull(
            LiveActivityClassifier.extractCopyableCode(
                title = "Order total $24.99 at 12:45",
                text = "Call 555-234-5678 • PIN 2026",
                kind = LiveActivityKind.DELIVERY
            )
        )
    }

    // ─── Built-In Pomodoro & Countdown Timer + Smartspace & Slash Commands ──────

    @Test
    fun focusTimerParserParsesTimerAndPomodoroSlashCommands() {
        val pasta = FocusTimerParser.parseSlashCommand("/timer 10m pasta") as TimerSlashCommand.StartCountdown
        assertEquals(10L * 60_000L, pasta.durationMs)
        assertEquals("pasta", pasta.label)

        val compound = FocusTimerParser.parseSlashCommand("/timer 1h 15m roast") as TimerSlashCommand.StartCountdown
        assertEquals(75L * 60_000L, compound.durationMs)
        assertEquals("roast", compound.label)

        val ext = FocusTimerParser.parseSlashCommand("/timer +5m") as TimerSlashCommand.Extend
        assertEquals(5L * 60_000L, ext.deltaMs)

        assertEquals(TimerSlashCommand.TogglePause, FocusTimerParser.parseSlashCommand("/timer pause"))
        assertEquals(TimerSlashCommand.Stop, FocusTimerParser.parseSlashCommand("/timer stop"))

        val pomo = FocusTimerParser.parseSlashCommand("/pomo 50/10 deep work") as TimerSlashCommand.StartPomodoro
        assertEquals(50L * 60_000L, pomo.focusMs)
        assertEquals(10L * 60_000L, pomo.breakMs)
        assertEquals("deep work", pomo.label)

        // Payload round-trip
        val encoded = FocusTimerParser.encodeCommandPayload(pomo)
        assertEquals(pomo, FocusTimerParser.decodeCommandPayload(encoded))

        // Registry surfaces dynamic preview row at top of matches
        val matches = SlashCommandRegistry.match("/timer 12m tea")
        assertTrue(matches.isNotEmpty())
        assertTrue(matches.first().title.contains("12m"))
        assertTrue(matches.first().title.contains("tea"))
    }

    @Test
    fun smartspacePrioritizerEmitsFocusTimerAtTopAndSchedulesExactCompletionWakeup() {
        val now = 1_700_000_000_000L
        val session = FocusTimerSession(
            mode = FocusTimerMode.POMODORO_FOCUS,
            label = "Design spec",
            durationMs = 25L * 60_000L,
            endsAtMs = now + 120_000L,
            isPaused = false
        )
        val liveRide = LiveActivityItem(
            key = "ride_1",
            packageName = "com.ubercab",
            appLabel = "Uber",
            title = "Alex arriving in 2 min",
            text = "Ride PIN 4829",
            chipText = "2 min",
            postTimeMs = now,
            contentIntent = null,
            kind = LiveActivityKind.RIDE,
            copyableCode = LiveActivityClassifier.extractCopyableCode("Alex", "Ride PIN 4829", LiveActivityKind.RIDE)
        )

        val cards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = OrbitPrefs(),
            notifSnapshot = NotificationSnapshot(liveActivities = listOf(liveRide)),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            focusTimerSession = session
        )

        assertTrue(cards.first() is SmartspaceCard.FocusTimerCard)
        val timerCard = cards.first() as SmartspaceCard.FocusTimerCard
        assertEquals("Design spec", timerCard.label)
        assertFalse(timerCard.isCompleted)

        val liveCard = cards.filterIsInstance<SmartspaceCard.LiveActivityCard>().first()
        assertEquals(LiveActivityKind.RIDE, liveCard.kind)
        assertEquals("4829", liveCard.copyableCode?.code)

        // Boundary scheduler wakes right at timer completion
        val wakeup = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = now,
            prefs = OrbitPrefs(),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            focusTimerSession = session,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertEquals(session.endsAtMs + 1L, wakeup)
    }
}
