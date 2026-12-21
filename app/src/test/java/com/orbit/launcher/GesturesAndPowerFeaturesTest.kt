package com.orbit.launcher

import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.HomeGestureAction
import com.orbit.launcher.core.HomeGestureResolver
import com.orbit.launcher.core.HomeGestureSlot
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.SwipeDownAction
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.CommandPaletteExecutor
import com.orbit.launcher.search.ExpressionEngine
import com.orbit.launcher.search.ExpressionMatch
import com.orbit.launcher.search.SearchResult
import com.orbit.launcher.search.ShortcutCandidate
import com.orbit.launcher.search.ShortcutRanker
import com.orbit.launcher.search.SlashCommandRegistry
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

@OptIn(ExperimentalCoroutinesApi::class)
class GesturesAndPowerFeaturesTest {

    // ── ExpressionEngine: Cross-Timezone, Percentage/Tip, Date/Epoch ─────────

    @Test
    fun `cross timezone conversions handle standard, 24h, and day rollover`() {
        // 2026-01-15T12:00:00Z (winter: EST = UTC-5, PST = UTC-8, IST = UTC+5:30, Tokyo = UTC+9)
        val fixedNow = Instant.parse("2026-01-15T12:00:00Z")
        val local = ZoneId.of("America/New_York")

        val estToIst = ExpressionEngine.evaluate("3pm est to ist", fixedNow, local) as ExpressionMatch.Answer
        assertTrue(estToIst.value.startsWith("1:30 AM IST"))
        assertTrue(estToIst.value.contains("+1d"))

        val utcToPst = ExpressionEngine.evaluate("14:30 utc in pst", fixedNow, local) as ExpressionMatch.Answer
        assertEquals("6:30 AM PST", utcToPst.value)

        val nowTokyo = ExpressionEngine.evaluate("now in tokyo", fixedNow, local) as ExpressionMatch.Answer
        assertTrue(nowTokyo.value.contains("9:00 PM"))
        assertEquals("Asia/Tokyo", nowTokyo.detail)

        val multiWordCity = ExpressionEngine.evaluate("3pm new york", fixedNow, ZoneId.of("UTC")) as ExpressionMatch.Answer
        assertEquals("8:00 PM local", multiWordCity.value)

        val multiWordHongKong = ExpressionEngine.evaluate("10am hong kong", fixedNow, ZoneId.of("UTC")) as ExpressionMatch.Answer
        assertEquals("2:00 AM local", multiWordHongKong.value)

        assertNull(ExpressionEngine.evaluate("3pm mars to venus", fixedNow, local))
    }

    @Test
    fun `percentage and tip math compute exact results`() {
        val pctOf = ExpressionEngine.evaluate("15% of 240") as ExpressionMatch.Answer
        assertEquals("36", pctOf.value)

        val addPct = ExpressionEngine.evaluate("250 + 18%") as ExpressionMatch.Answer
        assertEquals("295", addPct.value)

        val subPct = ExpressionEngine.evaluate("120 - 25%") as ExpressionMatch.Answer
        assertEquals("90", subPct.value)

        val whatPct = ExpressionEngine.evaluate("45 is what % of 180") as ExpressionMatch.Answer
        assertEquals("25%", whatPct.value)

        val tip = ExpressionEngine.evaluate("tip 18% on 84.50") as ExpressionMatch.Answer
        assertEquals("15.21 tip • 99.71 total", tip.value)

        val tipAlt = ExpressionEngine.evaluate("20% tip on 50") as ExpressionMatch.Answer
        assertEquals("10.00 tip • 60.00 total", tipAlt.value)

        assertNull(ExpressionEngine.evaluate("45 is what % of 0"))
    }

