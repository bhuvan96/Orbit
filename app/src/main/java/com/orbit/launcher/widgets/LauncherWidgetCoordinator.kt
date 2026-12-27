package com.orbit.launcher.widgets

import com.orbit.launcher.ui.dp
import android.app.Activity
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Rect
import android.graphics.Typeface
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.AppGraph
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.BackupPopupWidgetSpec
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.PopupWidgetBinding
import com.orbit.launcher.workspace.HomeCockpitView
import java.util.UUID
import kotlin.math.roundToInt

internal enum class WidgetTarget {
    STACK,
    FEED,
    POPUP_APP,
    RESTORE_ITEM,
    RESTORE_FEED,
    RESTORE_POPUP
}

/**
 * Pure JVM-testable cell span calculation for newly picked AppWidgets.
 */
internal object WidgetSpanMath {

    fun computeNaturalSpan(
        minWidthDp: Int,
        minHeightDp: Int,
        targetCellWidth: Int,
        targetCellHeight: Int,
        cols: Int,
        rows: Int
    ): Pair<Int, Int> {
        val rawC = if (targetCellWidth > 0) {
            targetCellWidth
        } else {
            ((minWidthDp + 30) / 70f).roundToInt()
        }
        val rawR = if (targetCellHeight > 0) {
            targetCellHeight
        } else {
            ((minHeightDp + 30) / 70f).roundToInt()
        }
        return rawC.coerceIn(1, cols.coerceAtLeast(1)) to
            rawR.coerceIn(1, (rows - 1).coerceAtLeast(1))
    }
}

/**
 * Coordinates AppWidget picking, binding, configuration, stacking, placement handoff,
 * popup-widget binding, feed-widget binding, pending backup restoration, and the Widget action sheet.
 */
