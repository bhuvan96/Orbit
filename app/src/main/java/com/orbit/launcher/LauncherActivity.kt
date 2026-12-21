package com.orbit.launcher

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Outline
import android.graphics.Rect
import android.graphics.Typeface
import android.media.AudioManager
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import android.provider.CalendarContract
import android.provider.Settings
import android.speech.RecognizerIntent
import android.view.Choreographer
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.AppRoutineHistogram
import com.orbit.launcher.core.BlurEngine
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HomeDragMath
import com.orbit.launcher.core.HomeGestureResolver
import com.orbit.launcher.core.HomeGestureSlot
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.InstantPlaceCard
import com.orbit.launcher.core.NoteAttachmentStore
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PlaceCardActionType
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.core.WallpaperDepthEngine
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.edge.ClipboardIntentAction
import com.orbit.launcher.edge.ClipboardIntentResolver
import com.orbit.launcher.edge.QrCodeEncoder
import com.orbit.launcher.keepactive.KeepActiveService
import com.orbit.launcher.mindful.MindfulTimerManager
import com.orbit.launcher.screenshot.FreshScreenshotItem
import com.orbit.launcher.screenshot.ScreenshotActionReceiver
import com.orbit.launcher.screenshot.ScreenshotDeleteActivity
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.search.ClipboardVault
import com.orbit.launcher.search.CommandPaletteOverlay
import com.orbit.launcher.search.GoogleSearchHelper
import com.orbit.launcher.search.SearchCommandActions
import com.orbit.launcher.search.SnippetManagerSheet
import com.orbit.launcher.search.SystemCommands
import com.orbit.launcher.smartspace.GhostContextKind
import com.orbit.launcher.smartspace.InstantPlaceCardEngine
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.ParkedCarPolicy
import com.orbit.launcher.smartspace.PickupCodeItem
import com.orbit.launcher.smartspace.PlacePassStore
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspaceNotificationExpansionOverlay
import com.orbit.launcher.smartspace.TimerSlashCommand
import com.orbit.launcher.smartspace.hasExternalMediaAudioConnected
import com.orbit.launcher.widgets.LauncherWidgetCoordinator
import com.orbit.launcher.widgets.PopupWidgetOverlay
import com.orbit.launcher.widgets.SmartStackContextSignals
import com.orbit.launcher.widgets.SmartStackOverrideTracker
import com.orbit.launcher.widgets.SmartStackWidgetDescriptor
import com.orbit.launcher.widgets.SmartWidgetRole
import com.orbit.launcher.widgets.SmartWidgetStackEngine
import com.orbit.launcher.widgets.WidgetPickerOverlay
import com.orbit.launcher.widgets.WidgetStackView
import com.orbit.launcher.widgets.WidgetTarget
import com.orbit.launcher.workspace.AnchoredQuickPopup
import com.orbit.launcher.workspace.AppDrawerSheet
import com.orbit.launcher.workspace.DockResolver
import com.orbit.launcher.workspace.DockView
import com.orbit.launcher.workspace.SmartFolderEngine
import com.orbit.launcher.workspace.SmartFolderResolution
import androidx.core.content.ContextCompat
import kotlin.math.roundToInt
import com.orbit.launcher.workspace.DragOrigin
import com.orbit.launcher.workspace.DragRootFrameLayout
import com.orbit.launcher.workspace.EditAddPageCardView
import com.orbit.launcher.workspace.FeedPaneView
import com.orbit.launcher.workspace.FolderOverlay
import com.orbit.launcher.workspace.HomeCockpitView
import com.orbit.launcher.workspace.MindfulPauseOverlay
import com.orbit.launcher.workspace.OverlayCoordinator
import com.orbit.launcher.workspace.PageIndicatorView
import com.orbit.launcher.workspace.PageManagerOverlay
import com.orbit.launcher.workspace.PrivateVaultController
import com.orbit.launcher.workspace.RecentLaunchMerger
import com.orbit.launcher.workspace.TapToMoveOverlay
import com.orbit.launcher.workspace.WorkspaceActionsCoordinator
import com.orbit.launcher.workspace.WorkspaceDragController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    private lateinit var anchoredQuickPopup: AnchoredQuickPopup
    private lateinit var smartspaceNotifOverlay: SmartspaceNotificationExpansionOverlay
    private lateinit var tapToMoveOverlay: TapToMoveOverlay
    private lateinit var pageManagerOverlay: PageManagerOverlay
    private lateinit var widgetPickerOverlay: WidgetPickerOverlay
    private lateinit var blurEngine: BlurEngine
    private lateinit var overlayCoordinator: OverlayCoordinator
    private val smartStackOverrides = SmartStackOverrideTracker()
    private val widgetRoleCache = java.util.concurrent.ConcurrentHashMap<Int, Pair<SmartWidgetRole, String>>()
    private var lastSmartStackEvalSignature: String = ""
    private var smartStackEvalJob: Job? = null
    private val smartStackExpiryRunnable = Runnable { evaluateSmartStacks(animate = true, force = true) }
    private var promptedTimerNotificationPermission = false
    private lateinit var wallpaperDepthEngine: WallpaperDepthEngine
    private lateinit var dragController: WorkspaceDragController
    private lateinit var widgetCoordinator: LauncherWidgetCoordinator
    private lateinit var workspaceActions: WorkspaceActionsCoordinator
    private lateinit var itemPopupCoordinator: LauncherItemPopupCoordinator
    private lateinit var gestureDispatcher: HomeGestureDispatcher
    private lateinit var privateVaultController: PrivateVaultController

    private val clipboardVault: ClipboardVault get() = graph.clipboardVault
    private val homePageViews = LinkedHashMap<String, HomeCockpitView>()
    private val editModeUndoStack = EditModeUndoStack()
    private var latestSmartspaceCards: List<SmartspaceCard> = emptyList()
    private var latestRenderPayload: RenderPayload? = null
    private var usageRecentEntries: List<Pair<String, Long>> = emptyList()

    private lateinit var editAddPageCard: EditAddPageCardView
    private var feedPageEnabled: Boolean = true
    private var trailingAddCardActive: Boolean = false
    private var currentPagerPageIds: List<String> = emptyList()
    private var currentHomePageCount: Int = 1
    private val pagerAdapter = OrbitPagerAdapter()
    private var unregisterWallpaperColors: (() -> Unit)? = null

    private var lastTopInset: Int = 0
    private var lastBottomInset: Int = 0
    private var lastAppliedHomeTopInset: Int = -1
    private var lastAppliedHomeBottomInset: Int = -1
    private var lastAppliedHomeReservedBottom: Int = -1
    private var lastAppliedHomeEditBottomReserved: Int = -1
    private var bottomChromeHeight: Int = 0
    private var editBottomChromeHeight: Int = 0
    private var indicatorScrubActive: Boolean = false
    private var lastScrubPageFloat: Float = 0f
    private var iconsPrewarmed: Boolean = false
    private var drawerIconsPrewarmed: Boolean = false
    private var drawerDataDirty: Boolean = true
    private var pageManagerDirty: Boolean = true
    private var feedDataDirty: Boolean = true
    private var lastScreenshotPrefEnabled: Boolean? = null
    private var lastBlurPrefEnabled: Boolean? = null
    private var lastExclusionRects: List<Rect>? = null
    private var activeDragAllowsDock: Boolean = false
    private var pendingTapToMove: PendingTapToMove? = null
    private val transientDragPageIds = HashSet<String>()
    private val transientTapToMovePageIds = HashSet<String>()
    private var pendingGestureExclusionRunnable: Runnable? = null
    private var pendingClipboardRunnable: Runnable? = null
    private val homeResumeFilter = HomeResumeFilter()
    private var pendingStartFrameCallback: Choreographer.FrameCallback? = null
    private var pendingPostFrameStartRunnable: Runnable? = null
    private var pendingScreenshotCheckRunnable: Runnable? = null
    private var notifUiActivated: Boolean = false
    private var smartspaceActivated: Boolean = false
    private var widgetHostListening: Boolean = false

    private val bindWidgetLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) { result ->
        widgetCoordinator.onBindResult(result.resultCode)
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
            Toast.makeText(this, "Pillar photo saved", Toast.LENGTH_SHORT).show()
            if (!isFinishing && !isDestroyed && graph.store.parkedCar.value != null) {
                showParkedCarSheet()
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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        volumeControlStream = AudioManager.STREAM_MUSIC
        WindowCompat.setDecorFitsSystemWindows(window, false)

        graph = (application as OrbitApp).graph
        smartStackOverrides.restore(
            getSharedPreferences(PREF_SMART_STACK_OVERRIDES, MODE_PRIVATE)
                .getString(KEY_SMART_STACK_OVERRIDES, null)
        )

        rootFrame = DragRootFrameLayout(this)
        pager = ViewPager2(this).apply {
            offscreenPageLimit = 2
            overScrollMode = View.OVER_SCROLL_NEVER
            adapter = pagerAdapter
        }
        feedPane = FeedPaneView(this)
        editAddPageCard = EditAddPageCardView(this).apply {
            onAddPageClick = { appendNewHomePageFromEditMode() }
        }
        pageIndicatorView = PageIndicatorView(this)
        dockView = DockView(this)
        editBottomBar = EditModeBottomBar(
            context = this,
            onAddApps = { workspaceActions.showAddAppsToHomeSheet(currentHomePageIndex()) },
            onAddWidgets = {
                widgetCoordinator.beginPickWidget(WidgetTarget.STACK, pageIndex = currentHomePageIndex())
            },
            onManagePages = { openPageManager() },
            onWallpaperAndStyle = {
                exitAllEditModes()
                runCatching { startActivity(Intent(Intent.ACTION_SET_WALLPAPER)) }
            },
            onBatchGroupFolder = { commitBatchGroupSelected() },
            onBatchMove = { startBatchTapToMove() },
            onBatchRemove = { commitBatchRemoveSelected() },
            onBatchClear = { clearAllBatchSelections() }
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
                if (changed) {
                    applyHomeInsetsToAll()
                }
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
            obtainHomePageView = { page, idx -> obtainHomePageView(page, idx) },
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
                dragController.beginNewWidgetDrag(
                    providerInfo = info,
                    previewBitmap = previewBmp,
                    colSpan = colSpan,
                    rowSpan = rowSpan,
                    currentPageIndex = currentHomePageIndex(),
                    touchWindowX = rawX,
                    touchWindowY = rawY
                )
            },
            onWidgetDeletedPermanently = { deletedWidgetId ->
                widgetRoleCache.remove(deletedWidgetId)
                // Destroyed AppWidgetIds cannot be resurrected via Undo; clear Edit Mode history.
                editModeUndoStack.clear()
                refreshUndoButtons()
            },
            onManualCycleStack = { widgetItemId, _ ->
                recordSmartStackManualOverride(widgetItemId)
            },
            onSmartRotateToggled = { widgetItemId, enabled ->
                if (enabled) {
                    smartStackOverrides.clearOverride(widgetItemId)
                    persistSmartStackOverrides()
                    rootFrame.post { evaluateSmartStacks(animate = true, force = true) }
                }
            },
            onStackWidgetAdded = { widgetItemId ->
                recordSmartStackManualOverride(widgetItemId)
            }
        )

        workspaceActions = WorkspaceActionsCoordinator(
            context = this,
            graph = graph,
            uiScope = lifecycleScope,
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

        itemPopupCoordinator = LauncherItemPopupCoordinator(
            context = this,
            graph = graph,
            anchoredQuickPopup = anchoredQuickPopup,
            workspaceActions = workspaceActions,
            widgetCoordinator = widgetCoordinator,
            obtainHomePageView = { page, idx -> obtainHomePageView(page, idx) },
            updateLayoutWithEditUndo = { transform -> updateLayoutWithEditUndo(transform) },
            startTapToMove = { pending -> startTapToMove(pending) }
        )

        privateVaultController = PrivateVaultController(
            activity = this,
            store = graph.store,
            iconPipeline = graph.iconPipeline,
            paletteProvider = { OrbitTheme.resolve(this) },
            appsProvider = { graph.catalog.snapshot.value.apps },
            onLaunchApp = { entry, anchor -> launchAppWithMindfulCheck(entry, anchor) }
        )

        gestureDispatcher = HomeGestureDispatcher(
            context = this,
            prefsProvider = { graph.store.prefs.value },
            onOpenDrawer = { openDrawerSheet() },
            onOpenCommandPalette = { paletteOverlay.open() },
            onToggleEditMode = { toggleCurrentHomeEditMode() },
            onCycleFocusMode = { cycleFocusMode() },
            onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) },
            onOpenAudioOutput = { workspaceActions.openAudioSheet() },
            onOpenPrivateVault = { privateVaultController.requestUnlock() },
            onOpenAppByKey = { key ->
                val entry = graph.catalog.find(key) ?: return@HomeGestureDispatcher false
                launchAppWithMindfulCheck(entry, rootFrame)
                true
            }
        )

        dragController = createDragController()
        rootFrame.addOnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                if (hasActiveEditMode()) {
                    applyEditCarouselMode(true)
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
            onGestureExclusionChanged = { updateHomeGestureExclusion() }
        )
        blurEngine.setAvailabilityListener {
            if (!isFinishing && !isDestroyed) {
                applyPaletteToAll(rerenderHomePages = false)
            }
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
                    val newPageId = "page_${UUID.randomUUID()}"
                    transientDragPageIds += newPageId
                    graph.store.protectEmptyPage(newPageId, "drag")
                    graph.store.updateLayout { it.addHomePage(newPageId) }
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
            updateLayoutWithEditUndo { cur ->
                cur.moveItemToPageSlot(
                    fromPageIndex = srcPageIdx,
                    itemId = itemId,
                    toPageIndex = dstPageIdx,
                    targetSlot = dstSlotIdx,
                    gridColumns = prefs.gridColumns,
                    gridRows = prefs.gridRows,
                    newPageIdProvider = { "page_${UUID.randomUUID()}" }
                ).first
            }
            val resolvedPage = graph.store.layout.value.effectivePages().indexOfFirst { p ->
                p.items.any { it.id == itemId }
            }
            if (resolvedPage >= 0 && resolvedPage != currentHomePageIndex()) {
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
                    DragOrigin.BATCH, DragOrigin.WIDGET, DragOrigin.NEW_WIDGET -> cur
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
    ).apply {
        onDragStateChanged = { dragging, allowsDock ->
            activeDragAllowsDock = dragging && allowsDock
            if (dragging) {
                anchoredQuickPopup.dismissImmediate()
            } else if (transientDragPageIds.isNotEmpty()) {
                val toRelease = transientDragPageIds.toSet()
                transientDragPageIds.clear()
                graph.store.releaseProtectedEmptyPages(toRelease, owner = "drag")
            }
            updateBottomChromeForEditMode()
            updateHomeGestureExclusion()
        }
        onDropRemove = { origin, srcPageIdx, itemId, batchIds, widgetId, folderId, appKey ->
            when (origin) {
                DragOrigin.HOME_PAGE -> {
                    updateLayoutWithEditUndo { cur ->
                        cur.withUpdatedPage(srcPageIdx) { p ->
                            p.copy(items = p.items.filterNot { it.id == itemId })
                        }
                    }
                }
                DragOrigin.DOCK -> {
                    updateLayoutWithEditUndo { cur ->
                        cur.copy(dock = cur.dock.filterNot { it.id == itemId })
                    }
                }
                DragOrigin.FOLDER -> {
                    if (folderId != null && appKey != null) {
                        updateLayoutWithEditUndo { cur ->
                            val updatedPages = cur.effectivePages().map { p ->
                                p.removeAppFromFolder(folderId, appKey, moveToHome = false)
                            }
                            val updatedDock = cur.dock.mapNotNull { item ->
                                if (item is WorkspaceItem.Folder && item.id == folderId) {
                                    val remaining = item.apps.filterNot { it == appKey }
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
                DragOrigin.BATCH -> {
                    if (batchIds.isNotEmpty()) {
                        updateLayoutWithEditUndo { cur ->
                            cur.batchRemoveItems(srcPageIdx, batchIds.toSet())
                        }
                        clearAllBatchSelections()
                    }
                }
                DragOrigin.WIDGET -> {
                    if (widgetId != null) {
                        val page = graph.store.layout.value.effectivePages().getOrNull(srcPageIdx)
                        val prefs = graph.store.prefs.value
                        val rows = page?.gridRows(
                            srcPageIdx == graph.store.layout.value.primaryPageIndex(),
                            prefs.gridRows
                        ) ?: prefs.gridRows
                        val widgetItem = page?.effectiveWidgets(prefs.gridColumns.coerceIn(3, 6), rows)
                            ?.firstOrNull { it.id == widgetId }
                        if (widgetItem != null) {
                            widgetCoordinator.removeWidgetItem(srcPageIdx, widgetItem)
                        }
                    }
                }
                DragOrigin.DRAWER, DragOrigin.NEW_WIDGET -> Unit
            }
        }
        onDropAppInfo = { appKey ->
            graph.catalog.find(appKey)?.let { graph.appLauncher.openAppInfo(it) }
        }
        onDropUninstall = { appKey ->
            graph.catalog.find(appKey)?.let { graph.appLauncher.uninstall(it) }
        }
        onCommitBatchMove = { srcPageIdx, itemIds, dstPageIdx, dstSlotIdx ->
            val prefs = graph.store.prefs.value
            val idSet = itemIds.toSet()
            updateLayoutWithEditUndo { cur ->
                cur.batchMoveItemsToPage(
                    sourcePageIndex = srcPageIdx,
                    itemIds = itemIds,
                    targetPageIndex = dstPageIdx,
                    startSlot = dstSlotIdx,
                    gridColumns = prefs.gridColumns,
                    gridRows = prefs.gridRows,
                    newPageIdProvider = { "page_${UUID.randomUUID()}" }
                ).first
            }
            clearAllBatchSelections()
            val resolvedPage = graph.store.layout.value.effectivePages().indexOfFirst { p ->
                p.items.any { it.id in idSet }
            }
            if (resolvedPage >= 0 && resolvedPage != currentHomePageIndex()) {
                pager.post {
                    val homeStart = if (feedPageEnabled) 1 else 0
                    val safe = resolvedPage.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
                    pager.setCurrentItem(homeStart + safe, true)
                }
            }
        }
        onCommitBatchGroup = { srcPageIdx, itemIds, dstPageIdx, targetItemId ->
            updateLayoutWithEditUndo { cur ->
                val pages = cur.effectivePages()
                val srcPage = pages.getOrNull(srcPageIdx) ?: return@updateLayoutWithEditUndo cur
                val dstPage = pages.getOrNull(dstPageIdx) ?: return@updateLayoutWithEditUndo cur
                val movedKeys = itemIds.mapNotNull { id -> srcPage.items.firstOrNull { it.id == id } }
                    .flatMap {
                        when (it) {
                            is WorkspaceItem.App -> listOf(it.key)
                            is WorkspaceItem.Folder -> it.apps
                            is WorkspaceItem.Shortcut -> emptyList()
                        }
                    }.distinct()
                if (movedKeys.isEmpty()) return@updateLayoutWithEditUndo cur
                val dstIdx = dstPage.items.indexOfFirst { it.id == targetItemId }
                if (dstIdx < 0) return@updateLayoutWithEditUndo cur
                val target = dstPage.items[dstIdx]
                val mergedFolder: WorkspaceItem.Folder = when (target) {
                    is WorkspaceItem.App -> WorkspaceItem.Folder(
                        id = "folder_${UUID.randomUUID()}",
                        title = "Folder",
                        apps = (listOf(target.key) + movedKeys).distinct(),
                        slot = target.slot
                    )
                    is WorkspaceItem.Folder -> target.copy(apps = (target.apps + movedKeys).distinct())
                    is WorkspaceItem.Shortcut -> return@updateLayoutWithEditUndo cur
                }
                val idSet = itemIds.toSet()
                val updatedPages = pages.mapIndexed { idx, p ->
                    when (idx) {
                        srcPageIdx -> {
                            val stripped = p.items.filterNot { it.id in idSet && it !is WorkspaceItem.Shortcut }
                            if (srcPageIdx == dstPageIdx) {
                                stripped.map { if (it.id == targetItemId) mergedFolder else it }
                                    .let { p.copy(items = it) }
                            } else {
                                p.copy(items = stripped)
                            }
                        }
                        dstPageIdx -> p.copy(items = p.items.map { if (it.id == targetItemId) mergedFolder else it })
                        else -> p
                    }
                }
                cur.withPages(updatedPages)
            }
            clearAllBatchSelections()
        }
        onCommitWidgetMove = { srcPageIdx, widgetId, dstPageIdx, dstRow, dstCol ->
            val prefs = graph.store.prefs.value
            updateLayoutWithEditUndo { cur ->
                cur.moveWidgetBetweenPages(
                    fromPageIndex = srcPageIdx,
                    widgetItemId = widgetId,
                    toPageIndex = dstPageIdx,
                    targetCol = dstCol,
                    targetRow = dstRow,
                    gridColumns = prefs.gridColumns,
                    gridRows = prefs.gridRows,
                    newPageIdProvider = { "page_${UUID.randomUUID()}" }
                ).first
            }
            val resolvedPage = graph.store.layout.value.effectivePages().indexOfFirst { p ->
                p.widgets.any { it.id == widgetId }
            }
            if (resolvedPage >= 0 && resolvedPage != currentHomePageIndex()) {
                pager.post {
                    val homeStart = if (feedPageEnabled) 1 else 0
                    val safe = resolvedPage.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
                    pager.setCurrentItem(homeStart + safe, true)
                }
            }
        }
        onCommitWidgetStack = { srcPageIdx, srcWidgetId, dstPageIdx, dstWidgetId ->
            val prefs = graph.store.prefs.value
            updateLayoutWithEditUndo { cur ->
                cur.stackWidgets(
                    sourcePageIndex = srcPageIdx,
                    sourceWidgetItemId = srcWidgetId,
                    targetPageIndex = dstPageIdx,
                    targetWidgetItemId = dstWidgetId,
                    gridColumns = prefs.gridColumns,
                    gridRows = prefs.gridRows
                )
            }
            recordSmartStackManualOverride(dstWidgetId)
            Toast.makeText(
                this@LauncherActivity,
                "Stacked widgets • swipe up or down to flip",
                Toast.LENGTH_SHORT
            ).show()
        }
        onCommitNewWidgetDrop = { info, targetPageIdx, targetRow, targetCol, colSpan, rowSpan, stackTargetId ->
            widgetCoordinator.bindNewWidgetAtPosition(
                info = info,
                targetPageIndex = targetPageIdx,
                targetRow = targetRow,
                targetCol = targetCol,
                colSpan = colSpan,
                rowSpan = rowSpan,
                stackTargetWidgetId = stackTargetId
            )
        }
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
            if (::dragController.isInitialized) dragController.applyTopInset(bars.top)
            applyHomeInsetsToAll()
            insets
        }
    }

    private fun computeEditBottomReservedPx(): Int =
        maxOf(editBottomChromeHeight, lastBottomInset + dp(138)) + dp(14)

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
        homePageViews.values.forEach {
            it.applySystemInsets(lastTopInset, reservedBottom, lastBottomInset, editBottomReserved)
        }
        if (::editAddPageCard.isInitialized) {
            editAddPageCard.applyCardInsets(lastTopInset, reservedBottom, lastBottomInset, editBottomReserved)
        }
    }

    override fun onPause() {
        cancelPendingHomeSettleCallbacks()
        blurEngine.clear()
        if (::wallpaperDepthEngine.isInitialized) wallpaperDepthEngine.clearZoom()
        PlatformCapabilities.clearRefreshRateHint(pager)
        graph.edgeFlickController.setOrbitHomeVisible(false)
        super.onPause()
    }

    override fun onResume() {
        super.onResume()
        graph.edgeFlickController.setOrbitHomeVisible(true)
        handleMindfulNotificationIntent(intent)
        val primaryIdx = graph.store.layout.value.primaryPageIndex()
        val primaryPage = currentPagerPageIds.getOrNull(primaryIdx)?.let { homePageViews[it] }
            ?: homePageViews.values.firstOrNull()
        primaryPage?.smartspaceView?.refreshDateHeader()
        if (::overlayCoordinator.isInitialized) {
            overlayCoordinator.onResumeSync()
        }
        // Defer gesture-exclusion updates past the swipe-up-to-Home / PiP settle window
        // so SystemUI's PiP leash animation isn't perturbed on the first resume frame.
        scheduleDeferredHomeGestureExclusion()
    }

    private fun handleMindfulNotificationIntent(incoming: Intent?) {
        if (incoming?.getBooleanExtra(MindfulTimerManager.EXTRA_CANCEL_MINDFUL_NOTIF, false) == true) {
            incoming.removeExtra(MindfulTimerManager.EXTRA_CANCEL_MINDFUL_NOTIF)
            val pkg = incoming.getStringExtra(MindfulTimerManager.EXTRA_PACKAGE)?.takeIf { it.isNotBlank() }
            graph.mindfulTimer.cancelSession(pkg)
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        pendingClipboardRunnable?.let { rootFrame.removeCallbacks(it) }
        pendingClipboardRunnable = null
        if (hasFocus) {
            val runnable = Runnable {
                pendingClipboardRunnable = null
                if (!isFinishing && !isDestroyed && hasWindowFocus()) {
                    clipboardVault.captureFromClipboard(this)
                }
            }
            pendingClipboardRunnable = runnable
            rootFrame.postDelayed(runnable, HOME_SETTLE_DELAY_MS)
        }
    }

    private fun scheduleDeferredHomeGestureExclusion(delayMs: Long = HOME_SETTLE_DELAY_MS) {
        if (!::rootFrame.isInitialized) return
        pendingGestureExclusionRunnable?.let { rootFrame.removeCallbacks(it) }
        val runnable = Runnable {
            pendingGestureExclusionRunnable = null
            if (!isFinishing && !isDestroyed) {
                updateHomeGestureExclusion()
            }
        }
        pendingGestureExclusionRunnable = runnable
        rootFrame.postDelayed(runnable, delayMs)
    }

    private fun cancelPendingHomeSettleCallbacks() {
        if (!::rootFrame.isInitialized) return
        pendingGestureExclusionRunnable?.let { rootFrame.removeCallbacks(it) }
        pendingGestureExclusionRunnable = null
        pendingClipboardRunnable?.let { rootFrame.removeCallbacks(it) }
        pendingClipboardRunnable = null
    }

    private fun isFeedVisibleNow(): Boolean =
        feedPageEnabled && ::pager.isInitialized && pager.currentItem == 0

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
                    runCatching { graph.widgetHost.startListening() }
                }
                if (isFeedVisibleNow()) {
                    graph.smartspace.audioOutputSource.acquireUiDiscovery("feed")
                }
                // Phase 9: Lazy opt-in weather refresh (no-op if OFF or cache < 45m) & throttled Usage Access MRU
                val currentPrefs = graph.store.prefs.value
                if (currentPrefs.onlineFeaturesEnabled && currentPrefs.onlineWeatherEnabled) {
                    lifecycleScope.launch {
                        graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = false)
                    }
                }
                if (currentPrefs.usageAccessEnabled && UsageAccessSource.hasPermission(this@LauncherActivity)) {
                    lifecycleScope.launch {
                        val recentLaunchesOrder = graph.store.recentLaunches.value
                        val recentEntries = withContext(Dispatchers.IO) {
                            val entries = UsageAccessSource.getRecentForegroundEntries(this@LauncherActivity, limit = 24)
                            val launchRank = HashMap<String, Int>(recentLaunchesOrder.size)
                            recentLaunchesOrder.forEachIndexed { idx, key -> launchRank.putIfAbsent(key, idx) }
                            val byPkg = HashMap<String, AppEntry>()
                            for (app in graph.catalog.snapshot.value.apps) {
                                val pkg = app.key.packageName
                                val existing = byPkg[pkg]
                                if (existing == null) {
                                    byPkg[pkg] = app
                                } else {
                                    val newRank = launchRank[app.key.storageKey] ?: Int.MAX_VALUE
                                    val oldRank = launchRank[existing.key.storageKey] ?: Int.MAX_VALUE
                                    val preferNew = when {
                                        newRank != oldRank -> newRank < oldRank
                                        else -> app.profile == ProfileKind.PERSONAL && existing.profile != ProfileKind.PERSONAL
                                    }
                                    if (preferNew) byPkg[pkg] = app
                                }
                            }
                            entries.mapNotNull { item ->
                                byPkg[item.packageName]?.key?.storageKey?.let { key -> key to item.lastForegroundMs }
                            }
                        }
                        if (!graph.store.prefs.value.usageAccessEnabled) {
                            UsageAccessSource.clearCache()
                            if (usageRecentEntries.isNotEmpty()) {
                                usageRecentEntries = emptyList()
                                latestRenderPayload?.let { payload ->
                                    renderDock(payload, filteredBadgesFor(payload))
                                    drawerDataDirty = true
                                }
                            }
                            return@launch
                        }
                        if (recentEntries != usageRecentEntries) {
                            usageRecentEntries = recentEntries
                            latestRenderPayload?.let { payload ->
                                renderDock(payload, filteredBadgesFor(payload))
                                drawerDataDirty = true
                            }
                        }
                    }
                } else {
                    UsageAccessSource.clearCache()
                    if (usageRecentEntries.isNotEmpty()) {
                        usageRecentEntries = emptyList()
                        latestRenderPayload?.let { payload ->
                            renderDock(payload, filteredBadgesFor(payload))
                            drawerDataDirty = true
                        }
                    }
                }
                evaluateSmartStacks(animate = true, force = true)
            }
            pendingPostFrameStartRunnable = startRunnable
            rootFrame.post(startRunnable)
        }
        pendingStartFrameCallback = frameCallback
        Choreographer.getInstance().postFrameCallback(frameCallback)

        val screenshotRunnable = Runnable {
            pendingScreenshotCheckRunnable = null
            if (!isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) {
                graph.screenshotWatcher.checkLatestIfFresh()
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

    override fun onStart() {
        super.onStart()
        graph.mindfulTimer.setHomeVisible(true)
        graph.focusTimer.setHomeVisible(true)
        syncSmartspaceTimerHostActive()
        if (isFeedVisibleNow()) {
            flushFeedDataIfNeeded()
            feedPane.onFeedVisible()
        }
        // Keep onStart() free of synchronous Binder IPCs so Frame 1 (cached Home icons, dock,
        // Smartspace, widgets) composites immediately after PiP/app transitions, then wake
        // live sources right after the first frame is drawn (still strictly gated by onStop()).
        schedulePostFirstFrameActivation()
    }

    override fun onStop() {
        cancelPendingPostFrameActivation()
        rootFrame.removeCallbacks(smartStackExpiryRunnable)
        smartStackEvalJob?.cancel()
        smartStackEvalJob = null
        homePageViews.values.forEach { it.smartspaceView.setHostActive(false) }
        if (::dragController.isInitialized) dragController.cancelDrag()
        if (::privateVaultController.isInitialized) privateVaultController.lock()
        if (::overlayCoordinator.isInitialized) {
            overlayCoordinator.onStopCleanup {
                pendingTapToMove = null
                releaseTransientTapToMovePages()
            }
        }
        if (hasActiveEditMode() || homePageViews.values.any { it.isInWidgetPlacementMode() }) {
            exitAllEditModes()
        }
        feedPane.onFeedHidden()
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
            runCatching { graph.widgetHost.stopListening() }
        }
        blurEngine.clear()
        if (::wallpaperDepthEngine.isInitialized) wallpaperDepthEngine.clearZoom()
        super.onStop()
    }

    override fun onDestroy() {
        cancelPendingHomeSettleCallbacks()
        cancelPendingPostFrameActivation()
        rootFrame.removeCallbacks(smartStackExpiryRunnable)
        unregisterWallpaperColors?.invoke()
        unregisterWallpaperColors = null
        if (::blurEngine.isInitialized) blurEngine.destroy()
        if (::dragController.isInitialized) dragController.destroy()
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleMindfulNotificationIntent(intent)
        if (Intent.ACTION_MAIN == intent.action) {
            exitAllEditModes()
            closeAllOverlays()
            val primaryIdx = graph.store.layout.value.primaryPageIndex()
            val primaryPage = currentPagerPageIds.getOrNull(primaryIdx)?.let { homePageViews[it] }
                ?: homePageViews.values.firstOrNull()
            primaryPage?.smartspaceView?.resetToTopPriority()
            val homeIndex = (if (feedPageEnabled) 1 else 0) + primaryIdx
            if (pager.currentItem != homeIndex) {
                pager.setCurrentItem(homeIndex, true)
            }
            scheduleDeferredHomeGestureExclusion()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        OrbitTheme.invalidateCache()
        homeResumeFilter.invalidate()
        applyPaletteToAll()
        rootFrame.requestApplyInsets()
        applyHomeInsetsToAll(force = true)
        updateHomeGestureExclusion()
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
        val audioConnected = graph.smartspace.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
        val activeMediaPkg = graph.smartspace.mediaSource.media.value?.packageName
        return SmartFolderEngine.resolve(
            mode = mode,
            allApps = graph.catalog.snapshot.value.apps,
            hiddenApps = prefs.hiddenApps,
            notificationSnapshot = OrbitNotificationListener.snapshot.value,
            launchCounts = graph.store.launchCounts.value,
            recentLaunches = graph.store.recentLaunches.value,
            routineStats = graph.store.routineStats.value,
            audioConnected = audioConnected,
            activeMediaPackage = activeMediaPkg
        )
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
            clipboardVault
        )

        overlayCoordinator.wireLifecycleCallbacks()
        pageManagerOverlay.onSelectPage = { idx ->
            val homeStart = if (feedPageEnabled) 1 else 0
            val safe = idx.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
            pager.setCurrentItem(homeStart + safe, true)
        }
        pageManagerOverlay.onReorderPage = { from, to ->
            updateLayoutWithEditUndo { it.reorderHomePages(from, to) }
        }
        pageManagerOverlay.onSetPrimaryPage = { pageId ->
            val idx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == pageId }
            if (idx >= 0) {
                updateLayoutWithEditUndo { it.setPrimaryHomePage(idx) }
            }
        }
        pageManagerOverlay.onAddPage = {
            val newPageId = "page_${UUID.randomUUID()}"
            graph.store.protectEmptyPage(newPageId, "edit_mode")
            updateLayoutWithEditUndo { it.addHomePage(newPageId) }
        }
        pageManagerOverlay.onDeletePage = { pageIdx ->
            deleteHomePageSafely(pageIdx)
        }

        tapToMoveOverlay.onSelectSlot = { targetPageIdx, targetSlot ->
            commitTapToMoveToSlot(targetPageIdx, targetSlot)
        }
        tapToMoveOverlay.onSelectDock = {
            commitTapToMoveToDock()
        }
        tapToMoveOverlay.onSwitchPage = { targetIdx, createNew ->
            switchTapToMovePage(targetIdx, createNew)
        }
        tapToMoveOverlay.onCancel = {
            pendingTapToMove = null
            releaseTransientTapToMovePages()
            updateBottomChromeForEditMode()
            updateHomeGestureExclusion()
        }

        mindfulPauseOverlay.onProceedLaunch = { entry, anchor, graceMinutes ->
            if (graceMinutes > 0) {
                graph.mindfulTimer.startSession(
                    packageName = entry.key.packageName,
                    appLabel = entry.label,
                    durationMinutes = graceMinutes
                )
            } else {
                graph.mindfulTimer.grantUntimedPass(entry.key.packageName)
                if (graph.store.prefs.value.compulsiveCheckGuardEnabled) {
                    graph.compulsiveCheckDetector.snoozeForOneHour(entry.key.packageName)
                }
            }
            graph.appLauncher.launch(entry, anchor)
        }

        feedPane.onMediaToggle = { graph.smartspace.mediaSource.playPause() }
        feedPane.onMediaNext = { graph.smartspace.mediaSource.next() }
        feedPane.onMediaOpen = { graph.smartspace.mediaSource.openActiveSession() }
        feedPane.onOpenAudioOutput = { workspaceActions.openAudioSheet() }
        feedPane.onRefreshAudioOutput = { graph.smartspace.audioOutputSource.refresh() }
        feedPane.onOpenSettings = { startActivity(Intent(this, SettingsActivity::class.java)) }
        feedPane.onSelectFocusMode = { mode ->
            graph.store.updatePrefs { it.copy(focusMode = mode) }
        }
        feedPane.onStartQuickTimer = { durationMs, isPomodoro ->
            requestTimerNotificationPermissionIfNeeded()
            if (isPomodoro) {
                graph.focusTimer.startPomodoro(focusMs = durationMs)
            } else {
                graph.focusTimer.startCountdown(durationMs = durationMs)
            }
        }
        feedPane.onToggleTimerPause = { graph.focusTimer.togglePause() }
        feedPane.onExtendTimer = { graph.focusTimer.extendBy() }
        feedPane.onStopTimer = { graph.focusTimer.stop() }
        feedPane.onNextTimerPhase = { graph.focusTimer.startNextPomodoroPhase() }
        feedPane.onOpenParkedCarDetails = { showParkedCarSheet() }
        feedPane.onParkedCarQuickMeter = { mins ->
            graph.parkedCarController.startMeterTimer(mins)
            Toast.makeText(this, "Parking meter set for ${mins}m", Toast.LENGTH_SHORT).show()
        }
        feedPane.onParkedCarClear = { graph.parkedCarController.clearParkedSession() }
        feedPane.parkedPhotoLoader = { fileName ->
            graph.parkedCarController.loadPhotoBitmap(fileName, maxPx = 400)
        }
        feedPane.onDepartureNavigate = { address ->
            if (!ClipboardIntentResolver.launchAddressNavigation(this, address)) {
                Toast.makeText(this, "No maps app available", Toast.LENGTH_SHORT).show()
            }
        }
        feedPane.onDepartureOpenEvent = { eventId ->
            openCalendarEventById(eventId)
        }
        feedPane.onDepartureDismiss = { triggerId ->
            graph.smartspace.dismissDepartureCard(triggerId)
        }
        val sharedSearchActions = SearchCommandActions(
            onOpenAudioOutput = { workspaceActions.openAudioSheet() },
            onSelectFocusMode = { mode ->
                graph.store.updatePrefs { it.copy(focusMode = mode) }
                Toast.makeText(this, "Focus: ${FocusModeFilter.label(mode)}", Toast.LENGTH_SHORT).show()
            },
            onCycleFocusMode = { cycleFocusMode() },
            onToggleEditMode = { toggleCurrentHomeEditMode() },
            onJumpToPage = { pageIdx ->
                val homeStart = if (feedPageEnabled) 1 else 0
                val safe = pageIdx.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
                pager.setCurrentItem(homeStart + safe, true)
            },
            onOpenFeed = { openFeedPage() },
            onOpenDrawer = { openDrawerSheet() },
            onOpenPrivateVault = { privateVaultController.requestUnlock() },
            onManageSnippets = {
                SnippetManagerSheet.show(this, OrbitTheme.resolve(this), graph.store)
            },
            onPinShortcut = { shortcutInfo -> workspaceActions.pinShortcutToHome(shortcutInfo) },
            onLaunchApp = { entry, anchor -> launchAppWithMindfulCheck(entry, anchor) },
            onExecuteTimerCommand = { cmd ->
                if (cmd is TimerSlashCommand.StartCountdown ||
                    cmd is TimerSlashCommand.StartPomodoro ||
                    cmd is TimerSlashCommand.StartBreak
                ) {
                    requestTimerNotificationPermissionIfNeeded()
                }
                graph.focusTimer.execute(cmd)
            }
        )
        paletteOverlay.setCommandActions(sharedSearchActions)
        paletteOverlay.onSaveClipToNote = { text ->
            graph.store.addQuickNote(text, isTask = false)
        }
        drawerSheet.setCommandActions(sharedSearchActions)
        smartspaceNotifOverlay.isPackageInDigest = { pkg ->
            pkg in graph.store.prefs.value.digestOnlyPackages
        }
        smartspaceNotifOverlay.onToggleDigestPackage = { pkg, appLabel, inDigest ->
            graph.store.updatePrefs { p ->
                val next = if (inDigest) p.digestOnlyPackages + pkg else p.digestOnlyPackages - pkg
                p.copy(digestOnlyPackages = next)
            }
            val label = appLabel.ifBlank { "App" }
            Toast.makeText(
                this,
                if (inDigest) "$label moved to Feed Quiet Digest" else "$label restored to Smartspace",
                Toast.LENGTH_SHORT
            ).show()
        }

        feedPane.onAddQuickNote = { text, isTask, attachmentPaths ->
            graph.store.addQuickNote(text, isTask, attachmentPaths)
        }
        feedPane.onUpdateQuickNote = { id, text, isTask, attachmentPaths ->
            graph.store.updateQuickNote(id, text, isTask, attachmentPaths)
        }
        feedPane.onPickNoteImages = { remainingSlots, onPicked ->
            val safeSlots = remainingSlots.coerceIn(1, NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE)
            pendingNoteImagePickSlots = safeSlots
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
                Toast.makeText(this, "Unable to open photo picker", Toast.LENGTH_SHORT).show()
            }
        }
        feedPane.onAttachLatestScreenshot = { onPicked ->
            lifecycleScope.launch {
                val imported = withContext(Dispatchers.IO) {
                    val uri = NoteAttachmentStore.findLatestScreenshotUri(this@LauncherActivity)
                        ?: return@withContext null
                    NoteAttachmentStore.importUris(this@LauncherActivity, listOf(uri), maxCount = 1)
                        .firstOrNull()
                }
                onPicked(imported)
            }
        }
        feedPane.onToggleNoteDone = { id -> graph.store.toggleNoteDone(id) }
        feedPane.onToggleNotePinned = { id -> graph.store.toggleNotePinned(id) }
        feedPane.onDeleteNote = { id -> graph.store.deleteNote(id) }
        feedPane.onRemoveDigestPackage = { pkg ->
            graph.store.updatePrefs { p -> p.copy(digestOnlyPackages = p.digestOnlyPackages - pkg) }
        }
        feedPane.onPickFeedWidget = { widgetCoordinator.beginPickWidget(WidgetTarget.FEED) }
        feedPane.onRemoveFeedWidget = {
            val oldId = graph.store.layout.value.feedWidgetId
            if (oldId > 0) runCatching { graph.widgetHost.deleteAppWidgetId(oldId) }
            graph.store.updateLayout { it.copy(feedWidgetId = 0) }
        }

        pageIndicatorView.onPageSelected = { homeIdx ->
            val targetPos = (if (feedPageEnabled) 1 else 0) + homeIdx.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
            pager.setCurrentItem(targetPos, true)
        }
        pageIndicatorView.onScrubStart = {
            if (currentHomePageCount > 1) {
                val rv = pager.getChildAt(0) as? RecyclerView
                rv?.stopScroll()
                val homeStart = if (feedPageEnabled) 1 else 0
                val curHome = EditCarouselSlotMath.clampHomeIndex(pager.currentItem, feedPageEnabled, currentHomePageCount)
                if (pager.currentItem != homeStart + curHome) {
                    pager.setCurrentItem(homeStart + curHome, false)
                }
                lastScrubPageFloat = curHome.toFloat()
                if (pager.isFakeDragging) pager.endFakeDrag()
                indicatorScrubActive = pager.beginFakeDrag()
                PlatformCapabilities.requestHighRefreshRate(pager)
            }
        }
        pageIndicatorView.onScrubProgress = { pageFloat, nearestPage ->
            if (currentHomePageCount > 1) {
                val targetFloat = pageFloat.coerceIn(0f, (currentHomePageCount - 1).toFloat())
                if (indicatorScrubActive && pager.isFakeDragging) {
                    val rv = pager.getChildAt(0) as? RecyclerView
                    val pageSpanPx = (pager.width - (rv?.paddingLeft ?: 0) - (rv?.paddingRight ?: 0)).coerceAtLeast(1)
                    val deltaPages = targetFloat - lastScrubPageFloat
                    if (deltaPages != 0f) {
                        pager.fakeDragBy(-deltaPages * pageSpanPx)
                        lastScrubPageFloat = targetFloat
                    }
                } else {
                    val targetPos = (if (feedPageEnabled) 1 else 0) + nearestPage.coerceIn(0, currentHomePageCount - 1)
                    if (pager.currentItem != targetPos) {
                        pager.setCurrentItem(targetPos, true)
                    }
                }
            }
        }
        pageIndicatorView.onScrubEnd = { targetPage, commitPage ->
            PlatformCapabilities.clearRefreshRateHint(pager)
            if (pager.isFakeDragging) {
                pager.endFakeDrag()
            }
            indicatorScrubActive = false
            if (commitPage && currentHomePageCount > 1) {
                val safeHome = targetPage.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
                val targetPos = (if (feedPageEnabled) 1 else 0) + safeHome
                pager.setCurrentItem(targetPos, true)
                syncEditCardMetadata()
            }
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
                openDrawerSheet()
            }
        }
        val openAppMenu: (AppEntry, WorkspaceItem?, View) -> Unit = { entry, _, _ ->
            workspaceActions.showAppActionMenu(entry)
        }
        val launchVoiceSearch: () -> Unit = {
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

        dockView.onAppClick = launchApp
        dockView.onAppSwipeUp = swipeUpPopup
        dockView.onAppLongPress = openAppMenu
        dockView.onItemLongPressArmed = { item, entry, anchor ->
            showAnchoredItemPopup(item, entry, anchor, isDock = true, pageIndex = currentHomePageIndex())
        }
        dockView.onItemLongPressRelease = {
            anchoredQuickPopup.promoteToInteractive()
        }
        dockView.onBeginDockDrag = { item, tile, rawX, rawY, ox, oy ->
            anchoredQuickPopup.dismissImmediate()
            dragController.beginDockDrag(currentHomePageIndex(), item, tile, rawX, rawY, ox, oy)
        }
        dockView.isExternalDragActive = { ::dragController.isInitialized && dragController.isDragging }
        dockView.onOpenPalette = { initial -> paletteOverlay.open(initial) }
        dockView.onOpenGoogleSearch = { runCatching { GoogleSearchHelper.openGoogleSearchBox(this) } }
        dockView.onOpenVoiceSearch = { runCatching { launchVoiceSearch() } }
        dockView.onOpenGoogleLens = { runCatching { GoogleSearchHelper.openGoogleLens(this) } }
        dockView.onQuickActionClick = { action ->
            runCatching {
                when (action) {
                    DockSearchAction.LENS -> GoogleSearchHelper.openGoogleLens(this)
                    DockSearchAction.VOICE -> launchVoiceSearch()
                    DockSearchAction.SONG_SEARCH -> GoogleSearchHelper.openSongSearch(this)
                    DockSearchAction.TRANSLATE -> GoogleSearchHelper.openTranslate(this)
                    DockSearchAction.FLASHLIGHT -> SystemCommands.execute(this, "flashlight")
                    DockSearchAction.QUICK_NOTE -> paletteOverlay.open("note ")
                }
            }
        }
        dockView.onOpenGemini = { runCatching { GoogleSearchHelper.openGemini(this) } }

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
                val primaryIdx = cur.primaryPageIndex()
                val updatedPages = cur.effectivePages().mapIndexed { idx, p ->
                    val rows = p.gridRows(idx == primaryIdx, prefs.gridRows)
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
                    flushFeedDataIfNeeded()
                    graph.smartspace.audioOutputSource.acquireUiDiscovery("feed")
                    feedPane.onFeedVisible()
                } else {
                    graph.smartspace.audioOutputSource.releaseUiDiscovery("feed")
                    feedPane.onFeedHidden()
                }
                if (position >= homeStart && !indicatorScrubActive) {
                    val indicatorIdx = EditCarouselSlotMath.clampHomeIndex(position, feedPageEnabled, currentHomePageCount)
                    pageIndicatorView.setState(currentHomePageCount, indicatorIdx)
                }
                syncEditCardMetadata()
                syncSmartspaceTimerHostActive()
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
        val isPrimary = index == graph.store.layout.value.primaryPageIndex()
        val existing = homePageViews[page.id]
        if (existing != null) {
            existing.setPrimaryPage(isPrimary)
            return existing
        }

        val view = HomeCockpitView(this, isPrimaryPage = isPrimary)
        view.attachWidgetHost(graph.widgetHost, graph.widgetManager)
        view.smartFolderResolver = ::resolveSmartFolder
        view.applyPalette(OrbitTheme.resolve(this))
        view.smartspaceView.onMediaToggle = { graph.smartspace.mediaSource.playPause() }
        view.smartspaceView.onMediaNext = { graph.smartspace.mediaSource.next() }
        view.smartspaceView.onOpenAudioOutput = { workspaceActions.openAudioSheet() }
        view.smartspaceView.onCancelMindfulTimer = { pkg -> graph.mindfulTimer.cancelSession(pkg) }
        view.smartspaceView.onStopKeepActive = { KeepActiveService.stop(this) }
        view.smartspaceView.onResumeKeepActive = { KeepActiveService.resumeApp(this) }
        view.smartspaceView.onExtendKeepActive = { KeepActiveService.extend10m(this) }
        view.smartspaceView.onExpandAppNotifications = { pkg, anchorRectInWindow ->
            openSmartspaceNotificationExpansion(pkg, anchorRectInWindow)
        }
        view.smartspaceView.onTogglePinnedNoteDone = { id -> graph.store.toggleNoteDone(id) }
        view.smartspaceView.onUnpinNote = { id -> graph.store.toggleNotePinned(id) }
        view.smartspaceView.onOpenWeather = {
            openPixelWeather()
        }
        view.smartspaceView.onRefreshWeather = {
            lifecycleScope.launch {
                val ok = graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = true)
                Toast.makeText(
                    this@LauncherActivity,
                    if (ok) "Weather updated" else "Weather up to date or offline",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        view.smartspaceView.onToggleFocusTimerPause = { graph.focusTimer.togglePause() }
        view.smartspaceView.onExtendFocusTimer = { graph.focusTimer.extendBy() }
        view.smartspaceView.onStopFocusTimer = { graph.focusTimer.stop() }
        view.smartspaceView.onNextFocusTimerPhase = { graph.focusTimer.startNextPomodoroPhase() }
        view.smartspaceView.onParkedCarClick = { showParkedCarSheet() }
        view.smartspaceView.onParkedCarClear = { graph.parkedCarController.clearParkedSession() }
        view.smartspaceView.onClipboardAction = { card -> handleClipboardIntentFromHome(card) }
        view.smartspaceView.onClipboardDismiss = { clipText ->
            graph.smartspace.dismissClipboardAction(clipText)
        }
        view.smartspaceView.onDepartureNavigate = { address ->
            if (!ClipboardIntentResolver.launchAddressNavigation(this, address)) {
                Toast.makeText(this, "No maps app available", Toast.LENGTH_SHORT).show()
            }
        }
        view.smartspaceView.onDepartureDismiss = { triggerId ->
            graph.smartspace.dismissDepartureCard(triggerId)
        }
        view.smartspaceView.onPlacePassClick = { card -> handlePlacePassClick(card) }
        view.smartspaceView.onPlacePassDismiss = { cardId ->
            graph.smartspace.dismissPlaceCard(cardId)
        }
        view.smartspaceView.onPickupCodeClick = { card -> handlePickupCodeClick(card) }
        view.smartspaceView.onPickupCodeDismiss = { key ->
            graph.smartspace.dismissPickupCode(key)
        }
        view.smartspaceView.onScreenshotRadarClick = { card -> showScreenshotRadarSheet(card.item) }
        view.smartspaceView.onScreenshotRadarDismiss = { mediaId ->
            graph.screenshotRadarSource.dismiss(mediaId)
        }
        view.smartspaceView.onGhostActionClick = { card -> handleGhostActionClick(card) }
        view.smartspaceView.onGhostActionDismiss = { id ->
            graph.smartspace.dismissGhostAction(id)
        }
        val currentPrefs = graph.store.prefs.value
        view.setSmartspacePosition(currentPrefs.smartspacePosition)
        if (isPrimary) {
            view.submitSmartspace(latestSmartspaceCards)
        }

        view.onOpenWidgetMenu = { widgetItem ->
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
            widgetCoordinator.showWidgetMenu(pIdx, widgetItem)
        }
        view.onCycleWidgetItem = { widgetItemId, nextIndex ->
            recordSmartStackManualOverride(widgetItemId)
            val prefs = graph.store.prefs.value
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
            graph.store.updateLayout { cur ->
                val isPrim = pIdx == cur.primaryPageIndex()
                cur.withUpdatedPage(pIdx) { p ->
                    val rows = p.gridRows(isPrim, prefs.gridRows)
                    p.cycleWidgetInItem(widgetItemId, nextIndex, prefs.gridColumns.coerceIn(3, 6), rows)
                }
            }
        }
        view.onWidgetPlacementChanged = { placing ->
            pager.isUserInputEnabled = !placing && (!::dragController.isInitialized || !dragController.isDragging)
            val carouselActive = !placing && hasActiveEditMode()
            applyEditCarouselMode(carouselActive)
            if (carouselActive) {
                setupPager(feedPageEnabled, graph.store.layout.value.effectivePages(), jumpToHome = false)
            }
            updateBottomChromeForEditMode()
            updateHomeGestureExclusion()
        }
        view.onCommitWidgetPlacement = { placedWidget, _ ->
            val prefs = graph.store.prefs.value
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
            updateLayoutWithEditUndo { cur ->
                val isPrim = pIdx == cur.primaryPageIndex()
                cur.withUpdatedPage(pIdx) { p ->
                    val cols = prefs.gridColumns.coerceIn(3, 6)
                    val rows = p.gridRows(isPrim, prefs.gridRows)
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
                openDrawerSheet()
            }
        }
        view.onAppLongPress = { entry, _, _ -> workspaceActions.showAppActionMenu(entry) }
        view.onFolderClick = { folder, source -> openFolderOverlay(folder, source) }
        view.onFolderLongPress = { folder, _ -> workspaceActions.showFolderMenu(folder) }
        view.onShortcutClick = { shortcut, source -> graph.appLauncher.launchPinnedShortcut(shortcut, source) }
        view.onShortcutLongPress = { shortcut, _ -> workspaceActions.showShortcutMenu(shortcut) }
        view.onItemLongPressArmed = { item, entry, anchor ->
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
            showAnchoredItemPopup(item, entry, anchor, isDock = false, pageIndex = pIdx)
        }
        view.onItemLongPressRelease = {
            anchoredQuickPopup.promoteToInteractive()
        }
        view.onWidgetLongPressArmed = { widgetItem, wv ->
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
            showAnchoredWidgetPopup(widgetItem, wv, pIdx)
        }
        view.onWidgetLongPressRelease = {
            anchoredQuickPopup.promoteToInteractive()
        }
        view.onBeginExternalDrag = { item, tile, rawX, rawY, offsetX, offsetY ->
            anchoredQuickPopup.dismissImmediate()
            val srcIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (srcIdx >= 0) {
                dragController.beginDrag(srcIdx, item, tile, rawX, rawY, offsetX, offsetY)
            } else {
                false
            }
        }
        view.onBeginLargeFolderDrag = { folder, folderView, rawX, rawY, offsetX, offsetY ->
            anchoredQuickPopup.dismissImmediate()
            val srcIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (srcIdx >= 0) {
                dragController.beginLargeFolderDrag(srcIdx, folder, folderView, rawX, rawY, offsetX, offsetY)
            } else {
                false
            }
        }
        view.onBeginBatchDrag = { itemIds, leadTile, rawX, rawY, offsetX, offsetY ->
            anchoredQuickPopup.dismissImmediate()
            val srcIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (srcIdx >= 0) {
                dragController.beginBatchDrag(srcIdx, itemIds, leadTile, rawX, rawY, offsetX, offsetY)
            } else {
                false
            }
        }
        view.onBeginWidgetDrag = { widgetItem, wv, rawX, rawY, offsetX, offsetY ->
            anchoredQuickPopup.dismissImmediate()
            val srcIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (srcIdx >= 0) {
                dragController.beginWidgetDrag(srcIdx, widgetItem, wv, rawX, rawY, offsetX, offsetY)
            } else {
                false
            }
        }
        view.onBatchSelectionChanged = { selected ->
            editBottomBar.setBatchSelectionCount(selected.size)
        }
        view.isExternalDragActive = { ::dragController.isInitialized && dragController.isDragging }
        view.onMergePreviewChanged = { active ->
            if (::dragController.isInitialized) dragController.setMergeVisualPreview(active)
        }
        view.onUndoClick = { undoLastEdit() }
        view.onRedoClick = { redoLastEdit() }
        view.onManagePagesClick = { openPageManager() }
        view.onExitEditMode = { exitAllEditModes() }
        view.onSetMainPageClick = {
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (pIdx >= 0) {
                updateLayoutWithEditUndo { cur -> cur.setPrimaryHomePage(pIdx) }
                syncEditCardMetadata()
            }
        }
        view.onDeletePageClick = {
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (pIdx >= 0) deleteHomePageSafely(pIdx)
        }
        view.onTapInactiveEditCard = {
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (pIdx >= 0) {
                val homeStart = EditCarouselSlotMath.homeStartIndex(feedPageEnabled)
                pager.setCurrentItem(homeStart + pIdx, true)
            }
        }
        view.onEditModeChanged = { enabled ->
            if (enabled) {
                homePageViews.values.forEach { other ->
                    if (other !== view && !other.isEditMode()) other.setEditMode(true)
                }
                if (homePageViews.values.none { it.isInWidgetPlacementMode() }) {
                    applyEditCarouselMode(true)
                    setupPager(feedPageEnabled, graph.store.layout.value.effectivePages(), jumpToHome = false)
                    syncEditCardMetadata()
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
        view.applySystemInsets(lastTopInset, reservedBottom, lastBottomInset, computeEditBottomReservedPx())
        view.setUndoRedoState(editModeUndoStack.canUndo, editModeUndoStack.canRedo)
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
        val wantTrailingAdd = EditCarouselSlotMath.shouldShowTrailingAddCard(
            inEditMode = hasActiveEditMode(),
            homePageCount = pages.size,
            maxHomePages = OrbitLayout.MAX_HOME_PAGES
        )
        if (showFeed == feedPageEnabled &&
            pageIds == currentPagerPageIds &&
            wantTrailingAdd == trailingAddCardActive &&
            pagerAdapter.itemCount > 0
        ) {
            syncEditCardMetadata()
            return
        }

        val prevItem = pager.currentItem
        val wasFeedEnabled = feedPageEnabled
        val prevPageIds = currentPagerPageIds
        val wasOnFeed = wasFeedEnabled && prevItem == 0
        val prevPageId = if (!wasOnFeed) {
            prevPageIds.getOrNull(prevItem - if (wasFeedEnabled) 1 else 0)
        } else {
            null
        }
        feedPageEnabled = showFeed
        trailingAddCardActive = wantTrailingAdd
        currentPagerPageIds = pageIds
        currentHomePageCount = pages.size

        val activeSet = pageIds.toSet()
        homePageViews.keys.retainAll(activeSet)

        val nextSlots = ArrayList<PagerSlot>(pages.size + 2)
        if (showFeed) nextSlots += PagerSlot(EditCarouselSlotMath.FEED_SLOT_ID, feedPane)
        pages.forEachIndexed { idx, p -> nextSlots += PagerSlot(p.id, obtainHomePageView(p, idx)) }
        if (wantTrailingAdd && ::editAddPageCard.isInitialized) {
            nextSlots += PagerSlot(EditCarouselSlotMath.ADD_PAGE_SLOT_ID, editAddPageCard)
        }

        pagerAdapter.submitPages(nextSlots)

        val homeStart = EditCarouselSlotMath.homeStartIndex(showFeed)
        val primaryIdx = graph.store.layout.value.primaryPageIndex().coerceIn(0, pages.lastIndex.coerceAtLeast(0))
        val targetPos = when {
            jumpToHome -> homeStart + primaryIdx
            wasOnFeed && showFeed -> 0
            else -> {
                val anchoredIdx = prevPageId?.let { id -> pageIds.indexOf(id).takeIf { it >= 0 } }
                val prevHomeIdx = anchoredIdx
                    ?: (prevItem - if (wasFeedEnabled) 1 else 0).coerceIn(0, pages.lastIndex)
                homeStart + prevHomeIdx
            }
        }
        if (pager.currentItem != targetPos) {
            pager.setCurrentItem(targetPos, false)
        }
        pageIndicatorView.setState(pages.size, (targetPos - homeStart).coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
        applyHomeInsetsToAll()
        feedPane.applySystemInsets(lastTopInset, lastBottomInset)
        drawerSheet.applySystemInsets(lastTopInset, lastBottomInset)
        syncEditCardMetadata()
        updateHomeGestureExclusion()
    }

    private fun currentHomePageIndex(): Int {
        val homeStart = if (feedPageEnabled) 1 else 0
        return (pager.currentItem - homeStart).coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
    }

    private fun openDrawerSheet(velocityY: Float = 0f, focusSearch: Boolean = false) {
        flushDrawerDataIfNeeded(force = false)
        drawerSheet.open(velocityY = velocityY, focusSearch = focusSearch)
    }

    private fun flushDrawerDataIfNeeded(force: Boolean) {
        if (!force && !drawerDataDirty) return
        val payload = latestRenderPayload ?: return
        drawerDataDirty = false
        val filteredBadges = filteredBadgesFor(payload)
        val btConnected = graph.smartspace.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
        val audioPkgs = payload.catalog.apps
            .asSequence()
            .filter { it.isAudioApp }
            .mapTo(HashSet()) { it.key.packageName }
        drawerSheet.submitData(
            snapshot = payload.catalog,
            layout = payload.layout,
            prefs = effectivePrefs(payload.prefs),
            launchCounts = payload.counts,
            badgeCounts = filteredBadges,
            recentLaunches = mergedRecentLaunches(payload),
            routineStats = payload.routineStats,
            audioConnected = btConnected,
            audioAppPackages = audioPkgs
        )
    }

    private fun flushFeedDataIfNeeded() {
        if (!feedDataDirty) return
        feedDataDirty = false
        latestRenderPayload?.let { payload ->
            val eff = effectivePrefs(payload.prefs)
            feedPane.updateFocusMode(eff.focusMode)
            feedPane.updateFeedWidget(payload.layout.feedWidgetId)
            feedPane.updateQuietDigest(
                OrbitNotificationListener.snapshot.value.notifications,
                payload.prefs,
                eff.focusMode
            )
        }
        feedPane.updateAgenda(graph.smartspace.calendarSource.events.value)
        feedPane.updateMedia(graph.smartspace.mediaSource.media.value)
        feedPane.updateBluetooth(graph.smartspace.bluetoothSource.devices.value)
        feedPane.updateAudioOutput(graph.smartspace.audioOutputSource.snapshot.value)
        feedPane.updateNotes(graph.store.notes.value)
        feedPane.updateFocusTimer(graph.store.focusTimer.value)
        feedPane.updateParkedCar(graph.store.parkedCar.value)
        feedPane.updateDepartureBrief(
            latestSmartspaceCards.filterIsInstance<SmartspaceCard.DepartureCard>().firstOrNull()?.brief
        )
    }

    private fun scheduleIdleDrawerIconPrewarm(payload: RenderPayload) {
        if (drawerIconsPrewarmed || payload.catalog.apps.isEmpty()) return
        drawerIconsPrewarmed = true
        Looper.myQueue().addIdleHandler {
            val personal = payload.catalog.apps.filter {
                it.key.storageKey !in payload.prefs.hiddenApps && it.profile == ProfileKind.PERSONAL
            }
            val predicted = com.orbit.launcher.core.SmartAppPredictor.predict(
                candidates = personal,
                launchCounts = payload.counts,
                recentLaunches = payload.recentLaunches,
                routineStats = payload.routineStats,
                context = com.orbit.launcher.core.SmartAppPredictor.resolveContext(
                    nowMs = System.currentTimeMillis(),
                    audioConnected = graph.smartspace.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
                ),
                limit = 5
            ).apps
            val firstViewport = personal.take(16)
            if (predicted.isNotEmpty()) {
                graph.iconPipeline.prewarm(predicted, dp(44))
            }
            if (firstViewport.isNotEmpty()) {
                graph.iconPipeline.prewarm(firstViewport, dp(54))
            }
            false
        }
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
                        ),
                        graph.store.routineStats
                    ) { (prefs, layout, catalogSnap), (badgeCounts, counts, recents), routineStats ->
                        RenderPayload(prefs, layout, catalogSnap, badgeCounts, counts, recents, routineStats)
                    }.distinctUntilChanged().collect { payload ->
                        latestRenderPayload = payload
                        if (lastScreenshotPrefEnabled != payload.prefs.screenshotActionsEnabled) {
                            lastScreenshotPrefEnabled = payload.prefs.screenshotActionsEnabled
                            graph.screenshotWatcher.syncRegistration()
                        }
                        val currentPalette = OrbitTheme.resolve(this@LauncherActivity)
                        val renderKey = HomeRenderKey(
                            prefs = payload.prefs,
                            layout = payload.layout,
                            catalog = payload.catalog,
                            badges = payload.badges,
                            counts = payload.counts,
                            recentLaunches = payload.recentLaunches,
                            routineStats = payload.routineStats,
                            palette = currentPalette
                        )
                        val renderAction = homeResumeFilter.classifyRender(
                            next = renderKey,
                            hasHomePages = homePageViews.isNotEmpty()
                        )
                        if (renderAction == HomeRenderAction.SKIP) {
                            return@collect
                        }
                        if (renderAction == HomeRenderAction.DOCK_AND_DRAWER_ONLY) {
                            homeResumeFilter.recordRendered(renderKey)
                            if (payload.prefs.showRecentDockApp) {
                                renderDock(payload, filteredBadgesFor(payload))
                            }
                            drawerDataDirty = true
                            if (drawerSheet.isOpen) {
                                flushDrawerDataIfNeeded(force = true)
                            }
                            return@collect
                        }

                        val effPrefs = effectivePrefs(payload.prefs)
                        val iconStyleChanged = graph.iconPipeline.updateStyle(
                            IconRenderStyle.from(effPrefs, currentPalette)
                        )
                        val blurPrefChanged = lastBlurPrefEnabled != payload.prefs.blurEnabled
                        lastBlurPrefEnabled = payload.prefs.blurEnabled
                        val blurListenerNotified = blurEngine.setEnabled(payload.prefs.blurEnabled)
                        if (::wallpaperDepthEngine.isInitialized) {
                            wallpaperDepthEngine.setParallaxEnabled(payload.prefs.wallpaperParallaxEnabled)
                            wallpaperDepthEngine.setZoomEnabled(payload.prefs.blurEnabled)
                        }
                        if (iconStyleChanged || (blurPrefChanged && !blurListenerNotified)) {
                            overlayCoordinator.applyThemeAndPalette(currentPalette, effPrefs)
                            if (iconStyleChanged) {
                                dockView.applyPalette(currentPalette)
                            }
                        }
                        val pages = payload.layout.effectivePages()
                        currentHomePageCount = pages.size
                        setupPager(payload.prefs.showFeedPage, pages, jumpToHome = false)

                        val filteredBadges = filteredBadgesFor(payload)
                        val primaryIdx = payload.layout.primaryPageIndex()
                        renderDock(payload, filteredBadges)
                        pages.forEachIndexed { idx, page ->
                            val pageView = obtainHomePageView(page, idx)
                            pageView.setPrimaryPage(idx == primaryIdx)
                            if (idx == primaryIdx) {
                                pageView.submitSmartspace(latestSmartspaceCards)
                            }
                            pageView.renderPage(
                                page = page,
                                layout = payload.layout,
                                catalog = graph.catalog,
                                iconPipeline = graph.iconPipeline,
                                prefs = effPrefs,
                                badges = filteredBadges
                            )
                        }
                        homeResumeFilter.recordRendered(renderKey)
                        pageIndicatorView.setState(pages.size, currentHomePageIndex())
                        updateBottomChromeForEditMode()
                        if (pageManagerOverlay.isOpen) {
                            pageManagerDirty = false
                            pageManagerOverlay.refresh(payload.layout, currentHomePageIndex())
                        } else {
                            pageManagerDirty = true
                        }
                        if (pendingGestureExclusionRunnable == null) {
                            updateHomeGestureExclusion()
                        }

                        drawerDataDirty = true
                        if (drawerSheet.isOpen) {
                            flushDrawerDataIfNeeded(force = true)
                        }
                        feedDataDirty = true
                        if (isFeedVisibleNow()) {
                            flushFeedDataIfNeeded()
                        }

                        if (!iconsPrewarmed && payload.catalog.apps.isNotEmpty()) {
                            iconsPrewarmed = true
                            val dockKeys = payload.layout.dock.filterIsInstance<WorkspaceItem.App>().map { it.key }
                            val pageKeys = pages.firstOrNull()?.items?.filterIsInstance<WorkspaceItem.App>()?.map { it.key }.orEmpty()
                            val entries = (dockKeys + pageKeys).distinct().mapNotNull { graph.catalog.find(it) }
                            graph.iconPipeline.prewarm(entries, dp(59))
                            scheduleIdleDrawerIconPrewarm(payload)
                        }
                    }
                }

                launch {
                    graph.smartspace.cards.collect { cards ->
                        latestSmartspaceCards = cards
                        val primaryIdx = graph.store.layout.value.primaryPageIndex()
                        val primaryPage = currentPagerPageIds.getOrNull(primaryIdx)?.let { homePageViews[it] }
                            ?: homePageViews.values.firstOrNull()
                        primaryPage?.submitSmartspace(cards)
                        val depBrief = cards.filterIsInstance<SmartspaceCard.DepartureCard>().firstOrNull()?.brief
                        if (isFeedVisibleNow()) {
                            feedPane.updateDepartureBrief(depBrief)
                        } else {
                            feedDataDirty = true
                        }
                        evaluateSmartStacks(animate = true)
                    }
                }

                launch {
                    graph.store.weatherCache.collect {
                        evaluateSmartStacks(animate = true)
                    }
                }

                launch {
                    graph.store.focusTimer.collect { session ->
                        if (isFeedVisibleNow()) {
                            feedPane.updateFocusTimer(session)
                        } else {
                            feedDataDirty = true
                        }
                    }
                }

                launch {
                    graph.store.parkedCar.collect { session ->
                        if (isFeedVisibleNow()) {
                            feedPane.updateParkedCar(session)
                        } else {
                            feedDataDirty = true
                        }
                    }
                }

                launch {
                    OrbitNotificationListener.snapshot.collect { snap ->
                        if (::smartspaceNotifOverlay.isInitialized && smartspaceNotifOverlay.isOpen) {
                            smartspaceNotifOverlay.updateSnapshot(snap)
                        }
                        if (isFeedVisibleNow()) {
                            val prefs = graph.store.prefs.value
                            feedPane.updateQuietDigest(
                                snap.notifications,
                                prefs,
                                effectivePrefs(prefs).focusMode
                            )
                        } else {
                            feedDataDirty = true
                        }
                        latestRenderPayload?.let { payload ->
                            val hasUnreadSmartFolder = payload.layout.dock.any {
                                it is WorkspaceItem.Folder && it.smartMode == SmartFolderMode.UNREAD_NOW
                            } || payload.layout.effectivePages().any { p ->
                                p.items.any { it is WorkspaceItem.Folder && it.smartMode == SmartFolderMode.UNREAD_NOW }
                            }
                            if (hasUnreadSmartFolder) {
                                val filteredBadges = filteredBadgesFor(payload)
                                val effPrefs = effectivePrefs(payload.prefs)
                                val primaryIdx = payload.layout.primaryPageIndex()
                                renderDock(payload, filteredBadges)
                                payload.layout.effectivePages().forEachIndexed { idx, page ->
                                    if (page.items.any { it is WorkspaceItem.Folder && it.smartMode == SmartFolderMode.UNREAD_NOW }) {
                                        val pageView = obtainHomePageView(page, idx)
                                        pageView.setPrimaryPage(idx == primaryIdx)
                                        pageView.renderPage(
                                            page = page,
                                            layout = payload.layout,
                                            catalog = graph.catalog,
                                            iconPipeline = graph.iconPipeline,
                                            prefs = effPrefs,
                                            badges = filteredBadges
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                launch {
                    graph.smartspace.contextModes.collect {
                        homeResumeFilter.invalidate()
                        applyPaletteToAll(rerenderHomePages = false)
                        latestRenderPayload?.let { payload ->
                            val eff = effectivePrefs(payload.prefs)
                            val filteredBadges = filteredBadgesFor(payload)
                            renderDock(payload, filteredBadges)
                            payload.layout.effectivePages().forEachIndexed { idx, page ->
                                obtainHomePageView(page, idx).renderPage(
                                    page = page,
                                    layout = payload.layout,
                                    catalog = graph.catalog,
                                    iconPipeline = graph.iconPipeline,
                                    prefs = eff,
                                    badges = filteredBadges
                                )
                            }
                            if (drawerSheet.isOpen) {
                                drawerDataDirty = true
                                flushDrawerDataIfNeeded(force = true)
                            } else {
                                drawerDataDirty = true
                            }
                            if (isFeedVisibleNow()) {
                                feedPane.updateFocusMode(eff.focusMode)
                                feedPane.updateQuietDigest(
                                    OrbitNotificationListener.snapshot.value.notifications,
                                    payload.prefs,
                                    eff.focusMode
                                )
                            } else {
                                feedDataDirty = true
                            }
                        }
                        evaluateSmartStacks(animate = true)
                    }
                }

                launch {
                    combine(
                        graph.store.prefs.map { it.smartspacePosition }.distinctUntilChanged(),
                        graph.smartspace.dateTick
                    ) { pos, _ ->
                        pos
                    }.collect { pos ->
                        homePageViews.values.forEach { it.setSmartspacePosition(pos) }
                        val primaryIdx = graph.store.layout.value.primaryPageIndex()
                        val primaryPage = currentPagerPageIds.getOrNull(primaryIdx)?.let { homePageViews[it] }
                            ?: homePageViews.values.firstOrNull()
                        primaryPage?.smartspaceView?.refreshDateHeader()
                    }
                }

                launch {
                    graph.mindfulTimer.pendingExpiredAlert.collect { expired ->
                        if (expired != null) {
                            val consumed = graph.mindfulTimer.consumeExpiredAlert() ?: return@collect
                            val entry = graph.catalog.snapshot.value.apps.firstOrNull {
                                it.key.packageName == consumed.packageName
                            }
                            mindfulPauseOverlay.openTimeUp(
                                entry = entry,
                                appLabel = consumed.appLabel,
                                durationMinutes = consumed.durationMinutes,
                                iconPipeline = graph.iconPipeline
                            )
                        }
                    }
                }

                launch {
                    graph.smartspace.calendarSource.events.collect { events ->
                        if (isFeedVisibleNow()) {
                            feedPane.updateAgenda(events)
                        } else {
                            feedDataDirty = true
                        }
                    }
                }

                launch {
                    graph.smartspace.mediaSource.media.collect { media ->
                        if (isFeedVisibleNow()) {
                            feedPane.updateMedia(media)
                        } else {
                            feedDataDirty = true
                        }
                        val btConnected = graph.smartspace.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
                        val mediaPkg = media?.packageName
                        if (homeResumeFilter.shouldRefreshDockForAudioOrMedia(btConnected, mediaPkg)) {
                            latestRenderPayload?.let { payload ->
                                renderDock(payload, filteredBadgesFor(payload))
                            }
                        }
                    }
                }

                launch {
                    graph.smartspace.bluetoothSource.devices.collect { bt ->
                        if (isFeedVisibleNow()) {
                            feedPane.updateBluetooth(bt)
                        } else {
                            feedDataDirty = true
                        }
                    }
                }

                launch {
                    graph.smartspace.audioOutputSource.snapshot.collect { audio ->
                        if (isFeedVisibleNow()) {
                            feedPane.updateAudioOutput(audio)
                        } else {
                            feedDataDirty = true
                        }
                        val btConnected = audio.hasExternalMediaAudioConnected()
                        val mediaPkg = graph.smartspace.mediaSource.media.value?.packageName
                        if (homeResumeFilter.shouldRefreshDockForAudioOrMedia(btConnected, mediaPkg)) {
                            latestRenderPayload?.let { payload ->
                                renderDock(payload, filteredBadgesFor(payload))
                                drawerDataDirty = true
                                if (drawerSheet.isOpen) {
                                    flushDrawerDataIfNeeded(force = true)
                                }
                            }
                        }
                    }
                }

                launch {
                    graph.store.notes.collect { notes ->
                        if (isFeedVisibleNow()) {
                            feedPane.updateNotes(notes)
                        } else {
                            feedDataDirty = true
                        }
                    }
                }
            }
        }
    }

    private fun applyPaletteToAll(rerenderHomePages: Boolean = true) {
        val palette = OrbitTheme.resolve(this)
        val prefs = effectivePrefs(graph.store.prefs.value)
        val iconStyleChanged = graph.iconPipeline.updateStyle(IconRenderStyle.from(prefs, palette))
        homePageViews.values.forEach { it.applyPalette(palette) }
        if (::editAddPageCard.isInitialized) editAddPageCard.applyPalette(palette)
        dockView.applyPalette(palette)
        if (::editBottomBar.isInitialized) editBottomBar.applyPalette(palette)
        pageIndicatorView.applyPalette(palette)
        feedPane.applyPalette(palette)
        if (::overlayCoordinator.isInitialized) {
            overlayCoordinator.applyThemeAndPalette(palette, prefs)
        }
        if (::dragController.isInitialized) {
            dragController.applyPalette(palette)
        }
        if (iconStyleChanged && rerenderHomePages) {
            homeResumeFilter.invalidate()
            latestRenderPayload?.let { payload ->
                val eff = effectivePrefs(payload.prefs)
                val filteredBadges = filteredBadgesFor(payload)
                renderDock(payload, filteredBadges)
                payload.layout.effectivePages().forEachIndexed { idx, page ->
                    obtainHomePageView(page, idx).renderPage(
                        page = page,
                        layout = payload.layout,
                        catalog = graph.catalog,
                        iconPipeline = graph.iconPipeline,
                        prefs = eff,
                        badges = filteredBadges
                    )
                }
            }
        }
    }

    private fun effectivePrefs(raw: OrbitPrefs): OrbitPrefs {
        val modes = graph.smartspace.contextModes.value
        val effFocus = modes.effectiveFocusMode
        val effAutoMono = modes.effectiveAutoMonochrome
        val effThemed = raw.themedIcons || effAutoMono
        val effAudioDock = raw.smartAudioDockEnabled || modes.preferAudioDock
        return if (effFocus == raw.focusMode &&
            effAutoMono == raw.autoMonochrome &&
            effThemed == raw.themedIcons &&
            effAudioDock == raw.smartAudioDockEnabled
        ) {
            raw
        } else {
            raw.copy(
                focusMode = effFocus,
                autoMonochrome = effAutoMono,
                themedIcons = effThemed,
                smartAudioDockEnabled = effAudioDock
            )
        }
    }

    private fun mergedRecentLaunches(payload: RenderPayload): List<String> {
        if (!payload.prefs.usageAccessEnabled || usageRecentEntries.isEmpty()) {
            return payload.recentLaunches
        }
        return RecentLaunchMerger.merge(
            launcherRecents = payload.recentLaunches,
            routineStats = payload.routineStats,
            usageEntries = usageRecentEntries
        )
    }

    private fun currentSmartStackSignals(nowMs: Long = System.currentTimeMillis()): SmartStackContextSignals {
        val effPrefs = effectivePrefs(graph.store.prefs.value)
        val events = graph.smartspace.calendarSource.events.value
        val imminentMeetingId = events.firstOrNull { ev ->
            nowMs in (ev.startMs - SmartWidgetStackEngine.MEETING_PRE_LEAD_MS)..ev.endMs
        }?.eventId
        val media = graph.smartspace.mediaSource.media.value
        val mediaPlayingPkg = media?.takeIf { it.isPlaying }?.packageName?.takeIf { it.isNotBlank() }
        val btConnected = graph.smartspace.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
        val weather = graph.store.weatherCache.value
        val rainAlert = weather != null &&
            ((weather.precipitationProbPct ?: 0) >= 40 || weather.weatherCode >= 51)
        return SmartStackContextSignals(
            nowMs = nowMs,
            imminentOrActiveMeetingId = imminentMeetingId,
            mediaPlayingPackage = mediaPlayingPkg,
            bluetoothAudioConnected = btConnected,
            hasRainOrWeatherAlert = rainAlert,
            focusMode = effPrefs.focusMode
        )
    }

    private fun syncSmartspaceTimerHostActive() {
        val started = !isFinishing && !isDestroyed && lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val hasOverlay = ::overlayCoordinator.isInitialized && hasAnyOverlayOpen()
        val onFeed = ::pager.isInitialized && isFeedVisibleNow()
        val curHomeIdx = if (::pager.isInitialized) currentHomePageIndex() else 0
        val activePageId = currentPagerPageIds.getOrNull(curHomeIdx)
        homePageViews.forEach { (pageId, pageView) ->
            pageView.smartspaceView.setHostActive(started && !hasOverlay && !onFeed && pageId == activePageId)
        }
    }

    private fun resolveWidgetRoleIo(appWidgetId: Int): Pair<SmartWidgetRole, String> {
        widgetRoleCache[appWidgetId]?.let { return it }
        val info = runCatching { graph.widgetManager.getAppWidgetInfo(appWidgetId) }.getOrNull()
            ?: return SmartWidgetRole.ESSENTIALS to "" // Do not permanently cache transient null provider info
        val pkg = info.provider?.packageName.orEmpty()
        val label = runCatching { info.loadLabel(packageManager).orEmpty() }.getOrDefault("")
        var appName = ""
        var appCategory = -1
        if (pkg.isNotEmpty()) {
            runCatching {
                val ai = packageManager.getApplicationInfo(pkg, 0)
                appName = packageManager.getApplicationLabel(ai).toString()
                appCategory = ai.category
            }
        }
        val role = SmartWidgetStackEngine.classifyRole(
            packageName = pkg,
            appName = appName,
            widgetLabel = label,
            appCategory = appCategory
        )
        val resolved = role to pkg
        widgetRoleCache[appWidgetId] = resolved
        return resolved
    }

    private fun recordSmartStackManualOverride(stackId: String) {
        val nowMs = System.currentTimeMillis()
        smartStackOverrides.recordManualSwipe(
            stackId = stackId,
            signals = currentSmartStackSignals(nowMs),
            nowMs = nowMs
        )
        persistSmartStackOverrides(nowMs)
        scheduleSmartStackOverrideExpiryForCurrentLayout(nowMs)
    }

    private fun persistSmartStackOverrides(nowMs: Long = System.currentTimeMillis()) {
        val serialized = smartStackOverrides.serialize(nowMs)
        getSharedPreferences(PREF_SMART_STACK_OVERRIDES, MODE_PRIVATE)
            .edit()
            .putString(KEY_SMART_STACK_OVERRIDES, serialized)
            .apply()
    }

    private fun scheduleSmartStackOverrideExpiryForCurrentLayout(nowMs: Long = System.currentTimeMillis()) {
        val prefs = graph.store.prefs.value
        val layout = graph.store.layout.value
        val cols = prefs.gridColumns.coerceIn(3, 6)
        val prim = layout.primaryPageIndex()
        val stackIds = ArrayList<String>()
        layout.effectivePages().forEachIndexed { pageIdx, page ->
            val rows = page.gridRows(pageIdx == prim, prefs.gridRows)
            page.effectiveWidgets(cols, rows).forEach { w ->
                if (w.widgetIds.size >= 2) stackIds += w.id
            }
        }
        scheduleSmartStackOverrideExpiry(stackIds, nowMs)
    }

    private fun scheduleSmartStackOverrideExpiry(stackIds: Collection<String>, nowMs: Long = System.currentTimeMillis()) {
        if (!::rootFrame.isInitialized) return
        rootFrame.removeCallbacks(smartStackExpiryRunnable)
        val delayMs = smartStackOverrides.nextOverrideExpiryDelayMs(stackIds, nowMs) ?: return
        rootFrame.postDelayed(smartStackExpiryRunnable, delayMs + 250L)
    }

    private fun requestTimerNotificationPermissionIfNeeded() {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        if (promptedTimerNotificationPermission) return
        promptedTimerNotificationPermission = true
        timerNotifPermissionLauncher.launch(android.Manifest.permission.POST_NOTIFICATIONS)
    }

    private fun evaluateSmartStacks(animate: Boolean, force: Boolean = false) {
        if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (hasActiveEditMode() || (::dragController.isInitialized && dragController.isDragging)) return

        val prefs = graph.store.prefs.value
        val layout = graph.store.layout.value
        val pages = layout.effectivePages()
        if (pages.isEmpty()) return

        val cols = prefs.gridColumns.coerceIn(3, 6)
        val primaryIdx = layout.primaryPageIndex()
        val nowMs = System.currentTimeMillis()
        val signals = currentSmartStackSignals(nowMs)

        val calHour = java.util.Calendar.getInstance(signals.timeZone).apply { timeInMillis = nowMs }
            .get(java.util.Calendar.HOUR_OF_DAY)
        val allStackIds = HashSet<String>()
        val allWidgetIds = HashSet<Int>()
        val candidateStacks = ArrayList<Triple<Int, String, HomeWidgetItem>>()
        pages.forEachIndexed { pageIdx, page ->
            val rows = page.gridRows(pageIdx == primaryIdx, prefs.gridRows)
            val widgets = page.effectiveWidgets(cols, rows)
            for (w in widgets) {
                allWidgetIds += w.widgetIds
                if (w.widgetIds.size >= 2) {
                    allStackIds += w.id
                    if (w.smartRotateEnabled) {
                        candidateStacks += Triple(pageIdx, page.id, w)
                    }
                }
            }
        }
        smartStackOverrides.pruneRetaining(allStackIds)
        widgetRoleCache.keys.removeIf { it !in allWidgetIds }

        scheduleSmartStackOverrideExpiry(allStackIds, nowMs)

        if (candidateStacks.isEmpty()) return

        val overrideSig = smartStackOverrides.activeOverrideSignature(allStackIds, nowMs)
        val contextSig = "${signals.imminentOrActiveMeetingId}|${signals.mediaPlayingPackage}|" +
            "${signals.bluetoothAudioConnected}|${signals.hasRainOrWeatherAlert}|${signals.focusMode}|" +
            "$calHour|${candidateStacks.size}|$overrideSig"
        if (!force && contextSig == lastSmartStackEvalSignature) return
        lastSmartStackEvalSignature = contextSig

        val missingIds = candidateStacks
            .asSequence()
            .flatMap { it.third.widgetIds.asSequence() }
            .filter { !widgetRoleCache.containsKey(it) }
            .distinct()
            .toList()

        if (missingIds.isNotEmpty()) {
            smartStackEvalJob?.cancel()
            smartStackEvalJob = lifecycleScope.launch {
                withContext(Dispatchers.IO) {
                    for (id in missingIds) {
                        resolveWidgetRoleIo(id)
                    }
                }
                applySmartStackEvaluation(animate = animate)
            }
        } else {
            applySmartStackEvaluation(animate = animate)
        }
    }

    private fun applySmartStackEvaluation(animate: Boolean) {
        if (isFinishing || isDestroyed || !lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) return
        if (hasActiveEditMode() || (::dragController.isInitialized && dragController.isDragging)) return

        val prefs = graph.store.prefs.value
        val layout = graph.store.layout.value
        val pages = layout.effectivePages()
        if (pages.isEmpty()) return

        val cols = prefs.gridColumns.coerceIn(3, 6)
        val primaryIdx = layout.primaryPageIndex()
        val nowMs = System.currentTimeMillis()
        val signals = currentSmartStackSignals(nowMs)

        val updatesByPage = HashMap<Int, MutableList<Pair<String, Int>>>()
        pages.forEachIndexed { pageIdx, page ->
            val rows = page.gridRows(pageIdx == primaryIdx, prefs.gridRows)
            val pageView = homePageViews[page.id]
            val widgets = page.effectiveWidgets(cols, rows)
            for (w in widgets) {
                if (!w.smartRotateEnabled || w.widgetIds.size < 2) continue
                if (pageView?.isWidgetStackInteracting(w.id) == true) continue
                val descriptors = w.widgetIds.map { id ->
                    val cached = widgetRoleCache[id]
                    SmartStackWidgetDescriptor(
                        appWidgetId = id,
                        role = cached?.first ?: SmartWidgetRole.ESSENTIALS,
                        packageName = cached?.second.orEmpty()
                    )
                }
                val decision = SmartWidgetStackEngine.evaluateStack(
                    widgets = descriptors,
                    currentIndex = w.activeIndex,
                    smartRotateEnabled = w.smartRotateEnabled,
                    signals = signals,
                    manualOverride = smartStackOverrides.getOverride(w.id, nowMs)
                ) ?: continue
                if (animate) {
                    pageView?.markSmartRotateAnimation(w.id)
                }
                updatesByPage.getOrPut(pageIdx) { ArrayList() } += (w.id to decision.targetIndex)
            }
        }

        if (updatesByPage.isEmpty()) return
        graph.store.updateLayout { cur ->
            var nextLayout = cur
            val prim = cur.primaryPageIndex()
            for ((pageIdx, switches) in updatesByPage) {
                nextLayout = nextLayout.withUpdatedPage(pageIdx) { page ->
                    val rows = page.gridRows(pageIdx == prim, prefs.gridRows)
                    var updatedPage = page
                    for ((widgetItemId, targetIdx) in switches) {
                        updatedPage = updatedPage.cycleWidgetInItem(widgetItemId, targetIdx, cols, rows)
                    }
                    updatedPage
                }
            }
            nextLayout
        }
    }

    private fun launchAppWithMindfulCheck(entry: AppEntry, source: View?) {
        val prefs = graph.store.prefs.value
        val pkg = entry.key.packageName
        val autoReason = if (prefs.compulsiveCheckGuardEnabled) {
            graph.compulsiveCheckDetector.activeReason(pkg)
        } else {
            null
        }
        if ((pkg in prefs.mindfulPackages || autoReason != null) && !graph.mindfulTimer.hasActiveGraceFor(pkg)) {
            val strict = graph.smartspace.contextModes.value.strictMindfulPause
            if (prefs.usageAccessEnabled && UsageAccessSource.hasPermission(this)) {
                lifecycleScope.launch {
                    val summary = withContext(Dispatchers.IO) {
                        UsageAccessSource.getTodayUsageForPackage(this@LauncherActivity, pkg)
                            ?.let { UsageAccessSource.formatDailyUsage(it) }
                    }
                    mindfulPauseOverlay.open(
                        entry = entry,
                        anchor = source,
                        iconPipeline = graph.iconPipeline,
                        dailyUsageSummary = summary,
                        strictMode = strict,
                        customSubtitle = autoReason
                    )
                }
            } else {
                mindfulPauseOverlay.open(
                    entry = entry,
                    anchor = source,
                    iconPipeline = graph.iconPipeline,
                    dailyUsageSummary = null,
                    strictMode = strict,
                    customSubtitle = autoReason
                )
            }
            return
        }
        graph.appLauncher.launch(entry, source)
    }

    private fun showParkedCarSheet() {
        val session = graph.store.parkedCar.value ?: return
        val palette = OrbitTheme.resolve(this)
        val nowMs = System.currentTimeMillis()
        val elapsed = ParkedCarPolicy.formatParkedElapsed(session.parkedAtMs, nowMs)
        val meterText = ParkedCarPolicy.formatMeterRemaining(session.meterEndsAtMs, nowMs)
        var previewBitmap: Bitmap? = null
        var previewImageRef: ImageView? = null

        val sheet = OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = "Smart Parked Car",
            subtitle = listOfNotNull(session.deviceName, elapsed, meterText).joinToString(" • ")
        ) { dialog, col ->
            fun dpLocal(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

            val photoFile = session.photoFileName
            if (!photoFile.isNullOrBlank()) {
                val imgWrap = FrameLayout(this)
                val photoView = ImageView(this).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    outlineProvider = object : ViewOutlineProvider() {
                        override fun getOutline(view: View, outline: Outline) {
                            outline.setRoundRect(0, 0, view.width, view.height, dpLocal(16).toFloat())
                        }
                    }
                    clipToOutline = true
                }
                previewImageRef = photoView
                imgWrap.addView(photoView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpLocal(180)))
                col.addView(imgWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = dpLocal(10)
                })
                lifecycleScope.launch {
                    val bmp = withContext(Dispatchers.IO) {
                        graph.parkedCarController.loadPhotoBitmap(photoFile, maxPx = 720)
                    }
                    if (bmp != null && dialog.isShowing) {
                        previewBitmap = bmp
                        photoView.setImageBitmap(bmp)
                    } else if (bmp != null && !bmp.isRecycled) {
                        bmp.recycle()
                    }
                }
            }

            val noteInput = EditText(this).apply {
                hint = "Level, row, or pillar (e.g. P4 Green)"
                setText(session.note)
                setSelection(session.note.length)
                textSize = 14.5f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dpLocal(14), dpLocal(12), dpLocal(14), dpLocal(12))
                background = android.graphics.drawable.GradientDrawable().apply {
                    cornerRadius = dpLocal(16).toFloat()
                    setColor(palette.surfaceContainerHighest)
                }
            }
            col.addView(noteInput, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dpLocal(8)
            })

            val quickTagRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val quickTags = listOf("P1", "P2", "P3", "P4", "G1", "Roof")
            quickTags.forEachIndexed { idx, tag ->
                quickTagRow.addView(TextView(this).apply {
                    text = tag
                    textSize = 12f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                    setPadding(dpLocal(6), dpLocal(7), dpLocal(6), dpLocal(7))
                    background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dpLocal(12).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        graph.parkedCarController.updateNote(tag)
                        dialog.dismiss()
                        Toast.makeText(this@LauncherActivity, "Saved level $tag", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < quickTags.lastIndex) marginEnd = dpLocal(6)
                })
            }
            col.addView(quickTagRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dpLocal(10)
            })

            val topBtnRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val saveNoteBtn = TextView(this).apply {
                text = "Save Note"
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                setPadding(dpLocal(12), dpLocal(11), dpLocal(12), dpLocal(11))
                background = OrbitUi.rippleCard(palette.primaryContainer, dpLocal(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    graph.parkedCarController.updateNote(noteInput.text?.toString().orEmpty())
                    dialog.dismiss()
                    Toast.makeText(this@LauncherActivity, "Parking note saved", Toast.LENGTH_SHORT).show()
                }
            }
            val snapPhotoBtn = TextView(this).apply {
                text = if (photoFile.isNullOrBlank()) "Snap Pillar Photo" else "Retake Photo"
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurface)
                setPadding(dpLocal(12), dpLocal(11), dpLocal(12), dpLocal(11))
                background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dpLocal(14).toFloat(), palette)
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val target = graph.parkedCarController.createPendingPhotoTarget()
                    if (target == null) {
                        Toast.makeText(this@LauncherActivity, "Unable to prepare camera file", Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    pendingParkedCarPhotoFileName = target.first
                    dialog.dismiss()
                    try {
                        takeParkedCarPhotoLauncher.launch(target.second)
                    } catch (_: ActivityNotFoundException) {
                        pendingParkedCarPhotoFileName = null
                        Toast.makeText(this@LauncherActivity, "No camera app available", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            topBtnRow.addView(saveNoteBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dpLocal(8)
            })
            topBtnRow.addView(snapPhotoBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            col.addView(topBtnRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dpLocal(10)
            })

            col.addView(TextView(this).apply {
                text = "Parking Meter Timer"
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurfaceVariant)
                setPadding(dpLocal(2), 0, 0, dpLocal(6))
            })

            val meterRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val meterOptions = listOf(30 to "30m", 60 to "1h", 120 to "2h")
            meterOptions.forEachIndexed { idx, (mins, label) ->
                meterRow.addView(TextView(this).apply {
                    text = label
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onSurface)
                    setPadding(dpLocal(10), dpLocal(9), dpLocal(10), dpLocal(9))
                    background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dpLocal(14).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        graph.parkedCarController.startMeterTimer(mins)
                        dialog.dismiss()
                        Toast.makeText(this@LauncherActivity, "Meter timer set for $label", Toast.LENGTH_SHORT).show()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < meterOptions.lastIndex || session.meterEndsAtMs > 0L) marginEnd = dpLocal(6)
                })
            }
            if (session.meterEndsAtMs > 0L) {
                meterRow.addView(TextView(this).apply {
                    text = "Cancel"
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onErrorContainer)
                    setPadding(dpLocal(10), dpLocal(9), dpLocal(10), dpLocal(9))
                    background = OrbitUi.rippleCard(palette.errorContainer, dpLocal(14).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        graph.parkedCarController.cancelMeterTimer()
                        dialog.dismiss()
                    }
                }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            }
            col.addView(meterRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dpLocal(12)
            })

            col.addView(
                OrbitUi.sheetActionRow(
                    context = this,
                    palette = palette,
                    iconRes = R.drawable.ic_check,
                    title = "I'm Back in My Car (Clear)",
                    subtitle = "Clears parked card, meter timer & temporary photo",
                    pos = OrbitUi.SegmentPos.SINGLE,
                    tintPrimary = true,
                    bottomMarginDp = 0
                ) {
                    dialog.dismiss()
                    graph.parkedCarController.clearParkedSession()
                }
            )
        }
        sheet.setOnDismissListener {
            previewImageRef?.setImageDrawable(null)
            previewBitmap?.takeIf { !it.isRecycled }?.recycle()
            previewBitmap = null
        }
        sheet.show()
    }

    private fun filteredBadgesFor(payload: RenderPayload): Map<String, Int> {
        if (payload.badges.isEmpty()) return payload.badges
        val digestPkgs = payload.prefs.digestOnlyPackages
        val baseBadges = if (digestPkgs.isEmpty()) {
            payload.badges
        } else {
            payload.badges.filterKeys { it !in digestPkgs }
        }
        val effFocus = effectivePrefs(payload.prefs).focusMode
        if (effFocus == FocusMode.ALL || baseBadges.isEmpty()) return baseBadges
        val workPackages = payload.catalog.apps
            .asSequence()
            .filter { it.profile == ProfileKind.WORK }
            .mapTo(HashSet()) { it.key.packageName }
        return FocusModeFilter.filterBadges(
            badges = baseBadges,
            focusMode = effFocus,
            workPackages = workPackages,
            mindfulPackages = payload.prefs.mindfulPackages
        )
    }

    private fun renderDock(payload: RenderPayload, badges: Map<String, Int>) {
        val eff = effectivePrefs(payload.prefs)
        val btConnected = graph.smartspace.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
        val activeMediaPkg = graph.smartspace.mediaSource.media.value?.packageName
        homeResumeFilter.recordDockRendered(btConnected, activeMediaPkg)
        val audioPkgs = payload.catalog.apps
            .asSequence()
            .filter { it.isAudioApp }
            .mapTo(HashSet()) { it.key.packageName }
        dockView.render(
            layout = payload.layout,
            catalog = graph.catalog,
            iconPipeline = graph.iconPipeline,
            prefs = eff,
            badges = badges,
            recentLaunches = mergedRecentLaunches(payload),
            launchCounts = payload.counts,
            routineStats = payload.routineStats,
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
            pageIndicatorView = pageIndicatorView,
            activeDragAllowsDock = activeDragAllowsDock,
            tapToMoveActive = ::tapToMoveOverlay.isInitialized && tapToMoveOverlay.isActive,
            showPageIndicator = currentHomePageCount > 1
        )
    }

    private fun hasActiveEditMode(): Boolean = homePageViews.values.any { it.isEditMode() }

    private fun hasAnyOverlayOpen(): Boolean =
        ::overlayCoordinator.isInitialized && overlayCoordinator.hasAnyOpen()

    private fun updateHomeGestureExclusion() {
        syncSmartspaceTimerHostActive()
        val w = rootFrame.width
        val h = rootFrame.height
        if (w <= 0 || h <= 0) return
        val homeIndex = (if (feedPageEnabled) 1 else 0) + graph.store.layout.value.primaryPageIndex()
        val placingPage = homePageViews.values.firstOrNull { it.isInWidgetPlacementMode() }
        val inDrag = ::dragController.isInitialized && dragController.isDragging
        val inEdit = hasActiveEditMode()
        val rects: List<Rect> = if (placingPage != null && !hasAnyOverlayOpen()) {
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
            val suppressEdges = (inDrag || inEdit || (currentHomePageCount == 1 && pager.currentItem == homeIndex)) &&
                !hasAnyOverlayOpen()
            if (suppressEdges) {
                val bandHeight = dp(200).coerceAtMost(h)
                val centerRatio = if (inEdit) 0.50f else 0.58f
                val bandTop = ((h * centerRatio) - bandHeight * 0.5f).roundToInt().coerceIn(0, (h - bandHeight).coerceAtLeast(0))
                val bandBottom = (bandTop + bandHeight).coerceAtMost(h)
                val edgeW = dp(48).coerceAtMost(w / 3)
                val rightEdgeRect = Rect(
                    (w - edgeW).coerceAtLeast(0),
                    bandTop,
                    w,
                    bandBottom
                )
                if (inDrag || inEdit) {
                    listOf(
                        Rect(0, bandTop, edgeW, bandBottom),
                        rightEdgeRect
                    )
                } else {
                    listOf(rightEdgeRect)
                }
            } else {
                emptyList()
            }
        }
        if (rects == lastExclusionRects) return
        lastExclusionRects = rects
        ViewCompat.setSystemGestureExclusionRects(rootFrame, rects)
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

    private fun snapPagerToCurrentItem() {
        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        val count = pagerAdapter.itemCount
        if (count <= 0) return
        val target = pager.currentItem.coerceIn(0, count - 1)
        rv.stopScroll()
        (rv.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(target, 0)
            ?: rv.scrollToPosition(target)
        if (!hasActiveEditMode()) {
            for (i in 0 until rv.childCount) {
                val child = rv.getChildAt(i)
                child.scaleX = 1f
                child.scaleY = 1f
                child.alpha = 1f
                child.translationX = 0f
            }
        }
        pager.requestTransform()
        val homeStart = if (feedPageEnabled) 1 else 0
        if (target >= homeStart) {
            val indicatorIdx = EditCarouselSlotMath.clampHomeIndex(target, feedPageEnabled, currentHomePageCount)
            pageIndicatorView.setState(currentHomePageCount, indicatorIdx)
        }
    }

    private fun applyEditCarouselMode(enabled: Boolean) {
        val rv = pager.getChildAt(0) as? RecyclerView
        rv?.stopScroll()
        if (enabled) {
            val availW = pager.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels
            val peekPadding = (availW * 0.11f).roundToInt().coerceIn(dp(34), dp(58))
            pager.offscreenPageLimit = 2
            pager.clipToPadding = false
            pager.clipChildren = false
            rv?.apply {
                clipToPadding = false
                clipChildren = false
                overScrollMode = View.OVER_SCROLL_NEVER
                setPadding(peekPadding, 0, peekPadding, 0)
                requestLayout()
            }
            val gapShiftPx = dp(8).toFloat()
            pager.setPageTransformer { page, position ->
                val absPos = kotlin.math.abs(position).coerceIn(0f, 1.5f)
                val clamped = absPos.coerceAtMost(1f)
                val scale = 1f - 0.08f * clamped
                page.scaleX = scale
                page.scaleY = scale
                page.alpha = (1f - 0.28f * clamped).coerceIn(0.65f, 1f)
                page.translationX = -position * gapShiftPx
            }
        } else {
            pager.setPageTransformer(null)
            pager.translationX = 0f
            pager.clipToPadding = true
            pager.clipChildren = true
            rv?.apply {
                setPadding(0, 0, 0, 0)
                clipToPadding = true
                clipChildren = true
                for (i in 0 until childCount) {
                    val child = getChildAt(i)
                    child.scaleX = 1f
                    child.scaleY = 1f
                    child.alpha = 1f
                    child.translationX = 0f
                }
                requestLayout()
            }
        }
        snapPagerToCurrentItem()
        pager.post { snapPagerToCurrentItem() }
    }

    private fun syncEditCardMetadata() {
        val pages = graph.store.layout.value.effectivePages()
        val total = pages.size.coerceAtLeast(1)
        val homeStart = EditCarouselSlotMath.homeStartIndex(feedPageEnabled)
        val activeSlot = pager.currentItem
        pages.forEachIndexed { idx, p ->
            val focused = (homeStart + idx == activeSlot)
            homePageViews[p.id]?.setEditCardMeta(pageIndex = idx, totalPages = total, focused = focused)
        }
    }

    private fun appendNewHomePageFromEditMode() {
        val current = graph.store.layout.value
        if (current.effectivePages().size >= OrbitLayout.MAX_HOME_PAGES) return
        val newPageId = "page_${UUID.randomUUID()}"
        graph.store.protectEmptyPage(newPageId, "edit_mode")
        updateLayoutWithEditUndo { cur ->
            cur.withPages(cur.effectivePages() + HomePage(id = newPageId))
        }
        val nextPages = graph.store.layout.value.effectivePages()
        setupPager(feedPageEnabled, nextPages, jumpToHome = false)
        val newIdx = nextPages.indexOfFirst { it.id == newPageId }.takeIf { it >= 0 } ?: nextPages.lastIndex
        homePageViews[newPageId]?.setEditMode(true)
        val targetSlot = EditCarouselSlotMath.homeStartIndex(feedPageEnabled) + newIdx
        pager.post {
            pager.setCurrentItem(targetSlot, true)
            syncEditCardMetadata()
        }
    }

    private fun setHomeEditMode(pageId: String, enabled: Boolean) {
        if (enabled) {
            homePageViews.values.forEach { it.setEditMode(true) }
            applyEditCarouselMode(true)
            setupPager(feedPageEnabled, graph.store.layout.value.effectivePages(), jumpToHome = false)
            refreshUndoButtons()
            syncEditCardMetadata()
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
        if (!exited &&
            !trailingAddCardActive &&
            transientDragPageIds.isEmpty() &&
            transientTapToMovePageIds.isEmpty() &&
            !editModeUndoStack.canUndo &&
            !editModeUndoStack.canRedo
        ) {
            return false
        }
        transientDragPageIds.clear()
        transientTapToMovePageIds.clear()
        graph.store.releaseProtectedEmptyPages(owner = "drag")
        graph.store.releaseProtectedEmptyPages(owner = "tap_to_move")
        graph.store.releaseProtectedEmptyPages(owner = "edit_mode")
        applyEditCarouselMode(false)
        setupPager(feedPageEnabled, graph.store.layout.value.effectivePages(), jumpToHome = false)
        snapPagerToCurrentItem()
        pager.post { snapPagerToCurrentItem() }
        editModeUndoStack.clear()
        refreshUndoButtons()
        syncEditCardMetadata()
        updateBottomChromeForEditMode()
        pager.isUserInputEnabled = true
        updateHomeGestureExclusion()
        return exited
    }

    private fun updateLayoutWithEditUndo(transform: (OrbitLayout) -> OrbitLayout) {
        val prev = graph.store.layout.value
        graph.store.updateLayout(transform = transform)
        val next = graph.store.layout.value
        if (hasActiveEditMode() && next != prev) {
            editModeUndoStack.push(prev)
            refreshUndoButtons()
        }
    }

    private fun undoLastEdit() {
        val current = graph.store.layout.value
        val prev = editModeUndoStack.undo(current) ?: return
        graph.store.updateLayout(pruneEmpty = !hasActiveEditMode()) { prev }
        refreshUndoButtons()
    }

    private fun redoLastEdit() {
        val current = graph.store.layout.value
        val next = editModeUndoStack.redo(current) ?: return
        graph.store.updateLayout(pruneEmpty = !hasActiveEditMode()) { next }
        refreshUndoButtons()
    }

    private fun refreshUndoButtons() {
        val canUndo = editModeUndoStack.canUndo
        val canRedo = editModeUndoStack.canRedo
        homePageViews.values.forEach { it.setUndoRedoState(canUndo, canRedo) }
    }

    private fun openPageManager() {
        anchoredQuickPopup.dismissImmediate()
        pageManagerDirty = false
        pageManagerOverlay.show(graph.store.layout.value, currentHomePageIndex())
        updateHomeGestureExclusion()
    }

    private fun deleteHomePageSafely(pageIdx: Int) {
        val pages = graph.store.layout.value.effectivePages()
        if (pages.size <= 1 || pageIdx !in pages.indices) return
        if (pageIdx == graph.store.layout.value.primaryPageIndex()) {
            Toast.makeText(this, "Set another screen as Main before deleting this one", Toast.LENGTH_SHORT).show()
            return
        }
        val deletedPage = pages[pageIdx]
        val prefs = graph.store.prefs.value
        val widgetIdsToDelete = deletedPage.effectiveWidgets(
            prefs.gridColumns.coerceIn(3, 6),
            deletedPage.gridRows(false, prefs.gridRows)
        ).flatMap { it.widgetIds }
        if (widgetIdsToDelete.isEmpty()) {
            updateLayoutWithEditUndo { cur ->
                val remaining = cur.effectivePages().filterIndexed { i, _ -> i != pageIdx }
                cur.withPages(remaining)
            }
        } else {
            // Destroyed AppWidgetIds cannot be resurrected via Undo; commit permanently and clear history.
            widgetIdsToDelete.forEach { wid -> runCatching { graph.widgetHost.deleteAppWidgetId(wid) } }
            graph.store.updateLayout { cur ->
                val remaining = cur.effectivePages().filterIndexed { i, _ -> i != pageIdx }
                cur.withPages(remaining)
            }
            editModeUndoStack.clear()
            refreshUndoButtons()
        }
    }

    private fun showAnchoredItemPopup(
        item: WorkspaceItem,
        entry: AppEntry?,
        anchor: View,
        isDock: Boolean,
        pageIndex: Int
    ) {
        itemPopupCoordinator.showItemPopup(item, entry, anchor, isDock, pageIndex)
    }

    private fun showAnchoredWidgetPopup(
        widgetItem: HomeWidgetItem,
        widgetView: WidgetStackView,
        pageIndex: Int
    ) {
        itemPopupCoordinator.showWidgetPopup(widgetItem, widgetView, pageIndex)
    }

    private fun clearAllBatchSelections() {
        homePageViews.values.forEach { it.clearBatchSelection() }
        editBottomBar.setBatchSelectionCount(0)
    }

    private fun currentSelectedBatchPair(): Pair<Int, List<String>>? {
        val pages = graph.store.layout.value.effectivePages()
        val curIdx = currentHomePageIndex()
        val curPage = pages.getOrNull(curIdx)
        val curView = curPage?.id?.let { homePageViews[it] }
        val curSel = curView?.getSelectedBatchIds().orEmpty()
        if (curSel.isNotEmpty()) return curIdx to curSel.toList()
        pages.forEachIndexed { idx, p ->
            val sel = homePageViews[p.id]?.getSelectedBatchIds().orEmpty()
            if (sel.isNotEmpty()) return idx to sel.toList()
        }
        return null
    }

    private fun commitBatchGroupSelected() {
        val (pageIdx, ids) = currentSelectedBatchPair() ?: return
        if (ids.size < 2) return
        updateLayoutWithEditUndo { cur ->
            cur.batchGroupItemsIntoFolder(
                pageIndex = pageIdx,
                itemIds = ids,
                newFolderId = "folder_${UUID.randomUUID()}"
            )
        }
        clearAllBatchSelections()
    }

    private fun commitBatchRemoveSelected() {
        val (pageIdx, ids) = currentSelectedBatchPair() ?: return
        updateLayoutWithEditUndo { cur -> cur.batchRemoveItems(pageIdx, ids.toSet()) }
        clearAllBatchSelections()
    }

    private fun startBatchTapToMove() {
        val (pageIdx, ids) = currentSelectedBatchPair() ?: return
        startTapToMove(
            PendingTapToMove.BatchItems(
                label = "${ids.size} items",
                itemIds = ids,
                sourcePageIndex = pageIdx
            )
        )
    }

    private fun startTapToMove(request: PendingTapToMove) {
        anchoredQuickPopup.dismissImmediate()
        pendingTapToMove = request
        val activeIdx = currentHomePageIndex()
        val pages = graph.store.layout.value.effectivePages()
        val pageView = pages.getOrNull(activeIdx)?.id?.let { homePageViews[it] } ?: return
        val (openSlots, allSlots) = pageView.getTapToMoveCellRects()
        val allowDock = request is PendingTapToMove.SingleItem && request.allowDock
        tapToMoveOverlay.show(
            label = request.label,
            currentPageIndex = activeIdx,
            totalPages = pages.size,
            allowDock = allowDock,
            openSlots = openSlots,
            allCellSlots = allSlots
        )
        updateBottomChromeForEditMode()
        updateHomeGestureExclusion()
    }

    private fun switchTapToMovePage(targetIdx: Int, createNew: Boolean) {
        if (createNew) {
            val newPageId = "page_${UUID.randomUUID()}"
            transientTapToMovePageIds += newPageId
            graph.store.protectEmptyPage(newPageId, "tap_to_move")
            updateLayoutWithEditUndo { it.addHomePage(newPageId) }
            setupPager(
                showFeed = graph.store.prefs.value.showFeedPage,
                pages = graph.store.layout.value.effectivePages(),
                jumpToHome = false
            )
        }
        val pages = graph.store.layout.value.effectivePages()
        val safeIdx = targetIdx.coerceIn(0, pages.lastIndex.coerceAtLeast(0))
        val homeStart = if (feedPageEnabled) 1 else 0
        pager.setCurrentItem(homeStart + safeIdx, false)
        pager.post {
            val view = pages.getOrNull(safeIdx)?.id?.let { homePageViews[it] } ?: return@post
            val (openSlots, allSlots) = view.getTapToMoveCellRects()
            tapToMoveOverlay.updateGridSlots(safeIdx, pages.size, openSlots, allSlots)
        }
    }

    private fun releaseTransientTapToMovePages() {
        if (transientTapToMovePageIds.isNotEmpty()) {
            val toRelease = transientTapToMovePageIds.toSet()
            transientTapToMovePageIds.clear()
            graph.store.releaseProtectedEmptyPages(toRelease, owner = "tap_to_move")
        }
    }

    private fun commitTapToMoveToSlot(targetPageIdx: Int, targetSlot: Int) {
        val req = pendingTapToMove ?: return
        pendingTapToMove = null
        val prefs = graph.store.prefs.value
        when (req) {
            is PendingTapToMove.SingleItem -> {
                updateLayoutWithEditUndo { cur ->
                    if (req.fromDock) {
                        cur.moveDockItemToHomeSlot(
                            dockItemId = req.itemId,
                            toPageIndex = targetPageIdx,
                            targetSlot = targetSlot,
                            gridColumns = prefs.gridColumns,
                            gridRows = prefs.gridRows,
                            newPageIdProvider = { "page_${UUID.randomUUID()}" }
                        ).first
                    } else {
                        cur.moveItemToPageSlot(
                            fromPageIndex = req.sourcePageIndex,
                            itemId = req.itemId,
                            toPageIndex = targetPageIdx,
                            targetSlot = targetSlot,
                            gridColumns = prefs.gridColumns,
                            gridRows = prefs.gridRows,
                            newPageIdProvider = { "page_${UUID.randomUUID()}" }
                        ).first
                    }
                }
            }
            is PendingTapToMove.BatchItems -> {
                updateLayoutWithEditUndo { cur ->
                    cur.batchMoveItemsToPage(
                        sourcePageIndex = req.sourcePageIndex,
                        itemIds = req.itemIds,
                        targetPageIndex = targetPageIdx,
                        startSlot = targetSlot,
                        gridColumns = prefs.gridColumns,
                        gridRows = prefs.gridRows,
                        newPageIdProvider = { "page_${UUID.randomUUID()}" }
                    ).first
                }
                clearAllBatchSelections()
            }
        }
        releaseTransientTapToMovePages()
        updateBottomChromeForEditMode()
        updateHomeGestureExclusion()
    }

    private fun commitTapToMoveToDock() {
        val req = pendingTapToMove as? PendingTapToMove.SingleItem ?: return
        pendingTapToMove = null
        if (!req.fromDock) {
            val prefs = graph.store.prefs.value
            val dockCap = prefs.gridColumns.coerceIn(4, 5)
            val maxPinned = (dockCap - if (prefs.showRecentDockApp) 1 else 0).coerceAtLeast(3)
            updateLayoutWithEditUndo { cur ->
                cur.moveHomeItemToDock(req.sourcePageIndex, req.itemId, cur.dock.size, maxPinned)
            }
        }
        releaseTransientTapToMovePages()
        updateBottomChromeForEditMode()
        updateHomeGestureExclusion()
    }

    private fun openSmartspaceNotificationExpansion(packageName: String, anchorRectInWindow: Rect) {
        if (!::smartspaceNotifOverlay.isInitialized || packageName.isBlank()) return
        if (::anchoredQuickPopup.isInitialized && anchoredQuickPopup.isOpen) {
            anchoredQuickPopup.dismissImmediate()
        }
        val rootLoc = IntArray(2)
        rootFrame.getLocationInWindow(rootLoc)
        val localRect = Rect(anchorRectInWindow).apply {
            offset(-rootLoc[0], -rootLoc[1])
        }
        val entry = graph.catalog.snapshot.value.apps.firstOrNull { it.key.packageName == packageName }
        val iconBmp = entry?.let { graph.iconPipeline.loadSyncForDrawable(it, dp(32)) }
        smartspaceNotifOverlay.show(
            packageName = packageName,
            anchorRect = localRect,
            snapshot = OrbitNotificationListener.snapshot.value,
            appIconBitmap = iconBmp
        )
        updateHomeGestureExclusion()
    }

    private fun clearTapToMoveState() {
        pendingTapToMove = null
        releaseTransientTapToMovePages()
        updateBottomChromeForEditMode()
    }

    private fun closeOverlaysAboveDrawer(): Boolean =
        overlayCoordinator.closeOverlaysAboveDrawer { clearTapToMoveState() }

    private fun closeAllOverlays(): Boolean =
        overlayCoordinator.closeAllOverlays { clearTapToMoveState() }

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
            feedPageEnabledProvider = { feedPageEnabled },
            primaryPageIndexProvider = { graph.store.layout.value.primaryPageIndex() },
            homePagesProvider = { homePageViews.values },
            closeTopMostOverlayAboveDrawer = {
                overlayCoordinator.closeTopMostOverlayAboveDrawer { clearTapToMoveState() }
            },
            closeAllOverlays = { closeAllOverlays() },
            exitAllEditModes = { exitAllEditModes() }
        )
        onBackPressedDispatcher.addCallback(this, coordinator.createCallback())
        updateHomeGestureExclusion()
    }

    private fun openPixelWeather() {
        val candidates = listOfNotNull(
            packageManager.getLaunchIntentForPackage(PIXEL_WEATHER_PACKAGE),
            Intent(Intent.ACTION_VIEW, Uri.parse("dynact://velour/weather/ProxyActivity")).apply {
                setPackage("com.google.android.googlequicksearchbox")
            },
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_WEATHER),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=weather"))
        )
        for (intent in candidates) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val canResolve = intent.`package` == PIXEL_WEATHER_PACKAGE ||
                intent.resolveActivity(packageManager) != null
            if (canResolve && runCatching { startActivity(intent) }.isSuccess) {
                lifecycleScope.launch {
                    graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = false)
                }
                return
            }
        }
        Toast.makeText(this, "Weather app unavailable", Toast.LENGTH_SHORT).show()
    }

    private fun handleClipboardIntentFromHome(card: SmartspaceCard.ClipboardActionCard) {
        when (val act = card.action) {
            is ClipboardIntentAction.CleanAndShare -> {
                clipboardVault.items().firstOrNull { it.text == act.originalUrl }?.let { item ->
                    clipboardVault.replaceItemText(item.id, act.cleanedUrl)
                }
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Cleaned URL", act.cleanedUrl))
                ShareHelper.shareText(this, act.cleanedUrl, "Share Clean Link")
                graph.smartspace.dismissClipboardAction(card.clipText)
            }
            is ClipboardIntentAction.InstantAnswer -> {
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Answer", act.answer))
                Toast.makeText(this, "Copied ${act.answer}", Toast.LENGTH_SHORT).show()
            }
            is ClipboardIntentAction.NavigateAddress -> {
                if (!ClipboardIntentResolver.launchAddressNavigation(this, act.address)) {
                    Toast.makeText(this, "No maps app available", Toast.LENGTH_SHORT).show()
                }
            }
            is ClipboardIntentAction.PinCode -> {
                if (Settings.canDrawOverlays(this)) {
                    graph.edgeFlickController.pinTextCard(act.label, act.code)
                    Toast.makeText(this, "Pinned floating card", Toast.LENGTH_SHORT).show()
                } else {
                    getSystemService(ClipboardManager::class.java)
                        ?.setPrimaryClip(ClipData.newPlainText(act.label, act.code))
                    Toast.makeText(
                        this,
                        "Copied ${act.code} (enable Display Over Other Apps to pin)",
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
            is ClipboardIntentAction.ShowQr -> {
                showHomeQrDialog(
                    title = if (act.isWifi) "Wi-Fi QR Code" else "Clipboard QR Code",
                    content = act.content
                )
            }
        }
    }

    private fun showHomeQrDialog(title: String, content: String) {
        val matrix = QrCodeEncoder.encode(content)
        if (matrix == null) {
            Toast.makeText(this, "Text too long for QR code", Toast.LENGTH_SHORT).show()
            return
        }
        val bmp = QrCodeEncoder.renderBitmap(matrix, dp(220))
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(16), dp(20), dp(8))
        }
        val img = ImageView(this).apply {
            setImageBitmap(bmp)
            setBackgroundColor(android.graphics.Color.WHITE)
            setPadding(dp(8), dp(8), dp(8), dp(8))
        }
        val preview = TextView(this).apply {
            text = content
            textSize = 12f
            maxLines = 2
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, 0)
        }
        container.addView(img, LinearLayout.LayoutParams(dp(220), dp(220)))
        container.addView(preview)
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("Done", null)
            .setNeutralButton("Copy") { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(title, content))
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            }
            .create()
        dialog.setOnDismissListener {
            img.setImageDrawable(null)
            if (!bmp.isRecycled) bmp.recycle()
        }
        dialog.show()
    }

    private fun handlePlacePassClick(card: SmartspaceCard.PlacePassCard) {
        openPlaceCard(card.match.card)
    }

    private fun openPlaceCard(place: InstantPlaceCard) {
        when (place.actionType) {
            PlaceCardActionType.APP -> {
                val pkg = place.targetPackage.trim()
                if (pkg.isNotEmpty() && place.targetShortcutId.isNotBlank()) {
                    if (graph.appLauncher.launchPackageShortcut(pkg, place.targetShortcutId)) {
                        return
                    }
                }
                val entry = graph.catalog.snapshot.value.apps.firstOrNull { it.key.packageName == pkg }
                if (entry != null) {
                    graph.appLauncher.launch(entry)
                } else if (pkg.isNotEmpty()) {
                    val launched = runCatching {
                        val intent = packageManager.getLaunchIntentForPackage(pkg)
                            ?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) ?: return@runCatching false
                        startActivity(intent)
                        true
                    }.getOrDefault(false)
                    if (!launched) {
                        Toast.makeText(this, "App not installed: $pkg", Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(this, "No app configured for ${place.name}", Toast.LENGTH_SHORT).show()
                }
            }
            PlaceCardActionType.QR_TEXT -> {
                if (place.qrContent.isBlank()) {
                    Toast.makeText(this, "No QR text saved for ${place.name}", Toast.LENGTH_SHORT).show()
                    return
                }
                showFullBrightnessPassDialog(
                    title = place.name,
                    subtitle = place.subtitle.ifBlank { "Offline Full-Brightness Pass" },
                    qrContent = place.qrContent
                )
            }
            PlaceCardActionType.PASS_IMAGE -> {
                if (place.passImageFileName.isNullOrBlank()) {
                    Toast.makeText(this, "No pass image saved for ${place.name}", Toast.LENGTH_SHORT).show()
                    return
                }
                showFullBrightnessPassDialog(
                    title = place.name,
                    subtitle = place.subtitle.ifBlank { "Offline Full-Brightness Pass" },
                    imageFileName = place.passImageFileName
                )
            }
        }
    }

    private fun handlePickupCodeClick(card: SmartspaceCard.PickupCodeCard) {
        val item: PickupCodeItem = card.item
        showFullBrightnessPassDialog(
            title = "${item.appLabel} • ${item.kindLabel}",
            subtitle = item.summary,
            qrContent = item.code,
            giantCode = item.code
        )
    }

    private fun showFullBrightnessPassDialog(
        title: String,
        subtitle: String = "",
        qrContent: String? = null,
        imageFileName: String? = null,
        imageUri: Uri? = null,
        giantCode: String? = null
    ) {
        val palette = OrbitTheme.resolve(this)
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(20), dp(16), dp(20), dp(10))
        }
        if (subtitle.isNotBlank()) {
            container.addView(TextView(this).apply {
                text = subtitle
                textSize = 13f
                setTextColor(palette.onSurfaceVariant)
                gravity = Gravity.CENTER
                setPadding(0, 0, 0, dp(10))
            })
        }
        if (!giantCode.isNullOrBlank()) {
            container.addView(TextView(this).apply {
                text = giantCode
                textSize = 34f
                typeface = Typeface.create("monospace", Typeface.BOLD)
                letterSpacing = 0.08f
                setTextColor(palette.onSurface)
                gravity = Gravity.CENTER
                setPadding(dp(12), dp(8), dp(12), dp(12))
            })
        }

        var qrBitmap: Bitmap? = null
        if (!qrContent.isNullOrBlank()) {
            val matrix = QrCodeEncoder.encode(qrContent)
            if (matrix != null) {
                qrBitmap = QrCodeEncoder.renderBitmap(matrix, dp(220))
            }
        }
        val qrImage = if (qrBitmap != null) {
            ImageView(this).apply {
                setImageBitmap(qrBitmap)
                setBackgroundColor(android.graphics.Color.WHITE)
                setPadding(dp(8), dp(8), dp(8), dp(8))
            }.also { iv ->
                container.addView(iv, LinearLayout.LayoutParams(dp(220), dp(220)))
            }
        } else {
            null
        }

        var passBitmap: Bitmap? = null
        val passImageView = if (!imageFileName.isNullOrBlank() || imageUri != null) {
            ImageView(this).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
            }.also { iv ->
                container.addView(
                    iv,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320)).apply {
                        topMargin = if (qrImage != null) dp(10) else 0
                    }
                )
            }
        } else {
            null
        }

        val copyValue = giantCode ?: qrContent
        val builder = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(container)
            .setPositiveButton("Done", null)
        if (!copyValue.isNullOrBlank()) {
            builder.setNeutralButton("Copy") { _, _ ->
                getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText(title, copyValue))
                Toast.makeText(this, "Copied $copyValue", Toast.LENGTH_SHORT).show()
            }
        }
        val dialog = builder.create()
        dialog.window?.let { win ->
            val attrs = win.attributes
            attrs.screenBrightness = 1.0f
            win.attributes = attrs
        }
        if (passImageView != null) {
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    when {
                        !imageFileName.isNullOrBlank() -> PlacePassStore.loadPassBitmap(this@LauncherActivity, imageFileName, maxPx = 1200)
                        imageUri != null -> ScreenshotHelper.loadThumbnail(this@LauncherActivity, imageUri, maxPx = 1200)
                        else -> null
                    }
                }
                if (bmp != null && dialog.isShowing) {
                    passBitmap = bmp
                    passImageView.setImageBitmap(bmp)
                } else if (bmp != null && !bmp.isRecycled) {
                    bmp.recycle()
                }
            }
        }
        dialog.setOnDismissListener {
            qrImage?.setImageDrawable(null)
            passImageView?.setImageDrawable(null)
            qrBitmap?.takeIf { !it.isRecycled }?.recycle()
            passBitmap?.takeIf { !it.isRecycled }?.recycle()
            qrBitmap = null
            passBitmap = null
        }
        dialog.show()
    }

    private fun showScreenshotRadarSheet(item: FreshScreenshotItem) {
        val palette = OrbitTheme.resolve(this)
        val uri = runCatching { Uri.parse(item.uriString) }.getOrNull() ?: return
        var previewBmp: Bitmap? = null
        var previewView: ImageView? = null

        val sheet = OrbitUi.createBottomSheet(
            context = this,
            palette = palette,
            title = "Recent Screenshot",
            subtitle = item.displayName
        ) { dialog, col ->
            fun dpLocal(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

            val img = ImageView(this).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, dpLocal(16).toFloat())
                    }
                }
                clipToOutline = true
            }
            previewView = img
            col.addView(img, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dpLocal(180)).apply {
                bottomMargin = dpLocal(10)
            })
            lifecycleScope.launch {
                val bmp = withContext(Dispatchers.IO) {
                    ScreenshotHelper.loadThumbnail(this@LauncherActivity, uri, maxPx = 640)
                }
                if (bmp != null && dialog.isShowing) {
                    previewBmp = bmp
                    img.setImageBitmap(bmp)
                } else if (bmp != null && !bmp.isRecycled) {
                    bmp.recycle()
                }
            }

            col.addView(
                OrbitUi.sheetActionRow(
                    context = this,
                    palette = palette,
                    iconRes = R.drawable.ic_qr_code,
                    title = "Show Full Brightness",
                    subtitle = "Instant max-brightness view for scanners & doors",
                    pos = OrbitUi.SegmentPos.TOP,
                    tintPrimary = true
                ) {
                    dialog.dismiss()
                    showFullBrightnessPassDialog(
                        title = item.displayName,
                        imageUri = uri
                    )
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = this,
                    palette = palette,
                    iconRes = R.drawable.ic_pin,
                    title = "Save as Instant Place Pass",
                    subtitle = "Auto-show when nearby or before Calendar events",
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    dialog.dismiss()
                    showSaveScreenshotAsPlacePassDialog(uri, item.displayName)
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = this,
                    palette = palette,
                    iconRes = R.drawable.ic_copy,
                    title = "Copy Screenshot",
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    lifecycleScope.launch {
                        val copied = withContext(Dispatchers.IO) {
                            ScreenshotHelper.copyScreenshotToClipboard(this@LauncherActivity, uri)
                        }
                        Toast.makeText(
                            this@LauncherActivity,
                            if (copied) "Screenshot copied" else "Copy failed",
                            Toast.LENGTH_SHORT
                        ).show()
                        dialog.dismiss()
                    }
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = this,
                    palette = palette,
                    iconRes = R.drawable.ic_share,
                    title = "Share Screenshot",
                    pos = OrbitUi.SegmentPos.MIDDLE
                ) {
                    lifecycleScope.launch {
                        val shareUri = withContext(Dispatchers.IO) {
                            ScreenshotHelper.prepareShareableUri(this@LauncherActivity, uri)
                        }
                        dialog.dismiss()
                        if (shareUri != null) {
                            ShareHelper.shareImageUri(this@LauncherActivity, shareUri)
                        } else {
                            Toast.makeText(this@LauncherActivity, "Unable to prepare share", Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            )
            col.addView(
                OrbitUi.sheetActionRow(
                    context = this,
                    palette = palette,
                    iconRes = R.drawable.ic_delete,
                    title = "Delete Screenshot",
                    subtitle = "Clear screenshot from gallery",
                    pos = OrbitUi.SegmentPos.BOTTOM,
                    bottomMarginDp = 0
                ) {
                    dialog.dismiss()
                    lifecycleScope.launch {
                        val silentDeleted = withContext(Dispatchers.IO) {
                            ScreenshotHelper.trySilentDelete(this@LauncherActivity, uri)
                        }
                        graph.screenshotRadarSource.onScreenshotDeleted(item.mediaId)
                        if (silentDeleted) {
                            Toast.makeText(this@LauncherActivity, "Screenshot deleted", Toast.LENGTH_SHORT).show()
                        } else {
                            startActivity(
                                Intent(this@LauncherActivity, ScreenshotDeleteActivity::class.java).apply {
                                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    putExtra(ScreenshotActionReceiver.EXTRA_URI, uri.toString())
                                }
                            )
                        }
                    }
                }
            )
        }
        sheet.setOnDismissListener {
            previewView?.setImageDrawable(null)
            previewBmp?.takeIf { !it.isRecycled }?.recycle()
            previewBmp = null
        }
        sheet.show()
    }

    private fun showSaveScreenshotAsPlacePassDialog(uri: Uri, defaultTitle: String) {
        val nameInput = EditText(this).apply {
            hint = "Place name (e.g. Ace Pickleball, Concert)"
            setText(defaultTitle.removeSuffix(".png").removeSuffix(".jpg"))
            isSingleLine = true
        }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), dp(4))
            addView(nameInput)
        }
        AlertDialog.Builder(this)
            .setTitle("Save as Instant Place Pass")
            .setMessage("Saves this image offline and attaches your current passive location if available.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                val cleanName = nameInput.text?.toString()?.trim().orEmpty().ifBlank { "My Place Pass" }
                val cardId = java.util.UUID.randomUUID().toString()
                val loc = InstantPlaceCardEngine.readPassiveLocation(this)
                lifecycleScope.launch {
                    val savedFile = withContext(Dispatchers.IO) {
                        PlacePassStore.savePassImageFromUri(this@LauncherActivity, cardId, uri)
                    }
                    if (savedFile != null) {
                        graph.store.upsertPlaceCard(
                            InstantPlaceCard(
                                id = cardId,
                                name = cleanName,
                                subtitle = if (loc != null) "Location linked" else "Calendar / Manual pass",
                                latitude = loc?.latitude,
                                longitude = loc?.longitude,
                                actionType = PlaceCardActionType.PASS_IMAGE,
                                passImageFileName = savedFile
                            )
                        )
                        graph.smartspace.refreshPassiveLocation()
                        Toast.makeText(this@LauncherActivity, "Saved Place Pass: $cleanName", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(this@LauncherActivity, "Failed to save pass image", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun handleGhostActionClick(card: SmartspaceCard.GhostActionCard) {
        val brief = card.brief
        when (brief.kind) {
            GhostContextKind.TRAVEL_EVENT -> {
                val linked = brief.linkedPlaceCardId?.let { targetId ->
                    graph.store.placeCards.value.firstOrNull { it.id == targetId }
                }
                if (linked != null) {
                    openPlaceCard(linked)
                } else if (brief.eventId != null) {
                    openCalendarEventById(brief.eventId)
                }
            }
            GhostContextKind.AUDIO_CONNECTED -> {
                val apps = graph.catalog.snapshot.value.apps
                val recentAudio = graph.store.recentLaunches.value.firstNotNullOfOrNull { keyStr ->
                    apps.firstOrNull { it.key.storageKey == keyStr && it.isAudioApp }
                } ?: apps.firstOrNull { it.isAudioApp }
                if (recentAudio != null) {
                    graph.appLauncher.launch(recentAudio)
                } else {
                    val am = getSystemService(AudioManager::class.java)
                    am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_MEDIA_PLAY))
                    am?.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_MEDIA_PLAY))
                }
            }
            GhostContextKind.WORK_FOCUS -> {
                if (graph.store.prefs.value.showFeedPage) {
                    pager.setCurrentItem(0, true)
                }
            }
        }
    }

    private fun openCalendarEventById(eventId: Long) {
        runCatching {
            val uri = CalendarContract.Events.CONTENT_URI.buildUpon().appendPath(eventId.toString()).build()
            startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure {
            runCatching {
                val uri = CalendarContract.CONTENT_URI.buildUpon().appendPath("time").build()
                startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    private data class RenderPayload(
        val prefs: OrbitPrefs,
        val layout: OrbitLayout,
        val catalog: CatalogSnapshot,
        val badges: Map<String, Int>,
        val counts: Map<String, Int>,
        val recentLaunches: List<String>,
        val routineStats: Map<String, AppRoutineHistogram>
    )

    private companion object {
        const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        const val HOME_SETTLE_DELAY_MS = 240L
        const val PIXEL_WEATHER_PACKAGE = "com.google.android.apps.weather"
        const val PREF_SMART_STACK_OVERRIDES = "orbit_smart_stack_overrides"
        const val KEY_SMART_STACK_OVERRIDES = "overrides_json_v1"
    }
}
