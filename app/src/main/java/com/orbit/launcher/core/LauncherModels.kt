package com.orbit.launcher.core

import com.orbit.launcher.edge.EdgeSide
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

/**
 * Unique identifier for an app launch target across personal, work, and private profiles.
 */
@Serializable
data class AppKey(
    val packageName: String,
    val className: String,
    val userSerial: Long = 0L
) {
    @Transient
    val storageKey: String = "$packageName/$className@$userSerial"

    companion object {
        fun parse(raw: String): AppKey? {
            val at = raw.lastIndexOf('@')
            val userSerial = if (at > 0) raw.substring(at + 1).toLongOrNull() ?: 0L else 0L
            val comp = if (at > 0) raw.substring(0, at) else raw
            val slash = comp.indexOf('/')
            if (slash <= 0 || slash >= comp.length - 1) return null
            return AppKey(comp.substring(0, slash), comp.substring(slash + 1), userSerial)
        }
    }
}

@Serializable
sealed interface WorkspaceItem {
    val id: String
    val slot: Int

    fun withSlot(newSlot: Int): WorkspaceItem

    @Serializable
    @SerialName("app")
    data class App(
        override val id: String,
        val key: AppKey,
        override val slot: Int = -1
    ) : WorkspaceItem {
        override fun withSlot(newSlot: Int): WorkspaceItem = copy(slot = newSlot)
    }

    @Serializable
    @SerialName("folder")
    data class Folder(
        override val id: String,
        val title: String,
        val apps: List<AppKey>,
        override val slot: Int = -1,
        val isCoverFolder: Boolean = false,
        val spanCols: Int = 1,
        val spanRows: Int = 1,
        val smartMode: SmartFolderMode? = null
    ) : WorkspaceItem {
        val isLargeFolder: Boolean get() = spanCols >= 2 && spanRows >= 2
        val isSmartFolder: Boolean get() = smartMode != null

        override fun withSlot(newSlot: Int): WorkspaceItem = copy(slot = newSlot)

        fun occupiedSlots(cols: Int, rows: Int): Set<Int> {
            if (!isLargeFolder) {
                return if (slot in 0 until (cols * rows)) setOf(slot) else emptySet()
            }
            return SpatialReflowEngine.folderOccupiedSlots(slot, spanCols, spanRows, cols, rows)
        }
    }

    @Serializable
    @SerialName("shortcut")
    data class Shortcut(
        override val id: String,
        val packageName: String,
        val shortcutId: String,
        val label: String,
        val userSerial: Long = 0L,
        override val slot: Int = -1
    ) : WorkspaceItem {
        override fun withSlot(newSlot: Int): WorkspaceItem = copy(slot = newSlot)
    }
}

@Serializable
enum class SmartFolderMode {
    UNREAD_NOW,
    AUDIO_MEDIA,
    TOP_TODAY;

    fun defaultTitle(): String = when (this) {
        UNREAD_NOW -> "Inbox Zero"
        AUDIO_MEDIA -> "Audio & Media"
        TOP_TODAY -> "Today's Top"
    }

    fun subtitle(): String = when (this) {
        UNREAD_NOW -> "Live unread notifications"
        AUDIO_MEDIA -> "Music, podcasts & audio"
        TOP_TODAY -> "Predicted for right now"
    }
}

@Serializable
data class ParkedCarSession(
    val parkedAtMs: Long,
    val deviceName: String,
    val note: String = "",
    val photoFileName: String? = null,
    val meterEndsAtMs: Long = 0L
)

@Serializable
enum class WidgetPlacement {
    TOP,
    AFTER_ROW_1,
    AFTER_ROW_2,
    BOTTOM
}

@Serializable
data class WidgetProviderBackup(
    val providerComponent: String,
    val label: String = "",
    val packageName: String = ""
)

@Serializable
data class BackupPopupWidgetSpec(
    val appStorageKey: String,
    val providerComponent: String,
    val label: String = "",
    val heightDp: Int = 220
)

@Serializable
data class HomeWidgetItem(
    val id: String,
    val widgetIds: List<Int> = emptyList(),
    val activeIndex: Int = 0,
    val col: Int = 0,
    val row: Int = 0,
    val colSpan: Int = 4,
    val rowSpan: Int = 2,
    val smartRotateEnabled: Boolean = true,
    val pendingRestoreProviders: List<WidgetProviderBackup> = emptyList()
) {
    val hasActiveOrRestorableWidgets: Boolean
        get() = widgetIds.isNotEmpty() || pendingRestoreProviders.isNotEmpty()

    fun occupiedSlots(cols: Int, rows: Int): Set<Int> {
        if (cols <= 0 || rows <= 0 || colSpan <= 0 || rowSpan <= 0) return emptySet()
        val out = HashSet<Int>(colSpan * rowSpan)
        val startC = col.coerceIn(0, cols)
        val endC = (col + colSpan).coerceIn(startC, cols)
        val startR = row.coerceIn(0, rows)
        val endR = (row + rowSpan).coerceIn(startR, rows)
        for (r in startR until endR) {
            for (c in startC until endC) {
                out += r * cols + c
            }
        }
        return out
    }
}