internal class LauncherWidgetCoordinator(
    private val activity: Activity,
    private val graph: AppGraph,
    private val currentHomePageIndexProvider: () -> Int,
    private val launchBindIntent: (Intent) -> Unit,
    private val onNavigateToHomePage: (pageIndex: Int, afterScroll: () -> Unit) -> Unit,
    private val obtainHomePageView: (HomePage, Int) -> HomeCockpitView,
    private val openWidgetPicker: (
        filterPackage: String?,
        onBeginDragOut: ((AppWidgetProviderInfo, Bitmap?, Int, Int, Float, Float) -> Boolean)?,
        onPicked: (AppWidgetProviderInfo) -> Unit
    ) -> Unit,
    private val onBeginWidgetDragOut: ((AppWidgetProviderInfo, Bitmap?, Int, Int, Float, Float) -> Boolean)? = null,
    private val onWidgetDeletedPermanently: ((deletedWidgetId: Int) -> Unit)? = null,
    private val onManualCycleStack: ((widgetItemId: String, nextIndex: Int) -> Unit)? = null,
    private val onSmartRotateToggled: ((widgetItemId: String, enabled: Boolean) -> Unit)? = null,
    private val onStackWidgetAdded: ((widgetItemId: String) -> Unit)? = null,
    private val isEditModeActiveProvider: () -> Boolean = { false },
    private val onRestoreEditMode: ((pageIndex: Int) -> Unit)? = null,
    private val onPopupWidgetRestored: ((AppEntry, PopupWidgetBinding, Rect?) -> Unit)? = null
) {
    private var pendingWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var pendingWidgetProvider: AppWidgetProviderInfo? = null
    private var pendingWidgetTarget: WidgetTarget = WidgetTarget.STACK
    private var pendingWidgetPageIndex: Int = 0
    private var pendingWidgetPageId: String? = null
    private var pendingStackTargetWidgetId: String? = null
    private var pendingRestoreWidgetItemId: String? = null
    private var pendingRestoreProviderComponent: String? = null
    private var pendingRestorePopupSpec: BackupPopupWidgetSpec? = null
    private var pendingPopupOriginRect: Rect? = null
    private var pendingReplaceWidgetItemId: String? = null
    private var pendingPopupApp: AppEntry? = null
    private var pendingDropPosition: PendingDropPosition? = null
    private var pendingWidgetReturnToEditMode: Boolean = false

    private data class PendingDropPosition(
        val row: Int,
        val col: Int,
        val colSpan: Int,
        val rowSpan: Int
    )

    fun beginPickWidget(
        target: WidgetTarget,
        filterPackage: String? = null,
        pageIndex: Int = currentHomePageIndexProvider(),
        stackTargetWidgetId: String? = null,
        popupApp: AppEntry? = null
    ) {
        val dragOutCallback = if (target == WidgetTarget.STACK && stackTargetWidgetId == null) {
            onBeginWidgetDragOut
        } else {
            null
        }
        openWidgetPicker(filterPackage, dragOutCallback) { info ->
            allocateAndBind(
                info = info,
                target = target,
                pageIndex = pageIndex,
                stackTargetWidgetId = stackTargetWidgetId,
                dropPosition = null,
                popupApp = if (target == WidgetTarget.POPUP_APP) popupApp else null
            )
        }
    }

    fun bindInlineAppWidget(
        info: AppWidgetProviderInfo,
        pageIndex: Int = currentHomePageIndexProvider()
    ) {
        allocateAndBind(
            info = info,
            target = WidgetTarget.STACK,
            pageIndex = pageIndex,
            stackTargetWidgetId = null,
            dropPosition = null
        )
    }

    fun bindNewWidgetAtPosition(
        info: AppWidgetProviderInfo,
        targetPageIndex: Int,
        targetRow: Int,
        targetCol: Int,
        colSpan: Int,
        rowSpan: Int,
        stackTargetWidgetId: String?
    ) {
        allocateAndBind(
            info = info,
            target = WidgetTarget.STACK,
            pageIndex = targetPageIndex,
            stackTargetWidgetId = stackTargetWidgetId,
            dropPosition = if (stackTargetWidgetId == null) {
                PendingDropPosition(targetRow, targetCol, colSpan, rowSpan)
            } else {
                null
            }
        )
    }

    fun restorePendingWidgetItem(pageIndex: Int, widgetItem: HomeWidgetItem) {
        if (widgetItem.pendingRestoreProviders.isEmpty()) return
        val providerIndex = WidgetBackupRestorer.buildInstalledProviderIndex(activity, graph.widgetManager)
        var configFallback: Pair<com.orbit.launcher.core.WidgetProviderBackup, AppWidgetProviderInfo>? = null
        var selected: Pair<com.orbit.launcher.core.WidgetProviderBackup, AppWidgetProviderInfo>? = null
        for (spec in widgetItem.pendingRestoreProviders) {
            val info = WidgetBackupRestorer.findProviderInfo(providerIndex, spec.providerComponent) ?: continue
            if (!WidgetBackupRestorer.needsMandatoryConfiguration(info)) {
                selected = spec to info
                break
            } else if (configFallback == null) {
                configFallback = spec to info
            }
        }
        val chosen = selected ?: configFallback
        if (chosen == null) {
            val palette = OrbitTheme.resolve(activity)
            val title = widgetItem.pendingRestoreProviders.first().label.ifBlank { "Missing Widget" }
            OrbitUi.createBottomSheet(
                context = activity,
                palette = palette,
                title = title,
                subtitle = "Install the original app to restore this widget automatically, or choose a replacement."
            ) { sheet, col ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = activity,
                        palette = palette,
                        iconRes = R.drawable.ic_widgets,
                        title = "Choose Replacement Widget",
                        subtitle = "Places a new widget in this exact slot (${widgetItem.colSpan}×${widgetItem.rowSpan})",
                        pos = OrbitUi.SegmentPos.TOP,
                        tintPrimary = true
                    ) {
                        sheet.dismiss()
                        openWidgetPicker(null, null) { newInfo ->
                            allocateAndBind(
                                info = newInfo,
                                target = WidgetTarget.STACK,
                                pageIndex = pageIndex,
                                stackTargetWidgetId = null,
                                dropPosition = PendingDropPosition(
                                    widgetItem.row, widgetItem.col, widgetItem.colSpan, widgetItem.rowSpan
                                ),
                                replaceWidgetItemId = widgetItem.id
                            )
                        }
                    }
                )
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = activity,
                        palette = palette,
                        iconRes = R.drawable.ic_delete,
                        title = "Remove Placeholder",
                        pos = OrbitUi.SegmentPos.BOTTOM,
                        bottomMarginDp = 0
                    ) {
                        sheet.dismiss()
                        removeWidgetItem(pageIndex, widgetItem)
                    }
                )
            }.show()
            return
        }

        val (backupSpec, info) = chosen
        allocateAndBind(
            info = info,
            target = WidgetTarget.RESTORE_ITEM,
            pageIndex = pageIndex,
            stackTargetWidgetId = null,
            dropPosition = null,
            restoreWidgetItemId = widgetItem.id,
            restoreProviderComponent = backupSpec.providerComponent
        )
    }

    fun restorePendingFeedWidget() {
        val pending = graph.store.layout.value.pendingFeedWidget
        if (pending == null) {
            beginPickWidget(WidgetTarget.FEED)
            return
        }
        val providerIndex = WidgetBackupRestorer.buildInstalledProviderIndex(activity, graph.widgetManager)
        val info = WidgetBackupRestorer.findProviderInfo(providerIndex, pending.providerComponent)
        if (info == null) {
            Toast.makeText(
                activity,
                "${pending.label.ifBlank { "Widget" }} app is not installed — pick a replacement",
                Toast.LENGTH_SHORT
            ).show()
            beginPickWidget(WidgetTarget.FEED)
            return
        }
        allocateAndBind(
            info = info,
            target = WidgetTarget.RESTORE_FEED,
            pageIndex = 0,
            stackTargetWidgetId = null,
            dropPosition = null,
            restoreProviderComponent = pending.providerComponent
        )
    }

    fun restorePendingPopupWidget(
        entry: AppEntry,
        spec: BackupPopupWidgetSpec,
        anchorView: View? = null
    ) {
        val originRect = anchorView?.let { Rect().also { r -> it.getGlobalVisibleRect(r) } }
        val info = WidgetBackupRestorer.findProviderInfoForProfile(
            context = activity,
            widgetManager = graph.widgetManager,
            providerComponent = spec.providerComponent,
            preferredUserSerial = entry.key.userSerial
        )
        if (info == null) {
            val palette = OrbitTheme.resolve(activity)
            val title = spec.label.ifBlank { "${entry.label} Pop-up Widget" }
            OrbitUi.createBottomSheet(
                context = activity,
                palette = palette,
                title = title,
                subtitle = "The original widget isn't installed on this device. Choose a replacement pop-up widget or remove it."
            ) { sheet, col ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = activity,
                        palette = palette,
                        iconRes = R.drawable.ic_widgets,
                        title = "Choose Replacement Widget",
                        subtitle = "Bind a new swipe-up pop-up widget for ${entry.label}",
                        pos = OrbitUi.SegmentPos.TOP,
                        tintPrimary = true
                    ) {
                        sheet.dismiss()
                        beginPickWidget(
                            target = WidgetTarget.POPUP_APP,
                            filterPackage = entry.key.packageName,
                            popupApp = entry
                        )
                    }
                )
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = activity,
                        palette = palette,
                        iconRes = R.drawable.ic_delete,
                        title = "Remove Pop-up Widget",
                        pos = OrbitUi.SegmentPos.BOTTOM,
                        bottomMarginDp = 0
                    ) {
                        sheet.dismiss()
                        val staleId = graph.store.layout.value.popupWidgets[entry.key.storageKey]?.appWidgetId
                        if (staleId != null && staleId > 0) {
                            runCatching { graph.widgetHost.deleteAppWidgetId(staleId) }
                        }
                        graph.store.updateLayout { cur ->
                            cur.copy(
                                popupWidgets = cur.popupWidgets - entry.key.storageKey,
                                pendingPopupWidgets = cur.pendingPopupWidgets.filterNot {
                                    it.appStorageKey == entry.key.storageKey
                                }
                            )
                        }
                    }
                )
            }.show()
            return
        }
        allocateAndBind(
            info = info,
            target = WidgetTarget.RESTORE_POPUP,
            pageIndex = 0,
            stackTargetWidgetId = null,
            dropPosition = null,
            popupApp = entry,
            restoreProviderComponent = spec.providerComponent,
            restorePopupSpec = spec,
            popupOriginRect = originRect
        )
    }

    fun sweepSilentPendingRestores(alreadyRestoredCount: Int = 0) {
        val currentLayout = graph.store.layout.value
        if (!currentLayout.hasPendingRestorableWidgets()) {
            if (alreadyRestoredCount > 0) {
                val msg = if (alreadyRestoredCount == 1) "Restored 1 widget" else "Restored $alreadyRestoredCount widgets"
                Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
            }
            return
        }
        val report = WidgetBackupRestorer.attemptSilentRestore(
            context = activity,
            widgetManager = graph.widgetManager,
            widgetHost = graph.widgetHost,
            layout = currentLayout
        )
        if (report.restoredCount > 0) {
            graph.store.updateLayout { report.layout }
        }
        val totalRestored = alreadyRestoredCount + report.restoredCount
        if (totalRestored > 0) {
            val suffix = when {
                report.needsConfigCount > 0 -> " • ${report.needsConfigCount} need setup"
                report.missingAppCount > 0 -> " • ${report.missingAppCount} app missing"
                else -> ""
            }
            Toast.makeText(
                activity,
                "Restored $totalRestored ${if (totalRestored == 1) "widget" else "widgets"}$suffix",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun allocateAndBind(
        info: AppWidgetProviderInfo,
        target: WidgetTarget,
        pageIndex: Int,
        stackTargetWidgetId: String?,
        dropPosition: PendingDropPosition?,
        popupApp: AppEntry? = null,
        restoreWidgetItemId: String? = null,
        restoreProviderComponent: String? = null,
        replaceWidgetItemId: String? = null,
        restorePopupSpec: BackupPopupWidgetSpec? = null,
        popupOriginRect: Rect? = null
    ) {
        cleanupPendingWidget()

        val targetPageId = if (target == WidgetTarget.STACK || target == WidgetTarget.RESTORE_ITEM) {
            graph.store.layout.value.effectivePages().getOrNull(pageIndex)?.id
        } else {
            null
        }
        if (targetPageId != null) {
            graph.store.protectEmptyPage(targetPageId, OWNER_PENDING_WIDGET)
        }

        val widgetId = graph.widgetHost.allocateAppWidgetId()
        pendingWidgetId = widgetId
        pendingWidgetProvider = info
        pendingWidgetTarget = target
        pendingWidgetPageIndex = pageIndex
        pendingWidgetPageId = targetPageId
        pendingStackTargetWidgetId = stackTargetWidgetId
        pendingRestoreWidgetItemId = restoreWidgetItemId
        pendingRestoreProviderComponent = restoreProviderComponent
        pendingRestorePopupSpec = restorePopupSpec
        pendingPopupOriginRect = popupOriginRect
        pendingReplaceWidgetItemId = replaceWidgetItemId
        pendingPopupApp = popupApp
        pendingDropPosition = dropPosition
        pendingWidgetReturnToEditMode =
            (target == WidgetTarget.STACK || target == WidgetTarget.RESTORE_ITEM) && isEditModeActiveProvider()

        val bound = runCatching {
            graph.widgetManager.bindAppWidgetIdIfAllowed(widgetId, info.profile, info.provider, null)
        }.getOrDefault(false)

        if (bound) {
            maybeConfigureOrCommitWidget(widgetId, info)
        } else {
            val intent = Intent(AppWidgetManager.ACTION_APPWIDGET_BIND).apply {
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER, info.provider)
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_PROVIDER_PROFILE, info.profile)
            }
            launchBindIntent(intent)
        }
    }

    fun onBindResult(resultCode: Int) {
        val id = pendingWidgetId
        val info = pendingWidgetProvider
        val wasRestoreTarget = pendingWidgetTarget == WidgetTarget.RESTORE_ITEM ||
            pendingWidgetTarget == WidgetTarget.RESTORE_FEED ||
            pendingWidgetTarget == WidgetTarget.RESTORE_POPUP
        if (resultCode == Activity.RESULT_OK && id != AppWidgetManager.INVALID_APPWIDGET_ID && info != null) {
            maybeConfigureOrCommitWidget(id, info)
            if (!wasRestoreTarget && graph.store.layout.value.hasPendingRestorableWidgets()) {
                sweepSilentPendingRestores(alreadyRestoredCount = 0)
            }
        } else {
            cleanupPendingWidget()
        }
    }

    fun onConfigureResult(resultCode: Int) {
        val id = pendingWidgetId
        val info = pendingWidgetProvider
        if (resultCode == Activity.RESULT_OK && id != AppWidgetManager.INVALID_APPWIDGET_ID && info != null) {
            commitWidget(id, info)
        } else {
            cleanupPendingWidget()
        }
    }

    private fun maybeConfigureOrCommitWidget(widgetId: Int, info: AppWidgetProviderInfo) {
        val isRestoreTarget = pendingWidgetTarget == WidgetTarget.RESTORE_ITEM ||
            pendingWidgetTarget == WidgetTarget.RESTORE_FEED ||
            pendingWidgetTarget == WidgetTarget.RESTORE_POPUP
        val shouldConfigure = if (isRestoreTarget) {
            WidgetBackupRestorer.needsMandatoryConfiguration(info)
        } else {
            info.configure != null
        }
        if (shouldConfigure) {
            runCatching {
                graph.widgetHost.startAppWidgetConfigureActivityForResult(
                    activity,
                    widgetId,
                    0,
                    REQUEST_CONFIGURE_WIDGET,
                    null
                )
            }.onFailure { commitWidget(widgetId, info) }
        } else {
            commitWidget(widgetId, info)
        }
    }

    private fun commitWidget(widgetId: Int, info: AppWidgetProviderInfo) {
        val savedPageId = pendingWidgetPageId
        val wasEditMode = pendingWidgetReturnToEditMode
        val savedTarget = pendingWidgetTarget
        val restoreItemId = pendingRestoreWidgetItemId
        val restoreProviderComp = pendingRestoreProviderComponent ?: info.provider.flattenToString()
        val replaceItemId = pendingReplaceWidgetItemId
        var restoredPopupResult: Triple<AppEntry, PopupWidgetBinding, Rect?>? = null
        when (savedTarget) {
            WidgetTarget.STACK -> {
                val pIdx = pendingWidgetPageIndex
                val stackTargetId = pendingStackTargetWidgetId
                val explicitDrop = pendingDropPosition
                val prefs = graph.store.prefs.value
                val curLayout = graph.store.layout.value
                val pages = curLayout.effectivePages()
                val resolvedIdx = savedPageId?.let { id ->
                    pages.indexOfFirst { it.id == id }.takeIf { it >= 0 }
                } ?: if (pIdx in pages.indices) pIdx else 0
                val page = pages.getOrNull(resolvedIdx)
                if (page != null) {
                    val cols = prefs.gridColumns.coerceIn(3, 6)
                    val rows = page.gridRows(resolvedIdx == curLayout.primaryPageIndex(), prefs.gridRows)
                    if (stackTargetId != null) {
                        graph.store.updateLayout { layout ->
                            layout.withUpdatedPage(resolvedIdx) { p ->
                                p.addWidgetToExistingItem(stackTargetId, widgetId, cols, rows)
                            }
                        }
                        onStackWidgetAdded?.invoke(stackTargetId)
                        if (wasEditMode && !isEditModeActiveProvider()) {
                            onRestoreEditMode?.invoke(resolvedIdx)
                        }
                    } else if (explicitDrop != null) {
                        val cs = explicitDrop.colSpan.coerceIn(1, cols)
                        val rs = explicitDrop.rowSpan.coerceIn(1, rows)
                        val placed = HomeWidgetItem(
                            id = replaceItemId ?: "widget_${UUID.randomUUID()}",
                            widgetIds = listOf(widgetId),
                            activeIndex = 0,
                            col = explicitDrop.col.coerceIn(0, (cols - cs).coerceAtLeast(0)),
                            row = explicitDrop.row.coerceIn(0, (rows - rs).coerceAtLeast(0)),
                            colSpan = cs,
                            rowSpan = rs
                        )
                        graph.store.updateLayout { layout ->
                            layout.withUpdatedPage(resolvedIdx) { p ->
                                p.placeOrUpdateWidget(placed, cols, rows)
                            }.rebalanceOverflow(prefs.gridColumns, prefs.gridRows) {
                                "page_${UUID.randomUUID()}"
                            }
                        }
                        if (wasEditMode && !isEditModeActiveProvider()) {
                            onRestoreEditMode?.invoke(resolvedIdx)
                        }
                    } else {
                        val (colSpan, rowSpan) = computeNaturalWidgetSpan(info, cols, rows)
                        val (bestCol, bestRow) = page.findBestWidgetPlacement(colSpan, rowSpan, cols, rows)
                        val newWidget = HomeWidgetItem(
                            id = "widget_${UUID.randomUUID()}",
                            widgetIds = listOf(widgetId),
                            activeIndex = 0,
                            col = bestCol,
                            row = bestRow,
                            colSpan = colSpan,
                            rowSpan = rowSpan
                        )
                        val previewBmp = WidgetPickerSheet.renderPreviewBitmap(activity, info)
                        onNavigateToHomePage(resolvedIdx) {
                            val pageView = obtainHomePageView(page, resolvedIdx)
                            pageView.beginWidgetPlacement(
                                initialWidget = newWidget,
                                isNew = true,
                                returnToEditMode = wasEditMode || pageView.isEditMode(),
                                previewBitmap = previewBmp
                            )
                        }
                    }
                }
            }
            WidgetTarget.RESTORE_ITEM -> {
                val pIdx = pendingWidgetPageIndex
                val prefs = graph.store.prefs.value
                val curLayout = graph.store.layout.value
                val pages = curLayout.effectivePages()
                val resolvedIdx = savedPageId?.let { id ->
                    pages.indexOfFirst { it.id == id }.takeIf { it >= 0 }
                } ?: if (pIdx in pages.indices) pIdx else 0
                if (restoreItemId != null) {
                    graph.store.updateLayout { layout ->
                        layout.withUpdatedPage(resolvedIdx) { p ->
                            val rows = p.gridRows(resolvedIdx == layout.primaryPageIndex(), prefs.gridRows)
                            p.applyRestoredWidgetToItem(
                                widgetItemId = restoreItemId,
                                newAppWidgetId = widgetId,
                                restoredProviderComponent = restoreProviderComp,
                                cols = prefs.gridColumns.coerceIn(3, 6),
                                rows = rows
                            )
                        }
                    }
                    if (wasEditMode && !isEditModeActiveProvider()) {
                        onRestoreEditMode?.invoke(resolvedIdx)
                    }
                } else {
                    runCatching { graph.widgetHost.deleteAppWidgetId(widgetId) }
                }
            }
            WidgetTarget.RESTORE_FEED, WidgetTarget.FEED -> {
                val oldId = graph.store.layout.value.feedWidgetId
                if (oldId > 0) runCatching { graph.widgetHost.deleteAppWidgetId(oldId) }
                graph.store.updateLayout { it.copy(feedWidgetId = widgetId, pendingFeedWidget = null) }
            }
            WidgetTarget.POPUP_APP -> {
                val app = pendingPopupApp
                if (app == null) {
                    runCatching { graph.widgetHost.deleteAppWidgetId(widgetId) }
                } else {
                    val old = graph.store.layout.value.popupWidgets[app.key.storageKey]
                    if (old != null) runCatching { graph.widgetHost.deleteAppWidgetId(old.appWidgetId) }
                    val binding = PopupWidgetBinding(
                        appStorageKey = app.key.storageKey,
                        appWidgetId = widgetId,
                        providerComponent = info.provider.flattenToString()
                    )
                    graph.store.updateLayout { cur ->
                        cur.copy(
                            popupWidgets = cur.popupWidgets + (app.key.storageKey to binding),
                            pendingPopupWidgets = cur.pendingPopupWidgets.filterNot { it.appStorageKey == app.key.storageKey }
                        )
                    }
                    Toast.makeText(activity, "Swipe up on ${app.label} to open widget", Toast.LENGTH_SHORT).show()
                }
            }
            WidgetTarget.RESTORE_POPUP -> {
                val app = pendingPopupApp
                val spec = pendingRestorePopupSpec
                val originRect = pendingPopupOriginRect
                if (app == null) {
                    runCatching { graph.widgetHost.deleteAppWidgetId(widgetId) }
                } else {
                    val old = graph.store.layout.value.popupWidgets[app.key.storageKey]
                    if (old != null && old.appWidgetId > 0 && old.appWidgetId != widgetId) {
                        runCatching { graph.widgetHost.deleteAppWidgetId(old.appWidgetId) }
                    }
                    val binding = PopupWidgetBinding(
                        appStorageKey = app.key.storageKey,
                        appWidgetId = widgetId,
                        providerComponent = info.provider.flattenToString(),
                        heightDp = spec?.heightDp?.coerceIn(120, 420) ?: 220
                    )
                    graph.store.updateLayout { cur ->
                        cur.copy(
                            popupWidgets = cur.popupWidgets + (app.key.storageKey to binding),
                            pendingPopupWidgets = cur.pendingPopupWidgets.filterNot {
                                it.appStorageKey == app.key.storageKey
                            }
                        )
                    }
                    restoredPopupResult = Triple(app, binding, originRect)
                }
            }
        }
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        pendingWidgetProvider = null
        pendingWidgetPageId = null
        pendingStackTargetWidgetId = null
        pendingRestoreWidgetItemId = null
        pendingRestoreProviderComponent = null
        pendingRestorePopupSpec = null
        pendingPopupOriginRect = null
        pendingReplaceWidgetItemId = null
        pendingPopupApp = null
        pendingDropPosition = null
        pendingWidgetReturnToEditMode = false
        if (savedPageId != null) {
            graph.store.releaseProtectedEmptyPages(setOf(savedPageId), owner = OWNER_PENDING_WIDGET)
        }
        if (savedTarget == WidgetTarget.RESTORE_ITEM ||
            savedTarget == WidgetTarget.RESTORE_FEED ||
            savedTarget == WidgetTarget.RESTORE_POPUP
        ) {
            sweepSilentPendingRestores(alreadyRestoredCount = 1)
        }
        restoredPopupResult?.let { (app, binding, originRect) ->
            onPopupWidgetRestored?.invoke(app, binding, originRect)
        }
    }

    private fun computeNaturalWidgetSpan(
        info: AppWidgetProviderInfo,
        cols: Int,
        rows: Int
    ): Pair<Int, Int> {
        val targetW = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) info.targetCellWidth else 0
        val targetH = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) info.targetCellHeight else 0
        return WidgetSpanMath.computeNaturalSpan(
            minWidthDp = info.minWidth,
            minHeightDp = info.minHeight,
            targetCellWidth = targetW,
            targetCellHeight = targetH,
            cols = cols,
            rows = rows
        )
    }

    fun cleanupPendingWidget() {
        val savedPageId = pendingWidgetPageId
        if (pendingWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            runCatching { graph.widgetHost.deleteAppWidgetId(pendingWidgetId) }
        }
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        pendingWidgetProvider = null
        pendingWidgetPageId = null
        pendingStackTargetWidgetId = null
        pendingRestoreWidgetItemId = null
        pendingRestoreProviderComponent = null
        pendingRestorePopupSpec = null
        pendingPopupOriginRect = null
        pendingReplaceWidgetItemId = null
        pendingPopupApp = null
        pendingDropPosition = null
        pendingWidgetReturnToEditMode = false
        if (savedPageId != null) {
            graph.store.releaseProtectedEmptyPages(setOf(savedPageId), owner = OWNER_PENDING_WIDGET)
        }
    }

    fun removeWidgetItem(pageIndex: Int, widgetItem: HomeWidgetItem) {
        val prefs = graph.store.prefs.value
        var removedId: Int? = null
        graph.store.updateLayout { cur ->
            val isPrimary = pageIndex == cur.primaryPageIndex()
            cur.withUpdatedPage(pageIndex) { p ->
                val rows = p.gridRows(isPrimary, prefs.gridRows)
                val (nextPage, popped) = p.removeWidgetFromItem(
                    widgetItemId = widgetItem.id,
                    removeIndex = widgetItem.activeIndex,
                    cols = prefs.gridColumns.coerceIn(3, 6),
                    rows = rows
                )
                removedId = popped
                nextPage
            }
        }
        removedId?.let { deletedId ->
            runCatching { graph.widgetHost.deleteAppWidgetId(deletedId) }
            onWidgetDeletedPermanently?.invoke(deletedId)
        }
    }

    fun reconfigureWidget(widgetId: Int) {
        runCatching {
            graph.widgetHost.startAppWidgetConfigureActivityForResult(
                activity,
                widgetId,
                0,
                REQUEST_RECONFIGURE_WIDGET,
                null
            )
        }
    }

    fun activeWidgetMeta(widgetItem: HomeWidgetItem): Triple<Int?, String, Boolean> {
        val activeId = widgetItem.widgetIds.getOrNull(
            widgetItem.activeIndex.coerceIn(0, (widgetItem.widgetIds.size - 1).coerceAtLeast(0))
        )
        val activeInfo = activeId?.let { runCatching { graph.widgetManager.getAppWidgetInfo(it) }.getOrNull() }
        val title = activeInfo?.let { runCatching { it.loadLabel(activity.packageManager) }.getOrNull() }
            ?: widgetItem.pendingRestoreProviders.firstOrNull()?.label?.takeIf { it.isNotBlank() }
            ?: "Widget"
        val canConfigure = activeId != null && activeInfo?.configure != null
        return Triple(activeId, title, canConfigure)
    }

    fun showWidgetMenu(pageIndex: Int, widgetItem: HomeWidgetItem) {
        val palette = OrbitTheme.resolve(activity)
        val activeId = widgetItem.widgetIds.getOrNull(
            widgetItem.activeIndex.coerceIn(0, (widgetItem.widgetIds.size - 1).coerceAtLeast(0))
        )
        val activeInfo = activeId?.let { runCatching { graph.widgetManager.getAppWidgetInfo(it) }.getOrNull() }
        val widgetTitle = activeInfo?.let { runCatching { it.loadLabel(activity.packageManager) }.getOrNull() }
            ?: widgetItem.pendingRestoreProviders.firstOrNull()?.label?.takeIf { it.isNotBlank() }
            ?: "Widget"
        val pendingCount = widgetItem.pendingRestoreProviders.size

        OrbitUi.createBottomSheet(
            context = activity,
            palette = palette,
            title = widgetTitle,
            subtitle = "Screen ${pageIndex + 1} • ${widgetItem.colSpan}×${widgetItem.rowSpan}" +
                if (widgetItem.widgetIds.size > 1) " • Stack (${widgetItem.widgetIds.size})" else "" +
                if (pendingCount > 0) " • $pendingCount pending restore" else ""
        ) { sheet, col ->
            val quickBar = LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            fun quickBtn(iconRes: Int, label: String, accent: Boolean, isLast: Boolean, onClick: () -> Unit) {
                val btn = LinearLayout(activity).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    isClickable = true
                    isFocusable = true
                    setPadding(activity.dp(6), activity.dp(10), activity.dp(6), activity.dp(10))
                    background = OrbitUi.rippleCard(
                        fillColor = if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
                        radiusPx = activity.dp(18).toFloat(),
                        palette = palette
                    )
                    val ic = ImageView(activity).apply {
                        setImageDrawable(ContextCompat.getDrawable(activity, iconRes))
                        setColorFilter(if (accent) palette.onPrimaryContainer else palette.onSurface)
                    }
                    val tv = TextView(activity).apply {
                        text = label
                        textSize = 11.5f
                        maxLines = 1
                        gravity = Gravity.CENTER
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(if (accent) palette.onPrimaryContainer else palette.onSurface)
                        setPadding(0, activity.dp(4), 0, 0)
                    }
                    addView(ic, LinearLayout.LayoutParams(activity.dp(20), activity.dp(20)))
                    addView(tv)
                    setOnClickListener { onClick() }
                }
                quickBar.addView(
                    btn,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (!isLast) marginEnd = activity.dp(6)
                    }
                )
            }

            quickBtn(R.drawable.ic_reorder, "Move & Resize", accent = true, isLast = false) {
                sheet.dismiss()
                val page = graph.store.layout.value.effectivePages().getOrNull(pageIndex) ?: return@quickBtn
                obtainHomePageView(page, pageIndex).beginWidgetPlacement(widgetItem, isNew = false)
            }
            quickBtn(R.drawable.ic_add, "Stack +", accent = false, isLast = false) {
                sheet.dismiss()
                beginPickWidget(WidgetTarget.STACK, pageIndex = pageIndex, stackTargetWidgetId = widgetItem.id)
            }
            quickBtn(R.drawable.ic_delete, "Remove", accent = false, isLast = true) {
                sheet.dismiss()
                removeWidgetItem(pageIndex, widgetItem)
            }

            col.addView(
                quickBar,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )

            val extraRows = ArrayList<Pair<Triple<Int, String, String?>, () -> Unit>>()
            if (pendingCount > 0) {
                extraRows += Triple(
                    R.drawable.ic_widgets,
                    if (pendingCount == 1) "Restore Pending Widget" else "Restore Pending Widgets ($pendingCount)",
                    "Reconnect backed-up widget provider in this slot"
                ) to {
                    sheet.dismiss()
                    restorePendingWidgetItem(pageIndex, widgetItem)
                }
            }
            if (activeId != null && activeInfo?.configure != null) {
                extraRows += Triple(R.drawable.ic_tune, "Configure Widget", "Adjust widget settings") to {
                    sheet.dismiss()
                    runCatching {
                        graph.widgetHost.startAppWidgetConfigureActivityForResult(
                            activity,
                            activeId,
                            0,
                            REQUEST_RECONFIGURE_WIDGET,
                            null
                        )
                    }
                }
            }
            if (widgetItem.widgetIds.size > 1) {
                val smartOn = widgetItem.smartRotateEnabled
                extraRows += Triple(
                    R.drawable.ic_sparkle,
                    if (smartOn) "Smart Rotate: On" else "Smart Rotate: Off",
                    if (smartOn) {
                        "Auto-surfaces Calendar, Media & Weather by context"
                    } else {
                        "Manual swipe only • Tap to enable auto-rotation"
                    }
                ) to {
                    sheet.dismiss()
                    toggleWidgetSmartRotate(pageIndex, widgetItem)
                }

                val curIdx = widgetItem.activeIndex.coerceIn(0, widgetItem.widgetIds.lastIndex)
                extraRows += Triple(
                    R.drawable.ic_next,
                    "Next in Stack (${curIdx + 1}/${widgetItem.widgetIds.size})",
                    "Swipe widget up/down anytime to cycle"
                ) to {
                    sheet.dismiss()
                    cycleWidgetStackNext(pageIndex, widgetItem)
                }
            }

            extraRows.forEachIndexed { idx, (meta, action) ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = activity,
                        palette = palette,
                        iconRes = meta.first,
                        title = meta.second,
                        subtitle = meta.third,
                        pos = OrbitUi.SegmentPos.forIndex(idx, extraRows.size),
                        tintPrimary = false,
                        bottomMarginDp = if (idx < extraRows.lastIndex) 2 else 0,
                        onClick = action
                    ).also { view ->
                        if (idx == 0) {
                            (view.layoutParams as? LinearLayout.LayoutParams)?.topMargin = activity.dp(10)
                        }
                    }
                )
            }
        }.show()
    }

    fun toggleWidgetSmartRotate(pageIndex: Int, widgetItem: HomeWidgetItem) {
        if (widgetItem.widgetIds.size <= 1) return
        val nextEnabled = !widgetItem.smartRotateEnabled
        val prefs = graph.store.prefs.value
        graph.store.updateLayout { cur ->
            val isPrimary = pageIndex == cur.primaryPageIndex()
            cur.withUpdatedPage(pageIndex) { p ->
                val rows = p.gridRows(isPrimary, prefs.gridRows)
                p.setWidgetSmartRotate(widgetItem.id, nextEnabled, prefs.gridColumns.coerceIn(3, 6), rows)
            }
        }
        onSmartRotateToggled?.invoke(widgetItem.id, nextEnabled)
        Toast.makeText(
            activity,
            if (nextEnabled) "Smart Rotate enabled for stack" else "Smart Rotate paused for stack",
            Toast.LENGTH_SHORT
        ).show()
    }

    fun cycleWidgetStackNext(pageIndex: Int, widgetItem: HomeWidgetItem) {
        if (widgetItem.widgetIds.size <= 1) return
        val prefs = graph.store.prefs.value
        val curIdx = widgetItem.activeIndex.coerceIn(0, widgetItem.widgetIds.lastIndex)
        val next = (curIdx + 1) % widgetItem.widgetIds.size
        onManualCycleStack?.invoke(widgetItem.id, next)
        graph.store.updateLayout { cur ->
            val isPrimary = pageIndex == cur.primaryPageIndex()
            cur.withUpdatedPage(pageIndex) { p ->
                val rows = p.gridRows(isPrimary, prefs.gridRows)
                p.cycleWidgetInItem(widgetItem.id, next, prefs.gridColumns.coerceIn(3, 6), rows)
            }
        }
    }


    companion object {
        const val REQUEST_CONFIGURE_WIDGET = 7701
        const val REQUEST_RECONFIGURE_WIDGET = 7702
        private const val OWNER_PENDING_WIDGET = "pending_widget"
    }
}
