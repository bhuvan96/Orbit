package com.orbit.launcher.workspace

import android.appwidget.AppWidgetManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.DragSlotRect
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.SmartspacePosition
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.smartspace.SmartCheckInPrompt
import com.orbit.launcher.smartspace.SmartCheckInStripView
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspaceView
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import com.orbit.launcher.widgets.OrbitWidgetHost
import com.orbit.launcher.widgets.WidgetStackSwipeMath
import com.orbit.launcher.widgets.WidgetStackView
import kotlin.math.abs

data class ExternalDropTarget(
    val slotIndex: Int,
    val isMerge: Boolean,
    val targetItemId: String?
)

/**
 * Primary Cockpit screen backed by a single unified grid canvas (`HomeCellGrid`).
 * Delegates edit header chrome, diff-aware grid rendering, and edit touch handling
 * to cohesive helpers under `com.orbit.launcher.workspace`.
 */
class HomeCockpitView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    private var isPrimaryPage: Boolean = true
) : FrameLayout(context, attrs) {

    private enum class TouchMode {
        IDLE, HORIZONTAL_PAGER, SMARTSPACE_HORIZONTAL, SWIPE_DOWN, SWIPE_UP, WIDGET_VERTICAL, DRAG_ARMED
    }

    private val cardFrame = FrameLayout(context)
    private val contentCol = LinearLayout(context)
    private val dropHighlightView = DropLandingView(context)
    val smartspaceView = SmartspaceView(context)
    val smartCheckInStrip = SmartCheckInStripView(context)
    private val spacer = View(context)
    private val unifiedGrid = HomeCellGrid(context)

    private val widgetViews = LinkedHashMap<String, WidgetStackView>()
    private val boundWidgetsById = HashMap<String, HomeWidgetItem>()
    private val largeFolderViews = LinkedHashMap<String, LargeFolderTileView>()
    private val tilePool = HashMap<String, IconTileView>(24)
    private val smartRotateAnimatedIds = HashSet<String>()
    private val externalHiddenItemIds = LinkedHashSet<String>()
    private val selectedBatchIds = LinkedHashSet<String>()

    private var widgetHost: OrbitWidgetHost? = null
    private var appWidgetManager: AppWidgetManager? = null
    private var palette = OrbitTheme.resolve(context)
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val mainHandler = Handler(Looper.getMainLooper())
    private var lastTopInset = 0
    private var lastBottomInset = 0
    private var lastBottomReservedPx = dp(184)
    private var lastEditBottomReservedPx = 0
    private var systemInsetsApplied = false
    private var checkInUsesOverlay = false
    private var pendingLayoutResyncCheckCellHeight = false
    private var pendingLayoutResyncRefreshPlacement = false
    private var pendingLayoutResyncPosted = false
    private val pendingLayoutResyncRunnable = Runnable {
        pendingLayoutResyncPosted = false
        val checkCell = pendingLayoutResyncCheckCellHeight
        val refreshPlacement = pendingLayoutResyncRefreshPlacement
        pendingLayoutResyncCheckCellHeight = false
        pendingLayoutResyncRefreshPlacement = false
        if (isInLayout || contentCol.isInLayout || cardFrame.isInLayout) {
            schedulePostLayoutResync(checkCellHeight = checkCell, refreshPlacement = refreshPlacement)
            return@Runnable
        }
        if (checkCell && currentRows > 0 && computeSharedCellHeightPx(currentRows) != unifiedGrid.cellHeightPx) {
            val p = lastRenderedPage
            val l = lastRenderedLayout
            val c = lastRenderedCatalog
            val pipe = lastRenderedPipeline
            val pr = lastRenderedPrefs
            if (p != null && l != null && c != null && pipe != null && pr != null) {
                renderPage(p, l, c, pipe, pr, renderedBadges)
            } else {
                syncSmartCheckInPlacement()
            }
        } else {
            syncSmartCheckInPlacement()
        }
        if (refreshPlacement && isInWidgetPlacementMode()) {
            placementOverlay.refreshLayout()
        }
    }

    private var interceptDownX = 0f
    private var interceptDownY = 0f
    private var interceptDownInWidget = false
    private var interceptDownInSmartspace = false
    private var interceptDownInCheckIn = false
    private var swipeDownTriggered = false
    private var touchMode = TouchMode.IDLE
    private var armedDragIndex = -1
    private var armedDownX = 0f
    private var armedDownY = 0f
    private var multiTouchActive = false
    private var multiTouchFired = false
    private var twoFingerStartX = 0f
    private var twoFingerStartY = 0f
    private var pinchScaleCumulative = 1f

    private var editMode = false
    private var smartspacePosition: SmartspacePosition = SmartspacePosition.TOP
    private var editCardFocused = true
    private var editPageIndex = 0
    private var editTotalPages = 1
    private var canUndoState = false
    private var canRedoState = false
    private var activeStatusText: String? = null

    private var currentCols = 4
    private var currentRows = 4
    private var currentCapacity = 16
    private var currentBlockedSlots: Set<Int> = emptySet()
    private var renderedItems: List<WorkspaceItem> = emptyList()
    private var renderedSlots: List<Int> = emptyList()
    private var renderedTiles: List<IconTileView> = emptyList()
    private var slotToRenderedIndex: Map<Int, Int> = emptyMap()
    private var lastGridSignature: String? = null
    private var renderedBadges: Map<String, Int> = emptyMap()
    private var lastRenderedPage: HomePage? = null
    private var lastRenderedLayout: OrbitLayout? = null
    private var lastRenderedCatalog: AppCatalog? = null
    private var lastRenderedPipeline: IconPipeline? = null
    private var lastRenderedPrefs: OrbitPrefs? = null

    var onSwipeUp: (() -> Unit)? = null
    var onSwipeDown: (() -> Unit)? = null
    var onDoubleTap: (() -> Unit)? = null
    var onTwoFingerSwipeDown: (() -> Unit)? = null
    var onTwoFingerSwipeUp: (() -> Unit)? = null
    var onPinchIn: (() -> Unit)? = null
    var onHomeEmptyLongPress: (() -> Unit)? = null
    var onAppClick: ((AppEntry, View) -> Unit)? = null
    var onAppLongPress: ((AppEntry, WorkspaceItem, View) -> Unit)? = null
    var onAppSwipeUp: ((AppEntry, View) -> Unit)? = null
    var onFolderClick: ((WorkspaceItem.Folder, View) -> Unit)? = null
    var onFolderLongPress: ((WorkspaceItem.Folder, View) -> Unit)? = null
    var onShortcutClick: ((WorkspaceItem.Shortcut, View) -> Unit)? = null
    var onShortcutLongPress: ((WorkspaceItem.Shortcut, View) -> Unit)? = null
    var onOpenWidgetMenu: ((HomeWidgetItem) -> Unit)? = null
    var onRestorePendingWidget: ((HomeWidgetItem) -> Unit)? = null
    var onCycleWidgetItem: ((String, Int) -> Unit)? = null
    var onCommitWidgetPlacement: ((HomeWidgetItem, Boolean) -> Unit)? = null
    var onCancelWidgetPlacement: ((HomeWidgetItem, Boolean) -> Unit)? = null
    var onWidgetPlacementChanged: ((Boolean) -> Unit)? = null
    var onBeginExternalDrag: ((WorkspaceItem, IconTileView, Float, Float, Float, Float) -> Boolean)? = null
    var onBeginLargeFolderDrag: ((WorkspaceItem.Folder, LargeFolderTileView, Float, Float, Float, Float) -> Boolean)? = null
    var onBeginBatchDrag: ((List<String>, IconTileView, Float, Float, Float, Float) -> Boolean)? = null
    var onBeginWidgetDrag: ((HomeWidgetItem, WidgetStackView, Float, Float, Float, Float) -> Boolean)? = null
    var onItemLongPressArmed: ((WorkspaceItem, AppEntry?, View) -> Unit)? = null
    var onItemLongPressRelease: (() -> Unit)? = null
    var onWidgetLongPressArmed: ((HomeWidgetItem, WidgetStackView) -> Unit)? = null
    var onWidgetLongPressRelease: (() -> Unit)? = null
    var onBatchSelectionChanged: ((Set<String>) -> Unit)? = null
    var isExternalDragActive: (() -> Boolean)? = null
    var onMergePreviewChanged: ((Boolean) -> Unit)? = null
    var onUndoClick: (() -> Unit)? = null
    var onRedoClick: (() -> Unit)? = null
    var onManagePagesClick: (() -> Unit)? = null
    var onEditModeChanged: ((Boolean) -> Unit)? = null
    var onRemoveItem: ((WorkspaceItem) -> Unit)? = null
    var onExitEditMode: (() -> Unit)? = null
    var onSetMainPageClick: (() -> Unit)? = null
    var onDeletePageClick: (() -> Unit)? = null
    var onTapInactiveEditCard: (() -> Unit)? = null
    var smartFolderResolver: ((SmartFolderMode) -> SmartFolderResolution)? = null

    private val editHeaderView = HomeEditHeaderView(
        context = context,
        cardFrame = cardFrame,
        unifiedGrid = unifiedGrid,
        isPrimaryPage = { isPrimaryPage },
        onSetMainPageClick = { onSetMainPageClick?.invoke() },
        onUndoClick = { onUndoClick?.invoke() },
        onRedoClick = { onRedoClick?.invoke() },
        onDeletePageClick = { onDeletePageClick?.invoke() },
        onExitEditMode = {
            setEditMode(false)
            onExitEditMode?.invoke()
        }
    )

    private val gridBinder = HomePageGridBinder(
        context, unifiedGrid, widgetViews, boundWidgetsById, largeFolderViews,
        tilePool, smartRotateAnimatedIds, externalHiddenItemIds, selectedBatchIds
    )

    private val editTouchHandler = HomeEditTouchHandler(
        hostView = this,
        mainHandler = mainHandler,
        touchSlop = touchSlop,
        isEditMode = { editMode },
        isEditCardFocused = { editCardFocused },
        isExternalDragActive = { isExternalDragActive?.invoke() == true },
        renderedItems = { renderedItems },
        renderedTiles = { renderedTiles },
        widgets = { lastRenderedPage?.effectiveWidgets(currentCols, currentRows).orEmpty() },
        widgetViews = { widgetViews },
        selectedBatchIds = selectedBatchIds,
        palette = { palette },
        onTapInactiveEditCard = { onTapInactiveEditCard?.invoke() },
        onBatchSelectionChanged = {
            setDragStatusText(null)
            onBatchSelectionChanged?.invoke(it)
        },
        onBeginWidgetPlacement = { beginWidgetPlacement(it, isNew = false, returnToEditMode = true) },
        onBeginExternalDrag = { item, child, rx, ry, ox, oy -> onBeginExternalDrag?.invoke(item, child, rx, ry, ox, oy) },
        onBeginBatchDrag = { ids, child, rx, ry, ox, oy -> onBeginBatchDrag?.invoke(ids, child, rx, ry, ox, oy) },
        onBeginWidgetDrag = { w, wv, rx, ry, ox, oy -> onBeginWidgetDrag?.invoke(w, wv, rx, ry, ox, oy) }
    )

    private val placementOverlay = WidgetPlacementOverlay(
        context = context, hostView = this, unifiedGrid = unifiedGrid, widgetViews = widgetViews,
        currentColsProvider = { currentCols }, currentRowsProvider = { currentRows }, paletteProvider = { palette },
        onPrepareBegin = { cancelAllPendingTouches() },
        onPlacementVisibilityChanged = { active, returnToEditMode, forceRelayoutGrid ->
            if (active) {
                if (editMode) setEditMode(false)
                animateContentScale(1f)
                syncSmartspaceVisibility()
                syncContentPaddingAndGrid(forceRelayoutGrid = !isPrimaryPage)
                onWidgetPlacementChanged?.invoke(true)
            } else {
                syncSmartspaceVisibility()
                syncContentPaddingAndGrid(forceRelayoutGrid = !isPrimaryPage)
                if (returnToEditMode) setEditMode(true)
                onWidgetPlacementChanged?.invoke(false)
                if (forceRelayoutGrid) syncContentPaddingAndGrid(forceRelayoutGrid = true)
            }
        },
        onPartingPreview = { r, c, cs, rs, ex -> externalDragController.applyPartingForSpan(r, c, cs, rs, ex) },
        onClearPartingPreview = { externalDragController.resetPartingPreview() },
        onCommit = { pending, wasNew -> onCommitWidgetPlacement?.invoke(pending, wasNew) },
        onCancel = { pending, wasNew -> onCancelWidgetPlacement?.invoke(pending, wasNew) }
    )

    private val externalDragController = ExternalDragPreviewController(
        hostView = cardFrame, dropHighlightView = dropHighlightView, unifiedGrid = unifiedGrid,
        currentColsProvider = { currentCols }, currentRowsProvider = { currentRows },
        currentCapacityProvider = { currentCapacity }, currentBlockedSlotsProvider = { currentBlockedSlots },
        renderedItemsProvider = { renderedItems }, renderedSlotsProvider = { renderedSlots },
        renderedTilesProvider = { renderedTiles }, slotToRenderedIndexProvider = { slotToRenderedIndex },
        widgetsProvider = { lastRenderedPage?.effectiveWidgets(currentCols, currentRows).orEmpty() },
        largeFoldersProvider = { lastRenderedPage?.items?.filterIsInstance<WorkspaceItem.Folder>()?.filter { it.isLargeFolder }.orEmpty() },
        widgetViewsProvider = { widgetViews },
        itemDisplayNameProvider = { item ->
            when (item) {
                is WorkspaceItem.App -> lastRenderedCatalog?.find(item.key)?.label ?: "app"
                is WorkspaceItem.Folder -> item.title
                is WorkspaceItem.Shortcut -> item.label
            }
        },
        paletteProvider = { palette }, isEditModeProvider = { editMode },
        externalHiddenItemIdProvider = { externalHiddenItemIds.firstOrNull() },
        expectedTileAlpha = { item ->
            gridBinder.expectedTileAlpha(item, (item as? WorkspaceItem.App)?.let { lastRenderedCatalog?.find(it.key) }, lastRenderedPrefs)
        },
        setDragStatusText = { setDragStatusText(it) },
        onMergePreviewChanged = { onMergePreviewChanged?.invoke(it) }
    )

    private val gestureDetector = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean = true
        override fun onDoubleTap(e: MotionEvent): Boolean {
            if (!editMode && !isInWidgetPlacementMode() && !interceptDownInCheckIn) onDoubleTap?.invoke()
            return true
        }
        override fun onLongPress(e: MotionEvent) {
            if (!editMode && !isInWidgetPlacementMode() && !interceptDownInCheckIn && touchMode == TouchMode.IDLE && !swipeDownTriggered) {
                onHomeEmptyLongPress?.invoke()
            }
        }
        override fun onFling(e1: MotionEvent?, e2: MotionEvent, vx: Float, vy: Float): Boolean {
            if (editMode || isInWidgetPlacementMode() || interceptDownInWidget || interceptDownInCheckIn || e1 == null) return false
            val dy = e2.y - e1.y; val dx = e2.x - e1.x
            if (dy > dp(24) && dy > abs(dx) * 0.65f) { onSwipeDown?.invoke(); return true }
            if (dy < -dp(36) && abs(dy) > abs(dx) * 1.15f) { onSwipeUp?.invoke(); return true }
            return false
        }
    })

    private val scaleGestureDetector = ScaleGestureDetector(context, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean { pinchScaleCumulative = 1f; return true }
        override fun onScale(detector: ScaleGestureDetector): Boolean {
            if (editMode || isInWidgetPlacementMode() || multiTouchFired) return false
            pinchScaleCumulative *= detector.scaleFactor
            if (pinchScaleCumulative < 0.80f) {
                multiTouchFired = true
                OrbitUi.haptic(this@HomeCockpitView, HapticFeedbackConstants.LONG_PRESS)
                onPinchIn?.invoke()
                return true
            }
            return true
        }
    })

    init {
        clipChildren = false; clipToPadding = false
        contentCol.apply { orientation = LinearLayout.VERTICAL; clipChildren = false; clipToPadding = false; setPadding(dp(16), dp(12), dp(16), lastBottomReservedPx) }
        smartspaceView.visibility = if (isPrimaryPage) VISIBLE else GONE
        contentCol.addView(smartspaceView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
        contentCol.addView(smartCheckInStrip, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(6) })
        contentCol.addView(spacer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
        contentCol.addView(unifiedGrid, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        smartspaceView.addOnLayoutChangeListener { _, _, t, _, b, _, oldT, _, oldB ->
            if (t != oldT || b != oldB) {
                schedulePostLayoutResync(checkCellHeight = (b - t) != (oldB - oldT))
            }
        }
        smartCheckInStrip.onVisibilityStateChanged = { syncSmartCheckInPlacement() }
        unifiedGrid.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            val boundsChanged = l != oldL || t != oldT || r != oldR || b != oldB
            val verticalChanged = t != oldT || b != oldB
            val placing = isInWidgetPlacementMode()
            if ((placing && boundsChanged) || verticalChanged) {
                schedulePostLayoutResync(checkCellHeight = false, refreshPlacement = placing && boundsChanged)
            }
        }
        cardFrame.apply { clipChildren = false; clipToPadding = false }
        dropHighlightView.visibility = GONE
        cardFrame.addView(dropHighlightView, LayoutParams(0, 0))
        cardFrame.addView(contentCol, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(cardFrame, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        addView(editHeaderView, LayoutParams(LayoutParams.MATCH_PARENT, dp(36), Gravity.TOP).apply { marginStart = dp(6); marginEnd = dp(6); topMargin = dp(8) })
        addView(placementOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        applyPalette(palette)
    }

    fun markSmartRotateAnimation(widgetItemId: String) { smartRotateAnimatedIds += widgetItemId }
    fun isWidgetStackInteracting(widgetItemId: String): Boolean = widgetViews[widgetItemId]?.isUserInteracting == true
    fun isEditMode(): Boolean = editMode
    fun isInWidgetPlacementMode(): Boolean = placementOverlay.isActive
    fun isSmartCheckInUsingOverlay(): Boolean = checkInUsesOverlay
    fun getSelectedBatchIds(): Set<String> = selectedBatchIds.toSet()
    fun placementVerticalBandInWindow(): Pair<Int, Int>? = placementOverlay.verticalBandInWindow()
    fun getCellWindowTopLeft(slotIndex: Int): Pair<Float, Float>? = externalDragController.getCellWindowTopLeft(slotIndex)
    fun getSpanWindowTopLeft(row: Int, col: Int): Pair<Float, Float>? = externalDragController.getSpanWindowTopLeft(row, col)
    fun peekExternalDropTarget(): ExternalDropTarget? = externalDragController.peekDropTarget()
    fun peekExternalWidgetDropTarget(): WidgetDragDropTarget? = externalDragController.peekWidgetDropTarget()
    fun hideDropHighlightOnly() = externalDragController.hideDropHighlightOnly()
    fun consumeExternalDropTarget(): ExternalDropTarget? = externalDragController.consumeDropTarget()
    fun setExternalDragSilhouette(bitmap: Bitmap?, isMultiCell: Boolean) = externalDragController.setDragSilhouette(bitmap, isMultiCell)
    fun hideExternalDragPreview() = externalDragController.clearPreview(keepSilhouette = true)
    fun clearExternalDragPreview() = externalDragController.clearPreview(keepSilhouette = false)
    fun cancelWidgetPlacement() = placementOverlay.cancel()
    fun setCanUndo(canUndo: Boolean) = setUndoRedoState(canUndo, canRedoState)

    fun setEditCardMeta(pageIndex: Int, totalPages: Int, focused: Boolean) {
        val changed = editPageIndex != pageIndex || editTotalPages != totalPages || editCardFocused != focused
        editPageIndex = pageIndex.coerceAtLeast(0); editTotalPages = totalPages.coerceAtLeast(1); editCardFocused = focused
        if (changed) refreshCardHeaderChrome()
    }

    private fun refreshCardHeaderChrome() {
        editHeaderView.refreshChrome(editMode, editCardFocused, isInWidgetPlacementMode(), editPageIndex, editTotalPages, canUndoState, canRedoState, activeStatusText, palette)
    }

    fun setPrimaryPage(primary: Boolean) {
        if (isPrimaryPage == primary) return
        isPrimaryPage = primary
        syncSmartspaceVisibility(); refreshCardHeaderChrome(); syncContentPaddingAndGrid(true)
    }

    fun setUndoRedoState(canUndo: Boolean, canRedo: Boolean) {
        canUndoState = canUndo; canRedoState = canRedo; refreshCardHeaderChrome()
    }

    fun clearBatchSelection() {
        if (selectedBatchIds.isEmpty()) return
        selectedBatchIds.clear()
        renderedTiles.forEach { it.setBatchSelected(false, palette) }
        activeStatusText = null
        refreshCardHeaderChrome()
        onBatchSelectionChanged?.invoke(emptySet())
    }

    fun setDragStatusText(status: String?) {
        val next = status?.takeIf { it.isNotBlank() } ?: if (selectedBatchIds.isNotEmpty()) "${selectedBatchIds.size} selected" else null
        if (activeStatusText == next) return
        activeStatusText = next
        editHeaderView.updateStatusTextOnly(editMode, canUndoState, canRedoState, editTotalPages, activeStatusText)
    }

    fun submitSmartspace(cards: List<SmartspaceCard>) { if (isPrimaryPage) smartspaceView.submitCards(cards) }
    fun submitSmartCheckIn(prompt: SmartCheckInPrompt?) {
        if (!isPrimaryPage) return
        smartCheckInStrip.submitPrompt(prompt)
        syncSmartCheckInPlacement()
    }

    fun setSmartspacePosition(position: SmartspacePosition) {
        if (smartspacePosition == position) return
        smartspacePosition = position
        (smartCheckInStrip.parent as? ViewGroup)?.removeView(smartCheckInStrip)
        contentCol.removeAllViews()
        if (smartspacePosition == SmartspacePosition.BOTTOM) {
            contentCol.addView(spacer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            contentCol.addView(unifiedGrid, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            contentCol.addView(smartspaceView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) })
        } else {
            contentCol.addView(smartspaceView, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) })
            contentCol.addView(spacer, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, 0, 1f))
            contentCol.addView(unifiedGrid, LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
        }
        syncSmartCheckInPlacement()
    }

    fun attachWidgetHost(host: OrbitWidgetHost, manager: AppWidgetManager) {
        widgetHost = host; appWidgetManager = manager
        widgetViews.values.forEach { it.attach(host, manager) }
    }

    fun applySystemInsets(topInset: Int, bottomReservedPx: Int, bottomInsetPx: Int = 0, editBottomReservedPx: Int = 0) {
        if (systemInsetsApplied && lastTopInset == topInset && lastBottomReservedPx == bottomReservedPx && lastBottomInset == bottomInsetPx && lastEditBottomReservedPx == editBottomReservedPx) return
        systemInsetsApplied = true
        lastTopInset = topInset; lastBottomInset = bottomInsetPx; lastBottomReservedPx = bottomReservedPx; lastEditBottomReservedPx = editBottomReservedPx
        syncContentPaddingAndGrid(true)
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        smartspaceView.applyPalette(palette)
        smartCheckInStrip.applyPalette(palette)
        widgetViews.values.forEach { it.applyPalette(palette) }
        largeFolderViews.values.forEach { it.applyPalette(palette) }
        editHeaderView.applyPalette(palette, editMode, editCardFocused, isInWidgetPlacementMode())
        externalDragController.applyPalette(palette)
        placementOverlay.applyPalette(palette)
    }

    fun setEditMode(enabled: Boolean) {
        if (editMode == enabled) return
        editMode = enabled
        editTouchHandler.cancelPending()
        armedDragIndex = -1
        if (!enabled) {
            externalHiddenItemIds.clear()
            if (selectedBatchIds.isNotEmpty()) {
                selectedBatchIds.clear()
                onBatchSelectionChanged?.invoke(emptySet())
            }
        }
        clearExternalDragPreview()
        activeStatusText = null
        syncSmartspaceVisibility(); animateContentScale(1f); refreshCardHeaderChrome()
        widgetViews.values.forEach { it.setEditBorderVisible(enabled, palette) }
        largeFolderViews.values.forEach {
            it.setEditMode(enabled)
            if (!enabled) it.updateBadges(renderedBadges, palette)
        }
        applyPalette(palette)
        syncContentPaddingAndGrid(true)
        for (i in renderedTiles.indices) {
            val item = renderedItems.getOrNull(i) ?: continue
            renderedTiles[i].setEditMode(enabled, palette) { onRemoveItem?.invoke(item) }
            renderedTiles[i].setBatchSelected(enabled && item.id in selectedBatchIds, palette)
            if (!enabled) renderedTiles[i].updateBadgeCount(gridBinder.badgeCountFor(item, renderedBadges), palette)
        }
        onEditModeChanged?.invoke(enabled)
    }

    fun beginWidgetPlacement(initialWidget: HomeWidgetItem, isNew: Boolean, returnToEditMode: Boolean = false, startDragRawX: Float? = null, startDragRawY: Float? = null, previewBitmap: Bitmap? = null) {
        val effectiveReturnToEditMode = returnToEditMode || editMode
        placementOverlay.begin(initialWidget, lastRenderedPage, isNew, effectiveReturnToEditMode, startDragRawX, startDragRawY, previewBitmap)
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        val widthChanged = w != oldw && oldw > 0 && widgetViews.isNotEmpty()
        val heightChanged = h != oldh
        if (!widthChanged && !heightChanged) return
        val isPostLayoutResize = (oldh > 0 && heightChanged) || widthChanged
        if (!isPostLayoutResize && currentRows > 0 && computeSharedCellHeightPx(currentRows) == unifiedGrid.cellHeightPx) return
        post {
            val p = lastRenderedPage; val l = lastRenderedLayout; val c = lastRenderedCatalog; val pipe = lastRenderedPipeline; val pr = lastRenderedPrefs
            if (p != null && l != null && c != null && pipe != null && pr != null) {
                if (isPostLayoutResize) lastGridSignature = null
                renderPage(p, l, c, pipe, pr, renderedBadges)
            }
        }
    }

    fun renderPage(page: HomePage, layout: OrbitLayout, catalog: AppCatalog, iconPipeline: IconPipeline, prefs: OrbitPrefs, badges: Map<String, Int>) {
        lastRenderedPage = page; lastRenderedLayout = layout; lastRenderedCatalog = catalog
        lastRenderedPipeline = iconPipeline; lastRenderedPrefs = prefs; renderedBadges = badges
        val rows = page.gridRows(isPrimaryPage, prefs.gridRows)
        val cellH = computeSharedCellHeightPx(rows)
        val result = gridBinder.render(
            page = page, layout = layout, catalog = catalog, iconPipeline = iconPipeline, prefs = prefs,
            badges = badges, palette = palette, isPrimaryPage = isPrimaryPage, editMode = editMode,
            inWidgetPlacement = isInWidgetPlacementMode(), cellHeightPx = cellH,
            containerWidthPx = width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels,
            containerHeightPx = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels,
            lastTopInset = lastTopInset, lastBottomInset = lastBottomInset, lastGridSignature = lastGridSignature,
            renderedItems = renderedItems, renderedTiles = renderedTiles,
            widgetHost = widgetHost, appWidgetManager = appWidgetManager, smartFolderResolver = smartFolderResolver,
            onOpenWidgetMenu = { onOpenWidgetMenu?.invoke(it) }, onCycleWidgetItem = { id, idx -> onCycleWidgetItem?.invoke(id, idx) },
            onWidgetLongPressArmed = { w, wv -> onWidgetLongPressArmed?.invoke(w, wv) }, onWidgetLongPressRelease = { onWidgetLongPressRelease?.invoke() },
            onBeginWidgetDrag = { w, wv, rx, ry, ox, oy -> onBeginWidgetDrag?.invoke(w, wv, rx, ry, ox, oy) == true },
            onAppClick = { e, v -> onAppClick?.invoke(e, v) }, onAppLongPress = { e, i, v -> onAppLongPress?.invoke(e, i, v) },
            onAppSwipeUp = { e, v -> onAppSwipeUp?.invoke(e, v) }, onFolderClick = { f, v -> onFolderClick?.invoke(f, v) },
            onFolderLongPress = { f, v -> onFolderLongPress?.invoke(f, v) }, onShortcutClick = { s, v -> onShortcutClick?.invoke(s, v) },
            onShortcutLongPress = { s, v -> onShortcutLongPress?.invoke(s, v) },
            onBeginLargeFolderDrag = { f, v, rx, ry, ox, oy -> onBeginLargeFolderDrag?.invoke(f, v, rx, ry, ox, oy) == true },
            onRemoveItem = { onRemoveItem?.invoke(it) }, hasAnchoredPopupHandler = onItemLongPressArmed != null,
            onTileLongPressArmed = { idx, item, app, tile ->
                if (idx < 0) {
                    val anchor = largeFolderViews[item.id] ?: tile
                    if (anchor != null) onItemLongPressArmed?.invoke(item, app, anchor)
                } else if (tile != null && !editMode && !isInWidgetPlacementMode() && touchMode == TouchMode.IDLE && idx in renderedTiles.indices) {
                    armedDragIndex = idx; touchMode = TouchMode.DRAG_ARMED
                    parent?.requestDisallowInterceptTouchEvent(true)
                    onItemLongPressArmed?.invoke(item, app, tile)
                }
            },
            onTileLongPressRelease = { onItemLongPressRelease?.invoke() },
            onRestorePendingWidget = { onRestorePendingWidget?.invoke(it) }
        ) ?: return

        currentCols = result.cols; currentRows = result.rows; currentCapacity = result.cols * result.rows
        currentBlockedSlots = result.blockedSlots; renderedItems = result.items; renderedSlots = result.slots
        renderedTiles = result.tiles; slotToRenderedIndex = result.slotLookup; lastGridSignature = result.signature
        if (isInWidgetPlacementMode()) placementOverlay.refreshLayout()
        syncSmartCheckInPlacement()
    }

    fun cancelAllPendingTouches() {
        editTouchHandler.cancelPending()
        widgetViews.values.forEach { it.cancelAllPendingTouch() }
        largeFolderViews.values.forEach { it.cancelPendingLongPress() }
        renderedTiles.forEach { it.cancelPendingLongPress() }
        armedDragIndex = -1; touchMode = TouchMode.IDLE; swipeDownTriggered = false
    }

    override fun dispatchTouchEvent(ev: MotionEvent): Boolean {
        if (isInWidgetPlacementMode()) return super.dispatchTouchEvent(ev)
        if (!editMode && isExternalDragActive?.invoke() != true) {
            if (ev.pointerCount >= 2 || multiTouchActive) {
                scaleGestureDetector.onTouchEvent(ev)
                when (ev.actionMasked) {
                    MotionEvent.ACTION_POINTER_DOWN -> if (ev.pointerCount == 2 && !multiTouchActive) {
                        multiTouchActive = true; multiTouchFired = false
                        twoFingerStartX = (ev.getX(0) + ev.getX(1)) * 0.5f; twoFingerStartY = (ev.getY(0) + ev.getY(1)) * 0.5f
                        pinchScaleCumulative = 1f; cancelGestureDetector(ev)
                        widgetViews.values.forEach { it.cancelAllPendingTouch() }
                        renderedTiles.forEach { it.cancelPendingLongPress() }
                        parent?.requestDisallowInterceptTouchEvent(true)
                    }
                    MotionEvent.ACTION_MOVE -> if (multiTouchActive && !multiTouchFired && ev.pointerCount == 2) {
                        val dx = (ev.getX(0) + ev.getX(1)) * 0.5f - twoFingerStartX
                        val dy = (ev.getY(0) + ev.getY(1)) * 0.5f - twoFingerStartY
                        if (abs(dy) >= dp(44) && abs(dy) > abs(dx) * 1.35f) {
                            multiTouchFired = true; OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                            if (dy > 0f) onTwoFingerSwipeDown?.invoke() else onTwoFingerSwipeUp?.invoke()
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        multiTouchActive = false; multiTouchFired = false; pinchScaleCumulative = 1f
                        parent?.requestDisallowInterceptTouchEvent(false)
                    }
                }
                if (multiTouchActive) return true
            }
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchMode = TouchMode.IDLE; swipeDownTriggered = false; multiTouchActive = false; multiTouchFired = false
                    interceptDownX = ev.x; interceptDownY = ev.y
                    interceptDownInWidget = isPointInAnyClaimingWidget(ev.x, ev.y)
                    interceptDownInSmartspace = isPointInSwipeableSmartspace(ev.x, ev.y)
                    interceptDownInCheckIn = isPointInSmartCheckIn(ev.x, ev.y)
                    parent?.requestDisallowInterceptTouchEvent(true)
                }
                MotionEvent.ACTION_MOVE -> if (touchMode == TouchMode.IDLE && armedDragIndex < 0 && !interceptDownInCheckIn) {
                    val dx = ev.x - interceptDownX; val dy = ev.y - interceptDownY
                    if (abs(dx) > touchSlop * 0.45f || abs(dy) > touchSlop * 0.45f) when {
                        interceptDownInSmartspace && abs(dx) > touchSlop * 0.45f && abs(dx) > abs(dy) * 1.05f -> {
                            touchMode = TouchMode.SMARTSPACE_HORIZONTAL; cancelGestureDetector(ev); parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        interceptDownInWidget && WidgetStackSwipeMath.shouldInterceptVertical(dx, dy, touchSlop.toFloat()) -> {
                            touchMode = TouchMode.WIDGET_VERTICAL; cancelGestureDetector(ev); parent?.requestDisallowInterceptTouchEvent(true)
                        }
                        ((interceptDownInWidget && widgetViews.values.none { it.isSwipeInFlight() } && abs(dx) > touchSlop * 1.15f && abs(dx) >= abs(dy) * 1.5f) ||
                            (!interceptDownInWidget && !interceptDownInSmartspace && abs(dx) > touchSlop * 0.55f && abs(dx) >= abs(dy) * 1.1f)) -> {
                            touchMode = TouchMode.HORIZONTAL_PAGER; cancelGestureDetector(ev)
                            widgetViews.values.forEach { it.cancelAllPendingTouch() }; renderedTiles.forEach { it.cancelPendingLongPress() }
                            parent?.requestDisallowInterceptTouchEvent(false)
                        }
                        !interceptDownInWidget && dy > touchSlop * 0.55f && dy > abs(dx) * 0.6f -> {
                            touchMode = TouchMode.SWIPE_DOWN; swipeDownTriggered = false; cancelGestureDetector(ev)
                            widgetViews.values.forEach { it.cancelAllPendingTouch() }; renderedTiles.forEach { it.cancelPendingLongPress() }
                        }
                        !interceptDownInWidget && dy < -touchSlop * 0.55f && abs(dy) > abs(dx) * 1.15f -> {
                            touchMode = TouchMode.SWIPE_UP; cancelGestureDetector(ev); widgetViews.values.forEach { it.cancelAllPendingTouch() }
                        }
                    }
                }
            }
        }
        val handled = super.dispatchTouchEvent(ev)
        if (isExternalDragActive?.invoke() != true && !isInWidgetPlacementMode() && editTouchHandler.dragSourceWidget == null &&
            editTouchHandler.dragSourceRenderedIdx < 0 && (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL)
        ) {
            touchMode = TouchMode.IDLE; swipeDownTriggered = false; multiTouchActive = false; multiTouchFired = false
            interceptDownInWidget = false; interceptDownInSmartspace = false; interceptDownInCheckIn = false
            parent?.requestDisallowInterceptTouchEvent(false)
        }
        return handled
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (isInWidgetPlacementMode()) return false
        if (editMode) return editTouchHandler.onIntercept(ev)
        if (interceptDownInCheckIn || isPointInSmartCheckIn(ev.x, ev.y)) return false
        if (touchMode == TouchMode.SWIPE_DOWN) return true
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> { armedDragIndex = -1; armedDownX = ev.x; armedDownY = ev.y }
            MotionEvent.ACTION_MOVE -> if (armedDragIndex >= 0) {
                if (abs(ev.x - armedDownX) > touchSlop * 0.45f || abs(ev.y - armedDownY) > touchSlop * 0.45f) {
                    val src = armedDragIndex; armedDragIndex = -1; touchMode = TouchMode.IDLE
                    val child = renderedTiles.getOrNull(src); val item = renderedItems.getOrNull(src)
                    if (child != null && item != null) {
                        child.cancelPendingLongPress()
                        val rect = editTouchHandler.rectInHost(child)
                        val ox = (armedDownX - rect.left).coerceIn(0f, child.width.toFloat())
                        val oy = (armedDownY - rect.top).coerceIn(0f, child.height.toFloat())
                        if (onBeginExternalDrag?.invoke(item, child, ev.rawX, ev.rawY, ox, oy) == true) return true
                    }
                }
                return false
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (armedDragIndex >= 0) {
                armedDragIndex = -1; touchMode = TouchMode.IDLE
                if (isExternalDragActive?.invoke() != true) parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return false
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isInWidgetPlacementMode()) {
            if (placementOverlay.isDraggingBox) placementOverlay.handleBoxTouch(event)
            return true
        }
        if (isExternalDragActive?.invoke() == true) return true
        if (editMode) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> return editTouchHandler.hasActiveCandidate()
                MotionEvent.ACTION_MOVE -> { editTouchHandler.onMove(event); return true }
                MotionEvent.ACTION_UP -> { editTouchHandler.onUp(event); return true }
                MotionEvent.ACTION_CANCEL -> { editTouchHandler.onCancel(); return true }
            }
            return super.onTouchEvent(event)
        }
        if (touchMode == TouchMode.SWIPE_DOWN) {
            when (event.actionMasked) {
                MotionEvent.ACTION_MOVE -> if (!swipeDownTriggered && event.y - interceptDownY >= dp(28)) {
                    swipeDownTriggered = true; OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK); onSwipeDown?.invoke()
                }
                MotionEvent.ACTION_UP -> {
                    val fireNow = !swipeDownTriggered && event.y - interceptDownY >= dp(18)
                    touchMode = TouchMode.IDLE; swipeDownTriggered = false; parent?.requestDisallowInterceptTouchEvent(false)
                    if (fireNow) onSwipeDown?.invoke()
                }
                MotionEvent.ACTION_CANCEL -> { touchMode = TouchMode.IDLE; swipeDownTriggered = false; parent?.requestDisallowInterceptTouchEvent(false) }
            }
            return true
        }
        return gestureDetector.onTouchEvent(event) || super.onTouchEvent(event)
    }

    fun setExternalDragSourceHidden(itemId: String, hidden: Boolean) {
        if (hidden) externalHiddenItemIds.add(itemId) else externalHiddenItemIds.remove(itemId)
        largeFolderViews[itemId]?.alpha = if (hidden) 0f else 1f
        for (i in renderedItems.indices) {
            val item = renderedItems[i]
            if (item.id == itemId) {
                val appEntry = when (item) {
                    is WorkspaceItem.App -> lastRenderedCatalog?.find(item.key)
                    is WorkspaceItem.Shortcut -> lastRenderedCatalog?.snapshot?.value?.apps?.firstOrNull {
                        it.key.packageName == item.packageName && it.key.userSerial == item.userSerial
                    }
                    is WorkspaceItem.Folder -> null
                }
                renderedTiles.getOrNull(i)?.alpha = gridBinder.expectedTileAlpha(item, appEntry, lastRenderedPrefs)
            }
        }
    }

    fun setWidgetDragSourceHidden(widgetId: String, hidden: Boolean) { widgetViews[widgetId]?.alpha = if (hidden) 0f else 1f }

    fun updateExternalWidgetDrag(probeWindowX: Float, probeWindowY: Float, colSpan: Int, rowSpan: Int, sourceWidgetId: String?, allowStacking: Boolean = true, statusText: String? = null, excludeFolderId: String? = null): WidgetDragDropTarget? =
        externalDragController.updateWidgetDragPreview(probeWindowX, probeWindowY, colSpan, rowSpan, sourceWidgetId, allowStacking, statusText, excludeFolderId)

    fun updateExternalDrag(probeWindowX: Float, probeWindowY: Float, isSamePage: Boolean, sourceItemId: String, pointerSpeedDpPerSec: Float = 0f, isFinalDrop: Boolean = false, allowMerge: Boolean = true) =
        externalDragController.updateDrag(probeWindowX, probeWindowY, isSamePage, sourceItemId, pointerSpeedDpPerSec, isFinalDrop, allowMerge)

    fun getTapToMoveCellRects(): Pair<List<Pair<Int, DragSlotRect>>, List<Pair<Int, DragSlotRect>>> {
        val loc = IntArray(2); getLocationInWindow(loc)
        val fallbackGridW = (width - dp(32)).coerceAtLeast(dp(220)).toFloat()
        val openList = ArrayList<Pair<Int, DragSlotRect>>(); val allList = ArrayList<Pair<Int, DragSlotRect>>()
        for (slot in 0 until currentCapacity) {
            if (slot in currentBlockedSlots) continue
            val localRect = unifiedGrid.cellRectInAncestor(slot / currentCols, slot % currentCols, this, fallbackGridW)
            val winRect = DragSlotRect(loc[0] + localRect.left, loc[1] + localRect.top, loc[0] + localRect.right, loc[1] + localRect.bottom)
            allList += slot to winRect
            if (!slotToRenderedIndex.containsKey(slot)) openList += slot to winRect
        }
        return openList to allList
    }

    private fun animateContentScale(target: Float) {
        SpringPhysics.animate(contentCol, DynamicAnimation.SCALE_X, target, stiffness = SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(contentCol, DynamicAnimation.SCALE_Y, target, stiffness = SpringForce.STIFFNESS_MEDIUM)
    }

    private fun topHeaderReservePx(): Int = if (!isPrimaryPage && isInWidgetPlacementMode()) dp(56) else 0
    private fun editCardTopMarginPx(): Int = lastTopInset + dp(52)
    private fun editCardBottomMarginPx(): Int = when {
        lastEditBottomReservedPx > 0 -> lastEditBottomReservedPx
        lastBottomInset > 0 -> lastBottomInset + dp(152)
        else -> (lastBottomReservedPx - dp(36)).coerceAtLeast(dp(152))
    }
    private fun effectiveBottomReservePx(): Int =
        if (isInWidgetPlacementMode()) (lastBottomReservedPx - dp(66)).coerceAtLeast(dp(116)) else lastBottomReservedPx

    private fun computeSharedCellHeightPx(totalRows: Int): Int {
        val containerH = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        if (editMode && !isInWidgetPlacementMode()) {
            val cardAvailH = (containerH - editCardTopMarginPx() - editCardBottomMarginPx() - dp(24)).coerceAtLeast(dp(260))
            val ssReserve = if (isPrimaryPage) (smartspaceView.height.takeIf { it > 0 } ?: dp(84)) + dp(8) else 0
            return ((cardAvailH - ssReserve).coerceAtLeast(dp(200)) / totalRows.coerceAtLeast(1)).coerceIn(dp(64), dp(92))
        }
        val baseAvailH = (containerH - lastTopInset - effectiveBottomReservePx() - dp(16)).coerceAtLeast(dp(360))
        val ssReserve = if (isPrimaryPage) (smartspaceView.height.takeIf { it > 0 } ?: dp(92)) + dp(8) else 0
        val gridAvailH = (baseAvailH - ssReserve - topHeaderReservePx()).coerceAtLeast(dp(260))
        return minOf((baseAvailH / 6).coerceIn(dp(80), dp(100)), (gridAvailH / totalRows.coerceAtLeast(1)).coerceAtLeast(dp(74)))
    }

    private fun syncSmartspaceVisibility() {
        if (isPrimaryPage) {
            if (isInWidgetPlacementMode()) smartspaceView.visibility = INVISIBLE
            else { smartspaceView.visibility = VISIBLE; smartspaceView.alpha = if (editMode) 0.45f else 1f }
        } else smartspaceView.visibility = GONE
        syncSmartCheckInPlacement()
    }

    private fun schedulePostLayoutResync(
        checkCellHeight: Boolean = false,
        refreshPlacement: Boolean = false
    ) {
        if (checkCellHeight) pendingLayoutResyncCheckCellHeight = true
        if (refreshPlacement) pendingLayoutResyncRefreshPlacement = true
        if (!pendingLayoutResyncPosted) {
            pendingLayoutResyncPosted = true
            mainHandler.post(pendingLayoutResyncRunnable)
        }
    }

    internal fun syncSmartCheckInPlacement() {
        if (isInLayout || contentCol.isInLayout || cardFrame.isInLayout) {
            schedulePostLayoutResync(checkCellHeight = false)
            return
        }
        val shouldShow = isPrimaryPage && !editMode && !isInWidgetPlacementMode() && smartCheckInStrip.hasActiveContent()
        if (!shouldShow) {
            if (smartCheckInStrip.visibility != GONE) smartCheckInStrip.visibility = GONE
            return
        }
        val containerH = height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels
        val baseAvailH = (containerH - lastTopInset - effectiveBottomReservePx() - dp(12)).coerceAtLeast(0)
        val ssH = if (isPrimaryPage) (smartspaceView.height.takeIf { it > 0 } ?: dp(92)) + dp(8) else 0
        val rows = currentRows.coerceAtLeast(1)
        val freeSpacerPx = (baseAvailH - ssH - topHeaderReservePx() - maxOf(unifiedGrid.height, computeSharedCellHeightPx(rows) * rows)).coerceAtLeast(0)
        val minInlinePx = maxOf(dp(48), if (smartCheckInStrip.height > 0) smartCheckInStrip.height + dp(6) else dp(48))
        checkInUsesOverlay = freeSpacerPx < minInlinePx
        var structureChanged = false
        if (checkInUsesOverlay) {
            if (smartCheckInStrip.parent !== cardFrame) {
                (smartCheckInStrip.parent as? ViewGroup)?.removeView(smartCheckInStrip)
                cardFrame.addView(smartCheckInStrip)
                structureChanged = true
            }
            val curSsH = smartspaceView.height.takeIf { it > 0 } ?: dp(92)
            val desiredGravity = if (smartspacePosition == SmartspacePosition.BOTTOM) Gravity.BOTTOM else Gravity.TOP
            val desiredTopMargin = if (smartspacePosition == SmartspacePosition.BOTTOM) 0 else lastTopInset + dp(12) + topHeaderReservePx() + curSsH + dp(6)
            val desiredBottomMargin = if (smartspacePosition == SmartspacePosition.BOTTOM) effectiveBottomReservePx() + curSsH + dp(12) else 0
            val desiredSideMargin = dp(16)
            val existingLp = smartCheckInStrip.layoutParams as? LayoutParams
            val lpChanged = existingLp == null ||
                existingLp.width != LayoutParams.MATCH_PARENT ||
                existingLp.height != LayoutParams.WRAP_CONTENT ||
                existingLp.gravity != desiredGravity ||
                existingLp.topMargin != desiredTopMargin ||
                existingLp.bottomMargin != desiredBottomMargin ||
                existingLp.marginStart != desiredSideMargin ||
                existingLp.marginEnd != desiredSideMargin
            if (lpChanged) {
                smartCheckInStrip.layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    marginStart = desiredSideMargin
                    marginEnd = desiredSideMargin
                    gravity = desiredGravity
                    topMargin = desiredTopMargin
                    bottomMargin = desiredBottomMargin
                }
                structureChanged = true
            }
            val desiredElevation = dp(6).toFloat()
            if (smartCheckInStrip.elevation != desiredElevation) {
                smartCheckInStrip.elevation = desiredElevation
            }
        } else {
            if (smartCheckInStrip.elevation != 0f) smartCheckInStrip.elevation = 0f
            val ssIdx = contentCol.indexOfChild(smartspaceView)
            val targetIdx = if (smartspacePosition == SmartspacePosition.BOTTOM) (if (ssIdx >= 0) ssIdx else contentCol.childCount) else (if (ssIdx >= 0) ssIdx + 1 else 0)
            if (smartCheckInStrip.parent !== contentCol || contentCol.indexOfChild(smartCheckInStrip) != targetIdx) {
                (smartCheckInStrip.parent as? ViewGroup)?.removeView(smartCheckInStrip)
                val lp = LinearLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                    if (smartspacePosition == SmartspacePosition.BOTTOM) topMargin = dp(4) else bottomMargin = dp(6)
                }
                val newSsIdx = contentCol.indexOfChild(smartspaceView)
                val ins = if (smartspacePosition == SmartspacePosition.BOTTOM) (if (newSsIdx >= 0) newSsIdx else contentCol.childCount) else (if (newSsIdx >= 0) newSsIdx + 1 else 0)
                contentCol.addView(smartCheckInStrip, ins.coerceIn(0, contentCol.childCount), lp)
                structureChanged = true
            }
        }
        if (smartCheckInStrip.visibility != VISIBLE) smartCheckInStrip.visibility = VISIBLE
        if (structureChanged) {
            contentCol.requestLayout()
            cardFrame.requestLayout()
        }
    }

    private fun syncContentPaddingAndGrid(forceRelayoutGrid: Boolean = true) {
        val cardLp = cardFrame.layoutParams as LayoutParams
        if (editMode && !isInWidgetPlacementMode()) {
            cardLp.topMargin = editCardTopMarginPx(); cardLp.bottomMargin = editCardBottomMarginPx()
            cardLp.marginStart = dp(4); cardLp.marginEnd = dp(4)
            contentCol.setPadding(dp(8), dp(10), dp(8), dp(10))
        } else {
            cardLp.topMargin = 0; cardLp.bottomMargin = 0; cardLp.marginStart = 0; cardLp.marginEnd = 0
            contentCol.setPadding(dp(16), lastTopInset + dp(12) + topHeaderReservePx(), dp(16), effectiveBottomReservePx())
        }
        cardFrame.layoutParams = cardLp
        editHeaderView.layoutParams = (editHeaderView.layoutParams as LayoutParams).apply { topMargin = lastTopInset + dp(8) }
        placementOverlay.setBarTopMargin(lastTopInset + dp(6))
        if (forceRelayoutGrid) {
            lastGridSignature = null
            val p = lastRenderedPage; val l = lastRenderedLayout; val c = lastRenderedCatalog; val pipe = lastRenderedPipeline; val pr = lastRenderedPrefs
            if (p != null && l != null && c != null && pipe != null && pr != null) renderPage(p, l, c, pipe, pr, renderedBadges)
        }
    }

    private fun cancelGestureDetector(ev: MotionEvent) {
        MotionEvent.obtain(ev).also { it.action = MotionEvent.ACTION_CANCEL; gestureDetector.onTouchEvent(it); it.recycle() }
    }

    private fun isPointInAnyClaimingWidget(x: Float, y: Float): Boolean =
        widgetViews.values.any { wv -> wv.visibility == VISIBLE && editTouchHandler.rectInHost(wv).let { x in it.left..it.right && y in it.top..it.bottom } && wv.shouldClaimVerticalSwipe() }

    private fun isPointInSwipeableSmartspace(x: Float, y: Float): Boolean {
        if (!isPrimaryPage || !smartspaceView.canSwipeCards()) return false
        val r = editTouchHandler.rectInHost(smartspaceView)
        return x in r.left..r.right && y in r.top..r.bottom && smartspaceView.isPointInSwipeArea(x - r.left, y - r.top)
    }

    private fun isPointInSmartCheckIn(x: Float, y: Float): Boolean {
        if (!isPrimaryPage || smartCheckInStrip.visibility != VISIBLE) return false
        val r = editTouchHandler.rectInHost(smartCheckInStrip)
        return x in r.left..r.right && y in r.top..r.bottom
    }

    internal fun contentColPaddingBottomForTests(): Int = contentCol.paddingBottom
    internal fun unifiedGridTopBottomForTests(): Pair<Int, Int> = unifiedGrid.top to unifiedGrid.bottom
    internal fun unifiedGridCellHeightForTests(): Int = unifiedGrid.cellHeightPx
    internal fun spacerHeightForTests(): Int = spacer.height
    internal fun isPostLayoutResyncPendingForTests(): Boolean = pendingLayoutResyncPosted
    internal fun contentColChildIndexOfCheckInForTests(): Int = contentCol.indexOfChild(smartCheckInStrip)
    internal fun cardFrameBoundsForTests(): Pair<Int, Int> = cardFrame.top to cardFrame.bottom
    internal fun smartCheckInBoundsInHostForTests(): Pair<Int, Int> {
        val r = editTouchHandler.rectInHost(smartCheckInStrip)
        return r.top.toInt() to r.bottom.toInt()
    }
    internal fun unifiedGridBoundsInHostForTests(): Pair<Int, Int> {
        val r = editTouchHandler.rectInHost(unifiedGrid)
        return r.top.toInt() to r.bottom.toInt()
    }

    override fun onDetachedFromWindow() {
        mainHandler.removeCallbacks(pendingLayoutResyncRunnable)
        pendingLayoutResyncPosted = false
        pendingLayoutResyncCheckCellHeight = false
        pendingLayoutResyncRefreshPlacement = false
        editTouchHandler.cancelPending()
        externalDragController.detach()
        super.onDetachedFromWindow()
    }
}
