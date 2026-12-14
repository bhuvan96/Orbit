package com.orbit.launcher

import android.content.ComponentName
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.PopupWidgetBinding
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.WidgetPlacement
import com.orbit.launcher.core.WidgetStackConfig
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.search.ClipKind
import com.orbit.launcher.search.ClipboardVault
import com.orbit.launcher.workspace.DockResolver
import com.orbit.launcher.workspace.ResolvedDockSlot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NextLevelFeaturesTest {

    private fun appEntry(
        pkg: String,
        label: String,
        profile: ProfileKind = ProfileKind.PERSONAL,
        isAudioApp: Boolean = false
    ): AppEntry {
        val key = AppKey(pkg, "$pkg.MainActivity", 0L)
        return AppEntry(
            key = key,
            label = label,
            normalizedLabel = label.lowercase(),
            initials = label.take(1).lowercase(),
            packageTokens = listOf(pkg),
            componentName = ComponentName(pkg, "$pkg.MainActivity"),
            user = null,
            profile = profile,
            isPaused = false,
            isAudioApp = isAudioApp
        )
    }

    @Test
    fun backupEncodeDecodePreservesConfigAndStripsDeviceWidgetIds() {
        val k1 = AppKey("com.example.a", "com.example.a.Main", 0L)
        val k2 = AppKey("com.example.b", "com.example.b.Main", 0L)
        val folder = WorkspaceItem.Folder(
            id = "f1",
            title = "Media",
            apps = listOf(k1, k2),
            slot = 2,
            isCoverFolder = true
        )
        val layout = OrbitLayout(
            dock = listOf(WorkspaceItem.App("d1", k1)),
            pages = listOf(
                HomePage(
                    id = "page_0",
                    items = listOf(folder),
                    widgetStack = WidgetStackConfig(widgetIds = listOf(42, 99), activeIndex = 1)
                )
            ),
            popupWidgets = mapOf(k1.storageKey to PopupWidgetBinding(k1.storageKey, 77, "comp")),
            iconSwipeDownShortcuts = mapOf(k1.storageKey to "action:note"),
            feedWidgetId = 123
        )
        val prefs = OrbitPrefs(
            gridColumns = 5,
            gridRows = 4,
            focusMode = FocusMode.WORK,
            smartAudioDockEnabled = false,
            mindfulPackages = setOf("com.instagram.android")
        )
        val notes = listOf(QuickNote("n1", "Call Alex", isTask = true, done = false, createdAtMs = 1000L))

        val json = OrbitBackupManager.encodeBackup(prefs, layout, notes, nowMs = 9999L)
        val restored = OrbitBackupManager.decodeBackup(json)

        assertNotNull(restored)
        assertEquals(FocusMode.WORK, restored!!.prefs.focusMode)
        assertFalse(restored.prefs.smartAudioDockEnabled)
        assertEquals(setOf("com.instagram.android"), restored.prefs.mindfulPackages)
        assertEquals(mapOf(k1.storageKey to "action:note"), restored.layout.iconSwipeDownShortcuts)
        assertTrue((restored.layout.effectivePages().first().items.first() as WorkspaceItem.Folder).isCoverFolder)
        assertEquals(1, restored.notes.size)

        // Device-local widget bindings must be sanitized
        assertTrue(restored.layout.effectivePages().first().widgetStack.widgetIds.isEmpty())
        assertTrue(restored.layout.popupWidgets.isEmpty())
        assertEquals(0, restored.layout.feedWidgetId)
        assertNull(OrbitBackupManager.decodeBackup("{broken"))
    }

    @Test
    fun clipboardVaultClassifiesAndDeduplicates() {
        assertEquals(ClipKind.LINK, ClipboardVault.classifyClip("https://orbit.dev/docs"))
        assertEquals(ClipKind.LINK, ClipboardVault.classifyClip("www.google.com"))
        assertEquals(ClipKind.CODE, ClipboardVault.classifyClip("482910"))
        assertEquals(ClipKind.PHONE, ClipboardVault.classifyClip("+1 (555) 234-5678"))
        assertEquals(ClipKind.TEXT, ClipboardVault.classifyClip("Pick up groceries"))

        val vault = ClipboardVault(maxItems = 3)
        vault.recordText("482910", 1L)
        vault.recordText("https://example.com", 2L)
        vault.recordText("482910", 3L)
        assertEquals(2, vault.items().size)
        assertEquals("482910", vault.items().first().text)
    }

    @Test
    fun dockResolverPrioritizesAudioContextWhenBluetoothConnected() {
        val dialer = appEntry("com.dial", "Phone")
        val chrome = appEntry("com.chrome", "Chrome")
        val ytm = appEntry("com.google.android.apps.youtube.music", "YT Music", isAudioApp = true)
        val pinned = listOf(WorkspaceItem.App("d0", dialer.key))

        val btSlots = DockResolver.resolve(
            dockItems = pinned,
            catalogApps = listOf(dialer, chrome, ytm),
            recentLaunches = listOf(chrome.key.storageKey),
            launchCounts = mapOf(chrome.key.storageKey to 20, ytm.key.storageKey to 1),
            hiddenApps = emptySet(),
            showRecentDockApp = true,
            maxSlots = 4,
            bluetoothAudioConnected = true,
            activeMediaPackage = null,
            audioAppPackages = setOf(ytm.key.packageName)
        )
        val tailBt = btSlots.last() as ResolvedDockSlot.RecentSuggestion
        assertEquals(ytm.key, tailBt.entry.key)
        assertTrue(tailBt.isAudioContext)

        val disconnectedSlots = DockResolver.resolve(
            dockItems = pinned,
            catalogApps = listOf(dialer, chrome, ytm),
            recentLaunches = listOf(chrome.key.storageKey),
            launchCounts = mapOf(chrome.key.storageKey to 20, ytm.key.storageKey to 1),
            hiddenApps = emptySet(),
            showRecentDockApp = true,
            maxSlots = 4,
            bluetoothAudioConnected = false
        )
        val tailMru = disconnectedSlots.last() as ResolvedDockSlot.RecentSuggestion
        assertEquals(chrome.key, tailMru.entry.key)
        assertFalse(tailMru.isAudioContext)
    }

    @Test
    fun focusModeFiltersRelevantBadgesOnly() {
        val badges = mapOf(
            "com.slack.work" to 4,
            "com.instagram.android" to 9,
            "com.google.android.gm" to 2
        )
        val work = setOf("com.slack.work")
        val mindful = setOf("com.instagram.android")

        assertEquals(badges, FocusModeFilter.filterBadges(badges, FocusMode.ALL, work, mindful))
        assertEquals(
            mapOf("com.slack.work" to 4, "com.google.android.gm" to 2),
            FocusModeFilter.filterBadges(badges, FocusMode.WORK, work, mindful)
        )
        assertEquals(
            mapOf("com.instagram.android" to 9, "com.google.android.gm" to 2),
            FocusModeFilter.filterBadges(badges, FocusMode.EVENING, work, mindful)
        )

        assertTrue(FocusModeFilter.shouldDimApp("com.instagram.android", false, FocusMode.WORK, mindful))
        assertFalse(FocusModeFilter.shouldDimApp("com.slack.work", true, FocusMode.WORK, mindful))
        assertTrue(FocusModeFilter.shouldDimApp("com.slack.work", true, FocusMode.EVENING, mindful))
        assertFalse(FocusModeFilter.shouldDimApp("com.slack.work", true, FocusMode.PERSONAL, mindful))
        assertTrue(FocusModeFilter.description(FocusMode.WORK).isNotBlank())
    }

    @Test
    fun visiblePinnedItemsExcludesHiddenOverflowTailWhenRecentSlotEnabled() {
        val k1 = AppKey("pkg.1", "Main", 0L)
        val k2 = AppKey("pkg.2", "Main", 0L)
        val k3 = AppKey("pkg.3", "Main", 0L)
        val k4 = AppKey("pkg.camera", "Main", 0L)
        val dock = listOf(
            WorkspaceItem.App("d1", k1),
            WorkspaceItem.App("d2", k2),
            WorkspaceItem.App("d3", k3),
            WorkspaceItem.App("d4", k4)
        )

        val visibleWithRecent = DockResolver.visiblePinnedItems(dock, showRecentDockApp = true, maxSlots = 4)
        assertEquals(listOf("d1", "d2", "d3"), visibleWithRecent.map { it.id })

        val visibleWithoutRecent = DockResolver.visiblePinnedItems(dock, showRecentDockApp = false, maxSlots = 4)
        assertEquals(listOf("d1", "d2", "d3", "d4"), visibleWithoutRecent.map { it.id })
    }

    @Test
    fun unifiedDockAndFolderMovesMaintainIntegrity() {
        val a = AppKey("pkg.a", "Main", 0L)
        val b = AppKey("pkg.b", "Main", 0L)
        val c = AppKey("pkg.c", "Main", 0L)
        val d = AppKey("pkg.d", "Main", 0L)
        val f = WorkspaceItem.Folder("folder1", "Work", listOf(b, c), slot = 1)
        val initial = OrbitLayout(
            dock = listOf(WorkspaceItem.App("dock_d", d)),
            pages = listOf(
                HomePage("page_0", listOf(WorkspaceItem.App("home_a", a, slot = 0), f))
            )
        )

        // Cover folder toggle
        val toggled = initial.toggleFolderCoverMode("folder1")
        assertTrue((toggled.effectivePages().first().items[1] as WorkspaceItem.Folder).isCoverFolder)

        // Move Home item -> Dock
        val toDock = initial.moveHomeItemToDock(fromPageIndex = 0, itemId = "home_a", dockInsertIndex = 0, maxDockSlots = 4)
        assertEquals(listOf("home_a", "dock_d"), toDock.dock.map { it.id })
        assertFalse(toDock.effectivePages().first().items.any { it.id == "home_a" })

        // Move Dock item -> Home slot 4
        val (toHome, destIdx) = toDock.moveDockItemToHomeSlot(
            dockItemId = "dock_d",
            toPageIndex = 0,
            targetSlot = 4,
            gridColumns = 4,
            gridRows = 4,
            newPageIdProvider = { "page_new" }
        )
        assertEquals(0, destIdx)
        assertFalse(toHome.dock.any { it.id == "dock_d" })
        assertEquals(4, toHome.effectivePages().first().items.first { it.id == "dock_d" }.slot)

        // Pull app out of folder -> Home slot 3 (folder dissolves to remaining single app c)
        val (fromFolder, folderDest) = initial.moveFolderAppToHomeSlot(
            folderId = "folder1",
            appKey = b,
            toPageIndex = 0,
            targetSlot = 3,
            newItemId = "home_b",
            gridColumns = 4,
            gridRows = 4,
            newPageIdProvider = { "page_new" }
        )
        assertEquals(0, folderDest)
        val page0Items = fromFolder.effectivePages().first().items
        assertTrue(page0Items.any { it.id == "home_b" && it.slot == 3 })
        assertFalse(page0Items.any { it is WorkspaceItem.Folder })
        assertTrue(page0Items.any { it is WorkspaceItem.App && it.key == c })
    }

    @Test
    fun unifiedGridMigrationFixedRowsPlacementAndRemovalWork() {
        val k0 = AppKey("pkg.zero", "Main", 0L)
        val k1 = AppKey("pkg.one", "Main", 0L)
        val k4 = AppKey("pkg.four", "Main", 0L)
        val k9 = AppKey("pkg.nine", "Main", 0L)

        // 1. Legacy widgetStack migrates cleanly into effectiveWidgets
        val legacyPage = HomePage(
            id = "page_legacy",
            items = listOf(WorkspaceItem.App("app0", k0, slot = 0)),
            widgetStack = WidgetStackConfig(
                widgetIds = listOf(101, 102),
                activeIndex = 1,
                heightDp = 188,
                placement = WidgetPlacement.BOTTOM
            )
        )
        val migrated = legacyPage.effectiveWidgets(cols = 4, rows = 4)
        assertEquals(1, migrated.size)
        val m = migrated.first()
        assertEquals(listOf(101, 102), m.widgetIds)
        assertEquals(1, m.activeIndex)
        assertEquals(4, m.colSpan)
        assertEquals(2, m.rowSpan)
        assertEquals(2, m.row)

        // 2. gridRows stays fixed even when widgets are present
        val withWidgetPage = HomePage(
            id = "page_0",
            items = listOf(
                WorkspaceItem.App("a0", k0, slot = 0),
                WorkspaceItem.App("a1", k1, slot = 1),
                WorkspaceItem.App("a4", k4, slot = 4),
                WorkspaceItem.App("a9", k9, slot = 9)
            ),
            widgets = listOf(HomeWidgetItem(id = "w_existing", widgetIds = listOf(200), col = 0, row = 2, colSpan = 2, rowSpan = 2))
        )
        assertEquals(4, withWidgetPage.gridRows(isPrimaryPage = true, gridRows = 4))
        assertEquals(6, withWidgetPage.gridRows(isPrimaryPage = false, gridRows = 4))

        // 3. findBestWidgetPlacement chooses open empty space (cols 2..3, rows 0..1 are empty, or cols 2..3 rows 2..3)
        // Row 0 has a0(0), a1(1); Row 1 has a4(4); Row 2 has w_existing(8,9), a9? wait slot 9 is row 2 col 1 (also blocked by widget!)
        val emptyPage = HomePage(
            id = "page_open",
            items = listOf(
                WorkspaceItem.App("a0", k0, slot = 0),
                WorkspaceItem.App("a1", k1, slot = 1),
                WorkspaceItem.App("a4", k4, slot = 4),
                WorkspaceItem.App("a5", k9, slot = 5)
            )
        )
        val (bestCol, bestRow) = emptyPage.findBestWidgetPlacement(colSpan = 2, rowSpan = 2, cols = 4, rows = 4)
        val candidateSlots = HomeWidgetItem("cand", listOf(1), col = bestCol, row = bestRow, colSpan = 2, rowSpan = 2).occupiedSlots(4, 4)
        assertTrue(candidateSlots.none { it in setOf(0, 1, 4, 5) })

        // 4. placeOrUpdateWidget locks non-colliding apps in exact slots and only relocates colliding apps
        val basePage = HomePage(
            id = "page_place",
            items = listOf(
                WorkspaceItem.App("a0", k0, slot = 0),
                WorkspaceItem.App("a1", k1, slot = 1),
                WorkspaceItem.App("a4", k4, slot = 4),
                WorkspaceItem.App("a9", k9, slot = 9)
            )
        )
        // Place a 2x2 widget at col=0, row=0 -> collides with a0(0), a1(1), a4(4), does NOT collide with a9(9)
        val placedPage = basePage.placeOrUpdateWidget(
            widget = HomeWidgetItem(id = "w_clock", widgetIds = listOf(301, 302), col = 0, row = 0, colSpan = 2, rowSpan = 2),
            cols = 4,
            rows = 4
        )
        val resolvedSlots = placedPage.resolveSlots(capacity = 16, blockedSlots = placedPage.allBlockedWidgetSlots(4, 4))
        assertEquals("a9", resolvedSlots[9]?.id)
        val blocked = placedPage.allBlockedWidgetSlots(4, 4)
        assertEquals(setOf(0, 1, 4, 5), blocked)
        assertTrue(resolvedSlots.keys.none { it in blocked })

        // 5. removeWidgetFromItem returns removed ID and clears cleanly when last widget is removed
        val (afterFirstRemoval, removedId1) = placedPage.removeWidgetFromItem("w_clock", removeIndex = 0, cols = 4, rows = 4)
        assertEquals(301, removedId1)
        assertEquals(1, afterFirstRemoval.effectiveWidgets(4, 4).size)
        assertEquals(listOf(302), afterFirstRemoval.effectiveWidgets(4, 4).first().widgetIds)

        val (afterLastRemoval, removedId2) = afterFirstRemoval.removeWidgetFromItem("w_clock", removeIndex = 0, cols = 4, rows = 4)
        assertEquals(302, removedId2)
        assertTrue(afterLastRemoval.effectiveWidgets(4, 4).isEmpty())
    }

    @Test
    fun ungroupFolderPlacesBothAppsAdjacentlyWithoutVanishing() {
        val keys = (0..7).map { AppKey("pkg.app$it", "Main", 0L) }
        // 4x4 primary grid with a 4x2 top widget -> slots 8..15 are the 8 unblocked app slots.
        // Page has 7 items total (a0..a4 in slots 8..12, Folder(a5, a6) at slot 13), leaving slots 14 and 15 free.
        val page = HomePage(
            id = "page_0",
            items = listOf(
                WorkspaceItem.App("i0", keys[0], slot = 8),
                WorkspaceItem.App("i1", keys[1], slot = 9),
                WorkspaceItem.App("i2", keys[2], slot = 10),
                WorkspaceItem.App("i3", keys[3], slot = 11),
                WorkspaceItem.App("i4", keys[4], slot = 12),
                WorkspaceItem.Folder("f1", "Tools", listOf(keys[5], keys[6]), slot = 13)
            ),
            widgets = listOf(HomeWidgetItem("w1", listOf(99), col = 0, row = 0, colSpan = 4, rowSpan = 2))
        )
        val blocked = page.allBlockedWidgetSlots(4, 4)
        val ungrouped = page.ungroupFolder("f1", capacity = 16, blockedSlots = blocked)
        val resolved = ungrouped.resolveSlots(capacity = 16, blockedSlots = blocked)

        // Both apps must exist in unblocked adjacent slots (13 and 14), neither vanishing or hitting slots 0..7
        val app5Slot = resolved.entries.firstOrNull { (it.value as? WorkspaceItem.App)?.key == keys[5] }?.key
        val app6Slot = resolved.entries.firstOrNull { (it.value as? WorkspaceItem.App)?.key == keys[6] }?.key
        assertEquals(13, app5Slot)
        assertEquals(14, app6Slot)
        assertEquals(7, resolved.size)

        // When a screen is 100% full (8 items on 8 usable slots after another app filled slot 14/15),
        // ungrouping preserves both apps and rebalanceOverflow cleanly carries the overflowing item to screen 2.
        val fullWithFolder = ungrouped.placeItemAtSlot("i0", 8, 16, blocked)
            .let {
                it.copy(
                    items = it.items.filterNot { item -> (item as? WorkspaceItem.App)?.key in listOf(keys[5], keys[6]) } +
                        listOf(
                            WorkspaceItem.Folder("f2", "Full", listOf(keys[5], keys[6]), slot = 13),
                            WorkspaceItem.App("i7", keys[7], slot = 14),
                            WorkspaceItem.App("i_extra", AppKey("pkg.extra", "Main", 0L), slot = 15)
                        )
                )
            }
        val ungroupedFull = fullWithFolder.ungroupFolder("f2", capacity = 16, blockedSlots = blocked)
        val rebalanced = OrbitLayout(pages = listOf(ungroupedFull))
            .rebalanceOverflow(gridColumns = 4, gridRows = 4) { "page_1" }
        val allKeysAfter = rebalanced.effectivePages()
            .flatMap { p -> p.items }
            .filterIsInstance<WorkspaceItem.App>()
            .map { it.key }
        assertTrue(keys[5] in allKeysAfter)
        assertTrue(keys[6] in allKeysAfter)
        assertEquals(9, allKeysAfter.size)
    }
}
