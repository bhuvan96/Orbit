package com.orbit.launcher.core

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure JVM-testable spatial reflow engine for Phase 5:
 * - Real-time app parting around moving/resizing widgets
 * - ColorOS-style 2x2 large folder expansion & collision-free anchor solving
 * - Widget-onto-widget Smart Stack overlap detection
 */
object SpatialReflowEngine {

    const val STACK_OVERLAP_THRESHOLD = 0.55f

    /**
     * Computes the occupied grid cells for a multi-cell folder (e.g. 2x2) anchored at [anchorSlot].
     * Automatically clamps the anchor inside `[0..cols-spanCols] x [0..rows-spanRows]`.
     */
    fun folderOccupiedSlots(
        anchorSlot: Int,
        spanCols: Int,
        spanRows: Int,
        cols: Int,
        rows: Int
    ): Set<Int> {
        if (cols <= 0 || rows <= 0) return emptySet()
        val sc = spanCols.coerceIn(1, cols)
        val sr = spanRows.coerceIn(1, rows)
        val rawRow = if (anchorSlot >= 0) anchorSlot / cols else 0
        val rawCol = if (anchorSlot >= 0) anchorSlot % cols else 0
        val startCol = rawCol.coerceIn(0, (cols - sc).coerceAtLeast(0))
        val startRow = rawRow.coerceIn(0, (rows - sr).coerceAtLeast(0))
        val out = LinkedHashSet<Int>(sc * sr)
        for (r in startRow until startRow + sr) {
            for (c in startCol until startCol + sc) {
                out += r * cols + c
            }
        }
        return out
    }

    /**
     * Clamps a multi-cell folder anchor slot so its entire `[spanCols x spanRows]` footprint fits inside the grid.
     */
    fun clampFolderAnchorSlot(
        anchorSlot: Int,
        spanCols: Int,
        spanRows: Int,
        cols: Int,
        rows: Int
    ): Int {
        if (cols <= 0 || rows <= 0) return 0
        val sc = spanCols.coerceIn(1, cols)
        val sr = spanRows.coerceIn(1, rows)
        val rawRow = if (anchorSlot >= 0) anchorSlot / cols else 0
        val rawCol = if (anchorSlot >= 0) anchorSlot % cols else 0
        val startCol = rawCol.coerceIn(0, (cols - sc).coerceAtLeast(0))
        val startRow = rawRow.coerceIn(0, (rows - sr).coerceAtLeast(0))
        return startRow * cols + startCol
    }

    /**
     * Computes live preview slot shifts for 1x1 items when a widget or 2x2 folder footprint
     * moves over [footprintSlots]. Items not intersecting [footprintSlots] stay put; intersecting
     * items slide to the nearest free unblocked slots (returning -1 for any item that overflows).
     */
    fun computePartingPreviewShifts(
        occupiedSlots: Map<Int, String>,
        footprintSlots: Set<Int>,
        otherBlockedSlots: Set<Int>,
        capacity: Int
    ): Map<String, Int> {
        if (capacity <= 0) return occupiedSlots.entries.associate { (s, id) -> id to s }
        val totalBlocked = HashSet<Int>(footprintSlots.size + otherBlockedSlots.size).apply {
            addAll(footprintSlots)
            addAll(otherBlockedSlots)
        }
        val result = HashMap<String, Int>(occupiedSlots.size)
        val used = HashSet<Int>(occupiedSlots.size)
        val collided = ArrayList<Pair<Int, String>>()

        for ((slot, id) in occupiedSlots.entries.sortedBy { it.key }) {
            if (slot !in totalBlocked && slot in 0 until capacity) {
                result[id] = slot
                used += slot
            } else {
                collided += slot to id
            }
        }

        for ((origSlot, id) in collided) {
            val target = findNearestFreeSlot(origSlot, used, totalBlocked, capacity)
            if (target >= 0) {
                result[id] = target
                used += target
            } else {
                result[id] = -1
            }
        }
        return result
    }

    /**
     * Computes the fractional overlap between two grid rectangles relative to the smaller rectangle.
     * Used to detect when a dragged widget should auto-stack onto an existing widget.
     */
    fun computeRectOverlapFraction(a: DragSlotRect, b: DragSlotRect): Float {
        val interL = max(a.left, b.left)
        val interT = max(a.top, b.top)
        val interR = min(a.right, b.right)
        val interB = min(a.bottom, b.bottom)
        val interW = (interR - interL).coerceAtLeast(0f)
        val interH = (interB - interT).coerceAtLeast(0f)
        val interArea = interW * interH
        if (interArea <= 0f) return 0f
        val areaA = (a.width * a.height).coerceAtLeast(1f)
        val areaB = (b.width * b.height).coerceAtLeast(1f)
        val denom = min(areaA, areaB).coerceAtLeast(1f)
        return (interArea / denom).coerceIn(0f, 1f)
    }

    fun shouldTriggerWidgetStack(overlapFraction: Float): Boolean =
        overlapFraction >= STACK_OVERLAP_THRESHOLD

    /**
     * Finds the best 2x2 anchor slot for expanding [folder] near its current [preferredSlot],
     * avoiding all [widgetBlockedSlots] and preferring positions with minimal displaced apps.
     */
    fun findBestLargeFolderAnchor(
        preferredSlot: Int,
        widgetBlockedSlots: Set<Int>,
        occupiedItemSlots: Set<Int>,
        cols: Int,
        rows: Int,
        spanCols: Int = 2,
        spanRows: Int = 2
    ): Int? {
        if (cols < spanCols || rows < spanRows) return null
        val prefR = if (preferredSlot >= 0) preferredSlot / cols else 0
        val prefC = if (preferredSlot >= 0) preferredSlot % cols else 0

        var bestAnchor: Int? = null
        var bestScore = Int.MAX_VALUE
        for (r in 0..(rows - spanRows)) {
            for (c in 0..(cols - spanCols)) {
                val anchor = r * cols + c
                val footprint = folderOccupiedSlots(anchor, spanCols, spanRows, cols, rows)
                if (footprint.any { it in widgetBlockedSlots }) continue
                val appCollisions = footprint.count { it in occupiedItemSlots }
                val dist = abs(r - prefR) + abs(c - prefC)
                val coversPreferred = if (preferredSlot in footprint) 0 else 20
                val score = coversPreferred + dist * 6 + appCollisions * 4
                if (score < bestScore) {
                    bestScore = score
                    bestAnchor = anchor
                }
            }
        }
        return bestAnchor
    }

    private fun findNearestFreeSlot(
        preferred: Int,
        used: Set<Int>,
        blocked: Set<Int>,
        capacity: Int
    ): Int {
        val start = preferred.coerceIn(0, (capacity - 1).coerceAtLeast(0))
        if (start !in blocked && start !in used) return start
        for (offset in 1 until capacity) {
            val f = start + offset
            if (f < capacity && f !in blocked && f !in used) return f
            val b = start - offset
            if (b >= 0 && b !in blocked && b !in used) return b
        }
        return -1
    }
}
