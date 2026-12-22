package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import com.orbit.launcher.core.DragSlotRect
import kotlin.math.roundToInt

/**
 * Unified fixed-cell grid canvas for Home screens.
 * Keeps row metrics identical across all pages and aligns multi-cell widgets flush with icon edges.
 */
internal class HomeCellGrid(context: Context) : ViewGroup(context) {

    class CellLayoutParams(
        val row: Int,
        val col: Int,
        val rowSpan: Int = 1,
        val colSpan: Int = 1,
        val isWidget: Boolean = false,
        val reserveBottomLabelBand: Boolean = false
    ) : LayoutParams(MATCH_PARENT, MATCH_PARENT)

    var columns: Int = 4
    var rows: Int = 4
    var cellHeightPx: Int = 0
    var iconSizePx: Int = 0
    var widgetTopInsetPx: Int = 0
    var widgetMinHorizInsetPx: Int = 0

    init {
        clipChildren = false
        clipToPadding = false
    }

    /**
     * Matches horizontal widget edges directly with the active adaptive icon edges in each column
     * and aligns both the top edge and bottom edge with the row icons so widgets sit flush.
     */
    fun widgetInsets(colW: Int, cellH: Int): Rect {
        val density = resources.displayMetrics.density
        val activeIconPx = iconSizePx.takeIf { it > 0 } ?: (54 * density).roundToInt()
        val minHoriz = widgetMinHorizInsetPx.takeIf { it > 0 } ?: (6 * density).roundToInt()
        val horiz = ((colW - activeIconPx) / 2).coerceIn(minHoriz, (18 * density).roundToInt())
        val top = widgetTopInsetPx.takeIf { it > 0 } ?: (6 * density).roundToInt()
        val bottom = (cellH - top - activeIconPx).coerceAtLeast((8 * density).roundToInt())
        return Rect(horiz, top, horiz, bottom)
    }

