package com.orbit.launcher

import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.IconShape
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.search.CommandPaletteExecutor
import com.orbit.launcher.search.SearchResult
import com.orbit.launcher.widgets.WidgetSpanMath
import com.orbit.launcher.workspace.ResizeEdge
import com.orbit.launcher.workspace.WidgetResizeMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream

class LayoutCoordinatorArchitectureTest {

    // ── EditModeUndoStack ───────────────────────────────────────────────────

    @Test
    fun editModeUndoStack_lifoAndMaxDepthEviction() {
        val stack = EditModeUndoStack(maxSnapshots = 3)
        assertFalse(stack.canUndo)
        assertNull(stack.pop())

        val s1 = OrbitLayout(feedWidgetId = 1)
        val s2 = OrbitLayout(feedWidgetId = 2)
        val s3 = OrbitLayout(feedWidgetId = 3)
        val s4 = OrbitLayout(feedWidgetId = 4)

        stack.push(s1)
        stack.push(s2)
        stack.push(s3)
        stack.push(s4)

        assertTrue(stack.canUndo)
        assertEquals(3, stack.size)
        assertEquals(4, stack.pop()?.feedWidgetId)
        assertEquals(3, stack.pop()?.feedWidgetId)
        assertEquals(2, stack.pop()?.feedWidgetId)
        assertNull(stack.pop())
        assertFalse(stack.canUndo)
    }

    @Test
    fun editModeUndoStack_clearResetsAllSnapshots() {
        val stack = EditModeUndoStack(maxSnapshots = 5)
        stack.push(OrbitLayout(feedWidgetId = 10))
        stack.push(OrbitLayout(feedWidgetId = 20))
        assertEquals(2, stack.size)

        stack.clear()
        assertEquals(0, stack.size)
        assertFalse(stack.canUndo)
        assertNull(stack.pop())
    }

    // ── BackTargetResolver ──────────────────────────────────────────────────

    @Test
    fun backTargetResolver_enforcesStrictOverlayPrecedence() {
        val allOpen = BackNavigationState(
            mindfulOpen = true,
            paletteOpen = true,
            popupWidgetOpen = true,
            folderOpen = true,
            drawerOpen = true,
            feedPageEnabled = true,
            currentPagerItem = 2
        )
        assertEquals(PredictiveBackTarget.MINDFUL, BackTargetResolver.resolve(allOpen))
        assertEquals(
            PredictiveBackTarget.PALETTE,
            BackTargetResolver.resolve(allOpen.copy(mindfulOpen = false))
        )
        assertEquals(
            PredictiveBackTarget.POPUP_WIDGET,
            BackTargetResolver.resolve(allOpen.copy(mindfulOpen = false, paletteOpen = false))
        )
        assertEquals(
            PredictiveBackTarget.FOLDER,
            BackTargetResolver.resolve(
                allOpen.copy(mindfulOpen = false, paletteOpen = false, popupWidgetOpen = false)
            )
        )
        assertEquals(
            PredictiveBackTarget.DRAWER,
            BackTargetResolver.resolve(
                allOpen.copy(
                    mindfulOpen = false,
                    paletteOpen = false,
                    popupWidgetOpen = false,
                    folderOpen = false
                )
            )
        )
        assertEquals(
            PredictiveBackTarget.PAGER_RETURN,
            BackTargetResolver.resolve(
                allOpen.copy(
                    mindfulOpen = false,
                    paletteOpen = false,
                    popupWidgetOpen = false,
                    folderOpen = false,
                    drawerOpen = false
                )
            )
        )
    }

    @Test
    fun backTargetResolver_handlesHomeIndexWithAndWithoutFeed() {
        val base = BackNavigationState(
            mindfulOpen = false,
            paletteOpen = false,
            popupWidgetOpen = false,
            folderOpen = false,
            drawerOpen = false,
            feedPageEnabled = true,
            currentPagerItem = 1
        )
        assertEquals(PredictiveBackTarget.NONE, BackTargetResolver.resolve(base))
        assertEquals(PredictiveBackTarget.PAGER_RETURN, BackTargetResolver.resolve(base.copy(currentPagerItem = 0)))
        assertEquals(PredictiveBackTarget.PAGER_RETURN, BackTargetResolver.resolve(base.copy(currentPagerItem = 2)))

        val noFeed = base.copy(feedPageEnabled = false, currentPagerItem = 0)
        assertEquals(PredictiveBackTarget.NONE, BackTargetResolver.resolve(noFeed))
        assertEquals(PredictiveBackTarget.PAGER_RETURN, BackTargetResolver.resolve(noFeed.copy(currentPagerItem = 1)))
    }

