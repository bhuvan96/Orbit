package com.orbit.launcher

import android.content.ComponentName
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.PopupWidgetBinding
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.core.SwipeDownAction
import com.orbit.launcher.core.WidgetPlacement
import com.orbit.launcher.core.WidgetStackConfig
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.workspace.DockResolver
import com.orbit.launcher.workspace.ResolvedDockSlot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LauncherModelsTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun appKeyParseHandlesValidAndInvalidInputs() {
        val parsed = AppKey.parse("com.google.android.dialer/com.android.dialer.DialtactsActivity@10")
        assertEquals(AppKey("com.google.android.dialer", "com.android.dialer.DialtactsActivity", 10L), parsed)

        val noSerial = AppKey.parse("com.pkg/com.pkg.Main")
        assertEquals(AppKey("com.pkg", "com.pkg.Main", 0L), noSerial)

        assertNull(AppKey.parse("invalid_without_slash"))
        assertNull(AppKey.parse("/MissingPkg"))
        assertNull(AppKey.parse("MissingClass/"))
    }

    @Test
    fun orbitLayoutRoundTripsPolymorphicItemsAndWidgets() {
        val original = OrbitLayout(
            dock = listOf(
                WorkspaceItem.App("d0", AppKey("com.a", "Main", 0L))
            ),
            homeItems = listOf(
                WorkspaceItem.App("h0", AppKey("com.b", "Main", 0L)),
                WorkspaceItem.Folder("f0", "Work", listOf(AppKey("com.c", "Main", 10L)))
            ),
            widgetStack = WidgetStackConfig(widgetIds = listOf(12, 34), activeIndex = 1, heightDp = 220),
            popupWidgets = mapOf(
                "com.b/Main@0" to PopupWidgetBinding("com.b/Main@0", 55, "com.b/.Widget", 240)
            ),
            feedWidgetId = 77
        )

        val encoded = json.encodeToString(original)
        val decoded = json.decodeFromString<OrbitLayout>(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun orbitPrefsDefaultsKeepNativeIconsAndDecodeLegacyJson() {
        val defaults = OrbitPrefs()
        assertFalse(defaults.themedIcons)
        assertFalse(defaults.autoMonochrome)
        assertTrue(defaults.showRecentDockApp)
        assertTrue(defaults.screenshotActionsEnabled)

        val legacyJson = """{"gridColumns":5,"swipeDownAction":"NOTIFICATION_SHADE","unknownLegacyKey":true}"""
        val decoded = json.decodeFromString<OrbitPrefs>(legacyJson)
        assertEquals(5, decoded.gridColumns)
        assertEquals(SwipeDownAction.NOTIFICATION_SHADE, decoded.swipeDownAction)
        assertFalse(decoded.themedIcons)
        assertTrue(decoded.showRecentDockApp)
        assertTrue(decoded.screenshotActionsEnabled)
    }

    @Test
    fun multiPageMigrationAddUpdateAndRemovePages() {
        val legacyItem = WorkspaceItem.App("h0", AppKey("com.a", "Main", 0L))
        val legacyLayout = OrbitLayout(
            homeItems = listOf(legacyItem),
            widgetStack = WidgetStackConfig(widgetIds = listOf(11), activeIndex = 0)
        )

        // Legacy layout migrates seamlessly into page 0
        val migrated = legacyLayout.effectivePages()
        assertEquals(1, migrated.size)
        assertEquals("page_0", migrated[0].id)
        assertEquals(listOf(legacyItem), migrated[0].items)
        assertEquals(listOf(11), migrated[0].widgetStack.widgetIds)

        // Adding pages respects MAX_HOME_PAGES cap
        var layout = legacyLayout
        repeat(10) { idx ->
            layout = layout.addHomePage("extra_$idx")
        }
        assertEquals(OrbitLayout.MAX_HOME_PAGES, layout.effectivePages().size)

        // Updating page 1 leaves page 0 untouched
        val extraApp = WorkspaceItem.App("h1", AppKey("com.b", "Main", 0L))
        val withWidgetOnPage1 = layout.withUpdatedPage(1) { p ->
            p.copy(
                items = listOf(extraApp),
                widgetStack = WidgetStackConfig(widgetIds = listOf(99, 100))
            )
        }
        assertEquals(listOf(legacyItem), withWidgetOnPage1.effectivePages()[0].items)
        assertEquals(listOf(extraApp), withWidgetOnPage1.effectivePages()[1].items)

        // Cannot remove primary screen 0
        val (unchanged, zeroIds) = withWidgetOnPage1.removeHomePage(0)
        assertEquals(OrbitLayout.MAX_HOME_PAGES, unchanged.effectivePages().size)
        assertEquals(emptyList<Int>(), zeroIds)

        // Removing screen 1 deletes page and returns its widget IDs for cleanup
        val (afterRemove, removedIds) = withWidgetOnPage1.removeHomePage(1)
        assertEquals(OrbitLayout.MAX_HOME_PAGES - 1, afterRemove.effectivePages().size)
        assertEquals(listOf(99, 100), removedIds)
    }

    @Test
    fun dockResolverPlacesMostRecentNonPinnedAppInBottomRightAndFallsBack() {
        fun entry(pkg: String, label: String): AppEntry {
            val norm = label.lowercase()
            return AppEntry(
                key = AppKey(pkg, "Main", 0L),
                label = label,
                normalizedLabel = norm,
                initials = norm.take(1),
                packageTokens = pkg.split('.'),
                componentName = ComponentName(pkg, "Main"),
                user = null,
                profile = ProfileKind.PERSONAL
            )
        }

        val phone = entry("com.phone", "Phone")
        val msgs = entry("com.msgs", "Messages")
        val chrome = entry("com.chrome", "Chrome")
        val cam = entry("com.cam", "Camera")
        val photos = entry("com.photos", "Photos")
        val secret = entry("com.secret", "Secret")
        val catalog = listOf(phone, msgs, chrome, cam, photos, secret)

        val dockItems = listOf(
            WorkspaceItem.App("d0", phone.key),
            WorkspaceItem.App("d1", msgs.key),
            WorkspaceItem.App("d2", chrome.key),
            WorkspaceItem.App("d3", cam.key)
        )

        // 1) RecentSuggestion picks newest non-pinned, non-hidden app even when Phone & Secret lead recents
        val withRecent = DockResolver.resolve(
            dockItems = dockItems,
            catalogApps = catalog,
            recentLaunches = listOf(phone.key.storageKey, secret.key.storageKey, photos.key.storageKey),
            launchCounts = mapOf(cam.key.storageKey to 20),
            hiddenApps = setOf(secret.key.storageKey),
            showRecentDockApp = true,
            maxSlots = 4
        )
        assertEquals(4, withRecent.size)
        assertEquals(listOf(phone.key, msgs.key, chrome.key), withRecent.take(3).map { ((it as ResolvedDockSlot.Pinned).item as WorkspaceItem.App).key })
        assertEquals(photos.key, (withRecent[3] as ResolvedDockSlot.RecentSuggestion).entry.key)

        // 2) Empty recents falls back to highest launchCounts
        val countFallback = DockResolver.resolve(
            dockItems = dockItems,
            catalogApps = catalog,
            recentLaunches = emptyList(),
            launchCounts = mapOf(cam.key.storageKey to 8, photos.key.storageKey to 2),
            hiddenApps = emptySet(),
            showRecentDockApp = true,
            maxSlots = 4
        )
        assertEquals(cam.key, (countFallback[3] as ResolvedDockSlot.RecentSuggestion).entry.key)

        // 3) Empty recents & empty launchCounts falls back to 4th pinned item
        val pinnedFallback = DockResolver.resolve(
            dockItems = dockItems,
            catalogApps = catalog,
            recentLaunches = emptyList(),
            launchCounts = emptyMap(),
            hiddenApps = emptySet(),
            showRecentDockApp = true,
            maxSlots = 4
        )
        assertEquals(cam.key, ((pinnedFallback[3] as ResolvedDockSlot.Pinned).item as WorkspaceItem.App).key)

        // 4) Disabled pref keeps all 4 pinned items with no suggestion
        val disabled = DockResolver.resolve(
            dockItems = dockItems,
            catalogApps = catalog,
            recentLaunches = listOf(photos.key.storageKey),
            launchCounts = emptyMap(),
            hiddenApps = emptySet(),
            showRecentDockApp = false,
            maxSlots = 4
        )
        assertEquals(4, disabled.size)
        assertTrue(disabled.all { it is ResolvedDockSlot.Pinned })
    }

    @Test
    fun screenshotHelperFiltersMetadataAndPendingState() {
        assertTrue(ScreenshotHelper.isScreenshotMetadata("Pictures/Screenshots/", "Pictures", "foo.png"))
        assertTrue(ScreenshotHelper.isScreenshotMetadata("Pictures/Other/", "Screenshots", "foo.png"))
        assertTrue(ScreenshotHelper.isScreenshotMetadata("Pictures/Other/", "Camera", "Screenshot_20261209.png"))
        assertFalse(ScreenshotHelper.isScreenshotMetadata("DCIM/Camera/", "Camera", "IMG_001.jpg"))

        val nowSec = 1_765_000_000L
        assertFalse(ScreenshotHelper.isFreshScreenshot(1, nowSec, nowSec, nowSec))
        assertTrue(ScreenshotHelper.isFreshScreenshot(0, nowSec - 5, nowSec - 5, nowSec))
        assertFalse(ScreenshotHelper.isFreshScreenshot(0, nowSec - 60, nowSec - 60, nowSec))
        assertFalse(ScreenshotHelper.isFreshScreenshot(0, 0L, 0L, nowSec))
    }

    @Test
    fun homePageReorderDragToGroupFolderMutationsAndDockReorderWorkCleanly() {
        val kA = AppKey("com.a", "Main", 0L)
        val kB = AppKey("com.b", "Main", 0L)
        val kC = AppKey("com.c", "Main", 0L)
        val kD = AppKey("com.d", "Main", 0L)
        val kE = AppKey("com.e", "Main", 0L)

        val initial = HomePage(
            id = "page_0",
            items = listOf(
                WorkspaceItem.App("i0", kA),
                WorkspaceItem.App("i1", kB),
                WorkspaceItem.App("i2", kC),
                WorkspaceItem.App("i3", kD)
            )
        )

        // 1) moveItem reorders accurately in both directions
        val movedForward = initial.moveItem(0, 2)
        assertEquals(listOf("i1", "i2", "i0", "i3"), movedForward.items.map { it.id })
        val movedBack = movedForward.moveItem(3, 1)
        assertEquals(listOf("i1", "i3", "i2", "i0"), movedBack.items.map { it.id })
        assertEquals(initial, initial.moveItem(0, 99))

        // 2) groupItems(App onto App) creates a Folder at target slot & removes source
        val withFolder = initial.groupItems(0, 2, "folder_1", defaultTitle = "Social")
        assertEquals(3, withFolder.items.size)
        assertEquals("i1", withFolder.items[0].id)
        val created = withFolder.items[1] as WorkspaceItem.Folder
        assertEquals("Social", created.title)
        assertEquals(listOf(kC, kA), created.apps)
        assertEquals("i3", withFolder.items[2].id)

        // 3) groupItems(App onto Folder) appends deduped & removes source
        val appOntoFolder = withFolder.groupItems(0, 1, "ignored")
        assertEquals(2, appOntoFolder.items.size)
        val expandedFolder = appOntoFolder.items[0] as WorkspaceItem.Folder
        assertEquals(listOf(kC, kA, kB), expandedFolder.apps)

        // 4) addAppsToFolder removes matching loose Home app & adds external app
        val addedToFolder = appOntoFolder.addAppsToFolder("folder_1", listOf(kD, kE, kA))
        assertEquals(1, addedToFolder.items.size)
        val allInFolder = addedToFolder.items.single() as WorkspaceItem.Folder
        assertEquals(listOf(kC, kA, kB, kD, kE), allInFolder.apps)

        // 5) removeAppFromFolder can either move app out to Home or strip it; removing last deletes folder
        val movedOut = addedToFolder.removeAppFromFolder("folder_1", kE, moveToHome = true, newItemId = "home_e")
        assertEquals(2, movedOut.items.size)
        assertEquals(kE, (movedOut.items[1] as WorkspaceItem.App).key)
        assertFalse((movedOut.items[0] as WorkspaceItem.Folder).apps.contains(kE))

        val singleAppFolder = HomePage("p", items = listOf(WorkspaceItem.Folder("f1", "One", listOf(kA))))
        val dissolved = singleAppFolder.removeAppFromFolder("f1", kA, moveToHome = true, newItemId = "restored_a")
        assertEquals(1, dissolved.items.size)
        assertEquals("restored_a", dissolved.items.single().id)

        // 6) groupItems(Folder onto Folder) merges both without duplicates
        val twoFolders = HomePage(
            id = "p2",
            items = listOf(
                WorkspaceItem.Folder("f1", "Work", listOf(kA, kB)),
                WorkspaceItem.Folder("f2", "Personal", listOf(kB, kC))
            )
        )
        val mergedFolders = twoFolders.groupItems(0, 1, "unused")
        assertEquals(1, mergedFolders.items.size)
        val merged = mergedFolders.items.single() as WorkspaceItem.Folder
        assertEquals("f2", merged.id)
        assertEquals(listOf(kB, kC, kA), merged.apps)

        // 7) Dock reorder
        val dockLayout = OrbitLayout(
            dock = listOf(
                WorkspaceItem.App("d0", kA),
                WorkspaceItem.App("d1", kB),
                WorkspaceItem.App("d2", kC)
            )
        )
        val reorderedDock = dockLayout.moveDockItem(2, 0)
        assertEquals(listOf("d2", "d0", "d1"), reorderedDock.dock.map { it.id })

        // 8) addApps appends new keys deduped & preserves existing order
        val appended = initial.addApps(listOf(kB, kE, kA, kE)) { "new_${it.packageName}" }
        assertEquals(listOf("i0", "i1", "i2", "i3", "new_com.e"), appended.items.map { it.id })
        assertEquals(initial, initial.addApps(listOf(kA, kB)) { "unused" })

        // 9) moveItemById and groupItemsById
        val idMoved = appended.moveItemById("new_com.e", "i1")
        assertEquals(listOf("i0", "new_com.e", "i1", "i2", "i3"), idMoved.items.map { it.id })
        assertEquals(idMoved, idMoved.moveItemById("missing", "i1"))

        val idGrouped = idMoved.groupItemsById("i0", "i1", "fld_id", defaultTitle = "Tools")
        val fld = idGrouped.items[1] as WorkspaceItem.Folder
        assertEquals("Tools", fld.title)
        assertEquals(listOf(kB, kA), fld.apps)
    }

    @Test
    fun overflowRebalanceCrossScreenMoveWidgetPlacementAndNoteSharingWork() {
        val keys = (0 until 14).map { AppKey("com.app$it", "Main", 0L) }
        val fullItems = keys.mapIndexed { i, k -> WorkspaceItem.App("id_$i", k) }
        // With 4x4 grid + a 4x1 widget on Primary screen -> 16 - 4 = 12 usable slots -> 2 overflow onto Screen 2
        val fullWithWidget = OrbitLayout(
            pages = listOf(
                HomePage(
                    id = "page_0",
                    items = fullItems,
                    widgetStack = WidgetStackConfig(widgetIds = listOf(101), heightDp = 110, placement = WidgetPlacement.AFTER_ROW_1)
                )
            )
        )
        assertEquals(12, fullWithWidget.effectivePages()[0].itemCapacity(true, 4, 4))

        var seq = 0
        val rebalanced = fullWithWidget.rebalanceOverflow(4, 4) { "auto_${++seq}" }
        assertEquals(2, rebalanced.effectivePages().size)
        assertEquals(12, rebalanced.effectivePages()[0].items.size)
        assertEquals(listOf("id_12", "id_13"), rebalanced.effectivePages()[1].items.map { it.id })

        // Cross-screen drag from Screen 1 (idx 0) -> Screen 2 (idx 1) & rebalance
        val (afterCross, destIdx) = rebalanced.moveItemBetweenPages(0, "id_0", 1, 4, 4) { "auto_${++seq}" }
        assertEquals(1, destIdx)
        assertEquals(11, afterCross.effectivePages()[0].items.size)
        assertTrue(afterCross.effectivePages()[1].items.any { it.id == "id_0" })

        // Multi-note formatting preserves checkboxes & bullets cleanly
        val formatted = ShareHelper.formatNotesForShare(
            listOf(
                QuickNote("n1", "Buy milk", isTask = true, done = false, createdAtMs = 1L),
                QuickNote("n2", "Call dentist", isTask = true, done = true, createdAtMs = 2L),
                QuickNote("n3", "Flight 402", isTask = false, done = false, createdAtMs = 3L)
            )
        )
        assertEquals("☐ Buy milk\n☑ Call dentist\n• Flight 402", formatted)
        assertEquals("Plain note", ShareHelper.formatNotesForShare(listOf(QuickNote("s", "Plain note", false, false, 1L))))
    }

    @Test
    fun folderDissolutionUngroupExactCrossScreenPlacementAndGroupingWork() {
        val kA = AppKey("com.a", "Main", 0L)
        val kB = AppKey("com.b", "Main", 0L)
        val kC = AppKey("com.c", "Main", 0L)
        val kD = AppKey("com.d", "Main", 0L)

        // 1) Removing 1 app from a 2-app folder auto-dissolves the folder into a standalone app (never leaving a 1-app folder!)
        val twoAppFolder = HomePage(
            id = "p0",
            items = listOf(
                WorkspaceItem.App("id_d", kD),
                WorkspaceItem.Folder("fld_ab", "Social", listOf(kA, kB)),
                WorkspaceItem.App("id_c", kC)
            )
        )
        val dissolvedRemove = twoAppFolder.removeAppFromFolder("fld_ab", kA, moveToHome = false)
        assertFalse(dissolvedRemove.items.any { it is WorkspaceItem.Folder })
        assertEquals(listOf(kD, kB, kC), dissolvedRemove.items.filterIsInstance<WorkspaceItem.App>().map { it.key })

        val dissolvedMoveOut = twoAppFolder.removeAppFromFolder("fld_ab", kA, moveToHome = true, newItemId = "moved_a")
        assertFalse(dissolvedMoveOut.items.any { it is WorkspaceItem.Folder })
        assertEquals(listOf(kD, kB, kC, kA), dissolvedMoveOut.items.filterIsInstance<WorkspaceItem.App>().map { it.key })

        // 2) ungroupFolder replaces the folder at its exact position in-place and deduplicates existing standalone apps
        val threeAppFolderPage = HomePage(
            id = "p1",
            items = listOf(
                WorkspaceItem.App("id_d", kD),
                WorkspaceItem.Folder("fld_abc", "Mix", listOf(kA, kB, kD, kC))
            )
        )
        val ungrouped = threeAppFolderPage.ungroupFolder("fld_abc")
        assertFalse(ungrouped.items.any { it is WorkspaceItem.Folder })
        assertEquals(listOf(kD, kA, kB, kC), ungrouped.items.filterIsInstance<WorkspaceItem.App>().map { it.key })

        // 3) moveItemBetweenPagesAt drops an item at exact destination slot index & auto-creates new pages
        val layout = OrbitLayout(
            pages = listOf(
                HomePage("p0", listOf(WorkspaceItem.App("a", kA), WorkspaceItem.App("b", kB))),
                HomePage("p1", listOf(WorkspaceItem.App("c", kC), WorkspaceItem.App("d", kD)))
            )
        )
        val (movedExact, exactDestPage) = layout.moveItemBetweenPagesAt(
            fromPageIndex = 0,
            itemId = "a",
            toPageIndex = 1,
            targetSlotIndex = 1,
            gridColumns = 4,
            gridRows = 4,
            newPageIdProvider = { "new_page" }
        )
        assertEquals(1, exactDestPage)
        assertEquals(listOf("b"), movedExact.effectivePages()[0].items.map { it.id })
        assertEquals(listOf("c", "a", "d"), movedExact.effectivePages()[1].items.map { it.id })

        // Dragging past last existing page creates a trailing page and places at slot 0
        val (movedTrailing, trailingPageIdx) = movedExact.moveItemBetweenPagesAt(
            fromPageIndex = 0,
            itemId = "b",
            toPageIndex = 2,
            targetSlotIndex = 0,
            gridColumns = 4,
            gridRows = 4,
            newPageIdProvider = { "p2_auto" }
        )
        assertEquals(2, trailingPageIdx)
        assertEquals(3, movedTrailing.effectivePages().size)
        assertEquals(listOf("b"), movedTrailing.effectivePages()[2].items.map { it.id })

        // 4) groupItemAcrossPages merges app on page 2 into app on page 1 as a folder
        val (groupedAcross, groupedPage) = movedTrailing.groupItemAcrossPages(
            fromPageIndex = 2,
            draggedItemId = "b",
            toPageIndex = 1,
            targetItemId = "a",
            newFolderId = "fld_ab_cross",
            defaultTitle = "Grouped"
        )
        assertEquals(1, groupedPage)
        assertTrue(groupedAcross.effectivePages()[2].items.isEmpty())
        val crossFolder = groupedAcross.effectivePages()[1].items[1] as WorkspaceItem.Folder
        assertEquals("fld_ab_cross", crossFolder.id)
        assertEquals(listOf(kA, kB), crossFolder.apps)
    }

    @Test
    fun freeCellSlotPlacementCrossScreenMoveAndQuickNoteSentenceCaseWork() {
        val kA = AppKey("com.edge", "Main", 10L)
        val kB = AppKey("com.notes", "Main", 0L)
        val kC = AppKey("com.calc", "Main", 0L)

        // 1) Moving single app on sparse Screen 3 stays at exact target empty slot (e.g. slot 14 or 19)
        val screen3 = HomePage("p3", items = listOf(WorkspaceItem.App("edge_work", kA)))
        assertEquals(mapOf(0 to WorkspaceItem.App("edge_work", kA, slot = 0)), screen3.resolveSlots(20))

        val movedTo14 = screen3.placeItemAtSlot("edge_work", targetSlot = 14, capacity = 20)
        assertEquals(14, movedTo14.items.single().slot)
        assertEquals("edge_work", movedTo14.resolveSlots(20)[14]?.id)

        val movedTo19 = movedTo14.placeItemAtSlot("edge_work", targetSlot = 19, capacity = 20)
        assertEquals(19, movedTo19.items.single().slot)

        // 2) Cross-page moveItemToPageSlot keeps source sparse slots intact & places at destination empty slot
        val twoScreens = OrbitLayout(
            pages = listOf(
                HomePage("p0", items = listOf(WorkspaceItem.App("b", kB, slot = 2), WorkspaceItem.App("c", kC, slot = 5))),
                movedTo19
            )
        )
        val (afterMove, destIdx) = twoScreens.moveItemToPageSlot(
            fromPageIndex = 0,
            itemId = "b",
            toPageIndex = 1,
            targetSlot = 10,
            gridColumns = 4,
            gridRows = 4,
            newPageIdProvider = { "unused" }
        )
        assertEquals(1, destIdx)
        assertEquals(5, afterMove.effectivePages()[0].items.single().slot)
        assertEquals(setOf(10, 19), afterMove.effectivePages()[1].resolveSlots(20).keys)

        // 3) QuickNoteFormatter capitalizes first character, sentence starts, and newlines while preserving acronyms
        assertEquals(
            "Buy milk today. Call IBKR support! Check ChatGPT? Yes\nAlso review iPhone notes",
            com.orbit.launcher.search.QuickNoteFormatter.capitalizeSentences(
                "  buy milk today. call IBKR support! check ChatGPT? yes\nalso review iPhone notes  "
            )
        )
    }

    @Test
    fun quickNoteAttachmentsSerializationAndFormattingWork() {
        // Legacy JSON without attachmentPaths still deserializes cleanly
        val legacyJson = """{"id":"n1","text":"Legacy note","isTask":false,"done":false,"createdAtMs":10}"""
        val legacy = json.decodeFromString<QuickNote>(legacyJson)
        assertEquals(emptyList<String>(), legacy.attachmentPaths)

        // New QuickNote with screenshot attachments round-trips cleanly
        val withShots = QuickNote(
            id = "n2",
            text = "Receipt",
            isTask = false,
            done = false,
            createdAtMs = 20L,
            attachmentPaths = listOf("att_1.png", "att_2.png")
        )
        val decoded = json.decodeFromString<QuickNote>(json.encodeToString(withShots))
        assertEquals(listOf("att_1.png", "att_2.png"), decoded.attachmentPaths)

        // Image-only note returns empty text so ShareHelper sends pure image without blank bullets
        val imageOnly = QuickNote(
            id = "n3",
            text = "",
            isTask = false,
            done = false,
            createdAtMs = 30L,
            attachmentPaths = listOf("att_3.png")
        )
        assertEquals("", ShareHelper.formatNotesForShare(listOf(imageOnly)))
        assertEquals("• Receipt", ShareHelper.formatNotesForShare(listOf(withShots, imageOnly)))
    }
}
