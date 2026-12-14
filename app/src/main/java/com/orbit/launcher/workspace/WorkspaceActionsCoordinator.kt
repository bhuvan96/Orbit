package com.orbit.launcher.workspace

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.view.View
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.AppGraph
import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.smartspace.AudioOutputController
import com.orbit.launcher.smartspace.AudioOutputDevice
import java.util.UUID

/**
 * Coordinates workspace bottom sheets, folder operations, app/folder menus,
 * per-icon swipe-down shortcuts, notification shade expansion, and audio output switching.
 */
internal class WorkspaceActionsCoordinator(
    private val context: Context,
    private val graph: AppGraph,
    private val currentHomePageIndexProvider: () -> Int,
    private val updateLayoutWithEditUndo: ((OrbitLayout) -> OrbitLayout) -> Unit,
    private val onSetHomeEditMode: (pageId: String, enabled: Boolean) -> Unit,
    private val onNavigateToHomePage: (destIndex: Int) -> Unit,
    private val onBindPopupWidget: (AppEntry) -> Unit,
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
            onRemovePopupWidget = { targetApp ->
                val old = layout.popupWidgets[targetApp.key.storageKey]
                if (old != null) runCatching { graph.widgetHost.deleteAppWidgetId(old.appWidgetId) }
                graph.store.updateLayout { cur ->
                    cur.copy(popupWidgets = cur.popupWidgets - targetApp.key.storageKey)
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
            hasSwipeDownShortcut = layout.iconSwipeDownShortcuts.containsKey(entry.key.storageKey),
            onToggleMindful = { targetApp ->
                val pkg = targetApp.key.packageName
                graph.store.updatePrefs { p ->
                    val next = if (pkg in p.mindfulPackages) p.mindfulPackages - pkg else p.mindfulPackages + pkg
                    p.copy(mindfulPackages = next)
                }
            },
            onConfigureSwipeDown = { targetApp ->
                val curBinding = graph.store.layout.value.iconSwipeDownShortcuts[targetApp.key.storageKey]
                SwipeShortcutPickerSheet.show(
                    context = context,
                    sourceApp = targetApp,
                    currentBinding = curBinding,
                    allApps = graph.catalog.snapshot.value.apps,
                    iconPipeline = graph.iconPipeline
                ) { assigned ->
                    graph.store.updateLayout { cur ->
                        val nextMap = if (assigned == null) {
                            cur.iconSwipeDownShortcuts - targetApp.key.storageKey
                        } else {
                            cur.iconSwipeDownShortcuts + (targetApp.key.storageKey to assigned)
                        }
                        cur.copy(iconSwipeDownShortcuts = nextMap)
                    }
                }
            }
        )
    }

    fun showFolderMenu(folder: WorkspaceItem.Folder) {
        val pageIdx = currentHomePageIndexProvider()
        val palette = OrbitTheme.resolve(context)
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = folder.title,
            subtitle = "${folder.apps.size} apps"
        ) { sheet, col ->
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_folder,
                    title = "Open Folder",
                    pos = OrbitUi.SegmentPos.TOP,
                    tintPrimary = true
                ) {
                    sheet.dismiss()
                    onOpenFolder(folder, rootAnchorProvider())
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_add,
                    title = "Add Apps to Folder",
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
                    title = "Ungroup Folder",
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    sheet.dismiss()
                    ungroupFolderById(folder.id)
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = context,
                    palette = palette,
                    iconRes = R.drawable.ic_reorder,
                    title = "Rearrange Home",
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
                    title = "Remove Folder",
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
            title = "Create Folder",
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
            val updatedPages = cur.effectivePages().mapIndexed { idx, p ->
                val rows = p.gridRows(idx == 0, prefs.gridRows)
                p.ungroupFolder(
                    folderId = folderId,
                    capacity = cols * rows,
                    blockedSlots = p.allBlockedWidgetSlots(cols, rows)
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

    fun executeSwipeDownShortcut(entry: AppEntry, source: View?) {
        val target = graph.store.layout.value.iconSwipeDownShortcuts[entry.key.storageKey] ?: return
        when (target) {
            SwipeShortcutPickerSheet.ACTION_SEARCH -> onOpenPalette("")
            SwipeShortcutPickerSheet.ACTION_NOTE -> onOpenPalette("n ")
            SwipeShortcutPickerSheet.ACTION_AUDIO -> openAudioSheet()
            SwipeShortcutPickerSheet.ACTION_LOCK -> {
                if (!OrbitAccessibilityService.lockScreen()) {
                    Toast.makeText(context, "Enable Orbit Screen Lock in Settings › Accessibility", Toast.LENGTH_SHORT).show()
                }
            }
            else -> {
                val targetKey = AppKey.parse(target) ?: return
                val targetEntry = graph.catalog.find(targetKey) ?: return
                onLaunchAppWithMindfulCheck(targetEntry, source)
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
        AudioOutputSheet.show(
            context = context,
            snapshot = graph.smartspace.audioOutputSource.snapshot.value,
            activeMedia = graph.smartspace.mediaSource.media.value,
            palette = OrbitTheme.resolve(context),
            onRefresh = { graph.smartspace.audioOutputSource.refresh() },
            onSelectDevice = { device -> switchAudioDevice(device) }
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
