package com.orbit.launcher.core

import kotlin.math.abs

data class DragSlotRect(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float
) {
    val width: Float get() = right - left
    val height: Float get() = bottom - top
    val centerX: Float get() = (left + right) * 0.5f
    val centerY: Float get() = (top + bottom) * 0.5f
}

enum class DragCellZone {
    NONE,
    EMPTY_SLOT,
    MERGE_CORE,
    DISPLACE_EDGE
}

enum class EditGestureIntent {
    STILL_PENDING,
    PAGING_SWIPE,
    HOLD_LIFT
}

/**
 * Pure geometry helpers for Home grid drag-to-reorder, free empty-cell placement,
 * tightened folder-grouping zones with hysteresis, velocity-gated reflow,
 * Edit Mode swipe-vs-hold disambiguation, and monotonic overlay blur math.
 */
object HomeDragMath {
    const val MERGE_CORE_ENTER_FACTOR = 0.32f
    const val MERGE_CORE_EXIT_FACTOR = 0.38f
    const val DEFAULT_SPEED_DEFER_DP_PER_SEC = 720f
    const val EDIT_HOLD_LIFT_MS = 160L
    const val MERGE_HOLD_RING_MS = 160L
    const val DISPLACE_DWELL_MS = 150L
    const val IDLE_SETTLE_MS = 55L

    /**
     * Classifies pointer position relative to [slot] with a centered icon core
     * (±0.32 width/height) and entry/exit hysteresis (±0.38 once actively arming/merging)
     * so intentional drops onto an app group cleanly while outer-rim hovers displace.
     */
    fun classifyCellZone(
        x: Float,
        y: Float,
        slot: DragSlotRect,
        isOccupiedByOther: Boolean,
        currentlyMergingSameCell: Boolean
    ): DragCellZone {
        if (slot.width <= 0f || slot.height <= 0f) return DragCellZone.NONE
        if (!isOccupiedByOther) return DragCellZone.EMPTY_SLOT

        val radiusFactor = if (currentlyMergingSameCell) MERGE_CORE_EXIT_FACTOR else MERGE_CORE_ENTER_FACTOR
        val insideMerge = abs(x - slot.centerX) <= slot.width * radiusFactor &&
            abs(y - slot.centerY) <= slot.height * radiusFactor
        return if (insideMerge) DragCellZone.MERGE_CORE else DragCellZone.DISPLACE_EDGE
    }

    /**
     * Decides whether releasing the finger ([isFinalDrop]) over an occupied cell should commit
     * a folder merge. Preserves an already-armed merge against slight thumb-lift roll onto the
     * cell rim, and honors intentional center drops directly inside [DragCellZone.MERGE_CORE].
     */
    fun shouldCommitMergeOnFinalDrop(
        zone: DragCellZone,
        alreadyArmedOnSameCell: Boolean,
        canMergeWithOcc: Boolean
    ): Boolean {
        if (!canMergeWithOcc) return false
        if (alreadyArmedOnSameCell) return true
        return zone == DragCellZone.MERGE_CORE
    }

    fun shouldDeferReflowForSpeed(
        speedDpPerSec: Float,
        thresholdDpPerSec: Float = DEFAULT_SPEED_DEFER_DP_PER_SEC
    ): Boolean {
        return speedDpPerSec > thresholdDpPerSec
    }

    /**
     * Disambiguates immediate horizontal page swipes from intentional short-hold icon lifting
     * inside Edit Mode. Horizontal motion past touch slop before [holdThresholdMs] immediately
     * releases to the screen carousel; staying stationary until [holdThresholdMs] lifts the icon.
     */
    fun classifyEditSwipeVsHold(
        dxPx: Float,
        dyPx: Float,
        elapsedMs: Long,
        touchSlopPx: Float,
        holdThresholdMs: Long = EDIT_HOLD_LIFT_MS
    ): EditGestureIntent {
        val absDx = abs(dxPx)
        val absDy = abs(dyPx)
        val safeSlop = touchSlopPx.coerceAtLeast(1f)
        if (elapsedMs < holdThresholdMs) {
            if (absDx > safeSlop * 0.65f && absDx >= absDy * 0.9f) {
                return EditGestureIntent.PAGING_SWIPE
            }
            return EditGestureIntent.STILL_PENDING
        }
        if (absDx <= safeSlop && absDy <= safeSlop) {
            return EditGestureIntent.HOLD_LIFT
        }
        return if (absDx >= absDy * 0.9f) EditGestureIntent.PAGING_SWIPE else EditGestureIntent.STILL_PENDING
    }

    /**
     * Computes monotonic overlay blur progress so a dismissing overlay never causes the
     * coordinator to snap blur/dim back up to 1f mid-close.
     */
    fun resolveOverlayBlurProgress(
        requestedProgress: Float?,
        otherNonClosingOverlayOpen: Boolean
    ): Float {
        if (otherNonClosingOverlayOpen) return 1f
        return (requestedProgress ?: 0f).coerceIn(0f, 1f)
    }

    /**
     * Maps signed horizontal drag velocity (dp/sec) to a subtle tactile card tilt in degrees.
     */
    fun computeVelocityTiltDeg(vxDpPerSec: Float, maxTiltDeg: Float = 4.2f): Float {
        if (abs(vxDpPerSec) < 30f) return 0f
        return (vxDpPerSec / 420f).coerceIn(-1f, 1f) * maxTiltDeg
    }

