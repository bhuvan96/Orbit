package com.orbit.launcher

import com.orbit.launcher.core.CachedWeatherSnapshot
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.edge.ClipboardIntentAction
import com.orbit.launcher.edge.ClipboardIntentResolver
import com.orbit.launcher.search.ClipKind
import com.orbit.launcher.search.ClipboardItem
import com.orbit.launcher.search.ClipboardVault
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.BatteryStatusInfo
import com.orbit.launcher.smartspace.BluetoothDeviceBattery
import com.orbit.launcher.smartspace.CalendarEventItem
import com.orbit.launcher.smartspace.CatchUpCapsuleEngine
import com.orbit.launcher.smartspace.DepartureCardEngine
import com.orbit.launcher.smartspace.DepartureTriggerReason
import com.orbit.launcher.smartspace.LiveActivityItem
import com.orbit.launcher.smartspace.LiveActivityKind
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.SmartspaceBoundaryScheduler
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar
import java.util.TimeZone

class DigestAndDepartureBriefTest {

    private fun notif(
        pkg: String,
        label: String,
        postTimeMs: Long,
        priority: NotificationPriority = NotificationPriority.NORMAL,
        otpCode: String? = null,
        clearable: Boolean = true
    ): ActiveNotificationItem = ActiveNotificationItem(
        key = "key_${pkg}_$postTimeMs",
        packageName = pkg,
        appLabel = label,
        title = "Title",
        text = "Message",
        postTimeMs = postTimeMs,
        contentIntent = null,
        autoCancel = clearable,
        isClearable = clearable,
        priority = priority,
        otpCode = otpCode
    )

    @Test
    fun catchUpCapsule_capturesDistractionsInWorkFocusWhileVipOtpAndCallsPunchThrough() {
        val now = 1_000_000L
        val prefs = OrbitPrefs(
            catchUpCapsuleEnabled = true,
            digestOnlyPackages = setOf("com.manual.digest"),
            mindfulPackages = setOf("com.mindful.social"),
            catchUpVipPackages = setOf("com.reddit.frontpage"),
            hiddenApps = setOf("com.secret.vault/com.secret.vault.Main|0")
        )
        val notifications = listOf(
            notif("com.promo.shop", "Shop", now - 2_000L, NotificationPriority.PROMO),
            notif("com.promo.shop", "Shop", now - 1_000L, NotificationPriority.PROMO),
            notif("com.whatsapp", "WhatsApp", now - 3_000L, NotificationPriority.LOW), // muted chat
            notif("com.whatsapp", "WhatsApp", now - 500L, NotificationPriority.COMMUNICATION), // direct DM
            notif("com.mindful.social", "Mindful", now - 4_000L, NotificationPriority.COMMUNICATION), // muted during work
            notif("com.instagram.android", "Instagram", now - 1_500L, NotificationPriority.NORMAL), // work distraction
            notif("com.reddit.frontpage", "Reddit", now - 1_200L, NotificationPriority.NORMAL), // VIP override
            notif("com.bank.auth", "Bank", now - 2_000L, NotificationPriority.NORMAL, otpCode = "482910"), // OTP
            notif("com.manual.digest", "Newsletter", now - 6_000L, NotificationPriority.NORMAL),
            notif("com.secret.vault", "Secret", now - 100L, NotificationPriority.COMMUNICATION)
        )

        val workPartition = CatchUpCapsuleEngine.partition(
            notifications = notifications,
            prefs = prefs,
            effectiveFocusMode = FocusMode.WORK,
            nowMs = now
        )

        val urgentPkgs = workPartition.urgentNotifications.map { it.packageName }
        assertTrue(urgentPkgs.contains("com.whatsapp"))
        assertTrue(urgentPkgs.contains("com.reddit.frontpage"))
        assertTrue(urgentPkgs.contains("com.bank.auth"))
        assertFalse(urgentPkgs.contains("com.promo.shop"))
        assertFalse(urgentPkgs.contains("com.mindful.social"))
        assertFalse(urgentPkgs.contains("com.instagram.android"))
        assertFalse(urgentPkgs.contains("com.manual.digest"))
        assertFalse(urgentPkgs.contains("com.secret.vault"))

        assertTrue(workPartition.isFocusCaptureActive)
        assertEquals(6, workPartition.totalCapsuleCount)
        val groupByPkg = workPartition.capsuleGroups.associateBy { it.packageName }
        assertEquals(2, groupByPkg["com.promo.shop"]?.items?.size)
        assertEquals(1, groupByPkg["com.whatsapp"]?.items?.size)
        assertEquals(true, groupByPkg["com.manual.digest"]?.isManualDigest)
        assertEquals(false, groupByPkg["com.promo.shop"]?.isManualDigest)
        assertFalse(groupByPkg.containsKey("com.secret.vault"))

        // Smartspace buildCards suppresses capsule notifications while keeping VIP, OTP & Live Activities
        val live = LiveActivityItem(
            key = "live_uber",
            packageName = "com.ubercab",
            appLabel = "Uber",
            title = "Arriving in 3 min",
            text = "Silver Civic",
            chipText = "3 MIN",
            postTimeMs = now,
            contentIntent = null,
            kind = LiveActivityKind.RIDE
        )
        val cards = SmartspacePrioritizer.buildCards(
            nowMs = now,
            prefs = prefs,
            notifSnapshot = NotificationSnapshot(notifications = notifications, liveActivities = listOf(live)),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            effectiveFocusMode = FocusMode.WORK
        )
        assertTrue(cards.any { it is SmartspaceCard.LiveActivityCard && it.packageName == "com.ubercab" })
        val notifCardPkgs = cards.filterIsInstance<SmartspaceCard.LiveNotificationCard>().map { it.packageName }
        assertTrue(notifCardPkgs.contains("com.bank.auth"))
        assertTrue(notifCardPkgs.contains("com.whatsapp"))
        assertFalse(notifCardPkgs.contains("com.promo.shop"))
        assertFalse(notifCardPkgs.contains("com.instagram.android"))

        // In FocusMode.ALL, only manual digest stays captured
        val allPartition = CatchUpCapsuleEngine.partition(
            notifications = notifications,
            prefs = prefs,
            effectiveFocusMode = FocusMode.ALL,
            nowMs = now
        )
        assertFalse(allPartition.isFocusCaptureActive)
        assertEquals(listOf("com.manual.digest"), allPartition.capsuleGroups.map { it.packageName })
    }

