package com.orbit.launcher

import com.orbit.launcher.core.DragCellZone
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.EditGestureIntent
import com.orbit.launcher.core.HomeDragMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrecisionEditDragTest {

    @Test
    fun precisionDragTimingAndGeometryConstantsMatchSpec() {
        assertEquals(0.32f, HomeDragMath.MERGE_CORE_ENTER_FACTOR, 0.0001f)
        assertEquals(0.38f, HomeDragMath.MERGE_CORE_EXIT_FACTOR, 0.0001f)
        assertEquals(720f, HomeDragMath.DEFAULT_SPEED_DEFER_DP_PER_SEC, 0.0001f)
        assertEquals(160L, HomeDragMath.EDIT_HOLD_LIFT_MS)
        assertEquals(160L, HomeDragMath.MERGE_HOLD_RING_MS)
        assertEquals(150L, HomeDragMath.DISPLACE_DWELL_MS)
        assertEquals(55L, HomeDragMath.IDLE_SETTLE_MS)
    }

    @Test
    fun editModeImmediateHorizontalSwipeReleasesBeforeHoldThreshold() {
        val slop = 24f
        // Immediate horizontal swipe at 40ms cleanly routes to carousel paging
        assertEquals(
            EditGestureIntent.PAGING_SWIPE,
            HomeDragMath.classifyEditSwipeVsHold(
                dxPx = 20f,
                dyPx = 4f,
                elapsedMs = 40L,
                touchSlopPx = slop
            )
        )
        // Negative (leftward) swipe works identically
        assertEquals(
            EditGestureIntent.PAGING_SWIPE,
            HomeDragMath.classifyEditSwipeVsHold(
                dxPx = -18f,
                dyPx = 6f,
                elapsedMs = 75L,
                touchSlopPx = slop
            )
        )
        // Small finger jitter prior to 160ms remains pending
        assertEquals(
            EditGestureIntent.STILL_PENDING,
            HomeDragMath.classifyEditSwipeVsHold(
                dxPx = 6f,
                dyPx = 5f,
                elapsedMs = 90L,
                touchSlopPx = slop
            )
        )
        // Staying stationary until 160ms arms HOLD_LIFT
        assertEquals(
            EditGestureIntent.HOLD_LIFT,
            HomeDragMath.classifyEditSwipeVsHold(
                dxPx = 8f,
                dyPx = 9f,
                elapsedMs = 160L,
                touchSlopPx = slop
            )
        )
        // Large horizontal motion after 160ms still classifies as paging rather than accidental lift
        assertEquals(
            EditGestureIntent.PAGING_SWIPE,
            HomeDragMath.classifyEditSwipeVsHold(
                dxPx = 40f,
                dyPx = 10f,
                elapsedMs = 175L,
                touchSlopPx = slop
            )
        )
    }

    @Test
    fun tightenedMergeCorePreventsAccidentalGroupingNearTileEdges() {
        val slot = DragSlotRect(100f, 200f, 200f, 300f) // center (150, 250)
        // Boundary of 64% core (+/-32px) -> [118..182] x [218..282]
        assertEquals(
            DragCellZone.MERGE_CORE,
            HomeDragMath.classifyCellZone(182f, 250f, slot, isOccupiedByOther = true, currentlyMergingSameCell = false)
        )
        // Just outside 64% core (33px off center) -> DISPLACE_EDGE
        assertEquals(
            DragCellZone.DISPLACE_EDGE,
            HomeDragMath.classifyCellZone(183f, 250f, slot, isOccupiedByOther = true, currentlyMergingSameCell = false)
        )
        // Once arming/merging, hysteresis keeps MERGE_CORE up to +/-38px (188px)
        assertEquals(
            DragCellZone.MERGE_CORE,
            HomeDragMath.classifyCellZone(188f, 250f, slot, isOccupiedByOther = true, currentlyMergingSameCell = true)
        )
        // Beyond +/-38px exits merge back to safe displace
        assertEquals(
            DragCellZone.DISPLACE_EDGE,
            HomeDragMath.classifyCellZone(189f, 250f, slot, isOccupiedByOther = true, currentlyMergingSameCell = true)
        )
    }

    @Test
    fun monotonicOverlayBlurNeverSnapsBackWhenDrawerClosesAlone() {
        // Closing drawer smoothly ramps from 0.7f -> 0.25f -> 0f with no other overlay open
        assertEquals(0.7f, HomeDragMath.resolveOverlayBlurProgress(0.7f, otherNonClosingOverlayOpen = false), 0.0001f)
        assertEquals(0.25f, HomeDragMath.resolveOverlayBlurProgress(0.25f, otherNonClosingOverlayOpen = false), 0.0001f)
        assertEquals(0f, HomeDragMath.resolveOverlayBlurProgress(0f, otherNonClosingOverlayOpen = false), 0.0001f)
        assertEquals(0f, HomeDragMath.resolveOverlayBlurProgress(null, otherNonClosingOverlayOpen = false), 0.0001f)
        // Clamps out-of-range inputs cleanly
        assertEquals(1f, HomeDragMath.resolveOverlayBlurProgress(1.4f, otherNonClosingOverlayOpen = false), 0.0001f)
        assertEquals(0f, HomeDragMath.resolveOverlayBlurProgress(-0.2f, otherNonClosingOverlayOpen = false), 0.0001f)
        // If another non-closing overlay (e.g. open folder or popup) is open, blur holds at 1f
        assertEquals(1f, HomeDragMath.resolveOverlayBlurProgress(0.15f, otherNonClosingOverlayOpen = true), 0.0001f)
    }

    @Test
    fun editCarouselSlotMathHandlesFeedAndTrailingAddScreenCard() {
        // Without feed, 3 home pages, Edit Mode ON (< 9 max) -> slots 0,1,2 = home, slot 3 = add card
        assertTrue(EditCarouselSlotMath.shouldShowTrailingAddCard(inEditMode = true, homePageCount = 3, maxHomePages = 9))
        assertEquals(4, EditCarouselSlotMath.totalSlots(feedEnabled = false, homePageCount = 3, hasTrailingAddCard = true))
        assertFalse(EditCarouselSlotMath.isTrailingAddSlot(2, feedEnabled = false, homePageCount = 3, hasTrailingAddCard = true))
        assertTrue(EditCarouselSlotMath.isTrailingAddSlot(3, feedEnabled = false, homePageCount = 3, hasTrailingAddCard = true))
        // Exiting edit mode while parked on add card slot 3 safely clamps back to last real home page (2)
        assertEquals(2, EditCarouselSlotMath.clampHomeIndex(3, feedEnabled = false, homePageCount = 3))

        // With feed at slot 0, 2 home pages -> slots 0=feed, 1..2=home, 3=add card
        assertEquals(1, EditCarouselSlotMath.homeStartIndex(feedEnabled = true))
        assertEquals(4, EditCarouselSlotMath.totalSlots(feedEnabled = true, homePageCount = 2, hasTrailingAddCard = true))
        assertTrue(EditCarouselSlotMath.isTrailingAddSlot(3, feedEnabled = true, homePageCount = 2, hasTrailingAddCard = true))
        assertEquals(0, EditCarouselSlotMath.clampHomeIndex(0, feedEnabled = true, homePageCount = 2))
        assertEquals(1, EditCarouselSlotMath.clampHomeIndex(3, feedEnabled = true, homePageCount = 2))

        // At max pages (9), trailing add card is suppressed
        assertFalse(EditCarouselSlotMath.shouldShowTrailingAddCard(inEditMode = true, homePageCount = 9, maxHomePages = 9))
        assertFalse(EditCarouselSlotMath.shouldShowTrailingAddCard(inEditMode = false, homePageCount = 3, maxHomePages = 9))
    }
}
