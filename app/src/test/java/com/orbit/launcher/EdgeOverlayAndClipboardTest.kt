package com.orbit.launcher

import android.content.ComponentName
import android.content.pm.ApplicationInfo
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppDailyUsage
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.AutoMindfulScope
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.mindful.CompulsiveCheckDetector
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.ParkedCarPolicy
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import com.orbit.launcher.workspace.SmartFolderEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeOverlayAndClipboardTest {

    private fun app(pkg: String, label: String): AppEntry = AppEntry(
        key = AppKey(pkg, "$pkg.Main", 0L),
        label = label,
        normalizedLabel = label.lowercase(),
        initials = label.take(1).lowercase(),
        packageTokens = pkg.split('.'),
        componentName = ComponentName(pkg, "$pkg.Main"),
        profile = ProfileKind.PERSONAL
    )

    private fun notif(
        pkg: String,
        label: String,
        postTimeMs: Long,
        priority: NotificationPriority = NotificationPriority.COMMUNICATION,
        clearable: Boolean = true
    ): ActiveNotificationItem = ActiveNotificationItem(
        key = "n_${pkg}_$postTimeMs",
        packageName = pkg,
        appLabel = label,
        title = "Title",
        text = "Body",
        postTimeMs = postTimeMs,
        contentIntent = null,
        autoCancel = clearable,
        isClearable = clearable,
        priority = priority
    )

    @Test
    fun parkedCarPolicy_matchesCarDevicesFormatsElapsedAndEmitsSmartspaceCard() {
        assertTrue(ParkedCarPolicy.matchesCarDevice("Hyundai Tucson", configuredFilter = ""))
        assertTrue(ParkedCarPolicy.matchesCarDevice("MY CAR BT", configuredFilter = "Tucson", isCarAudioClass = false).not())
        assertTrue(ParkedCarPolicy.matchesCarDevice("Tucson 2025", configuredFilter = "tucson"))
        assertTrue(ParkedCarPolicy.matchesCarDevice("Unknown Headunit", configuredFilter = "", isCarAudioClass = true))
        assertFalse(ParkedCarPolicy.matchesCarDevice("Pixel Buds Pro 2", configuredFilter = "", isCarAudioClass = false))

        assertEquals("Just parked", ParkedCarPolicy.formatParkedElapsed(10_000L, 45_000L))
        assertEquals("18m ago", ParkedCarPolicy.formatParkedElapsed(0L, 18 * 60_000L))
        assertEquals("1h 25m ago", ParkedCarPolicy.formatParkedElapsed(0L, 85 * 60_000L))

        assertNull(ParkedCarPolicy.formatMeterRemaining(0L, 1_000L))
        assertEquals("Meter: 45m left", ParkedCarPolicy.formatMeterRemaining(46 * 60_000L, 60_000L))
        assertEquals("Meter expired!", ParkedCarPolicy.formatMeterRemaining(10_000L, 20_000L))
        assertFalse(ParkedCarPolicy.isMeterUrgent(30 * 60_000L, 0L))
        assertTrue(ParkedCarPolicy.isMeterUrgent(9 * 60_000L, 0L))

        val session = ParkedCarSession(
            parkedAtMs = 100_000L,
            deviceName = "Hyundai Tucson",
            note = "Level 4 Green",
            photoFileName = "pillar_1.jpg",
            meterEndsAtMs = 100_000L + 5 * 60_000L
        )
        val cards = SmartspacePrioritizer.buildCards(
            nowMs = 200_000L,
            prefs = OrbitPrefs(parkedCarEnabled = true),
            notifSnapshot = NotificationSnapshot(),
            calendarEvents = emptyList(),
            media = null,
            btDevices = emptyList(),
            parkedCar = session
        )
        val parkedCard = cards.filterIsInstance<SmartspaceCard.ParkedCarCard>().firstOrNull()
        assertNotNull(parkedCard)
        assertEquals("Hyundai Tucson", parkedCard!!.deviceName)
        assertEquals("Level 4 Green", parkedCard.note)
        assertTrue(parkedCard.hasPhoto)
        assertTrue(parkedCard.meterUrgent)
        assertEquals(1, parkedCard.priorityRank)
    }

    @Test
    fun smartFolderEngine_unreadNowExcludesPromoOngoingAndHiddenAndShowsAllClear() {
        val wa = app("com.whatsapp", "WhatsApp")
        val gmail = app("com.google.gm", "Gmail")
        val promo = app("com.shop.deal", "ShopDeals")
        val secret = app("com.secret.chat", "SecretChat")
        val ongoing = app("com.vpn.client", "VPN")
        val spotify = app("com.spotify.music", "Spotify")
        val allApps = listOf(wa, gmail, promo, secret, ongoing, spotify)
        val hidden = setOf(secret.key.storageKey)

        val snap = NotificationSnapshot(
            notifications = listOf(
                notif("com.whatsapp", "WhatsApp", postTimeMs = 10_000L, priority = NotificationPriority.COMMUNICATION),
                notif("com.google.gm", "Gmail", postTimeMs = 20_000L, priority = NotificationPriority.NORMAL),
                notif("com.shop.deal", "ShopDeals", postTimeMs = 30_000L, priority = NotificationPriority.PROMO),
                notif("com.secret.chat", "SecretChat", postTimeMs = 40_000L, priority = NotificationPriority.COMMUNICATION),
                notif("com.vpn.client", "VPN", postTimeMs = 50_000L, priority = NotificationPriority.NORMAL, clearable = false)
            )
        )

        val resolved = SmartFolderEngine.resolve(
            mode = SmartFolderMode.UNREAD_NOW,
            allApps = allApps,
            hiddenApps = hidden,
            notificationSnapshot = snap,
            launchCounts = mapOf(spotify.key.storageKey to 50),
            recentLaunches = listOf(wa.key.storageKey),
            routineStats = emptyMap(),
            audioConnected = true,
            activeMediaPackage = "com.spotify.music",
            nowMs = 60_000L
        )
        assertEquals(listOf(gmail, wa), resolved.apps)
        assertEquals(2, resolved.badgeCount)

        val cleared = SmartFolderEngine.resolve(
            mode = SmartFolderMode.UNREAD_NOW,
            allApps = allApps,
            hiddenApps = hidden,
            notificationSnapshot = NotificationSnapshot(),
            launchCounts = emptyMap(),
            recentLaunches = emptyList(),
            routineStats = emptyMap(),
            audioConnected = false
        )
        assertTrue(cleared.apps.isEmpty())
        assertEquals("All Clear ✓", cleared.emptyLabel)
        assertEquals(0, cleared.badgeCount)

        val audioFolder = SmartFolderEngine.resolve(
            mode = SmartFolderMode.AUDIO_MEDIA,
            allApps = allApps,
            hiddenApps = hidden,
            notificationSnapshot = snap,
            launchCounts = emptyMap(),
            recentLaunches = emptyList(),
            routineStats = emptyMap(),
            audioConnected = true,
            activeMediaPackage = "com.spotify.music"
        )
        assertEquals(listOf(spotify), audioFolder.apps)
    }

    @Test
    fun compulsiveCheckDetector_requiresUsageAccessHonorsScopeExemptionsAndIgnoreToday() {
        val detector = CompulsiveCheckDetector()
        val orbit = "com.orbit.launcher"
        val ig = "com.instagram.android"
        val hidden = setOf("com.secret.vault/com.secret.vault.Main@0")
        val dayStart = java.util.Calendar.getInstance().apply {
            set(2025, 0, 15, 10, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis

        // Defaults: 30m limit, DISTRACTION_APPS scope
        assertEquals(30, OrbitPrefs().autoMindfulDailyLimitMinutes)
        assertEquals(30, CompulsiveCheckDetector.DEFAULT_DAILY_LIMIT_MINUTES)
        assertEquals(AutoMindfulScope.DISTRACTION_APPS, OrbitPrefs().autoMindfulScope)

        // Missing Usage Access (null todayUsageMs) must NEVER trigger a pause
        assertNull(
            detector.evaluateForLaunch(
                packageName = ig,
                todayUsageMs = null,
                dailyLimitMinutes = 30,
                enabled = true,
                orbitPackage = orbit,
                hiddenApps = hidden,
                permanentMindfulPackages = emptySet(),
                nowMs = dayStart + 10_000L
            )
        )

        // Under daily limit (20m < 30m) must NOT pause
        assertNull(
            detector.evaluateForLaunch(
                packageName = ig,
                todayUsageMs = 20 * 60_000L,
                dailyLimitMinutes = 30,
                enabled = true,
                orbitPackage = orbit,
                hiddenApps = hidden,
                permanentMindfulPackages = emptySet(),
                nowMs = dayStart + 400_000L
            )
        )

        // 15m option triggers once 16m is spent in a distraction app today
        val fifteenMinReason = detector.evaluateForLaunch(
            packageName = ig,
            todayUsageMs = 16 * 60_000L,
            dailyLimitMinutes = 15,
            enabled = true,
            orbitPackage = orbit,
            hiddenApps = hidden,
            permanentMindfulPackages = emptySet(),
            nowMs = dayStart + 450_000L
        )
        assertNotNull(fifteenMinReason)
        assertTrue(fifteenMinReason!!.contains("16m") && fifteenMinReason.contains("15m"))

        // 35m in Instagram (>= 30m default limit) triggers Auto-Mindful via Usage Access
        val overLimitReason = detector.evaluateForLaunch(
            packageName = ig,
            todayUsageMs = 35 * 60_000L,
            dailyLimitMinutes = 30,
            enabled = true,
            orbitPackage = orbit,
            hiddenApps = hidden,
            permanentMindfulPackages = emptySet(),
            nowMs = dayStart + 500_000L
        )
        assertNotNull(overLimitReason)
        assertTrue(overLimitReason!!.contains("35m") && overLimitReason.contains("30m"))
        assertTrue(ig in detector.activePackages(nowMs = dayStart + 505_000L))

        // DISTRACTION_APPS scope includes CATEGORY_SOCIAL/VIDEO/GAME and excludes productivity/unknown apps
        val bankPkg = "com.example.bank"
        assertNull(
            detector.evaluateForLaunch(
                packageName = bankPkg,
                todayUsageMs = 90 * 60_000L,
                dailyLimitMinutes = 30,
                enabled = true,
                orbitPackage = orbit,
                hiddenApps = hidden,
                permanentMindfulPackages = emptySet(),
                scope = AutoMindfulScope.DISTRACTION_APPS,
                appCategory = ApplicationInfo.CATEGORY_PRODUCTIVITY,
                nowMs = dayStart + 506_000L
            )
        )
        assertNotNull(
            detector.evaluateForLaunch(
                packageName = "com.example.game",
                todayUsageMs = 40 * 60_000L,
                dailyLimitMinutes = 30,
                enabled = true,
                orbitPackage = orbit,
                hiddenApps = hidden,
                permanentMindfulPackages = emptySet(),
                scope = AutoMindfulScope.DISTRACTION_APPS,
                appCategory = ApplicationInfo.CATEGORY_GAME,
                nowMs = dayStart + 507_000L
            )
        )
        assertNotNull(
            detector.evaluateForLaunch(
                packageName = "com.example.video",
                todayUsageMs = 40 * 60_000L,
                dailyLimitMinutes = 30,
                enabled = true,
                orbitPackage = orbit,
                hiddenApps = hidden,
                permanentMindfulPackages = emptySet(),
                scope = AutoMindfulScope.DISTRACTION_APPS,
                appCategory = ApplicationInfo.CATEGORY_VIDEO,
                nowMs = dayStart + 508_000L
            )
        )
        // ALL_NON_UTILITY includes non-exempt productivity apps
        assertNotNull(
            detector.evaluateForLaunch(
                packageName = bankPkg,
                todayUsageMs = 90 * 60_000L,
                dailyLimitMinutes = 30,
                enabled = true,
                orbitPackage = orbit,
                hiddenApps = hidden,
                permanentMindfulPackages = emptySet(),
                scope = AutoMindfulScope.ALL_NON_UTILITY,
                appCategory = ApplicationInfo.CATEGORY_PRODUCTIVITY,
                nowMs = dayStart + 509_000L
            )
        )

        // Core Google Search, Maps, Waze, Settings, and stock launchers must NEVER trigger even under ALL_NON_UTILITY
        for (exemptPkg in listOf(
            "com.google.android.googlequicksearchbox",
            "com.google.android.apps.maps",
            "com.waze",
            "com.android.settings",
            "com.google.android.apps.nexuslauncher"
        )) {
            assertNull(
                "Exempt app $exemptPkg must never auto-pause",
                detector.evaluateForLaunch(
                    packageName = exemptPkg,
                    todayUsageMs = 120 * 60_000L,
                    dailyLimitMinutes = 30,
                    enabled = true,
                    orbitPackage = orbit,
                    hiddenApps = hidden,
                    permanentMindfulPackages = emptySet(),
                    scope = AutoMindfulScope.ALL_NON_UTILITY,
                    nowMs = dayStart + 510_000L
                )
            )
        }

        // User-exempted apps never trigger
        assertNull(
            detector.evaluateForLaunch(
                packageName = ig,
                todayUsageMs = 120 * 60_000L,
                dailyLimitMinutes = 30,
                enabled = true,
                orbitPackage = orbit,
                hiddenApps = hidden,
                permanentMindfulPackages = emptySet(),
                userExemptPackages = setOf(ig),
                scope = AutoMindfulScope.ALL_NON_UTILITY,
                nowMs = dayStart + 515_000L
            )
        )

        // Ignore today clears active flag & suppresses for the rest of the local day
        detector.ignoreForToday(ig, nowMs = dayStart + 600_000L)
        assertFalse(ig in detector.activePackages(nowMs = dayStart + 601_000L))
        assertNull(
            detector.evaluateForLaunch(
                packageName = ig,
                todayUsageMs = 60 * 60_000L,
                dailyLimitMinutes = 30,
                enabled = true,
                orbitPackage = orbit,
                hiddenApps = hidden,
                permanentMindfulPackages = emptySet(),
                nowMs = dayStart + 4L * 3600_000L
            )
        )

        // Next local calendar day resets ignoreForToday and allows triggering again
        val nextDay = dayStart + 24L * 60 * 60_000L
        assertTrue(detector.activePackages(nowMs = nextDay).isEmpty())
        assertNotNull(
            detector.evaluateForLaunch(
                packageName = ig,
                todayUsageMs = 45 * 60_000L,
                dailyLimitMinutes = 30,
                enabled = true,
                orbitPackage = orbit,
                hiddenApps = hidden,
                permanentMindfulPackages = emptySet(),
                nowMs = nextDay
            )
        )
    }

    @Test
    fun backupManager_roundTripsEdgeOverlayPrefsAndSmartFolder() {
        val smartFolder = WorkspaceItem.Folder(
            id = "smart_1",
            title = "Inbox Zero",
            apps = emptyList(),
            slot = 0,
            spanCols = 2,
            spanRows = 2,
            smartMode = SmartFolderMode.UNREAD_NOW
        )
        val layout = OrbitLayout(pages = listOf(HomePage(id = "page_1", items = listOf(smartFolder))))
        val longPkg = "  " + "a".repeat(140) + "  "
        val prefs = OrbitPrefs(
            parkedCarEnabled = true,
            parkedCarDeviceName = "Hyundai Tucson",
            preferredWeatherPackage = "  com.nothing.weather  ",
            preferredAssistantPackage = longPkg,
            compulsiveCheckGuardEnabled = true,
            compulsiveCheckThreshold = 9, // clamped to 6
            autoMindfulDailyLimitMinutes = 300, // clamped to 60
            autoMindfulScope = AutoMindfulScope.ALL_NON_UTILITY,
            autoMindfulExemptPackages = setOf("  com.example.work  ", " ")
        )

        val json = OrbitBackupManager.encodeBackup(prefs, layout, emptyList(), emptyList())
        val decoded = OrbitBackupManager.decodeBackup(json)
        assertNotNull(decoded)
        assertTrue(decoded!!.prefs.parkedCarEnabled)
        assertEquals("Hyundai Tucson", decoded.prefs.parkedCarDeviceName)
        assertEquals("com.nothing.weather", decoded.prefs.preferredWeatherPackage)
        assertEquals("a".repeat(120), decoded.prefs.preferredAssistantPackage)
        assertTrue(decoded.prefs.compulsiveCheckGuardEnabled)
        assertEquals(6, decoded.prefs.compulsiveCheckThreshold)
        assertEquals(60, decoded.prefs.autoMindfulDailyLimitMinutes)
        assertEquals(AutoMindfulScope.ALL_NON_UTILITY, decoded.prefs.autoMindfulScope)
        assertEquals(setOf("com.example.work"), decoded.prefs.autoMindfulExemptPackages)

        val decodedFolder = decoded.layout.effectivePages().first().items.first() as WorkspaceItem.Folder
        assertEquals(SmartFolderMode.UNREAD_NOW, decodedFolder.smartMode)
        assertTrue(decodedFolder.isSmartFolder)
    }

    @Test
    fun usageAccessSource_dailySnapshotCacheHitsWithinTtlExpiresAndResetsAcrossMidnight() {
        UsageAccessSource.clearCache()
        val noon = java.util.Calendar.getInstance().apply {
            set(2026, 5, 10, 12, 0, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis

        UsageAccessSource.putTodayUsageSnapshotForTest(
            snapshot = mapOf(
                "com.instagram.android" to AppDailyUsage("com.instagram.android", 34 * 60_000L, 6)
            ),
            nowMs = noon
        )

        // Within TTL: hit for recorded package + instant 0m entry for unrecorded package
        val igHit = UsageAccessSource.getCachedTodayUsageForPackage(
            packageName = "com.instagram.android",
            nowMs = noon + 15_000L
        )
        assertNotNull(igHit)
        assertEquals(34 * 60_000L, igHit!!.totalForegroundMs)
        assertEquals(6, igHit.openCount)

        val otherHit = UsageAccessSource.getCachedTodayUsageForPackage(
            packageName = "com.slack",
            nowMs = noon + 15_000L
        )
        assertNotNull(otherHit)
        assertEquals(0L, otherHit!!.totalForegroundMs)

        // Past TTL -> cache miss (returns null)
        assertNull(
            UsageAccessSource.getCachedTodayUsageForPackage(
                packageName = "com.instagram.android",
                nowMs = noon + UsageAccessSource.TODAY_USAGE_CACHE_TTL_MS
            )
        )

        // Across local midnight -> cache miss even if delta < TTL
        val beforeMidnight = java.util.Calendar.getInstance().apply {
            set(2026, 5, 10, 23, 59, 50)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
        UsageAccessSource.putTodayUsageSnapshotForTest(
            snapshot = mapOf(
                "com.instagram.android" to AppDailyUsage("com.instagram.android", 40 * 60_000L, 8)
            ),
            nowMs = beforeMidnight
        )
        assertNull(
            UsageAccessSource.getCachedTodayUsageForPackage(
                packageName = "com.instagram.android",
                nowMs = beforeMidnight + 15_000L
            )
        )

        // clearCache clears active snapshot
        UsageAccessSource.putTodayUsageSnapshotForTest(
            snapshot = mapOf("com.instagram.android" to AppDailyUsage("com.instagram.android", 10_000L, 1)),
            nowMs = noon
        )
        UsageAccessSource.clearCache()
        assertNull(UsageAccessSource.getCachedTodayUsageForPackage("com.instagram.android", noon + 1_000L))
    }
}
