package com.orbit.launcher.workspace

import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.DragCellZone
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.HomeDragMath
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WidgetPlacement
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspaceView
import com.orbit.launcher.widgets.OrbitWidgetHost
import com.orbit.launcher.widgets.WidgetStackView
import kotlin.math.abs
import kotlin.math.roundToInt

data class ExternalDropTarget(
    val slotIndex: Int,
    val isMerge: Boolean,
    val targetItemId: String?
)

/**
 * Primary Pixel Cockpit screen:
 * Fixed-cell aligned app grid across all screens + bottom-anchored consistent rows,
 * optional Edit Mode floating bar, Smartspace, Widget Stack, generous diagonal swipe-down
 * notification shade trigger, free empty-cell placement, and reliable center-core folder grouping.
 */
class HomeCockpitView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    private val isPrimaryPage: Boolean = true
) : FrameLayout(context, attrs) {

    private class HomeCellGrid(context: Context) : ViewGroup(context) {

        class CellLayoutParams(
            val row: Int,
            val col: Int
        ) : LayoutParams(MATCH_PARENT, MATCH_PARENT)

        var columns: Int = 4
        var rows: Int = 4
        var cellHeightPx: Int = 0

        init {
            clipChildren = false
            clipToPadding = false
        }

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val width = MeasureSpec.getSize(widthMeasureSpec)
            val cols = columns.coerceAtLeast(1)
            val rowCount = rows.coerceAtLeast(0)
            val colW = (width / cols).coerceAtLeast(1)
            val cellH = cellHeightPx.coerceAtLeast(1)

            val cwSpec = MeasureSpec.makeMeasureSpec(colW, MeasureSpec.EXACTLY)
            val chSpec = MeasureSpec.makeMeasureSpec(cellH, MeasureSpec.EXACTLY)
            for (i in 0 until childCount) {
                getChildAt(i).measure(cwSpec, chSpec)
            }
            setMeasuredDimension(width, rowCount * cellH)
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val cols = columns.coerceAtLeast(1)
            val width = (r - l).coerceAtLeast(cols)
            val colW = (width / cols).coerceAtLeast(1)
            val cellH = cellHeightPx.coerceAtLeast(1)

            for (i in 0 until childCount) {
                val child = getChildAt(i)
                val lp = child.layoutParams as? CellLayoutParams ?: continue
                val childLeft = lp.col * colW
                val childTop = lp.row * cellH
                child.layout(childLeft, childTop, childLeft + colW, childTop + cellH)
            }
        }

        fun cellRectInAncestor(row: Int, col: Int, ancestor: View, fallbackGridWidth: Float): DragSlotRect {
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
            return DragSlotRect(left, top, left + colW, top + cellH)
        }
    }

    private data class CellCoordinate(
        val grid: HomeCellGrid,
        val row: Int,
        val col: Int
    )

    private val contentCol = LinearLayout(context)
    private val editModeBar = LinearLayout(context)
    private val editModeLabel = TextView(context)
    private val editUndoBtn = TextView(context)
    private val editAddAppsBtn = TextView(context)
    private val editDoneBtn = TextView(context)

    private val dropHighlightView = View(context)
    val smartspaceView = SmartspaceView(context)
    val widgetStackView = WidgetStackView(context)
    private val spacer = View(context)
    private val topAppGrid = HomeCellGrid(context)
    private val bottomAppGrid = HomeCellGrid(context)

    private var palette = OrbitTheme.resolve(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastTopInset = 0
    private var lastBottomReservedPx = dp(184)

    private enum class TouchMode {
        IDLE,
        HORIZONTAL_PAGER,
        SWIPE_DOWN,
        SWIPE_UP,
        WIDGET_VERTICAL,
        DRAG_ARMED
    }

    private var interceptDownX = 0f
    private var interceptDownY = 0f
    private var interceptDownInWidget = false
    private var interceptDownOnSwipeDownTile = false
    private var swipeDownTriggered = false
    private var touchMode = TouchMode.IDLE

    private var editMode = false
    private var canUndoState = false
    private var armedDragIndex = -1
    private var armedDownX = 0f
    private var armedDownY = 0f
    private var dragSourceRenderedIdx = -1
    private var dragDownX = 0f
    private var dragDownY = 0f
    private var dragTouchOffsetX = 0f
    private var dragTouchOffsetY = 0f

    private var currentCapacity = 16
    private var cellLookup: List<CellCoordinate> = emptyList()
    private var renderedItems: List<WorkspaceItem> = emptyList()
    private var renderedSlots: List<Int> = emptyList()
    private var renderedTiles: List<IconTileView> = emptyList()
    private var slotToRenderedIndex: Map<Int, Int> = emptyMap()
    private var externalHiddenItemId: String? = null

    private var extCellRects: List<DragSlotRect> = emptyList()
    private var extHoveredCell = -1
    private var extHoveredMerge = false
    private var extMergeCandidateCell = -1
    private var extMergeSourceId = ""
    private var extDropTarget: ExternalDropTarget? = null
    private var pendingDisplaceSlot = -1
    private var pendingDisplaceIsSamePage = false
    private val winLoc = IntArray(2)
    private val extMergeArmRunnable = Runnable { armExternalMergeIfValid() }
    private val extDisplaceDwellRunnable = Runnable { applyPendingDisplacePreview() }

    private var lastGridSignature: String? = null
    private var lastPlacementKey: String? = null
    private var renderedBadges: Map<String, Int> = emptyMap()
    private var lastRenderedPage: HomePage? = null
    private var lastRenderedLayout: OrbitLayout? = null
    private var lastRenderedCatalog: AppCatalog? = null
    private var lastRenderedPipeline: IconPipeline? = null
    private var lastRenderedPrefs: OrbitPrefs? = null

    var onSwipeUp: (() -> Unit)? = null
    var onSwipeDown: (() -> Unit)? = null
    var onDoubleTap: (() -> Unit)? = null
    var onHomeEmptyLongPress: (() -> Unit)? = null

    var onAppClick: ((AppEntry, View) -> Unit)? = null
    var onAppLongPress: ((AppEntry, WorkspaceItem, View) -> Unit)? = null
    var onAppSwipeUp: ((AppEntry, View) -> Unit)? = null
    var onAppSwipeDown: ((AppEntry, View) -> Unit)? = null
    var onFolderClick: ((WorkspaceItem.Folder, View) -> Unit)? = null
    var onFolderLongPress: ((WorkspaceItem.Folder, View) -> Unit)? = null

    var onBeginExternalDrag: ((WorkspaceItem, IconTileView, Float, Float, Float, Float) -> Boolean)? = null
    var isExternalDragActive: (() -> Boolean)? = null
    var onMergePreviewChanged: ((Boolean) -> Unit)? = null
    var onUndoClick: (() -> Unit)? = null
    var onAddAppsClick: (() -> Unit)? = null
    var onEditModeChanged: ((Boolean) -> Unit)? = null
    var onRemoveItem: ((WorkspaceItem) -> Unit)? = null
    var onExitEditMode: (() -> Unit)? = null

    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent): Boolean = true

            override fun onDoubleTap(e: MotionEvent): Boolean {
                if (!editMode) onDoubleTap?.invoke()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (!editMode && touchMode == TouchMode.IDLE && !swipeDownTriggered) {
                    onHomeEmptyLongPress?.invoke()
                }
            }

            override fun onFling(
                e1: MotionEvent?,
                e2: MotionEvent,
                velocityX: Float,
                velocityY: Float
            ): Boolean {
                if (editMode || e1 == null) return false
                val dy = e2.y - e1.y
                val dx = e2.x - e1.x
                if (dy > dp(24) && dy > abs(dx) * 0.65f) {
                    onSwipeDown?.invoke()
                    return true
                }
                if (dy < -dp(36) && abs(dy) > abs(dx) * 1.15f) {
                    onSwipeUp?.invoke()
                    return true
                }
                return false
            }
        }
    )

    init {
        clipChildren = false
        clipToPadding = false

        contentCol.apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(16), dp(12), dp(16), dp(12))
        }

        smartspaceView.visibility = if (isPrimaryPage) VISIBLE else GONE
        contentCol.addView(smartspaceView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(10)
        })

        bottomAppGrid.visibility = GONE
        applyPlacementOrder("TOP_OR_EMPTY", hasWidget = false)

        dropHighlightView.visibility = GONE
        addView(dropHighlightView, LayoutParams(0, 0))
        addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        editModeBar.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(14), dp(8), dp(10), dp(8))
            elevation = dp(12).toFloat()
            visibility = GONE
        }
        editModeLabel.apply {
            text = DEFAULT_EDIT_HINT
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        }
        editUndoBtn.apply {
            text = "Undo"
            textSize = 12.5f
            visibility = GONE
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            setOnClickListener { onUndoClick?.invoke() }
        }
        editAddAppsBtn.apply {
            text = "+ Apps"
            textSize = 12.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(11), dp(6), dp(11), dp(6))
            setOnClickListener { onAddAppsClick?.invoke() }
        }
        editDoneBtn.apply {
            text = "Done"
            textSize = 12.5f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(dp(13), dp(6), dp(13), dp(6))
            setOnClickListener {
                setEditMode(false)
                onExitEditMode?.invoke()
            }
        }
        editModeBar.addView(editModeLabel, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        editModeBar.addView(editUndoBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6)
        })
        editModeBar.addView(editAddAppsBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6)
        })
        editModeBar.addView(editDoneBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(6)
        })
        // Floating top bar prevents vertical layout jumps when entering/exiting Edit Mode.
        addView(
            editModeBar,
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                marginStart = dp(16)
                marginEnd = dp(16)
                topMargin = dp(16)
            }
        )

        applyPalette(palette)
    }

    fun applySystemInsets(topInset: Int, bottomReservedPx: Int) {
        if (lastTopInset == topInset && lastBottomReservedPx == bottomReservedPx) return
        lastTopInset = topInset
        lastBottomReservedPx = bottomReservedPx
        contentCol.setPadding(dp(16), topInset + dp(12), dp(16), bottomReservedPx)
        editModeBar.layoutParams = (editModeBar.layoutParams as LayoutParams).apply {
            topMargin = topInset + dp(4)
        }
        lastGridSignature = null
        val page = lastRenderedPage
        val layout = lastRenderedLayout
        val catalog = lastRenderedCatalog
        val pipeline = lastRenderedPipeline
        val prefs = lastRenderedPrefs
        if (page != null && layout != null && catalog != null && pipeline != null && prefs != null) {
            renderPage(page, layout, catalog, pipeline, prefs, renderedBadges)
        }
    }

    fun attachWidgetHost(host: OrbitWidgetHost, manager: AppWidgetManager) {
        widgetStackView.attach(host, manager)
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        smartspaceView.applyPalette(palette)
        widgetStackView.applyPalette(palette)
        editModeBar.background = GradientDrawable().apply {
            cornerRadius = dp(20).toFloat()
            setColor((0xE8 shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            setStroke(dp(1), (0x55 shl 24) or (palette.primary and 0x00FFFFFF))
        }
        editModeLabel.setTextColor(palette.onSurface)
        editUndoBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(16).toFloat(), palette)
        editUndoBtn.setTextColor(palette.onSurface)
        editAddAppsBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(16).toFloat(), palette)
        editAddAppsBtn.setTextColor(palette.primary)
        editDoneBtn.background = OrbitUi.rippleCard(palette.primaryContainer, dp(16).toFloat(), palette)
        editDoneBtn.setTextColor(palette.onPrimaryContainer)
        dropHighlightView.background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor((0x24 shl 24) or (palette.primary and 0x00FFFFFF))
            setStroke(dp(2), (0x99 shl 24) or (palette.primary and 0x00FFFFFF))
        }
    }

    fun setCanUndo(canUndo: Boolean) {
        canUndoState = canUndo
        editUndoBtn.visibility = if (editMode && canUndoState) VISIBLE else GONE
    }

    fun setDragStatusText(status: String?) {
        editModeLabel.text = status ?: DEFAULT_EDIT_HINT
    }

    fun submitSmartspace(cards: List<SmartspaceCard>) {
        if (isPrimaryPage) smartspaceView.submitCards(cards)
    }

    fun isEditMode(): Boolean = editMode

    fun setEditMode(enabled: Boolean) {
        if (editMode == enabled) return
        editMode = enabled
        armedDragIndex = -1
        dragSourceRenderedIdx = -1
        if (!enabled) externalHiddenItemId = null
        clearExternalDragPreview()
        editModeBar.visibility = if (enabled) VISIBLE else GONE
        editUndoBtn.visibility = if (enabled && canUndoState) VISIBLE else GONE
        editModeLabel.text = DEFAULT_EDIT_HINT
        if (isPrimaryPage) {
            smartspaceView.visibility = if (enabled) INVISIBLE else VISIBLE
        }
        widgetStackView.alpha = if (enabled) 0.55f else 1f

        for (i in renderedTiles.indices) {
            val tile = renderedTiles[i]
            val item = renderedItems.getOrNull(i) ?: continue
            tile.setEditMode(enabled, palette) {
                onRemoveItem?.invoke(item)
            }
            if (!enabled) {
                tile.updateBadgeCount(badgeCountFor(item, renderedBadges), palette)
            }
        }
        onEditModeChanged?.invoke(enabled)
    }

    private fun applyPlacementOrder(modeKey: String, hasWidget: Boolean) {
        if (lastPlacementKey == modeKey) return
        lastPlacementKey = modeKey
        contentCol.removeView(widgetStackView)
        contentCol.removeView(spacer)
        contentCol.removeView(topAppGrid)
        contentCol.removeView(bottomAppGrid)

        val widgetLp = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = if (hasWidget) dp(12) else 0
            topMargin = if (modeKey == "BOTTOM" || modeKey.startsWith("AFTER_ROW_")) dp(8) else 0
        }
        val spacerLp = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f)
        val gridLp = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT)

        when {
            !hasWidget || modeKey == "TOP" -> {
                contentCol.addView(widgetStackView, widgetLp)
                contentCol.addView(spacer, spacerLp)
                contentCol.addView(topAppGrid, gridLp)
                contentCol.addView(bottomAppGrid, gridLp)
            }
            modeKey == "BOTTOM" -> {
                contentCol.addView(spacer, spacerLp)
                contentCol.addView(topAppGrid, gridLp)
                contentCol.addView(bottomAppGrid, gridLp)
                contentCol.addView(widgetStackView, widgetLp)
            }
            else -> {
                contentCol.addView(spacer, spacerLp)
                contentCol.addView(topAppGrid, gridLp)
                contentCol.addView(widgetStackView, widgetLp)
                contentCol.addView(bottomAppGrid, gridLp)
            }
        }
    }

    private fun computeSharedCellHeightPx(
        baseRows: Int,
        pageRows: Int,
        hasWidget: Boolean,
        widgetDp: Int
    ): Pair<Int, Int> {
        val screenH = resources.displayMetrics.heightPixels
        val availContentH = (screenH - lastTopInset - lastBottomReservedPx - dp(12)).coerceAtLeast(dp(360))
        val sharedCellH = (availContentH / 6).coerceIn(dp(84), dp(104))
        val desiredWidgetSpan = if (hasWidget) {
            (dp(widgetDp.coerceIn(110, 420)) / sharedCellH.toFloat()).roundToInt()
                .coerceIn(1, (6 - pageRows).coerceAtLeast(1))
        } else {
            0
        }
        val totalRows = (pageRows + desiredWidgetSpan).coerceAtLeast(1)
        val maxFitCellH = (availContentH / totalRows).coerceAtLeast(dp(76))
        return minOf(sharedCellH, maxFitCellH) to desiredWidgetSpan
    }

    fun renderPage(
        page: HomePage,
        layout: OrbitLayout,
        catalog: AppCatalog,
        iconPipeline: IconPipeline,
        prefs: OrbitPrefs,
        badges: Map<String, Int>
    ) {
        lastRenderedPage = page
        lastRenderedLayout = layout
        lastRenderedCatalog = catalog
        lastRenderedPipeline = iconPipeline
        lastRenderedPrefs = prefs
        renderedBadges = badges

        val cols = prefs.gridColumns.coerceIn(3, 6)
        val baseRows = prefs.gridRows.coerceIn(2, 5)
        val capacity = page.itemCapacity(isPrimaryPage, cols, baseRows)
        val pageRows = (capacity / cols).coerceAtLeast(1)
        currentCapacity = cols * pageRows

        val hasWidget = page.widgetStack.widgetIds.isNotEmpty()
        val placement = page.widgetStack.placement
        val splitRows = if (hasWidget) {
            when (placement) {
                WidgetPlacement.AFTER_ROW_1 -> 1.coerceAtMost(pageRows)
                WidgetPlacement.AFTER_ROW_2 -> 2.coerceAtMost(pageRows)
                WidgetPlacement.TOP, WidgetPlacement.BOTTOM -> pageRows
            }
        } else {
            pageRows
        }
        val modeKey = if (!hasWidget) "TOP_OR_EMPTY" else placement.name
        applyPlacementOrder(modeKey, hasWidget)

        val (cellH, widgetRowSpan) = computeSharedCellHeightPx(
            baseRows = baseRows,
            pageRows = pageRows,
            hasWidget = hasWidget,
            widgetDp = page.widgetStack.heightDp
        )

        if (hasWidget && widgetRowSpan > 0) {
            val innerWidgetH = (widgetRowSpan * cellH - dp(8)).coerceAtLeast(dp(110))
            val marginPx = ((widgetRowSpan * cellH - innerWidgetH) / 2).coerceAtLeast(0)
            widgetStackView.setSnappedHeightPx(innerWidgetH)
            (widgetStackView.layoutParams as? LinearLayout.LayoutParams)?.let { wlp ->
                if (wlp.height != innerWidgetH || wlp.topMargin != marginPx || wlp.bottomMargin != marginPx) {
                    wlp.height = innerWidgetH
                    wlp.topMargin = marginPx
                    wlp.bottomMargin = marginPx
                    widgetStackView.layoutParams = wlp
                }
            }
        } else {
            widgetStackView.setSnappedHeightPx(0)
        }
        widgetStackView.bindConfig(page.widgetStack)

        topAppGrid.columns = cols
        topAppGrid.rows = splitRows
        topAppGrid.cellHeightPx = cellH

        val bottomRowCount = (pageRows - splitRows).coerceAtLeast(0)
        bottomAppGrid.columns = cols
        bottomAppGrid.rows = bottomRowCount
        bottomAppGrid.cellHeightPx = cellH
        bottomAppGrid.visibility = if (bottomRowCount > 0) VISIBLE else GONE

        val resolvedSlotsMap = page.resolveSlots(currentCapacity)
        val slotEntries = ArrayList<Triple<Int, WorkspaceItem, AppEntry?>>(resolvedSlotsMap.size)
        for ((slotIdx, item) in resolvedSlotsMap) {
            when (item) {
                is WorkspaceItem.App -> {
                    val entry = catalog.find(item.key) ?: continue
                    slotEntries += Triple(slotIdx, item, entry)
                }
                is WorkspaceItem.Folder -> {
                    slotEntries += Triple(slotIdx, item, null)
                }
            }
        }

        val sig = buildString {
            append(cols).append('|').append(pageRows).append('|').append(cellH).append('|')
            append(modeKey).append('|').append(editMode).append('|').append(palette.paletteHash).append('|')
            for ((slotIdx, item, _) in slotEntries) {
                append(slotIdx).append('@')
                when (item) {
                    is WorkspaceItem.App -> {
                        append(item.id).append(':').append(item.key.storageKey)
                        append(':').append(layout.popupWidgets.containsKey(item.key.storageKey))
                        append(':').append(layout.iconSwipeDownShortcuts[item.key.storageKey].orEmpty()).append(';')
                    }
                    is WorkspaceItem.Folder -> {
                        append(item.id).append(':').append(item.title).append(':').append(item.isCoverFolder).append(':')
                        item.apps.forEach { append(it.storageKey).append(',') }
                        append(';')
                    }
                }
            }
        }

        if (sig == lastGridSignature && renderedTiles.size == slotEntries.size) {
            if (!editMode) {
                for (i in renderedTiles.indices) {
                    val item = slotEntries[i].second
                    renderedTiles[i].updateBadgeCount(badgeCountFor(item, badges), palette)
                }
            }
            return
        }

        lastGridSignature = sig

        val coords = ArrayList<CellCoordinate>(currentCapacity)
        for (slotIdx in 0 until currentCapacity) {
            val globalRow = slotIdx / cols
            val col = slotIdx % cols
            if (globalRow < splitRows) {
                coords += CellCoordinate(topAppGrid, globalRow, col)
            } else {
                coords += CellCoordinate(bottomAppGrid, globalRow - splitRows, col)
            }
        }
        cellLookup = coords

        topAppGrid.removeAllViews()
        bottomAppGrid.removeAllViews()

        val itemsOut = ArrayList<WorkspaceItem>(slotEntries.size)
        val slotsOut = ArrayList<Int>(slotEntries.size)
        val tilesOut = ArrayList<IconTileView>(slotEntries.size)
        val slotLookupMap = HashMap<Int, Int>(slotEntries.size)

        for ((renderedIdx, triple) in slotEntries.withIndex()) {
            val (slotIdx, item, resolvedApp) = triple
            val coord = coords.getOrNull(slotIdx) ?: continue
            val tile = IconTileView(context)
            tile.enableLongPressDrag = true
            tile.onLongPressArmed = {
                if (!editMode && touchMode == TouchMode.IDLE && renderedIdx in renderedTiles.indices) {
                    armedDragIndex = renderedIdx
                    touchMode = TouchMode.DRAG_ARMED
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
            }
            when (item) {
                is WorkspaceItem.App -> {
                    val entry = resolvedApp ?: continue
                    val count = badges[entry.key.packageName] ?: 0
                    val hasPopup = layout.popupWidgets.containsKey(entry.key.storageKey)
                    val hasSwipeDown = layout.iconSwipeDownShortcuts.containsKey(entry.key.storageKey)
                    tile.bindApp(
                        entry = entry,
                        iconPipeline = iconPipeline,
                        palette = palette,
                        prefs = prefs,
                        badgeCount = count,
                        hasPopupWidget = hasPopup,
                        showLabel = true,
                        iconSizeDp = 59
                    )
                    tile.onClick = { onAppClick?.invoke(entry, tile) }
                    tile.onLongPress = { onAppLongPress?.invoke(entry, item, tile) }
                    tile.onSwipeUp = { onAppSwipeUp?.invoke(entry, tile) }
                    tile.onSwipeDown = if (hasSwipeDown) { { onAppSwipeDown?.invoke(entry, tile) } } else null
                }

                is WorkspaceItem.Folder -> {
                    val folderBadges = item.apps.sumOf { badges[it.packageName] ?: 0 }
                    tile.bindFolder(
                        folder = item,
                        catalog = catalog,
                        iconPipeline = iconPipeline,
                        palette = palette,
                        prefs = prefs,
                        badgeCount = folderBadges,
                        showLabel = true,
                        iconSizeDp = 59
                    )
                    if (item.isCoverFolder) {
                        tile.onClick = {
                            val first = item.apps.firstOrNull()?.let { catalog.find(it) }
                            if (first != null) onAppClick?.invoke(first, tile) else onFolderClick?.invoke(item, tile)
                        }
                        tile.onSwipeUp = { onFolderClick?.invoke(item, tile) }
                    } else {
                        tile.onClick = { onFolderClick?.invoke(item, tile) }
                    }
                    tile.onLongPress = { onFolderLongPress?.invoke(item, tile) }
                }
            }

            if (editMode) {
                tile.setEditMode(true, palette) {
                    onRemoveItem?.invoke(item)
                }
            }
            if (externalHiddenItemId == item.id) {
                tile.alpha = 0f
            }

            coord.grid.addView(tile, HomeCellGrid.CellLayoutParams(coord.row, coord.col))
            itemsOut += item
            slotsOut += slotIdx
            tilesOut += tile
            slotLookupMap[slotIdx] = renderedIdx
        }

        renderedItems = itemsOut
        renderedSlots = slotsOut
        renderedTiles = tilesOut
        slotToRenderedIndex = slotLookupMap
        topAppGrid.requestLayout()
        if (bottomAppGrid.visibility == VISIBLE) bottomAppGrid.requestLayout()
    }

    private fun badgeCountFor(item: WorkspaceItem, badges: Map<String, Int>): Int = when (item) {
        is WorkspaceItem.App -> badges[item.key.packageName] ?: 0
        is WorkspaceItem.Folder -> item.apps.sumOf { badges[it.packageName] ?: 0 }
    }

    fun cancelAllPendingTouches() {
        widgetStackView.cancelAllPendingTouch()
        for (i in renderedTiles.indices) {
            renderedTiles[i].cancelPendingLongPress()
        }
        armedDragIndex = -1
        dragSourceRenderedIdx = -1
        touchMode = TouchMode.IDLE
        swipeDownTriggered = false
    }

    private fun cancelGestureDetector(ev: MotionEvent) {
        val cancel = MotionEvent.obtain(ev)
        cancel.action = MotionEvent.ACTION_CANCEL
        gestureDetector.onTouchEvent(cancel)
        cancel.recycle()
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        val externalActive = isExternalDragActive?.invoke() == true
        if (!editMode && !externalActive) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchMode = TouchMode.IDLE
                    swipeDownTriggered = false
                    interceptDownX = ev.x
                    interceptDownY = ev.y
                    val rawInWidget = widgetStackView.visibility == VISIBLE &&
                        ev.x >= (contentCol.left + widgetStackView.left) &&
                        ev.x <= (contentCol.left + widgetStackView.right) &&
                        ev.y >= (contentCol.top + widgetStackView.top) &&
                        ev.y <= (contentCol.top + widgetStackView.bottom)
                    interceptDownInWidget = rawInWidget && widgetStackView.shouldClaimVerticalSwipe()
                    interceptDownOnSwipeDownTile = findRenderedTileAt(ev.x, ev.y).let { idx ->
                        idx >= 0 && renderedTiles[idx].hasSwipeDownShortcut
                    }
                    // Hold ViewPager2 momentarily until directional intent is resolved.
                    parent?.requestDisallowInterceptTouchEvent(true)
                }

                MotionEvent.ACTION_MOVE -> {
                    if (touchMode == TouchMode.IDLE && armedDragIndex < 0) {
                        val dx = ev.x - interceptDownX
                        val dy = ev.y - interceptDownY
                        if (abs(dx) > touchSlop * 0.55f || abs(dy) > touchSlop * 0.55f) {
                            when {
                                abs(dx) >= abs(dy) * 1.1f -> {
                                    touchMode = TouchMode.HORIZONTAL_PAGER
                                    cancelGestureDetector(ev)
                                    widgetStackView.cancelAllPendingTouch()
                                    for (i in renderedTiles.indices) {
                                        renderedTiles[i].cancelPendingLongPress()
                                    }
                                    parent?.requestDisallowInterceptTouchEvent(false)
                                }

                                !interceptDownInWidget && !interceptDownOnSwipeDownTile && dy > 0f && dy > abs(dx) * 0.6f -> {
                                    touchMode = TouchMode.SWIPE_DOWN
                                    swipeDownTriggered = false
                                    cancelGestureDetector(ev)
                                    widgetStackView.cancelAllPendingTouch()
                                    for (i in renderedTiles.indices) {
                                        renderedTiles[i].cancelPendingLongPress()
                                    }
                                }

                                !interceptDownInWidget && dy < 0f && abs(dy) > abs(dx) * 1.15f -> {
                                    touchMode = TouchMode.SWIPE_UP
                                    cancelGestureDetector(ev)
                                    widgetStackView.cancelAllPendingTouch()
                                }

                                interceptDownInWidget && abs(dy) > touchSlop * 0.7f -> {
                                    touchMode = TouchMode.WIDGET_VERTICAL
                                    cancelGestureDetector(ev)
                                }
                            }
                        }
                    }
                }
            }
        }
        val handled = super.dispatchTouchEvent(ev)
        if (!editMode && isExternalDragActive?.invoke() != true &&
            (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL)
        ) {
            touchMode = TouchMode.IDLE
            swipeDownTriggered = false
            interceptDownInWidget = false
            interceptDownOnSwipeDownTile = false
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return handled
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (editMode) {
            return handleEditModeIntercept(ev)
        }
        if (touchMode == TouchMode.SWIPE_DOWN) {
            return true
        }

        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                armedDragIndex = -1
                armedDownX = ev.x
                armedDownY = ev.y
            }
            MotionEvent.ACTION_MOVE -> {
                if (armedDragIndex >= 0) {
                    val dx = ev.x - armedDownX
                    val dy = ev.y - armedDownY
                    if (abs(dx) > touchSlop * 0.45f || abs(dy) > touchSlop * 0.45f) {
                        val src = armedDragIndex
                        armedDragIndex = -1
                        touchMode = TouchMode.IDLE
                        val child = renderedTiles.getOrNull(src)
                        val item = renderedItems.getOrNull(src)
                        if (child != null && item != null) {
                            child.cancelPendingLongPress()
                            val rect = rectInSelf(child)
                            val offsetX = (armedDownX - rect.left).coerceIn(0f, child.width.toFloat())
                            val offsetY = (armedDownY - rect.top).coerceIn(0f, child.height.toFloat())
                            val started = onBeginExternalDrag?.invoke(
                                item,
                                child,
                                ev.rawX,
                                ev.rawY,
                                offsetX,
                                offsetY
                            ) == true
                            if (started) {
                                return true
                            }
                        }
                    }
                    return false
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (armedDragIndex >= 0) {
                    armedDragIndex = -1
                    touchMode = TouchMode.IDLE
                    if (isExternalDragActive?.invoke() != true) {
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
            }
        }
        return false
    }

    private fun handleEditModeIntercept(ev: MotionEvent): Boolean {
        if (isExternalDragActive?.invoke() == true) {
            return false
        }
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                dragSourceRenderedIdx = -1
                val hitIdx = findRenderedTileAt(ev.x, ev.y)
                if (hitIdx >= 0) {
                    val child = renderedTiles.getOrNull(hitIdx) ?: return false
                    val rect = rectInSelf(child)
                    if (child.isPointInRemoveBadge(ev.x - rect.left, ev.y - rect.top)) {
                        return false
                    }
                    dragSourceRenderedIdx = hitIdx
                    dragDownX = ev.x
                    dragDownY = ev.y
                    dragTouchOffsetX = ev.x - rect.left
                    dragTouchOffsetY = ev.y - rect.top
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                return false
            }

            MotionEvent.ACTION_MOVE -> {
                if (dragSourceRenderedIdx >= 0) {
                    val dx = ev.x - dragDownX
                    val dy = ev.y - dragDownY
                    if (abs(dx) > touchSlop * 0.45f || abs(dy) > touchSlop * 0.45f) {
                        val src = dragSourceRenderedIdx
                        dragSourceRenderedIdx = -1
                        val child = renderedTiles.getOrNull(src)
                        val item = renderedItems.getOrNull(src)
                        if (child != null && item != null) {
                            val started = onBeginExternalDrag?.invoke(
                                item,
                                child,
                                ev.rawX,
                                ev.rawY,
                                dragTouchOffsetX,
                                dragTouchOffsetY
                            ) == true
                            if (started) {
                                return true
                            }
                        }
                    }
                }
            }

            MotionEvent.ACTION_UP -> {
                val src = dragSourceRenderedIdx
                dragSourceRenderedIdx = -1
                parent?.requestDisallowInterceptTouchEvent(false)
                if (src >= 0) {
                    val dx = ev.x - dragDownX
                    val dy = ev.y - dragDownY
                    if (abs(dx) <= touchSlop * 0.45f && abs(dy) <= touchSlop * 0.45f) {
                        val item = renderedItems.getOrNull(src)
                        val tile = renderedTiles.getOrNull(src)
                        if (item is WorkspaceItem.Folder && tile != null) {
                            onFolderClick?.invoke(item, tile)
                            return true
                        }
                    }
                }
            }

            MotionEvent.ACTION_CANCEL -> {
                dragSourceRenderedIdx = -1
                if (isExternalDragActive?.invoke() != true) {
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isExternalDragActive?.invoke() == true) {
            return true
        }
        if (touchMode == TouchMode.SWIPE_DOWN) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> {
                    if (!swipeDownTriggered && event.y - interceptDownY >= dp(28)) {
                        swipeDownTriggered = true
                        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                        onSwipeDown?.invoke()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    val fireNow = !swipeDownTriggered && event.y - interceptDownY >= dp(18)
                    touchMode = TouchMode.IDLE
                    swipeDownTriggered = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (fireNow) onSwipeDown?.invoke()
                }
                MotionEvent.ACTION_CANCEL -> {
                    touchMode = TouchMode.IDLE
                    swipeDownTriggered = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                }
            }
            return true
        }
        return gestureDetector.onTouchEvent(event) || super.onTouchEvent(event)
    }

    fun setExternalDragSourceHidden(itemId: String, hidden: Boolean) {
        externalHiddenItemId = if (hidden) itemId else null
        for (i in renderedItems.indices) {
            if (renderedItems[i].id == itemId) {
                renderedTiles.getOrNull(i)?.alpha = if (hidden) 0f else 1f
            }
        }
    }

    private fun buildAllCellRects(): List<DragSlotRect> {
        val fallbackGridW = (width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        return cellLookup.map { coord ->
            coord.grid.cellRectInAncestor(coord.row, coord.col, this, fallbackGridW)
        }
    }

    fun getCellWindowTopLeft(slotIndex: Int): Pair<Float, Float>? {
        val rect = extCellRects.getOrNull(slotIndex) ?: buildAllCellRects().getOrNull(slotIndex) ?: return null
        getLocationInWindow(winLoc)
        return (winLoc[0] + rect.left) to (winLoc[1] + rect.top)
    }

    fun peekExternalDropTarget(): ExternalDropTarget? = extDropTarget

    fun hideDropHighlightOnly() {
        dropHighlightView.visibility = GONE
    }

    fun updateExternalDrag(
        probeWindowX: Float,
        probeWindowY: Float,
        isSamePage: Boolean,
        sourceItemId: String,
        pointerSpeedDpPerSec: Float = 0f,
        isFinalDrop: Boolean = false
    ) {
        getLocationInWindow(winLoc)
        val localX = probeWindowX - winLoc[0]
        val localY = probeWindowY - winLoc[1]

        val cells = buildAllCellRects()
        extCellRects = cells
        extMergeSourceId = sourceItemId
        if (cells.isEmpty()) {
            extDropTarget = ExternalDropTarget(slotIndex = 0, isMerge = false, targetItemId = null)
            return
        }

        val nearestCell = HomeDragMath.findNearestSlot(localX, localY, cells, dp(72).toFloat())
        if (nearestCell < 0) {
            mainHandler.removeCallbacks(extDisplaceDwellRunnable)
            pendingDisplaceSlot = -1
            disarmExternalMerge()
            dropHighlightView.visibility = GONE
            extHoveredCell = -1
            resetTilePreviewPositions()
            extDropTarget = if (!isSamePage) {
                val firstFree = (0 until currentCapacity).firstOrNull { !slotToRenderedIndex.containsKey(it) }
                    ?: (currentCapacity - 1).coerceAtLeast(0)
                ExternalDropTarget(slotIndex = firstFree, isMerge = false, targetItemId = null)
            } else {
                null
            }
            setDragStatusText(null)
            return
        }

        val cellRect = cells[nearestCell]
        val occRenderedIdx = slotToRenderedIndex[nearestCell]
        val occItem = if (occRenderedIdx != null) renderedItems.getOrNull(occRenderedIdx) else null
        val isOccupiedByOther = occItem != null && occItem.id != sourceItemId
        val zone = HomeDragMath.classifyCellZone(
            x = localX,
            y = localY,
            slot = cellRect,
            isOccupiedByOther = isOccupiedByOther,
            currentlyMergingSameCell = (extHoveredMerge && extHoveredCell == nearestCell)
        )

        if (!isFinalDrop &&
            HomeDragMath.shouldDeferReflowForSpeed(pointerSpeedDpPerSec) &&
            zone != DragCellZone.EMPTY_SLOT
        ) {
            mainHandler.removeCallbacks(extMergeArmRunnable)
            mainHandler.removeCallbacks(extDisplaceDwellRunnable)
            extMergeCandidateCell = -1
            pendingDisplaceSlot = -1
            if (extHoveredMerge && extHoveredCell != nearestCell) {
                disarmExternalMerge()
            }
            extHoveredCell = nearestCell
            showDropHighlight(cellRect)
            extDropTarget = if (zone == DragCellZone.MERGE_CORE && isOccupiedByOther) {
                ExternalDropTarget(slotIndex = nearestCell, isMerge = true, targetItemId = occItem!!.id)
            } else {
                ExternalDropTarget(slotIndex = nearestCell, isMerge = false, targetItemId = null)
            }
            return
        }

        when (zone) {
            DragCellZone.EMPTY_SLOT, DragCellZone.NONE -> {
                mainHandler.removeCallbacks(extMergeArmRunnable)
                mainHandler.removeCallbacks(extDisplaceDwellRunnable)
                extMergeCandidateCell = -1
                pendingDisplaceSlot = -1
                if (extHoveredMerge) disarmExternalMerge()

                if (nearestCell != extHoveredCell || extDropTarget?.isMerge != false) {
                    performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }
                extHoveredCell = nearestCell
                showDropHighlight(cellRect)
                resetTilePreviewPositions()
                setDragStatusText("Release to place here")
                extDropTarget = ExternalDropTarget(
                    slotIndex = nearestCell,
                    isMerge = false,
                    targetItemId = null
                )
            }

            DragCellZone.MERGE_CORE -> {
                mainHandler.removeCallbacks(extDisplaceDwellRunnable)
                pendingDisplaceSlot = -1
                if (extHoveredMerge && extHoveredCell == nearestCell && !isFinalDrop) {
                    return
                }
                if (extHoveredMerge && extHoveredCell != nearestCell) {
                    disarmExternalMerge()
                }
                extHoveredCell = nearestCell
                dropHighlightView.visibility = GONE
                val targetItem = occItem!!
                setDragStatusText("Hold to group with ${itemDisplayHint(targetItem)}")
                extDropTarget = ExternalDropTarget(
                    slotIndex = nearestCell,
                    isMerge = true,
                    targetItemId = targetItem.id
                )
                if (isFinalDrop) {
                    mainHandler.removeCallbacks(extMergeArmRunnable)
                    extMergeCandidateCell = nearestCell
                    armExternalMergeIfValid()
                } else if (extMergeCandidateCell != nearestCell) {
                    mainHandler.removeCallbacks(extMergeArmRunnable)
                    extMergeCandidateCell = nearestCell
                    mainHandler.postDelayed(extMergeArmRunnable, 160L)
                }
            }

            DragCellZone.DISPLACE_EDGE -> {
                mainHandler.removeCallbacks(extMergeArmRunnable)
                extMergeCandidateCell = -1
                if (extHoveredMerge) disarmExternalMerge()

                extHoveredCell = nearestCell
                showDropHighlight(cellRect)
                setDragStatusText("Release to shift & place here")
                extDropTarget = ExternalDropTarget(
                    slotIndex = nearestCell,
                    isMerge = false,
                    targetItemId = null
                )
                if (isFinalDrop) {
                    mainHandler.removeCallbacks(extDisplaceDwellRunnable)
                    pendingDisplaceSlot = nearestCell
                    pendingDisplaceIsSamePage = isSamePage
                    applyPendingDisplacePreview()
                } else if (pendingDisplaceSlot != nearestCell) {
                    mainHandler.removeCallbacks(extDisplaceDwellRunnable)
                    pendingDisplaceSlot = nearestCell
                    pendingDisplaceIsSamePage = isSamePage
                    mainHandler.postDelayed(extDisplaceDwellRunnable, 110L)
                }
            }
        }
    }

    private fun applyPendingDisplacePreview() {
        val targetSlot = pendingDisplaceSlot
        val cells = extCellRects
        if (targetSlot < 0 || targetSlot >= cells.size) return

        val occupiedIdBySlot = HashMap<Int, String>(renderedItems.size)
        for (i in renderedItems.indices) {
            occupiedIdBySlot[renderedSlots[i]] = renderedItems[i].id
        }
        val shiftedTargets = HomeDragMath.computeCellDropPreviewShifts(
            occupiedSlots = occupiedIdBySlot,
            movingItemId = if (pendingDisplaceIsSamePage) extMergeSourceId else null,
            targetSlot = targetSlot,
            capacity = currentCapacity
        )
        performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
        animateTilesToTargetCells(shiftedTargets, extMergeSourceId, cells)
    }

    private fun itemDisplayHint(item: WorkspaceItem): String = when (item) {
        is WorkspaceItem.Folder -> item.title
        is WorkspaceItem.App -> "app"
    }

    private fun showDropHighlight(cellRect: DragSlotRect) {
        val inset = dp(4).toFloat()
        val w = (cellRect.width - inset * 2).roundToInt().coerceAtLeast(1)
        val h = (cellRect.height - inset * 2).roundToInt().coerceAtLeast(1)
        val lp = dropHighlightView.layoutParams as LayoutParams
        if (lp.width != w || lp.height != h) {
            lp.width = w
            lp.height = h
            dropHighlightView.layoutParams = lp
        }
        dropHighlightView.translationX = cellRect.left + inset
        dropHighlightView.translationY = cellRect.top + inset
        dropHighlightView.visibility = VISIBLE
    }

    fun consumeExternalDropTarget(): ExternalDropTarget? {
        val target = extDropTarget
        clearExternalDragPreview()
        return target
    }

    fun clearExternalDragPreview() {
        mainHandler.removeCallbacks(extMergeArmRunnable)
        mainHandler.removeCallbacks(extDisplaceDwellRunnable)
        pendingDisplaceSlot = -1
        dropHighlightView.visibility = GONE
        onMergePreviewChanged?.invoke(false)
        for (i in renderedTiles.indices) {
            val child = renderedTiles[i]
            child.animate().cancel()
            child.setMergeHighlight(false, palette)
            SpringPhysics.cancel(child, DynamicAnimation.TRANSLATION_X)
            SpringPhysics.cancel(child, DynamicAnimation.TRANSLATION_Y)
            SpringPhysics.cancel(child, DynamicAnimation.SCALE_X)
            SpringPhysics.cancel(child, DynamicAnimation.SCALE_Y)
            child.translationX = 0f
            child.translationY = 0f
            child.scaleX = 1f
            child.scaleY = 1f
            if (renderedItems.getOrNull(i)?.id != externalHiddenItemId) {
                child.alpha = 1f
            }
        }
        extHoveredCell = -1
        extHoveredMerge = false
        extMergeCandidateCell = -1
        extCellRects = emptyList()
        extDropTarget = null
        if (editMode) {
            editModeLabel.text = DEFAULT_EDIT_HINT
        }
    }

    private fun armExternalMergeIfValid() {
        val candCell = extMergeCandidateCell
        val rIdx = slotToRenderedIndex[candCell] ?: return
        val targetItem = renderedItems.getOrNull(rIdx) ?: return
        val targetTile = renderedTiles.getOrNull(rIdx) ?: return
        if (targetItem.id == extMergeSourceId) return

        extHoveredMerge = true
        extHoveredCell = candCell
        dropHighlightView.visibility = GONE
        resetTilePreviewPositions()
        targetTile.setMergeHighlight(true, palette)
        onMergePreviewChanged?.invoke(true)
        performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
        editModeLabel.text = "Release to group into folder"
        extDropTarget = ExternalDropTarget(
            slotIndex = candCell,
            isMerge = true,
            targetItemId = targetItem.id
        )
    }

    private fun disarmExternalMerge() {
        val prevIdx = slotToRenderedIndex[extHoveredCell]
        if (prevIdx != null) {
            renderedTiles.getOrNull(prevIdx)?.setMergeHighlight(false, palette)
        }
        if (extHoveredMerge) {
            onMergePreviewChanged?.invoke(false)
        }
        extHoveredMerge = false
        extMergeCandidateCell = -1
        mainHandler.removeCallbacks(extMergeArmRunnable)
        if (editMode) {
            editModeLabel.text = DEFAULT_EDIT_HINT
        }
    }

    private fun resetTilePreviewPositions() {
        for (i in renderedTiles.indices) {
            val child = renderedTiles[i]
            if (child.translationX != 0f || child.translationY != 0f) {
                SpringPhysics.animate(
                    child,
                    DynamicAnimation.TRANSLATION_X,
                    0f,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 700f
                )
                SpringPhysics.animate(
                    child,
                    DynamicAnimation.TRANSLATION_Y,
                    0f,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 700f
                )
            }
        }
    }

    private fun animateTilesToTargetCells(
        targetCellByItemId: Map<String, Int>,
        sourceItemId: String,
        cells: List<DragSlotRect>
    ) {
        for (i in renderedItems.indices) {
            val item = renderedItems[i]
            if (item.id == sourceItemId) continue
            val origSlot = renderedSlots[i]
            val targetSlot = targetCellByItemId[item.id] ?: origSlot
            val origRect = cells.getOrNull(origSlot) ?: continue
            val targetRect = cells.getOrNull(targetSlot) ?: origRect
            val tx = targetRect.left - origRect.left
            val ty = targetRect.top - origRect.top
            val child = renderedTiles[i]
            if (child.translationX != tx || child.translationY != ty) {
                SpringPhysics.animate(
                    child,
                    DynamicAnimation.TRANSLATION_X,
                    tx,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 700f
                )
                SpringPhysics.animate(
                    child,
                    DynamicAnimation.TRANSLATION_Y,
                    ty,
                    dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
                    stiffness = 700f
                )
            }
        }
    }

    private fun rectInSelf(child: View): DragSlotRect {
        var l = 0f
        var t = 0f
        var cur: View? = child
        while (cur != null && cur !== this) {
            l += cur.left
            t += cur.top
            cur = cur.parent as? View
        }
        return DragSlotRect(l, t, l + child.width, t + child.height)
    }

    private fun findRenderedTileAt(x: Float, y: Float): Int {
        for (i in renderedTiles.indices) {
            val r = rectInSelf(renderedTiles[i])
            if (x in r.left..r.right && y in r.top..r.bottom) return i
        }
        return -1
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(extMergeArmRunnable)
        mainHandler.removeCallbacks(extDisplaceDwellRunnable)
        super.onDetachedFromWindow()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private companion object {
        const val DEFAULT_EDIT_HINT = "Drag to adjust"
    }
}
