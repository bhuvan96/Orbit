package com.orbit.launcher

import android.content.ComponentName
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitBackupManager
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.PopupWidgetBinding
import com.orbit.launcher.core.QuickNote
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
}