    /**
     * Height of the bottom text strip underneath a home widget card, occupying the same vertical
     * label band used by adjacent app icons without overflowing past [widgetInsets].bottom.
     */
    fun widgetLabelBandPx(colW: Int, cellH: Int): Int =
        computeWidgetLabelBandPx(
            bottomInsetPx = widgetInsets(colW, cellH).bottom,
            density = resources.displayMetrics.density
        )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val cols = columns.coerceAtLeast(1)
        val rowCount = rows.coerceAtLeast(1)
        val colW = (width / cols).coerceAtLeast(1)
        val cellH = cellHeightPx.coerceAtLeast(1)
        val wInsets = widgetInsets(colW, cellH)
        val labelBandPx = widgetLabelBandPx(colW, cellH)

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val lp = child.layoutParams as? CellLayoutParams ?: continue
            val wPx = if (lp.isWidget) {
                (lp.colSpan * colW - wInsets.left - wInsets.right).coerceAtLeast(1)
            } else {
                (lp.colSpan * colW).coerceAtLeast(1)
            }
            val extraBottom = if (lp.isWidget && lp.reserveBottomLabelBand) labelBandPx else 0
            val hPx = if (lp.isWidget) {
                (lp.rowSpan * cellH - wInsets.top - wInsets.bottom + extraBottom).coerceAtLeast(1)
            } else {
                (lp.rowSpan * cellH).coerceAtLeast(1)
            }
            child.measure(
                MeasureSpec.makeMeasureSpec(wPx, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(hPx, MeasureSpec.EXACTLY)
            )
        }
        setMeasuredDimension(width, rowCount * cellH)
    }

    override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
        val cols = columns.coerceAtLeast(1)
        val width = (r - l).coerceAtLeast(cols)
        val colW = (width / cols).coerceAtLeast(1)
        val cellH = cellHeightPx.coerceAtLeast(1)
        val wInsets = widgetInsets(colW, cellH)
        val labelBandPx = widgetLabelBandPx(colW, cellH)

        for (i in 0 until childCount) {
            val child = getChildAt(i)
            val lp = child.layoutParams as? CellLayoutParams ?: continue
            val childLeft = lp.col * colW + if (lp.isWidget) wInsets.left else 0
            val childTop = lp.row * cellH + if (lp.isWidget) wInsets.top else 0
            val childW = if (lp.isWidget) {
                (lp.colSpan * colW - wInsets.left - wInsets.right).coerceAtLeast(1)
            } else {
                (lp.colSpan * colW).coerceAtLeast(1)
            }
            val extraBottom = if (lp.isWidget && lp.reserveBottomLabelBand) labelBandPx else 0
            val childH = if (lp.isWidget) {
                (lp.rowSpan * cellH - wInsets.top - wInsets.bottom + extraBottom).coerceAtLeast(1)
            } else {
                (lp.rowSpan * cellH).coerceAtLeast(1)
            }
            child.layout(childLeft, childTop, childLeft + childW, childTop + childH)
        }
    }

    fun widgetRectInAncestor(
        row: Int,
        col: Int,
        rowSpan: Int,
        colSpan: Int,
        ancestor: View,
        fallbackGridWidth: Float
    ): DragSlotRect {
        val base = spanRectInAncestor(row, col, rowSpan, colSpan, ancestor, fallbackGridWidth)
        val gridW = width.takeIf { it > 0 }?.toFloat() ?: fallbackGridWidth
        val colW = (gridW / columns.coerceAtLeast(1)).roundToInt().coerceAtLeast(1)
        val cellH = cellHeightPx.coerceAtLeast(1)
        val ins = widgetInsets(colW, cellH)
        return DragSlotRect(
            base.left + ins.left,
            base.top + ins.top,
            base.right - ins.right,
            base.bottom - ins.bottom
        )
    }

    fun spanRectInAncestor(
        row: Int,
        col: Int,
        rowSpan: Int,
        colSpan: Int,
        ancestor: View,
        fallbackGridWidth: Float
    ): DragSlotRect {
        var ox = 0f
        var oy = 0f
        var cur: View? = this
        while (cur != null && cur !== ancestor) {
            ox += cur.left
            oy += cur.top
            cur = cur.parent as? View
        }
        val gridW = width.takeIf { it > 0 }?.toFloat() ?: fallbackGridWidth
        val colW = gridW / columns.coerceAtLeast(1)
        val cellH = cellHeightPx.toFloat().coerceAtLeast(1f)
        val left = ox + col * colW
        val top = oy + row * cellH
        return DragSlotRect(left, top, left + colSpan * colW, top + rowSpan * cellH)
    }

    fun cellRectInAncestor(row: Int, col: Int, ancestor: View, fallbackGridWidth: Float): DragSlotRect =
        spanRectInAncestor(row, col, 1, 1, ancestor, fallbackGridWidth)

    companion object {
        /**
         * Pure JVM-testable helper ensuring the widget label band fits cleanly inside the cell's
         * bottom inset, returning `0` when the grid is too compact to fit a readable label without
         * overlapping the row below.
         */
        internal fun computeWidgetLabelBandPx(bottomInsetPx: Int, density: Float): Int {
            val bottomMargin = (2 * density).roundToInt()
            val available = (bottomInsetPx - bottomMargin).coerceAtLeast(0)
            val minReadable = (14 * density).roundToInt()
            return if (available >= minReadable) available else 0
        }

        /**
         * Maps a window-space coordinate (windowX, windowY) accurately into [targetView]'s
         * local unscaled coordinate space, accounting for any scaleX/scaleY transforms applied
         * by Edit Mode cards or ViewPager2 page transformers.
         */
        fun mapWindowPointToLocal(
            targetView: View,
            windowX: Float,
            windowY: Float,
            outPair: FloatArray
        ) {
            val loc = IntArray(2)
            targetView.getLocationInWindow(loc)
            var accumScaleX = 1f
            var accumScaleY = 1f
            var cur: View? = targetView
            while (cur != null) {
                accumScaleX *= cur.scaleX
                accumScaleY *= cur.scaleY
                cur = cur.parent as? View
            }
            val safeSx = if (accumScaleX > 0.05f) accumScaleX else 1f
            val safeSy = if (accumScaleY > 0.05f) accumScaleY else 1f
            outPair[0] = (windowX - loc[0]) / safeSx
            outPair[1] = (windowY - loc[1]) / safeSy
        }

        /**
         * Maps a local unscaled point (localX, localY) inside [sourceView] into window coordinates,
         * accounting for any scaleX/scaleY transforms on [sourceView] or its ancestors.
         */
        fun mapLocalPointToWindow(
            sourceView: View,
            localX: Float,
            localY: Float
        ): Pair<Float, Float> {
            val loc = IntArray(2)
            sourceView.getLocationInWindow(loc)
            var accumScaleX = 1f
            var accumScaleY = 1f
            var cur: View? = sourceView
            while (cur != null) {
                accumScaleX *= cur.scaleX
                accumScaleY *= cur.scaleY
                cur = cur.parent as? View
            }
            return (loc[0] + localX * accumScaleX) to (loc[1] + localY * accumScaleY)
        }
    }
}
