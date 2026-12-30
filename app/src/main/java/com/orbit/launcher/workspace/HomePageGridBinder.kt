package com.orbit.launcher.workspace

import android.appwidget.AppWidgetManager
import android.content.Context
import android.view.View
import android.view.ViewGroup
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.PhoneMetricsEngine
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.WidgetStackConfig
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.ui.dp
import com.orbit.launcher.widgets.OrbitWidgetHost
import com.orbit.launcher.widgets.WidgetStackView
import kotlin.math.roundToInt

internal data class GridRenderOutput(
    val cols: Int,
    val rows: Int,
    val blockedSlots: Set<Int>,
    val items: List<WorkspaceItem>,
    val slots: List<Int>,
    val tiles: List<IconTileView>,
    val slotLookup: Map<Int, Int>,
    val signature: String
)

/**
 * Diff-aware renderer binding widgets, 2x2 large folders, and pooled [IconTileView]s
 * onto [HomeCellGrid] with zero layout thrash when only badges or stack indices update.
 */
internal class HomePageGridBinder(
    private val context: Context,
    private val unifiedGrid: HomeCellGrid,
    private val widgetViews: LinkedHashMap<String, WidgetStackView>,
    private val boundWidgetsById: HashMap<String, HomeWidgetItem>,
    private val largeFolderViews: LinkedHashMap<String, LargeFolderTileView>,
    private val tilePool: HashMap<String, IconTileView>,
    private val smartRotateAnimatedIds: HashSet<String>,
    private val externalHiddenItemIds: Set<String>,
    private val selectedBatchIds: Set<String>
) {
    fun render(
        page: HomePage,
        layout: OrbitLayout,
        catalog: AppCatalog,
        iconPipeline: IconPipeline,
        prefs: OrbitPrefs,
        badges: Map<String, Int>,
        palette: OrbitPalette,
        isPrimaryPage: Boolean,
        editMode: Boolean,
        inWidgetPlacement: Boolean,
        cellHeightPx: Int,
        containerWidthPx: Int,
        containerHeightPx: Int,
        lastTopInset: Int,
        lastBottomInset: Int,
        lastGridSignature: String?,
        renderedItems: List<WorkspaceItem>,
        renderedTiles: List<IconTileView>,
        widgetHost: OrbitWidgetHost?,
        appWidgetManager: AppWidgetManager?,
        smartFolderResolver: ((SmartFolderMode) -> SmartFolderResolution)?,
        onOpenWidgetMenu: (HomeWidgetItem) -> Unit,
        onCycleWidgetItem: (String, Int) -> Unit,
        onWidgetLongPressArmed: (HomeWidgetItem, WidgetStackView) -> Unit,
        onWidgetLongPressRelease: () -> Unit,
        onBeginWidgetDrag: (HomeWidgetItem, WidgetStackView, Float, Float, Float, Float) -> Boolean,
        onAppClick: (AppEntry, View) -> Unit,
        onAppLongPress: (AppEntry, WorkspaceItem, View) -> Unit,
        onAppSwipeUp: (AppEntry, View) -> Unit,
        onFolderClick: (WorkspaceItem.Folder, View) -> Unit,
        onFolderLongPress: (WorkspaceItem.Folder, View) -> Unit,
        onShortcutClick: (WorkspaceItem.Shortcut, View) -> Unit,
        onShortcutLongPress: (WorkspaceItem.Shortcut, View) -> Unit,
        onBeginLargeFolderDrag: (WorkspaceItem.Folder, LargeFolderTileView, Float, Float, Float, Float) -> Boolean,
        onRemoveItem: (WorkspaceItem) -> Unit,
        hasAnchoredPopupHandler: Boolean,
        onTileLongPressArmed: (Int, WorkspaceItem, AppEntry?, IconTileView?) -> Unit,
        onTileLongPressRelease: () -> Unit,
        onRestorePendingWidget: (HomeWidgetItem) -> Unit = {}
    ): GridRenderOutput? {
        val cols = prefs.gridColumns.coerceIn(3, 6)
        val rows = page.gridRows(isPrimaryPage, prefs.gridRows)
        val density = context.resources.displayMetrics.density.coerceAtLeast(1f)
        val viewWidthDp = containerWidthPx / density
        val viewHeightDp = containerHeightPx / density
        val metrics = PhoneMetricsEngine.compute(
            widthDp = viewWidthDp,
            heightDp = viewHeightDp,
            gridColumns = cols,
            gridRows = rows,
            navBarInsetDp = lastBottomInset / density,
            topCutoutDp = lastTopInset / density,
            showDockSearchPill = prefs.showDockSearchPill
        )
        val cellHDp = (cellHeightPx / density).toInt()
        val labelReserveDp = if (prefs.showHomeLabels) 34 else 14
        val adaptiveCapDp = metrics.iconSizeDp.roundToInt()
        val tileIconSizeDp = if (editMode && !inWidgetPlacement) {
            (cellHDp - labelReserveDp).coerceIn(36, minOf(54, adaptiveCapDp))
        } else if (prefs.showHomeLabels && cellHDp < 92) {
            (cellHDp - labelReserveDp).coerceIn(44, adaptiveCapDp)
        } else {
            adaptiveCapDp
        }
        val effectiveWidgets = page.effectiveWidgets(cols, rows)
        val widgetBlocked = page.allBlockedWidgetSlots(cols, rows)

        unifiedGrid.columns = cols
        unifiedGrid.rows = rows
        unifiedGrid.cellHeightPx = cellHeightPx
        unifiedGrid.iconSizePx = context.dp(tileIconSizeDp)
        unifiedGrid.widgetTopInsetPx = context.dp(metrics.widgetTopInsetDp.roundToInt())
        unifiedGrid.widgetMinHorizInsetPx = context.dp(metrics.widgetMinHorizInsetDp.roundToInt())

        val resolvedSlotsMap = page.resolveSlots(cols * rows, widgetBlocked, cols)
        val largeFolderBlocked = HashSet<Int>()
        val slotEntries = ArrayList<Triple<Int, WorkspaceItem, AppEntry?>>(resolvedSlotsMap.size)
        for ((slotIdx, item) in resolvedSlotsMap) {
            when (item) {
                is WorkspaceItem.App -> {
                    val entry = catalog.find(item.key) ?: continue
                    slotEntries += Triple(slotIdx, item, entry)
                }
                is WorkspaceItem.Folder -> {
                    if (item.isLargeFolder && (slotIdx / cols) + 1 < rows && (slotIdx % cols) + 1 < cols) {
                        largeFolderBlocked += item.occupiedSlots(cols, rows)
                    }
                    slotEntries += Triple(slotIdx, item, null)
                }
                is WorkspaceItem.Shortcut -> {
                    val parent = catalog.snapshot.value.apps.firstOrNull {
                        it.key.packageName == item.packageName && it.key.userSerial == item.userSerial
                    } ?: catalog.snapshot.value.apps.firstOrNull { it.key.packageName == item.packageName }
                    slotEntries += Triple(slotIdx, item, parent)
                }
            }
        }
        val blockedAll = widgetBlocked + largeFolderBlocked

        val smartResByFolderId = HashMap<String, SmartFolderResolution>()
        for ((_, item, _) in slotEntries) {
            if (item is WorkspaceItem.Folder && item.smartMode != null) {
                smartFolderResolver?.invoke(item.smartMode)?.let { smartResByFolderId[item.id] = it }
            }
        }

        val sig = buildSignature(cols, rows, cellHeightPx, tileIconSizeDp, editMode, isPrimaryPage, palette, prefs, layout, effectiveWidgets, slotEntries, smartResByFolderId)
        if (sig == lastGridSignature) {
            for (w in effectiveWidgets) {
                boundWidgetsById[w.id] = w
                if (w.widgetIds.isNotEmpty()) {
                    widgetViews[w.id]?.syncActiveIndexFromStore(w.activeIndex, smartRotateAnimatedIds.remove(w.id))
                }
            }
            if (!editMode) {
                for (i in renderedTiles.indices) {
                    val item = renderedItems.getOrNull(i) ?: continue
                    renderedTiles[i].updateBadgeCount(badgeCountFor(item, badges, smartResByFolderId), palette)
                }
                largeFolderViews.values.forEach { it.updateBadges(badges, palette) }
            }
            return null
        }

        val desiredChildren = LinkedHashMap<View, HomeCellGrid.CellLayoutParams>(effectiveWidgets.size + slotEntries.size)
        val activeWidgetKeys = effectiveWidgets.mapTo(HashSet()) { it.id }
        widgetViews.keys.retainAll(activeWidgetKeys)
        boundWidgetsById.keys.retainAll(activeWidgetKeys)
        val gridWidthForWidgets = unifiedGrid.width.takeIf { it > 0 }
            ?: (containerWidthPx - context.dp(32)).coerceAtLeast(context.dp(220))
        val colWForWidgets = (gridWidthForWidgets / cols.coerceAtLeast(1)).coerceAtLeast(1)
        val widgetIns = unifiedGrid.widgetInsets(colWForWidgets, cellHeightPx)
        val showWidgetLabels = prefs.showHomeLabels
        val widgetLabelBand = if (showWidgetLabels) unifiedGrid.widgetLabelBandPx(colWForWidgets, cellHeightPx) else 0
        val pendingProviderIndex = if (appWidgetManager != null &&
            effectiveWidgets.any { it.widgetIds.isEmpty() && it.pendingRestoreProviders.isNotEmpty() }
        ) {
            com.orbit.launcher.widgets.WidgetBackupRestorer.buildInstalledProviderIndex(context, appWidgetManager)
        } else {
            null
        }

        for (w in effectiveWidgets) {
            boundWidgetsById[w.id] = w
            val wv = widgetViews.getOrPut(w.id) {
                WidgetStackView(context).also { created ->
                    if (widgetHost != null && appWidgetManager != null) created.attach(widgetHost, appWidgetManager)
                    created.applyPalette(palette)
                }
            }
            val snappedH = (w.rowSpan * cellHeightPx - widgetIns.top - widgetIns.bottom).coerceAtLeast(context.dp(56))
            wv.setWidgetLabelConfig(showWidgetLabels, widgetLabelBand)
            wv.setSnappedHeightPx(snappedH)
            val wid = w.id
            if (w.widgetIds.isNotEmpty()) {
                wv.bindConfig(
                    WidgetStackConfig(w.widgetIds, w.activeIndex, (snappedH / density).roundToInt(), true, smartRotateEnabled = w.smartRotateEnabled),
                    animateChange = smartRotateAnimatedIds.remove(w.id)
                )
            } else if (w.pendingRestoreProviders.isNotEmpty()) {
                val first = w.pendingRestoreProviders.first()
                val extraCount = w.pendingRestoreProviders.size - 1
                val baseTitle = first.label.ifBlank { "Widget" }
                val title = if (extraCount > 0) "$baseTitle + $extraCount" else baseTitle
                val info = pendingProviderIndex?.let { idx ->
                    w.pendingRestoreProviders.firstNotNullOfOrNull { spec ->
                        com.orbit.launcher.widgets.WidgetBackupRestorer.findProviderInfo(idx, spec.providerComponent)
                    }
                }
                val (subtitle, isError) = when {
                    info == null -> "App not installed • Tap to replace" to true
                    com.orbit.launcher.widgets.WidgetBackupRestorer.needsMandatoryConfiguration(info) ->
                        "Tap to configure" to false
                    else -> "Tap to restore" to false
                }
                val pkg = first.packageName.ifBlank { first.providerComponent.substringBefore('/') }
                val iconDrawable = runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull()
                    ?: androidx.core.content.ContextCompat.getDrawable(context, com.orbit.launcher.R.drawable.ic_widgets)
                wv.bindPendingRestore(title = title, subtitle = subtitle, iconDrawable = iconDrawable, isErrorState = isError)
                wv.onRestorePendingWidget = { onRestorePendingWidget(boundWidgetsById[wid] ?: w) }
            } else {
                wv.bindConfig(
                    WidgetStackConfig(emptyList(), 0, (snappedH / density).roundToInt(), true, smartRotateEnabled = w.smartRotateEnabled),
                    animateChange = false
                )
            }
            wv.onOpenStackMenu = { onOpenWidgetMenu(boundWidgetsById[wid] ?: w) }
            wv.onCycleWidget = { nextIdx -> onCycleWidgetItem(wid, nextIdx) }
            wv.onWidgetLongPressArmed = { _, _ ->
                if (!inWidgetPlacement) onWidgetLongPressArmed(boundWidgetsById[wid] ?: w, wv)
            }
            wv.onWidgetLongPressRelease = onWidgetLongPressRelease
            wv.onWidgetDragAway = { rawX, rawY ->
                val loc = IntArray(2)
                wv.getLocationInWindow(loc)
                val offX = (rawX - loc[0]).coerceIn(0f, wv.width.toFloat())
                val offY = (rawY - loc[1]).coerceIn(0f, wv.height.toFloat())
                onBeginWidgetDrag(boundWidgetsById[wid] ?: w, wv, rawX, rawY, offX, offY)
            }
            wv.setEditBorderVisible(editMode, palette)
            desiredChildren[wv] = HomeCellGrid.CellLayoutParams(w.row, w.col, w.rowSpan, w.colSpan, true, showWidgetLabels)
        }

        val itemsOut = ArrayList<WorkspaceItem>(slotEntries.size)
        val slotsOut = ArrayList<Int>(slotEntries.size)
        val tilesOut = ArrayList<IconTileView>(slotEntries.size)
        val slotLookupMap = HashMap<Int, Int>(slotEntries.size)
        val activeTileIds = HashSet<String>(slotEntries.size * 2)
        val activeLargeFolderIds = HashSet<String>()

        for ((slotIdx, item, resolvedApp) in slotEntries) {
            val row = slotIdx / cols
            val col = slotIdx % cols
            if (row !in 0 until rows || col !in 0 until cols) continue

            if (item is WorkspaceItem.Folder && item.isLargeFolder && row + 1 < rows && col + 1 < cols) {
                activeLargeFolderIds += item.id
                val lfView = largeFolderViews.getOrPut(item.id) { LargeFolderTileView(context) }
                val smartRes = smartResByFolderId[item.id]
                lfView.bind(
                    item, catalog, iconPipeline, palette, prefs.showHomeLabels,
                    smartRes?.apps, smartRes?.emptyLabel, badges, prefs.focusMode, prefs.mindfulPackages
                )
                lfView.setEditMode(editMode)
                lfView.alpha = if (item.id in externalHiddenItemIds) 0f else 1f
                lfView.onDirectAppClick = onAppClick
                lfView.onOpenFolderClick = { anchor -> onFolderClick(item, anchor) }
                lfView.onFolderLongPressArmed = { _, _ -> onTileLongPressArmed(-1, item, null, null) }
                lfView.onFolderLongPressRelease = onTileLongPressRelease
                lfView.onFolderDragAway = { rawX, rawY, offX, offY -> onBeginLargeFolderDrag(item, lfView, rawX, rawY, offX, offY) }
                lfView.onRemoveClick = { onRemoveItem(item) }
                desiredChildren[lfView] = HomeCellGrid.CellLayoutParams(row, col, 2, 2, true)
                continue
            }

            val renderedIdx = tilesOut.size
            activeTileIds += item.id
            val tile = tilePool.getOrPut(item.id) { IconTileView(context) }
            tile.cancelPendingLongPress()
            SpringPhysics.resetTransforms(tile)
            tile.alpha = 1f
            tile.enableLongPressDrag = true
            tile.useAnchoredPopupOnArm = hasAnchoredPopupHandler
            tile.onLongPressArmed = { onTileLongPressArmed(renderedIdx, item, resolvedApp, tile) }
            tile.onLongPressRelease = onTileLongPressRelease
            when (item) {
                is WorkspaceItem.App -> {
                    val entry = resolvedApp ?: continue
                    tile.bindApp(entry, iconPipeline, palette, prefs, badges[entry.key.packageName] ?: 0, layout.hasPopupWidgetOrPending(entry.key.storageKey), prefs.showHomeLabels, tileIconSizeDp)
                    tile.onClick = { onAppClick(entry, tile) }
                    tile.onLongPress = { onAppLongPress(entry, item, tile) }
                    tile.onSwipeUp = { onAppSwipeUp(entry, tile) }
                }
                is WorkspaceItem.Folder -> {
                    val smartRes = smartResByFolderId[item.id]
                    tile.bindFolder(item, catalog, iconPipeline, palette, prefs, badgeCountFor(item, badges, smartResByFolderId), prefs.showHomeLabels, tileIconSizeDp, smartRes?.apps, smartRes?.emptyLabel)
                    if (item.isCoverFolder) {
                        tile.onClick = {
                            val first = smartRes?.apps?.firstOrNull() ?: item.apps.firstOrNull()?.let { catalog.find(it) }
                            if (first != null) onAppClick(first, tile) else onFolderClick(item, tile)
                        }
                        tile.onSwipeUp = { onFolderClick(item, tile) }
                    } else {
                        tile.onClick = { onFolderClick(item, tile) }
                        tile.onSwipeUp = null
                    }
                    tile.onLongPress = { onFolderLongPress(item, tile) }
                }
                is WorkspaceItem.Shortcut -> {
                    tile.bindShortcut(item, resolvedApp, iconPipeline, palette, prefs, badges[item.packageName] ?: 0, prefs.showHomeLabels, tileIconSizeDp)
                    tile.onClick = { onShortcutClick(item, tile) }
                    tile.onLongPress = { onShortcutLongPress(item, tile) }
                    tile.onSwipeUp = null
                }
            }
            tile.setEditMode(editMode, palette) { onRemoveItem(item) }
            tile.setBatchSelected(editMode && item.id in selectedBatchIds, palette)
            if (!editMode) tile.updateBadgeCount(badgeCountFor(item, badges, smartResByFolderId), palette)
            tile.alpha = expectedTileAlpha(item, resolvedApp, prefs)

            desiredChildren[tile] = HomeCellGrid.CellLayoutParams(row, col)
            itemsOut += item
            slotsOut += slotIdx
            tilesOut += tile
            slotLookupMap[slotIdx] = renderedIdx
        }

        for (i in unifiedGrid.childCount - 1 downTo 0) {
            val child = unifiedGrid.getChildAt(i)
            if (!desiredChildren.containsKey(child)) {
                unifiedGrid.removeViewAt(i)
            }
        }
        for ((view, lp) in desiredChildren) {
            if (view.parent !== unifiedGrid) {
                (view.parent as? ViewGroup)?.removeView(view)
                unifiedGrid.addView(view, lp)
            } else {
                val cur = view.layoutParams as? HomeCellGrid.CellLayoutParams
                if (cur == null ||
                    cur.row != lp.row ||
                    cur.col != lp.col ||
                    cur.rowSpan != lp.rowSpan ||
                    cur.colSpan != lp.colSpan ||
                    cur.isWidget != lp.isWidget ||
                    cur.reserveBottomLabelBand != lp.reserveBottomLabelBand
                ) {
                    view.layoutParams = lp
                }
            }
        }

        tilePool.keys.retainAll(activeTileIds)
        largeFolderViews.keys.retainAll(activeLargeFolderIds)
        unifiedGrid.requestLayout()
        return GridRenderOutput(cols, rows, blockedAll, itemsOut, slotsOut, tilesOut, slotLookupMap, sig)
    }

    fun expectedTileAlpha(item: WorkspaceItem, resolvedApp: AppEntry?, prefs: OrbitPrefs?): Float {
        if (item.id in externalHiddenItemIds) return 0f
        if (prefs != null) {
            when (item) {
                is WorkspaceItem.App -> if (resolvedApp != null && FocusModeFilter.shouldDimApp(resolvedApp.key.packageName, resolvedApp.profile == ProfileKind.WORK, prefs.focusMode, prefs.mindfulPackages)) return 0.52f
                is WorkspaceItem.Shortcut -> if (FocusModeFilter.shouldDimApp(item.packageName, resolvedApp?.profile == ProfileKind.WORK, prefs.focusMode, prefs.mindfulPackages)) return 0.52f
                is WorkspaceItem.Folder -> Unit
            }
        }
        return 1f
    }

    fun badgeCountFor(
        item: WorkspaceItem,
        badges: Map<String, Int>,
        smartResByFolderId: Map<String, SmartFolderResolution> = emptyMap()
    ): Int = when (item) {
        is WorkspaceItem.App -> badges[item.key.packageName] ?: 0
        is WorkspaceItem.Folder -> smartResByFolderId[item.id]?.badgeCount ?: item.apps.sumOf { badges[it.packageName] ?: 0 }
        is WorkspaceItem.Shortcut -> badges[item.packageName] ?: 0
    }

    private fun buildSignature(
        cols: Int, rows: Int, cellH: Int, tileIconSizeDp: Int, editMode: Boolean, isPrimaryPage: Boolean,
        palette: OrbitPalette, prefs: OrbitPrefs, layout: OrbitLayout, effectiveWidgets: List<HomeWidgetItem>,
        slotEntries: List<Triple<Int, WorkspaceItem, AppEntry?>>, smartResByFolderId: Map<String, SmartFolderResolution>
    ): String = buildString {
        append(cols).append('|').append(rows).append('|').append(cellH).append('|').append(tileIconSizeDp).append('|')
        append(editMode).append('|').append(isPrimaryPage).append('|').append(palette.paletteHash).append('|')
        append(palette.isDarkWallpaperText).append('|').append(prefs.focusMode.name).append('|').append(prefs.mindfulPackages.size).append('|')
        append(prefs.showHomeLabels).append('|').append(prefs.iconShape.name).append('|').append(prefs.themedIcons).append('|')
        append(prefs.autoMonochrome).append('|').append(prefs.blurEnabled).append('|').append(prefs.blurStyle.name).append('|')
        for (w in effectiveWidgets) {
            append("W:").append(w.id).append('@').append(w.col).append(',').append(w.row).append(',').append(w.colSpan).append('x').append(w.rowSpan).append(':').append(w.smartRotateEnabled).append(':')
            w.widgetIds.forEach { append(it).append(',') }
            if (w.pendingRestoreProviders.isNotEmpty()) {
                append("|P:")
                w.pendingRestoreProviders.forEach { append(it.providerComponent).append(',') }
            }
            append(';')
        }
        for ((slotIdx, item, _) in slotEntries) {
            append(slotIdx).append('@')
            when (item) {
                is WorkspaceItem.App -> append(item.id).append(':').append(item.key.storageKey).append(':').append(layout.hasPopupWidgetOrPending(item.key.storageKey)).append(';')
                is WorkspaceItem.Folder -> {
                    append(item.id).append(':').append(item.title).append(':').append(item.isCoverFolder).append(':').append(item.spanCols).append('x').append(item.spanRows).append(':').append(item.smartMode?.name.orEmpty()).append(':')
                    val smartRes = smartResByFolderId[item.id]
                    if (smartRes != null) { smartRes.apps.forEach { append(it.key.storageKey).append(',') }; append('|').append(smartRes.emptyLabel) }
                    else item.apps.forEach { append(it.storageKey).append(',') }
                    append(';')
                }
                is WorkspaceItem.Shortcut -> append("S:").append(item.id).append(':').append(item.packageName).append('/').append(item.shortcutId).append('@').append(item.userSerial).append(':').append(item.label).append(';')
            }
        }
    }
}
