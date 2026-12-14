package com.orbit.launcher

import android.Manifest
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.drawable.GradientDrawable
import android.media.AudioManager
import android.os.Bundle
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.BackEventCompat
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.BlurEngine
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.PopupWidgetBinding
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.core.SwipeDownAction
import com.orbit.launcher.core.WallpaperDepthEngine
import com.orbit.launcher.core.WidgetPlacement
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.search.ClipboardVault
import com.orbit.launcher.search.CommandPaletteOverlay
import com.orbit.launcher.search.GoogleSearchHelper
import com.orbit.launcher.search.SystemCommands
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
import com.orbit.launcher.workspace.DockResolver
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
    private lateinit var editBottomBar: LinearLayout
    private val editBottomActionViews = ArrayList<Triple<LinearLayout, ImageView, TextView>>(3)
    private lateinit var drawerSheet: AppDrawerSheet
    private lateinit var paletteOverlay: CommandPaletteOverlay
    private lateinit var folderOverlay: FolderOverlay
    private lateinit var popupWidgetOverlay: PopupWidgetOverlay
    private lateinit var mindfulPauseOverlay: MindfulPauseOverlay
    private lateinit var blurEngine: BlurEngine
    private lateinit var wallpaperDepthEngine: WallpaperDepthEngine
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
    private var pendingStackTargetWidgetId: String? = null
    private var pendingPopupApp: AppEntry? = null
    private var pendingAudioSwitchDevice: AudioOutputDevice? = null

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
            adapter = pagerAdapter
        }
        feedPane = FeedPaneView(this)
        pageIndicatorView = PageIndicatorView(this)
        dockView = DockView(this)
        editBottomBar = buildEditBottomBar()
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
                editBottomBar,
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
        OrbitTheme.invalidateCache()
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
            val prefs = graph.store.prefs.value
            val layout = graph.store.layout.value
            val pages = layout.effectivePages()
            val pageIdx = currentHomePageIndex()
            val currentPage = pages.getOrNull(pageIdx) ?: pages.first()
            val homeIndex = currentPage.items.indexOfFirst { it is WorkspaceItem.App && it.key == entry.key }
            val isOnThisPage = homeIndex >= 0
            val visibleCap = DockResolver.visiblePinnedCapacity(prefs.showRecentDockApp, prefs.gridColumns.coerceIn(4, 5))
            val visibleDock = DockResolver.visiblePinnedItems(layout.dock, prefs.showRecentDockApp, prefs.gridColumns.coerceIn(4, 5))
            val dockIndex = visibleDock.indexOfFirst { it is WorkspaceItem.App && it.key == entry.key }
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
                dockItemCount = visibleDock.size,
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
        drawerSheet.onOpenPalette = {
            drawerSheet.close()
            paletteOverlay.open()
        }
        drawerSheet.onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) }
        drawerSheet.onTogglePrivateSpace = { unlock -> graph.catalog.lockOrUnlockPrivateSpace(unlock) }

        val openFolder: (WorkspaceItem.Folder, View) -> Unit = { folder, sourceView ->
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
            view.smartspaceView.onOpenAudioOutput = { openAudioSheet() }
        }

        view.onOpenWidgetMenu = { widgetItem ->
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
            showWidgetMenu(pIdx, widgetItem)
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
        view.onHomeEmptyLongPress = {
            OrbitUi.haptic(view, HapticFeedbackConstants.LONG_PRESS)
            setHomeEditMode(page.id, true)
        }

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

    private data class PagerSlot(val id: String, val view: View)

    private class OrbitPagerAdapter : RecyclerView.Adapter<OrbitPagerAdapter.PageVH>() {

        class PageVH(val container: FrameLayout) : RecyclerView.ViewHolder(container)

        private var slots: List<PagerSlot> = emptyList()
        private val stableIds = HashMap<String, Long>(16)
        private var nextStableId = 1L

        init {
            setHasStableIds(true)
        }

        fun submitPages(nextSlots: List<PagerSlot>) {
            val oldSlots = slots
            val diff = DiffUtil.calculateDiff(object : DiffUtil.Callback() {
                override fun getOldListSize(): Int = oldSlots.size
                override fun getNewListSize(): Int = nextSlots.size
                override fun areItemsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                    oldSlots[oldItemPosition].id == nextSlots[newItemPosition].id

                override fun areContentsTheSame(oldItemPosition: Int, newItemPosition: Int): Boolean =
                    oldSlots[oldItemPosition].view === nextSlots[newItemPosition].view
            })
            slots = nextSlots
            diff.dispatchUpdatesTo(this)
        }

        override fun getItemCount(): Int = slots.size

        override fun getItemId(position: Int): Long =
            stableIds.getOrPut(slots[position].id) { nextStableId++ }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PageVH {
            val container = FrameLayout(parent.context).apply {
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            return PageVH(container)
        }

        override fun onBindViewHolder(holder: PageVH, position: Int) {
            val pageView = slots[position].view
            if (pageView.parent !== holder.container) {
                (pageView.parent as? ViewGroup)?.removeView(pageView)
                holder.container.removeAllViews()
                holder.container.addView(
                    pageView,
                    FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                )
            }
        }

        override fun onViewRecycled(holder: PageVH) {
            holder.container.removeAllViews()
            super.onViewRecycled(holder)
        }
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

        // Evict deleted HomePage views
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
        applyEditBottomBarPalette(palette)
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
        // Rebind Home & Dock icons live when wallpaper colors change while Themed Icons are active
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
        pageIndex: Int = currentHomePageIndex(),
        stackTargetWidgetId: String? = null
    ) {
        pendingStackTargetWidgetId = stackTargetWidgetId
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
                val stackTargetId = pendingStackTargetWidgetId
                val prefs = graph.store.prefs.value
                val curLayout = graph.store.layout.value
                val pages = curLayout.effectivePages()
                val page = pages.getOrNull(pIdx) ?: pages.firstOrNull()
                if (page != null) {
                    val cols = prefs.gridColumns.coerceIn(3, 6)
                    val rows = page.gridRows(pIdx == 0, prefs.gridRows)
                    if (stackTargetId != null) {
                        graph.store.updateLayout { layout ->
                            layout.withUpdatedPage(pIdx) { p ->
                                p.addWidgetToExistingItem(stackTargetId, widgetId, cols, rows)
                            }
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
                        val targetPos = (if (feedPageEnabled) 1 else 0) + pIdx
                        if (pager.currentItem != targetPos) {
                            pager.setCurrentItem(targetPos, false)
                        }
                        pager.post {
                            obtainHomePageView(page, pIdx).beginWidgetPlacement(newWidget, isNew = true)
                        }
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
        pendingStackTargetWidgetId = null
        pendingPopupApp = null
    }

    private fun computeNaturalWidgetSpan(
        info: AppWidgetProviderInfo,
        cols: Int,
        rows: Int
    ): Pair<Int, Int> {
        val rawC = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && info.targetCellWidth > 0) {
            info.targetCellWidth
        } else {
            ((info.minWidth + 30) / 70f).roundToInt()
        }
        val rawR = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S && info.targetCellHeight > 0) {
            info.targetCellHeight
        } else {
            ((info.minHeight + 30) / 70f).roundToInt()
        }
        return rawC.coerceIn(1, cols) to rawR.coerceIn(1, (rows - 1).coerceAtLeast(1))
    }

    private fun cleanupPendingWidget() {
        if (pendingWidgetId != AppWidgetManager.INVALID_APPWIDGET_ID) {
            runCatching { graph.widgetHost.deleteAppWidgetId(pendingWidgetId) }
        }
        pendingWidgetId = AppWidgetManager.INVALID_APPWIDGET_ID
        pendingWidgetProvider = null
        pendingStackTargetWidgetId = null
        pendingPopupApp = null
    }

    private fun showWidgetMenu(pageIndex: Int, widgetItem: HomeWidgetItem) {
        val palette = OrbitTheme.resolve(this)
        val activeId = widgetItem.widgetIds.getOrNull(widgetItem.activeIndex.coerceIn(0, (widgetItem.widgetIds.size - 1).coerceAtLeast(0)))
        val activeInfo = activeId?.let { runCatching { graph.widgetManager.getAppWidgetInfo(it) }.getOrNull() }
        val widgetTitle = activeInfo?.let { runCatching { it.loadLabel(packageManager) }.getOrNull() } ?: "Widget"

        OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = widgetTitle,
            subtitle = "Screen ${pageIndex + 1} • ${widgetItem.colSpan}×${widgetItem.rowSpan}" +
                if (widgetItem.widgetIds.size > 1) " • Stack (${widgetItem.widgetIds.size})" else ""
        ) { sheet, col ->
            val quickBar = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            fun quickBtn(iconRes: Int, label: String, accent: Boolean, isLast: Boolean, onClick: () -> Unit) {
                val btn = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    isClickable = true
                    isFocusable = true
                    setPadding(dp(6), dp(10), dp(6), dp(10))
                    background = OrbitUi.rippleCard(
                        fillColor = if (accent) palette.primaryContainer else palette.surfaceContainerHighest,
                        radiusPx = dp(18).toFloat(),
                        palette = palette
                    )
                    val ic = android.widget.ImageView(this@LauncherActivity).apply {
                        setImageDrawable(ContextCompat.getDrawable(this@LauncherActivity, iconRes))
                        setColorFilter(if (accent) palette.onPrimaryContainer else palette.onSurface)
                    }
                    val tv = android.widget.TextView(this@LauncherActivity).apply {
                        text = label
                        textSize = 11.5f
                        maxLines = 1
                        gravity = Gravity.CENTER
                        typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                        setTextColor(if (accent) palette.onPrimaryContainer else palette.onSurface)
                        setPadding(0, dp(4), 0, 0)
                    }
                    addView(ic, LinearLayout.LayoutParams(dp(20), dp(20)))
                    addView(tv)
                    setOnClickListener { onClick() }
                }
                quickBar.addView(
                    btn,
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (!isLast) marginEnd = dp(6)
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
                val prefs = graph.store.prefs.value
                var removedId: Int? = null
                graph.store.updateLayout { cur ->
                    cur.withUpdatedPage(pageIndex) { p ->
                        val rows = p.gridRows(pageIndex == 0, prefs.gridRows)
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
                removedId?.let { runCatching { graph.widgetHost.deleteAppWidgetId(it) } }
            }

            col.addView(quickBar, LinearLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT))

            val extraRows = ArrayList<Pair<Triple<Int, String, String?>, () -> Unit>>()
            if (activeId != null && activeInfo?.configure != null) {
                extraRows += Triple(R.drawable.ic_tune, "Configure Widget", "Adjust widget settings") to {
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
            if (widgetItem.widgetIds.size > 1) {
                val curIdx = widgetItem.activeIndex.coerceIn(0, widgetItem.widgetIds.lastIndex)
                extraRows += Triple(
                    R.drawable.ic_next,
                    "Next in Stack (${curIdx + 1}/${widgetItem.widgetIds.size})",
                    "Swipe widget up/down anytime to cycle"
                ) to {
                    sheet.dismiss()
                    val prefs = graph.store.prefs.value
                    val next = (curIdx + 1) % widgetItem.widgetIds.size
                    graph.store.updateLayout { cur ->
                        cur.withUpdatedPage(pageIndex) { p ->
                            val rows = p.gridRows(pageIndex == 0, prefs.gridRows)
                            p.cycleWidgetInItem(widgetItem.id, next, prefs.gridColumns.coerceIn(3, 6), rows)
                        }
                    }
                }
            }

            extraRows.forEachIndexed { idx, (meta, action) ->
                col.addView(
                    OrbitUi.sheetActionRow(
                        context = this,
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
                            (view.layoutParams as? LinearLayout.LayoutParams)?.topMargin = dp(10)
                        }
                    }
                )
            }
        }.show()
    }

    private fun buildEditBottomBar(): LinearLayout {
        editBottomActionViews.clear()
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(8), dp(10), dp(8))
            visibility = View.GONE
        }

        val actions = listOf(
            Triple(R.drawable.ic_apps, "Add apps") {
                showAddAppsToHomeSheet(currentHomePageIndex())
            },
            Triple(R.drawable.ic_widgets, "Add widgets") {
                beginPickWidget(WidgetTarget.STACK, pageIndex = currentHomePageIndex())
            },
            Triple(R.drawable.ic_wallpaper, "Wallpaper & Style") {
                exitAllEditModes()
                runCatching { startActivity(Intent(Intent.ACTION_SET_WALLPAPER)) }
            }
        )

        actions.forEach { (iconRes, title, onClick) ->
            val btn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(dp(6), dp(9), dp(6), dp(9))
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                    onClick()
                }
            }
            val icon = ImageView(this).apply {
                setImageResource(iconRes)
            }
            val label = TextView(this).apply {
                text = title
                textSize = 11.5f
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                gravity = Gravity.CENTER
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            }
            btn.addView(icon, LinearLayout.LayoutParams(dp(22), dp(22)))
            btn.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(5)
            })
            bar.addView(btn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(3)
                marginEnd = dp(3)
            })
            editBottomActionViews += Triple(btn, icon, label)
        }

        applyEditBottomBarPalette(OrbitTheme.resolve(this))
        return bar
    }

    private fun applyEditBottomBarPalette(palette: com.orbit.launcher.core.OrbitPalette) {
        if (!::editBottomBar.isInitialized) return
        val dockAlpha = if (palette.isNightMode) 0xB8 else 0xD2
        editBottomBar.background = GradientDrawable().apply {
            cornerRadius = dp(26).toFloat()
            setColor((dockAlpha shl 24) or (palette.surfaceContainerHigh and 0x00FFFFFF))
            setStroke(dp(1), (0x28 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        editBottomActionViews.forEachIndexed { idx, (btn, icon, label) ->
            val tint = if (idx == 0) palette.primary else palette.onSurface
            val cardColor = (0x1A shl 24) or (tint and 0x00FFFFFF)
            btn.background = OrbitUi.rippleCard(cardColor, dp(18).toFloat(), palette)
            icon.setColorFilter(tint)
            label.setTextColor(palette.onSurface)
        }
    }

    private fun updateBottomChromeForEditMode() {
        if (!::dockView.isInitialized || !::editBottomBar.isInitialized) return
        val placingWidget = homePageViews.values.any { it.isInWidgetPlacementMode() }
        val inEdit = hasActiveEditMode()
        when {
            placingWidget -> {
                dockView.visibility = View.GONE
                editBottomBar.visibility = View.GONE
                pageIndicatorView.visibility = View.GONE
            }
            inEdit -> {
                dockView.visibility = View.GONE
                editBottomBar.visibility = View.VISIBLE
                pageIndicatorView.visibility = View.VISIBLE
            }
            else -> {
                dockView.visibility = View.VISIBLE
                editBottomBar.visibility = View.GONE
                pageIndicatorView.visibility = View.VISIBLE
            }
        }
    }

    private fun showAddAppsToHomeSheet(pageIndex: Int) {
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
                    this,
                    "Screen ${srcPageIdx + 1} is full — moved $label to Screen ${dstIdx + 1}",
                    Toast.LENGTH_SHORT
                ).show()
            }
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

    private enum class PredictiveBackTarget {
        NONE,
        MINDFUL,
        PALETTE,
        POPUP_WIDGET,
        FOLDER,
        DRAWER,
        PAGER_RETURN
    }

    private fun resolveActiveBackTarget(): PredictiveBackTarget = when {
        mindfulPauseOverlay.isOpen -> PredictiveBackTarget.MINDFUL
        paletteOverlay.isOpen -> PredictiveBackTarget.PALETTE
        popupWidgetOverlay.isOpen -> PredictiveBackTarget.POPUP_WIDGET
        folderOverlay.isOpen -> PredictiveBackTarget.FOLDER
        drawerSheet.isOpen -> PredictiveBackTarget.DRAWER
        else -> {
            val homeIndex = if (feedPageEnabled) 1 else 0
            if (pager.currentItem != homeIndex) PredictiveBackTarget.PAGER_RETURN else PredictiveBackTarget.NONE
        }
    }

    private fun setupBackNavigation() {
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            private var activeTarget: PredictiveBackTarget = PredictiveBackTarget.NONE

            override fun handleOnBackStarted(backEvent: BackEventCompat) {
                activeTarget = resolveActiveBackTarget()
                when (activeTarget) {
                    PredictiveBackTarget.MINDFUL -> mindfulPauseOverlay.onPredictiveBackStart()
                    PredictiveBackTarget.PALETTE -> paletteOverlay.onPredictiveBackStart()
                    PredictiveBackTarget.POPUP_WIDGET -> popupWidgetOverlay.onPredictiveBackStart()
                    PredictiveBackTarget.FOLDER -> folderOverlay.onPredictiveBackStart()
                    PredictiveBackTarget.DRAWER -> drawerSheet.onPredictiveBackStart()
                    PredictiveBackTarget.PAGER_RETURN -> {
                        PlatformCapabilities.requestHighRefreshRate(pager)
                        SpringPhysics.cancel(pager, DynamicAnimation.TRANSLATION_X)
                    }
                    PredictiveBackTarget.NONE -> Unit
                }
            }

            override fun handleOnBackProgressed(backEvent: BackEventCompat) {
                val p = backEvent.progress.coerceIn(0f, 1f)
                val fromLeft = backEvent.swipeEdge == BackEventCompat.EDGE_LEFT
                when (activeTarget) {
                    PredictiveBackTarget.MINDFUL -> mindfulPauseOverlay.onPredictiveBackProgress(p, fromLeft)
                    PredictiveBackTarget.PALETTE -> paletteOverlay.onPredictiveBackProgress(p, fromLeft)
                    PredictiveBackTarget.POPUP_WIDGET -> popupWidgetOverlay.onPredictiveBackProgress(p, fromLeft)
                    PredictiveBackTarget.FOLDER -> folderOverlay.onPredictiveBackProgress(p, fromLeft)
                    PredictiveBackTarget.DRAWER -> drawerSheet.onPredictiveBackProgress(p, fromLeft)
                    PredictiveBackTarget.PAGER_RETURN -> {
                        val homeIndex = if (feedPageEnabled) 1 else 0
                        val towardHome = if (pager.currentItem < homeIndex) -1f else 1f
                        pager.translationX = towardHome * dp(28) * p
                    }
                    PredictiveBackTarget.NONE -> Unit
                }
            }

            override fun handleOnBackCancelled() {
                when (activeTarget) {
                    PredictiveBackTarget.MINDFUL -> mindfulPauseOverlay.onPredictiveBackCancel()
                    PredictiveBackTarget.PALETTE -> paletteOverlay.onPredictiveBackCancel()
                    PredictiveBackTarget.POPUP_WIDGET -> popupWidgetOverlay.onPredictiveBackCancel()
                    PredictiveBackTarget.FOLDER -> folderOverlay.onPredictiveBackCancel()
                    PredictiveBackTarget.DRAWER -> drawerSheet.onPredictiveBackCancel()
                    PredictiveBackTarget.PAGER_RETURN -> {
                        SpringPhysics.animate(
                            pager,
                            DynamicAnimation.TRANSLATION_X,
                            0f,
                            stiffness = SpringForce.STIFFNESS_MEDIUM,
                            onEnd = { PlatformCapabilities.clearRefreshRateHint(pager) }
                        )
                    }
                    PredictiveBackTarget.NONE -> Unit
                }
                activeTarget = PredictiveBackTarget.NONE
            }

            override fun handleOnBackPressed() {
                if (activeTarget == PredictiveBackTarget.PAGER_RETURN && pager.translationX != 0f) {
                    SpringPhysics.cancel(pager, DynamicAnimation.TRANSLATION_X)
                    pager.translationX = 0f
                    PlatformCapabilities.clearRefreshRateHint(pager)
                }
                activeTarget = PredictiveBackTarget.NONE
                if (closeAllOverlays()) return
                val canceledPlacement = homePageViews.values.any { page ->
                    if (page.isInWidgetPlacementMode()) {
                        page.cancelWidgetPlacement()
                        true
                    } else false
                }
                if (canceledPlacement) return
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