    // ── WidgetResizeMath ────────────────────────────────────────────────────

    @Test
    fun widgetResizeMath_resizesAllFourEdgesWithBoundsClamping() {
        val start = HomeWidgetItem("w1", widgetIds = listOf(1), col = 1, row = 1, colSpan = 2, rowSpan = 2)

        val expandLeft = WidgetResizeMath.applyEdgeResize(
            current = start,
            startCol = 1, startRow = 1, startColSpan = 2, startRowSpan = 2,
            edge = ResizeEdge.LEFT, dCols = -3, dRows = 0, cols = 4, rows = 4, otherBlockedSlots = emptySet()
        )
        assertNotNull(expandLeft)
        assertEquals(0, expandLeft!!.col)
        assertEquals(3, expandLeft.colSpan)

        val shrinkLeftToMin = WidgetResizeMath.applyEdgeResize(
            current = start,
            startCol = 1, startRow = 1, startColSpan = 2, startRowSpan = 2,
            edge = ResizeEdge.LEFT, dCols = 5, dRows = 0, cols = 4, rows = 4, otherBlockedSlots = emptySet()
        )
        assertNotNull(shrinkLeftToMin)
        assertEquals(2, shrinkLeftToMin!!.col)
        assertEquals(1, shrinkLeftToMin.colSpan)

        val expandRight = WidgetResizeMath.applyEdgeResize(
            current = start,
            startCol = 1, startRow = 1, startColSpan = 2, startRowSpan = 2,
            edge = ResizeEdge.RIGHT, dCols = 5, dRows = 0, cols = 4, rows = 4, otherBlockedSlots = emptySet()
        )
        assertEquals(3, expandRight!!.colSpan)

        val expandTop = WidgetResizeMath.applyEdgeResize(
            current = start,
            startCol = 1, startRow = 1, startColSpan = 2, startRowSpan = 2,
            edge = ResizeEdge.TOP, dCols = 0, dRows = -2, cols = 4, rows = 4, otherBlockedSlots = emptySet()
        )
        assertEquals(0, expandTop!!.row)
        assertEquals(3, expandTop.rowSpan)

        val expandBottom = WidgetResizeMath.applyEdgeResize(
            current = start,
            startCol = 1, startRow = 1, startColSpan = 2, startRowSpan = 2,
            edge = ResizeEdge.BOTTOM, dCols = 0, dRows = 4, cols = 4, rows = 4, otherBlockedSlots = emptySet()
        )
        assertEquals(3, expandBottom!!.rowSpan)
    }

    @Test
    fun widgetResizeMath_rejectsCollisionsOnResizeAndMove() {
        val start = HomeWidgetItem("w1", widgetIds = listOf(1), col = 0, row = 0, colSpan = 2, rowSpan = 1)
        // Slot 2 is (row=0, col=2) on a 4-col grid
        val blocked = setOf(2)

        val blockedResize = WidgetResizeMath.applyEdgeResize(
            current = start,
            startCol = 0, startRow = 0, startColSpan = 2, startRowSpan = 1,
            edge = ResizeEdge.RIGHT, dCols = 1, dRows = 0, cols = 4, rows = 4, otherBlockedSlots = blocked
        )
        assertNull(blockedResize)

        val blockedMove = WidgetResizeMath.applyBoxMove(
            current = start,
            startCol = 0, startRow = 0, dCols = 1, dRows = 0, cols = 4, rows = 4, otherBlockedSlots = blocked
        )
        assertNull(blockedMove)

        val validMove = WidgetResizeMath.applyBoxMove(
            current = start,
            startCol = 0, startRow = 0, dCols = 0, dRows = 2, cols = 4, rows = 4, otherBlockedSlots = blocked
        )
        assertNotNull(validMove)
        assertEquals(0, validMove!!.col)
        assertEquals(2, validMove.row)
    }

    // ── WidgetSpanMath ──────────────────────────────────────────────────────

