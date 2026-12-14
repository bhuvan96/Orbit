package com.orbit.launcher

import android.Manifest
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.media.AudioManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.BlurEngine
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PopupWidgetBinding
import com.orbit.launcher.core.SwipeDownAction
import com.orbit.launcher.core.WidgetPlacement
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.search.ClipboardVault
import com.orbit.launcher.search.CommandPaletteOverlay
import com.orbit.launcher.search.GoogleSearchHelper
import com.orbit.launcher.smartspace.AudioOutputDevice
import com.orbit.launcher.smartspace.AudioRouteKind
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.widgets.PopupWidgetOverlay
import com.orbit.launcher.widgets.WidgetPickerSheet
import com.orbit.launcher.workspace.AppActionMenu
import com.orbit.launcher.workspace.AppDrawerSheet
import com.orbit.launcher.workspace.AppPickerSheet
import com.orbit.launcher.workspace.AudioOutputSheet
import com.orbit.launcher.workspace.DockView
import com.orbit.launcher.workspace.DragOrigin
import com.orbit.launcher.workspace.DragRootFrameLayout
import com.orbit.launcher.workspace.FeedPaneView
import com.orbit.launcher.workspace.FolderOverlay
import com.orbit.launcher.workspace.HomeCockpitView
import com.orbit.launcher.workspace.MindfulPauseOverlay
import com.orbit.launcher.workspace.PageIndicatorView
import com.orbit.launcher.workspace.SwipeShortcutPickerSheet
import com.orbit.launcher.workspace.WorkspaceDragController
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.roundToInt

class LauncherActivity : AppCompatActivity() {

    private lateinit var graph: AppGraph
    private lateinit var rootFrame: DragRootFrameLayout
    private lateinit var pager: ViewPager2
    private lateinit var feedPane: FeedPaneView
    private lateinit var bottomChrome: LinearLayout
    private lateinit var pageIndicatorView: PageIndicatorView
    private lateinit var dockView: DockView
    private lateinit var drawerSheet: AppDrawerSheet
    private lateinit var paletteOverlay: CommandPaletteOverlay
    private lateinit var folderOverlay: FolderOverlay
    private lateinit var popupWidgetOverlay: PopupWidgetOverlay
    private lateinit var mindfulPauseOverlay: MindfulPauseOverlay
    private lateinit var blurEngine: BlurEngine
    private lateinit var dragController: WorkspaceDragController

    private val clipboardVault = ClipboardVault()
    private val mindfulGraceUntilMs = HashMap<String, Long>()
    private val homePageViews = LinkedHashMap<String, HomeCockpitView>()
    private val editModeUndoStack = ArrayDeque<OrbitLayout>()
    private var latestSmartspaceCards: List<SmartspaceCard> = emptyList()
    private var latestRenderPayload: RenderPayload? = null

    private enum class WidgetTarget {
        STACK,
        FEED,
        POPUP_APP
    }

    private var pendingWidgetId: Int = AppWidgetManager.INVALID_APPWIDGET_ID
    private var pendingWidgetProvider: AppWidgetProviderInfo? = null
    private var pendingWidgetTarget: WidgetTarget = WidgetTarget.STACK
    private var pendingWidgetPageIndex: Int = 0
    private var pendingPopupApp: AppEntry? = null
    private var pendingAudioSwitchDevice: AudioOutputDevice? = null

    private var feedPageEnabled: Boolean = true
    private var currentPagerPageIds: List<String> = emptyList()
    private var currentHomePageCount: Int = 1

    private var lastTopInset: Int = 0
    private var lastBottomInset: Int = 0
    private var bottomChromeHeight: Int = 0
    private var iconsPrewarmed: Boolean = false