    @Test
    fun `date and epoch calculations resolve deterministically`() {
        val fixedNow = Instant.parse("2026-03-01T15:00:00Z")
        val utc = ZoneId.of("UTC")

        val plusDays = ExpressionEngine.evaluate("today + 45 days", fixedNow, utc) as ExpressionMatch.Answer
        assertEquals("Wed, Apr 15, 2026", plusDays.value)

        val minusDays = ExpressionEngine.evaluate("today - 10 days", fixedNow, utc) as ExpressionMatch.Answer
        assertEquals("Thu, Feb 19, 2026", minusDays.value)

        val plusWeeks = ExpressionEngine.evaluate("today + 2 weeks", fixedNow, utc) as ExpressionMatch.Answer
        assertEquals("Sun, Mar 15, 2026", plusWeeks.value)

        val untilDec = ExpressionEngine.evaluate("days until dec 25", fixedNow, utc) as ExpressionMatch.Answer
        assertEquals("299 days", untilDec.value)

        val untilPastMonthRollsForward = ExpressionEngine.evaluate("days until jan 1", fixedNow, utc) as ExpressionMatch.Answer
        assertEquals("306 days", untilPastMonthRollsForward.value)

        val between = ExpressionEngine.evaluate("days between 2026-03-01 and 2026-06-15", fixedNow, utc) as ExpressionMatch.Answer
        assertEquals("106 days", between.value)

        val week = ExpressionEngine.evaluate("week number", fixedNow, utc) as ExpressionMatch.Answer
        assertEquals("Week 9", week.value)

        val epoch = ExpressionEngine.evaluate("unix", fixedNow, utc) as ExpressionMatch.Answer
        assertEquals(fixedNow.epochSecond.toString(), epoch.value)

        assertNull(ExpressionEngine.evaluate("days until notadate 99", fixedNow, utc))
    }

    // ── Slash Commands & Shortcut Ranking ────────────────────────────────────

    @Test
    fun `slash command registry matches featured, aliases, and dynamic page jumps`() {
        val featured = SlashCommandRegistry.match("/", pageCount = 3)
        assertEquals(6, featured.size)
        assertTrue(featured.all { it.isSlashCommand && it.sectionRank == 0 })

        val focusWork = SlashCommandRegistry.match("/focus work", pageCount = 2)
        assertEquals(SlashCommandRegistry.CMD_FOCUS_WORK, focusWork.first().commandId)

        val torch = SlashCommandRegistry.match("/flash", pageCount = 2)
        assertEquals(SlashCommandRegistry.CMD_FLASHLIGHT, torch.first().commandId)

        val page2 = SlashCommandRegistry.match("/page 2", pageCount = 3)
        assertEquals(1, SlashCommandRegistry.parseJumpPageIndex(page2.first().commandId))

        val outOfBounds = SlashCommandRegistry.match("/page 5", pageCount = 3)
        assertTrue(outOfBounds.none { SlashCommandRegistry.parseJumpPageIndex(it.commandId) != null })
    }

    @Test
    fun `command palette engine runs slash mode without web fallback and prioritizes Enter target`() {
        val dispatcher = StandardTestDispatcher()
        val scope = TestScope(dispatcher)
        val engine = CommandPaletteEngine(
            scope = scope,
            asyncProviders = emptyList(),
            appsProvider = { emptyList() },
            launchCountsProvider = { emptyMap() },
            backgroundDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            homePageCountProvider = { 3 }
        )

        var results: List<SearchResult> = emptyList()
        engine.search("/page 3") { results = it }
        assertTrue(results.isNotEmpty())
        assertTrue(results.none { it is SearchResult.WebSearch })
        val primary = CommandPaletteExecutor.selectPrimaryGoResult(results) as SearchResult.SystemCommand
        assertEquals(2, SlashCommandRegistry.parseJumpPageIndex(primary.commandId))
    }

    @Test
    fun `shortcut ranker prioritizes exact, prefix, and app plus shortcut tokens`() {
        val candidates = listOf(
            ShortcutCandidate("s1", "com.google.android.gm", 0L, "Compose", "Gmail", true, "s1"),
            ShortcutCandidate("s2", "com.google.android.gm", 0L, "Search Mail", "Gmail", false, "s2"),
            ShortcutCandidate("s3", "com.spotify.music", 0L, "Liked Songs", "Spotify", true, "s3"),
            ShortcutCandidate("s4", "com.google.android.apps.maps", 0L, "Navigate Home", "Maps", true, "s4"),
            ShortcutCandidate("s1", "com.google.android.gm", 0L, "Compose", "Gmail", true, "dup")
        )

        val exact = ShortcutRanker.rank(candidates, "compose")
        assertEquals(1, exact.size)
        assertEquals("s1", exact.first().id)

        val multiToken = ShortcutRanker.rank(candidates, "gmail comp")
        assertEquals("s1", multiToken.first().id)

        val byApp = ShortcutRanker.rank(candidates, "gmail")
        assertEquals(2, byApp.size)
        assertEquals("s1", byApp.first().id) // dynamic bonus breaks tie cleanly
    }

    // ── Configurable Home Gestures & Migration ───────────────────────────────