@Serializable
data class WidgetStackConfig(
    val widgetIds: List<Int> = emptyList(),
    val activeIndex: Int = 0,
    val heightDp: Int = 188,
    val dismissedEmpty: Boolean = false,
    val placement: WidgetPlacement = WidgetPlacement.TOP,
    val smartRotateEnabled: Boolean = true
)

@Serializable
data class PopupWidgetBinding(
    val appStorageKey: String,
    val appWidgetId: Int,
    val providerComponent: String,
    val heightDp: Int = 220
)

@Serializable
data class QuickNote(
    val id: String,
    val text: String,
    val isTask: Boolean,
    val done: Boolean = false,
    val createdAtMs: Long,
    val attachmentPaths: List<String> = emptyList(),
    val pinned: Boolean = false,
    val isPrivate: Boolean = false
)

@Serializable
data class TextSnippet(
    val id: String,
    val trigger: String,
    val label: String,
    val body: String,
    val createdAtMs: Long = 0L
)

@Serializable
data class CachedWeatherSnapshot(
    val locationLabel: String,
    val temperatureC: Double,
    val apparentTempC: Double? = null,
    val weatherCode: Int,
    val precipitationProbPct: Int? = null,
    val usAqi: Int? = null,
    val isDay: Boolean = true,
    val lat: Double,
    val lon: Double,
    val fetchedAtMs: Long
)

@Serializable
data class CachedFxRates(
    val base: String = "USD",
    val rates: Map<String, Double> = emptyMap(),
    val dateLabel: String = "",
    val fetchedAtMs: Long = 0L
)

@Serializable
enum class FocusTimerMode {
    COUNTDOWN,
    POMODORO_FOCUS,
    POMODORO_BREAK
}

@Serializable
data class FocusTimerSession(
    val id: String = "orbit_focus_timer",
    val mode: FocusTimerMode = FocusTimerMode.COUNTDOWN,
    val label: String = "",
    val durationMs: Long = 0L,
    val endsAtMs: Long = 0L,
    val pausedRemainingMs: Long = 0L,
    val isPaused: Boolean = false,
    val focusDurationMs: Long = 25L * 60L * 1000L,
    val breakDurationMs: Long = 5L * 60L * 1000L,
    val completedPomodoros: Int = 0
) {
    fun remainingMs(nowMs: Long): Long {
        val cap = durationMs.coerceAtLeast(0L)
        return if (isPaused) pausedRemainingMs.coerceIn(0L, cap)
        else (endsAtMs - nowMs).coerceIn(0L, cap)
    }

    fun isCompleted(nowMs: Long): Boolean = !isPaused && durationMs > 0L && nowMs >= endsAtMs

    fun progressFraction(nowMs: Long): Float {
        if (durationMs <= 0L) return 0f
        val rem = remainingMs(nowMs).toFloat()
        return (1f - (rem / durationMs.toFloat())).coerceIn(0f, 1f)
    }
}

