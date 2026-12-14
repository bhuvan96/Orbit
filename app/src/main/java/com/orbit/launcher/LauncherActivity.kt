package com.orbit.launcher

import android.content.Intent
import android.content.res.Configuration
import android.graphics.Rect
import android.media.AudioManager
import android.os.Bundle
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.viewpager2.widget.ViewPager2
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.BlurEngine
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HomeGestureResolver
import com.orbit.launcher.core.HomeGestureSlot
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.WallpaperDepthEngine
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.search.ClipboardVault
import com.orbit.launcher.search.CommandPaletteOverlay
import com.orbit.launcher.search.GoogleSearchHelper
import com.orbit.launcher.search.SystemCommands
import com.orbit.launcher.smartspace.AudioRouteKind
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.widgets.LauncherWidgetCoordinator
import com.orbit.launcher.widgets.PopupWidgetOverlay
import com.orbit.launcher.widgets.WidgetTarget
import com.orbit.launcher.workspace.AppDrawerSheet
import com.orbit.launcher.workspace.DockView
import com.orbit.launcher.workspace.DragOrigin
import com.orbit.launcher.workspace.DragRootFrameLayout
import com.orbit.launcher.workspace.FeedPaneView
import com.orbit.launcher.workspace.FolderOverlay
import com.orbit.launcher.workspace.HomeCockpitView
import com.orbit.launcher.workspace.MindfulPauseOverlay
import com.orbit.launcher.workspace.PageIndicatorView
import com.orbit.launcher.workspace.WorkspaceActionsCoordinator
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
    private lateinit var editBottomBar: EditModeBottomBar
    private lateinit var drawerSheet: AppDrawerSheet
    private lateinit var paletteOverlay: CommandPaletteOverlay
    private lateinit var folderOverlay: FolderOverlay
    private lateinit var popupWidgetOverlay: PopupWidgetOverlay
    private lateinit var mindfulPauseOverlay: MindfulPauseOverlay
    private lateinit var blurEngine: BlurEngine
    private lateinit var wallpaperDepthEngine: WallpaperDepthEngine
    private lateinit var dragController: WorkspaceDragController
    private lateinit var widgetCoordinator: LauncherWidgetCoordinator
    private lateinit var workspaceActions: WorkspaceActionsCoordinator
    private lateinit var gestureDispatcher: HomeGestureDispatcher

    private val clipboardVault = ClipboardVault()
    private val mindfulGraceUntilMs = HashMap<String, Long>()
    private val homePageViews = LinkedHashMap<String, HomeCockpitView>()
    private val editModeUndoStack = EditModeUndoStack()
    private var latestSmartspaceCards: List<SmartspaceCard> = emptyList()
    private var latestRenderPayload: RenderPayload? = null

    private var feedPageEnabled: Boolean = true
    private var currentPagerPageIds: List<String> = emptyList()
    private var currentHomePageCount: Int = 1
    private val pagerAdapter = OrbitPagerAdapter()
    private var unregisterWallpaperColors: (() -> Unit)? = null

    private var lastTopInset: Int = 0
    private var lastBottomInset: Int = 0
    private var bottomChromeHeight: Int = 0
    private var iconsPrewarmed: Boolean = false

    private val bindWidgetLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        widgetCoordinator.onBindResult(result.resultCode)
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == LauncherWidgetCoordinator.REQUEST_CONFIGURE_WIDGET) {
            widgetCoordinator.onConfigureResult(resultCode)
        }
    }

    private val bluetoothRoutingPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        workspaceActions.onBluetoothPermissionsResult()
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
            adapter = pagerAdapter
        }
        feedPane = FeedPaneView(this)
        pageIndicatorView = PageIndicatorView(this)
        dockView = DockView(this)
        editBottomBar = EditModeBottomBar(
            context = this,
            onAddApps = { workspaceActions.showAddAppsToHomeSheet(currentHomePageIndex()) },
            onAddWidgets = {
                widgetCoordinator.beginPickWidget(WidgetTarget.STACK, pageIndex = currentHomePageIndex())
            },
            onWallpaperAndStyle = {
                exitAllEditModes()
                runCatching { startActivity(Intent(Intent.ACTION_SET_WALLPAPER)) }
            }
        )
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
            addView(
                editBottomBar.view,
                LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(6)
                }
            )
            addOnLayoutChangeListener { v, _, _, _, _, _, _, _, _ ->
                if (v.height > 0 && dockView.visibility == View.VISIBLE && v.height != bottomChromeHeight) {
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

        widgetCoordinator = LauncherWidgetCoordinator(
            activity = this,
            graph = graph,
            currentHomePageIndexProvider = { currentHomePageIndex() },
            launchBindIntent = { bindWidgetLauncher.launch(it) },
            onNavigateToHomePage = { pageIdx, afterScroll ->
                val targetPos = (if (feedPageEnabled) 1 else 0) + pageIdx
                if (pager.currentItem != targetPos) {
                    pager.setCurrentItem(targetPos, false)
                }
                pager.post { afterScroll() }
            },
            obtainHomePageView = { page, idx -> obtainHomePageView(page, idx) }
        )

        workspaceActions = WorkspaceActionsCoordinator(
            context = this,
            graph = graph,
            currentHomePageIndexProvider = { currentHomePageIndex() },
            updateLayoutWithEditUndo = { transform -> updateLayoutWithEditUndo(transform) },
            onSetHomeEditMode = { pageId, enabled -> setHomeEditMode(pageId, enabled) },
            onNavigateToHomePage = { destIndex ->
                val targetPos = (if (feedPageEnabled) 1 else 0) + destIndex
                pager.setCurrentItem(targetPos, true)
            },
            onBindPopupWidget = { targetApp ->
                widgetCoordinator.beginPickWidget(
                    target = WidgetTarget.POPUP_APP,
                    filterPackage = targetApp.key.packageName,
                    popupApp = targetApp
                )
            },
            onOpenFolder = { folder, sourceView -> openFolderOverlay(folder, sourceView) },
            onOpenPalette = { initial -> paletteOverlay.open(initial) },
            onLaunchAppWithMindfulCheck = { entry, source -> launchAppWithMindfulCheck(entry, source) },
            onRequestBluetoothPermissions = { perms -> bluetoothRoutingPermLauncher.launch(perms) },
            rootAnchorProvider = { rootFrame }
        )

        gestureDispatcher = HomeGestureDispatcher(
            context = this,
            prefsProvider = { graph.store.prefs.value },
            onOpenDrawer = { drawerSheet.open() },
            onOpenCommandPalette = { paletteOverlay.open() },
            onToggleEditMode = { toggleCurrentHomeEditMode() },
            onCycleFocusMode = { cycleFocusMode() },
            onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
            onOpenAudioOutput = { workspaceActions.openAudioSheet() },
            onOpenAppByKey = { key ->
                val entry = graph.catalog.find(key) ?: return@HomeGestureDispatcher false
                launchAppWithMindfulCheck(entry, rootFrame)
                true
            }
        )

        dragController = createDragController()
        rootFrame.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                updateHomeGestureExclusion()
            }
        }

        blurEngine = BlurEngine(this, pager, bottomChrome)
        wallpaperDepthEngine = WallpaperDepthEngine(this, rootFrame)
        blurEngine.setProgressListener { progress ->
            wallpaperDepthEngine.setOverlayProgress(progress)
        }

        wireCockpit()
        setupInsets()
        setupPager(
            showFeed = graph.store.prefs.value.showFeedPage,
            pages = graph.store.layout.value.effectivePages(),
            jumpToHome = true
        )
        observeState()
        unregisterWallpaperColors = OrbitTheme.addWallpaperColorsListener(this) {
            applyPaletteToAll()
        }
        setupBackNavigation()
        ViewCompat.requestApplyInsets(rootFrame)
    }

    private fun createDragController(): WorkspaceDragController = WorkspaceDragController(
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
                    DragOrigin.DRAWER -> {
                        if (appKey != null) {
                            cur.insertNewAppToDock(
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
        },
        onCommitDrawerToHome = { appKey, dstPageIdx, dstSlotIdx, mergeTargetId ->
            val prefs = graph.store.prefs.value
            var resolvedPage = dstPageIdx
            updateLayoutWithEditUndo { cur ->
                val (nextLayout, actualDest) = if (mergeTargetId != null) {
                    cur.groupNewAppWithHomeItem(
                        appKey = appKey,
                        toPageIndex = dstPageIdx,
                        targetItemId = mergeTargetId,
                        newFolderId = "folder_${UUID.randomUUID()}"
                    )
                } else {
                    cur.insertNewAppAtHomeSlot(
                        appKey = appKey,
                        toPageIndex = dstPageIdx,
                        targetSlot = dstSlotIdx,
                        newItemId = "home_${UUID.randomUUID()}",
                        gridColumns = prefs.gridColumns,
                        gridRows = prefs.gridRows,
                        newPageIdProvider = { "page_${UUID.randomUUID()}" }
                    )
                }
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
        }
    )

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
        if (::wallpaperDepthEngine.isInitialized) wallpaperDepthEngine.clearZoom()
        PlatformCapabilities.clearRefreshRateHint(pager)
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
        if (::wallpaperDepthEngine.isInitialized) wallpaperDepthEngine.clearZoom()
        super.onStop()
    }

    override fun onDestroy() {
        unregisterWallpaperColors?.invoke()
        unregisterWallpaperColors = null
        if (::dragController.isInitialized) dragController.destroy()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        if (Intent.ACTION_MAIN == intent.action) {
            exitAllEditModes()
            closeAllOverlays()
            val primaryPage = currentPagerPageIds.firstOrNull()?.let { homePageViews[it] }
                ?: homePageViews.values.firstOrNull()
            primaryPage?.smartspaceView?.resetToTopPriority()
            val homeIndex = if (feedPageEnabled) 1 else 0
            if (pager.currentItem != homeIndex) {
                pager.setCurrentItem(homeIndex, true)
            }
            updateHomeGestureExclusion()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        OrbitTheme.invalidateCache()
        applyPaletteToAll()
    }

    private fun openFolderOverlay(folder: WorkspaceItem.Folder, sourceView: View) {
        val anchorRect = Rect().apply { sourceView.getGlobalVisibleRect(this) }
        folderOverlay.open(
            folder = folder,
            layout = graph.store.layout.value,
            catalog = graph.catalog,
            iconPipeline = graph.iconPipeline,
            prefs = graph.store.prefs.value,
            badges = OrbitNotificationListener.snapshot.value.badgeCounts,
            anchorRect = anchorRect.takeUnless { it.isEmpty }
        )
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
            val anyOpen = hasAnyOverlayOpen()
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

        feedPane.onMediaToggle = { graph.smartspace.mediaSource.playPause() }
        feedPane.onMediaNext = { graph.smartspace.mediaSource.next() }
        feedPane.onOpenAudioOutput = { workspaceActions.openAudioSheet() }
        feedPane.onRefreshAudioOutput = { graph.smartspace.audioOutputSource.refresh() }
        feedPane.onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) }
        feedPane.onSelectFocusMode = { mode ->
            graph.store.updatePrefs { it.copy(focusMode = mode) }
        }
        paletteOverlay.onOpenAudioOutput = { workspaceActions.openAudioSheet() }
        paletteOverlay.onSelectFocusMode = { mode ->
            graph.store.updatePrefs { it.copy(focusMode = mode) }
            Toast.makeText(this, "Focus: ${FocusModeFilter.label(mode)}", Toast.LENGTH_SHORT).show()
        }
        paletteOverlay.onCycleFocusMode = { cycleFocusMode() }
        paletteOverlay.onToggleEditMode = { toggleCurrentHomeEditMode() }
        paletteOverlay.onJumpToPage = { pageIdx ->
            val homeStart = if (feedPageEnabled) 1 else 0
            val safe = pageIdx.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
            pager.setCurrentItem(homeStart + safe, true)
        }
        paletteOverlay.onOpenFeed = { openFeedPage() }
        paletteOverlay.onOpenDrawer = { drawerSheet.open() }
        paletteOverlay.onPinShortcut = { shortcutInfo -> workspaceActions.pinShortcutToHome(shortcutInfo) }
        paletteOverlay.onSaveClipToNote = { text ->
            graph.store.addQuickNote(text, isTask = false)
        }
        paletteOverlay.onLaunchApp = { entry, anchor -> launchAppWithMindfulCheck(entry, anchor) }

        feedPane.onAddQuickNote = { text, isTask -> graph.store.addQuickNote(text, isTask) }
        feedPane.onToggleNoteDone = { id -> graph.store.toggleNoteDone(id) }
        feedPane.onDeleteNote = { id -> graph.store.deleteNote(id) }
        feedPane.onPickFeedWidget = { widgetCoordinator.beginPickWidget(WidgetTarget.FEED) }
        feedPane.onRemoveFeedWidget = {
            val oldId = graph.store.layout.value.feedWidgetId
            if (oldId > 0) runCatching { graph.widgetHost.deleteAppWidgetId(oldId) }
            graph.store.updateLayout { it.copy(feedWidgetId = 0) }
        }

        pageIndicatorView.onPageSelected = { homeIdx ->
            val targetPos = (if (feedPageEnabled) 1 else 0) + homeIdx
            pager.setCurrentItem(targetPos, true)
        }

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
            workspaceActions.showAppActionMenu(entry)
        }

        dockView.onAppClick = launchApp
        dockView.onAppSwipeUp = swipeUpPopup
        dockView.onAppSwipeDown = { entry, v -> workspaceActions.executeSwipeDownShortcut(entry, v) }
        dockView.onAppLongPress = openAppMenu
        dockView.onBeginDockDrag = { item, tile, rawX, rawY, ox, oy ->
            dragController.beginDockDrag(currentHomePageIndex(), item, tile, rawX, rawY, ox, oy)
        }
        dockView.isExternalDragActive = { ::dragController.isInitialized && dragController.isDragging }
        dockView.onOpenPalette = { initial -> paletteOverlay.open(initial) }
        dockView.onOpenGoogleSearch = { GoogleSearchHelper.openGoogleSearchBox(this) }
        dockView.onOpenVoiceSearch = { GoogleSearchHelper.openVoiceSearch(this) }
        dockView.onOpenGoogleLens = { GoogleSearchHelper.openGoogleLens(this) }
        dockView.onQuickActionClick = { action ->
            when (action) {
                DockSearchAction.LENS -> GoogleSearchHelper.openGoogleLens(this)
                DockSearchAction.VOICE -> GoogleSearchHelper.openVoiceSearch(this)
                DockSearchAction.SONG_SEARCH -> GoogleSearchHelper.openSongSearch(this)
                DockSearchAction.TRANSLATE -> GoogleSearchHelper.openTranslate(this)
                DockSearchAction.FLASHLIGHT -> SystemCommands.execute(this, "flashlight")
                DockSearchAction.QUICK_NOTE -> paletteOverlay.open("note ")
            }
        }
        dockView.onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) }

        drawerSheet.onAppClick = { entry, v ->
            drawerSheet.close()
            launchApp(entry, v)
        }
        drawerSheet.onAppSwipeUp = swipeUpPopup
        drawerSheet.onAppLongPress = { entry, v -> openAppMenu(entry, null, v) }
        drawerSheet.onBeginDrawerDrag = { entry, tile, rawX, rawY, ox, oy ->
            val started = dragController.beginDrawerDrag(
                appKey = entry.key,
                currentPageIndex = currentHomePageIndex(),
                tile = tile,
                touchWindowX = rawX,
                touchWindowY = rawY,
                tileOffsetX = ox,
                tileOffsetY = oy
            )
            if (started) {
                drawerSheet.closeForDrag()
                updateHomeGestureExclusion()
            }
            started
        }
        drawerSheet.onOpenPalette = {
            drawerSheet.close()
            paletteOverlay.open()
        }
        drawerSheet.onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) }
        drawerSheet.onTogglePrivateSpace = { unlock -> graph.catalog.lockOrUnlockPrivateSpace(unlock) }

        dockView.onFolderClick = { folder, source -> openFolderOverlay(folder, source) }
        dockView.onFolderLongPress = { folder, _ -> workspaceActions.showFolderMenu(folder) }
        dockView.onShortcutClick = { shortcut, source -> graph.appLauncher.launchPinnedShortcut(shortcut, source) }
        dockView.onShortcutLongPress = { shortcut, _ -> workspaceActions.showShortcutMenu(shortcut) }

        folderOverlay.onAppClick = launchApp
        folderOverlay.onAppInfo = { app -> graph.appLauncher.openAppInfo(app) }
        folderOverlay.onAddAppsToFolder = { folder -> workspaceActions.showAddAppsToFolderSheet(folder) }
        folderOverlay.onUngroupFolder = { folder -> workspaceActions.ungroupFolderById(folder.id) }
        folderOverlay.onToggleCoverMode = { folder ->
            updateLayoutWithEditUndo { cur -> cur.toggleFolderCoverMode(folder.id) }
        }
        folderOverlay.onBeginFolderDrag = { folderId, entry, tile, rawX, rawY, ox, oy ->
            dragController.beginFolderDrag(folderId, entry.key, currentHomePageIndex(), tile, rawX, rawY, ox, oy)
        }
        folderOverlay.onMoveOutOfFolder = { folderId, app ->
            val prefs = graph.store.prefs.value
            updateLayoutWithEditUndo { cur ->
                val cols = prefs.gridColumns.coerceIn(3, 6)
                val updatedPages = cur.effectivePages().mapIndexed { idx, p ->
                    val rows = p.gridRows(idx == 0, prefs.gridRows)
                    p.removeAppFromFolder(
                        folderId = folderId,
                        key = app.key,
                        moveToHome = true,
                        newItemId = "home_${UUID.randomUUID()}",
                        capacity = cols * rows,
                        blockedSlots = p.allBlockedWidgetSlots(cols, rows)
                    )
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
                val updatedPages = cur.effectivePages().map { p ->
                    p.removeAppFromFolder(folderId, app.key, moveToHome = false)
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
                cur.withPages(updatedPages).copy(dock = updatedDock)
            }
        }

        popupWidgetOverlay.onChangeWidget = { storageKey ->
            val key = AppKey.parse(storageKey)
            val entry = key?.let { graph.catalog.find(it) }
            if (entry != null) {
                widgetCoordinator.beginPickWidget(
                    target = WidgetTarget.POPUP_APP,
                    filterPackage = entry.key.packageName,
                    popupApp = entry
                )
            }
        }

        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                if (::wallpaperDepthEngine.isInitialized) {
                    wallpaperDepthEngine.onPageScrolled(position, positionOffset, pagerAdapter.itemCount)
                }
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
                when (state) {
                    ViewPager2.SCROLL_STATE_DRAGGING -> {
                        PlatformCapabilities.requestHighRefreshRate(pager)
                        homePageViews.values.forEach { it.cancelAllPendingTouches() }
                    }
                    ViewPager2.SCROLL_STATE_SETTLING -> {
                        PlatformCapabilities.requestHighRefreshRate(pager)
                    }
                    ViewPager2.SCROLL_STATE_IDLE -> {
                        PlatformCapabilities.clearRefreshRateHint(pager)
                        if (::dragController.isInitialized) dragController.onPagerSettled()
                    }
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
            view.smartspaceView.onOpenAudioOutput = { workspaceActions.openAudioSheet() }
        }

        view.onOpenWidgetMenu = { widgetItem ->
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
            widgetCoordinator.showWidgetMenu(pIdx, widgetItem)
        }
        view.onCycleWidgetItem = { widgetItemId, nextIndex ->
            val prefs = graph.store.prefs.value
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
            graph.store.updateLayout { cur ->
                cur.withUpdatedPage(pIdx) { p ->
                    val rows = p.gridRows(pIdx == 0, prefs.gridRows)
                    p.cycleWidgetInItem(widgetItemId, nextIndex, prefs.gridColumns.coerceIn(3, 6), rows)
                }
            }
        }
        view.onWidgetPlacementChanged = { placing ->
            pager.isUserInputEnabled = !placing && (!::dragController.isInitialized || !dragController.isDragging)
            updateBottomChromeForEditMode()
            updateHomeGestureExclusion()
        }
        view.onCommitWidgetPlacement = { placedWidget, _ ->
            val prefs = graph.store.prefs.value
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
            graph.store.updateLayout { cur ->
                cur.withUpdatedPage(pIdx) { p ->
                    val cols = prefs.gridColumns.coerceIn(3, 6)
                    val rows = p.gridRows(pIdx == 0, prefs.gridRows)
                    p.placeOrUpdateWidget(placedWidget, cols, rows)
                }.rebalanceOverflow(prefs.gridColumns, prefs.gridRows) {
                    "page_${UUID.randomUUID()}"
                }
            }
        }
        view.onCancelWidgetPlacement = { canceledWidget, wasNew ->
            if (wasNew) {
                canceledWidget.widgetIds.forEach { wid ->
                    runCatching { graph.widgetHost.deleteAppWidgetId(wid) }
                }
            }
        }

        view.onSwipeUp = { gestureDispatcher.dispatch(HomeGestureSlot.SWIPE_UP) }
        view.onSwipeDown = { gestureDispatcher.dispatch(HomeGestureSlot.SWIPE_DOWN) }
        view.onDoubleTap = { gestureDispatcher.dispatch(HomeGestureSlot.DOUBLE_TAP) }
        view.onTwoFingerSwipeDown = { gestureDispatcher.dispatch(HomeGestureSlot.TWO_FINGER_DOWN) }
        view.onTwoFingerSwipeUp = { gestureDispatcher.dispatch(HomeGestureSlot.TWO_FINGER_UP) }
        view.onPinchIn = { gestureDispatcher.dispatch(HomeGestureSlot.PINCH_IN) }
        view.onHomeEmptyLongPress = {
            OrbitUi.haptic(view, HapticFeedbackConstants.LONG_PRESS)
            setHomeEditMode(page.id, true)
        }

        view.onAppClick = { entry, source -> launchAppWithMindfulCheck(entry, source) }
        view.onAppSwipeUp = { entry, source ->
            val binding = graph.store.layout.value.popupWidgets[entry.key.storageKey]
            if (binding != null) {
                val rect = Rect()
                source.getGlobalVisibleRect(rect)
                popupWidgetOverlay.open(entry.label, binding, rect)
            } else {
                drawerSheet.open()
            }
        }
        view.onAppSwipeDown = { entry, source -> workspaceActions.executeSwipeDownShortcut(entry, source) }
        view.onAppLongPress = { entry, _, _ -> workspaceActions.showAppActionMenu(entry) }
        view.onFolderClick = { folder, source -> openFolderOverlay(folder, source) }
        view.onFolderLongPress = { folder, _ -> workspaceActions.showFolderMenu(folder) }
        view.onShortcutClick = { shortcut, source -> graph.appLauncher.launchPinnedShortcut(shortcut, source) }
        view.onShortcutLongPress = { shortcut, _ -> workspaceActions.showShortcutMenu(shortcut) }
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
        view.onEditModeChanged = { enabled ->
            if (enabled) {
                homePageViews.values.forEach { other ->
                    if (other !== view && !other.isEditMode()) other.setEditMode(true)
                }
            }
            pager.isUserInputEnabled = !::dragController.isInitialized || !dragController.isDragging
            updateBottomChromeForEditMode()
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
        view.setCanUndo(editModeUndoStack.canUndo)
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
        if (showFeed == feedPageEnabled && pageIds == currentPagerPageIds && pagerAdapter.itemCount > 0) {
            return
        }

        val prevItem = pager.currentItem
        val wasFeedEnabled = feedPageEnabled
        feedPageEnabled = showFeed
        currentPagerPageIds = pageIds
        currentHomePageCount = pages.size

        val activeSet = pageIds.toSet()
        homePageViews.keys.retainAll(activeSet)

        val nextSlots = ArrayList<PagerSlot>(pages.size + 1)
        if (showFeed) nextSlots += PagerSlot("__feed__", feedPane)
        pages.forEachIndexed { idx, p -> nextSlots += PagerSlot(p.id, obtainHomePageView(p, idx)) }

        pagerAdapter.submitPages(nextSlots)

        val homeStart = if (showFeed) 1 else 0
        val targetPos = if (jumpToHome) {
            homeStart
        } else {
            val prevHomeIdx = (prevItem - if (wasFeedEnabled) 1 else 0).coerceIn(0, pages.lastIndex)
            homeStart + prevHomeIdx
        }
        if (pager.currentItem != targetPos) {
            pager.setCurrentItem(targetPos, false)
        }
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
                        val currentPalette = OrbitTheme.resolve(this@LauncherActivity)
                        val iconStyleChanged = graph.iconPipeline.updateStyle(
                            IconRenderStyle.from(payload.prefs, currentPalette)
                        )
                        blurEngine.setEnabled(payload.prefs.blurEnabled)
                        if (::wallpaperDepthEngine.isInitialized) {
                            wallpaperDepthEngine.setParallaxEnabled(payload.prefs.wallpaperParallaxEnabled)
                            wallpaperDepthEngine.setZoomEnabled(payload.prefs.blurEnabled)
                        }
                        if (iconStyleChanged) {
                            drawerSheet.applyTheme(currentPalette, payload.prefs)
                            paletteOverlay.applyTheme(currentPalette, payload.prefs)
                            dockView.applyPalette(currentPalette)
                        }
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
                        val primaryPage = currentPagerPageIds.firstOrNull()?.let { homePageViews[it] }
                            ?: homePageViews.values.firstOrNull()
                        primaryPage?.submitSmartspace(cards)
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
        val iconStyleChanged = graph.iconPipeline.updateStyle(IconRenderStyle.from(prefs, palette))
        homePageViews.values.forEach { it.applyPalette(palette) }
        dockView.applyPalette(palette)
        if (::editBottomBar.isInitialized) editBottomBar.applyPalette(palette)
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
        if (iconStyleChanged) {
            latestRenderPayload?.let { payload ->
                val filteredBadges = filteredBadgesFor(payload)
                renderDock(payload, filteredBadges)
                payload.layout.effectivePages().forEachIndexed { idx, page ->
                    obtainHomePageView(page, idx).renderPage(
                        page = page,
                        layout = payload.layout,
                        catalog = graph.catalog,
                        iconPipeline = graph.iconPipeline,
                        prefs = payload.prefs,
                        badges = filteredBadges
                    )
                }
            }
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

    private fun updateBottomChromeForEditMode() {
        if (!::dockView.isInitialized || !::editBottomBar.isInitialized) return
        val placingWidget = homePageViews.values.any { it.isInWidgetPlacementMode() }
        editBottomBar.syncChromeVisibility(
            placingWidget = placingWidget,
            inEditMode = hasActiveEditMode(),
            dockView = dockView,
            pageIndicatorView = pageIndicatorView
        )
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
        val placingPage = homePageViews.values.firstOrNull { it.isInWidgetPlacementMode() }
        val inDrag = ::dragController.isInitialized && dragController.isDragging
        if (placingPage != null && !hasAnyOverlayOpen()) {
            val band = placingPage.placementVerticalBandInWindow()
            val bandH = dp(196).coerceAtMost(h)
            val bandTop = (band?.first ?: ((h * 0.45f) - bandH * 0.5f).roundToInt())
                .coerceIn(0, (h - bandH).coerceAtLeast(0))
            val bandBottom = (bandTop + bandH).coerceAtMost(h)
            val edgeW = dp(48).coerceAtMost(w / 3)
            ViewCompat.setSystemGestureExclusionRects(
                rootFrame,
                listOf(
                    Rect(0, bandTop, edgeW, bandBottom),
                    Rect((w - edgeW).coerceAtLeast(0), bandTop, w, bandBottom)
                )
            )
            return
        }
        val suppressRightEdgeBack = (inDrag || (currentHomePageCount == 1 &&
            pager.currentItem == homeIndex &&
            !hasActiveEditMode())) &&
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
            val rects = if (inDrag) {
                listOf(
                    Rect(0, bandTop, dp(48).coerceAtMost(w), (bandTop + bandHeight).coerceAtMost(h)),
                    rightEdgeRect
                )
            } else {
                listOf(rightEdgeRect)
            }
            ViewCompat.setSystemGestureExclusionRects(rootFrame, rects)
        } else {
            ViewCompat.setSystemGestureExclusionRects(rootFrame, emptyList())
        }
    }

    private fun cycleFocusMode() {
        val next = HomeGestureResolver.nextFocusMode(graph.store.prefs.value.focusMode)
        graph.store.updatePrefs { it.copy(focusMode = next) }
        Toast.makeText(this, "Focus: ${FocusModeFilter.label(next)}", Toast.LENGTH_SHORT).show()
    }

    private fun openFeedPage() {
        if (feedPageEnabled) {
            pager.setCurrentItem(0, true)
        } else {
            Toast.makeText(this, "Enable Dashboard Feed in Settings › Smartspace & Feed", Toast.LENGTH_SHORT).show()
        }
    }

    private fun toggleCurrentHomeEditMode() {
        if (hasActiveEditMode()) {
            exitAllEditModes()
        } else {
            val pageId = currentPagerPageIds.getOrNull(currentHomePageIndex())
                ?: currentPagerPageIds.firstOrNull()
                ?: return
            setHomeEditMode(pageId, true)
        }
    }

    private fun setHomeEditMode(pageId: String, enabled: Boolean) {
        if (enabled) {
            homePageViews.values.forEach { it.setEditMode(true) }
            refreshUndoButtons()
        } else {
            exitAllEditModes()
        }
        updateBottomChromeForEditMode()
        pager.isUserInputEnabled = !::dragController.isInitialized || !dragController.isDragging
        updateHomeGestureExclusion()
    }

    private fun exitAllEditModes(): Boolean {
        var exited = false
        homePageViews.values.forEach { page ->
            if (page.isInWidgetPlacementMode()) {
                page.cancelWidgetPlacement()
                exited = true
            }
        }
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
        updateBottomChromeForEditMode()
        pager.isUserInputEnabled = true
        updateHomeGestureExclusion()
        return exited
    }

    private fun updateLayoutWithEditUndo(transform: (OrbitLayout) -> OrbitLayout) {
        val prev = graph.store.layout.value
        graph.store.updateLayout(transform)
        val next = graph.store.layout.value
        if (hasActiveEditMode() && next != prev) {
            editModeUndoStack.push(prev)
            refreshUndoButtons()
        }
    }

    private fun undoLastEdit() {
        val prev = editModeUndoStack.pop() ?: return
        graph.store.updateLayout { prev }
        refreshUndoButtons()
    }

    private fun refreshUndoButtons() {
        val canUndo = editModeUndoStack.canUndo
        homePageViews.values.forEach { it.setCanUndo(canUndo) }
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
        val coordinator = BackNavigationCoordinator(
            pager = pager,
            mindfulPauseOverlay = mindfulPauseOverlay,
            paletteOverlay = paletteOverlay,
            popupWidgetOverlay = popupWidgetOverlay,
            folderOverlay = folderOverlay,
            drawerSheet = drawerSheet,
            feedPageEnabledProvider = { feedPageEnabled },
            homePagesProvider = { homePageViews.values },
            closeAllOverlays = { closeAllOverlays() },
            exitAllEditModes = { exitAllEditModes() }
        )
        onBackPressedDispatcher.addCallback(this, coordinator.createCallback())
        updateHomeGestureExclusion()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private data class RenderPayload(
        val prefs: OrbitPrefs,
        val layout: OrbitLayout,
        val catalog: CatalogSnapshot,
        val badges: Map<String, Int>,
        val counts: Map<String, Int>,
        val recentLaunches: List<String>
    )

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
    }
}
