package com.orbit.launcher

import android.app.Notification
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.TemperaturePlacement
import com.orbit.launcher.keepactive.KeepActivePolicy
import com.orbit.launcher.keepactive.KeepActiveSession
import com.orbit.launcher.keepactive.KeepActiveStatus
import com.orbit.launcher.mindful.MindfulTimerPolicy
import com.orbit.launcher.mindful.MindfulTimerSession
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.BatteryStatusInfo
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.LocalSystemSignalsSource
import com.orbit.launcher.smartspace.NextAlarmInfo
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartspaceBoundaryScheduler
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import com.orbit.launcher.smartspace.WeatherNotificationParser
import com.orbit.launcher.smartspace.WeatherReading
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase8SmartspaceMindfulKeepActiveTest {

    @Test
    fun weatherParserExtractsPixelGoogleSamsungBreezyAndRejectsNonWeather() {
        val now = 1_700_000_000_000L

        val pixel = WeatherNotificationParser.parse(
            packageName = "com.google.android.apps.weather",
            channelId = "weather_ongoing",
            title = "72°F • Partly Cloudy",
            text = "High 76° • Low 58°",
            nowMs = now
        )
        assertNotNull(pixel)
        assertEquals("72°F", pixel!!.temperature)
        assertEquals("Partly Cloudy", pixel.condition)

        val google = WeatherNotificationParser.parse(
            packageName = "com.google.android.googlequicksearchbox",
            channelId = "weather_daily",
            title = "22°C",
            text = "Sunny • Feels like 23°",
            nowMs = now
        )
        assertNotNull(google)
        assertEquals("22°C", google!!.temperature)
        assertEquals("Sunny", google.condition)

        val breezy = WeatherNotificationParser.parse(
            packageName = "org.breezyweather",
            channelId = "forecast",
            title = "-4° • Light Rain",
            text = "Breezy",
            nowMs = now
        )
        assertNotNull(breezy)
        assertEquals("-4°", breezy!!.temperature)
        assertEquals("Light Rain", breezy.condition)

        // Reject chat message mentioning temperature
        val chatFalsePositive = WeatherNotificationParser.parse(
            packageName = "com.whatsapp",
            channelId = "messages",
            title = "Alex",
            text = "It is 72°F outside right now",
            nowMs = now
        )
        assertNull(chatFalsePositive)

        // Reject battery notification
        val batteryFalsePositive = WeatherNotificationParser.parse(
            packageName = "com.android.systemui",
            channelId = "battery",
            title = "Battery 85%",
            text = "Charging",
            nowMs = now
        )
        assertNull(batteryFalsePositive)
    }

    @Test
    fun smartspace2RemovesOrbitReadyAndSurfacesTimersAlarmBatteryAndMultiNotifications() {
        val now = 1_700_000_000_000L
        val prefs = OrbitPrefs()

        // Completely idle -> returns empty list (pill collapses, zero "Orbit Ready" clutter)
        val idleCards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList()
        )
        assertTrue(idleCards.isEmpty())

        // Rich Smartspace 2.0 scenario
        val keepActive = KeepActiveSession(
            packageName = "com.cisco.wx2.android",
            appLabel = "Webex",
            durationMinutes = 15,
            startedAtMs = now - 3 * 60_000L,
            expiresAtMs = now + 12 * 60_000L,
            status = KeepActiveStatus.RUNNING,
            shieldActive = true
        )
        val mindful = MindfulTimerSession(
            packageName = "com.instagram.android",
            appLabel = "Instagram",
            durationMinutes = 5,
            startedAtMs = now - 60_000L,
            expiresAtMs = now + 4 * 60_000L
        )
        val events = listOf(
            CalendarEventItem(1L, "Standup", now + 6 * 60_000L, now + 36 * 60_000L, null, null)
        )
        val notifs = NotificationSnapshot(
            notifications = listOf(
                ActiveNotificationItem("n1", "com.slack", "Slack", "Maya", "PR merged", now, null, priority = NotificationPriority.COMMUNICATION),
                ActiveNotificationItem("n2", "com.slack", "Slack", "Maya", "Older msg", now - 2000L, null, priority = NotificationPriority.COMMUNICATION),
                ActiveNotificationItem("n3", "com.whatsapp", "WhatsApp", "Mom", "Call me", now - 3000L, null, priority = NotificationPriority.COMMUNICATION)
            )
        )
        val alarmSoon = NextAlarmInfo(triggerTimeMs = now + 4 * 3600_000L)
        val alarmTooFar = NextAlarmInfo(triggerTimeMs = now + 18 * 3600_000L)
        val charging = BatteryStatusInfo(percent = 68, isCharging = true, chargeTimeRemainingMs = 24 * 60_000L)
        val normalUnplugged = BatteryStatusInfo(percent = 68, isCharging = false)
        val lowBattery = BatteryStatusInfo(percent = 14, isCharging = false)

        val cards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = notifs,
            calendarEvents = events,
            media = null,
            btDevices = emptyList(),
            mindfulSession = mindful,
            keepActiveSession = keepActive,
            nextAlarm = alarmSoon,
            batteryStatus = charging
        )

        assertTrue(cards[0] is SmartspaceCard.KeepActiveCard)
        assertEquals(0, cards[0].priorityRank)
        assertTrue(cards[1] is SmartspaceCard.MindfulTimerCard)
        assertEquals(0, cards[1].priorityRank)

        val meeting = cards.filterIsInstance<SmartspaceCard.MeetingNowCard>().single()
        assertEquals("Starts in 6m", meeting.relativeLabel)

        // Up to 2 distinct packages for priority notifications
        val notifCards = cards.filterIsInstance<SmartspaceCard.LiveNotificationCard>()
        assertEquals(2, notifCards.size)
        assertEquals(listOf("com.slack", "com.whatsapp"), notifCards.map { it.packageName })

        assertEquals(1, cards.filterIsInstance<SmartspaceCard.NextAlarmCard>().size)
        assertEquals(1, cards.filterIsInstance<SmartspaceCard.BatteryStatusCard>().size)

        // Alarm >12h away & normal unplugged battery (68%) should NOT clutter Smartspace
        val filteredCards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            nextAlarm = alarmTooFar,
            batteryStatus = normalUnplugged
        )
        assertTrue(filteredCards.isEmpty())

        // Low battery (<=15%) surfaces warning card
        val lowCards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            batteryStatus = lowBattery
        )
        assertEquals(1, lowCards.filterIsInstance<SmartspaceCard.BatteryStatusCard>().size)
    }

    @Test
    fun smartspaceWeatherResolutionFallsBackToCachedPrefsAndRespectsOffSetting() {
        val now = 1_700_000_000_000L
        val prefsWithCache = OrbitPrefs(
            smartspaceTemperaturePlacement = TemperaturePlacement.BELOW_DATE,
            cachedWeatherTemp = "71°F",
            cachedWeatherCondition = "Clear",
            cachedWeatherPackage = "com.google.android.apps.weather",
            cachedWeatherTimestampMs = now - 30 * 60_000L
        )
        val cached = SmartspacePrioritizer.resolveWeather(now, prefsWithCache, NotificationSnapshot())
        assertNotNull(cached)
        assertEquals("71°F • Clear", cached!!.displayLine())

        val live = WeatherReading("74°F", "Sunny", "com.google.android.apps.weather", now - 60_000L)
        val resolvedLive = SmartspacePrioritizer.resolveWeather(now, prefsWithCache, NotificationSnapshot(weather = live))
        assertEquals("74°F • Sunny", resolvedLive!!.displayLine())

        val hidden = SmartspacePrioritizer.resolveWeather(
            now,
            prefsWithCache.copy(smartspaceTemperaturePlacement = TemperaturePlacement.OFF),
            NotificationSnapshot(weather = live)
        )
        assertNull(hidden)
    }

    @Test
    fun liveActivityDetectionCapturesClockTimersAndOngoingCalls() {
        assertTrue(
            OrbitNotificationListener.isLiveActivityNotification(
                packageName = "com.google.android.deskclock",
                category = Notification.CATEGORY_ALARM,
                channelId = "timer_notification",
                template = "",
                title = "04:15",
                text = "Pasta timer",
                flags = 0,
                shortCriticalText = null
            )
        )
        assertTrue(
            OrbitNotificationListener.isLiveActivityNotification(
                packageName = "com.google.android.dialer",
                category = Notification.CATEGORY_CALL,
                channelId = "phone_ongoing_call",
                template = "",
                title = "Alex",
                text = "Ongoing call • 02:14",
                flags = 0,
                shortCriticalText = null
            )
        )
    }

    @Test
    fun mindfulTimerPolicyRespectsForegroundAppWhenAccessibilityEnabled() {
        // Still inside Instagram -> trigger alert
        assertTrue(
            MindfulTimerPolicy.shouldTriggerAlert(
                sessionPackage = "com.instagram.android",
                foregroundPackage = "com.instagram.android",
                accessibilityEnabled = true
            )
        )
        // User already closed Instagram and opened Gmail -> don't annoy user
        assertFalse(
            MindfulTimerPolicy.shouldTriggerAlert(
                sessionPackage = "com.instagram.android",
                foregroundPackage = "com.google.android.gm",
                accessibilityEnabled = true
            )
        )
        // Accessibility off -> always trigger heads-up reminder reliably
        assertTrue(
            MindfulTimerPolicy.shouldTriggerAlert(
                sessionPackage = "com.instagram.android",
                foregroundPackage = null,
                accessibilityEnabled = false
            )
        )
    }

    @Test
    fun keepActivePolicyGuardsLowBatteryCallsAppSwitchAndPulseTiming() {
        val now = 1_700_000_000_000L
        val webexPkg = "com.cisco.wx2.android"
        val orbitPkg = "com.orbit.launcher"

        // Low battery guard (<=15% unplugged aborts; charging never aborts)
        assertTrue(KeepActivePolicy.shouldAbortForLowBattery(15, isCharging = false))
        assertTrue(KeepActivePolicy.shouldAbortForLowBattery(12, isCharging = false))
        assertFalse(KeepActivePolicy.shouldAbortForLowBattery(16, isCharging = false))
        assertFalse(KeepActivePolicy.shouldAbortForLowBattery(10, isCharging = true))

        val session = KeepActiveSession(
            packageName = webexPkg,
            appLabel = "Webex",
            durationMinutes = 15,
            pulseIntervalMinutes = 2,
            startedAtMs = now - 3 * 60_000L,
            expiresAtMs = now + 12 * 60_000L,
            lastPulseAtMs = now - 2 * 60_000L,
            status = KeepActiveStatus.RUNNING
        )

        // Dispatch micro-scroll only when Webex is foreground & interval elapsed
        assertTrue(KeepActivePolicy.shouldDispatchPulse(session, now, webexPkg, accessibilityEnabled = true))
        assertFalse(KeepActivePolicy.shouldDispatchPulse(session, now, "com.whatsapp", accessibilityEnabled = true))
        assertFalse(KeepActivePolicy.shouldDispatchPulse(session, now, webexPkg, accessibilityEnabled = false))
        assertFalse(
            KeepActivePolicy.shouldDispatchPulse(
                session.copy(lastPulseAtMs = now - 30_000L),
                now,
                webexPkg,
                accessibilityEnabled = true
            )
        )

        // Switching to dialer pauses for call; switching to WhatsApp pauses for app switch; returning to Webex resumes
        assertEquals(
            KeepActiveStatus.PAUSED_CALL,
            KeepActivePolicy.nextStatusForForegroundChange(session, "com.google.android.dialer", orbitPkg)
        )
        assertEquals(
            KeepActiveStatus.PAUSED_SWITCHED_APP,
            KeepActivePolicy.nextStatusForForegroundChange(session, "com.whatsapp", orbitPkg)
        )
        assertEquals(
            KeepActiveStatus.RUNNING,
            KeepActivePolicy.nextStatusForForegroundChange(
                session.copy(status = KeepActiveStatus.PAUSED_SWITCHED_APP),
                webexPkg,
                orbitPkg
            )
        )
    }

    @Test
    fun weatherParserRejectsGoogleNewsHeadlinesAndSubstringConditionFalsePositives() {
        val now = 1_700_000_000_000L

        // Google App breaking news headline mentioning °F must NOT overwrite local weather
        val googleNews = WeatherNotificationParser.parse(
            packageName = "com.google.android.googlequicksearchbox",
            channelId = "news_breaking",
            title = "105°F heatwave sweeps across Europe",
            text = "Temperatures soar across southern capitals",
            nowMs = now
        )
        assertNull(googleNews)

        // Google App non-weather channel without weather condition word should also be rejected
        val googleDiscover = WeatherNotificationParser.parse(
            packageName = "com.google.android.googlequicksearchbox",
            channelId = "discover_feed",
            title = "How a 98°F sauna improves recovery",
            text = "Train smarter this summer",
            nowMs = now
        )
        assertNull(googleDiscover)

        // Word-boundary matching: "train" must NOT match "rain", "nuclear" must NOT match "clear"
        val wordBoundary = WeatherNotificationParser.parse(
            packageName = "com.google.android.apps.weather",
            channelId = "weather_ongoing",
            title = "68°F",
            text = "Train delays near nuclear plant",
            nowMs = now
        )
        assertNotNull(wordBoundary)
        assertEquals("68°F", wordBoundary!!.temperature)
        assertEquals("", wordBoundary.condition)
    }

    @Test
    fun batteryChargeEtaQuantizesToWholeMinutes() {
        assertEquals(-1L, LocalSystemSignalsSource.quantizeChargeEtaMs(-1L))
        assertEquals(-1L, LocalSystemSignalsSource.quantizeChargeEtaMs(45_000L))
        assertEquals(
            24L * 60_000L,
            LocalSystemSignalsSource.quantizeChargeEtaMs(24L * 60_000L + 51_234L)
        )
        assertEquals(
            24L * 60_000L,
            LocalSystemSignalsSource.quantizeChargeEtaMs(24L * 60_000L + 2_000L)
        )
    }

    @Test
    fun smartspaceBoundarySchedulerAlignsMinuteCountdownsToExactRollover() {
        val now = 1_700_000_000_000L
        // 2m 5s remaining -> displays "3m left", flips to "2m left" in exactly 5s (not 60s!)
        val mindful = MindfulTimerSession(
            packageName = "com.instagram.android",
            appLabel = "Instagram",
            durationMinutes = 5,
            startedAtMs = now - 175_000L,
            expiresAtMs = now + 125_000L
        )
        val nextWake = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = now,
            prefs = OrbitPrefs(),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            mindfulSession = mindful
        )
        assertEquals(now + 5_000L, nextWake)

        // Exact 2m 0s remaining -> flips to "1m left" in 60s
        val exactMinute = mindful.copy(expiresAtMs = now + 120_000L)
        val nextWakeExact = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = now,
            prefs = OrbitPrefs(),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            mindfulSession = exactMinute
        )
        assertEquals(now + 60_000L, nextWakeExact)
    }

    @Test
    fun mindfulTimerPolicyRetainsRecentlyExpiredSessionForColdStartAlarm() {
        val now = 1_700_000_000_000L
        // Expired 3 seconds ago (cold-start AlarmManager waking receiver) -> MUST retain!
        assertTrue(MindfulTimerPolicy.shouldRetainExpiredSessionForAlarm(now - 3_000L, now))
        // Expired 10 minutes ago -> stale, safe to purge
        assertFalse(MindfulTimerPolicy.shouldRetainExpiredSessionForAlarm(now - 10 * 60_000L, now))
        // Still active in the future -> not in expired-retention bucket
        assertFalse(MindfulTimerPolicy.shouldRetainExpiredSessionForAlarm(now + 60_000L, now))
    }
}