@Serializable
data class HomePage(
    val id: String,
    val items: List<WorkspaceItem> = emptyList(),
    val widgetStack: WidgetStackConfig = WidgetStackConfig(),
    val widgets: List<HomeWidgetItem> = emptyList()
) {
    val isEmpty: Boolean
        get() = items.isEmpty() &&
            widgets.none { it.hasActiveOrRestorableWidgets } &&
            widgetStack.widgetIds.isEmpty()

    fun moveItem(fromIndex: Int, toIndex: Int): HomePage =
        HomePageEngine.moveItem(this, fromIndex, toIndex)

    fun groupItems(
        sourceIndex: Int,
        targetIndex: Int,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): HomePage = HomePageEngine.groupItems(this, sourceIndex, targetIndex, newFolderId, defaultTitle)

    fun addApps(keys: List<AppKey>, idProvider: (AppKey) -> String): HomePage =
        HomePageEngine.addApps(this, keys, idProvider)

    fun moveItemById(fromId: String, toId: String): HomePage {
        val fromIdx = items.indexOfFirst { it.id == fromId }
        val toIdx = items.indexOfFirst { it.id == toId }
        return moveItem(fromIdx, toIdx)
    }

    fun groupItemsById(
        sourceId: String,
        targetId: String,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): HomePage {
        val srcIdx = items.indexOfFirst { it.id == sourceId }
        val dstIdx = items.indexOfFirst { it.id == targetId }
        return groupItems(srcIdx, dstIdx, newFolderId, defaultTitle)
    }

    fun addAppsToFolder(folderId: String, keys: List<AppKey>): HomePage =
        HomePageEngine.addAppsToFolder(this, folderId, keys)

    fun removeAppFromFolder(
        folderId: String,
        key: AppKey,
        moveToHome: Boolean = false,
        newItemId: String = "",
        capacity: Int = 0,
        blockedSlots: Set<Int> = emptySet(),
        cols: Int = 4
    ): HomePage = HomePageEngine.removeAppFromFolder(
        this, folderId, key, moveToHome, newItemId, capacity, blockedSlots, cols
    )

    fun ungroupFolder(
        folderId: String,
        capacity: Int = 0,
        blockedSlots: Set<Int> = emptySet(),
        cols: Int = 4
    ): HomePage = HomePageEngine.ungroupFolder(this, folderId, capacity, blockedSlots, cols)

    fun resolveSlots(capacity: Int, blockedSlots: Set<Int> = emptySet(), cols: Int = 4): Map<Int, WorkspaceItem> =
        HomePageEngine.resolveSlots(this, capacity, blockedSlots, cols)

    fun placeItemAtSlot(
        itemId: String,
        targetSlot: Int,
        capacity: Int,
        blockedSlots: Set<Int> = emptySet(),
        cols: Int = 4
    ): HomePage = HomePageEngine.placeItemAtSlot(this, itemId, targetSlot, capacity, blockedSlots, cols)

    fun insertItemAtSlot(
        item: WorkspaceItem,
        targetSlot: Int,
        capacity: Int,
        blockedSlots: Set<Int> = emptySet(),
        cols: Int = 4
    ): HomePage = HomePageEngine.insertItemAtSlot(this, item, targetSlot, capacity, blockedSlots, cols)

    fun gridRows(isPrimaryPage: Boolean, gridRows: Int): Int =
        HomePageEngine.gridRows(isPrimaryPage, gridRows)

    fun effectiveWidgets(cols: Int, rows: Int): List<HomeWidgetItem> =
        HomePageEngine.effectiveWidgets(this, cols, rows)

    fun allBlockedWidgetSlots(cols: Int, rows: Int, excludeWidgetId: String? = null): Set<Int> =
        HomePageEngine.allBlockedWidgetSlots(this, cols, rows, excludeWidgetId)

    fun findBestWidgetPlacement(
        colSpan: Int,
        rowSpan: Int,
        cols: Int,
        rows: Int,
        excludeWidgetId: String? = null
    ): Pair<Int, Int> = HomePageEngine.findBestWidgetPlacement(this, colSpan, rowSpan, cols, rows, excludeWidgetId)

    fun placeOrUpdateWidget(widget: HomeWidgetItem, cols: Int, rows: Int): HomePage =
        HomePageEngine.placeOrUpdateWidget(this, widget, cols, rows)

    fun addWidgetToExistingItem(
        widgetItemId: String,
        newAppWidgetId: Int,
        cols: Int,
        rows: Int
    ): HomePage = HomePageEngine.addWidgetToExistingItem(this, widgetItemId, newAppWidgetId, cols, rows)

    fun applyRestoredWidgetToItem(
        widgetItemId: String,
        newAppWidgetId: Int,
        restoredProviderComponent: String,
        cols: Int,
        rows: Int
    ): HomePage = HomePageEngine.applyRestoredWidgetToItem(
        this, widgetItemId, newAppWidgetId, restoredProviderComponent, cols, rows
    )

    fun cycleWidgetInItem(widgetItemId: String, nextIndex: Int, cols: Int, rows: Int): HomePage =
        HomePageEngine.cycleWidgetInItem(this, widgetItemId, nextIndex, cols, rows)

    fun setWidgetSmartRotate(widgetItemId: String, enabled: Boolean, cols: Int, rows: Int): HomePage =
        HomePageEngine.setWidgetSmartRotate(this, widgetItemId, enabled, cols, rows)

    fun removeWidgetFromItem(
        widgetItemId: String,
        removeIndex: Int,
        cols: Int,
        rows: Int
    ): Pair<HomePage, Int?> = HomePageEngine.removeWidgetFromItem(this, widgetItemId, removeIndex, cols, rows)

    fun itemCapacity(isPrimaryPage: Boolean, gridColumns: Int, gridRows: Int): Int =
        HomePageEngine.itemCapacity(this, isPrimaryPage, gridColumns, gridRows)
}

