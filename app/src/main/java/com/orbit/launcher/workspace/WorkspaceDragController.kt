package com.orbit.launcher.workspace

import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.viewpager2.widget.ViewPager2
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.HomeDragMath
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import com.orbit.launcher.widgets.WidgetStackView
import kotlin.math.hypot

/**
 * Root container above ViewPager2 and bottom dock chrome that hosts continuous
 * cross-screen drag ghosts and steals active drag gestures safely across page flips.
 */
class DragRootFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    var dragController: WorkspaceDragController? = null

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        if (dragController?.isDragging == true && disallowIntercept) {
            super.requestDisallowInterceptTouchEvent(false)
            return
        }
        super.requestDisallowInterceptTouchEvent(disallowIntercept)
    }

    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (dragController?.onInterceptTouchEvent(ev) == true) return true
        return super.onInterceptTouchEvent(ev)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (dragController?.onTouchEvent(event) == true) return true
        return super.onTouchEvent(event)
    }
}

enum class DragOrigin {
    HOME_PAGE,
    DOCK,
    FOLDER,
    DRAWER,
    BATCH,
    WIDGET,
    NEW_WIDGET
}

/**
 * Activity-scoped continuous drag-and-drop coordinator across Home screens, Dock,
 * Folders, App Drawer, Multi-Select Batches, and live/new Widgets.
 */
