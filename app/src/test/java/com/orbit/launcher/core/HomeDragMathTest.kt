package com.orbit.launcher.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeDragMathTest {

    private val grid2x2 = listOf(
        DragSlotRect(0f, 0f, 100f, 100f),
        DragSlotRect(120f, 0f, 220f, 100f),
        DragSlotRect(0f, 120f, 100f, 220f),
        DragSlotRect(120f, 120f, 220f, 220f)
    )

    @Test
    fun findNearestSlotHitsExactAndSnapsAcrossGapsAndMargins() {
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
    fun isInsideMergeCoreRequiresCenterProximity() {
        val slot = grid2x2[0] // center (50, 50), 100x100 -> core +-24 -> 26..74
        assertTrue(HomeDragMath.isInsideMergeCore(50f, 50f, slot))
        assertTrue(HomeDragMath.isInsideMergeCore(68f, 65f, slot))
        assertFalse(HomeDragMath.isInsideMergeCore(15f, 50f, slot))
        assertFalse(HomeDragMath.isInsideMergeCore(50f, 85f, slot))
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
