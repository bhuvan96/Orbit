package com.orbit.launcher.workspace

import android.os.Handler
import android.os.SystemClock
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.EditGestureIntent
import com.orbit.launcher.core.HomeDragMath
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.widgets.WidgetStackView
import kotlin.math.abs

/**
 * Handles Edit Mode short-hold lifts, batch selection taps, peeking card taps,
 * and tile/widget hit-testing inside [HomeCockpitView].
 */
internal class HomeEditTouchHandler(
    private val hostView: View,
    private val mainHandler: Handler,
    private val touchSlop: Int,
    private val isEditMode: () -> Boolean,
    private val isEditCardFocused: () -> Boolean,
    private val isExternalDragActive: () -> Boolean,
    private val renderedItems: () -> List<WorkspaceItem>,
    private val renderedTiles: () -> List<IconTileView>,
    private val widgets: () -> List<HomeWidgetItem>,
    private val widgetViews: () -> Map<String, WidgetStackView>,
    private val selectedBatchIds: MutableSet<String>,
    private val palette: () -> OrbitPalette,
    private val onTapInactiveEditCard: () -> Unit,
    private val onBatchSelectionChanged: (Set<String>) -> Unit,
    private val onBeginWidgetPlacement: (HomeWidgetItem) -> Unit,
    private val onBeginExternalDrag: (WorkspaceItem, IconTileView, Float, Float, Float, Float) -> Unit,
    private val onBeginBatchDrag: (List<String>, IconTileView, Float, Float, Float, Float) -> Unit,
    private val onBeginWidgetDrag: (HomeWidgetItem, WidgetStackView, Float, Float, Float, Float) -> Unit
) {
    var dragSourceRenderedIdx: Int = -1
        private set
    var dragSourceWidget: HomeWidgetItem? = null
        private set

    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragDownRawX = 0f
    private var dragDownRawY = 0f
    private var dragDownTimeMs = 0L
    private var dragTouchOffsetX = 0f
    private var dragTouchOffsetY = 0f
    private var peekingTapCandidate = false

    private val holdLiftRunnable = Runnable { triggerShortHoldLift() }

    fun hasActiveCandidate(): Boolean =
        !isEditCardFocused() || dragSourceRenderedIdx >= 0 || dragSourceWidget != null

    fun cancelPending() {
        mainHandler.removeCallbacks(holdLiftRunnable)
        dragSourceRenderedIdx = -1
        dragSourceWidget = null
        peekingTapCandidate = false
    }

    fun onIntercept(ev: MotionEvent): Boolean {
        if (isExternalDragActive()) {
            mainHandler.removeCallbacks(holdLiftRunnable)
            return false
        }
        if (!isEditCardFocused()) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    peekingTapCandidate = true
                    dragDownX = ev.x; dragDownY = ev.y
                }
                MotionEvent.ACTION_MOVE -> onMove(ev)
                MotionEvent.ACTION_UP -> return onUp(ev)
                MotionEvent.ACTION_CANCEL -> onCancel()
            }
            return false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                mainHandler.removeCallbacks(holdLiftRunnable)
                dragSourceRenderedIdx = -1
                dragSourceWidget = null
                dragDownX = ev.x; dragDownY = ev.y
                dragDownRawX = ev.rawX; dragDownRawY = ev.rawY
                dragDownTimeMs = SystemClock.uptimeMillis()

                val hitIdx = findRenderedTileAt(ev.x, ev.y)
                if (hitIdx >= 0) {
                    val child = renderedTiles().getOrNull(hitIdx) ?: return false
                    val rect = rectInHost(child)
                    if (child.isPointInRemoveBadge(ev.x - rect.left, ev.y - rect.top)) return false
                    dragSourceRenderedIdx = hitIdx
                    dragTouchOffsetX = ev.x - rect.left
                    dragTouchOffsetY = ev.y - rect.top
                    mainHandler.postDelayed(holdLiftRunnable, HomeDragMath.EDIT_HOLD_LIFT_MS)
                } else {
                    val hitWidget = findWidgetAt(ev.x, ev.y)
                    if (hitWidget != null) {
                        dragSourceWidget = hitWidget
                        mainHandler.postDelayed(holdLiftRunnable, HomeDragMath.EDIT_HOLD_LIFT_MS)
                    }
                }
                return false
            }
            MotionEvent.ACTION_MOVE -> onMove(ev)
            MotionEvent.ACTION_UP -> return onUp(ev)
            MotionEvent.ACTION_CANCEL -> onCancel()
        }
        return false
    }

    fun onMove(ev: MotionEvent) {
        if (!isEditCardFocused()) {
            if (abs(ev.x - dragDownX) > touchSlop || abs(ev.y - dragDownY) > touchSlop) {
                peekingTapCandidate = false
            }
            return
        }
        if (dragSourceRenderedIdx >= 0 || dragSourceWidget != null) {
            val dx = ev.x - dragDownX
            val dy = ev.y - dragDownY
            val intent = HomeDragMath.classifyEditSwipeVsHold(dx, dy, SystemClock.uptimeMillis() - dragDownTimeMs, touchSlop.toFloat())
            if (intent == EditGestureIntent.PAGING_SWIPE || abs(dx) > touchSlop * 0.65f || abs(dy) > touchSlop * 0.65f) {
                mainHandler.removeCallbacks(holdLiftRunnable)
                dragSourceRenderedIdx = -1
                dragSourceWidget = null
            }
        }
    }

    fun onUp(ev: MotionEvent): Boolean {
        if (!isEditCardFocused()) {
            val wasTap = peekingTapCandidate
            peekingTapCandidate = false
            if (wasTap) {
                onTapInactiveEditCard()
                return true
            }
            return false
        }
        mainHandler.removeCallbacks(holdLiftRunnable)
        val src = dragSourceRenderedIdx
        val widget = dragSourceWidget
        dragSourceRenderedIdx = -1
        dragSourceWidget = null
        hostView.parent?.requestDisallowInterceptTouchEvent(false)
        if (abs(ev.x - dragDownX) <= touchSlop * 0.75f && abs(ev.y - dragDownY) <= touchSlop * 0.75f) {
            if (src >= 0) {
                val item = renderedItems().getOrNull(src)
                val tile = renderedTiles().getOrNull(src)
                if (item != null && tile != null) {
                    val p = palette()
                    if (item.id in selectedBatchIds) {
                        selectedBatchIds.remove(item.id)
                        tile.setBatchSelected(false, p)
                    } else {
                        selectedBatchIds.add(item.id)
                        tile.setBatchSelected(true, p)
                    }
                    OrbitUi.haptic(hostView, HapticFeedbackConstants.CLOCK_TICK)
                    onBatchSelectionChanged(selectedBatchIds.toSet())
                    return true
                }
            } else if (widget != null) {
                onBeginWidgetPlacement(widget)
                return true
            }
        }
        return false
    }

    fun onCancel() {
        peekingTapCandidate = false
        mainHandler.removeCallbacks(holdLiftRunnable)
        dragSourceRenderedIdx = -1
        dragSourceWidget = null
        if (!isExternalDragActive()) {
            hostView.parent?.requestDisallowInterceptTouchEvent(false)
        }
    }

    private fun triggerShortHoldLift() {
        if (!isEditMode() || !isEditCardFocused() || isExternalDragActive()) return
        val srcIdx = dragSourceRenderedIdx
        if (srcIdx >= 0) {
            dragSourceRenderedIdx = -1
            val child = renderedTiles().getOrNull(srcIdx) ?: return
            val item = renderedItems().getOrNull(srcIdx) ?: return
            hostView.parent?.requestDisallowInterceptTouchEvent(true)
            OrbitUi.haptic(child, HapticFeedbackConstants.LONG_PRESS)
            if (selectedBatchIds.size > 1 && item.id in selectedBatchIds) {
                onBeginBatchDrag(selectedBatchIds.toList(), child, dragDownRawX, dragDownRawY, dragTouchOffsetX, dragTouchOffsetY)
            } else {
                onBeginExternalDrag(item, child, dragDownRawX, dragDownRawY, dragTouchOffsetX, dragTouchOffsetY)
            }
            return
        }
        val widget = dragSourceWidget ?: return
        dragSourceWidget = null
        val wv = widgetViews()[widget.id] ?: return
        hostView.parent?.requestDisallowInterceptTouchEvent(true)
        OrbitUi.haptic(wv, HapticFeedbackConstants.LONG_PRESS)
        val loc = IntArray(2)
        wv.getLocationInWindow(loc)
        onBeginWidgetDrag(widget, wv, dragDownRawX, dragDownRawY, (dragDownRawX - loc[0]).coerceIn(0f, wv.width.toFloat()), (dragDownRawY - loc[1]).coerceIn(0f, wv.height.toFloat()))
    }

    fun rectInHost(child: View): DragSlotRect {
        var l = 0f; var t = 0f; var cur: View? = child
        while (cur != null && cur !== hostView) {
            l += cur.left; t += cur.top; cur = cur.parent as? View
        }
        return DragSlotRect(l, t, l + child.width, t + child.height)
    }

    private fun findRenderedTileAt(x: Float, y: Float): Int {
        val tiles = renderedTiles()
        for (i in tiles.indices) {
            val r = rectInHost(tiles[i])
            if (x in r.left..r.right && y in r.top..r.bottom) return i
        }
        return -1
    }

    private fun findWidgetAt(x: Float, y: Float): HomeWidgetItem? {
        val views = widgetViews()
        for (w in widgets()) {
            val wv = views[w.id] ?: continue
            if (wv.visibility != View.VISIBLE) continue
            val r = rectInHost(wv)
            if (x in r.left..r.right && y in r.top..r.bottom) return w
        }
        return null
    }
}