    @Test
    fun `home gesture resolver migrates legacy preferences and persists overrides`() {
        OrbitCapabilities.overrideForTests(sideloadEnabled = true)
        try {
            val legacyShade = OrbitPrefs(
                swipeDownAction = SwipeDownAction.NOTIFICATION_SHADE,
                doubleTapLock = false
            )
            assertEquals(HomeGestureAction.NOTIFICATION_SHADE, HomeGestureResolver.resolve(legacyShade, HomeGestureSlot.SWIPE_DOWN))
            assertEquals(HomeGestureAction.NONE, HomeGestureResolver.resolve(legacyShade, HomeGestureSlot.DOUBLE_TAP))
            assertEquals(HomeGestureAction.QUICK_SETTINGS, HomeGestureResolver.resolve(legacyShade, HomeGestureSlot.TWO_FINGER_DOWN))
            assertEquals(HomeGestureAction.CYCLE_FOCUS_MODE, HomeGestureResolver.resolve(legacyShade, HomeGestureSlot.TWO_FINGER_UP))
            assertEquals(HomeGestureAction.EDIT_MODE, HomeGestureResolver.resolve(legacyShade, HomeGestureSlot.PINCH_IN))

            val cameraKey = AppKey("com.google.android.GoogleCamera", "com.android.camera.CameraLauncher", 0L)
            val withCamera = HomeGestureResolver.withGesture(
                legacyShade,
                HomeGestureSlot.TWO_FINGER_UP,
                HomeGestureAction.OPEN_APP,
                cameraKey
            )
            assertEquals(HomeGestureAction.OPEN_APP, HomeGestureResolver.resolve(withCamera, HomeGestureSlot.TWO_FINGER_UP))
            assertEquals(cameraKey, HomeGestureResolver.appTargetKey(withCamera, HomeGestureSlot.TWO_FINGER_UP))
            assertEquals(
                "Open Camera",
                HomeGestureResolver.actionSummary(withCamera, HomeGestureSlot.TWO_FINGER_UP) { "Camera" }
            )

            // Switching away from OPEN_APP clears target key
            val switched = HomeGestureResolver.withGesture(withCamera, HomeGestureSlot.TWO_FINGER_UP, HomeGestureAction.TOGGLE_FLASHLIGHT)
            assertNull(HomeGestureResolver.appTargetKey(switched, HomeGestureSlot.TWO_FINGER_UP))

            // Reset restores defaults cleanly
            val reset = HomeGestureResolver.resetToDefaults(switched)
            assertEquals(HomeGestureAction.COMMAND_PALETTE, HomeGestureResolver.resolve(reset, HomeGestureSlot.SWIPE_DOWN))
            assertEquals(HomeGestureAction.LOCK_SCREEN, HomeGestureResolver.resolve(reset, HomeGestureSlot.DOUBLE_TAP))
            assertTrue(reset.gestureAppTargets.isEmpty())

            // Focus mode cycle
            assertEquals(FocusMode.WORK, HomeGestureResolver.nextFocusMode(FocusMode.ALL))
            assertEquals(FocusMode.PERSONAL, HomeGestureResolver.nextFocusMode(FocusMode.WORK))
            assertEquals(FocusMode.EVENING, HomeGestureResolver.nextFocusMode(FocusMode.PERSONAL))
            assertEquals(FocusMode.ALL, HomeGestureResolver.nextFocusMode(FocusMode.EVENING))
        } finally {
            OrbitCapabilities.resetForTests()
        }
    }

    // ── Drawer-to-Home Drop, Pinned Shortcuts, & Backup Round-Trip ───────────

    @Test
    fun `drawer to home insert, folder merge, and dock insert preserve invariants`() {
        val k1 = AppKey("com.app.one", "Main1")
        val k2 = AppKey("com.app.two", "Main2")
        val k3 = AppKey("com.app.three", "Main3")
        val shortcut = WorkspaceItem.Shortcut("sc_1", "com.google.android.gm", "compose", "Compose", slot = 2)

        val base = OrbitLayout(
            pages = listOf(
                HomePage(
                    id = "p0",
                    items = listOf(
                        WorkspaceItem.App("a1", k1, slot = 0),
                        shortcut
                    )
                )
            ),
            dock = listOf(WorkspaceItem.App("d1", k1))
        )

        // Insert k2 from Drawer into slot 1
        val (afterInsert, destPage) = base.insertNewAppAtHomeSlot(
            appKey = k2,
            toPageIndex = 0,
            targetSlot = 1,
            newItemId = "a2",
            gridColumns = 4,
            gridRows = 5
        ) { "overflow" }
        assertEquals(0, destPage)
        assertTrue(afterInsert.pages[0].items.any { it is WorkspaceItem.App && it.key == k2 && it.slot == 1 })

        // Group k3 from Drawer onto existing app a1 -> creates folder at a1's slot
        val (afterGroup, _) = afterInsert.groupNewAppWithHomeItem(
            appKey = k3,
            toPageIndex = 0,
            targetItemId = "a1",
            newFolderId = "f1"
        )
        val createdFolder = afterGroup.pages[0].items.filterIsInstance<WorkspaceItem.Folder>().single()
        assertEquals(listOf(k1, k3), createdFolder.apps)

        // Attempting to group a Drawer app onto a Shortcut is rejected cleanly
        val (unchanged, _) = afterGroup.groupNewAppWithHomeItem(
            appKey = k2,
            toPageIndex = 0,
            targetItemId = "sc_1",
            newFolderId = "f_invalid"
        )
        assertEquals(afterGroup, unchanged)

        // Insert k2 into Dock at index 0
        val afterDock = base.insertNewAppToDock(k2, dockInsertIndex = 0, newItemId = "d2", maxDockSlots = 4)
        assertEquals(2, afterDock.dock.size)
        assertEquals(k2, (afterDock.dock[0] as WorkspaceItem.App).key)
    }