    /**
     * Finds the nearest grid cell index by squared Euclidean distance to cell centers,
     * provided (x, y) is within [maxSnapPaddingPx] of the overall grid bounding box.
     */
    fun findNearestSlot(
        x: Float,
        y: Float,
        slots: List<DragSlotRect>,
        maxSnapPaddingPx: Float,
        blockedSlots: Set<Int> = emptySet()
    ): Int {
        if (slots.isEmpty()) return -1
        var minL = Float.MAX_VALUE
        var minT = Float.MAX_VALUE
        var maxR = -Float.MAX_VALUE
        var maxB = -Float.MAX_VALUE
        for (s in slots) {
            if (s.left < minL) minL = s.left
            if (s.top < minT) minT = s.top
            if (s.right > maxR) maxR = s.right
            if (s.bottom > maxB) maxB = s.bottom
        }
        if (x < minL - maxSnapPaddingPx || x > maxR + maxSnapPaddingPx ||
            y < minT - maxSnapPaddingPx || y > maxB + maxSnapPaddingPx
        ) {
            return -1
        }
        var bestIdx = -1
        var bestDistSq = Float.MAX_VALUE
        for (i in slots.indices) {
            if (i in blockedSlots) continue
            val dx = x - slots[i].centerX
            val dy = y - slots[i].centerY
            val distSq = dx * dx + dy * dy
            if (distSq < bestDistSq) {
                bestDistSq = distSq
                bestIdx = i
            }
        }
        return bestIdx
    }

    /**
     * Tightened inner center core (44% width x 44% height around cell center) so dragging
     * past an app does not unintentionally trigger folder grouping.
     */
    fun isInsideMergeCore(x: Float, y: Float, slot: DragSlotRect): Boolean {
        if (slot.width <= 0f || slot.height <= 0f) return false
        return abs(x - slot.centerX) <= slot.width * MERGE_CORE_ENTER_FACTOR &&
            abs(y - slot.centerY) <= slot.height * MERGE_CORE_ENTER_FACTOR
    }

    /**
     * Computes where an item originally at [index] should visually preview-shift while
     * dragging [sourceIndex] onto [targetIndex]. Matches HomePage.moveItem(sourceIndex, targetIndex).
     */
    fun computePreviewShiftSlot(index: Int, sourceIndex: Int, targetIndex: Int): Int {
        if (sourceIndex == targetIndex || index == sourceIndex) return index
        return when {
            sourceIndex < targetIndex && index in (sourceIndex + 1)..targetIndex -> index - 1
            sourceIndex > targetIndex && index in targetIndex until sourceIndex -> index + 1
            else -> index
        }
    }

    /**
     * Computes where an existing item at [index] on a destination page visually shifts when
     * inserting a dragged item from another screen at [targetSlotIndex] (0..itemCount).
     */
    fun computeInsertPreviewShiftSlot(index: Int, targetSlotIndex: Int, itemCount: Int): Int {
        if (targetSlotIndex < 0 || index < 0 || index >= itemCount) return index
        val clampedTarget = targetSlotIndex.coerceIn(0, itemCount)
        return if (index >= clampedTarget) index + 1 else index
    }

    /**
     * Computes exact target visual cell indices (`itemId -> destinationCell`) matching
     * `HomePage.placeItemAtSlot` / `HomePage.insertItemAtSlot`.
     * Dropping into an empty cell produces zero shifts for all other items.
     */
    fun computeCellDropPreviewShifts(
        occupiedSlots: Map<Int, String>,
        movingItemId: String?,
        targetSlot: Int,
        capacity: Int,
        blockedSlots: Set<Int> = emptySet()
    ): Map<String, Int> {
        if (capacity <= 0 || targetSlot !in 0 until capacity || targetSlot in blockedSlots) {
            return occupiedSlots.entries.associate { (s, id) -> id to s }
        }
        val working = HashMap<Int, String>(occupiedSlots.size)
        var oldSlot = -1
        for ((s, id) in occupiedSlots) {
            if (s in 0 until capacity && s !in blockedSlots) {
                if (movingItemId != null && id == movingItemId) {
                    oldSlot = s
                } else {
                    working[s] = id
                }
            }
        }
        if (working.containsKey(targetSlot)) {
            val freeBackward = (targetSlot - 1 downTo 0).filter { it !in blockedSlots }
            val freeForward = (targetSlot + 1 until capacity).filter { it !in blockedSlots }
            val backwardGapIdx = freeBackward.indexOfFirst { !working.containsKey(it) }
            val forwardGapIdx = freeForward.indexOfFirst { !working.containsKey(it) }
            val shiftBackward = when {
                oldSlot in 0 until targetSlot && backwardGapIdx >= 0 -> true
                oldSlot > targetSlot && forwardGapIdx >= 0 -> false
                forwardGapIdx >= 0 -> false
                backwardGapIdx >= 0 -> true
                else -> null
            }
            when (shiftBackward) {
                true -> {
                    val chain = freeBackward.subList(0, backwardGapIdx + 1).reversed() + targetSlot
                    for (i in 0 until chain.lastIndex) {
                        val toSlot = chain[i]
                        val fromSlot = chain[i + 1]
                        val id = working.remove(fromSlot)
                        if (id != null) working[toSlot] = id
                    }
                }
                false -> {
                    val chain = freeForward.subList(0, forwardGapIdx + 1).reversed() + targetSlot
                    for (i in 0 until chain.lastIndex) {
                        val toSlot = chain[i]
                        val fromSlot = chain[i + 1]
                        val id = working.remove(fromSlot)
                        if (id != null) working[toSlot] = id
                    }
                }
                null -> {
                    val afterTarget = freeForward.reversed() + targetSlot
                    for (i in 0 until afterTarget.lastIndex) {
                        val toSlot = afterTarget[i]
                        val fromSlot = afterTarget[i + 1]
                        val id = working.remove(fromSlot)
                        if (id != null) working[toSlot] = id
                    }
                }
            }
        }
        return working.entries.associate { (slotIdx, id) -> id to slotIdx }
    }
}
