package com.orbit.launcher

import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.HomeDragMath
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomePageEngine
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.SpatialReflowEngine
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.widgets.WidgetCategory
import com.orbit.launcher.widgets.WidgetCategoryClassifier
import com.orbit.launcher.workspace.WidgetResizeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Phase5SpatialEditingTest {

    private fun appKey(name: String): AppKey = AppKey("com.test.$name", "com.test.$name.Main", 0L)

    // --- SpatialReflowEngine tests ---

    @Test
    fun folderOccupiedSlots_computes2x2AndClampsNearEdges() {
        val center = SpatialReflowEngine.folderOccupiedSlots(
            anchorSlot = 5, // row 1, col 1 on 4x4
            spanCols = 2,
            spanRows = 2,
            cols = 4,
            rows = 4
        )
        assertEquals(setOf(5, 6, 9, 10), center)

        // Anchor at bottom-right cell (15) must clamp back to row 2, col 2 (slots 10, 11, 14, 15)
        val clampedAnchor = SpatialReflowEngine.clampFolderAnchorSlot(15, 2, 2, cols = 4, rows = 4)
        assertEquals(10, clampedAnchor)
        val clamped = SpatialReflowEngine.folderOccupiedSlots(15, 2, 2, cols = 4, rows = 4)
        assertEquals(setOf(10, 11, 14, 15), clamped)
    }

    @Test
    fun computePartingPreviewShifts_partsCollidingAppsAroundWidgetFootprint() {
        val occupied = mapOf(
            0 to "a0",
            1 to "a1",
            4 to "a4",
            5 to "a5",
            12 to "a12"
        )
        // Moving 2x2 widget onto slots {0, 1, 4, 5}, with another widget blocking {2, 3}
        val shifts = SpatialReflowEngine.computePartingPreviewShifts(
            occupiedSlots = occupied,
            footprintSlots = setOf(0, 1, 4, 5),
            otherBlockedSlots = setOf(2, 3),
            capacity = 16
        )

        // Uncollided app at slot 12 stays pinned at 12
        assertEquals(12, shifts["a12"])
        // All 4 parted apps must land in distinct free slots outside {0,1,2,3,4,5,12}
        val partedTargets = listOf("a0", "a1", "a4", "a5").map { shifts[it]!! }
        assertEquals(4, partedTargets.toSet().size)
        for (slot in partedTargets) {
            assertTrue("Expected valid free slot, got $slot", slot in 6..15 && slot != 12)
        }
    }

    @Test
    fun widgetStackOverlapDetection_respectsThresholdBoundary() {
        val a = DragSlotRect(0f, 0f, 100f, 100f)
        val below = DragSlotRect(50f, 0f, 150f, 100f) // 50% overlap
        val above = DragSlotRect(40f, 0f, 140f, 100f) // 60% overlap
        val full = DragSlotRect(0f, 0f, 200f, 200f)   // 100% of smaller rect

        assertEquals(0.50f, SpatialReflowEngine.computeRectOverlapFraction(a, below), 0.001f)
        assertFalse(SpatialReflowEngine.shouldTriggerWidgetStack(SpatialReflowEngine.computeRectOverlapFraction(a, below)))

        assertEquals(0.60f, SpatialReflowEngine.computeRectOverlapFraction(a, above), 0.001f)
        assertTrue(SpatialReflowEngine.shouldTriggerWidgetStack(SpatialReflowEngine.computeRectOverlapFraction(a, above)))

        assertEquals(1.0f, SpatialReflowEngine.computeRectOverlapFraction(a, full), 0.001f)
        assertTrue(SpatialReflowEngine.shouldTriggerWidgetStack(SpatialReflowEngine.computeRectOverlapFraction(a, full)))
    }

    @Test
    fun findBestLargeFolderAnchor_avoidsWidgetsAndPrefersOriginalCell() {
        // Widget occupies top row (slots 0, 1, 2, 3) on a 4x4 grid
        val anchor = SpatialReflowEngine.findBestLargeFolderAnchor(
            preferredSlot = 5,
            widgetBlockedSlots = setOf(0, 1, 2, 3),
            occupiedItemSlots = setOf(4, 7),
            cols = 4,
            rows = 4
        )
        assertNotNull(anchor)
        val occ = SpatialReflowEngine.folderOccupiedSlots(anchor!!, 2, 2, 4, 4)
        assertTrue(occ.none { it in setOf(0, 1, 2, 3) })
        assertTrue(5 in occ)
    }

    // --- HomePageEngine & 2x2 Large Folder slot resolution ---

    @Test
    fun resolveSlots_preserves2x2LargeFolderFootprintWithoutCollisions() {
        val largeFolder = WorkspaceItem.Folder(
            id = "f_big",
            title = "Work",
            apps = listOf(appKey("mail"), appKey("docs"), appKey("cal"), appKey("slack")),
            slot = 0,
            spanCols = 2,
            spanRows = 2
        )
        val app1 = WorkspaceItem.App("a1", appKey("chrome"), slot = 1) // collides with 2x2 {0,1,4,5}
        val app2 = WorkspaceItem.App("a2", appKey("maps"), slot = 4)   // collides with 2x2 {0,1,4,5}
        val app3 = WorkspaceItem.App("a3", appKey("notes"), slot = 2)  // free

        val page = HomePage(id = "p0", items = listOf(largeFolder, app1, app2, app3))
        val resolved = HomePageEngine.resolveSlots(page, capacity = 16, blockedSlots = emptySet(), cols = 4)

        assertEquals("f_big", resolved[0]?.id)
        assertEquals("a3", resolved[2]?.id)
        // Colliding apps must be pushed outside {0, 1, 4, 5}
        val folderFootprint = setOf(0, 1, 4, 5)
        for ((slot, item) in resolved) {
            if (item.id != "f_big") {
                assertFalse("Item ${item.id} collided with 2x2 folder at slot $slot", slot in folderFootprint)
            }
        }
        assertEquals(4, resolved.size)
    }

    // --- OrbitLayoutEngine Phase 5 mutations ---

    @Test
    fun reorderAndSetPrimaryHomePage_tracksPrimaryPageIdAcrossReorders() {
        val layout = OrbitLayout(
            pages = listOf(
                HomePage(id = "p0"),
                HomePage(id = "p1"),
                HomePage(id = "p2")
            )
        )
        assertEquals(0, layout.primaryPageIndex())

        val withMainP2 = layout.setPrimaryHomePage(2)
        assertEquals("p2", withMainP2.primaryPageId)
        assertEquals(2, withMainP2.primaryPageIndex())

        // Reordering p2 from index 2 -> 1 keeps primaryPageId == "p2" (now index 1)
        val reordered = withMainP2.reorderHomePages(2, 1)
        assertEquals(listOf("p0", "p2", "p1"), reordered.pages.map { it.id })
        assertEquals(1, reordered.primaryPageIndex())
    }

    @Test
    fun moveWidgetBetweenPages_andStackWidgetsAcrossPages() {
        val w1 = HomeWidgetItem(id = "w1", widgetIds = listOf(101), col = 0, row = 0, colSpan = 2, rowSpan = 2)
        val w2 = HomeWidgetItem(id = "w2", widgetIds = listOf(202), col = 2, row = 0, colSpan = 2, rowSpan = 2)
        val layout = OrbitLayout(
            pages = listOf(
                HomePage(id = "p0", widgets = listOf(w1)),
                HomePage(id = "p1", widgets = listOf(w2))
            )
        )

        // Move w1 from page 0 to page 1 at (col=0, row=2)
        val (moved, destIdx) = layout.moveWidgetBetweenPages(
            fromPageIndex = 0,
            widgetItemId = "w1",
            toPageIndex = 1,
            targetCol = 0,
            targetRow = 2,
            gridColumns = 4,
            gridRows = 4,
            newPageIdProvider = { "p_new" }
        )
        assertEquals(1, destIdx)
        assertTrue(moved.pages[0].widgets.isEmpty())
        assertEquals(2, moved.pages[1].widgets.size)

        // Stack w1 onto w2 (same page now)
        val stacked = moved.stackWidgets(
            sourcePageIndex = 1,
            sourceWidgetItemId = "w1",
            targetPageIndex = 1,
            targetWidgetItemId = "w2",
            gridColumns = 4,
            gridRows = 4
        )
        assertEquals(1, stacked.pages[1].widgets.size)
        val merged = stacked.pages[1].widgets.first()
        assertEquals("w2", merged.id)
        assertEquals(listOf(202, 101), merged.widgetIds)
        assertEquals(1, merged.activeIndex)
    }

    @Test
    fun toggleFolderLargeMode_expandsAndShrinksCleanly() {
        val folder = WorkspaceItem.Folder(
            id = "f1",
            title = "Tools",
            apps = listOf(appKey("a"), appKey("b"), appKey("c"), appKey("d")),
            slot = 0,
            isCoverFolder = true
        )
        val neighbor = WorkspaceItem.App("app1", appKey("e"), slot = 1)
        val layout = OrbitLayout(pages = listOf(HomePage(id = "p0", items = listOf(folder, neighbor))))

        val expanded = layout.toggleFolderLargeMode(
            pageIndex = 0,
            folderId = "f1",
            gridColumns = 4,
            gridRows = 4,
            newPageIdProvider = { "p_overflow" }
        )
        val expandedFolder = expanded.pages[0].items.first { it.id == "f1" } as WorkspaceItem.Folder
        assertTrue(expandedFolder.isLargeFolder)
        assertEquals(2, expandedFolder.spanCols)
        assertEquals(2, expandedFolder.spanRows)
        assertFalse(expandedFolder.isCoverFolder)

        val shrunk = expanded.toggleFolderLargeMode(
            pageIndex = 0,
            folderId = "f1",
            gridColumns = 4,
            gridRows = 4,
            newPageIdProvider = { "p_overflow" }
        )
        val shrunkFolder = shrunk.pages[0].items.first { it.id == "f1" } as WorkspaceItem.Folder
        assertFalse(shrunkFolder.isLargeFolder)
        assertEquals(1, shrunkFolder.spanCols)
        assertEquals(1, shrunkFolder.spanRows)
    }

    @Test
    fun batchMoveGroupAndRemove_operateAtomically() {
        val a1 = WorkspaceItem.App("a1", appKey("one"), slot = 0)
        val a2 = WorkspaceItem.App("a2", appKey("two"), slot = 1)
        val a3 = WorkspaceItem.App("a3", appKey("three"), slot = 2)
        val layout = OrbitLayout(
            pages = listOf(
                HomePage(id = "p0", items = listOf(a1, a2, a3)),
                HomePage(id = "p1", items = emptyList())
            )
        )

        // Batch move a1 & a2 to Screen 2
        val (moved, dest) = layout.batchMoveItemsToPage(
            sourcePageIndex = 0,
            itemIds = listOf("a1", "a2"),
            targetPageIndex = 1,
            startSlot = 4,
            gridColumns = 4,
            gridRows = 4,
            newPageIdProvider = { "p_new" }
        )
        assertEquals(1, dest)
        assertEquals(listOf("a3"), moved.pages[0].items.map { it.id })
        assertEquals(setOf("a1", "a2"), moved.pages[1].items.map { it.id }.toSet())

        // Batch group a1 & a2 into a folder on Screen 2
        val grouped = moved.batchGroupItemsIntoFolder(
            pageIndex = 1,
            itemIds = listOf("a1", "a2"),
            newFolderId = "f_batch"
        )
        assertEquals(1, grouped.pages[1].items.size)
        val batchFolder = grouped.pages[1].items.first() as WorkspaceItem.Folder
        assertEquals("f_batch", batchFolder.id)
        assertEquals(listOf(appKey("one"), appKey("two")), batchFolder.apps)

        // Batch remove on Screen 1
        val removed = grouped.batchRemoveItems(0, setOf("a3"))
        assertTrue(removed.pages[0].items.isEmpty())
    }

    // --- EditModeUndoStack (Undo + Redo) ---

    @Test
    fun undoRedoStack_supportsFullUndoRedoAndClearsRedoOnNewPush() {
        val stack = EditModeUndoStack(maxSnapshots = 3)
        val s0 = OrbitLayout(pages = listOf(HomePage(id = "s0")))
        val s1 = OrbitLayout(pages = listOf(HomePage(id = "s1")))
        val s2 = OrbitLayout(pages = listOf(HomePage(id = "s2")))
        val s3 = OrbitLayout(pages = listOf(HomePage(id = "s3")))

        stack.push(s0)
        stack.push(s1)
        assertTrue(stack.canUndo)
        assertFalse(stack.canRedo)

        val afterUndo1 = stack.undo(current = s2)
        assertEquals(s1, afterUndo1)
        assertTrue(stack.canRedo)

        val afterRedo = stack.redo(current = s1)
        assertEquals(s2, afterRedo)
        assertFalse(stack.canRedo)

        // Pushing a new edit after undo must wipe redo branch
        assertEquals(s1, stack.undo(current = s2))
        assertTrue(stack.canRedo)
        stack.push(s1)
        assertFalse(stack.canRedo)

        // Bounded capacity check
        stack.push(s2)
        stack.push(s3)
        assertEquals(3, stack.size)
    }

    // --- WidgetResizeMath 2D corner resize ---

    @Test
    fun widgetResizeMath_cornerResizeClampsAndRespectsBlockedSlots() {
        val w = HomeWidgetItem(id = "w1", widgetIds = listOf(1), col = 0, row = 0, colSpan = 2, rowSpan = 1)

        // Grow 2x1 -> 3x2
        val grown = WidgetResizeMath.applyCornerResize(
            current = w,
            startCol = 0,
            startRow = 0,
            startColSpan = 2,
            startRowSpan = 1,
            dCols = 1,
            dRows = 1,
            cols = 4,
            rows = 4,
            otherBlockedSlots = emptySet()
        )
        assertNotNull(grown)
        assertEquals(3, grown!!.colSpan)
        assertEquals(2, grown.rowSpan)

        // Blocked cell at slot 5 (row 1, col 1) must reject growing into row 1
        val blocked = WidgetResizeMath.applyCornerResize(
            current = w,
            startCol = 0,
            startRow = 0,
            startColSpan = 2,
            startRowSpan = 1,
            dCols = 1,
            dRows = 1,
            cols = 4,
            rows = 4,
            otherBlockedSlots = setOf(5)
        )
        assertNull(blocked)
    }

    // --- HomeDragMath velocity tilt ---

    @Test
    fun velocityTilt_isZeroInDeadzoneAndClampedAtHighSpeed() {
        assertEquals(0f, HomeDragMath.computeVelocityTiltDeg(20f), 0.001f)
        val rightTilt = HomeDragMath.computeVelocityTiltDeg(900f, maxTiltDeg = 4.2f)
        val leftTilt = HomeDragMath.computeVelocityTiltDeg(-900f, maxTiltDeg = 4.2f)
        assertEquals(4.2f, rightTilt, 0.001f)
        assertEquals(-4.2f, leftTilt, 0.001f)
    }

    // --- WidgetCategoryClassifier ---

    @Test
    fun widgetCategoryClassifier_classifiesOfflineCategoriesAndScoresFeatured() {
        val clockCats = WidgetCategoryClassifier.classify(
            packageName = "com.google.android.deskclock",
            appName = "Clock",
            widgetLabel = "World Clock",
            hasPreviewLayout = true
        )
        assertTrue(WidgetCategory.TIME_WEATHER in clockCats)
        assertTrue(WidgetCategory.FEATURED in clockCats)

        val calCats = WidgetCategoryClassifier.classify(
            packageName = "com.google.android.calendar",
            appName = "Calendar",
            widgetLabel = "Schedule",
            appCategory = WidgetCategoryClassifier.APP_CAT_PRODUCTIVITY
        )
        assertTrue(WidgetCategory.PRODUCTIVITY in calCats)

        val musicCats = WidgetCategoryClassifier.classify(
            packageName = "com.spotify.music",
            appName = "Spotify",
            widgetLabel = "Now Playing",
            appCategory = WidgetCategoryClassifier.APP_CAT_AUDIO
        )
        assertTrue(WidgetCategory.MEDIA in musicCats)

        val previewScore = WidgetCategoryClassifier.featuredScore(
            packageName = "com.google.android.deskclock",
            appName = "Clock",
            widgetLabel = "Analog Clock",
            hasPreviewLayout = true,
            hasPreviewImage = true
        )
        val plainScore = WidgetCategoryClassifier.featuredScore(
            packageName = "com.example.misc",
            appName = "Misc",
            widgetLabel = "Blank",
            hasPreviewLayout = false,
            hasPreviewImage = false
        )
        assertTrue(previewScore > plainScore)
    }

    @Test
    fun backTargetResolver_honorsNonZeroPrimaryPageIndexWithAndWithoutFeed() {
        val withFeedPrimary2 = BackNavigationState(
            mindfulOpen = false,
            paletteOpen = false,
            popupWidgetOpen = false,
            folderOpen = false,
            drawerOpen = false,
            feedPageEnabled = true,
            currentPagerItem = 3, // feed(0), p0(1), p1(2), p2(3)
            primaryPageIndex = 2
        )
        assertEquals(PredictiveBackTarget.NONE, BackTargetResolver.resolve(withFeedPrimary2))
        assertEquals(PredictiveBackTarget.PAGER_RETURN, BackTargetResolver.resolve(withFeedPrimary2.copy(currentPagerItem = 1)))
        assertEquals(PredictiveBackTarget.PAGER_RETURN, BackTargetResolver.resolve(withFeedPrimary2.copy(currentPagerItem = 0)))

        val noFeedPrimary1 = withFeedPrimary2.copy(
            feedPageEnabled = false,
            primaryPageIndex = 1,
            currentPagerItem = 1
        )
        assertEquals(PredictiveBackTarget.NONE, BackTargetResolver.resolve(noFeedPrimary1))
        assertEquals(PredictiveBackTarget.PAGER_RETURN, BackTargetResolver.resolve(noFeedPrimary1.copy(currentPagerItem = 0)))
    }
}
