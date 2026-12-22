package com.orbit.launcher

import android.app.Notification
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.keepactive.KeepActivePolicy
import com.orbit.launcher.keepactive.KeepActiveSession
import com.orbit.launcher.keepactive.KeepActiveStatus
import com.orbit.launcher.mindful.MindfulExpiryPresentation
import com.orbit.launcher.mindful.MindfulTimerPolicy
import com.orbit.launcher.mindful.MindfulTimerSession
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.BatteryStatusInfo
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.LocalSystemSignalsSource
import com.orbit.launcher.smartspace.NextAlarmInfo
import com.orbit.launcher.smartspace.NotificationCurationSection
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartspaceBoundaryScheduler
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspaceNotificationCurator
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartspaceMindfulKeepActiveTest {

    @Test
    fun smartspaceNotificationStrategySurfacesUpToThreeAppsRankedByPriorityAndCuratesExpansion() {
        val now = 1_700_000_000_000L
        val prefs = OrbitPrefs()

        // 3 Snapchat messages + 1 Webex message + 1 News + 1 Promo -> top 3 apps surface in strict priority order
        val snap3 = ActiveNotificationItem("s3", "com.snapchat.android", "Snapchat", "Maya", "New Snap", now - 1_000L, null, priority = NotificationPriority.COMMUNICATION)
        val snap2 = ActiveNotificationItem("s2", "com.snapchat.android", "Snapchat", "Alex", "New Snap", now - 5_000L, null, priority = NotificationPriority.COMMUNICATION)
        val snap1 = ActiveNotificationItem("s1", "com.snapchat.android", "Snapchat", "Sam", "Typing…", now - 9_000L, null, priority = NotificationPriority.COMMUNICATION)
        val webex = ActiveNotificationItem("w1", "com.cisco.wx2.android", "Webex", "Erin", "Deploy approval needed", now - 15_000L, null, priority = NotificationPriority.COMMUNICATION)
        val news = ActiveNotificationItem("n1", "com.google.android.googlequicksearchbox", "Google", "Top headline", "Breaking news", now, null, priority = NotificationPriority.NEWS)
        val promo = ActiveNotificationItem("p1", "com.costco.app", "Costco", "Weekend deals", "Save $20", now + 1_000L, null, priority = NotificationPriority.PROMO)

        val initialCards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(notifications = listOf(promo, news, snap3, snap2, snap1, webex)),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList()
        )
        val notifCards = initialCards.filterIsInstance<SmartspaceCard.LiveNotificationCard>()
        assertEquals(3, notifCards.size)
        assertEquals("com.snapchat.android", notifCards[0].packageName)
        assertEquals("s3", notifCards[0].key)
        assertEquals(2, notifCards[0].extraCount)
        assertEquals("com.cisco.wx2.android", notifCards[1].packageName)
        assertEquals("w1", notifCards[1].key)
        assertEquals(0, notifCards[1].extraCount)
        assertEquals("com.google.android.googlequicksearchbox", notifCards[2].packageName)

        // Curated expansion orders Important -> News -> Suggested -> Promotions -> Other
        val mixedGmail = listOf(
            ActiveNotificationItem("g_promo", "com.google.android.gm", "Gmail", "Flash sale", "50% off", now, null, priority = NotificationPriority.PROMO),
            ActiveNotificationItem("g_sugg", "com.google.android.gm", "Gmail", "For you", "Weekly picks", now - 1_000L, null, priority = NotificationPriority.SUGGESTED),
            ActiveNotificationItem("g_news", "com.google.android.gm", "Gmail", "Morning Brew", "Market open", now - 2_000L, null, priority = NotificationPriority.NEWS),
            ActiveNotificationItem("g_imp_old", "com.google.android.gm", "Gmail", "Manager", "Q4 review", now - 8_000L, null, priority = NotificationPriority.COMMUNICATION),
            ActiveNotificationItem("g_imp_new", "com.google.android.gm", "Gmail", "HR", "Offer signed", now - 3_000L, null, priority = NotificationPriority.COMMUNICATION)
        )
        val curatedMixed = SmartspaceNotificationCurator.curateForPackage(mixedGmail, "com.google.android.gm")!!
        assertEquals(5, curatedMixed.totalCount)
        assertTrue(curatedMixed.showSectionHeaders)
        assertEquals(
            listOf(
                NotificationCurationSection.IMPORTANT,
                NotificationCurationSection.NEWS,
                NotificationCurationSection.SUGGESTED,
                NotificationCurationSection.PROMOTIONS
            ),
            curatedMixed.groups.map { it.section }
        )
        assertEquals(listOf("g_imp_new", "g_imp_old"), curatedMixed.groups[0].items.map { it.key })

        // Single-category Important app omits redundant section headers for clean scannability
        val curatedSnap = SmartspaceNotificationCurator.curateForPackage(listOf(snap1, snap3, snap2), "com.snapchat.android")!!
        assertFalse(curatedSnap.showSectionHeaders)
        assertEquals(listOf("s3", "s2", "s1"), curatedSnap.groups.single().items.map { it.key })

        // Clearing a single item removes ONLY that item while keeping siblings intact
        val snapOnly = NotificationSnapshot(
            badgeCounts = mapOf("com.snapchat.android" to 3),
            notifications = listOf(snap3, snap2, snap1)
        )
        val afterSingleClear = OrbitNotificationListener.removeFromSnapshot(snapOnly, "s2")
        assertEquals(listOf("s3", "s1"), afterSingleClear.notifications.map { it.key })
        assertEquals(2, afterSingleClear.badgeCounts["com.snapchat.android"])

        // Non-clearable app notification group sets hasAnyClearable=false so no inert X is rendered
        val pinnedOnly = ActiveNotificationItem(
            key = "pin1",
            packageName = "com.work.vpn",
            appLabel = "VPN",
            title = "Connected",
            text = "Protected",
            postTimeMs = now,
            contentIntent = null,
            autoCancel = false,
            isClearable = false
        )
        val pinnedCard = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(notifications = listOf(pinnedOnly)),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList()
        ).filterIsInstance<SmartspaceCard.LiveNotificationCard>().single()
        assertFalse(pinnedCard.hasAnyClearable)

        // Predictive back resolves SMARTSPACE_NOTIF instead of sliding background pager
        assertEquals(
            PredictiveBackTarget.SMARTSPACE_NOTIF,
            BackTargetResolver.resolve(
                BackNavigationState(
                    mindfulOpen = false,
                    paletteOpen = false,
                    popupWidgetOpen = false,
                    folderOpen = false,
                    drawerOpen = false,
                    feedPageEnabled = true,
                    currentPagerItem = 0,
                    smartspaceNotifOpen = true
                )
            )
        )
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

        // Up to 3 distinct apps surface as swipeable notification cards (Slack first with +1, then WhatsApp)
        val notifCards = cards.filterIsInstance<SmartspaceCard.LiveNotificationCard>()
        assertEquals(2, notifCards.size)
        assertEquals("com.slack", notifCards[0].packageName)
        assertEquals(1, notifCards[0].extraCount)
        assertEquals("com.whatsapp", notifCards[1].packageName)
        assertEquals(0, notifCards[1].extraCount)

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
        // Accessibility off -> always trigger reliably when not on Orbit Home
        assertTrue(
            MindfulTimerPolicy.shouldTriggerAlert(
                sessionPackage = "com.instagram.android",
                foregroundPackage = null,
                accessibilityEnabled = false,
                homeVisible = false
            )
        )
        // User is already back on Orbit Home -> never interrupt even if Accessibility is off
        assertFalse(
            MindfulTimerPolicy.shouldTriggerAlert(
                sessionPackage = "com.instagram.android",
                foregroundPackage = null,
                accessibilityEnabled = false,
                homeVisible = true
            )
        )
    }

    @Test
    fun mindfulTimerPolicyPrefersBlurOverlayOverNotification() {
        // When Display Over Other Apps is granted -> always blur the active app directly (zero notification)
        assertEquals(
            MindfulExpiryPresentation.BLUR_OVERLAY,
            MindfulTimerPolicy.chooseExpiryPresentation(
                canDrawOverlays = true,
                autoReturnHome = false,
                accessibilityEnabled = false
            )
        )
        assertEquals(
            MindfulExpiryPresentation.BLUR_OVERLAY,
            MindfulTimerPolicy.chooseExpiryPresentation(
                canDrawOverlays = true,
                autoReturnHome = true,
                accessibilityEnabled = true
            )
        )
        // Without overlay permission, Auto-Return Home + Accessibility falls back cleanly to Home sheet
        assertEquals(
            MindfulExpiryPresentation.AUTO_RETURN_HOME,
            MindfulTimerPolicy.chooseExpiryPresentation(
                canDrawOverlays = false,
                autoReturnHome = true,
                accessibilityEnabled = true
            )
        )
        // Only falls back to notification when neither overlay permission nor auto-return Home is active
        assertEquals(
            MindfulExpiryPresentation.FALLBACK_NOTIFICATION,
            MindfulTimerPolicy.chooseExpiryPresentation(
                canDrawOverlays = false,
                autoReturnHome = false,
                accessibilityEnabled = false
            )
        )
    }

    @Test
    fun mindfulTimerPolicyAwayResetAndForegroundInterception() {
        val now = 1_700_000_000_000L
        val orbitPkg = "com.orbit.launcher"
        val igPkg = "com.instagram.android"
        val threadsPkg = "com.instagram.barcelona"
        val mindful = setOf(igPkg, threadsPkg)

        // 1. 60-second away grace boundary
        assertFalse(MindfulTimerPolicy.isAwayGraceExpired(leftAtMs = 0L, nowMs = now))
        assertFalse(MindfulTimerPolicy.isAwayGraceExpired(leftAtMs = now - 59_999L, nowMs = now))
        assertTrue(MindfulTimerPolicy.isAwayGraceExpired(leftAtMs = now - 60_000L, nowMs = now))
        assertTrue(MindfulTimerPolicy.isAwayGraceExpired(leftAtMs = now - 120_000L, nowMs = now))

        val igSession = MindfulTimerSession(
            packageName = igPkg,
            appLabel = "Instagram",
            durationMinutes = 5,
            startedAtMs = now - 120_000L,
            expiresAtMs = now + 180_000L
        )

        // 2. Deep-linking from Instagram to Threads -> Threads is mindful with no active session/pass -> intercept!
        assertTrue(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = threadsPkg,
                orbitPackage = orbitPkg,
                mindfulPackages = mindful,
                activeSession = igSession,
                sessionLeftAtMs = now,
                untimedPassPackage = null,
                untimedPassLeftAtMs = 0L,
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now
            )
        )

        // 3. Non-mindful app or Orbit itself -> never intercept
        assertFalse(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = "com.google.android.gm",
                orbitPackage = orbitPkg,
                mindfulPackages = mindful,
                activeSession = igSession,
                sessionLeftAtMs = now,
                untimedPassPackage = null,
                untimedPassLeftAtMs = 0L,
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now
            )
        )
        assertFalse(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = orbitPkg,
                orbitPackage = orbitPkg,
                mindfulPackages = mindful,
                activeSession = null,
                sessionLeftAtMs = 0L,
                untimedPassPackage = null,
                untimedPassLeftAtMs = 0L,
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now
            )
        )

        // 4. Returning to Instagram after < 60s away -> smoothly resume remaining timer (no re-prompt)
        assertFalse(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = igPkg,
                orbitPackage = orbitPkg,
                mindfulPackages = mindful,
                activeSession = igSession,
                sessionLeftAtMs = now - 30_000L,
                untimedPassPackage = null,
                untimedPassLeftAtMs = 0L,
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now
            )
        )

        // 5. Returning to Instagram after >= 60s away -> session expired via away cooldown -> fresh Mindful Pause!
        assertTrue(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = igPkg,
                orbitPackage = orbitPkg,
                mindfulPackages = mindful,
                activeSession = igSession,
                sessionLeftAtMs = now - 60_000L,
                untimedPassPackage = null,
                untimedPassLeftAtMs = 0L,
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now
            )
        )

        // 6. Active "Just once" / "Keep using" untimed pass -> allowed while away < 60s, re-prompts once >= 60s away
        assertFalse(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = igPkg,
                orbitPackage = orbitPkg,
                mindfulPackages = mindful,
                activeSession = null,
                sessionLeftAtMs = 0L,
                untimedPassPackage = igPkg,
                untimedPassLeftAtMs = now - 25_000L,
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now
            )
        )
        assertTrue(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = igPkg,
                orbitPackage = orbitPkg,
                mindfulPackages = mindful,
                activeSession = null,
                sessionLeftAtMs = 0L,
                untimedPassPackage = igPkg,
                untimedPassLeftAtMs = now - 65_000L,
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now
            )
        )

        // 7. Keep-Active target app is never interrupted by Mindful Pause
        assertFalse(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = threadsPkg,
                orbitPackage = orbitPkg,
                mindfulPackages = mindful,
                activeSession = null,
                sessionLeftAtMs = 0L,
                untimedPassPackage = null,
                untimedPassLeftAtMs = 0L,
                keepActivePackage = threadsPkg,
                canDrawOverlays = true,
                nowMs = now
            )
        )

        // 8b. Stock system launcher / Recents overview -> never intercepted by Mindful Pause
        assertFalse(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = "com.google.android.apps.nexuslauncher",
                orbitPackage = orbitPkg,
                mindfulPackages = mindful + "com.google.android.apps.nexuslauncher",
                activeSession = null,
                sessionLeftAtMs = 0L,
                untimedPassPackage = null,
                untimedPassLeftAtMs = 0L,
                keepActivePackage = null,
                canDrawOverlays = true,
                nowMs = now
            )
        )

        // 8. Without Display Over Other Apps permission -> never attempts overlay interception
        assertFalse(
            MindfulTimerPolicy.shouldInterceptForegroundApp(
                foregroundPackage = threadsPkg,
                orbitPackage = orbitPkg,
                mindfulPackages = mindful,
                activeSession = null,
                sessionLeftAtMs = 0L,
                untimedPassPackage = null,
                untimedPassLeftAtMs = 0L,
                keepActivePackage = null,
                canDrawOverlays = false,
                nowMs = now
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

    @Test
    fun keepActiveBoundarySchedulerAlignsToMinuteRolloverAndPulseDueTime() {
        val now = 1_700_000_000_000L
        assertEquals("0m left", KeepActivePolicy.formatRemainingMinutesLabel(0L))
        assertEquals("<1m left", KeepActivePolicy.formatRemainingMinutesLabel(45_000L))
        assertEquals("1m left", KeepActivePolicy.formatRemainingMinutesLabel(60_000L))
        assertEquals("3m left", KeepActivePolicy.formatRemainingMinutesLabel(125_000L))

        val session = KeepActiveSession(
            packageName = "com.cisco.wx2.android",
            appLabel = "Webex",
            durationMinutes = 15,
            pulseIntervalMinutes = 2,
            microScrollEnabled = true,
            startedAtMs = now - 30_000L,
            expiresAtMs = now + 125_000L, // 2m 5s remaining -> flips from 3m to 2m in 5s (+50ms cushion)
            lastPulseAtMs = now - 30_000L, // next pulse in 90s
            status = KeepActiveStatus.RUNNING
        )

        // Minute rollover (5_050ms) comes before pulse (90_000ms)
        assertEquals(
            5_050L,
            KeepActivePolicy.computeNextTickDelayMs(
                session = session,
                nowMs = now,
                accessibilityEnabled = true
            )
        )

        // Pulse due in 20s comes before minute rollover (50s) -> wakes at exact 20s pulse boundary
        val pulseSooner = session.copy(
            expiresAtMs = now + 170_000L, // 2m 50s -> minute flip in 50_050ms
            lastPulseAtMs = now - 100_000L // pulse due in 20_000ms
        )
        assertEquals(
            20_000L,
            KeepActivePolicy.computeNextTickDelayMs(
                session = pulseSooner,
                nowMs = now,
                accessibilityEnabled = true
            )
        )

        // While pulse is in flight or session is paused, ignores pulse and waits for minute rollover
        assertEquals(
            50_050L,
            KeepActivePolicy.computeNextTickDelayMs(
                session = pulseSooner,
                nowMs = now,
                pulseInFlight = true,
                accessibilityEnabled = true
            )
        )
        assertEquals(
            50_050L,
            KeepActivePolicy.computeNextTickDelayMs(
                session = pulseSooner.copy(status = KeepActiveStatus.PAUSED_SWITCHED_APP),
                nowMs = now,
                accessibilityEnabled = true
            )
        )

        // Under 1 minute remaining with no earlier pulse -> wakes at exact expiration (45s)
        val finalMinute = session.copy(
            expiresAtMs = now + 45_000L,
            lastPulseAtMs = now
        )
        assertEquals(
            45_000L,
            KeepActivePolicy.computeNextTickDelayMs(
                session = finalMinute,
                nowMs = now,
                accessibilityEnabled = true
            )
        )
    }

    @Test
    fun accessibilityWindowFilterIgnoresPocketShieldAndSystemRotationOverlays() {
        val orbitPkg = "com.orbit.launcher"

        // PocketTouchShieldOverlay & raw FrameLayout overlays from Orbit must NOT trigger app-switch pause
        assertTrue(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = orbitPkg,
                className = "com.orbit.launcher.keepactive.PocketTouchShieldOverlay\$ShieldRootView",
                orbitPackage = orbitPkg
            )
        )
        assertTrue(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = orbitPkg,
                className = "android.widget.FrameLayout",
                orbitPackage = orbitPkg
            )
        )
        // Android framework rotation overlays & Pixel Screen Attention must NOT dismiss Keep-Active shield
        assertTrue(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = "android",
                className = "android.widget.FrameLayout",
                orbitPackage = orbitPkg
            )
        )
        assertTrue(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = "com.google.android.as",
                className = "android.widget.FrameLayout",
                orbitPackage = orbitPkg
            )
        )

        // Stock Pixel Launcher / Recents overview must be ignored so opening Recents never triggers Mindful Pause
        assertTrue(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = "com.google.android.apps.nexuslauncher",
                className = "com.android.quickstep.RecentsActivity",
                orbitPackage = orbitPkg
            )
        )

        // Genuine navigation back to Orbit Home or switching to another app MUST still be observed
        assertFalse(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = orbitPkg,
                className = "com.orbit.launcher.LauncherActivity",
                orbitPackage = orbitPkg
            )
        )
        assertFalse(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = "com.cisco.wx2.android",
                className = "com.cisco.wx2.android.MainActivity",
                orbitPackage = orbitPkg
            )
        )
    }
}
