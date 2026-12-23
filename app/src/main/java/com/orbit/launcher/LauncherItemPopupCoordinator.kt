package com.orbit.launcher

import android.content.Context
import android.graphics.Rect
import android.view.View
import android.widget.Toast
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.billing.OrbitProFeature
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.widgets.LauncherWidgetCoordinator
import com.orbit.launcher.widgets.WidgetStackView
import com.orbit.launcher.widgets.WidgetTarget
import com.orbit.launcher.workspace.AnchoredQuickPopup
import com.orbit.launcher.workspace.DockResolver
import com.orbit.launcher.workspace.HomeCockpitView
import com.orbit.launcher.workspace.WorkspaceActionsCoordinator
import java.util.UUID

internal sealed class PendingTapToMove {
    abstract val label: String

    data class SingleItem(
        override val label: String,
        val itemId: String,
        val fromDock: Boolean,
        val sourcePageIndex: Int,
        val allowDock: Boolean
    ) : PendingTapToMove()

    data class BatchItems(
        override val label: String,
        val itemIds: List<String>,
        val sourcePageIndex: Int
    ) : PendingTapToMove()
}

/**
 * Coordinates long-press anchored quick popups for apps, folders, shortcuts, and widgets on
 * Home and Dock so [LauncherActivity] stays focused on lifecycle and navigation.
 */
