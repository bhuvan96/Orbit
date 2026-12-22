package com.orbit.launcher

import android.content.ComponentName
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.ParkedCarSession
import com.orbit.launcher.core.SmartFolderMode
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
    fun compulsiveCheckDetector_triggersOnBurstIgnoresLongSessionsAndSnoozes() {
        val detector = CompulsiveCheckDetector()
        val orbit = "com.orbit.launcher"
        val ig = "com.instagram.android"
        val hidden = setOf("com.secret.vault/com.secret.vault.Main@0")

        // Check #1 (10s duration) -> left back to orbit
        detector.recordForeground(ig, nowMs = 1_000L, enabled = true, orbitPackage = orbit, hiddenApps = hidden, permanentMindfulPackages = emptySet())
        assertNull(detector.recordForeground(orbit, nowMs = 11_000L, enabled = true, orbitPackage = orbit, hiddenApps = hidden, permanentMindfulPackages = emptySet()))

        // Check #2 (12s duration)
        detector.recordForeground(ig, nowMs = 60_000L, enabled = true, orbitPackage = orbit, hiddenApps = hidden, permanentMindfulPackages = emptySet())
        assertNull(detector.recordForeground(orbit, nowMs = 72_000L, enabled = true, orbitPackage = orbit, hiddenApps = hidden, permanentMindfulPackages = emptySet()))

        // Long intentional session (90s) must NOT count as impulsive check
        detector.recordForeground(ig, nowMs = 120_000L, enabled = true, orbitPackage = orbit, hiddenApps = hidden, permanentMindfulPackages = emptySet())
        detector.recordForeground(orbit, nowMs = 210_000L, enabled = true, orbitPackage = orbit, hiddenApps = hidden, permanentMindfulPackages = emptySet())

        // Check #3 (8s duration) -> now 3 quick checks recorded
        detector.recordForeground(ig, nowMs = 250_000L, enabled = true, orbitPackage = orbit, hiddenApps = hidden, permanentMindfulPackages = emptySet())
        detector.recordForeground(orbit, nowMs = 258_000L, enabled = true, orbitPackage = orbit, hiddenApps = hidden, permanentMindfulPackages = emptySet())

        // Opening 4th time within 12m triggers 1-hour auto-mindful!
        val trigger = detector.recordForeground(ig, nowMs = 300_000L, enabled = true, orbitPackage = orbit, hiddenApps = hidden, permanentMindfulPackages = emptySet(), thresholdChecks = 4)
        assertNotNull(trigger)
        assertEquals(ig, trigger!!.packageName)
        assertEquals(4, trigger.checkCount)
        assertTrue(ig in detector.activePackages(nowMs = 305_000L))
        assertNotNull(detector.activeReason(ig, nowMs = 305_000L))

        // Stock system launcher / Recents provider must never trigger Compulsive Check Guard even after rapid checks
        repeat(6) { i ->
            val t = 400_000L + i * 25_000L
            detector.recordForeground("com.google.android.apps.nexuslauncher", t, true, orbit, hidden, emptySet(), 3)
            detector.recordForeground(orbit, t + 4_000L, true, orbit, hidden, emptySet(), 3)
        }
        assertFalse("com.google.android.apps.nexuslauncher" in detector.activePackages(nowMs = 560_000L))

        // Exempt utility app (Settings) must never trigger even after 4 quick opens
        repeat(4) { i ->
            val t = 400_000L + i * 30_000L
            detector.recordForeground("com.android.settings", t, true, orbit, hidden, emptySet(), 3)
            detector.recordForeground(orbit, t + 5_000L, true, orbit, hidden, emptySet(), 3)
        }
        assertFalse("com.android.settings" in detector.activePackages(nowMs = 550_000L))

        // Expires cleanly after 1 hour
        assertTrue(detector.activePackages(nowMs = 300_000L + CompulsiveCheckDetector.AUTO_MINDFUL_DURATION_MS + 1L).isEmpty())

        // Snooze clears active flag & suppresses for 1 hour
        detector.snoozeForOneHour(ig, nowMs = 600_000L)
        assertFalse(ig in detector.activePackages(nowMs = 601_000L))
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
        val prefs = OrbitPrefs(
            parkedCarEnabled = true,
            parkedCarDeviceName = "Hyundai Tucson",
            compulsiveCheckGuardEnabled = true,
            compulsiveCheckThreshold = 9 // clamped to 6
        )

        val json = OrbitBackupManager.encodeBackup(prefs, layout, emptyList(), emptyList())
        val decoded = OrbitBackupManager.decodeBackup(json)
        assertNotNull(decoded)
        assertTrue(decoded!!.prefs.parkedCarEnabled)
        assertEquals("Hyundai Tucson", decoded.prefs.parkedCarDeviceName)
        assertTrue(decoded.prefs.compulsiveCheckGuardEnabled)
        assertEquals(6, decoded.prefs.compulsiveCheckThreshold)

        val decodedFolder = decoded.layout.effectivePages().first().items.first() as WorkspaceItem.Folder
        assertEquals(SmartFolderMode.UNREAD_NOW, decodedFolder.smartMode)
        assertTrue(decodedFolder.isSmartFolder)
    }
}
