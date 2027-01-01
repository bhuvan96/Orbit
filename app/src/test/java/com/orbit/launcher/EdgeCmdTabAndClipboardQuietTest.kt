package com.orbit.launcher

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.net.Uri
import android.os.Looper
import android.os.PersistableBundle
import android.os.SystemClock
import android.view.MotionEvent
import androidx.test.core.app.ApplicationProvider
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.edge.AppSwitchTracker
import com.orbit.launcher.edge.EdgeFlickHandleView
import com.orbit.launcher.edge.EdgeFlickPolicy
import com.orbit.launcher.edge.EdgeHandleGesture
import com.orbit.launcher.edge.EdgeSide
import com.orbit.launcher.search.ClipboardVault
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class EdgeCmdTabAndClipboardQuietTest {

    @Test
    fun classifyHandleSwipe_acceptsStraightUpWithOutwardBezelDriftAndShortUpwardFlick() {
        val threshold = 48f

        // Straight up with generous outward bezel wobble on both edges.
        assertEquals(
            EdgeHandleGesture.CMD_TAB_PREVIOUS,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.RIGHT, dxPx = 24f, dyPx = -60f, minFlickPx = threshold)
        )
        assertEquals(
            EdgeHandleGesture.CMD_TAB_PREVIOUS,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.LEFT, dxPx = -24f, dyPx = -60f, minFlickPx = threshold)
        )

        // Short crisp upward flick matching ACTION_UP release threshold (0.72f).
        assertEquals(
            EdgeHandleGesture.CMD_TAB_PREVIOUS,
            EdgeFlickPolicy.classifyHandleSwipe(
                EdgeSide.RIGHT,
                dxPx = 0f,
                dyPx = -30f,
                minFlickPx = threshold * 0.72f
            )
        )

        // Horizontal inward flick still opens panel; downward does nothing; disabled returns NONE.
        assertEquals(
            EdgeHandleGesture.OPEN_PANEL,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.RIGHT, dxPx = -64f, dyPx = 0f, minFlickPx = threshold)
        )
        assertEquals(
            EdgeHandleGesture.NONE,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.RIGHT, dxPx = 0f, dyPx = 64f, minFlickPx = threshold)
        )
        assertEquals(
            EdgeHandleGesture.NONE,
            EdgeFlickPolicy.classifyHandleSwipe(
                EdgeSide.RIGHT,
                dxPx = 24f,
                dyPx = -60f,
                minFlickPx = threshold,
                cmdTabEnabled = false
            )
        )
    }

    @Test
    fun edgeHandleView_dispatchesOnCmdTabOnUpwardSwipe() {
        val app = ApplicationProvider.getApplicationContext<OrbitApp>()
        var triggered = 0
        var cmdTabbed = 0
        val handle = EdgeFlickHandleView(
            context = app,
            onTrigger = { triggered++ },
            onCmdTab = { cmdTabbed++ }
        )

        val downTime = SystemClock.uptimeMillis()
        val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, 100f, 300f, 0)
        val move = MotionEvent.obtain(downTime, downTime + 25L, MotionEvent.ACTION_MOVE, 110f, 220f, 0)
        val up = MotionEvent.obtain(downTime, downTime + 50L, MotionEvent.ACTION_UP, 112f, 210f, 0)
        try {
            assertTrue(handle.onTouchEvent(down))
            assertTrue(handle.onTouchEvent(move))
            assertTrue(handle.onTouchEvent(up))
        } finally {
            down.recycle()
            move.recycle()
            up.recycle()
        }

        assertEquals(1, cmdTabbed)
        assertEquals(0, triggered)
    }

    @Test
    fun edgeHandleView_ignoresTapAndOpensOnlyOnInwardSwipe() {
        val app = ApplicationProvider.getApplicationContext<OrbitApp>()
        var triggered = 0
        var cmdTabbed = 0
        val handle = EdgeFlickHandleView(
            context = app,
            onTrigger = { triggered++ },
            onCmdTab = { cmdTabbed++ }
        )

        fun sendGesture(startX: Float, startY: Float, endX: Float, endY: Float, includeMove: Boolean = true) {
            val downTime = SystemClock.uptimeMillis()
            val down = MotionEvent.obtain(downTime, downTime, MotionEvent.ACTION_DOWN, startX, startY, 0)
            val move = if (includeMove) {
                MotionEvent.obtain(downTime, downTime + 25L, MotionEvent.ACTION_MOVE, endX, endY, 0)
            } else {
                null
            }
            val up = MotionEvent.obtain(downTime, downTime + 50L, MotionEvent.ACTION_UP, endX, endY, 0)
            try {
                assertTrue(handle.onTouchEvent(down))
                if (move != null) assertTrue(handle.onTouchEvent(move))
                assertTrue(handle.onTouchEvent(up))
            } finally {
                down.recycle()
                move?.recycle()
                up.recycle()
            }
        }

        // Right edge: direct tap and tiny accidental jitter do nothing.
        sendGesture(100f, 300f, 100f, 300f, includeMove = false)
        sendGesture(100f, 300f, 96f, 302f, includeMove = true)
        assertEquals(0, triggered)
        assertEquals(0, cmdTabbed)

        // Right edge: inward swipe left opens the panel.
        sendGesture(100f, 300f, 30f, 300f, includeMove = true)
        assertEquals(1, triggered)
        assertEquals(0, cmdTabbed)

        // Left edge: direct tap does nothing; inward swipe right opens the panel.
        handle.applyVisuals(OrbitTheme.resolve(app), EdgeSide.LEFT, 52, cmdTabEnabled = true)
        sendGesture(20f, 300f, 20f, 300f, includeMove = false)
        assertEquals(1, triggered)
        assertEquals(0, cmdTabbed)

        sendGesture(20f, 300f, 90f, 300f, includeMove = true)
        assertEquals(2, triggered)
        assertEquals(0, cmdTabbed)
    }

    @Test
    fun appSwitchTracker_backfillPreviousAppWorksEvenAfterNewerTimelineTimestamp() {
        val tracker = AppSwitchTracker()
        val orbitPkg = "com.orbit.launcher"

        // Only 1 app present in recent UsageEvents timeline advances lastEventTimestampMs.
        tracker.syncFromTimeline(
            events = listOf("com.google.gm" to 50_000L),
            nowMs = 60_000L,
            orbitPackage = orbitPkg,
            hiddenApps = emptySet()
        )
        assertNull(tracker.previousAppPackage("com.google.gm", emptySet()))

        // Older 24h UsageStats fallback fills previousApp without advancing lastEventTimestampMs or bounce history.
        tracker.backfillPreviousAppIfMissing(
            recentMostRecentFirst = listOf("com.google.gm", "com.android.chrome"),
            activeForeground = "com.google.gm",
            orbitPackage = orbitPkg,
            hiddenApps = emptySet()
        )
        assertEquals("com.android.chrome", tracker.previousAppPackage("com.google.gm", emptySet()))
        assertNull(tracker.activeSplitSuggestion("com.google.gm", emptySet(), orbitPkg, nowMs = 60_000L))

        // Subsequent newer timeline event still syncs cleanly.
        tracker.syncFromTimeline(
            events = listOf("com.spotify.music" to 65_000L),
            nowMs = 66_000L,
            orbitPackage = orbitPkg,
            hiddenApps = emptySet()
        )
        assertEquals("com.google.gm", tracker.previousAppPackage("com.spotify.music", emptySet()))
    }

    @Test
    fun resolveCmdTabTarget_handlesStaleAccessibilityHostedGeminiRapidBounceAndNoPermissionFallback() {
        // 1. Stale Accessibility overridden by fresher UsageEvents timeline.
        val staleAcc = EdgeFlickPolicy.resolveCmdTabTarget(
            accessibilityPkg = "com.android.chrome",
            accessibilityMs = 1_000L,
            usageTimelineLatestPkg = "com.google.gm",
            usageTimelineLatestMs = 2_000L,
            trackerCurrentPkg = "com.google.gm",
            trackerPreviousPkg = "com.android.chrome",
            usageOrderedRecentsMostRecentFirst = listOf("com.google.gm", "com.android.chrome"),
            storeRecentPackagesMostRecentFirst = emptyList()
        )
        assertEquals("com.google.gm", staleAcc.activeForeground)
        assertEquals("com.android.chrome", staleAcc.targetPackage)

        // 2. Fresher Accessibility beats older UsageEvents timeline.
        val freshAcc = EdgeFlickPolicy.resolveCmdTabTarget(
            accessibilityPkg = "com.spotify.music",
            accessibilityMs = 5_000L,
            usageTimelineLatestPkg = "com.google.gm",
            usageTimelineLatestMs = 2_000L,
            trackerCurrentPkg = "com.spotify.music",
            trackerPreviousPkg = "com.google.gm",
            usageOrderedRecentsMostRecentFirst = listOf("com.google.gm", "com.android.chrome"),
            storeRecentPackagesMostRecentFirst = emptyList()
        )
        assertEquals("com.spotify.music", freshAcc.activeForeground)
        assertEquals("com.google.gm", freshAcc.targetPackage)

        // 3. Hosted Gemini normalized to standalone Bard never switches to itself.
        val gemini = EdgeFlickPolicy.resolveCmdTabTarget(
            accessibilityPkg = UsageAccessSource.GEMINI_APP_PACKAGE,
            accessibilityMs = 4_000L,
            usageTimelineLatestPkg = UsageAccessSource.GEMINI_APP_PACKAGE,
            usageTimelineLatestMs = 3_900L,
            trackerCurrentPkg = UsageAccessSource.GEMINI_APP_PACKAGE,
            trackerPreviousPkg = null,
            usageOrderedRecentsMostRecentFirst = listOf(
                UsageAccessSource.GEMINI_APP_PACKAGE,
                "com.android.chrome"
            ),
            storeRecentPackagesMostRecentFirst = emptyList()
        )
        assertEquals(UsageAccessSource.GEMINI_APP_PACKAGE, gemini.activeForeground)
        assertEquals("com.android.chrome", gemini.targetPackage)

        // 4. Rapid A <-> B bounce after optimistic recording toggles smoothly.
        val bounceToA = EdgeFlickPolicy.resolveCmdTabTarget(
            accessibilityPkg = "com.android.chrome",
            accessibilityMs = 10_000L,
            usageTimelineLatestPkg = "com.google.gm",
            usageTimelineLatestMs = 9_500L,
            trackerCurrentPkg = "com.android.chrome",
            trackerPreviousPkg = "com.google.gm",
            usageOrderedRecentsMostRecentFirst = listOf("com.google.gm", "com.android.chrome"),
            storeRecentPackagesMostRecentFirst = emptyList()
        )
        assertEquals("com.google.gm", bounceToA.targetPackage)

        // 5. No-permission fallback uses store recent launches (second distinct when activeFg is null).
        val noPermWithUnknownFg = EdgeFlickPolicy.resolveCmdTabTarget(
            accessibilityPkg = null,
            accessibilityMs = 0L,
            usageTimelineLatestPkg = null,
            usageTimelineLatestMs = 0L,
            trackerCurrentPkg = null,
            trackerPreviousPkg = null,
            usageOrderedRecentsMostRecentFirst = emptyList(),
            storeRecentPackagesMostRecentFirst = listOf("com.android.chrome", "com.android.chrome", "com.google.gm")
        )
        assertEquals("com.google.gm", noPermWithUnknownFg.targetPackage)

        val noPermWithKnownFg = EdgeFlickPolicy.resolveCmdTabTarget(
            accessibilityPkg = "com.android.chrome",
            accessibilityMs = 1_000L,
            usageTimelineLatestPkg = null,
            usageTimelineLatestMs = 0L,
            trackerCurrentPkg = null,
            trackerPreviousPkg = null,
            usageOrderedRecentsMostRecentFirst = emptyList(),
            storeRecentPackagesMostRecentFirst = listOf("com.android.chrome", "com.google.gm")
        )
        assertEquals("com.google.gm", noPermWithKnownFg.targetPackage)
    }

    @Test
    fun orbitAccessibilityService_normalizesHostedGeminiToStandaloneBard() {
        assertEquals(
            UsageAccessSource.GEMINI_APP_PACKAGE,
            OrbitAccessibilityService.resolveEffectiveForegroundPackage(
                packageName = UsageAccessSource.GOOGLE_APP_PACKAGE,
                className = "com.google.android.apps.search.assistant.surfaces.voice.robin.main.MainActivity",
                mapGeminiToStandalone = true,
                lastBardForegroundMs = 0L,
                nowMs = 10_000L
            )
        )
        assertEquals(
            UsageAccessSource.GEMINI_APP_PACKAGE,
            OrbitAccessibilityService.resolveEffectiveForegroundPackage(
                packageName = UsageAccessSource.GOOGLE_APP_PACKAGE,
                className = "com.google.android.apps.future.EntryActivity",
                mapGeminiToStandalone = true,
                lastBardForegroundMs = 10_000L,
                nowMs = 11_500L
            )
        )
        assertEquals(
            UsageAccessSource.GOOGLE_APP_PACKAGE,
            OrbitAccessibilityService.resolveEffectiveForegroundPackage(
                packageName = UsageAccessSource.GOOGLE_APP_PACKAGE,
                className = "com.google.android.apps.future.EntryActivity",
                mapGeminiToStandalone = true,
                lastBardForegroundMs = 10_000L,
                nowMs = 10_000L + UsageAccessSource.GEMINI_HANDOFF_WINDOW_MS + 100L
            )
        )
        assertEquals(
            UsageAccessSource.GOOGLE_APP_PACKAGE,
            OrbitAccessibilityService.resolveEffectiveForegroundPackage(
                packageName = UsageAccessSource.GOOGLE_APP_PACKAGE,
                className = "com.google.android.googlequicksearchbox.SearchActivity",
                mapGeminiToStandalone = true,
                lastBardForegroundMs = 10_000L,
                nowMs = 10_500L
            )
        )
        assertEquals(
            UsageAccessSource.GOOGLE_APP_PACKAGE,
            OrbitAccessibilityService.resolveEffectiveForegroundPackage(
                packageName = UsageAccessSource.GOOGLE_APP_PACKAGE,
                className = "com.google.android.apps.search.assistant.surfaces.voice.robin.main.MainActivity",
                mapGeminiToStandalone = false,
                lastBardForegroundMs = 10_000L,
                nowMs = 10_500L
            )
        )
    }

    @Test
    fun clipboardVault_deduplicatesByTimestampAndSkipsNonTextAndSensitiveClips() {
        val app = ApplicationProvider.getApplicationContext<OrbitApp>()
        val cm = app.getSystemService(ClipboardManager::class.java)!!
        val vault = ClipboardVault()

        // First plain text clip is captured.
        cm.setPrimaryClip(ClipData.newPlainText("note", "https://orbit.dev/release"))
        assertTrue(vault.captureFromClipboard(app, nowMs = 1_000L))
        assertEquals(1, vault.items().size)

        // Same clip timestamp is skipped BEFORE re-reading even after clear().
        val ts = cm.primaryClipDescription?.timestamp ?: 0L
        assertTrue("Expected positive ClipDescription timestamp from Robolectric", ts > 0L)
        vault.clear()
        assertFalse(vault.captureFromClipboard(app, nowMs = 2_000L))
        assertTrue(vault.items().isEmpty())

        // Image-only clip is skipped without reading primaryClip.
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        val imageClip = ClipData(
            ClipDescription("image", arrayOf("image/png")),
            ClipData.Item(Uri.parse("content://media/external/images/media/42"))
        )
        cm.setPrimaryClip(imageClip)
        assertFalse(vault.captureFromClipboard(app, nowMs = 3_000L))
        assertTrue(vault.items().isEmpty())

        // Sensitive clip (password/OTP marked EXTRA_IS_SENSITIVE) is skipped.
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        val sensitiveDesc = ClipDescription("pw", arrayOf(ClipDescription.MIMETYPE_TEXT_PLAIN)).apply {
            extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(ClipData(sensitiveDesc, ClipData.Item("hunter2-secret")))
        assertFalse(vault.captureFromClipboard(app, nowMs = 4_000L))
        assertTrue(vault.items().isEmpty())

        // A genuinely new plain text clip with a newer timestamp IS captured.
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(50))
        cm.setPrimaryClip(ClipData.newPlainText("note2", "fresh text value"))
        assertTrue(vault.captureFromClipboard(app, nowMs = 5_000L))
        assertEquals(listOf("fresh text value"), vault.items().map { it.text })
    }

    @Test
    fun launcherActivity_neverReadsClipboardOnHomeFocusGain() {
        val app = ApplicationProvider.getApplicationContext<OrbitApp>()
        runBlocking { app.graph.store.awaitLoaded() }
        app.graph.store.updatePrefs { it.copy(onboardingCompleted = true) }
        app.graph.clipboardVault.clear()

        val cm = app.getSystemService(ClipboardManager::class.java)!!
        cm.setPrimaryClip(ClipData.newPlainText("copied", "copied inside another app"))

        val controller = Robolectric.buildActivity(LauncherActivity::class.java).setup()
        Shadows.shadowOf(Looper.getMainLooper()).idle()
        val activity = controller.get()

        activity.onWindowFocusChanged(true)
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        Shadows.shadowOf(Looper.getMainLooper()).idle()

        assertTrue(
            "Returning focus to Home must never silently read the system clipboard",
            app.graph.clipboardVault.items().isEmpty()
        )
        controller.pause().stop().destroy()
    }
}