internal class LauncherItemPopupCoordinator(
    private val context: Context,
    private val graph: AppGraph,
    private val anchoredQuickPopup: AnchoredQuickPopup,
    private val workspaceActions: WorkspaceActionsCoordinator,
    private val widgetCoordinator: LauncherWidgetCoordinator,
    private val obtainHomePageView: (HomePage, Int) -> HomeCockpitView,
    private val updateLayoutWithEditUndo: ((OrbitLayout) -> OrbitLayout) -> Unit,
    private val startTapToMove: (PendingTapToMove) -> Unit,
    private val onProUpgradeRequired: ((OrbitProFeature) -> Unit)? = null
) {

    fun showItemPopup(
        item: WorkspaceItem,
        entry: AppEntry?,
        anchor: View,
        isDock: Boolean,
        pageIndex: Int
    ) {
        val rect = Rect()
        if (!anchor.getGlobalVisibleRect(rect)) return
        when (item) {
            is WorkspaceItem.App -> {
                val app = entry ?: graph.catalog.find(item.key) ?: return
                anchoredQuickPopup.showAppPopup(
                    anchorRect = rect,
                    entry = app,
                    isOnHome = true,
                    shortcutsCollapsed = graph.store.prefs.value.quickPopupShortcutsCollapsed,
                    onToggleShortcutsCollapsed = { collapsed ->
                        graph.store.updatePrefs { it.copy(quickPopupShortcutsCollapsed = collapsed) }
                    },
                    onMoveClick = {
                        startTapToMove(
                            PendingTapToMove.SingleItem(
                                label = app.label,
                                itemId = item.id,
                                fromDock = isDock,
                                sourcePageIndex = pageIndex,
                                allowDock = !isDock
                            )
                        )
                    },
                    onCustomizeClick = { workspaceActions.showAppActionMenu(app) },
                    onInfoClick = { graph.appLauncher.openAppInfo(app) },
                    onToggleHomeClick = {
                        updateLayoutWithEditUndo { cur ->
                            if (isDock) {
                                cur.copy(dock = cur.dock.filterNot { it.id == item.id })
                            } else {
                                cur.withUpdatedPage(pageIndex) { p ->
                                    p.copy(items = p.items.filterNot { it.id == item.id })
                                }
                            }
                        }
                    },
                    onUninstallClick = { graph.appLauncher.uninstall(app) },
                    onLaunchShortcut = { sc -> graph.appLauncher.launchShortcut(sc, anchor) },
                    onPinShortcut = { sc -> workspaceActions.pinShortcutToHome(sc) },
                    onAddInlineWidget = { info ->
                        widgetCoordinator.bindInlineAppWidget(info, pageIndex)
                    }
                )
            }

            is WorkspaceItem.Folder -> {
                anchoredQuickPopup.showFolderPopup(
                    anchorRect = rect,
                    folder = item,
                    onMoveClick = {
                        startTapToMove(
                            PendingTapToMove.SingleItem(
                                label = item.title,
                                itemId = item.id,
                                fromDock = isDock,
                                sourcePageIndex = pageIndex,
                                allowDock = !isDock && !item.isLargeFolder
                            )
                        )
                    },
                    onToggleLargeFolder = {
                        if (isDock) {
                            Toast.makeText(context, "Move folder to Home to expand to 2×2", Toast.LENGTH_SHORT).show()
                        } else if (!item.isLargeFolder &&
                            !graph.proEntitlement.hasAccess(OrbitProFeature.SMART_AND_LARGE_FOLDERS)
                        ) {
                            onProUpgradeRequired?.invoke(OrbitProFeature.SMART_AND_LARGE_FOLDERS)
                        } else {
                            val prefs = graph.store.prefs.value
                            updateLayoutWithEditUndo { cur ->
                                cur.toggleFolderLargeMode(
                                    pageIndex = pageIndex,
                                    folderId = item.id,
                                    gridColumns = prefs.gridColumns,
                                    gridRows = prefs.gridRows,
                                    newPageIdProvider = { "page_${UUID.randomUUID()}" }
                                )
                            }
                        }
                    },
                    onToggleCoverMode = {
                        updateLayoutWithEditUndo { cur -> cur.toggleFolderCoverMode(item.id) }
                    },
                    onAddAppsClick = { workspaceActions.showAddAppsToFolderSheet(item) },
                    onUngroupClick = { workspaceActions.ungroupFolderById(item.id) },
                    onSwitchSmartModeClick = { workspaceActions.showSmartFolderModeSheet(item) },
                    onRemoveClick = {
                        updateLayoutWithEditUndo { cur ->
                            if (isDock) {
                                cur.copy(dock = cur.dock.filterNot { it.id == item.id })
                            } else {
                                cur.withUpdatedPage(pageIndex) { p ->
                                    p.copy(items = p.items.filterNot { it.id == item.id })
                                }
                            }
                        }
                    }
                )
            }

            is WorkspaceItem.Shortcut -> {
                val prefs = graph.store.prefs.value
                val visibleCap = DockResolver.visiblePinnedCapacity(
                    prefs.showRecentDockApp,
                    prefs.gridColumns.coerceIn(4, 5)
                )
                anchoredQuickPopup.showShortcutPopup(
                    anchorRect = rect,
                    shortcut = item,
                    isInDock = isDock,
                    onMoveClick = {
                        startTapToMove(
                            PendingTapToMove.SingleItem(
                                label = item.label,
                                itemId = item.id,
                                fromDock = isDock,
                                sourcePageIndex = pageIndex,
                                allowDock = !isDock
                            )
                        )
                    },
                    onRenameClick = { workspaceActions.showRenameShortcutSheet(item) },
                    onToggleDockClick = {
                        updateLayoutWithEditUndo { cur ->
                            if (isDock) {
                                cur.copy(dock = cur.dock.filterNot { it.id == item.id })
                            } else {
                                cur.pinShortcutToDock(
                                    shortcut = item.copy(id = "dock_sc_${UUID.randomUUID()}", slot = -1),
                                    maxDockSlots = visibleCap
                                )
                            }
                        }
                    },
                    onRemoveClick = {
                        updateLayoutWithEditUndo { cur ->
                            val cleanedPages = cur.effectivePages().map { p ->
                                p.copy(items = p.items.filterNot { it.id == item.id })
                            }
                            cur.withPages(cleanedPages).copy(dock = cur.dock.filterNot { it.id == item.id })
                        }
                    }
                )
            }
        }
    }

    fun showWidgetPopup(
        widgetItem: HomeWidgetItem,
        widgetView: WidgetStackView,
        pageIndex: Int
    ) {
        val rect = Rect()
        if (!widgetView.getGlobalVisibleRect(rect)) return
        val (activeId, title, canConfigure) = widgetCoordinator.activeWidgetMeta(widgetItem)
        anchoredQuickPopup.showWidgetPopup(
            anchorRect = rect,
            title = title,
            widgetItem = widgetItem,
            canConfigure = canConfigure,
            onResizeClick = {
                val page = graph.store.layout.value.effectivePages().getOrNull(pageIndex) ?: return@showWidgetPopup
                obtainHomePageView(page, pageIndex).beginWidgetPlacement(widgetItem, isNew = false)
            },
            onStackAddClick = {
                widgetCoordinator.beginPickWidget(
                    target = WidgetTarget.STACK,
                    pageIndex = pageIndex,
                    stackTargetWidgetId = widgetItem.id
                )
            },
            onConfigureClick = {
                if (activeId != null) widgetCoordinator.reconfigureWidget(activeId)
            },
            onRemoveClick = {
                widgetCoordinator.removeWidgetItem(pageIndex, widgetItem)
            },
            onToggleSmartRotate = {
                widgetCoordinator.toggleWidgetSmartRotate(pageIndex, widgetItem)
            },
            onCycleNextInStack = {
                widgetCoordinator.cycleWidgetStackNext(pageIndex, widgetItem)
            }
        )
    }
}