    @Test
    fun widgetSpanMath_prefersTargetCellsAndClampsToGrid() {
        assertEquals(3 to 2, WidgetSpanMath.computeNaturalSpan(100, 100, 3, 2, cols = 4, rows = 4))
        // Exceeding grid dimensions clamps width to cols and height to rows - 1
        assertEquals(4 to 3, WidgetSpanMath.computeNaturalSpan(100, 100, 8, 8, cols = 4, rows = 4))
        // Fallback dp formula when targetCellWidth/Height == 0
        assertEquals(2 to 1, WidgetSpanMath.computeNaturalSpan(minWidthDp = 110, minHeightDp = 40, 0, 0, cols = 4, rows = 4))
    }

    // ── SettingsSystemHelper ────────────────────────────────────────────────

    @Test
    fun settingsSystemHelper_readBoundedUtf8HandlesLimitsAndUnicode() {
        val text = "Orbit ✦ Backup ✓"
        val bytes = text.toByteArray(Charsets.UTF_8)

        assertEquals(text, SettingsSystemHelper.readBoundedUtf8(ByteArrayInputStream(bytes), bytes.size))
        assertEquals(text, SettingsSystemHelper.readBoundedUtf8(ByteArrayInputStream(bytes), bytes.size + 100))
        assertNull(SettingsSystemHelper.readBoundedUtf8(ByteArrayInputStream(bytes), bytes.size - 1))
        assertNull(SettingsSystemHelper.readBoundedUtf8(ByteArrayInputStream(bytes), -1))
    }

    @Test
    fun settingsSystemHelper_countsPermissionsAndMapsAllLabels() {
        val none = SettingsSystemHelper.PermissionFlags(false, false, false, false, false, false, false)
        assertEquals(0, SettingsSystemHelper.countGranted(none))

        val some = none.copy(defaultHome = true, notificationAccess = true, bluetooth = true)
        assertEquals(3, SettingsSystemHelper.countGranted(some))

        val all = SettingsSystemHelper.PermissionFlags(true, true, true, true, true, true, true)
        assertEquals(7, SettingsSystemHelper.countGranted(all))

        IconShape.values().forEach { shape ->
            assertTrue(SettingsSystemHelper.iconShapeLabel(shape).isNotBlank())
        }
        DockSearchAction.values().forEach { action ->
            assertTrue(SettingsSystemHelper.dockActionLabel(action).isNotBlank())
        }
    }

    // ── CommandPaletteExecutor ──────────────────────────────────────────────

    @Test
    fun commandPaletteExecutor_selectPrimaryGoResultPrioritizesInstantThenFirst() {
        assertNull(CommandPaletteExecutor.selectPrimaryGoResult(emptyList()))

        val web = SearchResult.WebSearch(id = "web_1", query = "orbit")
        val calc = SearchResult.Calculation(id = "calc_1", query = "2+2", formattedResult = "4", subtitle = "2+2")
        val cmd = SearchResult.SystemCommand(id = "cmd_1", title = "Flashlight", subtitle = "Toggle", commandId = "flashlight")
        assertEquals(calc, CommandPaletteExecutor.selectPrimaryGoResult(listOf(web, cmd, calc)))
        assertEquals(cmd, CommandPaletteExecutor.selectPrimaryGoResult(listOf(cmd, web)))
        assertEquals(web, CommandPaletteExecutor.selectPrimaryGoResult(listOf(web)))
    }

    // ── Delegated HomePageEngine & OrbitLayoutEngine parity ─────────────────

    @Test
    fun extractedEngines_preserveOverflowRebalanceAndDockTransfer() {
        val items = (1..18).map { i ->
            WorkspaceItem.App("a$i", AppKey("pkg.$i", "Main", 0L), slot = -1)
        }
        val initial = OrbitLayout(pages = listOf(HomePage(id = "p0", items = items)))
        var counter = 0
        val rebalanced = initial.rebalanceOverflow(gridColumns = 4, gridRows = 4) { "p_${++counter}" }
        assertEquals(2, rebalanced.effectivePages().size)
        assertEquals(16, rebalanced.effectivePages()[0].items.size)
        assertEquals(2, rebalanced.effectivePages()[1].items.size)

        val toDock = rebalanced.moveHomeItemToDock(fromPageIndex = 0, itemId = "a1", dockInsertIndex = 0, maxDockSlots = 4)
        assertEquals(15, toDock.effectivePages()[0].items.size)
        assertEquals(1, toDock.dock.size)
        assertEquals("a1", toDock.dock[0].id)
    }
}