    @Test
    fun clipboardIntentResolver_handlesLinksTempMathAddressCodesAndQrCleanly() {
        fun resolve(text: String) = ClipboardIntentResolver.resolve(
            ClipboardItem(
                id = "clip_test",
                text = text,
                kind = ClipboardVault.classifyClip(text),
                timestampMs = 5_000L
            )
        )

        val dirtyUrl = resolve("https://www.instagram.com/reel/abc/?utm_source=ig_web&fbclid=fb123&igsh=sig9")
        assertNotNull(dirtyUrl)
        val cleanAction = dirtyUrl!!.action as ClipboardIntentAction.CleanAndShare
        assertEquals("https://www.instagram.com/reel/abc/", cleanAction.cleanedUrl)
        assertEquals(3, cleanAction.removedCount)

        val tempF = resolve("72F")
        assertNotNull(tempF)
        assertEquals("22.2°C", (tempF!!.action as ClipboardIntentAction.InstantAnswer).answer)

        val tempC = resolve("22C")
        assertNotNull(tempC)
        assertEquals("71.6°F", (tempC!!.action as ClipboardIntentAction.InstantAnswer).answer)

        val math = resolve("145*1.08")
        assertNotNull(math)
        assertEquals("156.6", (math!!.action as ClipboardIntentAction.InstantAnswer).answer)

        val otp = resolve("482910")
        assertNotNull(otp)
        assertTrue(otp!!.action is ClipboardIntentAction.PinCode)
        assertEquals("482910", (otp.action as ClipboardIntentAction.PinCode).code)

        val orderCode = resolve("ORD-88291")
        assertNotNull(orderCode)
        assertTrue(orderCode!!.action is ClipboardIntentAction.PinCode)

        val addr = resolve("1600 Amphitheatre Pkwy, Mountain View, CA")
        assertNotNull(addr)
        assertTrue(addr!!.action is ClipboardIntentAction.NavigateAddress)

        val cleanUrl = resolve("https://orbit.dev/docs")
        assertNotNull(cleanUrl)
        assertFalse((cleanUrl!!.action as ClipboardIntentAction.ShowQr).isWifi)

        val wifi = resolve("WIFI:T:WPA;S:OrbitNet;P:supersecret;;")
        assertNotNull(wifi)
        assertTrue((wifi!!.action as ClipboardIntentAction.ShowQr).isWifi)
        assertTrue(wifi.title.contains("OrbitNet"))

        // Smartspace ClipboardActionCard emission, dismissal, and TTL boundary
        val clipTime = 10_000L
        val clipItem = ClipboardItem("c1", "72F", ClipKind.TEXT, clipTime)
        val cardsFresh = SmartspacePrioritizer.buildCards(
            nowMs = clipTime + 30_000L,
            prefs = OrbitPrefs(clipboardIntentChipEnabled = true),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            latestClipboardItem = clipItem
        )
        assertTrue(cardsFresh.any { it is SmartspaceCard.ClipboardActionCard && it.title == "22.2°C" })

        val cardsDismissed = SmartspacePrioritizer.buildCards(
            nowMs = clipTime + 30_000L,
            prefs = OrbitPrefs(clipboardIntentChipEnabled = true),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            latestClipboardItem = clipItem,
            dismissedClipboardText = "72F"
        )
        assertTrue(cardsDismissed.none { it is SmartspaceCard.ClipboardActionCard })

        val cardsExpired = SmartspacePrioritizer.buildCards(
            nowMs = clipTime + SmartspacePrioritizer.CLIPBOARD_ACTION_TTL_MS + 1_000L,
            prefs = OrbitPrefs(clipboardIntentChipEnabled = true),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            latestClipboardItem = clipItem
        )
        assertTrue(cardsExpired.none { it is SmartspaceCard.ClipboardActionCard })

        val wakeup = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = clipTime + 1_000L,
            prefs = OrbitPrefs(clipboardIntentChipEnabled = true),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            latestClipboardItem = clipItem
        )
        assertEquals(clipTime + SmartspacePrioritizer.CLIPBOARD_ACTION_TTL_MS + 1L, wakeup)
    }

    @Test
    fun departureCardEngine_triggersOnMorningUnplugAndLocatedEventsOnly() {
        val tz = TimeZone.getTimeZone("UTC")
        fun utcMs(hour: Int, min: Int): Long = Calendar.getInstance(tz).apply {
            set(2026, Calendar.DECEMBER, 20, hour, min, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val prefs = OrbitPrefs(departureCardEnabled = true, weatherUseFahrenheit = true)
        val morningNow = utcMs(8, 10)
        val unpluggedAt = utcMs(8, 2)
        val weather = CachedWeatherSnapshot(
            locationLabel = "Seattle",
            temperatureC = 14.0,
            apparentTempC = 12.0,
            weatherCode = 61,
            precipitationProbPct = 75,
            usAqi = 20,
            isDay = true,
            lat = 47.6,
            lon = -122.3,
            fetchedAtMs = morningNow - 60_000L
        )
        val officeEvent = CalendarEventItem(
            eventId = 101L,
            title = "Design Review",
            startMs = utcMs(9, 0),
            endMs = utcMs(10, 0),
            location = "500 Terry Ave N, Seattle",
            meetingLink = null
        )

        val morningBrief = DepartureCardEngine.evaluate(
            nowMs = morningNow,
            prefs = prefs,
            battery = BatteryStatusInfo(percent = 98, isCharging = false),
            lastUnpluggedAtMs = unpluggedAt,
            btDevices = listOf(BluetoothDeviceBattery("Pixel Watch 5", "AA:BB", 84)),
            weather = weather,
            calendarEvents = listOf(officeEvent),
            timeZone = tz
        )
        assertNotNull(morningBrief)
        assertEquals(DepartureTriggerReason.MORNING_UNPLUG, morningBrief!!.reason)
        assertEquals(98, morningBrief.phoneBatteryPct)
        assertTrue(morningBrief.hasWeatherAlert)
        assertEquals("500 Terry Ave N, Seattle", morningBrief.nextEventLocation)
        assertTrue(morningBrief.summaryLine.contains("Phone 98%"))
        assertTrue(morningBrief.summaryLine.contains("Pixel Watch 5 84%"))
        assertTrue(morningBrief.summaryLine.contains("Rain 75%"))

        // Afternoon unplug does NOT trigger morning unplug
        val afternoonNow = utcMs(15, 10)
        val afternoonBrief = DepartureCardEngine.evaluate(
            nowMs = afternoonNow,
            prefs = prefs,
            battery = BatteryStatusInfo(percent = 80, isCharging = false),
            lastUnpluggedAtMs = utcMs(15, 2),
            btDevices = emptyList(),
            weather = weather.copy(fetchedAtMs = afternoonNow - 10_000L),
            calendarEvents = emptyList(),
            timeZone = tz
        )
        assertNull(afternoonBrief)

        // 15 minutes before located physical event triggers EVENT_DEPARTURE
        val beforeLocated = DepartureCardEngine.evaluate(
            nowMs = utcMs(8, 48),
            prefs = prefs,
            battery = BatteryStatusInfo(percent = 92, isCharging = false),
            lastUnpluggedAtMs = 0L,
            btDevices = emptyList(),
            weather = null,
            calendarEvents = listOf(officeEvent),
            timeZone = tz
        )
        assertNotNull(beforeLocated)
        assertEquals(DepartureTriggerReason.EVENT_DEPARTURE, beforeLocated!!.reason)
        assertEquals("event_101", beforeLocated.triggerId)
        assertEquals("500 Terry Ave N, Seattle", beforeLocated.nextEventLocation)

        // Dismissing triggerId suppresses the card
        val dismissed = DepartureCardEngine.evaluate(
            nowMs = utcMs(8, 48),
            prefs = prefs,
            battery = BatteryStatusInfo(percent = 92, isCharging = false),
            lastUnpluggedAtMs = 0L,
            btDevices = emptyList(),
            weather = null,
            calendarEvents = listOf(officeEvent),
            dismissedTriggerId = "event_101",
            timeZone = tz
        )
        assertNull(dismissed)

        // Virtual meeting link does NOT trigger physical departure
        val virtualEvent = CalendarEventItem(
            eventId = 202L,
            title = "Standup",
            startMs = utcMs(14, 0),
            endMs = utcMs(14, 30),
            location = "https://meet.google.com/abc-defg-hij",
            meetingLink = null
        )
        assertFalse(DepartureCardEngine.isPhysicalLocation(virtualEvent.location))
        val virtualBrief = DepartureCardEngine.evaluate(
            nowMs = utcMs(13, 50),
            prefs = prefs,
            battery = null,
            lastUnpluggedAtMs = 0L,
            btDevices = emptyList(),
            weather = null,
            calendarEvents = listOf(virtualEvent),
            timeZone = tz
        )
        assertNull(virtualBrief)

        // SmartspaceBoundaryScheduler computes exact 15m lead wakeup for physical event
        val wakeup = SmartspaceBoundaryScheduler.nextWakeupMs(
            nowMs = utcMs(8, 30),
            prefs = prefs.copy(smartspaceShowCalendar = false),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = listOf(officeEvent),
            timeZone = tz
        )
        assertEquals(utcMs(8, 45) + 1L, wakeup)

        // Backup manager preserves & sanitizes catchUpVipPackages
        val rawJson = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(catchUpVipPackages = setOf(" com.vip.one ", "", "com.vip.two")),
            layout = OrbitLayout(),
            notes = emptyList(),
            snippets = emptyList(),
            nowMs = 1_000L
        )
        val decoded = OrbitBackupManager.decodeBackup(rawJson)
        assertNotNull(decoded)
        assertEquals(setOf("com.vip.one", "com.vip.two"), decoded!!.prefs.catchUpVipPackages)
    }
}
