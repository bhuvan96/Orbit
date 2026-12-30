package com.orbit.launcher.workspace

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import com.orbit.launcher.AppGraph
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.BackupPopupWidgetSpec
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.keepactive.KeepActiveLaunchSheet
import com.orbit.launcher.smartspace.AudioOutputController
import com.orbit.launcher.smartspace.AudioOutputDevice
import kotlinx.coroutines.CoroutineScope
import java.util.UUID

/**
 * Coordinates workspace bottom sheets, folder operations, app/folder menus,
 * per-icon swipe-down shortcuts, notification shade expansion, and audio output switching.
 */
internal class WorkspaceActionsCoordinator(
    private val context: Context,
    private val graph: AppGraph,
    private val uiScope: CoroutineScope,
    private val currentHomePageIndexProvider: () -> Int,
    private val updateLayoutWithEditUndo: ((OrbitLayout) -> OrbitLayout) -> Unit,
    private val onSetHomeEditMode: (pageId: String, enabled: Boolean) -> Unit,
    private val onNavigateToHomePage: (destIndex: Int) -> Unit,
    private val onBindPopupWidget: (AppEntry) -> Unit,
    private val onRestorePopupWidget: ((AppEntry, BackupPopupWidgetSpec) -> Unit)? = null,
    private val onOpenFolder: (WorkspaceItem.Folder, View) -> Unit,
    private val onOpenPalette: (initialQuery: String) -> Unit,
    private val onLaunchAppWithMindfulCheck: (AppEntry, View?) -> Unit,
    private val onRequestBluetoothPermissions: (Array<String>) -> Unit,
    private val rootAnchorProvider: () -> View
) {
    private var pendingAudioSwitchDevice: AudioOutputDevice? = null

    fun showAppActionMenu(entry: AppEntry) {
        val prefs = graph.store.prefs.value
        val layout = graph.store.layout.value
        val pages = layout.effectivePages()
        val pageIdx = currentHomePageIndexProvider()
        val currentPage = pages.getOrNull(pageIdx) ?: pages.first()
        val homeIndex = currentPage.items.indexOfFirst { it is WorkspaceItem.App && it.key == entry.key }
        val isOnThisPage = homeIndex >= 0
        val visibleCap = DockResolver.visiblePinnedCapacity(prefs.showRecentDockApp, prefs.gridColumns.coerceIn(4, 5))
        val visibleDock = DockResolver.visiblePinnedItems(layout.dock, prefs.showRecentDockApp, prefs.gridColumns.coerceIn(4, 5))
        val dockIndex = visibleDock.indexOfFirst { it is WorkspaceItem.App && it.key == entry.key }
        val isInDock = dockIndex >= 0
        val homeFolders = currentPage.items.filterIsInstance<WorkspaceItem.Folder>()

        AppActionMenu.show(
            context = context,
            entry = entry,
            layout = layout,
            appLauncher = graph.appLauncher,
            iconPipeline = graph.iconPipeline,
            isOnHome = isOnThisPage,
            isInDock = isInDock,
            homeIndex = homeIndex,
            homeItemCount = currentPage.items.size,
            dockIndex = dockIndex,
            dockItemCount = visibleDock.size,
            homeFolders = homeFolders,
            homePageCount = pages.size,
            currentPageIndex = pageIdx,
            onBindPopupWidget = { targetApp -> onBindPopupWidget(targetApp) },
            onRestorePopupWidget = onRestorePopupWidget,
            onRemovePopupWidget = { targetApp ->
                val old = graph.store.layout.value.popupWidgets[targetApp.key.storageKey]
                if (old != null && old.appWidgetId > 0) {
                    runCatching { graph.widgetHost.deleteAppWidgetId(old.appWidgetId) }
                }
                graph.store.updateLayout { cur ->
                    cur.copy(
                        popupWidgets = cur.popupWidgets - targetApp.key.storageKey,
                        pendingPopupWidgets = cur.pendingPopupWidgets.filterNot {
                            it.appStorageKey == targetApp.key.storageKey
                        }
                    )
                }
            },
            onToggleHome = { targetApp, remove ->
                val latestPrefs = graph.store.prefs.value
                graph.store.updateLayout { cur ->
                    val updated = cur.withUpdatedPage(pageIdx) { p ->
                        if (remove) {
                            p.copy(items = p.items.filterNot { it is WorkspaceItem.App && it.key == targetApp.key })
                        } else {
                            p.copy(items = p.items + WorkspaceItem.App("home_${UUID.randomUUID()}", targetApp.key))
                        }
                    }
                    if (remove) updated else updated.rebalanceOverflow(latestPrefs.gridColumns, latestPrefs.gridRows) {
                        "page_${UUID.randomUUID()}"
                    }
                }
            },
            onMoveHomeItem = { fromIdx, toIdx ->
                graph.store.updateLayout { cur ->
                    cur.withUpdatedPage(pageIdx) { it.moveItem(fromIdx, toIdx) }
                }
            },
            onAddToExistingFolder = { targetApp, folder ->
                graph.store.updateLayout { cur ->
                    cur.withUpdatedPage(pageIdx) { it.addAppsToFolder(folder.id, listOf(targetApp.key)) }
                }
            },
            onCreateFolderWithApp = { targetApp ->
                showCreateFolderSheet(pageIdx, preselected = setOf(targetApp.key))
            },
            onEnterRearrangeMode = {
                onSetHomeEditMode(currentPage.id, true)
            },
            onMoveToPage = { targetApp, destIndex ->
                graph.store.updateLayout { cur ->
                    val removedFromCurrent = cur.withUpdatedPage(pageIdx) { p ->
                        p.copy(items = p.items.filterNot { it is WorkspaceItem.App && it.key == targetApp.key })
                    }
                    removedFromCurrent.withUpdatedPage(destIndex) { dest ->
                        val already = dest.items.any { it is WorkspaceItem.App && it.key == targetApp.key }
                        if (already) dest else dest.copy(
                            items = dest.items + WorkspaceItem.App("home_${UUID.randomUUID()}", targetApp.key)
                        )
                    }
                }
                onNavigateToHomePage(destIndex)
            },
            onAddToDock = { targetApp ->
                graph.store.updateLayout { cur ->
                    val cleaned = cur.dock.take(visibleCap)
                        .filterNot { it is WorkspaceItem.App && it.key == targetApp.key }
                        .toMutableList()
                    while (cleaned.size >= visibleCap) {
                        cleaned.removeAt(cleaned.lastIndex)
                    }
                    cleaned.add(WorkspaceItem.App("dock_${UUID.randomUUID()}", targetApp.key))
                    cur.copy(dock = cleaned)
                }
            },
            onMoveDockItem = { fromIdx, toIdx ->
                graph.store.updateLayout { cur ->
                    val cleaned = cur.dock.take(visibleCap)
                    cur.copy(dock = cleaned).moveDockItem(fromIdx, toIdx)
                }
            },
            onRemoveFromDock = { targetApp ->
                graph.store.updateLayout { cur ->
                    cur.copy(dock = cur.dock.take(visibleCap).filterNot { it is WorkspaceItem.App && it.key == targetApp.key })
                }
            },
            onHideApp = { targetApp ->
                graph.store.updatePrefs { p -> p.copy(hiddenApps = p.hiddenApps + targetApp.key.storageKey) }
            },
            isMindful = entry.key.packageName in graph.store.prefs.value.mindfulPackages,
            onToggleMindful = { targetApp ->
                val pkg = targetApp.key.packageName
                graph.store.updatePrefs { p ->
                    val next = if (pkg in p.mindfulPackages) p.mindfulPackages - pkg else p.mindfulPackages + pkg
                    p.copy(mindfulPackages = next)
                }
            },
            onPinShortcut = { shortcutInfo ->
                pinShortcutToHome(shortcutInfo)
            },
            onKeepActive = { targetApp -> KeepActiveLaunchSheet.show(context, targetApp, graph.store) }
        )
    }

    fun pinShortcutToHome(shortcutInfo: ShortcutInfo) {
        val prefs = graph.store.prefs.value
        val pageIdx = currentHomePageIndexProvider()
        val label = (shortcutInfo.shortLabel ?: shortcutInfo.longLabel)?.toString()?.trim()
            .orEmpty().ifEmpty { "Shortcut" }
        val userSerial = graph.appLauncher.userSerialFor(shortcutInfo.userHandle)
        graph.appLauncher.pinDynamicShortcut(shortcutInfo)
        val item = WorkspaceItem.Shortcut(
            id = "sc_${UUID.randomUUID()}",
            packageName = shortcutInfo.`package`,
            shortcutId = shortcutInfo.id,
            label = label,
            userSerial = userSerial
        )
        var resolvedPage = pageIdx
        updateLayoutWithEditUndo { cur ->
            val (next, actualDest) = cur.pinShortcutToHome(
                shortcut = item,
                pageIndex = pageIdx,
                gridColumns = prefs.gridColumns,
                gridRows = prefs.gridRows,
                newPageIdProvider = { "page_${UUID.randomUUID()}" }
            )
            resolvedPage = actualDest
            next
        }
        Toast.makeText(
            context,
            if (resolvedPage == pageIdx) "Pinned \"$label\" to Home" else "Pinned \"$label\" to Screen ${resolvedPage + 1}",
            Toast.LENGTH_SHORT
        ).show()
    }

    fun showShortcutMenu(shortcut: WorkspaceItem.Shortcut) {
        val prefs = graph.store.prefs.value
        val layout = graph.store.layout.value
        val pages = layout.effectivePages()
        val pageIdx = currentHomePageIndexProvider()
        val palette = OrbitTheme.resolve(context)
        val visibleCap = DockResolver.visiblePinnedCapacity(prefs.showRecentDockApp, prefs.gridColumns.coerceIn(4, 5))
        val isInDock = layout.dock.take(visibleCap).any { it.id == shortcut.id }
        val parentAppLabel = graph.catalog.snapshot.value.apps.firstOrNull {
            it.key.packageName == shortcut.packageName && it.key.userSerial == shortcut.userSerial
        }?.label ?: shortcut.packageName

        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = shortcut.label,
            subtitle = "$parentAppLabel • Pinned shortcut"
        ) { sheet, col ->
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_apps,
                    title = context.getString(R.string.ws_open_shortcut),
                    pos = OrbitUi.SegmentPos.TOP,
                    tintPrimary = true
                ) {
                    sheet.dismiss()
                    graph.appLauncher.launchPinnedShortcut(shortcut, rootAnchorProvider())
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_tune,
                    title = context.getString(R.string.ws_rename_shortcut),
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    sheet.dismiss()
                    showRenameShortcutSheet(shortcut)
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = if (isInDock) R.drawable.ic_delete else R.drawable.ic_add,
                    title = if (isInDock) "Remove from Dock" else "Pin to Dock",
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    sheet.dismiss()
                    updateLayoutWithEditUndo { cur ->
                        if (isInDock) {
                            cur.copy(dock = cur.dock.filterNot { it.id == shortcut.id })
                        } else {
                            cur.pinShortcutToDock(
                                shortcut = shortcut.copy(id = "dock_sc_${UUID.randomUUID()}", slot = -1),
                                maxDockSlots = visibleCap
                            )
                        }
                    }
                }
            )
            if (pages.size > 1 && !isInDock) {
                val nextDest = (pageIdx + 1) % pages.size
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_chevron_right,
                        title = "Move to Screen ${nextDest + 1}",
                        pos = OrbitUi.SegmentPos.MIDDLE
                    ) {
                        sheet.dismiss()
                        updateLayoutWithEditUndo { cur ->
                            val removed = cur.withUpdatedPage(pageIdx) { p ->
                                p.copy(items = p.items.filterNot { it.id == shortcut.id })
                            }
                            removed.pinShortcutToHome(
                                shortcut = shortcut.copy(slot = -1),
                                pageIndex = nextDest,
                                gridColumns = prefs.gridColumns,
                                gridRows = prefs.gridRows,
                                newPageIdProvider = { "page_${UUID.randomUUID()}" }
                            ).first
                        }
                        onNavigateToHomePage(nextDest)
                    }
                )
            }
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_reorder,
                    title = context.getString(R.string.ws_rearrange_home),
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    sheet.dismiss()
                    val pageId = pages.getOrNull(pageIdx)?.id
                    if (pageId != null) onSetHomeEditMode(pageId, true)
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_delete,
                    title = context.getString(R.string.ws_remove_shortcut),
                    pos = OrbitUi.SegmentPos.BOTTOM,
                    bottomMarginDp = 0
                ) {
                    sheet.dismiss()
                    updateLayoutWithEditUndo { cur ->
                        val cleanedPages = cur.effectivePages().map { p ->
                            p.copy(items = p.items.filterNot { it.id == shortcut.id })
                        }
                        cur.withPages(cleanedPages).copy(
                            dock = cur.dock.filterNot { it.id == shortcut.id }
                        )
                    }
                }
            )
        }.show()
    }

    fun showRenameShortcutSheet(shortcut: WorkspaceItem.Shortcut) {
        val palette = OrbitTheme.resolve(context)
        fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = context.getString(R.string.ws_rename_shortcut),
            subtitle = context.getString(R.string.ws_customize_how_this_shortcut_appears_on_home),
            scrollable = false
        ) { dialog, col ->
            val edit = EditText(context).apply {
                setText(shortcut.label)
                setSelection(shortcut.label.length)
                hint = context.getString(R.string.ws_shortcut_name)
                textSize = 15f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(palette.surfaceContainerHighest)
                }
            }
            col.addView(
                edit,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(12)
                }
            )
            val saveBtn = TextView(context).apply {
                text = context.getString(R.string.ws_save_name)
                gravity = Gravity.CENTER
                textSize = 15f
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                setPadding(dp(16), dp(13), dp(16), dp(13))
                background = OrbitUi.rippleCard(palette.primaryContainer, dp(20).toFloat(), palette)
                setOnClickListener {
                    val renamed = edit.text?.toString()?.trim().orEmpty()
                    if (renamed.isNotEmpty()) {
                        updateLayoutWithEditUndo { cur ->
                            val updatedPages = cur.effectivePages().map { p ->
                                p.copy(items = p.items.map {
                                    if (it is WorkspaceItem.Shortcut && it.id == shortcut.id) it.copy(label = renamed) else it
                                })
                            }
                            cur.withPages(updatedPages).copy(
                                dock = cur.dock.map {
                                    if (it is WorkspaceItem.Shortcut && it.id == shortcut.id) it.copy(label = renamed) else it
                                }
                            )
                        }
                    }
                    dialog.dismiss()
                }
            }
            col.addView(
                saveBtn,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            )
        }.show()
    }

    fun showFolderMenu(folder: WorkspaceItem.Folder) {
        val pageIdx = currentHomePageIndexProvider()
        val palette = OrbitTheme.resolve(context)
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = folder.title,
            subtitle = if (folder.isSmartFolder) {
                "Living Smart Folder • ${folder.smartMode?.subtitle().orEmpty()}"
            } else {
                "${folder.apps.size} apps"
            }
        ) { sheet, col ->
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_folder,
                    title = if (folder.isSmartFolder) "Open Smart Folder" else "Open Folder",
                    pos = OrbitUi.SegmentPos.TOP,
                    tintPrimary = true
                ) {
                    sheet.dismiss()
                    onOpenFolder(folder, rootAnchorProvider())
                }
            )
            if (folder.isSmartFolder) {
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_sparkle,
                        title = context.getString(R.string.ws_switch_live_mode),
                        pos = OrbitUi.SegmentPos.MIDDLE
                    ) {
                        sheet.dismiss()
                        showSmartFolderModeSheet(folder)
                    }
                )
            } else {
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_add,
                        title = context.getString(R.string.ws_add_apps_to_folder_2),
                        pos = OrbitUi.SegmentPos.MIDDLE
                    ) {
                        sheet.dismiss()
                        showAddAppsToFolderSheet(folder)
                    }
                )
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = R.drawable.ic_apps,
                        title = context.getString(R.string.ws_ungroup_folder_2),
                        pos = OrbitUi.SegmentPos.MIDDLE
                    ) {
                        sheet.dismiss()
                        ungroupFolderById(folder.id)
                    }
                )
            }
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_reorder,
                    title = context.getString(R.string.ws_rearrange_home),
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    sheet.dismiss()
                    val pageId = graph.store.layout.value.effectivePages().getOrNull(pageIdx)?.id
                    if (pageId != null) onSetHomeEditMode(pageId, true)
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_delete,
                    title = if (folder.isSmartFolder) "Remove Smart Folder" else "Remove Folder",
                    pos = OrbitUi.SegmentPos.BOTTOM,
                    bottomMarginDp = 0
                ) {
                    sheet.dismiss()
                    graph.store.updateLayout { cur ->
                        cur.withUpdatedPage(pageIdx) { p ->
                            p.copy(items = p.items.filterNot { it.id == folder.id })
                        }.copy(dock = cur.dock.filterNot { it.id == folder.id })
                    }
                }
            )
        }.show()
    }

    fun showAddSmartFolderSheet(pageIndex: Int) {
        val prefs = graph.store.prefs.value
        val palette = OrbitTheme.resolve(context)
        var useLarge = true
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = context.getString(R.string.ws_add_living_smart_folder),
            subtitle = context.getString(R.string.ws_self_updating_folder_that_reacts_to_notifica)
        ) { sheet, col ->
            val sizeSwitch = com.google.android.material.materialswitch.MaterialSwitch(context).apply {
                isChecked = true
                text = context.getString(R.string.ws_start_as_2_2_large_card)
                textSize = 14f
                setTextColor(palette.onSurface)
                setOnCheckedChangeListener { _, on -> useLarge = on }
            }
            col.addView(
                sizeSwitch,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    bottomMargin = (10 * context.resources.displayMetrics.density).roundToInt()
                }
            )

            val modes = SmartFolderMode.values()
            modes.forEachIndexed { idx, mode ->
                val pos = when (idx) {
                    0 -> OrbitUi.SegmentPos.TOP
                    modes.lastIndex -> OrbitUi.SegmentPos.BOTTOM
                    else -> OrbitUi.SegmentPos.MIDDLE
                }
                val iconRes = when (mode) {
                    SmartFolderMode.UNREAD_NOW -> R.drawable.ic_check
                    SmartFolderMode.AUDIO_MEDIA -> R.drawable.ic_headphones
                    SmartFolderMode.TOP_TODAY -> R.drawable.ic_sparkle
                }
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = iconRes,
                        title = mode.defaultTitle(),
                        subtitle = mode.subtitle(),
                        pos = pos,
                        tintPrimary = mode == SmartFolderMode.UNREAD_NOW,
                        bottomMarginDp = if (idx == modes.lastIndex) 0 else 2
                    ) {
                        sheet.dismiss()
                        val folder = WorkspaceItem.Folder(
                            id = "smart_folder_${UUID.randomUUID()}",
                            title = mode.defaultTitle(),
                            apps = emptyList(),
                            spanCols = if (useLarge) 2 else 1,
                            spanRows = if (useLarge) 2 else 1,
                            smartMode = mode
                        )
                        graph.store.updateLayout { cur ->
                            cur.withUpdatedPage(pageIndex) { p ->
                                p.copy(items = p.items + folder)
                            }.rebalanceOverflow(prefs.gridColumns, prefs.gridRows) {
                                "page_${UUID.randomUUID()}"
                            }
                        }
                    }
                )
            }
        }.show()
    }

    fun showSmartFolderModeSheet(folder: WorkspaceItem.Folder) {
        val palette = OrbitTheme.resolve(context)
        val curMode = folder.smartMode
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = context.getString(R.string.ws_switch_live_mode),
            subtitle = folder.title
        ) { sheet, col ->
            val modes = SmartFolderMode.values()
            modes.forEachIndexed { idx, mode ->
                val pos = when (idx) {
                    0 -> OrbitUi.SegmentPos.TOP
                    modes.lastIndex -> OrbitUi.SegmentPos.BOTTOM
                    else -> OrbitUi.SegmentPos.MIDDLE
                }
                val iconRes = when (mode) {
                    SmartFolderMode.UNREAD_NOW -> R.drawable.ic_check
                    SmartFolderMode.AUDIO_MEDIA -> R.drawable.ic_headphones
                    SmartFolderMode.TOP_TODAY -> R.drawable.ic_sparkle
                }
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = context,
                        palette = palette,
                        iconRes = iconRes,
                        title = mode.defaultTitle(),
                        subtitle = mode.subtitle(),
                        pos = pos,
                        tintPrimary = mode == curMode,
                        bottomMarginDp = if (idx == modes.lastIndex) 0 else 2
                    ) {
                        sheet.dismiss()
                        updateLayoutWithEditUndo { cur ->
                            fun transform(item: WorkspaceItem): WorkspaceItem =
                                if (item is WorkspaceItem.Folder && item.id == folder.id) {
                                    item.copy(smartMode = mode, title = mode.defaultTitle())
                                } else {
                                    item
                                }
                            cur.copy(
                                pages = cur.effectivePages().map { p -> p.copy(items = p.items.map(::transform)) },
                                dock = cur.dock.map(::transform)
                            )
                        }
                    }
                )
            }
        }.show()
    }

    fun showAddAppsToHomeSheet(pageIndex: Int) {
        val apps = graph.catalog.snapshot.value.apps
        if (apps.isEmpty()) return
        val prefs = graph.store.prefs.value
        val layout = graph.store.layout.value
        val pages = layout.effectivePages()
        val page = pages.getOrNull(pageIndex) ?: return
        val currentPageApps = page.items.filterIsInstance<WorkspaceItem.App>().mapTo(LinkedHashSet()) { it.key }
        val visibleDock = DockResolver.visiblePinnedItems(layout.dock, prefs.showRecentDockApp, prefs.gridColumns.coerceIn(4, 5))
        val dockApps = visibleDock.filterIsInstance<WorkspaceItem.App>().mapTo(HashSet()) { it.key }

        val statusLabels = HashMap<AppKey, String>()
        pages.forEachIndexed { idx, p ->
            p.items.forEach { item ->
                when (item) {
                    is WorkspaceItem.App -> {
                        val existing = statusLabels[item.key]
                        val tag = if (idx == pageIndex) "On this screen" else "On Screen ${idx + 1}"
                        statusLabels[item.key] = if (existing == null) tag else "$existing • $tag"
                    }
                    is WorkspaceItem.Folder -> {
                        item.apps.forEach { k ->
                            val tag = if (idx == pageIndex) "In folder • ${item.title}" else "Folder on Screen ${idx + 1}"
                            statusLabels.putIfAbsent(k, tag)
                        }
                    }
                    is WorkspaceItem.Shortcut -> Unit
                }
            }
        }
        for (k in dockApps) {
            val existing = statusLabels[k]
            statusLabels[k] = if (existing == null) "In Dock" else "$existing • In Dock"
        }

        AppPickerSheet.show(
            context = context,
            title = if (pages.size > 1) "Home Screen ${pageIndex + 1} Apps" else "Home Screen Apps",
            actionLabel = "Save",
            apps = apps,
            iconPipeline = graph.iconPipeline,
            showTitleInput = false,
            excludeKeys = emptySet(),
            preselectedKeys = currentPageApps,
            statusLabels = statusLabels,
            allowEmptyConfirm = true,
            headerActionLabel = "+ Add Living Smart Folder (Inbox Zero)",
            onHeaderAction = { showAddSmartFolderSheet(pageIndex) },
            confirmLabelProvider = { selected ->
                val added = (selected - currentPageApps).size
                val removed = (currentPageApps - selected).size
                when {
                    added > 0 && removed > 0 -> "Save Changes (+$added / -$removed)"
                    added > 0 -> "Add $added to Home"
                    removed > 0 -> "Remove $removed from Home"
                    else -> "Done"
                }
            }
        ) { _, picked ->
            val pickedSet = picked.toSet()
            if (pickedSet == currentPageApps) return@show
            val newlyAdded = picked.filter { it !in currentPageApps }
            graph.store.updateLayout { cur ->
                val updated = cur.withUpdatedPage(pageIndex) { p ->
                    val kept = p.items.filterNot { it is WorkspaceItem.App && it.key in currentPageApps && it.key !in pickedSet }
                    val existingKeys = kept.filterIsInstance<WorkspaceItem.App>().mapTo(HashSet()) { it.key }
                    val extra = newlyAdded.filter { it !in existingKeys }.map { k ->
                        WorkspaceItem.App("home_${UUID.randomUUID()}", k)
                    }
                    p.copy(items = kept + extra)
                }
                if (newlyAdded.isEmpty()) updated else updated.rebalanceOverflow(prefs.gridColumns, prefs.gridRows) {
                    "page_${UUID.randomUUID()}"
                }
            }
        }
    }

    fun showCreateFolderSheet(pageIndex: Int, preselected: Set<AppKey> = emptySet()) {
        val apps = graph.catalog.snapshot.value.apps
        if (apps.isEmpty()) return
        AppPickerSheet.show(
            context = context,
            title = context.getString(R.string.ws_create_folder),
            actionLabel = "Create Folder",
            apps = apps,
            iconPipeline = graph.iconPipeline,
            showTitleInput = true,
            initialTitle = "Folder",
            preselectedKeys = preselected,
            minSelection = 2
        ) { folderTitle, picked ->
            val pickedSet = picked.toSet()
            graph.store.updateLayout { cur ->
                cur.withUpdatedPage(pageIndex) { p ->
                    val remainingItems = p.items.filterNot { it is WorkspaceItem.App && it.key in pickedSet }
                    p.copy(
                        items = remainingItems + WorkspaceItem.Folder(
                            id = "folder_${UUID.randomUUID()}",
                            title = folderTitle,
                            apps = picked
                        )
                    )
                }
            }
        }
    }

    fun showAddAppsToFolderSheet(folder: WorkspaceItem.Folder) {
        val apps = graph.catalog.snapshot.value.apps
        if (apps.isEmpty()) return
        val pageIdx = currentHomePageIndexProvider()
        AppPickerSheet.show(
            context = context,
            title = "Add to ${folder.title}",
            actionLabel = "Add Apps",
            apps = apps,
            iconPipeline = graph.iconPipeline,
            showTitleInput = false,
            excludeKeys = folder.apps.toSet()
        ) { _, picked ->
            graph.store.updateLayout { cur ->
                cur.withUpdatedPage(pageIdx) { p ->
                    p.addAppsToFolder(folder.id, picked)
                }
            }
        }
    }

    fun ungroupFolderById(folderId: String) {
        val prefs = graph.store.prefs.value
        val beforePages = graph.store.layout.value.effectivePages()
        val srcPageIdx = beforePages.indexOfFirst { p -> p.items.any { it.id == folderId } }
        val unwrappedKeys = beforePages.getOrNull(srcPageIdx)
            ?.items?.firstOrNull { it.id == folderId }
            ?.let { (it as? WorkspaceItem.Folder)?.apps }
            .orEmpty()

        updateLayoutWithEditUndo { cur ->
            val cols = prefs.gridColumns.coerceIn(3, 6)
            val primaryIdx = cur.primaryPageIndex()
            val updatedPages = cur.effectivePages().mapIndexed { idx, p ->
                val rows = p.gridRows(idx == primaryIdx, prefs.gridRows)
                p.ungroupFolder(
                    folderId = folderId,
                    capacity = cols * rows,
                    blockedSlots = p.allBlockedWidgetSlots(cols, rows),
                    cols = cols
                )
            }
            val updatedDock = cur.dock.flatMap { item ->
                if (item is WorkspaceItem.Folder && item.id == folderId) {
                    item.apps.map { key ->
                        WorkspaceItem.App(id = "dock_${key.packageName}", key = key)
                    }
                } else {
                    listOf(item)
                }
            }
            cur.withPages(updatedPages)
                .copy(dock = updatedDock)
                .rebalanceOverflow(prefs.gridColumns, prefs.gridRows) { "page_${UUID.randomUUID()}" }
        }

        if (srcPageIdx >= 0 && unwrappedKeys.isNotEmpty()) {
            val afterPages = graph.store.layout.value.effectivePages()
            val movedElsewhere = afterPages.withIndex().firstNotNullOfOrNull { (idx, p) ->
                if (idx == srcPageIdx) return@firstNotNullOfOrNull null
                val found = p.items.firstOrNull { it is WorkspaceItem.App && it.key in unwrappedKeys } as? WorkspaceItem.App
                if (found != null) idx to found.key else null
            }
            if (movedElsewhere != null) {
                val (dstIdx, movedKey) = movedElsewhere
                val label = graph.catalog.find(movedKey)?.label ?: "App"
                Toast.makeText(
                    context,
                    "Screen ${srcPageIdx + 1} is full — moved $label to Screen ${dstIdx + 1}",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
    }

    fun expandNotificationShade() {
        val expandedByReflect = runCatching {
            val sbs = context.getSystemService("statusbar")
            val cls = Class.forName("android.app.StatusBarManager")
            cls.getMethod("expandNotificationsPanel").invoke(sbs)
            true
        }.getOrDefault(false)

        if (!expandedByReflect && !OrbitAccessibilityService.expandNotifications()) {
            Toast.makeText(
                context,
                "Swipe down from the very top edge, or enable Orbit Accessibility Service",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun openAudioSheet() {
        graph.smartspace.audioOutputSource.acquireUiDiscovery("sheet")
        AudioOutputSheet.show(
            context = context,
            snapshotFlow = graph.smartspace.audioOutputSource.snapshot,
            scope = uiScope,
            activeMedia = graph.smartspace.mediaSource.media.value,
            palette = OrbitTheme.resolve(context),
            onSelectDevice = { device -> switchAudioDevice(device) },
            onDismiss = { graph.smartspace.audioOutputSource.releaseUiDiscovery("sheet") }
        )
    }

    fun switchAudioDevice(device: AudioOutputDevice) {
        val btRoutingGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED
        if (!btRoutingGranted && device.isConnected && device.supportsMediaAudio) {
            pendingAudioSwitchDevice = device
            onRequestBluetoothPermissions(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            )
            return
        }
        graph.smartspace.audioOutputSource.switchToDevice(device, context)
    }

    fun onBluetoothPermissionsResult() {
        val target = pendingAudioSwitchDevice
        pendingAudioSwitchDevice = null
        val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            graph.smartspace.audioOutputSource.onInactive()
            graph.smartspace.audioOutputSource.onActive()
            if (target != null) {
                graph.smartspace.audioOutputSource.switchToDevice(target, context)
            }
        } else if (target != null) {
            AudioOutputController.openSystemOutputSwitcher(context)
        }
    }
}