class WorkspaceDragController(
    private val context: Context,
    private val rootOverlay: DragRootFrameLayout,
    private val homePager: ViewPager2,
    private val pageProvider: (Int) -> HomeCockpitView?,
    private val pageCountProvider: () -> Int,
    private val onNavigateToPage: (targetPageIdx: Int, createTrailingIfNeeded: Boolean) -> Boolean,
    private val onCommitMove: (sourcePageIdx: Int, itemId: String, targetPageIdx: Int, targetSlotIndex: Int) -> Unit,
    private val onCommitGroup: (sourcePageIdx: Int, sourceItemId: String, targetPageIdx: Int, targetItemId: String) -> Unit,
    private val dockView: DockView? = null,
    private val onCommitDropToDock: ((DragOrigin, Int, String?, String, AppKey?, Int) -> Unit)? = null,
    private val onCommitDockToHome: ((dockItemId: String, targetPageIdx: Int, targetSlotIndex: Int, mergeTargetItemId: String?) -> Unit)? = null,
    private val onCommitFolderToHome: ((folderId: String, appKey: AppKey, targetPageIdx: Int, targetSlotIndex: Int, mergeTargetItemId: String?) -> Unit)? = null,
    private val onCommitDrawerToHome: ((appKey: AppKey, targetPageIdx: Int, targetSlotIndex: Int, mergeTargetItemId: String?) -> Unit)? = null
) {
    var isDragging: Boolean = false
        private set

    var onDragStateChanged: ((dragging: Boolean, allowsDockDrop: Boolean) -> Unit)? = null
    var onDropRemove: ((origin: DragOrigin, sourcePageIdx: Int, itemId: String, batchItemIds: List<String>, widgetId: String?, folderId: String?, appKey: AppKey?) -> Unit)? = null
    var onDropAppInfo: ((appKey: AppKey) -> Unit)? = null
    var onDropUninstall: ((appKey: AppKey) -> Unit)? = null
    var onCommitBatchMove: ((sourcePageIdx: Int, itemIds: List<String>, targetPageIdx: Int, targetSlotIndex: Int) -> Unit)? = null
    var onCommitBatchGroup: ((sourcePageIdx: Int, itemIds: List<String>, targetPageIdx: Int, targetItemId: String) -> Unit)? = null
    var onCommitWidgetMove: ((sourcePageIdx: Int, widgetId: String, targetPageIdx: Int, targetRow: Int, targetCol: Int) -> Unit)? = null
    var onCommitWidgetStack: ((sourcePageIdx: Int, sourceWidgetId: String, targetPageIdx: Int, targetWidgetId: String) -> Unit)? = null
    var onCommitNewWidgetDrop: ((providerInfo: AppWidgetProviderInfo, targetPageIdx: Int, targetRow: Int, targetCol: Int, colSpan: Int, rowSpan: Int, stackTargetWidgetId: String?) -> Unit)? = null

    private val mainHandler = Handler(Looper.getMainLooper())
    private val topDropBar = TopDragDropZoneBar(context)
    private val leftEdgeHint = EdgeFlipPillView(context, isLeftEdge = true)
    private val rightEdgeHint = EdgeFlipPillView(context, isLeftEdge = false)
    private val autoScrollHelper = DragAutoScrollHelper(leftEdgeHint, rightEdgeHint)
    private val dragGhost = ImageView(context)

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var dragOrigin: DragOrigin = DragOrigin.HOME_PAGE
    private var sourcePageIdx: Int = -1
    private var activePageIdx: Int = -1
    private var sourceItemId: String = ""
    private var sourceBatchItemIds: List<String> = emptyList()
    private var sourceWidgetId: String? = null
    private var draggingWidgetColSpan: Int = 2
    private var draggingWidgetRowSpan: Int = 2
    private val isMultiCellDrag: Boolean
        get() = dragOrigin == DragOrigin.WIDGET ||
            dragOrigin == DragOrigin.NEW_WIDGET ||
            (dragOrigin == DragOrigin.HOME_PAGE && (draggingWidgetColSpan >= 2 || draggingWidgetRowSpan >= 2))
    private var pendingNewWidgetProvider: AppWidgetProviderInfo? = null
    private var sourceFolderId: String? = null
    private var sourceAppKey: AppKey? = null
    private var allowMergeForDrag: Boolean = true
    private var allowsDockForDrag: Boolean = true
    private var hoveringDock: Boolean = false
    private var hoveredTopAction: TopDropAction? = null
    private var dockDropIndex: Int = 0
    private var touchOffsetX: Float = 0f
    private var touchOffsetY: Float = 0f
    private var lastRootX: Float = 0f
    private var lastRootY: Float = 0f
    private var prevMoveX: Float = 0f
    private var prevMoveY: Float = 0f
    private var prevMoveTimeMs: Long = 0L
    private var smoothedSpeedDpPerSec: Float = 0f
    private var liftOffsetY: Float = 0f
    private var liftAnim: SpringAnimation? = null
    private var isSettlingDrop: Boolean = false
    private var dropSettleFallback: Runnable? = null
    private var edgeDirection: Int = 0
    private var nextFlipAllowedAtMs: Long = 0L
    private var dragBitmap: Bitmap? = null
    private var dragSilhouetteBitmap: Bitmap? = null
    private val rootWindowLoc = IntArray(2)

    private val dropCommitHelper = DragDropCommitHelper(
        rootOverlay = rootOverlay,
        dragGhost = dragGhost,
        topDropBar = topDropBar,
        autoScrollHelper = autoScrollHelper,
        mainHandler = mainHandler,
        pageProvider = pageProvider,
        dockView = dockView,
        onCommitMove = onCommitMove,
        onCommitGroup = onCommitGroup,
        onCommitDropToDock = onCommitDropToDock,
        onCommitDockToHome = onCommitDockToHome,
        onCommitFolderToHome = onCommitFolderToHome,
        onCommitDrawerToHome = onCommitDrawerToHome,
        isStillDragging = { isDragging },
        cancelLiftAnim = { liftAnim?.cancel(); liftAnim = null },
        clearEdgeDirection = { edgeDirection = 0 },
        clearVisuals = { notifyEnd -> clearVisuals(notifyEnd) },
        notifyDragEnded = { onDragStateChanged?.invoke(false, false) },
        onSettlingChanged = { isSettlingDrop = it },
        onFallbackScheduled = { dropSettleFallback = it }
    )

    private val edgeFlipRunnable = Runnable { performEdgePageFlip() }
    private val idleSettleRunnable = Runnable {
        if (isDragging && !isSettlingDrop && edgeDirection == 0) {
            smoothedSpeedDpPerSec = 0f
            SpringPhysics.animate(dragGhost, DynamicAnimation.ROTATION, 0f, stiffness = SpringForce.STIFFNESS_MEDIUM)
            dispatchHoverPreview(lastRootX, lastRootY, speedDpPerSec = 0f)
        }
    }

    init {
        rootOverlay.dragController = this
        rootOverlay.addView(
            topDropBar,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.WRAP_CONTENT,
                Gravity.TOP or Gravity.CENTER_HORIZONTAL
            )
        )
        leftEdgeHint.apply {
            setLabel("◀\nScreen")
            visibility = FrameLayout.GONE
            elevation = context.dp(18).toFloat()
        }
        rightEdgeHint.apply {
            setLabel("▶\nScreen")
            visibility = FrameLayout.GONE
            elevation = context.dp(18).toFloat()
        }
        rootOverlay.addView(
            leftEdgeHint,
            FrameLayout.LayoutParams(context.dp(46), context.dp(164), Gravity.START or Gravity.CENTER_VERTICAL)
        )
        rootOverlay.addView(
            rightEdgeHint,
            FrameLayout.LayoutParams(context.dp(46), context.dp(164), Gravity.END or Gravity.CENTER_VERTICAL)
        )
        dragGhost.apply {
            visibility = FrameLayout.GONE
            elevation = context.dp(26).toFloat()
            scaleX = 1.1f
            scaleY = 1.1f
            alpha = 0.94f
        }
        rootOverlay.addView(
            dragGhost,
            FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT
            )
        )
        applyPalette(palette)
    }

    fun applyTopInset(topInsetPx: Int) {
        topDropBar.applyTopInset(topInsetPx)
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        topDropBar.applyPalette(palette)
        leftEdgeHint.applyPalette(palette)
        rightEdgeHint.applyPalette(palette)
    }

    fun beginDrag(
        sourcePageIndex: Int,
        item: WorkspaceItem,
        tile: IconTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float
    ): Boolean {
        val snapshot = tile.exportDragBitmap() ?: return false
        return startInternalDrag(
            origin = DragOrigin.HOME_PAGE, pageIndex = sourcePageIndex, folderId = null,
            appKey = (item as? WorkspaceItem.App)?.key, itemId = item.id, batchIds = emptyList(),
            widgetId = null, widgetColSpan = 1, widgetRowSpan = 1, newWidgetProvider = null,
            snapshot = snapshot, ghostWidth = tile.width, ghostHeight = tile.height,
            touchWindowX = touchWindowX, touchWindowY = touchWindowY,
            tileOffsetX = tileOffsetX, tileOffsetY = tileOffsetY,
            allowMerge = item !is WorkspaceItem.Shortcut && !(item is WorkspaceItem.Folder && item.isLargeFolder),
            allowsDock = !(item is WorkspaceItem.Folder && item.isLargeFolder), sourceView = tile
        )
    }

    fun beginLargeFolderDrag(
        sourcePageIndex: Int,
        folder: WorkspaceItem.Folder,
        folderView: LargeFolderTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        offsetX: Float,
        offsetY: Float
    ): Boolean {
        val snapshot = folderView.exportDragBitmap() ?: return false
        return startInternalDrag(
            origin = DragOrigin.HOME_PAGE, pageIndex = sourcePageIndex, folderId = null,
            appKey = null, itemId = folder.id, batchIds = emptyList(),
            widgetId = null, widgetColSpan = 2, widgetRowSpan = 2, newWidgetProvider = null,
            snapshot = snapshot, ghostWidth = folderView.width, ghostHeight = folderView.height,
            touchWindowX = touchWindowX, touchWindowY = touchWindowY,
            tileOffsetX = offsetX, tileOffsetY = offsetY,
            allowMerge = false, allowsDock = false, sourceView = folderView
        )
    }

    fun beginDockDrag(
        currentPageIndex: Int,
        item: WorkspaceItem,
        tile: IconTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float
    ): Boolean {
        val snapshot = tile.exportDragBitmap() ?: return false
        return startInternalDrag(
            origin = DragOrigin.DOCK, pageIndex = currentPageIndex, folderId = null,
            appKey = (item as? WorkspaceItem.App)?.key, itemId = item.id, batchIds = emptyList(),
            widgetId = null, widgetColSpan = 1, widgetRowSpan = 1, newWidgetProvider = null,
            snapshot = snapshot, ghostWidth = tile.width, ghostHeight = tile.height,
            touchWindowX = touchWindowX, touchWindowY = touchWindowY,
            tileOffsetX = tileOffsetX, tileOffsetY = tileOffsetY,
            allowMerge = item !is WorkspaceItem.Shortcut, allowsDock = true, sourceView = tile
        )
    }

    fun beginFolderDrag(
        folderId: String,
        appKey: AppKey,
        currentPageIndex: Int,
        tile: IconTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float
    ): Boolean {
        val snapshot = tile.exportDragBitmap() ?: return false
        return startInternalDrag(
            origin = DragOrigin.FOLDER, pageIndex = currentPageIndex, folderId = folderId,
            appKey = appKey, itemId = "folder_extract_${appKey.storageKey}", batchIds = emptyList(),
            widgetId = null, widgetColSpan = 1, widgetRowSpan = 1, newWidgetProvider = null,
            snapshot = snapshot, ghostWidth = tile.width, ghostHeight = tile.height,
            touchWindowX = touchWindowX, touchWindowY = touchWindowY,
            tileOffsetX = tileOffsetX, tileOffsetY = tileOffsetY,
            allowMerge = true, allowsDock = true, sourceView = tile
        )
    }

    fun beginDrawerDrag(
        appKey: AppKey,
        currentPageIndex: Int,
        tile: IconTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float
    ): Boolean {
        val snapshot = tile.exportDragBitmap() ?: return false
        return startInternalDrag(
            origin = DragOrigin.DRAWER, pageIndex = currentPageIndex, folderId = null,
            appKey = appKey, itemId = "drawer_drag_${appKey.storageKey}", batchIds = emptyList(),
            widgetId = null, widgetColSpan = 1, widgetRowSpan = 1, newWidgetProvider = null,
            snapshot = snapshot, ghostWidth = tile.width, ghostHeight = tile.height,
            touchWindowX = touchWindowX, touchWindowY = touchWindowY,
            tileOffsetX = tileOffsetX, tileOffsetY = tileOffsetY,
            allowMerge = true, allowsDock = true, sourceView = tile
        )
    }

    fun beginBatchDrag(
        sourcePageIndex: Int,
        itemIds: List<String>,
        leadTile: IconTileView,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float
    ): Boolean {
        if (itemIds.isEmpty()) return false
        val baseBmp = leadTile.exportDragBitmap() ?: return false
        val stackBmp = DragOverlayBitmaps.buildBatchStackBitmap(context, palette, baseBmp, itemIds.size)
        if (stackBmp !== baseBmp) baseBmp.recycle()
        return startInternalDrag(
            origin = DragOrigin.BATCH, pageIndex = sourcePageIndex, folderId = null,
            appKey = null, itemId = itemIds.first(), batchIds = itemIds,
            widgetId = null, widgetColSpan = 1, widgetRowSpan = 1, newWidgetProvider = null,
            snapshot = stackBmp, ghostWidth = stackBmp.width, ghostHeight = stackBmp.height,
            touchWindowX = touchWindowX, touchWindowY = touchWindowY,
            tileOffsetX = tileOffsetX + context.dp(10), tileOffsetY = tileOffsetY + context.dp(10),
            allowMerge = true, allowsDock = false, sourceView = leadTile
        )
    }

    fun beginWidgetDrag(
        sourcePageIndex: Int,
        widget: HomeWidgetItem,
        widgetView: WidgetStackView,
        touchWindowX: Float,
        touchWindowY: Float,
        offsetX: Float,
        offsetY: Float
    ): Boolean {
        val snapshot = widgetView.exportLiveSnapshot() ?: return false
        return startInternalDrag(
            origin = DragOrigin.WIDGET, pageIndex = sourcePageIndex, folderId = null,
            appKey = null, itemId = widget.id, batchIds = emptyList(),
            widgetId = widget.id, widgetColSpan = widget.colSpan, widgetRowSpan = widget.rowSpan,
            newWidgetProvider = null, snapshot = snapshot, ghostWidth = widgetView.width,
            ghostHeight = widgetView.height, touchWindowX = touchWindowX, touchWindowY = touchWindowY,
            tileOffsetX = offsetX, tileOffsetY = offsetY,
            allowMerge = false, allowsDock = false, sourceView = widgetView
        )
    }

    fun beginNewWidgetDrag(
        providerInfo: AppWidgetProviderInfo,
        previewBitmap: Bitmap?,
        colSpan: Int,
        rowSpan: Int,
        currentPageIndex: Int,
        touchWindowX: Float,
        touchWindowY: Float
    ): Boolean {
        val ghostW = context.dp((colSpan.coerceIn(1, 4) * 78).coerceIn(112, 280))
        val ghostH = context.dp((rowSpan.coerceIn(1, 4) * 72).coerceIn(96, 260))
        val snapshot = DragOverlayBitmaps.buildNewWidgetGhostBitmap(
            context, palette, previewBitmap, ghostW, ghostH, colSpan, rowSpan
        )
        return startInternalDrag(
            origin = DragOrigin.NEW_WIDGET, pageIndex = currentPageIndex, folderId = null,
            appKey = null, itemId = "new_widget_${SystemClock.uptimeMillis()}", batchIds = emptyList(),
            widgetId = null, widgetColSpan = colSpan, widgetRowSpan = rowSpan,
            newWidgetProvider = providerInfo, snapshot = snapshot, ghostWidth = ghostW, ghostHeight = ghostH,
            touchWindowX = touchWindowX, touchWindowY = touchWindowY,
            tileOffsetX = ghostW * 0.5f, tileOffsetY = ghostH * 0.5f,
            allowMerge = false, allowsDock = false, sourceView = null
        )
    }

    private fun startInternalDrag(
        origin: DragOrigin,
        pageIndex: Int,
        folderId: String?,
        appKey: AppKey?,
        itemId: String,
        batchIds: List<String>,
        widgetId: String?,
        widgetColSpan: Int,
        widgetRowSpan: Int,
        newWidgetProvider: AppWidgetProviderInfo?,
        snapshot: Bitmap,
        ghostWidth: Int,
        ghostHeight: Int,
        touchWindowX: Float,
        touchWindowY: Float,
        tileOffsetX: Float,
        tileOffsetY: Float,
        allowMerge: Boolean,
        allowsDock: Boolean,
        sourceView: android.view.View?
    ): Boolean {
        if (isDragging || isSettlingDrop) {
            snapshot.recycle()
            return false
        }
        isDragging = true
        isSettlingDrop = false
        rootOverlay.requestDisallowInterceptTouchEvent(false)
        dragOrigin = origin
        sourcePageIdx = pageIndex
        activePageIdx = pageIndex
        sourceItemId = itemId
        sourceBatchItemIds = batchIds
        sourceWidgetId = widgetId
        draggingWidgetColSpan = widgetColSpan
        draggingWidgetRowSpan = widgetRowSpan
        pendingNewWidgetProvider = newWidgetProvider
        sourceFolderId = folderId
        sourceAppKey = appKey
        allowMergeForDrag = allowMerge
        allowsDockForDrag = allowsDock
        hoveringDock = false
        hoveredTopAction = null
        dockDropIndex = 0
        touchOffsetX = tileOffsetX
        touchOffsetY = tileOffsetY
        edgeDirection = 0
        nextFlipAllowedAtMs = 0L

        rootOverlay.getLocationInWindow(rootWindowLoc)
        lastRootX = touchWindowX - rootWindowLoc[0]
        lastRootY = touchWindowY - rootWindowLoc[1]
        prevMoveX = lastRootX
        prevMoveY = lastRootY
        prevMoveTimeMs = SystemClock.uptimeMillis()
        smoothedSpeedDpPerSec = 0f
        liftOffsetY = 0f

        recycleDragBitmaps()
        dragBitmap = snapshot
        dragSilhouetteBitmap = if (!isMultiCellDrag && sourceView is IconTileView) {
            sourceView.exportIconOnlyBitmap() ?: snapshot
        } else snapshot
        dragGhost.setImageBitmap(snapshot)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.ROTATION)
        dragGhost.rotation = 0f
        dragGhost.layoutParams = (dragGhost.layoutParams as FrameLayout.LayoutParams).apply {
            width = ghostWidth.coerceAtLeast(context.dp(56))
            height = ghostHeight.coerceAtLeast(context.dp(56))
        }
        val liftScale = if (isMultiCellDrag) 0.94f else 1.12f
        dragGhost.scaleX = 1f
        dragGhost.scaleY = 1f
        dragGhost.alpha = 0.96f
        dragGhost.translationX = lastRootX - touchOffsetX
        dragGhost.translationY = lastRootY - touchOffsetY
        dragGhost.visibility = FrameLayout.VISIBLE

        SpringPhysics.animate(dragGhost, DynamicAnimation.SCALE_X, liftScale, SpringForce.DAMPING_RATIO_NO_BOUNCY, SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(dragGhost, DynamicAnimation.SCALE_Y, liftScale, SpringForce.DAMPING_RATIO_NO_BOUNCY, SpringForce.STIFFNESS_MEDIUM)
        liftAnim?.cancel()
        val liftTargetPx = if (isMultiCellDrag) -context.dp(8).toFloat() else -context.dp(14).toFloat()
        liftAnim = SpringPhysics.animateFloat(
            start = 0f,
            target = liftTargetPx,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { offset ->
                liftOffsetY = offset
                if (isDragging && !isSettlingDrop) {
                    dragGhost.translationY = lastRootY - touchOffsetY + liftOffsetY
                }
            }
        )

        homePager.isUserInputEnabled = false
        sourceView?.parent?.requestDisallowInterceptTouchEvent(false)
        rootOverlay.requestDisallowInterceptTouchEvent(false)

        val srcPageView = pageProvider(pageIndex)
        srcPageView?.setExternalDragSilhouette(dragSilhouetteBitmap, isMultiCellDrag)
        when (origin) {
            DragOrigin.HOME_PAGE -> srcPageView?.setExternalDragSourceHidden(itemId, true)
            DragOrigin.BATCH -> batchIds.forEach { srcPageView?.setExternalDragSourceHidden(it, true) }
            DragOrigin.DOCK -> dockView?.setDragSourceHidden(itemId, true)
            DragOrigin.WIDGET -> widgetId?.let { srcPageView?.setWidgetDragSourceHidden(it, true) }
            else -> Unit
        }

        val showRemove = origin != DragOrigin.DRAWER && origin != DragOrigin.NEW_WIDGET
        val isAppDrag = appKey != null && origin != DragOrigin.BATCH && origin != DragOrigin.WIDGET && origin != DragOrigin.NEW_WIDGET
        topDropBar.show(
            showRemove = showRemove,
            showAppInfo = isAppDrag,
            showUninstall = isAppDrag,
            removeLabel = if (origin == DragOrigin.BATCH) "Remove (${batchIds.size})" else "Remove"
        )
        topDropBar.bringToFront()
        dragGhost.bringToFront()

        onDragStateChanged?.invoke(true, allowsDockForDrag)
        OrbitUi.haptic(rootOverlay, HapticFeedbackConstants.LONG_PRESS)
        dispatchHoverPreview(lastRootX, lastRootY, speedDpPerSec = 0f)
        return true
    }

    fun setMergeVisualPreview(active: Boolean) {
        if (!isDragging || isSettlingDrop) return
        val targetScale = if (active) 0.86f else 1.12f
        SpringPhysics.animate(dragGhost, DynamicAnimation.SCALE_X, targetScale, SpringForce.DAMPING_RATIO_NO_BOUNCY, SpringForce.STIFFNESS_MEDIUM)
        SpringPhysics.animate(dragGhost, DynamicAnimation.SCALE_Y, targetScale, SpringForce.DAMPING_RATIO_NO_BOUNCY, SpringForce.STIFFNESS_MEDIUM)
    }

    fun onPagerSettled() {
        if (isDragging && !isSettlingDrop && edgeDirection == 0) {
            dispatchHoverPreview(lastRootX, lastRootY, speedDpPerSec = 0f)
        }
    }

    fun onInterceptTouchEvent(ev: MotionEvent): Boolean {
        if (!isDragging) return false
        if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
            onTouchEvent(ev)
        }
        return true
    }

    fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isDragging) return false
        if (isSettlingDrop) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE -> handleMove(event.x, event.y)
            MotionEvent.ACTION_UP -> handleDrop(event.x, event.y)
            MotionEvent.ACTION_CANCEL -> cancelDrag()
        }
        return true
    }

    private fun handleMove(rootX: Float, rootY: Float) {
        val now = SystemClock.uptimeMillis()
        val dtMs = (now - prevMoveTimeMs).coerceAtLeast(1L)
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val dxPx = rootX - prevMoveX
        val distDp = hypot(dxPx, rootY - prevMoveY) / density
        smoothedSpeedDpPerSec = smoothedSpeedDpPerSec * 0.65f + ((distDp * 1000f) / dtMs) * 0.35f
        val targetTilt = HomeDragMath.computeVelocityTiltDeg(
            (dxPx / density) * 1000f / dtMs,
            maxTiltDeg = if (isMultiCellDrag) 2.2f else 4.2f
        )
        dragGhost.rotation = dragGhost.rotation * 0.72f + targetTilt * 0.28f

        prevMoveX = rootX
        prevMoveY = rootY
        prevMoveTimeMs = now
        lastRootX = rootX
        lastRootY = rootY
        dragGhost.translationX = rootX - touchOffsetX
        dragGhost.translationY = rootY - touchOffsetY + liftOffsetY

        mainHandler.removeCallbacks(idleSettleRunnable)
        updateEdgeZone(rootX)
        if (edgeDirection == 0) {
            dispatchHoverPreview(rootX, rootY, speedDpPerSec = smoothedSpeedDpPerSec)
            if (smoothedSpeedDpPerSec > 160f) {
                mainHandler.postDelayed(idleSettleRunnable, HomeDragMath.IDLE_SETTLE_MS)
            }
        }
    }

    private fun dispatchHoverPreview(rootX: Float, rootY: Float, speedDpPerSec: Float = 0f, isFinalDrop: Boolean = false) {
        rootOverlay.getLocationInWindow(rootWindowLoc)
        val topAction = topDropBar.updateHover(rootWindowLoc[0] + rootX, rootWindowLoc[1] + rootY)
        if (topAction != null) {
            if (hoveredTopAction == null) {
                pageProvider(activePageIdx)?.hideExternalDragPreview()
                if (hoveringDock) {
                    hoveringDock = false
                    dockView?.setDropHighlight(false)
                }
            }
            hoveredTopAction = topAction
            val shrinkScale = if (isMultiCellDrag) 0.78f else 0.90f
            SpringPhysics.animate(dragGhost, DynamicAnimation.SCALE_X, shrinkScale, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(dragGhost, DynamicAnimation.SCALE_Y, shrinkScale, stiffness = SpringForce.STIFFNESS_MEDIUM)
            return
        } else if (hoveredTopAction != null) {
            hoveredTopAction = null
            val baseScale = if (isMultiCellDrag) 0.94f else 1.12f
            SpringPhysics.animate(dragGhost, DynamicAnimation.SCALE_X, baseScale, stiffness = SpringForce.STIFFNESS_MEDIUM)
            SpringPhysics.animate(dragGhost, DynamicAnimation.SCALE_Y, baseScale, stiffness = SpringForce.STIFFNESS_MEDIUM)
        }

        val ghostW = if (dragGhost.width > 0) dragGhost.width.toFloat() else context.dp(72).toFloat()
        val ghostH = if (dragGhost.height > 0) dragGhost.height.toFloat() else context.dp(84).toFloat()
        val probeWindowX = rootWindowLoc[0] + (rootX - touchOffsetX) + ghostW * 0.5f
        val probeWindowY = rootWindowLoc[1] + (rootY - touchOffsetY + liftOffsetY) + ghostH * 0.5f

        if (dragOrigin == DragOrigin.WIDGET || dragOrigin == DragOrigin.NEW_WIDGET) {
            pageProvider(activePageIdx)?.updateExternalWidgetDrag(
                probeWindowX, probeWindowY, draggingWidgetColSpan, draggingWidgetRowSpan, sourceWidgetId
            )
            return
        }
        if (dragOrigin == DragOrigin.HOME_PAGE && draggingWidgetColSpan >= 2 && draggingWidgetRowSpan >= 2) {
            pageProvider(activePageIdx)?.updateExternalWidgetDrag(
                probeWindowX, probeWindowY, draggingWidgetColSpan, draggingWidgetRowSpan,
                sourceWidgetId = null, allowStacking = false,
                statusText = "Release to place ${draggingWidgetColSpan}×${draggingWidgetRowSpan} folder",
                excludeFolderId = sourceItemId
            )
            return
        }

        val dv = dockView
        if (allowsDockForDrag && dv != null && onCommitDropToDock != null && dv.isWindowPointInDock(probeWindowX, probeWindowY)) {
            if (!hoveringDock) {
                hoveringDock = true
                pageProvider(activePageIdx)?.hideExternalDragPreview()
                dv.setDropHighlight(true)
                OrbitUi.haptic(rootOverlay, HapticFeedbackConstants.CLOCK_TICK)
            }
            dockDropIndex = dv.findDropInsertIndex(probeWindowX)
            pageProvider(activePageIdx)?.setDragStatusText("Release to pin to Dock")
            return
        }
        if (hoveringDock) {
            hoveringDock = false
            dv?.setDropHighlight(false)
        }

        pageProvider(activePageIdx)?.updateExternalDrag(
            probeWindowX = probeWindowX,
            probeWindowY = probeWindowY,
            isSamePage = ((dragOrigin == DragOrigin.HOME_PAGE || dragOrigin == DragOrigin.BATCH) && activePageIdx == sourcePageIdx),
            sourceItemId = sourceItemId,
            pointerSpeedDpPerSec = speedDpPerSec,
            isFinalDrop = isFinalDrop,
            allowMerge = allowMergeForDrag
        )
    }

    private fun updateEdgeZone(rootX: Float) {
        val w = rootOverlay.width
        if (!isDragging || w <= 0) return
        val edgePx = context.dp(38).toFloat()
        val currentPages = pageCountProvider()
        val nextDir = when {
            rootX < edgePx && activePageIdx > 0 -> -1
            rootX > w - edgePx && (activePageIdx < currentPages - 1 || currentPages < OrbitLayout.MAX_HOME_PAGES) -> +1
            else -> 0
        }
        if (nextDir == edgeDirection) return
        mainHandler.removeCallbacks(edgeFlipRunnable)
        edgeDirection = nextDir
        val pageView = pageProvider(activePageIdx)
        if (nextDir != 0) {
            pageView?.setDragStatusText(
                if (nextDir < 0) "Hold for Screen $activePageIdx…" else "Hold for Screen ${activePageIdx + 2}…"
            )
            val delay = (nextFlipAllowedAtMs - SystemClock.uptimeMillis()).coerceAtLeast(420L)
            val rightLabel = if (activePageIdx >= currentPages - 1) "+ New\nScreen" else "▶\nScreen"
            autoScrollHelper.showDirection(nextDir, rightLabel, delay)
            mainHandler.postDelayed(edgeFlipRunnable, delay)
        } else {
            autoScrollHelper.hideAll()
            pageView?.setDragStatusText(null)
        }
    }

    private fun performEdgePageFlip() {
        val dir = edgeDirection
        if (!isDragging || dir == 0) return
        val targetIdx = activePageIdx + dir
        if (targetIdx < 0 || targetIdx >= OrbitLayout.MAX_HOME_PAGES) return
        pageProvider(activePageIdx)?.clearExternalDragPreview()
        val createTrailing = targetIdx >= pageCountProvider()
        if (!onNavigateToPage(targetIdx, createTrailing)) return

        activePageIdx = targetIdx
        nextFlipAllowedAtMs = SystemClock.uptimeMillis() + 680L
        OrbitUi.haptic(rootOverlay, HapticFeedbackConstants.LONG_PRESS)
        mainHandler.post {
            if (!isDragging) return@post
            val nextPage = pageProvider(activePageIdx)
            nextPage?.setExternalDragSilhouette(dragSilhouetteBitmap, isMultiCellDrag)
            when (dragOrigin) {
                DragOrigin.HOME_PAGE -> nextPage?.setExternalDragSourceHidden(sourceItemId, activePageIdx == sourcePageIdx)
                DragOrigin.BATCH -> sourceBatchItemIds.forEach { nextPage?.setExternalDragSourceHidden(it, activePageIdx == sourcePageIdx) }
                DragOrigin.WIDGET -> sourceWidgetId?.let { nextPage?.setWidgetDragSourceHidden(it, activePageIdx == sourcePageIdx) }
                else -> Unit
            }
            val currentPages = pageCountProvider()
            val canContinue = (dir < 0 && activePageIdx > 0) ||
                (dir > 0 && (activePageIdx < currentPages - 1 || currentPages < OrbitLayout.MAX_HOME_PAGES))
            if (edgeDirection == dir && canContinue) {
                val rightLabel = if (activePageIdx >= currentPages - 1) "+ New\nScreen" else "▶\nScreen"
                nextPage?.setDragStatusText("Screen ${activePageIdx + 1} • Slide inward to place")
                autoScrollHelper.showDirection(dir, rightLabel, 680L)
                mainHandler.postDelayed(edgeFlipRunnable, 680L)
            } else {
                autoScrollHelper.hideAll()
                edgeDirection = 0
                dispatchHoverPreview(lastRootX, lastRootY)
            }
        }
    }

    private fun handleDrop(rootX: Float, rootY: Float) {
        if (isSettlingDrop) return
        mainHandler.removeCallbacks(edgeFlipRunnable)
        mainHandler.removeCallbacks(idleSettleRunnable)
        dispatchHoverPreview(rootX, rootY, speedDpPerSec = 0f, isFinalDrop = true)
        dropCommitHelper.resolveAndCommitDrop(
            snapshot = DragDropSnapshot(
                origin = dragOrigin, sourcePageIdx = sourcePageIdx, finalPageIdx = activePageIdx,
                movedId = sourceItemId, batchIds = sourceBatchItemIds, widgetId = sourceWidgetId,
                newWidgetProvider = pendingNewWidgetProvider, widgetColSpan = draggingWidgetColSpan,
                widgetRowSpan = draggingWidgetRowSpan, folderId = sourceFolderId, appKey = sourceAppKey,
                topAction = hoveredTopAction, hoveringDock = hoveringDock, allowsDock = allowsDockForDrag,
                dockDropIndex = dockDropIndex
            ),
            onDropRemove = onDropRemove, onDropAppInfo = onDropAppInfo, onDropUninstall = onDropUninstall,
            onCommitBatchMove = onCommitBatchMove, onCommitBatchGroup = onCommitBatchGroup,
            onCommitWidgetMove = onCommitWidgetMove, onCommitWidgetStack = onCommitWidgetStack,
            onCommitNewWidgetDrop = onCommitNewWidgetDrop
        )
    }

    fun cancelDrag() {
        if (!isDragging) return
        clearVisuals()
    }

    private fun clearVisuals(notifyDragEnd: Boolean = true): Boolean {
        mainHandler.removeCallbacks(edgeFlipRunnable)
        mainHandler.removeCallbacks(idleSettleRunnable)
        dropSettleFallback?.let { mainHandler.removeCallbacks(it) }
        dropSettleFallback = null
        liftAnim?.cancel()
        liftAnim = null
        liftOffsetY = 0f
        isSettlingDrop = false
        hoveringDock = false
        hoveredTopAction = null
        topDropBar.hide()
        dockView?.setDropHighlight(false)
        dockView?.setDragSourceHidden(sourceItemId, false)
        autoScrollHelper.hideAll()
        edgeDirection = 0

        pageProvider(sourcePageIdx)?.apply {
            setExternalDragSourceHidden(sourceItemId, false)
            sourceBatchItemIds.forEach { setExternalDragSourceHidden(it, false) }
            sourceWidgetId?.let { setWidgetDragSourceHidden(it, false) }
            clearExternalDragPreview()
        }
        if (activePageIdx != sourcePageIdx) pageProvider(activePageIdx)?.clearExternalDragPreview()

        SpringPhysics.cancel(dragGhost, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(dragGhost, DynamicAnimation.ROTATION)
        dragGhost.rotation = 0f
        dragGhost.visibility = FrameLayout.GONE
        dragGhost.setImageDrawable(null)
        recycleDragBitmaps()

        homePager.isUserInputEnabled = true
        val wasDragging = isDragging
        isDragging = false
        dragOrigin = DragOrigin.HOME_PAGE
        sourcePageIdx = -1
        activePageIdx = -1
        sourceItemId = ""
        sourceBatchItemIds = emptyList()
        sourceWidgetId = null
        pendingNewWidgetProvider = null
        sourceFolderId = null
        sourceAppKey = null
        allowsDockForDrag = true
        smoothedSpeedDpPerSec = 0f
        if (wasDragging && notifyDragEnd) onDragStateChanged?.invoke(false, false)
        return wasDragging
    }

    private fun recycleDragBitmaps() {
        val sil = dragSilhouetteBitmap
        val main = dragBitmap
        dragSilhouetteBitmap = null
        dragBitmap = null
        if (sil != null && sil !== main) sil.recycle()
        main?.recycle()
    }

    fun destroy() {
        mainHandler.removeCallbacks(edgeFlipRunnable)
        mainHandler.removeCallbacks(idleSettleRunnable)
        autoScrollHelper.cancelProgress()
        dropSettleFallback?.let { mainHandler.removeCallbacks(it) }
        dropSettleFallback = null
        liftAnim?.cancel()
        liftAnim = null
        recycleDragBitmaps()
    }
}
