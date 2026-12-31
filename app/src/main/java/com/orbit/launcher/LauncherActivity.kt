package com.orbit.launcher

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.graphics.Typeface
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.Choreographer
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.BackupPopupWidgetSpec
import com.orbit.launcher.core.BlurEngine
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.HomeGestureResolver
import com.orbit.launcher.core.NoteAttachmentStore
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.WallpaperDepthEngine
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.edge.ClipboardIntentResolver
import com.orbit.launcher.home.DockSearchCoordinator
import com.orbit.launcher.home.HomeEditBatchController
import com.orbit.launcher.home.HomePagerController
import com.orbit.launcher.home.HomeStateBinder
import com.orbit.launcher.home.MindfulLaunchGate
import com.orbit.launcher.home.SmartStackController
import com.orbit.launcher.home.UsageRecentsController
import com.orbit.launcher.search.CommandPaletteOverlay
import com.orbit.launcher.search.GoogleSearchHelper
import com.orbit.launcher.search.SearchCommandActions
import com.orbit.launcher.search.SnippetManagerSheet
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartspaceActionSheetCoordinator
import com.orbit.launcher.smartspace.SmartspaceNotificationExpansionOverlay
import com.orbit.launcher.smartspace.TimerSlashCommand
import com.orbit.launcher.smartspace.hasExternalMediaAudioConnected
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import com.orbit.launcher.widgets.LauncherWidgetCoordinator
import com.orbit.launcher.widgets.PopupWidgetOverlay
import com.orbit.launcher.widgets.WidgetPickerOverlay
import com.orbit.launcher.widgets.WidgetTarget
import com.orbit.launcher.workspace.AnchoredQuickPopup
import com.orbit.launcher.workspace.AppDrawerSheet
import com.orbit.launcher.workspace.DockView
import com.orbit.launcher.workspace.DragRootFrameLayout
import com.orbit.launcher.workspace.EditAddPageCardView
import com.orbit.launcher.workspace.FeedPaneView
import com.orbit.launcher.workspace.FolderOverlay
import com.orbit.launcher.workspace.MindfulPauseOverlay
import com.orbit.launcher.workspace.OverlayCoordinator
import com.orbit.launcher.workspace.PageIndicatorView
import com.orbit.launcher.workspace.PageManagerOverlay
import com.orbit.launcher.workspace.PrivateVaultController
import com.orbit.launcher.workspace.SmartFolderEngine
import com.orbit.launcher.workspace.SmartFolderResolution
import com.orbit.launcher.workspace.TapToMoveOverlay
import com.orbit.launcher.workspace.WorkspaceActionsCoordinator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID
import kotlin.math.roundToInt

class LauncherActivity : AppCompatActivity() {

    private lateinit var graph: AppGraph
    private var lastAutoWidgetRestoreSig: String? = null
    private lateinit var rootFrame: DragRootFrameLayout
    private lateinit var pager: androidx.viewpager2.widget.ViewPager2
    private lateinit var feedPane: FeedPaneView
    private lateinit var bottomChrome: LinearLayout
    private lateinit var pageIndicatorView: PageIndicatorView
    private lateinit var dockView: DockView
    private lateinit var editBottomBar: EditModeBottomBar
    private lateinit var editAddPageCard: EditAddPageCardView
    private lateinit var drawerSheet: AppDrawerSheet
    private lateinit var paletteOverlay: CommandPaletteOverlay
    private lateinit var folderOverlay: FolderOverlay
    private lateinit var popupWidgetOverlay: PopupWidgetOverlay
    private lateinit var mindfulPauseOverlay: MindfulPauseOverlay
    private lateinit var anchoredQuickPopup: AnchoredQuickPopup
    private lateinit var smartspaceNotifOverlay: SmartspaceNotificationExpansionOverlay
    private lateinit var tapToMoveOverlay: TapToMoveOverlay
    private lateinit var pageManagerOverlay: PageManagerOverlay
    private lateinit var widgetPickerOverlay: WidgetPickerOverlay
    private lateinit var blurEngine: BlurEngine
    private lateinit var wallpaperDepthEngine: WallpaperDepthEngine
    private lateinit var overlayCoordinator: OverlayCoordinator

    private lateinit var widgetCoordinator: LauncherWidgetCoordinator
    private lateinit var workspaceActions: WorkspaceActionsCoordinator
    private lateinit var itemPopupCoordinator: LauncherItemPopupCoordinator
    private lateinit var gestureDispatcher: HomeGestureDispatcher
    private lateinit var privateVaultController: PrivateVaultController

    private lateinit var usageRecents: UsageRecentsController
    private lateinit var smartStackController: SmartStackController
    private lateinit var mindfulLaunchGate: MindfulLaunchGate
    private lateinit var dockCoordinator: DockSearchCoordinator
    private lateinit var pagerController: HomePagerController
    private lateinit var editBatchController: HomeEditBatchController
    private lateinit var stateBinder: HomeStateBinder

    private val homeResumeFilter = HomeResumeFilter()
    private val homeIntentReturnPolicy = HomeIntentReturnPolicy()
    private var lastUiNightMode: Int = -1
    private var promptedTimerNotificationPermission = false
    private var unregisterWallpaperColors: (() -> Unit)? = null

    private var lastTopInset: Int = 0
    private var lastBottomInset: Int = 0
    private var lastAppliedHomeTopInset: Int = -1
    private var lastAppliedHomeBottomInset: Int = -1
    private var lastAppliedHomeReservedBottom: Int = -1
    private var lastAppliedHomeEditBottomReserved: Int = -1
    private var bottomChromeHeight: Int = 0
    private var editBottomChromeHeight: Int = 0
    private var activeDragAllowsDock: Boolean = false
    private var defaultHomeBanner: LinearLayout? = null
    private var defaultHomeBannerDismissedForSession: Boolean = false
    private var updateAvailableBanner: LinearLayout? = null
    private var updateBannerTag: String? = null
    private var lastExclusionRects: List<Rect>? = null
    private var pendingGestureExclusionRunnable: Runnable? = null
    private var pendingApplyHomeInsetsRunnable: Runnable? = null
    private var pendingApplyHomeInsetsForce: Boolean = false
    private var pendingStartFrameCallback: Choreographer.FrameCallback? = null
    private var pendingPostFrameStartRunnable: Runnable? = null
    private var pendingScreenshotCheckRunnable: Runnable? = null
    private var notifUiActivated: Boolean = false
    private var smartspaceActivated: Boolean = false
    private var widgetHostListening: Boolean = false

    private val smartspaceActionSheets: SmartspaceActionSheetCoordinator by lazy {
        SmartspaceActionSheetCoordinator(object : SmartspaceActionSheetCoordinator.Host {
            override val activity get() = this@LauncherActivity
            override val graph get() = this@LauncherActivity.graph
            override val scope get() = lifecycleScope
            override val pixelWeatherPackage get() = PIXEL_WEATHER_PACKAGE
            override fun launchParkedCarCamera(fileName: String, targetUri: Uri) {
                pendingParkedCarPhotoFileName = fileName
                try {
                    takeParkedCarPhotoLauncher.launch(targetUri)
                } catch (e: ActivityNotFoundException) {
                    pendingParkedCarPhotoFileName = null
                    throw e
                }
            }
            override fun openFeedPageIfEnabled() {
                if (graph.store.prefs.value.showFeedPage) {
                    pager.setCurrentItem(0, true)
                }
            }
        })
    }