    @Test
    fun `pinned shortcuts support home pin, dedupe, dock pin, move, and backup round-trip`() {
        val shortcut = WorkspaceItem.Shortcut(
            id = "sc_compose",
            packageName = "com.google.android.gm",
            shortcutId = "compose_email",
            label = "Compose",
            userSerial = 0L
        )
        val initial = OrbitLayout(pages = listOf(HomePage(id = "p0", items = emptyList())))

        val (pinned, pageIdx) = initial.pinShortcutToHome(shortcut, 0, gridColumns = 4, gridRows = 5) { "p_overflow" }
        assertEquals(0, pageIdx)
        assertEquals(1, pinned.pages[0].items.size)

        // Pinning same shortcut again dedupes cleanly
        val (deduped, _) = pinned.pinShortcutToHome(
            shortcut.copy(id = "sc_dup"),
            0,
            gridColumns = 4,
            gridRows = 5
        ) { "p_overflow" }
        assertEquals(1, deduped.pages[0].items.size)

        // Move shortcut from Home to Dock
        val movedToDock = deduped.moveHomeItemToDock(0, "sc_compose", dockInsertIndex = 0, maxDockSlots = 4)
        assertTrue(movedToDock.pages[0].items.isEmpty())
        assertTrue(movedToDock.dock.single() is WorkspaceItem.Shortcut)

        // Pinning a shortcut into a full Dock relocates the displaced Dock item safely to Home Page 0
        val fullDockLayout = OrbitLayout(
            pages = listOf(HomePage(id = "p0", items = emptyList())),
            dock = listOf(
                WorkspaceItem.App("d1", AppKey("com.a", "A")),
                WorkspaceItem.App("d2", AppKey("com.b", "B")),
                WorkspaceItem.App("d3", AppKey("com.c", "C"))
            )
        )
        val afterPinDock = fullDockLayout.pinShortcutToDock(shortcut, maxDockSlots = 3)
        assertEquals(3, afterPinDock.dock.size)
        assertTrue(afterPinDock.dock.last() is WorkspaceItem.Shortcut)
        assertEquals("d3", afterPinDock.pages[0].items.single().id)

        // Backup JSON round-trip preserves WorkspaceItem.Shortcut + gesture preferences
        val cameraKey = AppKey("com.google.android.GoogleCamera", "Camera")
        val prefs = HomeGestureResolver.withGesture(
            OrbitPrefs(),
            HomeGestureSlot.PINCH_IN,
            HomeGestureAction.OPEN_APP,
            cameraKey
        )
        val json = OrbitBackupManager.encodeBackup(prefs, movedToDock, emptyList())
        val decoded = OrbitBackupManager.decodeBackup(json)
        assertNotNull(decoded)
        val restoredShortcut = decoded!!.layout.dock.single() as WorkspaceItem.Shortcut
        assertEquals("com.google.android.gm", restoredShortcut.packageName)
        assertEquals("compose_email", restoredShortcut.shortcutId)
        assertEquals("Compose", restoredShortcut.label)
        assertEquals(HomeGestureAction.OPEN_APP, HomeGestureResolver.resolve(decoded.prefs, HomeGestureSlot.PINCH_IN))
        assertEquals(cameraKey, HomeGestureResolver.appTargetKey(decoded.prefs, HomeGestureSlot.PINCH_IN))
        assertFalse(decoded.prefs.gestureAppTargets.isEmpty())
    }
}
