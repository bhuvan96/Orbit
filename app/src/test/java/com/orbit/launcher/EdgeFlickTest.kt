package com.orbit.launcher

import android.content.ComponentName
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.edge.EdgeFlickPolicy
import com.orbit.launcher.edge.EdgeSide
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeFlickTest {

    private fun app(pkg: String, label: String): AppEntry = AppEntry(
        key = AppKey(pkg, "$pkg.MainActivity", 0L),
        label = label,
        normalizedLabel = label.lowercase(),
        initials = label.take(1).lowercase(),
        packageTokens = pkg.split('.'),
        componentName = ComponentName(pkg, "$pkg.MainActivity"),
        profile = ProfileKind.PERSONAL
    )

    private fun notif(
        pkg: String,
        label: String,
        postTimeMs: Long,
        otp: String?,
        priority: NotificationPriority = NotificationPriority.COMMUNICATION
    ): ActiveNotificationItem = ActiveNotificationItem(
        key = "key_${pkg}_$postTimeMs",
        packageName = pkg,
        appLabel = label,
        title = label,
        text = "Code: ${otp ?: "none"}",
        postTimeMs = postTimeMs,
        contentIntent = null,
        priority = priority,
        otpCode = otp
    )

    @Test
    fun shouldShowHandle_respectsAllGuardFlags() {
        // Happy path
        assertTrue(
            EdgeFlickPolicy.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                screenInteractive = true,
                keyguardLocked = false,
                orbitHomeVisible = false,
                panelOpen = false,
                isLandscape = false,
                hideInLandscape = true
            )
        )

        // Disabled by preference
        assertFalse(
            EdgeFlickPolicy.shouldShowHandle(
                enabled = false,
                canDrawOverlays = true,
                screenInteractive = true,
                keyguardLocked = false,
                orbitHomeVisible = false,
                panelOpen = false,
                isLandscape = false,
                hideInLandscape = true
            )
        )

        // Missing overlay permission
        assertFalse(
            EdgeFlickPolicy.shouldShowHandle(
                enabled = true,
                canDrawOverlays = false,
                screenInteractive = true,
                keyguardLocked = false,
                orbitHomeVisible = false,
                panelOpen = false,
                isLandscape = false,
                hideInLandscape = true
            )
        )

        // Screen off
        assertFalse(
            EdgeFlickPolicy.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                screenInteractive = false,
                keyguardLocked = false,
                orbitHomeVisible = false,
                panelOpen = false,
                isLandscape = false,
                hideInLandscape = true
            )
        )

        // Keyguard locked
        assertFalse(
            EdgeFlickPolicy.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                screenInteractive = true,
                keyguardLocked = true,
                orbitHomeVisible = false,
                panelOpen = false,
                isLandscape = false,
                hideInLandscape = true
            )
        )

        // Hidden on Orbit Home
        assertFalse(
            EdgeFlickPolicy.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                screenInteractive = true,
                keyguardLocked = false,
                orbitHomeVisible = true,
                panelOpen = false,
                isLandscape = false,
                hideInLandscape = true
            )
        )

        // Hidden while Edge Panel itself is open
        assertFalse(
            EdgeFlickPolicy.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                screenInteractive = true,
                keyguardLocked = false,
                orbitHomeVisible = false,
                panelOpen = true,
                isLandscape = false,
                hideInLandscape = true
            )
        )

        // Landscape hidden when hideInLandscape=true, visible when hideInLandscape=false
        assertFalse(
            EdgeFlickPolicy.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                screenInteractive = true,
                keyguardLocked = false,
                orbitHomeVisible = false,
                panelOpen = false,
                isLandscape = true,
                hideInLandscape = true
            )
        )
        assertTrue(
            EdgeFlickPolicy.shouldShowHandle(
                enabled = true,
                canDrawOverlays = true,
                screenInteractive = true,
                keyguardLocked = false,
                orbitHomeVisible = false,
                panelOpen = false,
                isLandscape = true,
                hideInLandscape = false
            )
        )
    }

    @Test
    fun computeHandleY_clampsAndRespectsInsets() {
        val screenH = 2400
        val handleH = 200
        val topInset = 120
        val bottomInset = 96

        val minY = EdgeFlickPolicy.computeHandleY(screenH, handleH, verticalPercent = -10, topInset, bottomInset)
        val maxY = EdgeFlickPolicy.computeHandleY(screenH, handleH, verticalPercent = 120, topInset, bottomInset)
        val midY = EdgeFlickPolicy.computeHandleY(screenH, handleH, verticalPercent = 50, topInset, bottomInset)

        assertTrue(minY >= topInset)
        assertTrue(maxY <= screenH - bottomInset - handleH)
        assertTrue(midY in minY..maxY)
        assertTrue(minY < midY && midY < maxY)
    }

    @Test
    fun isInwardFlick_detectsRightAndLeftDirectionWithSlopGuard() {
        val threshold = 48f

        // Valid inward flick from RIGHT (negative dx) and LEFT (positive dx)
        assertTrue(EdgeFlickPolicy.isInwardFlick(EdgeSide.RIGHT, dxPx = -64f, dyPx = 10f, minFlickPx = threshold))
        assertTrue(EdgeFlickPolicy.isInwardFlick(EdgeSide.LEFT, dxPx = 64f, dyPx = -10f, minFlickPx = threshold))

        // Outward swipe ignored
        assertFalse(EdgeFlickPolicy.isInwardFlick(EdgeSide.RIGHT, dxPx = 80f, dyPx = 0f, minFlickPx = threshold))
        assertFalse(EdgeFlickPolicy.isInwardFlick(EdgeSide.LEFT, dxPx = -80f, dyPx = 0f, minFlickPx = threshold))

        // Mostly vertical drag ignored
        assertFalse(EdgeFlickPolicy.isInwardFlick(EdgeSide.RIGHT, dxPx = -55f, dyPx = 70f, minFlickPx = threshold))

        // Below minimum distance ignored
        assertFalse(EdgeFlickPolicy.isInwardFlick(EdgeSide.RIGHT, dxPx = -30f, dyPx = 0f, minFlickPx = threshold))
    }

    @Test
    fun selectFreshOtp_picksNewestFreshNonHiddenNonPromoAndFormatsSixDigits() {
        val now = 1_750_000_000_000L
        val hiddenPkg = "com.secret.bank"
        val hiddenKey = "$hiddenPkg/$hiddenPkg.MainActivity@0"
        val expiredTime = now - SmartspacePrioritizer.OTP_URGENT_WINDOW_MS - 1_000L

        val snap = NotificationSnapshot(
            notifications = listOf(
                notif(hiddenPkg, "Secret Bank", now - 2_000L, "111222"),
                notif("com.promo.shop", "ShopPromo", now - 1_000L, "999888", NotificationPriority.PROMO),
                notif("com.expired.sms", "Messages", expiredTime, "777666"),
                notif("com.messages.older", "Messages", now - 15_000L, "123456"),
                notif("com.messages.newer", "WhatsApp", now - 5_000L, "482910")
            )
        )

        val picked = EdgeFlickPolicy.selectFreshOtp(snap, setOf(hiddenKey), now)
        assertNotNull(picked)
        assertEquals("482910", picked?.otpCode)
        assertEquals("482 910", EdgeFlickPolicy.formatOtpCodeSpaced(picked!!.otpCode!!))
        assertEquals("12345678", EdgeFlickPolicy.formatOtpCodeSpaced(" 12345678 "))

        // Only hidden/promo/expired -> null
        val none = EdgeFlickPolicy.selectFreshOtp(
            NotificationSnapshot(notifications = snap.notifications.take(3)),
            setOf(hiddenKey),
            now
        )
        assertNull(none)
    }

    @Test
    fun resolveQuickApps_preservesPinnedOrderDedupesFillsPredictedAndExcludesHiddenAndForeground() {
        val notes = app("com.notes", "Notes")
        val music = app("com.music", "Music")
        val calc = app("com.calc", "Calculator")
        val chrome = app("com.chrome", "Chrome")
        val slack = app("com.slack", "Slack")
        val secret = app("com.vault", "Secret")
        val currentFg = app("com.active.app", "ActiveApp")

        val allApps = listOf(notes, music, calc, chrome, slack, secret, currentFg)
        val pinnedKeys = listOf(
            music.key.storageKey,
            secret.key.storageKey,     // hidden -> skipped
            currentFg.key.storageKey,  // foreground -> skipped
            notes.key.storageKey,
            music.key.storageKey       // duplicate -> skipped
        )
        val predicted = listOf(
            notes, // already pinned -> deduped
            chrome,
            slack,
            calc
        )

        val resolved = EdgeFlickPolicy.resolveQuickApps(
            allApps = allApps,
            pinnedKeys = pinnedKeys,
            predicted = predicted,
            hiddenApps = setOf(secret.key.storageKey),
            currentForegroundPackage = currentFg.key.packageName,
            limit = 5
        )

        assertEquals(listOf(music, notes, chrome, slack, calc), resolved)
    }

    @Test
    fun accessibilityFilter_ignoresEdgeFlickViews() {
        assertTrue(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = "com.orbit.launcher",
                className = "com.orbit.launcher.edge.EdgeFlickHandleView",
                orbitPackage = "com.orbit.launcher"
            )
        )
        assertTrue(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = "com.orbit.launcher",
                className = "com.orbit.launcher.edge.EdgeFlickPanelRootView",
                orbitPackage = "com.orbit.launcher"
            )
        )
    }

    @Test
    fun backupManager_roundTripsAndSanitizesEdgeFlickPrefs() {
        val prefs = OrbitPrefs(
            edgeFlickEnabled = true,
            edgeFlickSide = EdgeSide.LEFT,
            edgeFlickVerticalPercent = 180,
            edgeFlickHeightDp = 999,
            edgeFlickOpacityPercent = 5,
            edgeFlickHideInLandscape = false,
            edgeFlickPinnedApps = listOf(
                "com.a/Main@0",
                "com.a/Main@0",
                " ",
                "com.b/Main@0",
                "com.c/Main@0",
                "com.d/Main@0",
                "com.e/Main@0",
                "com.f/Main@0"
            )
        )

        val json = OrbitBackupManager.encodeBackup(prefs, OrbitLayout(), emptyList())
        val decoded = OrbitBackupManager.decodeBackup(json)
        assertNotNull(decoded)
        val safe = decoded!!.prefs

        assertTrue(safe.edgeFlickEnabled)
        assertEquals(EdgeSide.LEFT, safe.edgeFlickSide)
        assertEquals(EdgeFlickPolicy.MAX_VERTICAL_PERCENT, safe.edgeFlickVerticalPercent)
        assertEquals(EdgeFlickPolicy.MAX_HEIGHT_DP, safe.edgeFlickHeightDp)
        assertEquals(EdgeFlickPolicy.MIN_OPACITY_PERCENT, safe.edgeFlickOpacityPercent)
        assertFalse(safe.edgeFlickHideInLandscape)
        assertEquals(
            listOf("com.a/Main@0", "com.b/Main@0", "com.c/Main@0", "com.d/Main@0", "com.e/Main@0"),
            safe.edgeFlickPinnedApps
        )
    }
}