@Serializable
data class OrbitLayout(
    val dock: List<WorkspaceItem> = emptyList(),
    val homeItems: List<WorkspaceItem> = emptyList(),
    val secondaryItems: List<WorkspaceItem> = emptyList(),
    val widgetStack: WidgetStackConfig = WidgetStackConfig(),
    val pages: List<HomePage> = emptyList(),
    val popupWidgets: Map<String, PopupWidgetBinding> = emptyMap(),
    val iconSwipeDownShortcuts: Map<String, String> = emptyMap(),
    val feedWidgetId: Int = 0,
    val primaryPageId: String? = null,
    val pendingPopupWidgets: List<BackupPopupWidgetSpec> = emptyList(),
    val pendingFeedWidget: WidgetProviderBackup? = null
) {
    fun hasPendingRestorableWidgets(): Boolean =
        pendingPopupWidgets.isNotEmpty() ||
            (feedWidgetId <= 0 && pendingFeedWidget != null) ||
            effectivePages().any { page -> page.widgets.any { it.pendingRestoreProviders.isNotEmpty() } }

    fun pendingPopupWidgetFor(appStorageKey: String): BackupPopupWidgetSpec? =
        pendingPopupWidgets.firstOrNull { it.appStorageKey == appStorageKey }

    fun hasPopupWidgetOrPending(appStorageKey: String): Boolean =
        popupWidgets.containsKey(appStorageKey) || pendingPopupWidgets.any { it.appStorageKey == appStorageKey }

    fun effectivePages(): List<HomePage> =
        if (pages.isNotEmpty()) pages else listOf(HomePage("page_0", homeItems, widgetStack))

    fun primaryPageIndex(): Int {
        val list = effectivePages()
        val id = primaryPageId ?: return 0
        return list.indexOfFirst { it.id == id }.takeIf { it >= 0 } ?: 0
    }

    fun withPages(newPages: List<HomePage>): OrbitLayout {
        val safe = if (newPages.isEmpty()) listOf(HomePage("page_0")) else newPages.take(MAX_HOME_PAGES)
        return copy(
            pages = safe,
            homeItems = safe.first().items,
            widgetStack = safe.first().widgetStack
        )
    }

    fun withUpdatedPage(index: Int, transform: (HomePage) -> HomePage): OrbitLayout {
        val current = effectivePages().toMutableList()
        if (index !in current.indices) return this
        current[index] = transform(current[index])
        return withPages(current)
    }

    fun addHomePage(newId: String): OrbitLayout {
        val current = effectivePages()
        if (current.size >= MAX_HOME_PAGES) return this
        return withPages(current + HomePage(id = newId))
    }

    fun removeHomePage(index: Int): Pair<OrbitLayout, List<Int>> {
        val current = effectivePages()
        if (index <= 0 || index !in current.indices) return this to emptyList()
        val removed = current[index]
        val removedWidgets = removed.widgetStack.widgetIds + removed.widgets.flatMap { it.widgetIds }
        val next = current.toMutableList().apply { removeAt(index) }
        return withPages(next) to removedWidgets.distinct()
    }

    fun pruneEmptyPages(keepPageIds: Set<String> = emptySet()): OrbitLayout =
        OrbitLayoutEngine.pruneEmptyPages(this, keepPageIds)

    fun moveDockItem(fromIndex: Int, toIndex: Int): OrbitLayout {
        if (fromIndex == toIndex || fromIndex !in dock.indices || toIndex !in dock.indices) return this
        val next = dock.toMutableList()
        val moved = next.removeAt(fromIndex)
        next.add(toIndex, moved)
        return copy(dock = next)
    }

    fun rebalanceOverflow(
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): OrbitLayout = OrbitLayoutEngine.rebalanceOverflow(this, gridColumns, gridRows, newPageIdProvider)

    fun moveItemBetweenPages(
        fromPageIndex: Int,
        itemId: String,
        toPageIndex: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.moveItemBetweenPages(
        this, fromPageIndex, itemId, toPageIndex, gridColumns, gridRows, newPageIdProvider
    )

    fun moveItemBetweenPagesAt(
        fromPageIndex: Int,
        itemId: String,
        toPageIndex: Int,
        targetSlotIndex: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.moveItemBetweenPagesAt(
        this, fromPageIndex, itemId, toPageIndex, targetSlotIndex, gridColumns, gridRows, newPageIdProvider
    )

    fun moveItemToPageSlot(
        fromPageIndex: Int,
        itemId: String,
        toPageIndex: Int,
        targetSlot: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.moveItemToPageSlot(
        this, fromPageIndex, itemId, toPageIndex, targetSlot, gridColumns, gridRows, newPageIdProvider
    )

    fun groupItemAcrossPages(
        fromPageIndex: Int,
        draggedItemId: String,
        toPageIndex: Int,
        targetItemId: String,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.groupItemAcrossPages(
        this, fromPageIndex, draggedItemId, toPageIndex, targetItemId, newFolderId, defaultTitle
    )

    fun moveHomeItemToDock(
        fromPageIndex: Int,
        itemId: String,
        dockInsertIndex: Int,
        maxDockSlots: Int = 4
    ): OrbitLayout = OrbitLayoutEngine.moveHomeItemToDock(this, fromPageIndex, itemId, dockInsertIndex, maxDockSlots)

    fun moveDockItemToHomeSlot(
        dockItemId: String,
        toPageIndex: Int,
        targetSlot: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.moveDockItemToHomeSlot(
        this, dockItemId, toPageIndex, targetSlot, gridColumns, gridRows, newPageIdProvider
    )

    fun moveFolderAppToHomeSlot(
        folderId: String,
        appKey: AppKey,
        toPageIndex: Int,
        targetSlot: Int,
        newItemId: String,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.moveFolderAppToHomeSlot(
        this, folderId, appKey, toPageIndex, targetSlot, newItemId, gridColumns, gridRows, newPageIdProvider
    )

    fun moveFolderAppToDock(
        folderId: String,
        appKey: AppKey,
        dockInsertIndex: Int,
        newItemId: String,
        maxDockSlots: Int = 4
    ): OrbitLayout = OrbitLayoutEngine.moveFolderAppToDock(
        this, folderId, appKey, dockInsertIndex, newItemId, maxDockSlots
    )

    fun toggleFolderCoverMode(folderId: String): OrbitLayout =
        OrbitLayoutEngine.toggleFolderCoverMode(this, folderId)

    fun insertNewAppAtHomeSlot(
        appKey: AppKey,
        toPageIndex: Int,
        targetSlot: Int,
        newItemId: String,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.insertNewAppAtHomeSlot(
        this, appKey, toPageIndex, targetSlot, newItemId, gridColumns, gridRows, newPageIdProvider
    )

    fun groupNewAppWithHomeItem(
        appKey: AppKey,
        toPageIndex: Int,
        targetItemId: String,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.groupNewAppWithHomeItem(
        this, appKey, toPageIndex, targetItemId, newFolderId, defaultTitle
    )

    fun insertNewAppToDock(
        appKey: AppKey,
        dockInsertIndex: Int,
        newItemId: String,
        maxDockSlots: Int = 4
    ): OrbitLayout = OrbitLayoutEngine.insertNewAppToDock(
        this, appKey, dockInsertIndex, newItemId, maxDockSlots
    )

    fun pinShortcutToHome(
        shortcut: WorkspaceItem.Shortcut,
        pageIndex: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.pinShortcutToHome(
        this, shortcut, pageIndex, gridColumns, gridRows, newPageIdProvider
    )

    fun pinShortcutToDock(
        shortcut: WorkspaceItem.Shortcut,
        maxDockSlots: Int = 4
    ): OrbitLayout = OrbitLayoutEngine.pinShortcutToDock(this, shortcut, maxDockSlots)

    fun reorderHomePages(fromIndex: Int, toIndex: Int): OrbitLayout =
        OrbitLayoutEngine.reorderHomePages(this, fromIndex, toIndex)

    fun setPrimaryHomePage(pageIndex: Int): OrbitLayout =
        OrbitLayoutEngine.setPrimaryHomePage(this, pageIndex)

    fun moveWidgetBetweenPages(
        fromPageIndex: Int,
        widgetItemId: String,
        toPageIndex: Int,
        targetCol: Int,
        targetRow: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.moveWidgetBetweenPages(
        this, fromPageIndex, widgetItemId, toPageIndex, targetCol, targetRow, gridColumns, gridRows, newPageIdProvider
    )

    fun stackWidgets(
        sourcePageIndex: Int,
        sourceWidgetItemId: String,
        targetPageIndex: Int,
        targetWidgetItemId: String,
        gridColumns: Int,
        gridRows: Int
    ): OrbitLayout = OrbitLayoutEngine.stackWidgets(
        this, sourcePageIndex, sourceWidgetItemId, targetPageIndex, targetWidgetItemId, gridColumns, gridRows
    )

    fun toggleFolderLargeMode(
        pageIndex: Int,
        folderId: String,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): OrbitLayout = OrbitLayoutEngine.toggleFolderLargeMode(
        this, pageIndex, folderId, gridColumns, gridRows, newPageIdProvider
    )

    fun batchMoveItemsToPage(
        sourcePageIndex: Int,
        itemIds: List<String>,
        targetPageIndex: Int,
        startSlot: Int,
        gridColumns: Int,
        gridRows: Int,
        newPageIdProvider: () -> String
    ): Pair<OrbitLayout, Int> = OrbitLayoutEngine.batchMoveItemsToPage(
        this, sourcePageIndex, itemIds, targetPageIndex, startSlot, gridColumns, gridRows, newPageIdProvider
    )

    fun batchGroupItemsIntoFolder(
        pageIndex: Int,
        itemIds: List<String>,
        newFolderId: String,
        defaultTitle: String = "Folder"
    ): OrbitLayout = OrbitLayoutEngine.batchGroupItemsIntoFolder(
        this, pageIndex, itemIds, newFolderId, defaultTitle
    )

    fun batchRemoveItems(
        pageIndex: Int,
        itemIds: Set<String>
    ): OrbitLayout = OrbitLayoutEngine.batchRemoveItems(this, pageIndex, itemIds)

    companion object {
        const val MAX_HOME_PAGES = 8
    }
}

@Serializable
enum class SwipeDownAction {
    COMMAND_PALETTE,
    NOTIFICATION_SHADE
}

@Serializable
enum class PlaceCardActionType {
    APP,
    QR_TEXT,
    PASS_IMAGE
}

@Serializable
data class PlaceBranchPin(
    val latitude: Double,
    val longitude: Double,
    val label: String = ""
)

@Serializable
data class InstantPlaceCard(
    val id: String,
    val name: String,
    val subtitle: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    val radiusMeters: Int = 1500,
    val calendarKeywords: List<String> = emptyList(),
    val actionType: PlaceCardActionType = PlaceCardActionType.APP,
    val targetPackage: String = "",
    val targetShortcutId: String = "",
    val targetShortcutLabel: String = "",
    val qrContent: String = "",
    val passImageFileName: String? = null,
    val enabled: Boolean = true,
    val extraPins: List<PlaceBranchPin> = emptyList(),
    val matchAnyBranchOnline: Boolean = false
)

@Serializable
enum class FocusMode {
    ALL,
    WORK,
    PERSONAL,
    EVENING
}

@Serializable
enum class IconShape(val displayName: String) {
    SQUIRCLE("Squircle"),
    CIRCLE("Circle"),
    COOKIE_4("4-Sided Cookie"),
    COOKIE_7("7-Sided Cookie"),
    ARCH("Arch"),
    CLOVER("Clover")
}

@Serializable
enum class DockSearchAction(val displayName: String) {
    LENS("Visual Search"),
    ASSISTANT("Assistant"),
    VOICE("Voice Search"),
    SONG_SEARCH("Song Search"),
    TRANSLATE("Translate"),
    FLASHLIGHT("Flashlight"),
    QUICK_NOTE("Quick Note")
}

@Serializable
enum class DockSearchProvider(val displayName: String, val subtitle: String) {
    ORBIT_PALETTE("Orbit Palette", "Apps, contacts, math, commands & web"),
    GOOGLE("Google Search", "Open Google search or browser fallback"),
    DUCKDUCKGO("DuckDuckGo", "Privacy-focused web search"),
    BRAVE("Brave Search", "Independent privacy web search"),
    STARTPAGE("Startpage", "Private web search"),
    SYSTEM_DEFAULT("System Search", "Use your phone's default search assistant")
}

@Serializable
enum class AccentPaletteMode(val displayName: String, val subtitle: String) {
    SYSTEM_DYNAMIC("System Dynamic", "Follow wallpaper Material You palette"),
    COBALT("Orbit Cobalt", "Crisp universal sapphire accent"),
    SAGE("Orbit Sage", "Calm botanical eucalyptus accent"),
    TERRACOTTA("Orbit Terracotta", "Warm clay & amber accent"),
    SLATE("Orbit Slate", "Minimal neutral graphite accent"),
    AMETHYST("Orbit Amethyst", "Vibrant twilight violet accent")
}

@Serializable
enum class WallpaperLabelContrast(val displayName: String, val subtitle: String) {
    AUTO("Auto", "Adapt label ink to wallpaper luminance"),
    LIGHT_TEXT("Light Labels", "Force bright white labels with soft shadow"),
    DARK_TEXT("Dark Labels", "Force dark ink labels for bright wallpapers")
}

@Serializable
enum class BlurStyle(val displayName: String, val subtitle: String) {
    AUTO("Auto (Recommended)", "Hardware blur where smooth, frosted scrim on throttled devices"),
    HARDWARE("Hardware Blur", "Force Android blur surfaces when supported by OS"),
    FROSTED_SCRIM("Frosted Scrim", "High-contrast translucent glass without GPU blur"),
    SOLID("Solid Surfaces", "Opaque M3 surfaces for maximum speed & battery")
}

@Serializable
enum class HapticIntensity(val displayName: String, val subtitle: String) {
    STANDARD("Standard", "Crisp tactile feedback across gestures & sheets"),
    LIGHT("Light", "Subtle micro-ticks ideal for gentle linear motors"),
    OFF("Off", "Disable launcher haptic feedback")
}

@Serializable
enum class HomeGestureSlot(val prefKey: String, val displayName: String) {
    SWIPE_UP("swipe_up", "Swipe Up"),
    SWIPE_DOWN("swipe_down", "Swipe Down"),
    DOUBLE_TAP("double_tap", "Double-Tap Empty Space"),
    TWO_FINGER_DOWN("two_finger_down", "Two-Finger Swipe Down"),
    TWO_FINGER_UP("two_finger_up", "Two-Finger Swipe Up"),
    PINCH_IN("pinch_in", "Pinch In")
}

@Serializable
enum class HomeGestureAction(val displayName: String, val subtitle: String) {
    NONE("Do Nothing", "Disable this gesture"),
    COMMAND_PALETTE("Open Command Palette", "Instant apps, math, slash commands & search"),
    APP_DRAWER("Open App Drawer", "Browse all apps with alphabet scrubber"),
    NOTIFICATION_SHADE("Expand Notifications", "Pull down system notification shade"),
    QUICK_SETTINGS("Expand Quick Settings", "Pull down system Quick Settings tiles"),
    LOCK_SCREEN("Lock Screen", "Biometric-safe lock via Accessibility"),
    TOGGLE_FLASHLIGHT("Toggle Flashlight", "Instant rear LED torch on/off"),
    AUDIO_OUTPUT("Audio Output Switcher", "Switch between Phone, earbuds & speakers"),
    VOICE_SEARCH("Voice Search", "Launch voice search or assistant"),
    GOOGLE_LENS("Visual Search", "Camera visual search & live translation"),
    EDIT_MODE("Toggle Edit Mode", "Rearrange Home icons, widgets & pages"),
    CYCLE_FOCUS_MODE("Cycle Focus Mode", "Rotate All › Work › Personal › Evening"),
    RECENT_APPS("Recent Apps", "Open Android Recents overview"),
    TAKE_SCREENSHOT("Take Screenshot", "Capture screen via Accessibility"),
    ORBIT_SETTINGS("Orbit Settings", "Open Orbit Settings Hub"),
    OPEN_PRIVATE_VAULT("Private Vault", "Biometric vault for hidden apps & private notes"),
    OPEN_APP("Launch Specific App…", "Open any installed app directly")
}

@Serializable
enum class SmartspacePosition(val displayName: String) {
    TOP("Top of Home"),
    BOTTOM("Bottom (One-Handed)")
}

@Serializable
data class CustomAppBang(
    val id: String,
    val prefix: String,
    val label: String,
    val urlTemplate: String,
    val preferredPackage: String? = null
)

@Serializable
enum class FeedSectionId(val displayName: String) {
    MEDIA("Now Playing"),
    AUDIO_OUTPUT("Audio Output"),
    FOCUS_MODE("Focus Mode"),
    FOCUS_TIMER("Focus Timer"),
    AGENDA("Upcoming Agenda"),
    QUIET_DIGEST("Quiet Digest"),
    NOTES("Quick Notes & Tasks"),
    WIDGET("Pinned Widget");

    companion object {
        val DEFAULT_ORDER: List<FeedSectionId> = entries.toList()

        fun normalize(raw: List<FeedSectionId>): List<FeedSectionId> {
            val ordered = ArrayList<FeedSectionId>(entries.size)
            for (item in raw) {
                if (item !in ordered) ordered += item
            }
            for (item in DEFAULT_ORDER) {
                if (item !in ordered) ordered += item
            }
            return ordered
        }

        fun move(order: List<FeedSectionId>, id: FeedSectionId, delta: Int): List<FeedSectionId> {
            val normalized = normalize(order).toMutableList()
            val curIdx = normalized.indexOf(id)
            if (curIdx < 0) return normalized
            val targetIdx = (curIdx + delta).coerceIn(0, normalized.lastIndex)
            if (targetIdx == curIdx) return normalized
            normalized.removeAt(curIdx)
            normalized.add(targetIdx, id)
            return normalized
        }

        fun moveIndex(order: List<FeedSectionId>, fromIndex: Int, toIndex: Int): List<FeedSectionId> {
            val normalized = normalize(order).toMutableList()
            if (fromIndex !in normalized.indices || toIndex !in normalized.indices || fromIndex == toIndex) {
                return normalized
            }
            val item = normalized.removeAt(fromIndex)
            normalized.add(toIndex, item)
            return normalized
        }
    }
}

@Serializable
data class OrbitPrefs(
    val gridColumns: Int = 4,
    val gridRows: Int = 4,
    val themedIcons: Boolean = false,
    val autoMonochrome: Boolean = false,
    val iconShape: IconShape = IconShape.SQUIRCLE,
    val showHomeLabels: Boolean = true,
    val dockSearchAction: DockSearchAction = DockSearchAction.LENS,
    val dockSearchProvider: DockSearchProvider = DockSearchProvider.ORBIT_PALETTE,
    val accentPaletteMode: AccentPaletteMode = AccentPaletteMode.SYSTEM_DYNAMIC,
    val wallpaperLabelContrast: WallpaperLabelContrast = WallpaperLabelContrast.AUTO,
    val blurStyle: BlurStyle = BlurStyle.AUTO,
    val hapticIntensity: HapticIntensity = HapticIntensity.STANDARD,
    val preferredWeatherPackage: String = "",
    val preferredAssistantPackage: String = "",
    val wallpaperParallaxEnabled: Boolean = true,
    val blurEnabled: Boolean = true,
    val hapticsEnabled: Boolean = true,
    val swipeDownAction: SwipeDownAction = SwipeDownAction.COMMAND_PALETTE,
    val doubleTapLock: Boolean = true,
    val gestureSwipeUp: HomeGestureAction? = null,
    val gestureSwipeDown: HomeGestureAction? = null,
    val gestureDoubleTap: HomeGestureAction? = null,
    val gestureTwoFingerDown: HomeGestureAction? = null,
    val gestureTwoFingerUp: HomeGestureAction? = null,
    val gesturePinchIn: HomeGestureAction? = null,
    val gestureAppTargets: Map<String, String> = emptyMap(),
    val showFeedPage: Boolean = true,
    val showSecondaryPage: Boolean = false,
    val showDockSearchPill: Boolean = true,
    val showRecentDockApp: Boolean = true,
    val smartAudioDockEnabled: Boolean = true,
    val screenshotActionsEnabled: Boolean = true,
    val smartspaceShowCalendar: Boolean = true,
    val smartspaceShowMedia: Boolean = true,
    val smartspaceShowNotifications: Boolean = true,
    val smartspaceShowBluetooth: Boolean = true,
    val smartspaceShowAlarm: Boolean = true,
    val smartspaceShowBattery: Boolean = true,
    val smartspacePosition: SmartspacePosition = SmartspacePosition.TOP,
    val focusMode: FocusMode = FocusMode.ALL,
    val hiddenApps: Set<String> = emptySet(),
    val appAliases: Map<String, String> = emptyMap(),
    val mindfulPackages: Set<String> = emptySet(),
    val mindfulAutoReturnHome: Boolean = false,
    val keepActiveDefaultMinutes: Int = 15,
    val keepActivePulseIntervalMinutes: Int = 2,
    val keepActivePocketShield: Boolean = true,
    val keepActiveMicroScroll: Boolean = true,
    val keepActiveLockOnFinish: Boolean = true,
    val quickPopupShortcutsCollapsed: Boolean = false,
    // Quiet Digest, Event-Driven Context Modes, Usage Access, and Opt-In Online Layer
    val digestOnlyPackages: Set<String> = emptySet(),
    val contextAudioModeEnabled: Boolean = false,
    val contextMeetingModeEnabled: Boolean = false,
    val contextWindDownEnabled: Boolean = false,
    val windDownStartHour: Int = 22,
    val windDownEndHour: Int = 6,
    val usageAccessEnabled: Boolean = false,
    val onlineFeaturesEnabled: Boolean = false,
    val onlineWeatherEnabled: Boolean = true,
    val onlineAnswersEnabled: Boolean = true,
    val passiveLocationEnabled: Boolean = false,
    val manualWeatherCity: String = "",
    val manualWeatherLat: Double? = null,
    val manualWeatherLon: Double? = null,
    val weatherUseFahrenheit: Boolean = true,
    // Universal Edge Flick Overlay (opt-in, zero polling)
    val edgeFlickEnabled: Boolean = false,
    val edgeFlickSide: EdgeSide = EdgeSide.RIGHT,
    val edgeFlickVerticalPercent: Int = 32,
    val edgeFlickHeightDp: Int = 78,
    val edgeFlickOpacityPercent: Int = 52,
    val edgeFlickHideInLandscape: Boolean = true,
    val edgeFlickPinnedApps: List<String> = emptyList(),
    val edgeFlickCmdTabEnabled: Boolean = true,
    val edgeFlickSplitNudgeEnabled: Boolean = true,
    // Opt-in parked car and compulsive-check guard (zero polling, zero GPS)
    val parkedCarEnabled: Boolean = false,
    val parkedCarDeviceName: String = "",
    val compulsiveCheckGuardEnabled: Boolean = false,
    val compulsiveCheckThreshold: Int = 4,
    val autoMindfulDailyLimitMinutes: Int = 30,
    val autoMindfulScope: AutoMindfulScope = AutoMindfulScope.DISTRACTION_APPS,
    val autoMindfulExemptPackages: Set<String> = emptySet(),
    // On-device smart features (zero polling, zero extra permissions)
    val catchUpCapsuleEnabled: Boolean = true,
    val catchUpVipPackages: Set<String> = emptySet(),
    val clipboardIntentChipEnabled: Boolean = true,
    val departureCardEnabled: Boolean = true,
    // Zero-battery contextual intelligence
    val instantPlaceCardsEnabled: Boolean = true,
    val pickupRadarEnabled: Boolean = true,
    val screenshotRadarEnabled: Boolean = true,
    val ghostActionsEnabled: Boolean = true,
    val smartCheckInEnabled: Boolean = true,
    // Custom command palette bangs & first-run onboarding state
    val customAppBangs: List<CustomAppBang> = emptyList(),
    val onboardingCompleted: Boolean = false,
    // Passive once-daily foreground check against GitHub Releases (never stores tokens)
    val autoCheckUpdatesEnabled: Boolean = true,
    // User-customizable section order for the Cockpit Feed pane
    val feedSectionOrder: List<FeedSectionId> = FeedSectionId.DEFAULT_ORDER
)

@Serializable
enum class AutoMindfulScope(val displayLabel: String) {
    DISTRACTION_APPS("Social, Video & Games"),
    ALL_NON_UTILITY("All Non-Utility")
}
