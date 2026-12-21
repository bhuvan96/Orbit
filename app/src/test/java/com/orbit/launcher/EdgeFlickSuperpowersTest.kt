package com.orbit.launcher

import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.edge.AppSwitchTracker
import com.orbit.launcher.edge.EdgeFlickPolicy
import com.orbit.launcher.edge.EdgeHandleGesture
import com.orbit.launcher.edge.EdgeSide
import com.orbit.launcher.edge.LinkCleaner
import com.orbit.launcher.edge.MultiPasteQueueState
import com.orbit.launcher.edge.QrCodeEncoder
import com.orbit.launcher.search.ClipKind
import com.orbit.launcher.search.ClipboardVault
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EdgeFlickSuperpowersTest {

    @Test
    fun classifyHandleSwipe_distinguishesOpenPanelAndDiagonalCmdTab() {
        val threshold = 48f

        // Pure inward flick on right & left edges opens Edge Panel
        assertEquals(
            EdgeHandleGesture.OPEN_PANEL,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.RIGHT, dxPx = -64f, dyPx = 4f, minFlickPx = threshold)
        )
        assertEquals(
            EdgeHandleGesture.OPEN_PANEL,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.LEFT, dxPx = 64f, dyPx = -6f, minFlickPx = threshold)
        )
        // Slightly upward (~15 deg) inward flick still opens Edge Panel cleanly
        assertEquals(
            EdgeHandleGesture.OPEN_PANEL,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.RIGHT, dxPx = -64f, dyPx = -16f, minFlickPx = threshold)
        )

        // Diagonal inward + upward flick (~45 deg and shallow ~35 deg) triggers Cmd+Tab
        assertEquals(
            EdgeHandleGesture.CMD_TAB_PREVIOUS,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.RIGHT, dxPx = -42f, dyPx = -76f, minFlickPx = threshold)
        )
        assertEquals(
            EdgeHandleGesture.CMD_TAB_PREVIOUS,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.LEFT, dxPx = 42f, dyPx = -76f, minFlickPx = threshold)
        )
        assertEquals(
            EdgeHandleGesture.CMD_TAB_PREVIOUS,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.RIGHT, dxPx = -44f, dyPx = -32f, minFlickPx = threshold)
        )
        assertEquals(
            EdgeHandleGesture.CMD_TAB_PREVIOUS,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.LEFT, dxPx = 44f, dyPx = -32f, minFlickPx = threshold)
        )

        // Straight upward flick along the edge (and slight outward bezel wobble) triggers Cmd+Tab
        assertEquals(
            EdgeHandleGesture.CMD_TAB_PREVIOUS,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.RIGHT, dxPx = -4f, dyPx = -56f, minFlickPx = threshold)
        )
        assertEquals(
            EdgeHandleGesture.CMD_TAB_PREVIOUS,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.RIGHT, dxPx = 12f, dyPx = -56f, minFlickPx = threshold)
        )

        // Straight downward swipe along the edge does nothing
        assertEquals(
            EdgeHandleGesture.NONE,
            EdgeFlickPolicy.classifyHandleSwipe(EdgeSide.RIGHT, dxPx = -6f, dyPx = 90f, minFlickPx = threshold)
        )

        // Cmd+Tab disabled -> diagonal/upward flick doesn't trigger Cmd+Tab
        assertEquals(
            EdgeHandleGesture.NONE,
            EdgeFlickPolicy.classifyHandleSwipe(
                EdgeSide.RIGHT,
                dxPx = -32f,
                dyPx = -76f,
                minFlickPx = threshold,
                cmdTabEnabled = false
            )
        )
    }

    @Test
    fun appSwitchTracker_tracksPreviousAppAndDetectsBouncePairWithCooldown() {
        val tracker = AppSwitchTracker()
        val orbitPkg = "com.orbit.launcher"
        val hiddenPkg = "com.secret.vault"
        val hiddenSet = setOf("$hiddenPkg/$hiddenPkg.Main|0")

        tracker.recordForeground("com.chrome.app", nowMs = 1_000L, orbitPackage = orbitPkg, hiddenApps = hiddenSet)
        // Switching via Orbit launcher or a hidden app must never overwrite previousApp history
        tracker.recordForeground(orbitPkg, nowMs = 1_500L, orbitPackage = orbitPkg, hiddenApps = hiddenSet)
        tracker.recordForeground(hiddenPkg, nowMs = 2_000L, orbitPackage = orbitPkg, hiddenApps = hiddenSet)
        tracker.recordForeground("com.google.gm", nowMs = 3_000L, orbitPackage = orbitPkg, hiddenApps = hiddenSet)

        assertEquals(
            "com.chrome.app",
            tracker.previousAppPackage(currentForegroundPackage = "com.google.gm", hiddenApps = hiddenSet)
        )
        // Only 1 transition so far -> no split suggestion
        assertNull(tracker.activeSplitSuggestion("com.google.gm", hiddenSet, orbitPkg, nowMs = 3_500L))

        // Bounce back and forth: gm -> chrome -> gm (3 total alternating transitions within 30s)
        tracker.recordForeground("com.chrome.app", nowMs = 6_000L, orbitPackage = orbitPkg, hiddenApps = hiddenSet)
        tracker.recordForeground("com.google.gm", nowMs = 9_000L, orbitPackage = orbitPkg, hiddenApps = hiddenSet)

        val suggestion = tracker.activeSplitSuggestion("com.google.gm", hiddenSet, orbitPkg, nowMs = 10_000L)
        assertNotNull(suggestion)
        assertEquals(setOf("com.chrome.app", "com.google.gm"), setOf(suggestion!!.appAPackage, suggestion.appBPackage))
        assertEquals(3, suggestion.transitions)

        // Expires cleanly after TTL
        assertNull(
            tracker.activeSplitSuggestion(
                "com.google.gm",
                hiddenSet,
                orbitPkg,
                nowMs = 9_000L + AppSwitchTracker.SUGGESTION_TTL_MS + 1L
            )
        )

        // Re-trigger then test dismiss cooldown
        tracker.recordForeground("com.chrome.app", nowMs = 60_000L, orbitPackage = orbitPkg, hiddenApps = hiddenSet)
        tracker.recordForeground("com.google.gm", nowMs = 62_000L, orbitPackage = orbitPkg, hiddenApps = hiddenSet)
        tracker.recordForeground("com.chrome.app", nowMs = 64_000L, orbitPackage = orbitPkg, hiddenApps = hiddenSet)
        tracker.recordForeground("com.google.gm", nowMs = 66_000L, orbitPackage = orbitPkg, hiddenApps = hiddenSet)
        assertNotNull(tracker.activeSplitSuggestion("com.google.gm", hiddenSet, orbitPkg, nowMs = 66_500L))

        tracker.dismissPair("com.google.gm", "com.chrome.app", nowMs = 67_000L)
        assertNull(tracker.activeSplitSuggestion("com.google.gm", hiddenSet, orbitPkg, nowMs = 67_500L))
    }

    @Test
    fun appSwitchTracker_syncFromTimelineHydratesWithoutAccessibilityAndExpiresFromLastBounce() {
        val tracker = AppSwitchTracker()
        val orbitPkg = "com.orbit.launcher"
        val hiddenPkg = "com.secret.vault"
        val hiddenSet = setOf("$hiddenPkg/$hiddenPkg.Main|0")

        // Hydrate out-of-order + overlapping timeline events including hidden/Orbit packages
        tracker.syncFromTimeline(
            events = listOf(
                "com.google.gm" to 12_000L,
                orbitPkg to 10_500L,
                "com.android.chrome" to 10_000L,
                hiddenPkg to 11_000L
            ),
            nowMs = 15_000L,
            orbitPackage = orbitPkg,
            hiddenApps = hiddenSet
        )

        assertEquals("com.google.gm", tracker.currentAppPackage(hiddenSet))
        assertEquals(
            "com.android.chrome",
            tracker.previousAppPackage(currentForegroundPackage = "com.google.gm", hiddenApps = hiddenSet)
        )

        // Idempotent re-sync with same/older timestamps does not corrupt previous/current state
        tracker.syncFromTimeline(
            events = listOf("com.android.chrome" to 10_000L, "com.google.gm" to 12_000L),
            nowMs = 16_000L,
            orbitPackage = orbitPkg,
            hiddenApps = hiddenSet
        )
        assertEquals("com.google.gm", tracker.currentAppPackage(hiddenSet))
        assertEquals("com.android.chrome", tracker.previousAppPackage("com.google.gm", hiddenSet))

        // 3 transitions completed by t=22_000L triggers bounce whose TTL counts from 22_000L
        tracker.syncFromTimeline(
            events = listOf(
                "com.android.chrome" to 18_000L,
                "com.google.gm" to 22_000L
            ),
            nowMs = 25_000L,
            orbitPackage = orbitPkg,
            hiddenApps = hiddenSet
        )
        val active = tracker.activeSplitSuggestion("com.google.gm", hiddenSet, orbitPkg, nowMs = 30_000L)
        assertNotNull(active)
        assertEquals(22_000L, active!!.detectedAtMs)

        // Expires once > SUGGESTION_TTL_MS has passed since last bounce event (22_000L)
        assertNull(
            tracker.activeSplitSuggestion(
                "com.google.gm",
                hiddenSet,
                orbitPkg,
                nowMs = 22_000L + AppSwitchTracker.SUGGESTION_TTL_MS + 1L
            )
        )

        // Fresh tracker ignores stale historical bounce already past SUGGESTION_TTL_MS
        val staleTracker = AppSwitchTracker()
        staleTracker.syncFromTimeline(
            events = listOf(
                "com.android.chrome" to 10_000L,
                "com.google.gm" to 15_000L,
                "com.android.chrome" to 20_000L,
                "com.google.gm" to 25_000L
            ),
            nowMs = 25_000L + AppSwitchTracker.SUGGESTION_TTL_MS + 5_000L,
            orbitPackage = orbitPkg,
            hiddenApps = hiddenSet
        )
        assertNull(
            staleTracker.activeSplitSuggestion(
                "com.google.gm",
                hiddenSet,
                orbitPkg,
                nowMs = 25_000L + AppSwitchTracker.SUGGESTION_TTL_MS + 5_000L
            )
        )
    }

    @Test
    fun linkCleaner_stripsTrackersWhilePreservingMeaningfulParams() {
        val amazonDirty = "https://www.amazon.com/dp/B08XYZ123/ref=sr_1_1?crid=ABC&dib=DEF&qid=1700&sr=8-1"
        val amazonRes = LinkCleaner.clean(amazonDirty)
        assertTrue(amazonRes.isDirty)
        assertEquals("https://www.amazon.com/dp/B08XYZ123", amazonRes.cleaned)
        assertEquals(5, amazonRes.removedCount)

        val ytDirty = "https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s&si=TRACK123&pp=XYZ"
        val ytRes = LinkCleaner.clean(ytDirty)
        assertTrue(ytRes.isDirty)
        assertEquals("https://www.youtube.com/watch?v=dQw4w9WgXcQ&t=42s", ytRes.cleaned)
        assertEquals(2, ytRes.removedCount)

        val igDirty = "https://www.instagram.com/reel/C12345/?igsh=MzRlODBiNWFlZA=="
        val igRes = LinkCleaner.clean(igDirty)
        assertTrue(igRes.isDirty)
        assertEquals("https://www.instagram.com/reel/C12345/", igRes.cleaned)

        val xDirty = "https://x.com/orbitlauncher/status/999?s=46&t=token123"
        val xRes = LinkCleaner.clean(xDirty)
        assertTrue(xRes.isDirty)
        assertEquals("https://x.com/orbitlauncher/status/999", xRes.cleaned)

        val withFragment = "https://example.com/post?id=9&utm_medium=social&fbclid=fb123#comments"
        val fragRes = LinkCleaner.clean(withFragment)
        assertTrue(fragRes.isDirty)
        assertEquals("https://example.com/post?id=9#comments", fragRes.cleaned)

        val alreadyClean = "https://orbit.app/docs?page=2"
        val cleanRes = LinkCleaner.clean(alreadyClean)
        assertFalse(cleanRes.isDirty)
        assertEquals(0, cleanRes.removedCount)
        assertEquals(alreadyClean, cleanRes.cleaned)
    }

    @Test
    fun qrCodeEncoder_matchesIsoReedSolomonAndStructuralPatterns() {
        // ISO/IEC 18004 standard Version 1-M test vector ("HELLO WORLD" 16 codewords)
        val isoData = byteArrayOf(
            32, 91, 11, 120, 209.toByte(), 114, 220.toByte(), 77,
            67, 64, 236.toByte(), 17, 236.toByte(), 17, 236.toByte(), 17
        )
        val expectedEc = byteArrayOf(
            196.toByte(), 35, 39, 119, 235.toByte(), 215.toByte(),
            231.toByte(), 226.toByte(), 93, 23
        )
        assertArrayEquals(expectedEc, QrCodeEncoder.computeReedSolomon(isoData, 10))

        assertNull(QrCodeEncoder.encode(""))
        assertNull(QrCodeEncoder.encode("x".repeat(272)))

        val small = QrCodeEncoder.encode("https://orbit.app")
        assertNotNull(small)
        assertEquals(2, small!!.version)
        assertEquals(25, small.size)
        assertFinderTimingAndDarkModule(small)

        val maxV10L = QrCodeEncoder.encode("a".repeat(240))
        assertNotNull(maxV10L)
        assertEquals(10, maxV10L!!.version)
        assertEquals(57, maxV10L.size)
        assertFinderTimingAndDarkModule(maxV10L)
    }

    @Test
    fun multiPasteQueueState_and_clipboardVaultReplaceWorkCleanly() {
        val queue = MultiPasteQueueState(listOf("One", " ", "Two", "Three", "Four", "Five", "Six"))
        assertEquals(5, queue.total)
        assertEquals(1, queue.copiedCount)
        assertTrue(queue.hasNext)
        assertEquals("Two", queue.peekNext())
        assertEquals("Two", queue.advance())
        assertEquals("Three", queue.advance())
        assertEquals("Four", queue.advance())
        assertEquals("Five", queue.advance())
        assertFalse(queue.hasNext)
        assertNull(queue.peekNext())
        assertNull(queue.advance())
        assertEquals(5, queue.copiedCount)

        val vault = ClipboardVault()
        vault.recordText("https://example.com/?utm_source=test", nowMs = 100L)
        val original = vault.items().first()
        assertEquals(ClipKind.LINK, original.kind)

        val updated = vault.replaceItemText(original.id, "https://example.com/", nowMs = 200L)
        assertNotNull(updated)
        assertEquals(1, vault.items().size)
        assertEquals("https://example.com/", vault.items().first().text)
    }

    @Test
    fun accessibilityIgnoreAndBackupRoundTrip_includeEdgeAndAccessibilityFlags() {
        val orbitPkg = "com.orbit.launcher"
        assertTrue(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = orbitPkg,
                className = "com.orbit.launcher.edge.FloatingPinCardRootView",
                orbitPackage = orbitPkg
            )
        )
        assertTrue(
            OrbitAccessibilityService.shouldIgnoreWindowStateEvent(
                packageName = orbitPkg,
                className = "com.orbit.launcher.edge.MultiPastePillRootView",
                orbitPackage = orbitPkg
            )
        )

        val json = OrbitBackupManager.encodeBackup(
            prefs = OrbitPrefs(
                edgeFlickEnabled = true,
                edgeFlickCmdTabEnabled = false,
                edgeFlickSplitNudgeEnabled = false
            ),
            layout = OrbitLayout(),
            notes = emptyList(),
            snippets = emptyList()
        )
        val decoded = OrbitBackupManager.decodeBackup(json)
        assertNotNull(decoded)
        assertTrue(decoded!!.prefs.edgeFlickEnabled)
        assertFalse(decoded.prefs.edgeFlickCmdTabEnabled)
        assertFalse(decoded.prefs.edgeFlickSplitNudgeEnabled)
    }

    private fun assertFinderTimingAndDarkModule(qr: com.orbit.launcher.edge.QrMatrix) {
        val s = qr.size
        // Top-left, top-right, bottom-left 7x7 finders
        val origins = listOf(0 to 0, 0 to (s - 7), (s - 7) to 0)
        for ((r0, c0) in origins) {
            for (dr in 0..6) {
                for (dc in 0..6) {
                    val expectedDark = dr == 0 || dr == 6 || dc == 0 || dc == 6 || (dr in 2..4 && dc in 2..4)
                    assertEquals("Finder mismatch at ($r0+$dr, $c0+$dc)", expectedDark, qr[r0 + dr, c0 + dc])
                }
            }
        }
        // Timing pattern
        for (i in 8 until s - 8) {
            val expectedDark = i % 2 == 0
            assertEquals("Row timing mismatch at $i", expectedDark, qr[6, i])
            assertEquals("Col timing mismatch at $i", expectedDark, qr[i, 6])
        }
        // Fixed dark module at (4*V + 9, 8)
        assertTrue(qr[4 * qr.version + 9, 8])

        // Both format-info copies must match bit-for-bit across all 15 positions (and skip timing cell 6)
        for (i in 0 until 15) {
            val copy1 = when {
                i < 6 -> qr[i, 8]
                i == 6 -> qr[7, 8]
                i == 7 -> qr[8, 8]
                i == 8 -> qr[8, 7]
                else -> qr[8, 14 - i]
            }
            val copy2 = if (i < 8) qr[8, s - 1 - i] else qr[s - 15 + i, 8]
            assertEquals("Format info copy mismatch at bit $i", copy1, copy2)
        }
    }
}