    private val bindWidgetLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        val id = pendingWidgetId
        val info = pendingWidgetProvider
        if (result.resultCode == RESULT_OK && id != AppWidgetManager.INVALID_APPWIDGET_ID && info != null) {
            maybeConfigureOrCommitWidget(id, info)
        } else {
            cleanupPendingWidget()
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_CONFIGURE_WIDGET) {
            val id = pendingWidgetId
            val info = pendingWidgetProvider
            if (resultCode == RESULT_OK && id != AppWidgetManager.INVALID_APPWIDGET_ID && info != null) {
                commitWidget(id, info)
            } else {
                cleanupPendingWidget()
            }
        }
    }

    private val bluetoothRoutingPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        val target = pendingAudioSwitchDevice
        pendingAudioSwitchDevice = null
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED
        if (granted) {
            graph.smartspace.audioOutputSource.onInactive()
            graph.smartspace.audioOutputSource.onActive()
            if (target != null) {
                graph.smartspace.audioOutputSource.switchToDevice(target, this)
            }
        } else if (target != null) {
            com.orbit.launcher.smartspace.AudioOutputController.openSystemOutputSwitcher(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        WindowCompat.setDecorFitsSystemWindows(window, false)

        graph = (application as OrbitApp).graph

        rootFrame = DragRootFrameLayout(this)
        pager = ViewPager2(this).apply {
            offscreenPageLimit = 2
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        feedPane = FeedPaneView(this)
        pageIndicatorView = PageIndicatorView(this)
        dockView = DockView(this)
        bottomChrome = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            clipChildren = false
            clipToPadding = false
            setPadding(dp(16), 0, dp(16), dp(12))
            addView(
                pageIndicatorView,
                LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dp(4)
                }
            )
            addView(dockView, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.height > 0 && v.height != bottomChromeHeight) {
                    bottomChromeHeight = v.height
                    applyHomeInsetsToAll()
                }
            }
        }

        drawerSheet = AppDrawerSheet(this)
        paletteOverlay = CommandPaletteOverlay(this)
        folderOverlay = FolderOverlay(this)
        popupWidgetOverlay = PopupWidgetOverlay(this)
        mindfulPauseOverlay = MindfulPauseOverlay(this)

        rootFrame.addView(pager, FrameLayout.LayoutParams(MATCH, MATCH))
        rootFrame.addView(
            bottomChrome,
            FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM)
        )
        rootFrame.addView(drawerSheet, FrameLayout.LayoutParams(MATCH, MATCH))
        rootFrame.addView(folderOverlay, FrameLayout.LayoutParams(MATCH, MATCH))
        rootFrame.addView(popupWidgetOverlay, FrameLayout.LayoutParams(MATCH, MATCH))
        rootFrame.addView(paletteOverlay, FrameLayout.LayoutParams(MATCH, MATCH))
        rootFrame.addView(mindfulPauseOverlay, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(rootFrame)

        dragController = WorkspaceDragController(
            context = this,
            rootOverlay = rootFrame,
            homePager = pager,
            pageProvider = { idx ->
                graph.store.layout.value.effectivePages().getOrNull(idx)?.id?.let { homePageViews[it] }
            },
            pageCountProvider = {
                graph.store.layout.value.effectivePages().size
            },
            onNavigateToPage = { targetIdx, createTrailing ->
                if (targetIdx < 0 || targetIdx >= OrbitLayout.MAX_HOME_PAGES) {
                    false
                } else {
                    if (createTrailing) {
                        graph.store.updateLayout { it.addHomePage("page_${UUID.randomUUID()}") }
                        setupPager(
                            showFeed = graph.store.prefs.value.showFeedPage,
                            pages = graph.store.layout.value.effectivePages(),
                            jumpToHome = false
                        )
                    }
                    val homeStart = if (feedPageEnabled) 1 else 0
                    val count = graph.store.layout.value.effectivePages().size
                    if (targetIdx < count) {
                        pager.setCurrentItem(homeStart + targetIdx, true)
                        true
                    } else {
                        false
                    }
                }
            },
            onCommitMove = { srcPageIdx, itemId, dstPageIdx, dstSlotIdx ->
                val prefs = graph.store.prefs.value
                var resolvedPage = dstPageIdx
                updateLayoutWithEditUndo { cur ->
                    val (nextLayout, actualDest) = cur.moveItemToPageSlot(
                        fromPageIndex = srcPageIdx,
                        itemId = itemId,
                        toPageIndex = dstPageIdx,
                        targetSlot = dstSlotIdx,
                        gridColumns = prefs.gridColumns,
                        gridRows = prefs.gridRows,
                        newPageIdProvider = { "page_${UUID.randomUUID()}" }
                    )
                    resolvedPage = actualDest
                    nextLayout
                }
                if (resolvedPage != dstPageIdx) {
                    pager.post {
                        val homeStart = if (feedPageEnabled) 1 else 0
                        val safe = resolvedPage.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
                        pager.setCurrentItem(homeStart + safe, true)
                    }
                }
            },
            onCommitGroup = { srcPageIdx, srcItemId, dstPageIdx, dstItemId ->
                updateLayoutWithEditUndo { cur ->
                    cur.groupItemAcrossPages(
                        fromPageIndex = srcPageIdx,
                        draggedItemId = srcItemId,
                        toPageIndex = dstPageIdx,
                        targetItemId = dstItemId,
                        newFolderId = "folder_${UUID.randomUUID()}"
                    ).first
                }
            },
            dockView = dockView,
            onCommitDropToDock = { origin, srcPageIdx, folderId, itemId, appKey, dockInsertIdx ->
                val dockCap = graph.store.prefs.value.gridColumns.coerceIn(4, 5)
                val maxPinned = (dockCap - if (graph.store.prefs.value.showRecentDockApp) 1 else 0).coerceAtLeast(3)
                updateLayoutWithEditUndo { cur ->
                    when (origin) {
                        DragOrigin.HOME_PAGE -> cur.moveHomeItemToDock(srcPageIdx, itemId, dockInsertIdx, maxPinned)
                        DragOrigin.DOCK -> {
                            val fromIdx = cur.dock.indexOfFirst { it.id == itemId }
                            if (fromIdx >= 0) cur.moveDockItem(fromIdx, dockInsertIdx.coerceIn(0, cur.dock.lastIndex)) else cur
                        }
                        DragOrigin.FOLDER -> {
                            if (folderId != null && appKey != null) {
                                cur.moveFolderAppToDock(
                                    folderId = folderId,
                                    appKey = appKey,
                                    dockInsertIndex = dockInsertIdx,
                                    newItemId = "dock_${UUID.randomUUID()}",
                                    maxDockSlots = maxPinned
                                )
                            } else cur
                        }
                    }
                }
            },
            onCommitDockToHome = { dockItemId, dstPageIdx, dstSlotIdx, mergeTargetId ->
                val prefs = graph.store.prefs.value
                var resolvedPage = dstPageIdx
                updateLayoutWithEditUndo { cur ->
                    val (movedLayout, actualDest) = cur.moveDockItemToHomeSlot(
                        dockItemId = dockItemId,
                        toPageIndex = dstPageIdx,
                        targetSlot = dstSlotIdx,
                        gridColumns = prefs.gridColumns,
                        gridRows = prefs.gridRows,
                        newPageIdProvider = { "page_${UUID.randomUUID()}" }
                    )
                    resolvedPage = actualDest
                    if (mergeTargetId != null) {
                        movedLayout.groupItemAcrossPages(
                            fromPageIndex = actualDest,
                            draggedItemId = dockItemId,
                            toPageIndex = actualDest,
                            targetItemId = mergeTargetId,
                            newFolderId = "folder_${UUID.randomUUID()}"
                        ).first
                    } else movedLayout
                }
                if (resolvedPage != dstPageIdx) {
                    pager.post {
                        val homeStart = if (feedPageEnabled) 1 else 0
                        val safe = resolvedPage.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
                        pager.setCurrentItem(homeStart + safe, true)
                    }
                }
            },
            onCommitFolderToHome = { folderId, appKey, dstPageIdx, dstSlotIdx, mergeTargetId ->
                val prefs = graph.store.prefs.value
                val newItemId = "home_${UUID.randomUUID()}"
                var resolvedPage = dstPageIdx
                updateLayoutWithEditUndo { cur ->
                    val (movedLayout, actualDest) = cur.moveFolderAppToHomeSlot(
                        folderId = folderId,
                        appKey = appKey,
                        toPageIndex = dstPageIdx,
                        targetSlot = dstSlotIdx,
                        newItemId = newItemId,
                        gridColumns = prefs.gridColumns,
                        gridRows = prefs.gridRows,
                        newPageIdProvider = { "page_${UUID.randomUUID()}" }
                    )
                    resolvedPage = actualDest
                    if (mergeTargetId != null) {
                        movedLayout.groupItemAcrossPages(
                            fromPageIndex = actualDest,
                            draggedItemId = newItemId,
                            toPageIndex = actualDest,
                            targetItemId = mergeTargetId,
                            newFolderId = "folder_${UUID.randomUUID()}"
                        ).first
                    } else movedLayout
                }
                if (resolvedPage != dstPageIdx) {
                    pager.post {
                        val homeStart = if (feedPageEnabled) 1 else 0
                        val safe = resolvedPage.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
                        pager.setCurrentItem(homeStart + safe, true)
                    }
                }
            }
        )
        rootFrame.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                updateHomeGestureExclusion()
            }
        }

        blurEngine = BlurEngine(this, pager, bottomChrome)

        wireCockpit()
        setupInsets()
        setupPager(
            showFeed = graph.store.prefs.value.showFeedPage,
            pages = graph.store.layout.value.effectivePages(),
            jumpToHome = true
        )
        observeState()
        setupBackNavigation()
        ViewCompat.requestApplyInsets(rootFrame)
    }

    private fun setupInsets() {
        ViewCompat.setOnApplyWindowInsetsListener(rootFrame) { _, insets ->
            val bars = insets.getInsets(
                WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout()
            )
            lastTopInset = bars.top
            lastBottomInset = bars.bottom
            bottomChrome.setPadding(dp(16), 0, dp(16), bars.bottom + dp(12))
            feedPane.applySystemInsets(bars.top, bars.bottom)
            drawerSheet.applySystemInsets(bars.top, bars.bottom)
            applyHomeInsetsToAll()
            insets
        }
    }

    private fun applyHomeInsetsToAll() {
        val reservedBottom = maxOf(bottomChromeHeight, lastBottomInset + dp(164)) + dp(22)
        homePageViews.values.forEach { it.applySystemInsets(lastTopInset, reservedBottom) }
    }

    override fun onPause() {
        blurEngine.clear()
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        updateHomeGestureExclusion()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            clipboardVault.captureFromClipboard(this)
        }
    }

    override fun onStart() {
        super.onStart()
        runCatching { graph.widgetHost.startListening() }
        graph.smartspace.onActive()
        graph.screenshotWatcher.checkLatestIfFresh()
        if (feedPageEnabled && pager.currentItem == 0) {
            feedPane.onFeedVisible()
        }
    }

    override fun onStop() {
        if (::dragController.isInitialized) dragController.cancelDrag()
        exitAllEditModes()
        feedPane.onFeedHidden()
        graph.smartspace.onInactive()
        runCatching { graph.widgetHost.stopListening() }
        blurEngine.clear()
        super.onStop()
    }

    override fun onDestroy() {
        if (::dragController.isInitialized) dragController.destroy()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (Intent.ACTION_MAIN == intent.action) {
            exitAllEditModes()
            closeAllOverlays()
            homePageViews.values.firstOrNull()?.smartspaceView?.resetToTopPriority()
            val homeIndex = if (feedPageEnabled) 1 else 0
            if (pager.currentItem != homeIndex) {
                pager.setCurrentItem(homeIndex, true)
            }
            updateHomeGestureExclusion()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyPaletteToAll()
    }

    private fun wireCockpit() {
        feedPane.attachWidgetHost(graph.widgetHost, graph.widgetManager)
        popupWidgetOverlay.attach(graph.widgetHost, graph.widgetManager)
        drawerSheet.attach(graph.iconPipeline)
        paletteOverlay.attach(
            graph.commandPaletteEngine,
            graph.appLauncher,
            graph.iconPipeline,
            graph.quickCapture,
            graph.catalog,
            clipboardVault
        )

        val setOverlaysOpenState: (Boolean) -> Unit = { open ->
            val imp = if (open) View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS else View.IMPORTANT_FOR_ACCESSIBILITY_YES
            pager.importantForAccessibility = imp
            bottomChrome.importantForAccessibility = imp
        }

        val updateBlur: () -> Unit = {
            val anyOpen = drawerSheet.isOpen || paletteOverlay.isOpen ||
                folderOverlay.isOpen || popupWidgetOverlay.isOpen || mindfulPauseOverlay.isOpen
            setOverlaysOpenState(anyOpen)
            blurEngine.setProgress(if (anyOpen) 1f else 0f)
            updateHomeGestureExclusion()
        }

        val onProgress: (Float) -> Unit = { p ->
            setOverlaysOpenState(p > 0f)
            if (p > 0f) blurEngine.setProgress(p) else updateBlur()
            updateHomeGestureExclusion()
        }

        drawerSheet.onBlurProgress = onProgress
        drawerSheet.onClosed = updateBlur
        paletteOverlay.onBlurProgress = onProgress
        paletteOverlay.onClosed = updateBlur
        folderOverlay.onBlurProgress = onProgress
        folderOverlay.onClosed = updateBlur
        popupWidgetOverlay.onBlurProgress = onProgress
        popupWidgetOverlay.onClosed = updateBlur
        mindfulPauseOverlay.onBlurProgress = onProgress
        mindfulPauseOverlay.onClosed = updateBlur
        mindfulPauseOverlay.onProceedLaunch = { entry, anchor, graceMinutes ->
            if (graceMinutes > 0) {
                mindfulGraceUntilMs[entry.key.packageName] =
                    System.currentTimeMillis() + graceMinutes * 60_000L
            }
            graph.appLauncher.launch(entry, anchor)
        }

        // Media controls & Audio Output Sheet
        feedPane.onMediaToggle = { graph.smartspace.mediaSource.playPause() }
        feedPane.onMediaNext = { graph.smartspace.mediaSource.next() }
        feedPane.onOpenAudioOutput = { openAudioSheet() }
        feedPane.onRefreshAudioOutput = { graph.smartspace.audioOutputSource.refresh() }
        feedPane.onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) }
        feedPane.onSelectFocusMode = { mode ->
            graph.store.updatePrefs { it.copy(focusMode = mode) }
        }
        paletteOverlay.onOpenAudioOutput = { openAudioSheet() }
        paletteOverlay.onSelectFocusMode = { mode ->
            graph.store.updatePrefs { it.copy(focusMode = mode) }
            Toast.makeText(this, "Focus: ${FocusModeFilter.label(mode)}", Toast.LENGTH_SHORT).show()
        }
        paletteOverlay.onSaveClipToNote = { text ->
            graph.store.addQuickNote(text, isTask = false)
        }
        paletteOverlay.onLaunchApp = { entry, anchor -> launchAppWithMindfulCheck(entry, anchor) }

        // Feed quick capture & feed widget
        feedPane.onAddQuickNote = { text, isTask -> graph.store.addQuickNote(text, isTask) }
        feedPane.onToggleNoteDone = { id -> graph.store.toggleNoteDone(id) }
        feedPane.onDeleteNote = { id -> graph.store.deleteNote(id) }
        feedPane.onPickFeedWidget = { beginPickWidget(WidgetTarget.FEED) }
        feedPane.onRemoveFeedWidget = {
            val oldId = graph.store.layout.value.feedWidgetId
            if (oldId > 0) runCatching { graph.widgetHost.deleteAppWidgetId(oldId) }
            graph.store.updateLayout { it.copy(feedWidgetId = 0) }
        }

        // Page Indicator dot tap
        pageIndicatorView.onPageSelected = { homeIdx ->
            val targetPos = (if (feedPageEnabled) 1 else 0) + homeIdx
            pager.setCurrentItem(targetPos, true)
        }

        // Shared App, Folder, and Dock handlers
        val launchApp: (AppEntry, View) -> Unit = { entry, view ->
            launchAppWithMindfulCheck(entry, view)
        }
        val swipeUpPopup: (AppEntry, View) -> Unit = { entry, view ->
            val binding = graph.store.layout.value.popupWidgets[entry.key.storageKey]
            if (binding != null) {
                val rect = Rect()
                view.getGlobalVisibleRect(rect)
                popupWidgetOverlay.open(entry.label, binding, rect)
            } else {
                drawerSheet.open()
            }
        }
        val openAppMenu: (AppEntry, WorkspaceItem?, View) -> Unit = { entry, _, _ ->
            val layout = graph.store.layout.value
            val pages = layout.effectivePages()
            val pageIdx = currentHomePageIndex()
            val currentPage = pages.getOrNull(pageIdx) ?: pages.first()
            val homeIndex = currentPage.items.indexOfFirst { it is WorkspaceItem.App && it.key == entry.key }
            val isOnThisPage = homeIndex >= 0
            val dockIndex = layout.dock.indexOfFirst { it is WorkspaceItem.App && it.key == entry.key }
            val isInDock = dockIndex >= 0
            val homeFolders = currentPage.items.filterIsInstance<WorkspaceItem.Folder>()

            AppActionMenu.show(
                context = this,
                entry = entry,
                layout = layout,
                appLauncher = graph.appLauncher,
                iconPipeline = graph.iconPipeline,
                isOnHome = isOnThisPage,
                isInDock = isInDock,
                homeIndex = homeIndex,
                homeItemCount = currentPage.items.size,
                dockIndex = dockIndex,
                dockItemCount = layout.dock.size,
                homeFolders = homeFolders,
                homePageCount = pages.size,
                currentPageIndex = pageIdx,
                onBindPopupWidget = { targetApp ->
                    pendingPopupApp = targetApp
                    beginPickWidget(WidgetTarget.POPUP_APP, filterPackage = targetApp.key.packageName)
                },
                onRemovePopupWidget = { targetApp ->
                    val old = layout.popupWidgets[targetApp.key.storageKey]
                    if (old != null) runCatching { graph.widgetHost.deleteAppWidgetId(old.appWidgetId) }
                    graph.store.updateLayout { cur ->
                        cur.copy(popupWidgets = cur.popupWidgets - targetApp.key.storageKey)
                    }
                },
                onToggleHome = { targetApp, remove ->
                    val prefs = graph.store.prefs.value
                    graph.store.updateLayout { cur ->
                        val updated = cur.withUpdatedPage(pageIdx) { p ->
                            if (remove) {
                                p.copy(items = p.items.filterNot { it is WorkspaceItem.App && it.key == targetApp.key })
                            } else {
                                p.copy(items = p.items + WorkspaceItem.App("home_${UUID.randomUUID()}", targetApp.key))
                            }
                        }
                        if (remove) updated else updated.rebalanceOverflow(prefs.gridColumns, prefs.gridRows) {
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
                    setHomeEditMode(currentPage.id, true)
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
                    val targetPos = (if (feedPageEnabled) 1 else 0) + destIndex
                    pager.setCurrentItem(targetPos, true)
                },
                onAddToDock = { targetApp ->
                    graph.store.updateLayout { cur ->
                        if (cur.dock.size >= 5) cur else {
                            cur.copy(dock = cur.dock + WorkspaceItem.App("dock_${UUID.randomUUID()}", targetApp.key))
                        }
                    }
                },
                onMoveDockItem = { fromIdx, toIdx ->
                    graph.store.updateLayout { cur -> cur.moveDockItem(fromIdx, toIdx) }
                },
                onRemoveFromDock = { targetApp ->
                    graph.store.updateLayout { cur ->
                        cur.copy(dock = cur.dock.filterNot { it is WorkspaceItem.App && it.key == targetApp.key })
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
                        context = this,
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

        dockView.onAppClick = launchApp
        dockView.onAppSwipeUp = swipeUpPopup
        dockView.onAppSwipeDown = { entry, v -> executeSwipeDownShortcut(entry, v) }
        dockView.onAppLongPress = openAppMenu
        dockView.onBeginDockDrag = { item, tile, rawX, rawY, ox, oy ->
            dragController.beginDockDrag(currentHomePageIndex(), item, tile, rawX, rawY, ox, oy)
        }
        dockView.isExternalDragActive = { ::dragController.isInitialized && dragController.isDragging }
        dockView.onOpenPalette = { initial -> paletteOverlay.open(initial) }
        dockView.onOpenGoogleSearch = { GoogleSearchHelper.openGoogleSearchBox(this) }
        dockView.onOpenVoiceSearch = { GoogleSearchHelper.openVoiceSearch(this) }
        dockView.onOpenGoogleLens = { GoogleSearchHelper.openGoogleLens(this) }
        dockView.onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) }

        drawerSheet.onAppClick = { entry, v ->
            drawerSheet.close()
            launchApp(entry, v)
        }
        drawerSheet.onAppSwipeUp = swipeUpPopup
        drawerSheet.onAppLongPress = { entry, v -> openAppMenu(entry, null, v) }
        drawerSheet.onOpenPalette = {
            drawerSheet.close()
            paletteOverlay.open()
        }
        drawerSheet.onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) }
        drawerSheet.onTogglePrivateSpace = { unlock -> graph.catalog.lockOrUnlockPrivateSpace(unlock) }

        val openFolder: (WorkspaceItem.Folder, View) -> Unit = { folder, _ ->
            folderOverlay.open(
                folder = folder,
                layout = graph.store.layout.value,
                catalog = graph.catalog,
                iconPipeline = graph.iconPipeline,
                prefs = graph.store.prefs.value,
                badges = OrbitNotificationListener.snapshot.value.badgeCounts
            )
        }
        val folderMenu: (WorkspaceItem.Folder, View) -> Unit = { folder, _ ->
            val pageIdx = currentHomePageIndex()
            val palette = OrbitTheme.resolve(this)
            OrbitUi.createBottomSheet(
                context = this,
                palette = palette,
                title = folder.title,
                subtitle = "${folder.apps.size} apps"
            ) { sheet, col ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = this,
                        palette = palette,
                        iconRes = R.drawable.ic_folder,
                        title = "Open Folder",
                        pos = OrbitUi.SegmentPos.TOP,
                        tintPrimary = true
                    ) {
                        sheet.dismiss()
                        openFolder(folder, rootFrame)
                    }
                )
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = this,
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
                        context = this,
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
                        context = this,
                        palette = palette,
                        iconRes = R.drawable.ic_reorder,
                        title = "Rearrange Home",
                        pos = OrbitUi.SegmentPos.MIDDLE
                    ) {
                        sheet.dismiss()
                        val pageId = graph.store.layout.value.effectivePages().getOrNull(pageIdx)?.id
                        if (pageId != null) setHomeEditMode(pageId, true)
                    }
                )
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = this,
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
        dockView.onFolderClick = openFolder
        dockView.onFolderLongPress = folderMenu

        folderOverlay.onAppClick = launchApp
        folderOverlay.onAppInfo = { app -> graph.appLauncher.openAppInfo(app) }
        folderOverlay.onAddAppsToFolder = { folder -> showAddAppsToFolderSheet(folder) }
        folderOverlay.onUngroupFolder = { folder -> ungroupFolderById(folder.id) }
        folderOverlay.onToggleCoverMode = { folder ->
            updateLayoutWithEditUndo { cur -> cur.toggleFolderCoverMode(folder.id) }
        }
        folderOverlay.onBeginFolderDrag = { folderId, entry, tile, rawX, rawY, ox, oy ->
            dragController.beginFolderDrag(folderId, entry.key, currentHomePageIndex(), tile, rawX, rawY, ox, oy)
        }
        folderOverlay.onMoveOutOfFolder = { folderId, app ->
            val prefs = graph.store.prefs.value
            updateLayoutWithEditUndo { cur ->
                val updatedPages = cur.effectivePages().map { p ->
                    p.removeAppFromFolder(folderId, app.key, moveToHome = true, newItemId = "home_${UUID.randomUUID()}")
                }
                val updatedDock = cur.dock.mapNotNull { item ->
                    if (item is WorkspaceItem.Folder && item.id == folderId) {
                        val remaining = item.apps.filterNot { it == app.key }
                        when {
                            remaining.size >= 2 -> item.copy(apps = remaining)
                            remaining.size == 1 -> WorkspaceItem.App("${item.id}_app", remaining.first())
                            else -> null
                        }
                    } else item
                }
                cur.withPages(updatedPages)
                    .copy(dock = updatedDock)
                    .rebalanceOverflow(prefs.gridColumns, prefs.gridRows) { "page_${UUID.randomUUID()}" }
            }
        }
        folderOverlay.onRenameFolder = { folderId, newTitle ->
            graph.store.updateLayout { cur ->
                val updatedPages = cur.effectivePages().map { p ->
                    p.copy(items = p.items.map {
                        if (it is WorkspaceItem.Folder && it.id == folderId) it.copy(title = newTitle) else it
                    })
                }
                cur.withPages(updatedPages).copy(
                    dock = cur.dock.map {
                        if (it is WorkspaceItem.Folder && it.id == folderId) it.copy(title = newTitle) else it
                    }
                )
            }
        }
        folderOverlay.onRemoveFromFolder = { folderId, app ->
            updateLayoutWithEditUndo { cur ->
                fun stripPages(p: HomePage): HomePage =
                    p.removeAppFromFolder(folderId, app.key, moveToHome = false)
                fun stripDock(list: List<WorkspaceItem>) = list.mapNotNull { item ->
                    if (item is WorkspaceItem.Folder && item.id == folderId) {
                        val remaining = item.apps.filterNot { it == app.key }
                        when {
                            remaining.size >= 2 -> item.copy(apps = remaining)
                            remaining.size == 1 -> WorkspaceItem.App("${item.id}_app", remaining.first())
                            else -> null
                        }
                    } else item
                }
                val updatedPages = cur.effectivePages().map { stripPages(it) }
                cur.withPages(updatedPages).copy(dock = stripDock(cur.dock))
            }
        }

        popupWidgetOverlay.onChangeWidget = { storageKey ->
            val key = com.orbit.launcher.core.AppKey.parse(storageKey)
            val entry = key?.let { graph.catalog.find(it) }
            if (entry != null) {
                pendingPopupApp = entry
                beginPickWidget(WidgetTarget.POPUP_APP, filterPackage = entry.key.packageName)
            }
        }

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                if (!feedPageEnabled) {
                    bottomChrome.visibility = View.VISIBLE
                    bottomChrome.alpha = 1f
                    bottomChrome.translationY = 0f
                    return
                }
                if (position == 0) {
                    bottomChrome.visibility = if (positionOffset > 0.02f) View.VISIBLE else View.INVISIBLE
                    bottomChrome.alpha = positionOffset
                    bottomChrome.translationY = (1f - positionOffset) * dp(56)
                } else {
                    bottomChrome.visibility = View.VISIBLE
                    bottomChrome.alpha = 1f
                    bottomChrome.translationY = 0f
                }
            }

            override fun onPageSelected(position: Int) {
                val homeStart = if (feedPageEnabled) 1 else 0
                if (feedPageEnabled && position == 0) {
                    feedPane.onFeedVisible()
                } else {
                    feedPane.onFeedHidden()
                }
                if (position >= homeStart) {
                    pageIndicatorView.setState(currentHomePageCount, position - homeStart)
                }
                updateHomeGestureExclusion()
            }

            override fun onPageScrollStateChanged(state: Int) {
                if (state == ViewPager2.SCROLL_STATE_DRAGGING) {
                    homePageViews.values.forEach { it.cancelAllPendingTouches() }
                } else if (state == ViewPager2.SCROLL_STATE_IDLE) {
                    if (::dragController.isInitialized) dragController.onPagerSettled()
                }
            }
        })
    }

    private fun obtainHomePageView(page: HomePage, index: Int): HomeCockpitView {
        val isPrimary = index == 0
        val existing = homePageViews[page.id]
        if (existing != null) return existing

        val view = HomeCockpitView(this, isPrimaryPage = isPrimary)
        view.attachWidgetHost(graph.widgetHost, graph.widgetManager)
        view.applyPalette(OrbitTheme.resolve(this))
        if (isPrimary) {
            view.submitSmartspace(latestSmartspaceCards)
            view.smartspaceView.onMediaToggle = { graph.smartspace.mediaSource.playPause() }
            view.smartspaceView.onMediaNext = { graph.smartspace.mediaSource.next() }
            view.smartspaceView.onOpenAudioOutput = { openAudioSheet() }
        }

        view.widgetStackView.onAddWidgetRequested = {
            beginPickWidget(WidgetTarget.STACK, pageIndex = currentHomePageIndex())
        }
        view.widgetStackView.onCycleWidget = { nextIndex ->
            val pIdx = currentHomePageIndex()
            graph.store.updateLayout { cur ->
                cur.withUpdatedPage(pIdx) { p ->
                    p.copy(widgetStack = p.widgetStack.copy(activeIndex = nextIndex))
                }
            }
        }
        view.widgetStackView.onOpenStackMenu = { showWidgetStackMenu(currentHomePageIndex()) }

        view.onSwipeUp = { drawerSheet.open() }
        view.onSwipeDown = {
            when (graph.store.prefs.value.swipeDownAction) {
                SwipeDownAction.COMMAND_PALETTE -> paletteOverlay.open()
                SwipeDownAction.NOTIFICATION_SHADE -> expandNotificationShade()
            }
        }
        view.onDoubleTap = {
            if (graph.store.prefs.value.doubleTapLock && !OrbitAccessibilityService.lockScreen()) {
                Toast.makeText(this, "Enable Orbit Screen Lock in Settings › Accessibility", Toast.LENGTH_SHORT).show()
            }
        }
        view.onHomeEmptyLongPress = { showHomeEmptyMenu(currentHomePageIndex()) }

        val launchApp: (AppEntry, View) -> Unit = { entry, source ->
            launchAppWithMindfulCheck(entry, source)
        }
        val swipeUpPopup: (AppEntry, View) -> Unit = { entry, source ->
            val binding = graph.store.layout.value.popupWidgets[entry.key.storageKey]
            if (binding != null) {
                val rect = Rect()
                source.getGlobalVisibleRect(rect)
                popupWidgetOverlay.open(entry.label, binding, rect)
            } else {
                drawerSheet.open()
            }
        }
        view.onAppClick = launchApp
        view.onAppSwipeUp = swipeUpPopup
        view.onAppSwipeDown = { entry, source -> executeSwipeDownShortcut(entry, source) }
        view.onAppLongPress = { entry, _, source ->
            // Delegate cleanly through DockView's shared menu callback
            dockView.onAppLongPress?.invoke(entry, WorkspaceItem.App("tmp", entry.key), source)
        }
        view.onFolderClick = { folder, source -> dockView.onFolderClick?.invoke(folder, source) }
        view.onFolderLongPress = { folder, source -> dockView.onFolderLongPress?.invoke(folder, source) }
        view.onBeginExternalDrag = { item, tile, rawX, rawY, offsetX, offsetY ->
            val srcIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (srcIdx >= 0) {
                dragController.beginDrag(srcIdx, item, tile, rawX, rawY, offsetX, offsetY)
            } else {
                false
            }
        }
        view.isExternalDragActive = { ::dragController.isInitialized && dragController.isDragging }
        view.onMergePreviewChanged = { active ->
            if (::dragController.isInitialized) dragController.setMergeVisualPreview(active)
        }
        view.onUndoClick = { undoLastEdit() }
        view.onExitEditMode = { exitAllEditModes() }
        view.onAddAppsClick = {
            showAddAppsToHomeSheet(currentHomePageIndex())
        }
        view.onEditModeChanged = { enabled ->
            if (enabled) {
                homePageViews.values.forEach { other ->
                    if (other !== view && !other.isEditMode()) other.setEditMode(true)
                }
            }
            pager.isUserInputEnabled = !::dragController.isInitialized || !dragController.isDragging
            updateHomeGestureExclusion()
        }
        view.onRemoveItem = { item ->
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
            updateLayoutWithEditUndo { cur ->
                cur.withUpdatedPage(pIdx) { p ->
                    p.copy(items = p.items.filterNot { it.id == item.id })
                }
            }
        }

        val reservedBottom = maxOf(bottomChromeHeight, lastBottomInset + dp(164)) + dp(22)
        view.applySystemInsets(lastTopInset, reservedBottom)
        view.setCanUndo(editModeUndoStack.isNotEmpty())
        if (hasActiveEditMode()) {
            view.setEditMode(true)
        }
        view.renderPage(
            page = page,
            layout = graph.store.layout.value,
            catalog = graph.catalog,
            iconPipeline = graph.iconPipeline,
            prefs = graph.store.prefs.value,
            badges = OrbitNotificationListener.snapshot.value.badgeCounts
        )
        homePageViews[page.id] = view
        return view
    }

    private fun setupPager(showFeed: Boolean, pages: List<HomePage>, jumpToHome: Boolean = false) {
        val pageIds = pages.map { it.id }
        if (showFeed == feedPageEnabled && pageIds == currentPagerPageIds && pager.adapter != null) {
            return
        }

        val prevItem = pager.currentItem
        val wasFeedEnabled = feedPageEnabled
        feedPageEnabled = showFeed
        currentPagerPageIds = pageIds
        currentHomePageCount = pages.size

        // Evict deleted HomePage views
        val activeSet = pageIds.toSet()
        homePageViews.keys.retainAll(activeSet)

        val pagerViews = ArrayList<View>(pages.size + 1)
        if (showFeed) pagerViews += feedPane
        pages.forEachIndexed { idx, p -> pagerViews += obtainHomePageView(p, idx) }

        pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount(): Int = pagerViews.size
            override fun getItemViewType(position: Int): Int = position
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val page = pagerViews[viewType]
                (page.parent as? ViewGroup)?.removeView(page)
                page.layoutParams = ViewGroup.LayoutParams(MATCH, MATCH)
                return object : RecyclerView.ViewHolder(page) {}
            }
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
        }

        val homeStart = if (showFeed) 1 else 0
        val targetPos = if (jumpToHome) {
            homeStart
        } else {
            val prevHomeIdx = (prevItem - if (wasFeedEnabled) 1 else 0).coerceIn(0, pages.lastIndex)
            homeStart + prevHomeIdx
        }
        pager.setCurrentItem(targetPos, false)
        pageIndicatorView.setState(pages.size, (targetPos - homeStart).coerceAtLeast(0))
        applyHomeInsetsToAll()
        feedPane.applySystemInsets(lastTopInset, lastBottomInset)
        drawerSheet.applySystemInsets(lastTopInset, lastBottomInset)
        updateHomeGestureExclusion()
    }

    private fun currentHomePageIndex(): Int {
        val homeStart = if (feedPageEnabled) 1 else 0
        return (pager.currentItem - homeStart).coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
    }

    private fun observeState() {
        applyPaletteToAll()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    combine(
                        combine(
                            graph.store.prefs,
                            graph.store.layout,
                            graph.catalog.snapshot,
                            ::Triple
                        ),
                        combine(
                            OrbitNotificationListener.snapshot.map { it.badgeCounts }.distinctUntilChanged(),
                            graph.store.launchCounts,
                            graph.store.recentLaunches,
                            ::Triple
                        )
                    ) { (prefs, layout, catalogSnap), (badgeCounts, counts, recents) ->
                        RenderPayload(prefs, layout, catalogSnap, badgeCounts, counts, recents)
                    }.distinctUntilChanged().collect { payload ->
                        latestRenderPayload = payload
                        blurEngine.setEnabled(payload.prefs.blurEnabled)
                        feedPane.updateFocusMode(payload.prefs.focusMode)
                        val pages = payload.layout.effectivePages()
                        currentHomePageCount = pages.size
                        setupPager(payload.prefs.showFeedPage, pages, jumpToHome = false)

                        val filteredBadges = filteredBadgesFor(payload)
                        renderDock(payload, filteredBadges)
                        pages.forEachIndexed { idx, page ->
                            obtainHomePageView(page, idx).renderPage(
                                page = page,
                                layout = payload.layout,
                                catalog = graph.catalog,
                                iconPipeline = graph.iconPipeline,
                                prefs = payload.prefs,
                                badges = filteredBadges
                            )
                        }
                        pageIndicatorView.setState(pages.size, currentHomePageIndex())
                        bottomChrome.post { applyHomeInsetsToAll() }
                        updateHomeGestureExclusion()

                        drawerSheet.submitData(
                            snapshot = payload.catalog,
                            layout = payload.layout,
                            prefs = payload.prefs,
                            launchCounts = payload.counts,
                            badgeCounts = filteredBadges
                        )
                        feedPane.updateFeedWidget(payload.layout.feedWidgetId)

                        if (!iconsPrewarmed && payload.catalog.apps.isNotEmpty()) {
                            iconsPrewarmed = true
                            val dockKeys = payload.layout.dock.filterIsInstance<WorkspaceItem.App>().map { it.key }
                            val pageKeys = pages.firstOrNull()?.items?.filterIsInstance<WorkspaceItem.App>()?.map { it.key }.orEmpty()
                            val entries = (dockKeys + pageKeys).distinct().mapNotNull { graph.catalog.find(it) }
                            graph.iconPipeline.prewarm(entries, dp(59))
                        }
                    }
                }

                launch {
                    graph.smartspace.cards.collect { cards ->
                        latestSmartspaceCards = cards
                        homePageViews.values.firstOrNull()?.submitSmartspace(cards)
                    }
                }

                launch {
                    graph.smartspace.calendarSource.events.collect { events ->
                        feedPane.updateAgenda(events)
                    }
                }

                launch {
                    graph.smartspace.mediaSource.media.collect { media ->
                        feedPane.updateMedia(media)
                        latestRenderPayload?.let { payload ->
                            renderDock(payload, filteredBadgesFor(payload))
                        }
                    }
                }

                launch {
                    graph.smartspace.bluetoothSource.devices.collect { bt ->
                        feedPane.updateBluetooth(bt)
                    }
                }

                launch {
                    graph.smartspace.audioOutputSource.snapshot.collect { audio ->
                        feedPane.updateAudioOutput(audio)
                        latestRenderPayload?.let { payload ->
                            renderDock(payload, filteredBadgesFor(payload))
                        }
                    }
                }

                launch {
                    graph.store.notes.collect { notes ->
                        feedPane.updateNotes(notes)
                    }
                }
            }
        }
    }

    private fun applyPaletteToAll() {
        val palette = OrbitTheme.resolve(this)
        val prefs = graph.store.prefs.value
        homePageViews.values.forEach { it.applyPalette(palette) }
        dockView.applyPalette(palette)
        pageIndicatorView.applyPalette(palette)
        feedPane.applyPalette(palette)
        drawerSheet.applyTheme(palette, prefs)
        paletteOverlay.applyTheme(palette, prefs)
        folderOverlay.applyPalette(palette)
        popupWidgetOverlay.applyPalette(palette)
        mindfulPauseOverlay.applyPalette(palette)
        if (::dragController.isInitialized) {
            dragController.applyPalette(palette)
        }
    }

    private fun launchAppWithMindfulCheck(entry: AppEntry, source: View?) {
        val prefs = graph.store.prefs.value
        val pkg = entry.key.packageName
        val now = System.currentTimeMillis()
        val graceUntil = mindfulGraceUntilMs[pkg] ?: 0L
        if (pkg in prefs.mindfulPackages && now > graceUntil) {
            mindfulPauseOverlay.open(entry, source, graph.iconPipeline)
            return
        }
        graph.appLauncher.launch(entry, source)
    }

    private fun executeSwipeDownShortcut(entry: AppEntry, source: View?) {
        val target = graph.store.layout.value.iconSwipeDownShortcuts[entry.key.storageKey] ?: return
        when (target) {
            SwipeShortcutPickerSheet.ACTION_SEARCH -> paletteOverlay.open()
            SwipeShortcutPickerSheet.ACTION_NOTE -> paletteOverlay.open("n ")
            SwipeShortcutPickerSheet.ACTION_AUDIO -> openAudioSheet()
            SwipeShortcutPickerSheet.ACTION_LOCK -> {
                if (!OrbitAccessibilityService.lockScreen()) {
                    Toast.makeText(this, "Enable Orbit Screen Lock in Settings › Accessibility", Toast.LENGTH_SHORT).show()
                }
            }
            else -> {
                val targetKey = AppKey.parse(target) ?: return
                val targetEntry = graph.catalog.find(targetKey) ?: return
                launchAppWithMindfulCheck(targetEntry, source)
            }
        }
    }

    private fun filteredBadgesFor(payload: RenderPayload): Map<String, Int> {
        if (payload.prefs.focusMode == FocusMode.ALL || payload.badges.isEmpty()) return payload.badges
        val workPackages = payload.catalog.apps
            .asSequence()
            .filter { it.profile == ProfileKind.WORK }
            .mapTo(HashSet()) { it.key.packageName }
        return FocusModeFilter.filterBadges(
            badges = payload.badges,
            focusMode = payload.prefs.focusMode,
            workPackages = workPackages,
            mindfulPackages = payload.prefs.mindfulPackages
        )
    }

    private fun renderDock(payload: RenderPayload, badges: Map<String, Int>) {
        val audioSnap = graph.smartspace.audioOutputSource.snapshot.value
        val btConnected = audioSnap.devices.any {
            it.isConnected && it.supportsMediaAudio &&
                (it.kind == AudioRouteKind.BLUETOOTH_AUDIO || it.kind == AudioRouteKind.WIRED || it.kind == AudioRouteKind.CAST)
        }
        val activeMediaPkg = graph.smartspace.mediaSource.media.value?.packageName
        val audioPkgs = payload.catalog.apps
            .asSequence()
            .filter { it.isAudioApp }
            .mapTo(HashSet()) { it.key.packageName }
        dockView.render(
            layout = payload.layout,
            catalog = graph.catalog,
            iconPipeline = graph.iconPipeline,
            prefs = payload.prefs,
            badges = badges,
            recentLaunches = payload.recentLaunches,
            launchCounts = payload.counts,
            bluetoothAudioConnected = btConnected,
            activeMediaPackage = activeMediaPkg,
            audioAppPackages = audioPkgs
        )
    }

    private fun beginPickWidget(
        target: WidgetTarget,
        filterPackage: String? = null,
        pageIndex: Int = currentHomePageIndex()
    ) {
        WidgetPickerSheet.show(this, filterPackage) { info ->
            val widgetId = graph.widgetHost.allocateAppWidgetId()
            pendingWidgetId = widgetId
            pendingWidgetProvider = info
            pendingWidgetTarget = target
            pendingWidgetPageIndex = pageIndex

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
                bindWidgetLauncher.launch(intent)
            }
        }
    }

    private fun maybeConfigureOrCommitWidget(widgetId: Int, info: AppWidgetProviderInfo) {
        if (info.configure != null) {
            runCatching {
                graph.widgetHost.startAppWidgetConfigureActivityForResult(
                    this,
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
        when (pendingWidgetTarget) {
            WidgetTarget.STACK -> {
                val pIdx = pendingWidgetPageIndex
                val prefs = graph.store.prefs.value
                graph.store.updateLayout { layout ->
                    layout.withUpdatedPage(pIdx) { p ->
                        val nextIds = p.widgetStack.widgetIds + widgetId
                        p.copy(
                            widgetStack = p.widgetStack.copy(
                                widgetIds = nextIds,
                                activeIndex = nextIds.lastIndex,
                                dismissedEmpty = false
                            )
                        )
                    }.rebalanceOverflow(prefs.gridColumns, prefs.gridRows) {
                        "page_${UUID.randomUUID()}"
                    }
                }
            }
            WidgetTarget.FEED -> {
                val oldId = graph.store.layout.value.feedWidgetId
                if (oldId > 0) runCatching { graph.widgetHost.deleteAppWidgetId(oldId) }
                graph.store.updateLayout { it.copy(feedWidgetId = widgetId) }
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
                        cur.copy(popupWidgets = cur.popupWidgets + (app.key.storageKey to binding))
                    }
                    Toast.makeText(this, "Swipe up on ${app.label} to open widget", Toast.LENGTH_SHORT).show()
                }
            }
        }
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        pendingWidgetProvider = null
        pendingPopupApp = null
    }

    private fun cleanupPendingWidget() {
        if (pendingWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            runCatching { graph.widgetHost.deleteAppWidgetId(pendingWidgetId) }
        }
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        pendingWidgetProvider = null
        pendingPopupApp = null
    }

    private fun showWidgetStackMenu(pageIndex: Int) {
        val page = graph.store.layout.value.effectivePages().getOrNull(pageIndex) ?: return
        val stack = page.widgetStack
        val palette = OrbitTheme.resolve(this)

        OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = "Smart Widget Stack",
            subtitle = "Screen ${pageIndex + 1}"
        ) { sheet, col ->
            val items = ArrayList<Pair<Triple<Int, String, String?>, () -> Unit>>()
            items += Triple(R.drawable.ic_add, "Add Widget to Stack", "Stack onto this screen") to {
                sheet.dismiss()
                beginPickWidget(WidgetTarget.STACK, pageIndex = pageIndex)
            }
            if (stack.widgetIds.isNotEmpty()) {
                val activeId = stack.widgetIds[stack.activeIndex.coerceIn(0, stack.widgetIds.lastIndex)]
                val activeInfo = runCatching { graph.widgetManager.getAppWidgetInfo(activeId) }.getOrNull()
                if (activeInfo?.configure != null) {
                    items += Triple(R.drawable.ic_tune, "Configure Widget", "Adjust widget preferences") to {
                        sheet.dismiss()
                        runCatching {
                            graph.widgetHost.startAppWidgetConfigureActivityForResult(
                                this,
                                activeId,
                                0,
                                REQUEST_RECONFIGURE_WIDGET,
                                null
                            )
                        }
                    }
                }
                items += Triple(R.drawable.ic_next, "Cycle Next Widget", null) to {
                    sheet.dismiss()
                    val count = stack.widgetIds.size
                    if (count > 1) {
                        val next = (stack.activeIndex + 1) % count
                        graph.store.updateLayout {
                            it.withUpdatedPage(pageIndex) { p ->
                                p.copy(widgetStack = p.widgetStack.copy(activeIndex = next))
                            }
                        }
                    }
                }
                items += Triple(R.drawable.ic_tune, "Adjust Stack Height", "Current: ${stack.heightDp}dp") to {
                    sheet.dismiss()
                    showStackHeightSheet(pageIndex, stack.heightDp)
                }
                val placementLabel = when (stack.placement) {
                    WidgetPlacement.TOP -> "Top of Screen"
                    WidgetPlacement.AFTER_ROW_1 -> "After Row 1"
                    WidgetPlacement.AFTER_ROW_2 -> "After Row 2"
                    WidgetPlacement.BOTTOM -> "Bottom (Above Dock)"
                }
                items += Triple(R.drawable.ic_reorder, "Widget Position", placementLabel) to {
                    sheet.dismiss()
                    showWidgetPlacementSheet(pageIndex, stack.placement)
                }
                items += Triple(R.drawable.ic_delete, "Remove Current Widget", null) to {
                    sheet.dismiss()
                    val idx = stack.activeIndex.coerceIn(0, stack.widgetIds.lastIndex)
                    val removedId = stack.widgetIds[idx]
                    runCatching { graph.widgetHost.deleteAppWidgetId(removedId) }
                    val remaining = stack.widgetIds.toMutableList().apply { removeAt(idx) }
                    graph.store.updateLayout {
                        it.withUpdatedPage(pageIndex) { p ->
                            p.copy(
                                widgetStack = p.widgetStack.copy(
                                    widgetIds = remaining,
                                    activeIndex = if (remaining.isEmpty()) 0 else idx.coerceAtMost(remaining.lastIndex)
                                )
                            )
                        }
                    }
                }
            } else {
                items += Triple(R.drawable.ic_visibility_off, "Hide Empty Widget Slot", "Restore anytime from Home menu") to {
                    sheet.dismiss()
                    graph.store.updateLayout {
                        it.withUpdatedPage(pageIndex) { p ->
                            p.copy(widgetStack = p.widgetStack.copy(dismissedEmpty = true))
                        }
                    }
                }
            }

            items.forEachIndexed { idx, (meta, action) ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = this,
                        palette = palette,
                        iconRes = meta.first,
                        title = meta.second,
                        subtitle = meta.third,
                        pos = OrbitUi.SegmentPos.forIndex(idx, items.size),
                        tintPrimary = idx == 0,
                        bottomMarginDp = if (idx < items.lastIndex) 2 else 0,
                        onClick = action
                    )
                )
            }
        }.show()
    }

    private fun showWidgetPlacementSheet(pageIndex: Int, currentPlacement: WidgetPlacement) {
        val palette = OrbitTheme.resolve(this)
        val choices = listOf(
            Triple("Top of Screen", "Right under At a Glance", WidgetPlacement.TOP),
            Triple("After Row 1", "Between row 1 and row 2 of apps", WidgetPlacement.AFTER_ROW_1),
            Triple("After Row 2", "Between row 2 and lower rows", WidgetPlacement.AFTER_ROW_2),
            Triple("Bottom (Above Dock)", "Anchored right above the dock", WidgetPlacement.BOTTOM)
        )
        OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = "Widget Position",
            subtitle = "Move widget anywhere on Screen ${pageIndex + 1}"
        ) { sheet, col ->
            choices.forEachIndexed { idx, (label, sub, placement) ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = this,
                        palette = palette,
                        iconRes = R.drawable.ic_reorder,
                        title = label,
                        subtitle = sub,
                        pos = OrbitUi.SegmentPos.forIndex(idx, choices.size),
                        tintPrimary = placement == currentPlacement,
                        bottomMarginDp = if (idx < choices.lastIndex) 2 else 0
                    ) {
                        sheet.dismiss()
                        graph.store.updateLayout { cur ->
                            cur.withUpdatedPage(pageIndex) { p ->
                                p.copy(widgetStack = p.widgetStack.copy(placement = placement))
                            }
                        }
                    }
                )
            }
        }.show()
    }

    private fun showStackHeightSheet(pageIndex: Int, currentHeight: Int) {
        val palette = OrbitTheme.resolve(this)
        val presets = listOf(
            "Compact (150dp)" to 150,
            "Balanced (190dp)" to 190,
            "Tall (250dp)" to 250,
            "Expanded (310dp)" to 310
        )
        OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = "Widget Stack Height",
            subtitle = "Current: ${currentHeight}dp"
        ) { sheet, col ->
            presets.forEachIndexed { idx, (label, hDp) ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = this,
                        palette = palette,
                        iconRes = R.drawable.ic_tune,
                        title = label,
                        pos = OrbitUi.SegmentPos.forIndex(idx, presets.size),
                        tintPrimary = hDp == currentHeight,
                        bottomMarginDp = if (idx < presets.lastIndex) 2 else 0
                    ) {
                        sheet.dismiss()
                        graph.store.updateLayout {
                            it.withUpdatedPage(pageIndex) { p ->
                                p.copy(widgetStack = p.widgetStack.copy(heightDp = hDp))
                            }
                        }
                    }
                )
            }
        }.show()
    }

    private fun showHomeEmptyMenu(pageIndex: Int) {
        val pages = graph.store.layout.value.effectivePages()
        val palette = OrbitTheme.resolve(this)

        OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = "Home Screen ${pageIndex + 1} of ${pages.size}",
            subtitle = "Customize apps, widgets, and layout"
        ) { sheet, col ->
            val tiles = ArrayList<android.view.View>(6)
            tiles += OrbitUi.sheetQuickTile(
                context = this,
                palette = palette,
                iconRes = R.drawable.ic_add,
                title = "Add Apps",
                subtitle = "Pin apps to screen",
                accent = true
            ) {
                sheet.dismiss()
                showAddAppsToHomeSheet(pageIndex)
            }
            tiles += OrbitUi.sheetQuickTile(
                context = this,
                palette = palette,
                iconRes = R.drawable.ic_reorder,
                title = "Rearrange Home",
                subtitle = "Drag or group apps"
            ) {
                sheet.dismiss()
                val pageId = pages.getOrNull(pageIndex)?.id
                if (pageId != null) setHomeEditMode(pageId, true)
            }
            tiles += OrbitUi.sheetQuickTile(
                context = this,
                palette = palette,
                iconRes = R.drawable.ic_folder,
                title = "Create Folder",
                subtitle = "Group apps cleanly"
            ) {
                sheet.dismiss()
                showCreateFolderSheet(pageIndex)
            }
            tiles += OrbitUi.sheetQuickTile(
                context = this,
                palette = palette,
                iconRes = R.drawable.ic_widgets,
                title = "Add Widget",
                subtitle = "Stack onto screen"
            ) {
                sheet.dismiss()
                beginPickWidget(WidgetTarget.STACK, pageIndex = pageIndex)
            }
            tiles += OrbitUi.sheetQuickTile(
                context = this,
                palette = palette,
                iconRes = R.drawable.ic_add,
                title = if (pages.size < OrbitLayout.MAX_HOME_PAGES) "Add Screen" else "Max 8 Screens",
                subtitle = if (pages.size < OrbitLayout.MAX_HOME_PAGES) "New home page" else "Limit reached"
            ) {
                sheet.dismiss()
                if (pages.size < OrbitLayout.MAX_HOME_PAGES) {
                    val newPageId = "page_${UUID.randomUUID()}"
                    graph.store.updateLayout { it.addHomePage(newPageId) }
                    pager.post {
                        val homeStart = if (feedPageEnabled) 1 else 0
                        pager.setCurrentItem(homeStart + pages.size, true)
                    }
                } else {
                    Toast.makeText(this, "Maximum 8 home screens", Toast.LENGTH_SHORT).show()
                }
            }
            tiles += OrbitUi.sheetQuickTile(
                context = this,
                palette = palette,
                iconRes = R.drawable.ic_settings,
                title = "Orbit Settings",
                subtitle = "Grid & preferences"
            ) {
                sheet.dismiss()
                startActivity(Intent(this, SettingsActivity::class.java))
            }

            // Add 2-column rows cleanly
            for (rowIdx in tiles.indices step 2) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                row.addView(
                    tiles[rowIdx],
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(4)
                    }
                )
                if (rowIdx + 1 < tiles.size) {
                    row.addView(
                        tiles[rowIdx + 1],
                        LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            marginStart = dp(4)
                        }
                    )
                }
                col.addView(
                    row,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                )
            }

            col.addView(
                OrbitUi.sheetActionRow(
                    context = this,
                    palette = palette,
                    iconRes = R.drawable.ic_wallpaper,
                    title = "Wallpaper & Style",
                    subtitle = "Theme & wallpaper",
                    pos = if (pageIndex > 0) OrbitUi.SegmentPos.TOP else OrbitUi.SegmentPos.SINGLE,
                    bottomMarginDp = if (pageIndex > 0) 2 else 0
                ) {
                    sheet.dismiss()
                    runCatching { startActivity(Intent(Intent.ACTION_SET_WALLPAPER)) }
                }
            )

            if (pageIndex > 0) {
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = this,
                        palette = palette,
                        iconRes = R.drawable.ic_delete,
                        title = "Remove Screen ${pageIndex + 1}",
                        subtitle = "Deletes this page and frees its widgets",
                        pos = OrbitUi.SegmentPos.BOTTOM,
                        bottomMarginDp = 0
                    ) {
                        sheet.dismiss()
                        val (_, removedWidgetIds) = graph.store.layout.value.removeHomePage(pageIndex)
                        removedWidgetIds.forEach { wid ->
                            runCatching { graph.widgetHost.deleteAppWidgetId(wid) }
                        }
                        graph.store.updateLayout { it.removeHomePage(pageIndex).first }
                        val homeStart = if (feedPageEnabled) 1 else 0
                        pager.post { pager.setCurrentItem(homeStart + (pageIndex - 1).coerceAtLeast(0), true) }
                    }
                )
            }
        }.show()
    }

    private fun showAddAppsToHomeSheet(pageIndex: Int) {
        val apps = graph.catalog.snapshot.value.apps
        if (apps.isEmpty()) return
        val layout = graph.store.layout.value
        val pages = layout.effectivePages()
        val page = pages.getOrNull(pageIndex) ?: return
        val currentPageApps = page.items.filterIsInstance<WorkspaceItem.App>().mapTo(LinkedHashSet()) { it.key }
        val dockApps = layout.dock.filterIsInstance<WorkspaceItem.App>().mapTo(HashSet()) { it.key }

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

        val prefs = graph.store.prefs.value
        AppPickerSheet.show(
            context = this,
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

    private fun showCreateFolderSheet(pageIndex: Int, preselected: Set<AppKey> = emptySet()) {
        val apps = graph.catalog.snapshot.value.apps
        if (apps.isEmpty()) return
        AppPickerSheet.show(
            context = this,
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

    private fun showAddAppsToFolderSheet(folder: WorkspaceItem.Folder) {
        val apps = graph.catalog.snapshot.value.apps
        if (apps.isEmpty()) return
        val pageIdx = currentHomePageIndex()
        AppPickerSheet.show(
            context = this,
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

    private fun expandNotificationShade() {
        val expandedByReflect = runCatching {
            val sbs = getSystemService("statusbar")
            val cls = Class.forName("android.app.StatusBarManager")
            cls.getMethod("expandNotificationsPanel").invoke(sbs)
            true
        }.getOrDefault(false)

        if (!expandedByReflect && !OrbitAccessibilityService.expandNotifications()) {
            Toast.makeText(
                this,
                "Swipe down from the very top edge, or enable Orbit Accessibility Service",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun hasActiveEditMode(): Boolean = homePageViews.values.any { it.isEditMode() }

    private fun hasAnyOverlayOpen(): Boolean =
        drawerSheet.isOpen || paletteOverlay.isOpen || folderOverlay.isOpen ||
            popupWidgetOverlay.isOpen || mindfulPauseOverlay.isOpen

    private fun updateHomeGestureExclusion() {
        val w = rootFrame.width
        val h = rootFrame.height
        if (w <= 0 || h <= 0) return
        val homeIndex = if (feedPageEnabled) 1 else 0
        val suppressRightEdgeBack = currentHomePageCount == 1 &&
            pager.currentItem == homeIndex &&
            !hasActiveEditMode() &&
            !hasAnyOverlayOpen()
        if (suppressRightEdgeBack) {
            val bandHeight = dp(200).coerceAtMost(h)
            val bandTop = ((h * 0.58f) - bandHeight * 0.5f).roundToInt().coerceIn(0, (h - bandHeight).coerceAtLeast(0))
            val rightEdgeRect = Rect(
                (w - dp(48)).coerceAtLeast(0),
                bandTop,
                w,
                (bandTop + bandHeight).coerceAtMost(h)
            )
            ViewCompat.setSystemGestureExclusionRects(rootFrame, listOf(rightEdgeRect))
        } else {
            ViewCompat.setSystemGestureExclusionRects(rootFrame, emptyList())
        }
    }

    private fun setHomeEditMode(pageId: String, enabled: Boolean) {
        if (enabled) {
            homePageViews.values.forEach { it.setEditMode(true) }
            refreshUndoButtons()
        } else {
            exitAllEditModes()
        }
        pager.isUserInputEnabled = !::dragController.isInitialized || !dragController.isDragging
        updateHomeGestureExclusion()
    }

    private fun exitAllEditModes(): Boolean {
        var exited = false
        if (::dragController.isInitialized && dragController.isDragging) {
            dragController.cancelDrag()
            exited = true
        }
        homePageViews.values.forEach { page ->
            if (page.isEditMode()) {
                page.setEditMode(false)
                exited = true
            }
        }
        editModeUndoStack.clear()
        refreshUndoButtons()
        pager.isUserInputEnabled = true
        updateHomeGestureExclusion()
        return exited
    }

    private fun updateLayoutWithEditUndo(transform: (OrbitLayout) -> OrbitLayout) {
        val prev = graph.store.layout.value
        graph.store.updateLayout(transform)
        val next = graph.store.layout.value
        if (hasActiveEditMode() && next != prev) {
            editModeUndoStack.addLast(prev)
            while (editModeUndoStack.size > MAX_UNDO_SNAPSHOTS) {
                editModeUndoStack.removeFirst()
            }
            refreshUndoButtons()
        }
    }

    private fun undoLastEdit() {
        val prev = editModeUndoStack.removeLastOrNull() ?: return
        graph.store.updateLayout { prev }
        refreshUndoButtons()
    }

    private fun refreshUndoButtons() {
        val canUndo = editModeUndoStack.isNotEmpty()
        homePageViews.values.forEach { it.setCanUndo(canUndo) }
    }

    private fun ungroupFolderById(folderId: String) {
        val prefs = graph.store.prefs.value
        updateLayoutWithEditUndo { cur ->
            val updatedPages = cur.effectivePages().map { p -> p.ungroupFolder(folderId) }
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
    }

    private fun closeAllOverlays(): Boolean {
        var closed = false
        if (mindfulPauseOverlay.isOpen) { mindfulPauseOverlay.close(); closed = true }
        if (paletteOverlay.isOpen) { paletteOverlay.close(); closed = true }
        if (popupWidgetOverlay.isOpen) { popupWidgetOverlay.close(); closed = true }
        if (folderOverlay.isOpen) { folderOverlay.close(); closed = true }
        if (drawerSheet.isOpen) { drawerSheet.close(); closed = true }
        updateHomeGestureExclusion()
        return closed
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (closeAllOverlays()) return
                if (exitAllEditModes()) return
                val homeIndex = if (feedPageEnabled) 1 else 0
                if (pager.currentItem != homeIndex) {
                    pager.setCurrentItem(homeIndex, true)
                }
            }
        })
        updateHomeGestureExclusion()
    }

    private fun openAudioSheet() {
        AudioOutputSheet.show(
            context = this,
            snapshot = graph.smartspace.audioOutputSource.snapshot.value,
            activeMedia = graph.smartspace.mediaSource.media.value,
            palette = OrbitTheme.resolve(this),
            onRefresh = { graph.smartspace.audioOutputSource.refresh() },
            onSelectDevice = { device -> switchAudioDevice(device) }
        )
    }

    private fun switchAudioDevice(device: AudioOutputDevice) {
        val btRoutingGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_SCAN) ==
            PackageManager.PERMISSION_GRANTED
        if (!btRoutingGranted && device.isConnected && device.supportsMediaAudio) {
            pendingAudioSwitchDevice = device
            bluetoothRoutingPermLauncher.launch(
                arrayOf(
                    Manifest.permission.BLUETOOTH_CONNECT,
                    Manifest.permission.BLUETOOTH_SCAN
                )
            )
            return
        }
        graph.smartspace.audioOutputSource.switchToDevice(device, this)
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private data class RenderPayload(
        val prefs: com.orbit.launcher.core.OrbitPrefs,
        val layout: OrbitLayout,
        val catalog: com.orbit.launcher.apps.CatalogSnapshot,
        val badges: Map<String, Int>,
        val counts: Map<String, Int>,
        val recentLaunches: List<String>
    )

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val REQUEST_CONFIGURE_WIDGET = 7701
        const val REQUEST_RECONFIGURE_WIDGET = 7702
        const val MAX_UNDO_SNAPSHOTS = 15
    }
}
