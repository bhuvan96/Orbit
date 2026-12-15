package com.orbit.launcher

import com.orbit.launcher.core.DragCellZone
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.HomeDragMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeDragMathTest {

    @Test
    fun insertPreviewShiftsTrailingItemsWithoutMutatingLeadingItems() {
        // Empty or negative targets are no-ops
        assertEquals(0, HomeDragMath.computeInsertPreviewShiftSlot(0, -1, 4))
        assertEquals(3, HomeDragMath.computeInsertPreviewShiftSlot(3, 1, 0))

        // Insert at index 0 shifts everything right by 1
        assertEquals(1, HomeDragMath.computeInsertPreviewShiftSlot(0, 0, 4))
        assertEquals(4, HomeDragMath.computeInsertPreviewShiftSlot(3, 0, 4))

        // Insert in the middle shifts only index >= targetSlotIndex
        assertEquals(0, HomeDragMath.computeInsertPreviewShiftSlot(0, 2, 4))
        assertEquals(1, HomeDragMath.computeInsertPreviewShiftSlot(1, 2, 4))
        assertEquals(3, HomeDragMath.computeInsertPreviewShiftSlot(2, 2, 4))
        assertEquals(4, HomeDragMath.computeInsertPreviewShiftSlot(3, 2, 4))

        // Append at end (targetSlotIndex == itemCount) keeps all existing slots unchanged
        for (i in 0 until 4) {
            assertEquals(i, HomeDragMath.computeInsertPreviewShiftSlot(i, 4, 4))
        }
    }

    @Test
    fun mergeCoreRequiresCenterProximity() {
        val slot = DragSlotRect(0f, 0f, 100f, 100f)
        // 64% core = +/- 32px around center (50, 50) -> [18..82]
        assertTrue(HomeDragMath.isInsideMergeCore(50f, 50f, slot))
        assertTrue(HomeDragMath.isInsideMergeCore(82f, 50f, slot))
        assertFalse(HomeDragMath.isInsideMergeCore(83f, 50f, slot))
        assertFalse(HomeDragMath.isInsideMergeCore(90f, 50f, slot))
        assertFalse(HomeDragMath.isInsideMergeCore(10f, 10f, slot))
    }

    @Test
    fun cellDropPreviewShiftsHandleEmptyAndOccupiedTargets() {
        // Empty cell drop on sparse screen shifts zero other items
        val sparse = mapOf(0 to "a", 5 to "b")
        val emptyDrop = HomeDragMath.computeCellDropPreviewShifts(sparse, movingItemId = "a", targetSlot = 14, capacity = 20)
        assertEquals(mapOf("b" to 5), emptyDrop)

        // Same-page drag forward into occupied run pulls intermediate items backward
        val dense = mapOf(0 to "a", 1 to "b", 2 to "c", 3 to "d")
        val forwardDrop = HomeDragMath.computeCellDropPreviewShifts(dense, movingItemId = "a", targetSlot = 2, capacity = 16)
        assertEquals(mapOf("b" to 0, "c" to 1, "d" to 3), forwardDrop)

        // Cross-page insert onto occupied slot 1 shifts downstream items forward into next free slot
        val crossDrop = HomeDragMath.computeCellDropPreviewShifts(dense, movingItemId = "x", targetSlot = 1, capacity = 16)
        assertEquals(mapOf("a" to 0, "b" to 2, "c" to 3, "d" to 4), crossDrop)
    }

    @Test
    fun classifyCellZoneUsesHysteresisBetweenMergeAndDisplace() {
        val slot = DragSlotRect(0f, 0f, 100f, 100f)

        assertEquals(
            DragCellZone.NONE,
            HomeDragMath.classifyCellZone(50f, 50f, DragSlotRect(0f, 0f, 0f, 0f), true, false)
        )
        assertEquals(
            DragCellZone.EMPTY_SLOT,
            HomeDragMath.classifyCellZone(10f, 10f, slot, isOccupiedByOther = false, currentlyMergingSameCell = false)
        )
        // Inside 32% entry radius [18..82] -> MERGE_CORE
        assertEquals(
            DragCellZone.MERGE_CORE,
            HomeDragMath.classifyCellZone(50f, 50f, slot, isOccupiedByOther = true, currentlyMergingSameCell = false)
        )
        // Hysteresis band between 32% (82px) and 38% (88px): dx = 35 -> x = 85
        assertEquals(
            DragCellZone.DISPLACE_EDGE,
            HomeDragMath.classifyCellZone(85f, 50f, slot, isOccupiedByOther = true, currentlyMergingSameCell = false)
        )
        assertEquals(
            DragCellZone.MERGE_CORE,
            HomeDragMath.classifyCellZone(85f, 50f, slot, isOccupiedByOther = true, currentlyMergingSameCell = true)
        )
        // Outside 38% exit radius (dx = 40 -> x = 90) -> DISPLACE_EDGE even when previously merging
        assertEquals(
            DragCellZone.DISPLACE_EDGE,
            HomeDragMath.classifyCellZone(90f, 50f, slot, isOccupiedByOther = true, currentlyMergingSameCell = true)
        )
    }

    @Test
    fun finalDropHonorsCenterMergeAndPreservesArmedMergeOnLiftRoll() {
        // Direct drop inside MERGE_CORE groups into a folder
        assertTrue(
            HomeDragMath.shouldCommitMergeOnFinalDrop(
                zone = DragCellZone.MERGE_CORE,
                alreadyArmedOnSameCell = false,
                canMergeWithOcc = true
            )
        )
        // Slight thumb-lift roll into DISPLACE_EDGE preserves an already-armed merge
        assertTrue(
            HomeDragMath.shouldCommitMergeOnFinalDrop(
                zone = DragCellZone.DISPLACE_EDGE,
                alreadyArmedOnSameCell = true,
                canMergeWithOcc = true
            )
        )
        // Un-armed drop on outer rim displaces cleanly
        assertFalse(
            HomeDragMath.shouldCommitMergeOnFinalDrop(
                zone = DragCellZone.DISPLACE_EDGE,
                alreadyArmedOnSameCell = false,
                canMergeWithOcc = true
            )
        )
        // Non-mergeable targets (e.g., shortcuts) never merge
        assertFalse(
            HomeDragMath.shouldCommitMergeOnFinalDrop(
                zone = DragCellZone.MERGE_CORE,
                alreadyArmedOnSameCell = true,
                canMergeWithOcc = false
            )
        )
    }

    @Test
    fun shouldDeferReflowForSpeedRespectsThreshold() {
        assertFalse(HomeDragMath.shouldDeferReflowForSpeed(0f))
        assertFalse(HomeDragMath.shouldDeferReflowForSpeed(520.1f))
        assertFalse(HomeDragMath.shouldDeferReflowForSpeed(720f))
        assertTrue(HomeDragMath.shouldDeferReflowForSpeed(720.1f))
        assertTrue(HomeDragMath.shouldDeferReflowForSpeed(900f))
    }

    @Test
    fun findNearestSlotHitsExactAndSnapsAcrossGapsAndMargins() {
        val grid2x2 = listOf(
            DragSlotRect(0f, 0f, 100f, 100f),
            DragSlotRect(120f, 0f, 220f, 100f),
            DragSlotRect(0f, 120f, 100f, 220f),
            DragSlotRect(120f, 120f, 220f, 220f)
        )
        assertEquals(0, HomeDragMath.findNearestSlot(40f, 40f, grid2x2, 40f))
        // Drop inside 20px gap between slot 0 and slot 1 -> snaps to closer slot
        assertEquals(0, HomeDragMath.findNearestSlot(104f, 50f, grid2x2, 40f))
        assertEquals(1, HomeDragMath.findNearestSlot(116f, 50f, grid2x2, 40f))
        // Drop slightly past right margin -> still snaps to slot 3 instead of failing
        assertEquals(3, HomeDragMath.findNearestSlot(245f, 180f, grid2x2, 40f))
        // Drop far outside grid -> returns -1
        assertEquals(-1, HomeDragMath.findNearestSlot(350f, 180f, grid2x2, 40f))
    }

    @Test
    fun computePreviewShiftSlotMatchesMoveItemSemantics() {
        // Dragging index 0 -> target index 2: 1->0, 2->1, 3->3
        assertEquals(0, HomeDragMath.computePreviewShiftSlot(0, 0, 2))
        assertEquals(0, HomeDragMath.computePreviewShiftSlot(1, 0, 2))
        assertEquals(1, HomeDragMath.computePreviewShiftSlot(2, 0, 2))
        assertEquals(3, HomeDragMath.computePreviewShiftSlot(3, 0, 2))

        // Dragging index 3 -> target index 1: 0->0, 1->2, 2->3
        assertEquals(0, HomeDragMath.computePreviewShiftSlot(0, 3, 1))
        assertEquals(2, HomeDragMath.computePreviewShiftSlot(1, 3, 1))
        assertEquals(3, HomeDragMath.computePreviewShiftSlot(2, 3, 1))
        assertEquals(3, HomeDragMath.computePreviewShiftSlot(3, 3, 1))
    }
}