    private val bindWidgetLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        widgetCoordinator.onBindResult(result.resultCode)
    }

    private val defaultHomeRoleLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshDefaultHomeBanner()
    }

    private val speechRecognizerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
                ?.trim()
                .orEmpty()
            if (spoken.isNotEmpty()) {
                paletteOverlay.open(spoken)
            }
        }
    }

    private val bluetoothRoutingPermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { _ ->
        workspaceActions.onBluetoothPermissionsResult()
    }

    private val timerNotifPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ -> }

    private var pendingNoteImagePickCallback: ((List<String>) -> Unit)? = null
    private var pendingNoteImagePickSlots: Int = NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE
    private var pendingParkedCarPhotoFileName: String? = null

    private val takeParkedCarPhotoLauncher = registerForActivityResult(
        ActivityResultContracts.TakePicture()
    ) { saved ->
        val fileName = pendingParkedCarPhotoFileName
        pendingParkedCarPhotoFileName = null
        if (saved && !fileName.isNullOrBlank()) {
            graph.parkedCarController.attachPhoto(fileName)
            Toast.makeText(this, R.string.ws_pillar_photo_saved, Toast.LENGTH_SHORT).show()
            if (!isFinishing && !isDestroyed && graph.store.parkedCar.value != null) {
                smartspaceActionSheets.showParkedCarSheet()
            }
        }
    }

    private val pickNoteImagesLauncher = registerForActivityResult(
        ActivityResultContracts.PickMultipleVisualMedia(NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE)
    ) { uris: List<Uri> ->
        val callback = pendingNoteImagePickCallback
        val slots = pendingNoteImagePickSlots
        pendingNoteImagePickCallback = null
        if (callback == null || uris.isEmpty()) return@registerForActivityResult
        lifecycleScope.launch {
            val imported = withContext(Dispatchers.IO) {
                NoteAttachmentStore.importUris(this@LauncherActivity, uris, maxCount = slots)
            }
            callback(imported)
        }
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == LauncherWidgetCoordinator.REQUEST_CONFIGURE_WIDGET) {
            widgetCoordinator.onConfigureResult(resultCode)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        lastUiNightMode = resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK
        volumeControlStream = AudioManager.STREAM_MUSIC
        WindowCompat.setDecorFitsSystemWindows(window, false)

        graph = (application as OrbitApp).graph
        initViews()
        initCoordinators()
        wireCockpit()
        setupInsets()
        pagerController.setupPager(
            showFeed = graph.store.prefs.value.showFeedPage,
            pages = graph.store.layout.value.effectivePages(),
            jumpToHome = true,
            preferredPageId = graph.lastActiveHomePageId
        )
        stateBinder.observeState()
        unregisterWallpaperColors = OrbitTheme.addWallpaperColorsListener(this) {
            if (::wallpaperDepthEngine.isInitialized) wallpaperDepthEngine.refreshWallpaperState()
            stateBinder.applyPaletteToAll()
        }
        setupBackNavigation()
        ViewCompat.requestApplyInsets(rootFrame)
        lifecycleScope.launch {
            graph.store.awaitLoaded()
            if (resumeOnboardingIfAwaitingDefaultHomeReturn()) return@launch
            if (!graph.store.prefs.value.onboardingCompleted &&
                !com.orbit.launcher.onboarding.OnboardingSessionState.hasAutoLaunchedThisProcess
            ) {
                com.orbit.launcher.onboarding.OnboardingSessionState.hasAutoLaunchedThisProcess = true
                startActivity(
                    Intent(
                        this@LauncherActivity,
                        com.orbit.launcher.onboarding.OnboardingActivity::class.java
                    )
                )
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                graph.appUpdateEngine.state.collect {
                    refreshUpdateBanner()
                }
            }
        }
    }

    private fun initViews() {
        rootFrame = DragRootFrameLayout(this)
        pager = androidx.viewpager2.widget.ViewPager2(this).apply {
            offscreenPageLimit = 2
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        feedPane = FeedPaneView(this)
        editAddPageCard = EditAddPageCardView(this).apply {
            onAddPageClick = { editBatchController.appendNewHomePageFromEditMode() }
        }
        pageIndicatorView = PageIndicatorView(this)
        dockView = DockView(this)
        editBottomBar = EditModeBottomBar(
            context = this,
            onAddApps = { workspaceActions.showAddAppsToHomeSheet(pagerController.currentHomePageIndex()) },
            onAddWidgets = {
                widgetCoordinator.beginPickWidget(WidgetTarget.STACK, pageIndex = pagerController.currentHomePageIndex())
            },
            onManagePages = { editBatchController.openPageManager() },
            onWallpaperAndStyle = {
                editBatchController.exitAllEditModes()
                runCatching { startActivity(Intent(Intent.ACTION_SET_WALLPAPER)) }
            },
            onBatchGroupFolder = { editBatchController.commitBatchGroupSelected() },
            onBatchMove = { editBatchController.startBatchTapToMove() },
            onBatchRemove = { editBatchController.commitBatchRemoveSelected() },
            onBatchClear = { editBatchController.clearAllBatchSelections() }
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
                if (v.height <= 0) return@addOnLayoutChangeListener
                var changed = false
                if (dockView.visibility == View.VISIBLE && v.height != bottomChromeHeight) {
                    bottomChromeHeight = v.height
                    changed = true
                }
                if (editBottomBar.view.visibility == View.VISIBLE && v.height != editBottomChromeHeight) {
                    editBottomChromeHeight = v.height
                    changed = true
                }
                if (changed) scheduleApplyHomeInsetsToAll()
            }
        }

        drawerSheet = AppDrawerSheet(this)
        paletteOverlay = CommandPaletteOverlay(this)
        folderOverlay = FolderOverlay(this)
        popupWidgetOverlay = PopupWidgetOverlay(this)
        mindfulPauseOverlay = MindfulPauseOverlay(this)
        anchoredQuickPopup = AnchoredQuickPopup(this)
        smartspaceNotifOverlay = SmartspaceNotificationExpansionOverlay(this)
        tapToMoveOverlay = TapToMoveOverlay(this)
        pageManagerOverlay = PageManagerOverlay(this)
        widgetPickerOverlay = WidgetPickerOverlay(this)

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
        rootFrame.addView(tapToMoveOverlay, FrameLayout.LayoutParams(MATCH, MATCH))
        rootFrame.addView(pageManagerOverlay, FrameLayout.LayoutParams(MATCH, MATCH))
        rootFrame.addView(widgetPickerOverlay, FrameLayout.LayoutParams(MATCH, MATCH))
        rootFrame.addView(anchoredQuickPopup, FrameLayout.LayoutParams(MATCH, MATCH))
        rootFrame.addView(smartspaceNotifOverlay, FrameLayout.LayoutParams(MATCH, MATCH))
        setContentView(rootFrame)
    }

    private fun initCoordinators() {
        usageRecents = UsageRecentsController(this, graph)

        smartStackController = SmartStackController(
            context = this,
            lifecycleOwner = this,
            graph = graph,
            hostView = rootFrame,
            effectivePrefs = { raw -> if (::stateBinder.isInitialized) stateBinder.effectivePrefs(raw) else raw },
            homePageViewForId = { id -> pagerController.homePageViews[id] },
            isBlockedForEditOrDrag = {
                (::editBatchController.isInitialized && (editBatchController.hasActiveEditMode() || editBatchController.isDragging()))
            },
            isActivityAlive = { !isFinishing && !isDestroyed }
        ).also {
            it.restoreFromStore(graph.store.smartStackOverridesRaw.value)
        }

        privateVaultController = PrivateVaultController(
            activity = this,
            store = graph.store,
            iconPipeline = graph.iconPipeline,
            paletteProvider = { OrbitTheme.resolve(this) },
            appsProvider = { graph.catalog.snapshot.value.apps },
            onLaunchApp = { entry, anchor -> mindfulLaunchGate.launchAppWithMindfulCheck(entry, anchor) }
        )

        mindfulLaunchGate = MindfulLaunchGate(
            context = this,
            lifecycleOwner = this,
            graph = graph,
            mindfulPauseOverlay = mindfulPauseOverlay,
            privateVaultController = privateVaultController
        )

        widgetCoordinator = LauncherWidgetCoordinator(
            activity = this,
            graph = graph,
            currentHomePageIndexProvider = { pagerController.currentHomePageIndex() },
            launchBindIntent = { bindWidgetLauncher.launch(it) },
            onNavigateToHomePage = { pageIdx, afterScroll ->
                val targetPos = (if (pagerController.feedPageEnabled) 1 else 0) + pageIdx
                if (pager.currentItem != targetPos) pager.setCurrentItem(targetPos, false)
                pager.post { afterScroll() }
            },
            obtainHomePageView = { page, idx -> pagerController.obtainHomePageView(page, idx) },
            openWidgetPicker = { filterPkg, onDragOut, onPicked ->
                anchoredQuickPopup.dismissImmediate()
                widgetPickerOverlay.open(
                    filterPackage = filterPkg,
                    onBeginDragOut = onDragOut,
                    onPicked = onPicked
                )
            },
            onBeginWidgetDragOut = { info, previewBmp, colSpan, rowSpan, rawX, rawY ->
                anchoredQuickPopup.dismissImmediate()
                editBatchController.dragController?.beginNewWidgetDrag(
                    providerInfo = info,
                    previewBitmap = previewBmp,
                    colSpan = colSpan,
                    rowSpan = rowSpan,
                    currentPageIndex = pagerController.currentHomePageIndex(),
                    touchWindowX = rawX,
                    touchWindowY = rawY
                ) ?: false
            },
            onWidgetDeletedPermanently = { deletedWidgetId ->
                smartStackController.onWidgetDeleted(deletedWidgetId)
                // Destroyed AppWidgetIds cannot be resurrected via Undo; clear Edit Mode history.
                editBatchController.clearUndoHistory()
            },
            onManualCycleStack = { widgetItemId, _ ->
                smartStackController.recordManualOverride(widgetItemId)
            },
            onSmartRotateToggled = { widgetItemId, enabled ->
                if (enabled) smartStackController.clearOverrideAndReevaluate(widgetItemId)
            },
            onStackWidgetAdded = { widgetItemId ->
                smartStackController.recordManualOverride(widgetItemId)
            },
            isEditModeActiveProvider = { editBatchController.hasActiveEditMode() },
            onRestoreEditMode = { idx ->
                val pageId = graph.store.layout.value.effectivePages().getOrNull(idx)?.id
                if (pageId != null) editBatchController.setHomeEditMode(pageId, true)
            },
            onPopupWidgetRestored = { app, binding, originRect ->
                if (!isFinishing && !isDestroyed) {
                    popupWidgetOverlay.open(app.label, binding, originRect)
                }
            }
        )

        workspaceActions = WorkspaceActionsCoordinator(
            context = this,
            graph = graph,
            uiScope = lifecycleScope,
            currentHomePageIndexProvider = { pagerController.currentHomePageIndex() },
            updateLayoutWithEditUndo = { transform -> editBatchController.updateLayoutWithEditUndo(transform) },
            onSetHomeEditMode = { pageId, enabled -> editBatchController.setHomeEditMode(pageId, enabled) },
            onNavigateToHomePage = { destIndex ->
                val targetPos = (if (pagerController.feedPageEnabled) 1 else 0) + destIndex
                pager.setCurrentItem(targetPos, true)
            },
            onBindPopupWidget = { targetApp ->
                widgetCoordinator.beginPickWidget(
                    target = WidgetTarget.POPUP_APP,
                    filterPackage = targetApp.key.packageName,
                    popupApp = targetApp
                )
            },
            onRestorePopupWidget = { targetApp, spec ->
                widgetCoordinator.restorePendingPopupWidget(targetApp, spec, null)
            },
            onOpenFolder = { folder, sourceView -> openFolderOverlay(folder, sourceView) },
            onOpenPalette = { initial -> paletteOverlay.open(initial) },
            onLaunchAppWithMindfulCheck = { entry, source -> mindfulLaunchGate.launchAppWithMindfulCheck(entry, source) },
            onRequestBluetoothPermissions = { perms -> bluetoothRoutingPermLauncher.launch(perms) },
            rootAnchorProvider = { rootFrame }
        )

        itemPopupCoordinator = LauncherItemPopupCoordinator(
            context = this,
            graph = graph,
            anchoredQuickPopup = anchoredQuickPopup,
            workspaceActions = workspaceActions,
            widgetCoordinator = widgetCoordinator,
            obtainHomePageView = { page, idx -> pagerController.obtainHomePageView(page, idx) },
            updateLayoutWithEditUndo = { transform -> editBatchController.updateLayoutWithEditUndo(transform) },
            startTapToMove = { pending -> editBatchController.startTapToMove(pending) }
        )

        gestureDispatcher = HomeGestureDispatcher(
            context = this,
            prefsProvider = { graph.store.prefs.value },
            onOpenDrawer = { openDrawerSheet() },
            onOpenCommandPalette = { paletteOverlay.open() },
            onToggleEditMode = { editBatchController.toggleCurrentHomeEditMode() },
            onCycleFocusMode = { cycleFocusMode() },
            onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
            onOpenAudioOutput = { workspaceActions.openAudioSheet() },
            onOpenPrivateVault = { mindfulLaunchGate.openPrivateVaultWithGate() },
            onOpenAppByKey = { key ->
                val entry = graph.catalog.find(key) ?: return@HomeGestureDispatcher false
                mindfulLaunchGate.launchAppWithMindfulCheck(entry, rootFrame)
                true
            }
        )

        val swipeUpPopup: (AppEntry, View) -> Unit = { entry, view ->
            handleAppSwipeUp(entry, view, fallbackOpenDrawer = true)
        }

        dockCoordinator = DockSearchCoordinator(
            context = this,
            graph = graph,
            dockView = dockView,
            pageIndicatorView = pageIndicatorView,
            editBottomBar = editBottomBar,
            paletteOverlay = paletteOverlay,
            anchoredQuickPopup = anchoredQuickPopup,
            workspaceActions = workspaceActions,
            homeResumeFilter = homeResumeFilter,
            usageRecents = usageRecents,
            effectivePrefs = { raw -> if (::stateBinder.isInitialized) stateBinder.effectivePrefs(raw) else raw },
            dragControllerProvider = { if (::editBatchController.isInitialized) editBatchController.dragController else null },
            currentHomePageIndex = { pagerController.currentHomePageIndex() },
            homePageCount = { pagerController.currentHomePageCount },
            hasActiveEditMode = { if (::editBatchController.isInitialized) editBatchController.hasActiveEditMode() else false },
            isPlacingWidget = { if (::editBatchController.isInitialized) editBatchController.isPlacingWidget() else false },
            isTapToMoveActive = { if (::editBatchController.isInitialized) editBatchController.isTapToMoveActive() else false },
            isActiveDragAllowingDock = { activeDragAllowsDock },
            showAnchoredItemPopup = { item, entry, anchor, isDock, pageIndex ->
                itemPopupCoordinator.showItemPopup(item, entry, anchor, isDock, pageIndex)
            },
            openFolderOverlay = ::openFolderOverlay,
            launchVoiceSearch = ::launchVoiceSearch,
            onLaunchApp = { entry, view -> mindfulLaunchGate.launchAppWithMindfulCheck(entry, view) },
            onSwipeUpPopup = swipeUpPopup,
            onOpenAppMenu = { entry, _, _ -> workspaceActions.showAppActionMenu(entry) }
        )

        pagerController = HomePagerController(
            context = this,
            lifecycleOwner = this,
            graph = graph,
            pager = pager,
            feedPane = feedPane,
            drawerSheet = drawerSheet,
            bottomChrome = bottomChrome,
            editBottomBar = editBottomBar,
            editAddPageCard = editAddPageCard,
            pageIndicatorView = pageIndicatorView,
            onAppSwipeUp = swipeUpPopup,
            anchoredQuickPopup = anchoredQuickPopup,
            widgetCoordinator = widgetCoordinator,
            workspaceActions = workspaceActions,
            smartspaceActionSheets = smartspaceActionSheets,
            gestureDispatcher = gestureDispatcher,
            smartStackController = smartStackController,
            mindfulLaunchGate = mindfulLaunchGate,
            wallpaperDepthEngineProvider = { if (::wallpaperDepthEngine.isInitialized) wallpaperDepthEngine else null },
            dragControllerProvider = { if (::editBatchController.isInitialized) editBatchController.dragController else null },
            editBatchControllerProvider = { if (::editBatchController.isInitialized) editBatchController else null },
            resolveSmartFolder = ::resolveSmartFolder,
            openFolderOverlay = ::openFolderOverlay,
            openDrawerSheet = { openDrawerSheet() },
            openSmartspaceNotificationExpansion = ::openSmartspaceNotificationExpansion,
            showAnchoredItemPopup = { item, entry, anchor, isDock, pageIndex ->
                itemPopupCoordinator.showItemPopup(item, entry, anchor, isDock, pageIndex)
            },
            showAnchoredWidgetPopup = { wItem, wView, pageIndex ->
                itemPopupCoordinator.showWidgetPopup(wItem, wView, pageIndex)
            },
            latestSmartspaceCards = { if (::stateBinder.isInitialized) stateBinder.latestSmartspaceCards else emptyList() },
            latestSmartCheckIn = { if (::stateBinder.isInitialized) stateBinder.latestSmartCheckIn else null },
            lastTopInset = { lastTopInset },
            lastBottomInset = { lastBottomInset },
            bottomChromeHeight = { bottomChromeHeight },
            computeEditBottomReservedPx = ::computeEditBottomReservedPx,
            applyHomeInsetsToAll = { applyHomeInsetsToAll() },
            flushFeedDataIfNeeded = { if (::stateBinder.isInitialized) stateBinder.flushFeedDataIfNeeded() },
            syncSmartspaceTimerHostActive = { if (::stateBinder.isInitialized) stateBinder.syncSmartspaceTimerHostActive() },
            updateBottomChromeForEditMode = { dockCoordinator.updateBottomChromeForEditMode() },
            updateHomeGestureExclusion = ::updateHomeGestureExclusion,
            onUserWorkspaceInteraction = { homeIntentReturnPolicy.onUserWorkspaceInteraction() }
        )
        pager.adapter = pagerController.pagerAdapter

        editBatchController = HomeEditBatchController(
            context = this,
            graph = graph,
            rootFrame = rootFrame,
            pager = pager,
            dockView = dockView,
            editBottomBar = editBottomBar,
            anchoredQuickPopup = anchoredQuickPopup,
            pageManagerOverlay = pageManagerOverlay,
            tapToMoveOverlay = tapToMoveOverlay,
            widgetCoordinator = widgetCoordinator,
            smartStackController = smartStackController,
            homePageViews = { pagerController.homePageViews },
            feedPageEnabled = { pagerController.feedPageEnabled },
            currentPagerPageIds = { pagerController.currentPagerPageIds },
            currentHomePageIndex = { pagerController.currentHomePageIndex() },
            currentHomePageCount = { pagerController.currentHomePageCount },
            setupPager = { showFeed, pages, jump -> pagerController.setupPager(showFeed, pages, jump) },
            applyEditCarouselMode = { enabled -> pagerController.applyEditCarouselMode(enabled) },
            snapPagerToCurrentItem = { pagerController.snapPagerToCurrentItem() },
            syncEditCardMetadata = { pagerController.syncEditCardMetadata() },
            isTrailingAddCardActive = { pagerController.trailingAddCardActive },
            markPageManagerDirty = { dirty -> if (::stateBinder.isInitialized) stateBinder.pageManagerDirty = dirty },
            onActiveDragAllowsDockChanged = { activeDragAllowsDock = it },
            onChromeChanged = { dockCoordinator.updateBottomChromeForEditMode() },
            onGestureExclusionChanged = ::updateHomeGestureExclusion
        )
        editBatchController.dragController = editBatchController.createDragController()

        rootFrame.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                if (editBatchController.hasActiveEditMode()) {
                    rootFrame.post {
                        if (!isFinishing && !isDestroyed && editBatchController.hasActiveEditMode()) {
                            pagerController.applyEditCarouselMode(true)
                        }
                    }
                }
                updateHomeGestureExclusion()
            }
        }

        blurEngine = BlurEngine(this, pager, bottomChrome)
        blurEngine.attach()
        wallpaperDepthEngine = WallpaperDepthEngine(this, rootFrame)
        blurEngine.setProgressListener { progress ->
            wallpaperDepthEngine.setOverlayProgress(progress)
        }
        overlayCoordinator = OverlayCoordinator(
            drawerSheet = drawerSheet,
            paletteOverlay = paletteOverlay,
            folderOverlay = folderOverlay,
            popupWidgetOverlay = popupWidgetOverlay,
            mindfulPauseOverlay = mindfulPauseOverlay,
            pageManagerOverlay = pageManagerOverlay,
            widgetPickerOverlay = widgetPickerOverlay,
            smartspaceNotifOverlay = smartspaceNotifOverlay,
            anchoredQuickPopup = anchoredQuickPopup,
            tapToMoveOverlay = tapToMoveOverlay,
            blurEngine = blurEngine,
            workspaceViews = listOf(pager, bottomChrome),
            onGestureExclusionChanged = ::updateHomeGestureExclusion
        )
        blurEngine.setAvailabilityListener {
            if (!isFinishing && !isDestroyed && ::stateBinder.isInitialized) {
                stateBinder.applyPaletteToAll(rerenderHomePages = false)
            }
        }

        stateBinder = HomeStateBinder(
            context = this,
            lifecycleOwner = this,
            graph = graph,
            pagerController = pagerController,
            dockCoordinator = dockCoordinator,
            usageRecents = usageRecents,
            smartStackController = smartStackController,
            dockView = dockView,
            editBottomBar = editBottomBar,
            editAddPageCard = editAddPageCard,
            pageIndicatorView = pageIndicatorView,
            feedPane = feedPane,
            drawerSheet = drawerSheet,
            pageManagerOverlay = pageManagerOverlay,
            mindfulPauseOverlay = mindfulPauseOverlay,
            smartspaceNotifOverlay = smartspaceNotifOverlay,
            blurEngine = blurEngine,
            overlayCoordinator = overlayCoordinator,
            wallpaperDepthEngineProvider = { if (::wallpaperDepthEngine.isInitialized) wallpaperDepthEngine else null },
            dragControllerProvider = { editBatchController.dragController },
            homeResumeFilter = homeResumeFilter,
            hasPendingGestureExclusion = { pendingGestureExclusionRunnable != null },
            isActivityAlive = { !isFinishing && !isDestroyed },
            updateHomeGestureExclusion = ::updateHomeGestureExclusion
        )
    }

    private fun launchVoiceSearch() {
        GoogleSearchHelper.openVoiceSearch(
            context = this,
            onLaunchSpeechRecognizer = {
                val speechIntent = GoogleSearchHelper.createSpeechRecognizerIntent()
                if (GoogleSearchHelper.canResolve(this, speechIntent)) {
                    runCatching {
                        speechRecognizerLauncher.launch(speechIntent)
                        true
                    }.getOrDefault(false)
                } else {
                    false
                }
            },
            onFallbackOpenPalette = { paletteOverlay.open("") }
        )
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
            overlayCoordinator.applyInsets(bars.top, bars.bottom)
            editBatchController.dragController?.applyTopInset(bars.top)
            applyHomeInsetsToAll()
            insets
        }
    }

    private fun computeEditBottomReservedPx(): Int =
        maxOf(editBottomChromeHeight, lastBottomInset + dp(138)) + dp(14)

    private fun scheduleApplyHomeInsetsToAll(force: Boolean = false) {
        if (!::rootFrame.isInitialized) return
        if (force) pendingApplyHomeInsetsForce = true
        if (pendingApplyHomeInsetsRunnable != null) return
        val runnable = Runnable {
            pendingApplyHomeInsetsRunnable = null
            val forceNow = pendingApplyHomeInsetsForce
            pendingApplyHomeInsetsForce = false
            if (!isFinishing && !isDestroyed) applyHomeInsetsToAll(force = forceNow)
        }
        pendingApplyHomeInsetsRunnable = runnable
        rootFrame.post(runnable)
    }

    private fun applyHomeInsetsToAll(force: Boolean = false) {
        val reservedBottom = maxOf(bottomChromeHeight, lastBottomInset + dp(164)) + dp(22)
        val editBottomReserved = computeEditBottomReservedPx()
        if (!force &&
            lastTopInset == lastAppliedHomeTopInset &&
            lastBottomInset == lastAppliedHomeBottomInset &&
            reservedBottom == lastAppliedHomeReservedBottom &&
            editBottomReserved == lastAppliedHomeEditBottomReserved
        ) {
            return
        }
        lastAppliedHomeTopInset = lastTopInset
        lastAppliedHomeBottomInset = lastBottomInset
        lastAppliedHomeReservedBottom = reservedBottom
        lastAppliedHomeEditBottomReserved = editBottomReserved
        pagerController.homePageViews.values.forEach {
            it.applySystemInsets(lastTopInset, reservedBottom, lastBottomInset, editBottomReserved)
        }
        if (::editAddPageCard.isInitialized) {
            editAddPageCard.applyCardInsets(lastTopInset, reservedBottom, lastBottomInset, editBottomReserved)
        }
    }

    override fun onStart() {
        super.onStart()
        homeIntentReturnPolicy.onStart()
        graph.mindfulTimer.setHomeVisible(true)
        graph.focusTimer.setHomeVisible(true)
        stateBinder.syncSmartspaceTimerHostActive()
        if (pagerController.isFeedVisibleNow()) {
            stateBinder.flushFeedDataIfNeeded()
            graph.smartspace.mediaSource.setArtDecodingEnabled(true)
            feedPane.onFeedVisible()
        }
        schedulePostFirstFrameActivation()
    }

    private fun resumeOnboardingIfAwaitingDefaultHomeReturn(): Boolean {
        if (com.orbit.launcher.onboarding.OnboardingSessionState.consumeDefaultHomeReturnPending()) {
            startActivity(
                Intent(this, com.orbit.launcher.onboarding.OnboardingActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_REORDER_TO_FRONT)
            )
            return true
        }
        return false
    }

    override fun onResume() {
        super.onResume()
        homeIntentReturnPolicy.onResume()
        if (resumeOnboardingIfAwaitingDefaultHomeReturn()) return
        graph.edgeFlickController.setOrbitHomeVisible(true)
        graph.smartspace.resumeCheckInWakeup()
        OrbitNotificationListener.requestRebindIfDisconnected(this)
        mindfulLaunchGate.handleMindfulNotificationIntent(intent)
        pagerController.primaryPageView()?.smartspaceView?.refreshDateHeader()
        if (::wallpaperDepthEngine.isInitialized) wallpaperDepthEngine.refreshWallpaperState()
        if (::overlayCoordinator.isInitialized) overlayCoordinator.onResumeSync()
        refreshDefaultHomeBanner()
        refreshUpdateBanner()
        if (lastTopInset == 0 && lastBottomInset == 0 && ::rootFrame.isInitialized) {
            ViewCompat.requestApplyInsets(rootFrame)
        }
        scheduleDeferredHomeGestureExclusion()
    }

    override fun onPause() {
        cancelPendingHomeSettleCallbacks()
        blurEngine.clear()
        if (::wallpaperDepthEngine.isInitialized) wallpaperDepthEngine.clearZoom()
        PlatformCapabilities.clearRefreshRateHint(pager)
        graph.edgeFlickController.setOrbitHomeVisible(false)
        graph.smartspace.pauseCheckInWakeup()
        super.onPause()
    }

    override fun onStop() {
        homeIntentReturnPolicy.onStop()
        cancelPendingPostFrameActivation()
        smartStackController.cancelPending()
        pagerController.homePageViews.values.forEach {
            it.smartspaceView.setHostActive(false)
            it.smartCheckInStrip.flushPendingUndoOnStop()
        }
        graph.parkedCarController.flushDeferredPhotoCleanupIfCleared()
        editBatchController.dragController?.cancelDrag()
        if (::privateVaultController.isInitialized) privateVaultController.lock()
        if (::overlayCoordinator.isInitialized) {
            overlayCoordinator.onStopCleanup { editBatchController.clearTapToMoveState() }
        }
        if (editBatchController.hasActiveEditMode() || editBatchController.isPlacingWidget()) {
            editBatchController.exitAllEditModes()
        }
        feedPane.onFeedHidden()
        graph.smartspace.mediaSource.setArtDecodingEnabled(false)
        graph.smartspace.audioOutputSource.releaseUiDiscovery("feed")
        if (smartspaceActivated) {
            smartspaceActivated = false
            graph.smartspace.onInactive()
        }
        graph.mindfulTimer.setHomeVisible(false)
        graph.focusTimer.setHomeVisible(false)
        if (notifUiActivated) {
            notifUiActivated = false
            OrbitNotificationListener.setUiActive(false)
        }
        if (widgetHostListening) {
            widgetHostListening = false
            graph.widgetHost.releaseListening()
        }
        blurEngine.clear()
        if (::wallpaperDepthEngine.isInitialized) wallpaperDepthEngine.clearZoom()
        super.onStop()
    }

    override fun onDestroy() {
        cancelPendingHomeSettleCallbacks()
        cancelPendingPostFrameActivation()
        pendingApplyHomeInsetsRunnable?.let {
            if (::rootFrame.isInitialized) rootFrame.removeCallbacks(it)
        }
        pendingApplyHomeInsetsRunnable = null
        pendingApplyHomeInsetsForce = false
        smartStackController.cancelPending()
        unregisterWallpaperColors?.invoke()
        unregisterWallpaperColors = null
        if (::blurEngine.isInitialized) blurEngine.destroy()
        editBatchController.dragController?.destroy()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        homeIntentReturnPolicy.onWindowFocusChanged(hasFocus, SystemClock.uptimeMillis())
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (resumeOnboardingIfAwaitingDefaultHomeReturn()) return
        mindfulLaunchGate.handleMindfulNotificationIntent(intent)
        if (Intent.ACTION_MAIN == intent.action) {
            val exitedEdit = editBatchController.exitAllEditModes()
            val closedOverlay = overlayCoordinator.closeAllOverlays { editBatchController.clearTapToMoveState() }
            pagerController.primaryPageView()?.smartspaceView?.resetToTopPriority()
            val broughtToFront = (intent.flags and Intent.FLAG_ACTIVITY_BROUGHT_TO_FRONT) ==
                Intent.FLAG_ACTIVITY_BROUGHT_TO_FRONT
            val navAction = homeIntentReturnPolicy.onMainIntent(
                broughtToFront = broughtToFront,
                dismissedOverlayOrEdit = exitedEdit || closedOverlay,
                nowUptimeMs = SystemClock.uptimeMillis()
            )
            if (navAction == HomeIntentNavigationAction.RETURN_TO_PRIMARY_PAGE) {
                val primaryIdx = graph.store.layout.value.primaryPageIndex()
                val homeIndex = (if (pagerController.feedPageEnabled) 1 else 0) + primaryIdx
                if (pager.currentItem != homeIndex) pager.setCurrentItem(homeIndex, true)
            }
            scheduleDeferredHomeGestureExclusion()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val nextNight = newConfig.uiMode and Configuration.UI_MODE_NIGHT_MASK
        val nightChanged = lastUiNightMode == -1 || lastUiNightMode != nextNight
        lastUiNightMode = nextNight
        OrbitTheme.invalidateCache(clearWallpaperHint = nightChanged)
        com.orbit.launcher.core.OemCompatProfile.invalidateCache()
        homeResumeFilter.invalidate()
        stateBinder.applyPaletteToAll()
        rootFrame.requestApplyInsets()
        applyHomeInsetsToAll(force = true)
        updateHomeGestureExclusion()
    }

    private fun refreshDefaultHomeBanner() {
        if (!::rootFrame.isInitialized) return
        val shouldShow = !defaultHomeBannerDismissedForSession &&
            !editBatchController.hasActiveEditMode() &&
            !SettingsSystemHelper.isDefaultHome(this)
        if (!shouldShow) {
            defaultHomeBanner?.visibility = View.GONE
            refreshUpdateBanner()
            return
        }
        val palette = OrbitTheme.resolve(this)
        val banner = defaultHomeBanner ?: buildDefaultHomeBanner(palette).also { created ->
            defaultHomeBanner = created
            rootFrame.addView(
                created,
                FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                    marginStart = dp(16)
                    marginEnd = dp(16)
                    topMargin = lastTopInset + dp(8)
                }
            )
        }
        (banner.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            val desiredTop = lastTopInset + dp(8)
            if (lp.topMargin != desiredTop) {
                lp.topMargin = desiredTop
                banner.layoutParams = lp
            }
        }
        banner.background = OrbitUi.frostedCard(palette, dp(20).toFloat(), dp(1), elevated = true)
        banner.visibility = View.VISIBLE
        updateAvailableBanner?.visibility = View.GONE
    }

    private fun refreshUpdateBanner() {
        if (!::rootFrame.isInitialized) return
        val release = graph.appUpdateEngine.shouldShowHomeBanner(graph.appUpdateEngine.state.value)
        val defaultBannerVisible = defaultHomeBanner?.visibility == View.VISIBLE
        val inEdit = ::editBatchController.isInitialized && editBatchController.hasActiveEditMode()
        if (release == null || defaultBannerVisible || inEdit) {
            updateAvailableBanner?.visibility = View.GONE
            return
        }
        val palette = OrbitTheme.resolve(this)
        if (updateAvailableBanner == null || updateBannerTag != release.tagName) {
            updateAvailableBanner?.let { rootFrame.removeView(it) }
            updateBannerTag = release.tagName
            val created = com.orbit.launcher.updates.AppUpdateSheet.buildHomeUpdateBanner(
                context = this,
                palette = palette,
                release = release,
                onDismiss = {
                    graph.appUpdateEngine.dismissHomeBanner(release.tagName)
                    updateAvailableBanner?.visibility = View.GONE
                },
                onUpdateClick = {
                    startActivity(
                        Intent(this, SettingsActivity::class.java).apply {
                            putExtra(SettingsActivity.EXTRA_OPEN_UPDATES, true)
                        }
                    )
                }
            )
            updateAvailableBanner = created
            rootFrame.addView(
                created,
                FrameLayout.LayoutParams(MATCH, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP).apply {
                    marginStart = dp(16)
                    marginEnd = dp(16)
                    topMargin = lastTopInset + dp(8)
                }
            )
        }
        updateAvailableBanner?.let { banner ->
            (banner.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
                val desiredTop = lastTopInset + dp(8)
                if (lp.topMargin != desiredTop) {
                    lp.topMargin = desiredTop
                    banner.layoutParams = lp
                }
            }
            banner.background = OrbitUi.frostedCard(palette, dp(20).toFloat(), dp(1), elevated = true)
            banner.visibility = View.VISIBLE
        }
    }

    private fun buildDefaultHomeBanner(palette: OrbitPalette): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(dp(14), dp(8), dp(10), dp(8))
        elevation = dp(6).toFloat()
        background = OrbitUi.frostedCard(palette, dp(20).toFloat(), dp(1), elevated = true)
        val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(context).apply {
            text = this@LauncherActivity.getString(R.string.ws_set_orbit_as_default_home)
            textSize = 13.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        textCol.addView(TextView(context).apply {
            text = this@LauncherActivity.getString(R.string.ws_keep_home_gestures_widgets_synced)
            textSize = 11.5f
            setTextColor(palette.onSurfaceVariant)
        })
        addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        addView(TextView(context).apply {
            text = this@LauncherActivity.getString(R.string.ws_later)
            textSize = 12.5f
            minHeight = dp(48)
            minWidth = dp(48)
            gravity = Gravity.CENTER
            setPadding(dp(10), dp(6), dp(10), dp(6))
            setTextColor(palette.onSurfaceVariant)
            background = OrbitUi.rippleCard(0x00000000, dp(16).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                defaultHomeBannerDismissedForSession = true
                defaultHomeBanner?.visibility = View.GONE
                refreshUpdateBanner()
            }
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(4)
        })
        addView(TextView(context).apply {
            text = this@LauncherActivity.getString(R.string.ws_set)
            textSize = 12.5f
            minHeight = dp(48)
            minWidth = dp(48)
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(14), dp(6), dp(14), dp(6))
            setTextColor(palette.onPrimaryContainer)
            background = OrbitUi.rippleCard(palette.primaryContainer, dp(18).toFloat(), palette)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.CONFIRM)
                val roleIntent = SettingsSystemHelper.createDefaultHomeRoleIntent(this@LauncherActivity)
                if (roleIntent != null) {
                    runCatching { defaultHomeRoleLauncher.launch(roleIntent) }.onFailure {
                        runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
                    }
                } else {
                    runCatching { startActivity(Intent(Settings.ACTION_HOME_SETTINGS)) }
                }
            }
        })
    }

    private fun scheduleDeferredHomeGestureExclusion(delayMs: Long = HOME_SETTLE_DELAY_MS) {
        if (!::rootFrame.isInitialized) return
        pendingGestureExclusionRunnable?.let { rootFrame.removeCallbacks(it) }
        val runnable = Runnable {
            pendingGestureExclusionRunnable = null
            if (!isFinishing && !isDestroyed) updateHomeGestureExclusion()
        }
        pendingGestureExclusionRunnable = runnable
        rootFrame.postDelayed(runnable, delayMs)
    }

    private fun cancelPendingHomeSettleCallbacks() {
        if (!::rootFrame.isInitialized) return
        pendingGestureExclusionRunnable?.let { rootFrame.removeCallbacks(it) }
        pendingGestureExclusionRunnable = null
    }

    private fun schedulePostFirstFrameActivation() {
        cancelPendingPostFrameActivation()
        if (!::rootFrame.isInitialized) return
        val frameCallback = Choreographer.FrameCallback {
            pendingStartFrameCallback = null
            if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                return@FrameCallback
            }
            val startRunnable = Runnable {
                pendingPostFrameStartRunnable = null
                if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                    return@Runnable
                }
                if (!notifUiActivated) {
                    notifUiActivated = true
                    OrbitNotificationListener.setUiActive(true)
                }
                if (!smartspaceActivated) {
                    smartspaceActivated = true
                    graph.smartspace.onActive()
                }
                if (!widgetHostListening) {
                    widgetHostListening = true
                    graph.widgetHost.acquireListening()
                }
                if (pagerController.isFeedVisibleNow()) {
                    graph.smartspace.audioOutputSource.acquireUiDiscovery("feed")
                }
                lifecycleScope.launch {
                    graph.store.awaitLoaded()
                    val currentPrefs = graph.store.prefs.value
                    if (currentPrefs.onlineFeaturesEnabled && currentPrefs.onlineWeatherEnabled) {
                        graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = false)
                    }
                    graph.appUpdateEngine.checkIfStaleAsync(lifecycleScope)
                    val currentLayout = graph.store.layout.value
                    if (currentLayout.hasPendingRestorableWidgets()) {
                        val pendingSig = buildString {
                            append(SettingsSystemHelper.isDefaultHome(this@LauncherActivity)).append('|')
                            append(graph.catalog.snapshot.value.apps.size).append('|')
                            currentLayout.effectivePages().forEach { p ->
                                p.widgets.forEach { w ->
                                    w.pendingRestoreProviders.forEach { append(it.providerComponent).append(',') }
                                }
                            }
                            currentLayout.pendingPopupWidgets.forEach { append(it.providerComponent).append(',') }
                            currentLayout.pendingFeedWidget?.let { append(it.providerComponent) }
                        }
                        if (pendingSig != lastAutoWidgetRestoreSig) {
                            lastAutoWidgetRestoreSig = pendingSig
                            widgetCoordinator.sweepSilentPendingRestores(alreadyRestoredCount = 0)
                        }
                    } else {
                        lastAutoWidgetRestoreSig = null
                    }
                }
                usageRecents.refreshUsageAccessRecents(lifecycleScope) {
                    stateBinder.rerenderDockAndFlagDrawerDirty()
                }
                smartStackController.evaluate(animate = true, force = true)
            }
            pendingPostFrameStartRunnable = startRunnable
            rootFrame.post(startRunnable)
        }
        pendingStartFrameCallback = frameCallback
        Choreographer.getInstance().postFrameCallback(frameCallback)

        val screenshotRunnable = Runnable {
            pendingScreenshotCheckRunnable = null
            if (!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                if (!graph.screenshotRadarSource.didRecentlyCheckWithNoFresh(2_000L)) {
                    graph.screenshotWatcher.checkLatestIfFresh()
                }
            }
        }
        pendingScreenshotCheckRunnable = screenshotRunnable
        rootFrame.postDelayed(screenshotRunnable, HOME_SETTLE_DELAY_MS)
    }

    private fun cancelPendingPostFrameActivation() {
        pendingStartFrameCallback?.let { Choreographer.getInstance().removeFrameCallback(it) }
        pendingStartFrameCallback = null
        if (::rootFrame.isInitialized) {
            pendingPostFrameStartRunnable?.let { rootFrame.removeCallbacks(it) }
            pendingScreenshotCheckRunnable?.let { rootFrame.removeCallbacks(it) }
        }
        pendingPostFrameStartRunnable = null
        pendingScreenshotCheckRunnable = null
    }

    private fun updateHomeGestureExclusion() {
        if (::stateBinder.isInitialized) stateBinder.syncSmartspaceTimerHostActive()
        val w = rootFrame.width
        val h = rootFrame.height
        if (w <= 0 || h <= 0) return
        val homeIndex = (if (pagerController.feedPageEnabled) 1 else 0) + graph.store.layout.value.primaryPageIndex()
        val placingPage = pagerController.homePageViews.values.firstOrNull { it.isInWidgetPlacementMode() }
        val inDrag = editBatchController.isDragging()
        val inEdit = editBatchController.hasActiveEditMode()
        val anyOverlay = ::overlayCoordinator.isInitialized && overlayCoordinator.hasAnyOpen()
        val rects: List<Rect> = if (placingPage != null && !anyOverlay) {
            val band = placingPage.placementVerticalBandInWindow()
            val bandH = dp(196).coerceAtMost(h)
            val bandTop = (band?.first ?: ((h * 0.45f) - bandH * 0.5f).roundToInt())
                .coerceIn(0, (h - bandH).coerceAtLeast(0))
            val bandBottom = (bandTop + bandH).coerceAtMost(h)
            val edgeW = dp(48).coerceAtMost(w / 3)
            listOf(
                Rect(0, bandTop, edgeW, bandBottom),
                Rect((w - edgeW).coerceAtLeast(0), bandTop, w, bandBottom)
            )
        } else {
            val suppressEdges = (inDrag || inEdit || (pagerController.currentHomePageCount == 1 && pager.currentItem == homeIndex)) &&
                !anyOverlay
            if (suppressEdges) {
                val bandHeight = dp(200).coerceAtMost(h)
                val centerRatio = if (inEdit) 0.50f else 0.58f
                val bandTop = ((h * centerRatio) - bandHeight * 0.5f).roundToInt().coerceIn(0, (h - bandHeight).coerceAtLeast(0))
                val bandBottom = (bandTop + bandHeight).coerceAtMost(h)
                val edgeW = dp(48).coerceAtMost(w / 3)
                val rightEdgeRect = Rect((w - edgeW).coerceAtLeast(0), bandTop, w, bandBottom)
                if (inDrag || inEdit) listOf(Rect(0, bandTop, edgeW, bandBottom), rightEdgeRect)
                else listOf(rightEdgeRect)
            } else {
                emptyList()
            }
        }
        if (rects == lastExclusionRects) return
        lastExclusionRects = rects
        ViewCompat.setSystemGestureExclusionRects(rootFrame, rects)
    }

    private fun openDrawerSheet(velocityY: Float = 0f, focusSearch: Boolean = false) {
        stateBinder.flushDrawerDataIfNeeded(force = false)
        drawerSheet.open(velocityY = velocityY, focusSearch = focusSearch)
    }

    private fun cycleFocusMode() {
        val next = HomeGestureResolver.nextFocusMode(graph.store.prefs.value.focusMode)
        graph.store.updatePrefs { it.copy(focusMode = next) }
        Toast.makeText(this, "Focus: ${FocusModeFilter.label(next)}", Toast.LENGTH_SHORT).show()
    }

    private fun openFolderOverlay(folder: WorkspaceItem.Folder, sourceView: View) {
        val anchorRect = Rect().apply { sourceView.getGlobalVisibleRect(this) }
        val smartRes = folder.smartMode?.let(::resolveSmartFolder)
        folderOverlay.open(
            folder = folder,
            layout = graph.store.layout.value,
            catalog = graph.catalog,
            iconPipeline = graph.iconPipeline,
            prefs = graph.store.prefs.value,
            badges = OrbitNotificationListener.snapshot.value.badgeCounts,
            anchorRect = anchorRect.takeUnless { it.isEmpty },
            overrideEntries = smartRes?.apps,
            smartSubtitle = smartRes?.subtitle,
            smartEmptyText = smartRes?.emptyLabel
        )
    }

    private fun resolveSmartFolder(mode: SmartFolderMode): SmartFolderResolution {
        val prefs = graph.store.prefs.value
        return SmartFolderEngine.resolve(
            mode = mode,
            allApps = graph.catalog.snapshot.value.apps,
            hiddenApps = prefs.hiddenApps,
            notificationSnapshot = OrbitNotificationListener.snapshot.value,
            launchCounts = graph.store.launchCounts.value,
            recentLaunches = graph.store.recentLaunches.value,
            routineStats = graph.store.routineStats.value,
            audioConnected = graph.smartspace.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected(),
            activeMediaPackage = graph.smartspace.mediaSource.media.value?.packageName
        )
    }

    private fun openSmartspaceNotificationExpansion(packageName: String, anchorRectInWindow: Rect) {
        if (!::smartspaceNotifOverlay.isInitialized || packageName.isBlank()) return
        if (anchoredQuickPopup.isOpen) anchoredQuickPopup.dismissImmediate()
        val rootLoc = IntArray(2)
        rootFrame.getLocationInWindow(rootLoc)
        val localRect = Rect(anchorRectInWindow).apply { offset(-rootLoc[0], -rootLoc[1]) }
        val entry = graph.catalog.snapshot.value.firstAppByPackage[packageName]
        val iconSizePx = dp(32)
        val iconBmp = entry?.let {
            graph.iconPipeline.getCached(it, iconSizePx) ?: run {
                graph.iconPipeline.prewarm(listOf(it), iconSizePx)
                null
            }
        }
        smartspaceNotifOverlay.show(
            packageName = packageName,
            anchorRect = localRect,
            snapshot = OrbitNotificationListener.snapshot.value,
            appIconBitmap = iconBmp
        )
        updateHomeGestureExclusion()
    }

    private fun requestTimerNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        if (promptedTimerNotificationPermission) return
        promptedTimerNotificationPermission = true
        timerNotifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun wireCockpit() {
        dockView.smartFolderResolver = ::resolveSmartFolder
        feedPane.attachWidgetHost(graph.widgetHost, graph.widgetManager)
        popupWidgetOverlay.attach(graph.widgetHost, graph.widgetManager)
        drawerSheet.attach(graph.iconPipeline)
        drawerSheet.attachSearch(
            engine = graph.commandPaletteEngine,
            appLauncher = graph.appLauncher,
            quickCaptureStore = graph.quickCapture,
            appCatalog = graph.catalog
        )
        paletteOverlay.attach(
            graph.commandPaletteEngine,
            graph.appLauncher,
            graph.iconPipeline,
            graph.quickCapture,
            graph.catalog,
            graph.clipboardVault
        )
        overlayCoordinator.wireLifecycleCallbacks()
        wireOverlayCallbacks()
        wireFeedCallbacks()
        wireSharedSearchActions()
        wireDrawerAndFolderCallbacks()
        dockCoordinator.wireCallbacks()
        pagerController.wirePageIndicatorScrubbing()
        pagerController.registerPageChangeCallback()
    }

    private fun wireOverlayCallbacks() {
        pageManagerOverlay.onSelectPage = { idx ->
            val homeStart = if (pagerController.feedPageEnabled) 1 else 0
            val safe = idx.coerceIn(0, (pagerController.currentHomePageCount - 1).coerceAtLeast(0))
            pager.setCurrentItem(homeStart + safe, true)
        }
        pageManagerOverlay.onReorderPage = { from, to ->
            editBatchController.updateLayoutWithEditUndo { it.reorderHomePages(from, to) }
        }
        pageManagerOverlay.onSetPrimaryPage = { pageId ->
            val idx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == pageId }
            if (idx >= 0) editBatchController.updateLayoutWithEditUndo { it.setPrimaryHomePage(idx) }
        }
        pageManagerOverlay.onAddPage = {
            val newPageId = "page_${UUID.randomUUID()}"
            graph.store.protectEmptyPage(newPageId, "edit_mode")
            editBatchController.updateLayoutWithEditUndo { it.addHomePage(newPageId) }
        }
        pageManagerOverlay.onDeletePage = { pageIdx -> editBatchController.deleteHomePageSafely(pageIdx) }

        tapToMoveOverlay.onSelectSlot = { targetPageIdx, targetSlot ->
            editBatchController.commitTapToMoveToSlot(targetPageIdx, targetSlot)
        }
        tapToMoveOverlay.onSelectDock = { editBatchController.commitTapToMoveToDock() }
        tapToMoveOverlay.onSwitchPage = { targetIdx, createNew ->
            editBatchController.switchTapToMovePage(targetIdx, createNew)
        }
        tapToMoveOverlay.onCancel = {
            editBatchController.clearTapToMoveState()
            updateHomeGestureExclusion()
        }

        mindfulPauseOverlay.onProceedLaunch = { entry, anchor, graceMinutes ->
            if (graceMinutes > 0) {
                graph.mindfulTimer.startSession(entry.key.packageName, entry.label, graceMinutes)
            } else {
                graph.mindfulTimer.grantOneTimePass(entry.key.packageName, alreadyInForeground = false)
            }
            graph.appLauncher.launch(entry, anchor)
        }
        mindfulPauseOverlay.onIgnoreToday = { entry, anchor ->
            graph.compulsiveCheckDetector.ignoreForToday(entry.key.packageName)
            Toast.makeText(this, "${entry.label} ignored for today", Toast.LENGTH_SHORT).show()
            graph.appLauncher.launch(entry, anchor)
        }
        mindfulPauseOverlay.onNeverAutoPause = { entry, anchor ->
            val pkg = entry.key.packageName
            graph.compulsiveCheckDetector.clearForPackage(pkg)
            graph.store.updatePrefs { p ->
                p.copy(autoMindfulExemptPackages = p.autoMindfulExemptPackages + pkg)
            }
            Toast.makeText(this, "${entry.label} won't auto-pause", Toast.LENGTH_SHORT).show()
            graph.appLauncher.launch(entry, anchor)
        }

        popupWidgetOverlay.onChangeWidget = { storageKey ->
            val entry = AppKey.parse(storageKey)?.let { graph.catalog.find(it) }
            if (entry != null) {
                widgetCoordinator.beginPickWidget(
                    target = WidgetTarget.POPUP_APP,
                    filterPackage = entry.key.packageName,
                    popupApp = entry
                )
            }
        }

        smartspaceNotifOverlay.isPackageInDigest = { pkg -> pkg in graph.store.prefs.value.digestOnlyPackages }
        smartspaceNotifOverlay.onToggleDigestPackage = { pkg, appLabel, inDigest ->
            graph.store.updatePrefs { p ->
                p.copy(digestOnlyPackages = if (inDigest) p.digestOnlyPackages + pkg else p.digestOnlyPackages - pkg)
            }
            val label = appLabel.ifBlank { "App" }
            Toast.makeText(
                this,
                if (inDigest) "$label moved to Feed Quiet Digest" else "$label restored to Smartspace",
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    private fun wireFeedCallbacks() {
        feedPane.onMediaToggle = { graph.smartspace.mediaSource.playPause() }
        feedPane.onMediaNext = { graph.smartspace.mediaSource.next() }
        feedPane.onMediaOpen = { graph.smartspace.mediaSource.openActiveSession() }
        feedPane.onOpenAudioOutput = { workspaceActions.openAudioSheet() }
        feedPane.onRefreshAudioOutput = { graph.smartspace.audioOutputSource.refresh() }
        feedPane.onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) }
        feedPane.onSelectFocusMode = { mode -> graph.store.updatePrefs { it.copy(focusMode = mode) } }
        feedPane.onStartQuickTimer = { durationMs, isPomodoro ->
            requestTimerNotificationPermissionIfNeeded()
            if (isPomodoro) graph.focusTimer.startPomodoro(focusMs = durationMs)
            else graph.focusTimer.startCountdown(durationMs = durationMs)
        }
        feedPane.onToggleTimerPause = { graph.focusTimer.togglePause() }
        feedPane.onExtendTimer = { graph.focusTimer.extendBy() }
        feedPane.onStopTimer = { graph.focusTimer.stop() }
        feedPane.onNextTimerPhase = { graph.focusTimer.startNextPomodoroPhase() }
        feedPane.onOpenParkedCarDetails = { smartspaceActionSheets.showParkedCarSheet() }
        feedPane.onParkedCarQuickMeter = { mins ->
            graph.parkedCarController.startMeterTimer(mins)
            Toast.makeText(this, "Parking meter set for ${mins}m", Toast.LENGTH_SHORT).show()
        }
        feedPane.onParkedCarClear = { graph.parkedCarController.clearParkedSession() }
        feedPane.parkedPhotoLoader = { fileName -> graph.parkedCarController.loadPhotoBitmap(fileName, maxPx = 400) }
        feedPane.onDepartureNavigate = { address ->
            if (!ClipboardIntentResolver.launchAddressNavigation(this, address)) {
                Toast.makeText(this, R.string.ws_no_maps_app_available, Toast.LENGTH_SHORT).show()
            }
        }
        feedPane.onDepartureOpenEvent = { eventId -> smartspaceActionSheets.openCalendarEventById(eventId) }
        feedPane.onDepartureDismiss = { triggerId -> graph.smartspace.dismissDepartureCard(triggerId) }
        feedPane.onSectionOrderChanged = { order ->
            graph.store.updatePrefs {
                it.copy(feedSectionOrder = com.orbit.launcher.core.FeedSectionId.normalize(order))
            }
        }
        feedPane.onAddQuickNote = { text, isTask, attachmentPaths, isPrivate ->
            graph.store.addQuickNote(text, isTask, attachmentPaths, isPrivate = isPrivate)
        }
        feedPane.onUpdateQuickNote = { id, text, isTask, attachmentPaths, isPrivate ->
            graph.store.updateQuickNote(id, text, isTask, attachmentPaths, isPrivate = isPrivate)
        }
        feedPane.onPickNoteImages = { remainingSlots, onPicked ->
            pendingNoteImagePickSlots = remainingSlots.coerceIn(1, NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE)
            pendingNoteImagePickCallback = onPicked
            lifecycleScope.launch(Dispatchers.IO) {
                val activeFiles = graph.store.notes.value.flatMapTo(HashSet()) { it.attachmentPaths }
                NoteAttachmentStore.pruneStaleOrphans(this@LauncherActivity, activeFiles)
            }
            runCatching {
                pickNoteImagesLauncher.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                )
            }.onFailure {
                pendingNoteImagePickCallback = null
                Toast.makeText(this, R.string.ws_unable_to_open_photo_picker, Toast.LENGTH_SHORT).show()
            }
        }
        feedPane.onAttachLatestScreenshot = { onPicked ->
            lifecycleScope.launch {
                val imported = withContext(Dispatchers.IO) {
                    val uri = NoteAttachmentStore.findLatestScreenshotUri(this@LauncherActivity)
                        ?: return@withContext null
                    NoteAttachmentStore.importUris(this@LauncherActivity, listOf(uri), maxCount = 1).firstOrNull()
                }
                onPicked(imported)
            }
        }
        feedPane.onToggleNoteDone = { id -> graph.store.toggleNoteDone(id) }
        feedPane.onToggleNotePinned = { id -> graph.store.toggleNotePinned(id) }
        feedPane.onMakeNotesPrivate = { ids -> graph.store.setNotesPrivate(ids, isPrivate = true) }
        feedPane.onOpenPrivateVault = { mindfulLaunchGate.openPrivateVaultWithGate() }
        feedPane.onDeleteNote = { id -> graph.store.deleteNote(id) }
        feedPane.onRemoveDigestPackage = { pkg ->
            graph.store.updatePrefs { p -> p.copy(digestOnlyPackages = p.digestOnlyPackages - pkg) }
        }
        feedPane.onPickFeedWidget = { widgetCoordinator.restorePendingFeedWidget() }
        feedPane.onRemoveFeedWidget = {
            val oldId = graph.store.layout.value.feedWidgetId
            if (oldId > 0) runCatching { graph.widgetHost.deleteAppWidgetId(oldId) }
            graph.store.updateLayout { it.copy(feedWidgetId = 0, pendingFeedWidget = null) }
        }
    }

    private fun wireSharedSearchActions() {
        val sharedSearchActions = SearchCommandActions(
            onOpenAudioOutput = { workspaceActions.openAudioSheet() },
            onSelectFocusMode = { mode ->
                graph.store.updatePrefs { it.copy(focusMode = mode) }
                Toast.makeText(this, "Focus: ${FocusModeFilter.label(mode)}", Toast.LENGTH_SHORT).show()
            },
            onCycleFocusMode = ::cycleFocusMode,
            onToggleEditMode = { editBatchController.toggleCurrentHomeEditMode() },
            onJumpToPage = { pageIdx ->
                val homeStart = if (pagerController.feedPageEnabled) 1 else 0
                val safe = pageIdx.coerceIn(0, (pagerController.currentHomePageCount - 1).coerceAtLeast(0))
                pager.setCurrentItem(homeStart + safe, true)
            },
            onOpenFeed = { pagerController.openFeedPage() },
            onOpenDrawer = { openDrawerSheet() },
            onOpenPrivateVault = { mindfulLaunchGate.openPrivateVaultWithGate() },
            onManageSnippets = { SnippetManagerSheet.show(this, OrbitTheme.resolve(this), graph.store) },
            onPinShortcut = { shortcutInfo -> workspaceActions.pinShortcutToHome(shortcutInfo) },
            onLaunchApp = { entry, anchor -> mindfulLaunchGate.launchAppWithMindfulCheck(entry, anchor) },
            onExecuteTimerCommand = { cmd ->
                if (cmd is TimerSlashCommand.StartCountdown ||
                    cmd is TimerSlashCommand.StartPomodoro ||
                    cmd is TimerSlashCommand.StartBreak
                ) requestTimerNotificationPermissionIfNeeded()
                graph.focusTimer.execute(cmd)
            },
            onManageBangs = {
                com.orbit.launcher.search.BangManagerSheet.show(this, OrbitTheme.resolve(this), graph.store)
            },
            onToggleSetting = { item, checked ->
                item.quickToggle?.let { qt ->
                    graph.store.updatePrefs { qt.write(it, checked) }
                }
            }
        )
        paletteOverlay.setCommandActions(sharedSearchActions)
        paletteOverlay.onSaveClipToNote = { text -> graph.store.addQuickNote(text, isTask = false) }
        drawerSheet.setCommandActions(sharedSearchActions)
    }

    private fun handleAppSwipeUp(entry: AppEntry, source: View, fallbackOpenDrawer: Boolean = true) {
        val layout = graph.store.layout.value
        val key = entry.key.storageKey
        val live = layout.popupWidgets[key]
        if (live != null) {
            val rect = Rect()
            val hasRect = source.getGlobalVisibleRect(rect)
            if (popupWidgetOverlay.open(entry.label, live, if (hasRect) rect else null)) {
                return
            }
            if (live.appWidgetId > 0) {
                runCatching { graph.widgetHost.deleteAppWidgetId(live.appWidgetId) }
            }
            graph.store.updateLayout { cur ->
                cur.copy(popupWidgets = cur.popupWidgets - key)
            }
            widgetCoordinator.restorePendingPopupWidget(
                entry = entry,
                spec = BackupPopupWidgetSpec(
                    appStorageKey = key,
                    providerComponent = live.providerComponent,
                    label = "",
                    heightDp = live.heightDp
                ),
                anchorView = source
            )
            return
        }
        val pending = layout.pendingPopupWidgetFor(key)
        if (pending != null) {
            widgetCoordinator.restorePendingPopupWidget(entry, pending, source)
            return
        }
        if (fallbackOpenDrawer) {
            openDrawerSheet()
        }
    }

    private fun wireDrawerAndFolderCallbacks() {
        val launchApp: (AppEntry, View) -> Unit = { entry, view ->
            mindfulLaunchGate.launchAppWithMindfulCheck(entry, view)
        }
        drawerSheet.onAppClick = { entry, v ->
            drawerSheet.close()
            launchApp(entry, v)
        }
        drawerSheet.onAppSwipeUp = { entry, view ->
            if (graph.store.layout.value.hasPopupWidgetOrPending(entry.key.storageKey)) {
                drawerSheet.close()
                handleAppSwipeUp(entry, view, fallbackOpenDrawer = false)
            }
        }
        drawerSheet.onAppLongPress = { entry, _ -> workspaceActions.showAppActionMenu(entry) }
        drawerSheet.onBeginDrawerDrag = { entry, tile, rawX, rawY, ox, oy ->
            val started = editBatchController.dragController?.beginDrawerDrag(
                appKey = entry.key,
                currentPageIndex = pagerController.currentHomePageIndex(),
                tile = tile,
                touchWindowX = rawX,
                touchWindowY = rawY,
                tileOffsetX = ox,
                tileOffsetY = oy
            ) ?: false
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

        folderOverlay.onAppClick = launchApp
        folderOverlay.onAppSwipeUp = { entry, view ->
            handleAppSwipeUp(entry, view, fallbackOpenDrawer = false)
        }
        folderOverlay.onAppInfo = { app -> graph.appLauncher.openAppInfo(app) }
        folderOverlay.onAddAppsToFolder = { folder -> workspaceActions.showAddAppsToFolderSheet(folder) }
        folderOverlay.onUngroupFolder = { folder -> workspaceActions.ungroupFolderById(folder.id) }
        folderOverlay.onToggleCoverMode = { folder ->
            editBatchController.updateLayoutWithEditUndo { cur -> cur.toggleFolderCoverMode(folder.id) }
        }
        folderOverlay.onBeginFolderDrag = { folderId, entry, tile, rawX, rawY, ox, oy ->
            editBatchController.dragController?.beginFolderDrag(
                folderId, entry.key, pagerController.currentHomePageIndex(), tile, rawX, rawY, ox, oy
            ) ?: false
        }
        folderOverlay.onMoveOutOfFolder = { folderId, app ->
            val prefs = graph.store.prefs.value
            editBatchController.updateLayoutWithEditUndo { cur ->
                val cols = prefs.gridColumns.coerceIn(3, 6)
                val primaryIdx = cur.primaryPageIndex()
                val updatedPages = cur.effectivePages().mapIndexed { idx, p ->
                    val rows = p.gridRows(idx == primaryIdx, prefs.gridRows)
                    p.removeAppFromFolder(
                        folderId = folderId,
                        key = app.key,
                        moveToHome = true,
                        newItemId = "home_${UUID.randomUUID()}",
                        capacity = cols * rows,
                        blockedSlots = p.allBlockedWidgetSlots(cols, rows),
                        cols = cols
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
            editBatchController.updateLayoutWithEditUndo { cur ->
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
    }

    private fun setupBackNavigation() {
        val coordinator = BackNavigationCoordinator(
            pager = pager,
            mindfulPauseOverlay = mindfulPauseOverlay,
            paletteOverlay = paletteOverlay,
            popupWidgetOverlay = popupWidgetOverlay,
            folderOverlay = folderOverlay,
            drawerSheet = drawerSheet,
            widgetPickerOverlay = widgetPickerOverlay,
            pageManagerOverlay = pageManagerOverlay,
            smartspaceNotifOverlay = smartspaceNotifOverlay,
            anchoredQuickPopup = anchoredQuickPopup,
            tapToMoveOverlay = tapToMoveOverlay,
            feedPageEnabledProvider = { pagerController.feedPageEnabled },
            primaryPageIndexProvider = { graph.store.layout.value.primaryPageIndex() },
            isFeedEditModeProvider = { ::feedPane.isInitialized && feedPane.isEditMode() },
            homePagesProvider = { pagerController.homePageViews.values },
            closeTopMostOverlayAboveDrawer = {
                overlayCoordinator.closeTopMostOverlayAboveDrawer { editBatchController.clearTapToMoveState() }
            },
            closeAllOverlays = {
                overlayCoordinator.closeAllOverlays { editBatchController.clearTapToMoveState() }
            },
            exitAllEditModes = {
                val exitedFeed = ::feedPane.isInitialized && feedPane.isEditMode()
                if (exitedFeed) feedPane.setEditMode(false)
                val exitedHome = editBatchController.exitAllEditModes()
                exitedFeed || exitedHome
            }
        )
        onBackPressedDispatcher.addCallback(this, coordinator.createCallback())
        updateHomeGestureExclusion()
    }

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val HOME_SETTLE_DELAY_MS = 240L
        const val PIXEL_WEATHER_PACKAGE = "com.google.android.apps.weather"
    }
}
