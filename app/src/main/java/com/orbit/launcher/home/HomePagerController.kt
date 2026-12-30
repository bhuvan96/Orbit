package com.orbit.launcher.home

import android.content.Context
import android.graphics.Rect
import android.view.HapticFeedbackConstants
import android.view.View
import android.widget.LinearLayout
import android.widget.Toast
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.orbit.launcher.AppGraph
import com.orbit.launcher.EditCarouselSlotMath
import com.orbit.launcher.EditModeBottomBar
import com.orbit.launcher.HomeGestureDispatcher
import com.orbit.launcher.OrbitPagerAdapter
import com.orbit.launcher.PagerSlot
import com.orbit.launcher.R
import com.orbit.launcher.core.HomeGestureSlot
import com.orbit.launcher.core.HomePage
import com.orbit.launcher.core.HomeWidgetItem
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.WallpaperDepthEngine
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.edge.ClipboardIntentResolver
import com.orbit.launcher.keepactive.KeepActiveService
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartCheckInPrompt
import com.orbit.launcher.smartspace.SmartspaceActionSheetCoordinator
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import com.orbit.launcher.widgets.LauncherWidgetCoordinator
import com.orbit.launcher.widgets.PopupWidgetOverlay
import com.orbit.launcher.widgets.WidgetStackView
import com.orbit.launcher.workspace.AnchoredQuickPopup
import com.orbit.launcher.workspace.AppDrawerSheet
import com.orbit.launcher.workspace.EditAddPageCardView
import com.orbit.launcher.workspace.FeedPaneView
import com.orbit.launcher.workspace.HomeCockpitView
import com.orbit.launcher.workspace.PageIndicatorView
import com.orbit.launcher.workspace.SmartFolderResolution
import com.orbit.launcher.workspace.WorkspaceActionsCoordinator
import com.orbit.launcher.workspace.WorkspaceDragController
import kotlinx.coroutines.launch
import java.util.UUID
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Manages the horizontal launcher [ViewPager2], page adapter slots, edit-mode carousel
 * geometry, page indicator scrubbing, and creation/binding of [HomeCockpitView] pages.
 */
internal class HomePagerController(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val graph: AppGraph,
    private val pager: ViewPager2,
    private val feedPane: FeedPaneView,
    private val drawerSheet: AppDrawerSheet,
    private val bottomChrome: LinearLayout,
    private val editBottomBar: EditModeBottomBar,
    private val editAddPageCard: EditAddPageCardView,
    private val pageIndicatorView: PageIndicatorView,
    private val onAppSwipeUp: (com.orbit.launcher.apps.AppEntry, View) -> Unit,
    private val anchoredQuickPopup: AnchoredQuickPopup,
    private val widgetCoordinator: LauncherWidgetCoordinator,
    private val workspaceActions: WorkspaceActionsCoordinator,
    private val smartspaceActionSheets: SmartspaceActionSheetCoordinator,
    private val gestureDispatcher: HomeGestureDispatcher,
    private val smartStackController: SmartStackController,
    private val mindfulLaunchGate: MindfulLaunchGate,
    private val wallpaperDepthEngineProvider: () -> WallpaperDepthEngine?,
    private val dragControllerProvider: () -> WorkspaceDragController?,
    private val editBatchControllerProvider: () -> HomeEditBatchController?,
    private val resolveSmartFolder: (SmartFolderMode) -> SmartFolderResolution,
    private val openFolderOverlay: (WorkspaceItem.Folder, View) -> Unit,
    private val openDrawerSheet: () -> Unit,
    private val openSmartspaceNotificationExpansion: (String, Rect) -> Unit,
    private val showAnchoredItemPopup: (WorkspaceItem, com.orbit.launcher.apps.AppEntry?, View, Boolean, Int) -> Unit,
    private val showAnchoredWidgetPopup: (HomeWidgetItem, WidgetStackView, Int) -> Unit,
    private val latestSmartspaceCards: () -> List<SmartspaceCard>,
    private val latestSmartCheckIn: () -> SmartCheckInPrompt?,
    private val lastTopInset: () -> Int,
    private val lastBottomInset: () -> Int,
    private val bottomChromeHeight: () -> Int,
    private val computeEditBottomReservedPx: () -> Int,
    private val applyHomeInsetsToAll: () -> Unit,
    private val flushFeedDataIfNeeded: () -> Unit,
    private val syncSmartspaceTimerHostActive: () -> Unit,
    private val updateBottomChromeForEditMode: () -> Unit,
    private val updateHomeGestureExclusion: () -> Unit,
    private val onUserWorkspaceInteraction: () -> Unit = {}
) {
    val pagerAdapter = OrbitPagerAdapter()
    val homePageViews = LinkedHashMap<String, HomeCockpitView>()
    var feedPageEnabled: Boolean = true
        private set
    var trailingAddCardActive: Boolean = false
        private set
    var currentPagerPageIds: List<String> = emptyList()
        private set
    var currentHomePageCount: Int = 1
        private set

    private var indicatorScrubActive: Boolean = false
    private var lastScrubPageFloat: Float = 0f
    private var isUpdatingPagerSlots: Boolean = false

    private fun updateRememberedActiveHomePage(position: Int) {
        val homeStart = if (feedPageEnabled) 1 else 0
        graph.lastActiveHomePageId = currentPagerPageIds.getOrNull(position - homeStart)
    }

    fun setupPager(
        showFeed: Boolean,
        pages: List<HomePage>,
        jumpToHome: Boolean = false,
        preferredPageId: String? = null
    ) {
        val pageIds = pages.map { it.id }
        val wantTrailingAdd = EditCarouselSlotMath.shouldShowTrailingAddCard(
            inEditMode = homePageViews.values.any { it.isEditMode() },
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

        homePageViews.keys.retainAll(pageIds.toSet())

        val nextSlots = ArrayList<PagerSlot>(pages.size + 2)
        if (showFeed) nextSlots += PagerSlot(EditCarouselSlotMath.FEED_SLOT_ID, feedPane)
        pages.forEachIndexed { idx, p -> nextSlots += PagerSlot(p.id, obtainHomePageView(p, idx)) }
        if (wantTrailingAdd) {
            nextSlots += PagerSlot(EditCarouselSlotMath.ADD_PAGE_SLOT_ID, editAddPageCard)
        }

        val homeStart = EditCarouselSlotMath.homeStartIndex(showFeed)
        val primaryIdx = graph.store.layout.value.primaryPageIndex().coerceIn(0, pages.lastIndex.coerceAtLeast(0))
        val preferredIdx = preferredPageId?.let { id -> pages.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
        val targetPos = when {
            preferredIdx != null -> homeStart + preferredIdx
            jumpToHome -> homeStart + primaryIdx
            wasOnFeed && showFeed -> 0
            else -> {
                val anchoredIdx = prevPageId?.let { id -> pageIds.indexOf(id).takeIf { it >= 0 } }
                val prevHomeIdx = anchoredIdx
                    ?: (prevItem - if (wasFeedEnabled) 1 else 0).coerceIn(0, pages.lastIndex)
                homeStart + prevHomeIdx
            }
        }
        isUpdatingPagerSlots = true
        try {
            pagerAdapter.submitPages(nextSlots)
            if (pager.currentItem != targetPos) {
                pager.setCurrentItem(targetPos, false)
            }
        } finally {
            isUpdatingPagerSlots = false
        }
        updateRememberedActiveHomePage(targetPos)
        pageIndicatorView.setState(pages.size, (targetPos - homeStart).coerceIn(0, (pages.size - 1).coerceAtLeast(0)))
        applyHomeInsetsToAll()
        feedPane.applySystemInsets(lastTopInset(), lastBottomInset())
        drawerSheet.applySystemInsets(lastTopInset(), lastBottomInset())
        syncEditCardMetadata()
        updateHomeGestureExclusion()
    }

    fun currentHomePageIndex(): Int {
        val homeStart = if (feedPageEnabled) 1 else 0
        return (pager.currentItem - homeStart).coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
    }

    fun isFeedVisibleNow(): Boolean = feedPageEnabled && pager.currentItem == 0

    fun primaryPageView(): HomeCockpitView? {
        val primaryIdx = graph.store.layout.value.primaryPageIndex()
        return currentPagerPageIds.getOrNull(primaryIdx)?.let { homePageViews[it] }
            ?: homePageViews.values.firstOrNull()
    }

    fun openFeedPage() {
        if (feedPageEnabled) {
            pager.setCurrentItem(0, true)
        } else {
            Toast.makeText(
                context,
                R.string.ws_enable_dashboard_feed_in_settings_smartspace,
                Toast.LENGTH_SHORT
            ).show()
        }
    }

    fun updateHomePageCount(count: Int) {
        currentHomePageCount = count
    }

    fun snapPagerToCurrentItem() {
        val rv = pager.getChildAt(0) as? RecyclerView ?: return
        val count = pagerAdapter.itemCount
        if (count <= 0) return
        val target = pager.currentItem.coerceIn(0, count - 1)
        rv.stopScroll()
        (rv.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(target, 0)
            ?: rv.scrollToPosition(target)
        if (homePageViews.values.none { it.isEditMode() }) {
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

    fun applyEditCarouselMode(enabled: Boolean) {
        val rv = pager.getChildAt(0) as? RecyclerView
        rv?.stopScroll()
        if (enabled) {
            val availW = pager.width.takeIf { it > 0 } ?: context.resources.displayMetrics.widthPixels
            val peekPadding = (availW * 0.11f).roundToInt().coerceIn(context.dp(34), context.dp(58))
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
            val gapShiftPx = context.dp(8).toFloat()
            pager.setPageTransformer { page, position ->
                val absPos = abs(position).coerceIn(0f, 1.5f)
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

    fun syncEditCardMetadata() {
        val pages = graph.store.layout.value.effectivePages()
        val total = pages.size.coerceAtLeast(1)
        val homeStart = EditCarouselSlotMath.homeStartIndex(feedPageEnabled)
        val activeSlot = pager.currentItem
        pages.forEachIndexed { idx, p ->
            val focused = (homeStart + idx == activeSlot)
            homePageViews[p.id]?.setEditCardMeta(pageIndex = idx, totalPages = total, focused = focused)
        }
    }

    fun wirePageIndicatorScrubbing() {
        pageIndicatorView.onPageSelected = { homeIdx ->
            onUserWorkspaceInteraction()
            val targetPos = (if (feedPageEnabled) 1 else 0) + homeIdx.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
            pager.setCurrentItem(targetPos, true)
        }
        pageIndicatorView.onScrubStart = {
            onUserWorkspaceInteraction()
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
            if (pager.isFakeDragging) pager.endFakeDrag()
            indicatorScrubActive = false
            if (commitPage && currentHomePageCount > 1) {
                val safeHome = targetPage.coerceIn(0, (currentHomePageCount - 1).coerceAtLeast(0))
                pager.setCurrentItem((if (feedPageEnabled) 1 else 0) + safeHome, true)
                syncEditCardMetadata()
            }
        }
    }

    fun registerPageChangeCallback() {
        pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageScrolled(position: Int, positionOffset: Float, positionOffsetPixels: Int) {
                wallpaperDepthEngineProvider()?.onPageScrolled(position, positionOffset, pagerAdapter.itemCount)
                if (!feedPageEnabled) {
                    bottomChrome.visibility = View.VISIBLE
                    bottomChrome.alpha = 1f
                    bottomChrome.translationY = 0f
                    return
                }
                if (position == 0) {
                    bottomChrome.visibility = if (positionOffset > 0.02f) View.VISIBLE else View.INVISIBLE
                    bottomChrome.alpha = positionOffset
                    bottomChrome.translationY = (1f - positionOffset) * context.dp(56)
                } else {
                    bottomChrome.visibility = View.VISIBLE
                    bottomChrome.alpha = 1f
                    bottomChrome.translationY = 0f
                }
            }

            override fun onPageSelected(position: Int) {
                if (!isUpdatingPagerSlots) {
                    updateRememberedActiveHomePage(position)
                }
                val homeStart = if (feedPageEnabled) 1 else 0
                if (feedPageEnabled && position == 0) {
                    flushFeedDataIfNeeded()
                    graph.smartspace.audioOutputSource.acquireUiDiscovery("feed")
                    graph.smartspace.mediaSource.setArtDecodingEnabled(true)
                    feedPane.onFeedVisible()
                } else {
                    graph.smartspace.audioOutputSource.releaseUiDiscovery("feed")
                    graph.smartspace.mediaSource.setArtDecodingEnabled(false)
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
                        onUserWorkspaceInteraction()
                        PlatformCapabilities.requestHighRefreshRate(pager)
                        homePageViews.values.forEach { it.cancelAllPendingTouches() }
                    }
                    ViewPager2.SCROLL_STATE_SETTLING -> PlatformCapabilities.requestHighRefreshRate(pager)
                    ViewPager2.SCROLL_STATE_IDLE -> {
                        PlatformCapabilities.clearRefreshRateHint(pager)
                        dragControllerProvider()?.onPagerSettled()
                    }
                }
            }
        })
    }

    fun obtainHomePageView(page: HomePage, index: Int): HomeCockpitView {
        val isPrimary = index == graph.store.layout.value.primaryPageIndex()
        val existing = homePageViews[page.id]
        if (existing != null) {
            existing.setPrimaryPage(isPrimary)
            return existing
        }

        val view = HomeCockpitView(context, isPrimaryPage = isPrimary)
        view.attachWidgetHost(graph.widgetHost, graph.widgetManager)
        view.smartFolderResolver = resolveSmartFolder
        view.applyPalette(OrbitTheme.resolve(context))
        wireSmartspaceCallbacks(view)
        wirePageInteractionCallbacks(view, page)

        val currentPrefs = graph.store.prefs.value
        view.setSmartspacePosition(currentPrefs.smartspacePosition)
        if (isPrimary) {
            view.submitSmartspace(latestSmartspaceCards())
            view.submitSmartCheckIn(latestSmartCheckIn())
        }

        val reservedBottom = maxOf(bottomChromeHeight(), lastBottomInset() + context.dp(164)) + context.dp(22)
        view.applySystemInsets(lastTopInset(), reservedBottom, lastBottomInset(), computeEditBottomReservedPx())
        editBatchControllerProvider()?.let { view.setUndoRedoState(it.canUndo(), it.canRedo()) }
        if (homePageViews.values.any { it.isEditMode() }) {
            view.setEditMode(true)
        }
        view.renderPage(
            page = page,
            layout = graph.store.layout.value,
            catalog = graph.catalog,
            iconPipeline = graph.iconPipeline,
            prefs = currentPrefs,
            badges = OrbitNotificationListener.snapshot.value.badgeCounts
        )
        homePageViews[page.id] = view
        return view
    }

    private fun wireSmartspaceCallbacks(view: HomeCockpitView) {
        val ss = view.smartspaceView
        ss.onMediaToggle = { graph.smartspace.mediaSource.playPause() }
        ss.onMediaNext = { graph.smartspace.mediaSource.next() }
        ss.onOpenAudioOutput = { workspaceActions.openAudioSheet() }
        ss.onCancelMindfulTimer = { pkg -> graph.mindfulTimer.cancelSession(pkg) }
        ss.onStopKeepActive = { KeepActiveService.stop(context) }
        ss.onResumeKeepActive = { KeepActiveService.resumeApp(context) }
        ss.onExtendKeepActive = { KeepActiveService.extend10m(context) }
        ss.onExpandAppNotifications = { pkg, anchorRectInWindow ->
            openSmartspaceNotificationExpansion(pkg, anchorRectInWindow)
        }
        ss.onTogglePinnedNoteDone = { id -> graph.store.toggleNoteDone(id) }
        ss.onUnpinNote = { id -> graph.store.toggleNotePinned(id) }
        ss.onOpenWeather = { smartspaceActionSheets.openPixelWeather() }
        ss.onRefreshWeather = {
            lifecycleOwner.lifecycleScope.launch {
                val ok = graph.onlineFeaturesEngine.refreshWeatherIfNeeded(force = true)
                Toast.makeText(
                    context,
                    if (ok) "Weather updated" else "Weather up to date or offline",
                    Toast.LENGTH_SHORT
                ).show()
            }
        }
        ss.onToggleFocusTimerPause = { graph.focusTimer.togglePause() }
        ss.onExtendFocusTimer = { graph.focusTimer.extendBy() }
        ss.onStopFocusTimer = { graph.focusTimer.stop() }
        ss.onNextFocusTimerPhase = { graph.focusTimer.startNextPomodoroPhase() }
        ss.onParkedCarClick = { smartspaceActionSheets.showParkedCarSheet() }
        ss.onParkedCarClear = { graph.parkedCarController.clearParkedSession() }
        ss.onClipboardAction = { card -> smartspaceActionSheets.handleClipboardIntentFromHome(card) }
        ss.onClipboardDismiss = { clipText -> graph.smartspace.dismissClipboardAction(clipText) }
        ss.onDepartureNavigate = { address ->
            if (!ClipboardIntentResolver.launchAddressNavigation(context, address)) {
                Toast.makeText(context, R.string.ws_no_maps_app_available, Toast.LENGTH_SHORT).show()
            }
        }
        ss.onDepartureDismiss = { triggerId -> graph.smartspace.dismissDepartureCard(triggerId) }
        ss.onPlacePassClick = { card -> smartspaceActionSheets.handlePlacePassClick(card) }
        ss.onPlacePassDismiss = { cardId -> graph.smartspace.dismissPlaceCard(cardId) }
        ss.onPickupCodeClick = { card -> smartspaceActionSheets.handlePickupCodeClick(card) }
        ss.onPickupCodeDismiss = { key -> graph.smartspace.dismissPickupCode(key) }
        ss.onScreenshotRadarClick = { card -> smartspaceActionSheets.showScreenshotRadarSheet(card.item) }
        ss.onScreenshotRadarDismiss = { mediaId -> graph.screenshotRadarSource.dismiss(mediaId) }
        ss.onGhostActionClick = { card -> smartspaceActionSheets.handleGhostActionClick(card) }
        ss.onGhostActionDismiss = { id -> graph.smartspace.dismissGhostAction(id) }
        view.smartCheckInStrip.onYesClick = { prompt -> mindfulLaunchGate.handleSmartCheckInYes(prompt, view) }
        view.smartCheckInStrip.onNoClick = { prompt -> mindfulLaunchGate.handleSmartCheckInNo(prompt) }
    }

    private fun wirePageInteractionCallbacks(view: HomeCockpitView, page: HomePage) {
        val pageIndexOrCurrent: () -> Int = {
            graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
                .takeIf { it >= 0 } ?: currentHomePageIndex()
        }
        val editBatch = { editBatchControllerProvider() }

        view.onOpenWidgetMenu = { widgetItem ->
            widgetCoordinator.showWidgetMenu(pageIndexOrCurrent(), widgetItem)
        }
        view.onCycleWidgetItem = { widgetItemId, nextIndex ->
            smartStackController.recordManualOverride(widgetItemId)
            val prefs = graph.store.prefs.value
            val pIdx = pageIndexOrCurrent()
            graph.store.updateLayout { cur ->
                val isPrim = pIdx == cur.primaryPageIndex()
                cur.withUpdatedPage(pIdx) { p ->
                    val rows = p.gridRows(isPrim, prefs.gridRows)
                    p.cycleWidgetInItem(widgetItemId, nextIndex, prefs.gridColumns.coerceIn(3, 6), rows)
                }
            }
        }
        view.onWidgetPlacementChanged = { placing ->
            pager.isUserInputEnabled = !placing && dragControllerProvider()?.isDragging != true
            val carouselActive = !placing && homePageViews.values.any { it.isEditMode() }
            if (carouselActive) {
                homePageViews.values.forEach { other ->
                    if (!other.isEditMode()) other.setEditMode(true)
                }
            }
            applyEditCarouselMode(carouselActive)
            if (carouselActive) {
                setupPager(feedPageEnabled, graph.store.layout.value.effectivePages(), false)
                syncEditCardMetadata()
            }
            updateBottomChromeForEditMode()
            updateHomeGestureExclusion()
        }
        view.onCommitWidgetPlacement = { placedWidget, _ ->
            val prefs = graph.store.prefs.value
            val pIdx = pageIndexOrCurrent()
            editBatch()?.updateLayoutWithEditUndo { cur ->
                val isPrim = pIdx == cur.primaryPageIndex()
                cur.withUpdatedPage(pIdx) { p ->
                    val cols = prefs.gridColumns.coerceIn(3, 6)
                    val rows = p.gridRows(isPrim, prefs.gridRows)
                    p.placeOrUpdateWidget(placedWidget, cols, rows)
                }.rebalanceOverflow(prefs.gridColumns, prefs.gridRows) { "page_${UUID.randomUUID()}" }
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
            editBatch()?.setHomeEditMode(page.id, true)
        }
        view.onRestorePendingWidget = { widgetItem ->
            widgetCoordinator.restorePendingWidgetItem(pageIndexOrCurrent(), widgetItem)
        }
        view.onAppClick = { entry, source -> mindfulLaunchGate.launchAppWithMindfulCheck(entry, source) }
        view.onAppSwipeUp = onAppSwipeUp
        view.onAppLongPress = { entry, _, _ -> workspaceActions.showAppActionMenu(entry) }
        view.onFolderClick = openFolderOverlay
        view.onFolderLongPress = { folder, _ -> workspaceActions.showFolderMenu(folder) }
        view.onShortcutClick = { shortcut, source -> graph.appLauncher.launchPinnedShortcut(shortcut, source) }
        view.onShortcutLongPress = { shortcut, _ -> workspaceActions.showShortcutMenu(shortcut) }
        view.onItemLongPressArmed = { item, entry, anchor ->
            showAnchoredItemPopup(item, entry, anchor, false, pageIndexOrCurrent())
        }
        view.onItemLongPressRelease = { anchoredQuickPopup.promoteToInteractive() }
        view.onWidgetLongPressArmed = { widgetItem, wv ->
            showAnchoredWidgetPopup(widgetItem, wv, pageIndexOrCurrent())
        }
        view.onWidgetLongPressRelease = { anchoredQuickPopup.promoteToInteractive() }
        view.onBeginExternalDrag = { item, tile, rawX, rawY, offsetX, offsetY ->
            anchoredQuickPopup.dismissImmediate()
            val srcIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (srcIdx >= 0) dragControllerProvider()?.beginDrag(srcIdx, item, tile, rawX, rawY, offsetX, offsetY) ?: false
            else false
        }
        view.onBeginLargeFolderDrag = { folder, folderView, rawX, rawY, offsetX, offsetY ->
            anchoredQuickPopup.dismissImmediate()
            val srcIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (srcIdx >= 0) dragControllerProvider()?.beginLargeFolderDrag(srcIdx, folder, folderView, rawX, rawY, offsetX, offsetY) ?: false
            else false
        }
        view.onBeginBatchDrag = { itemIds, leadTile, rawX, rawY, offsetX, offsetY ->
            anchoredQuickPopup.dismissImmediate()
            val srcIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (srcIdx >= 0) dragControllerProvider()?.beginBatchDrag(srcIdx, itemIds, leadTile, rawX, rawY, offsetX, offsetY) ?: false
            else false
        }
        view.onBeginWidgetDrag = { widgetItem, wv, rawX, rawY, offsetX, offsetY ->
            anchoredQuickPopup.dismissImmediate()
            val srcIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (srcIdx >= 0) dragControllerProvider()?.beginWidgetDrag(srcIdx, widgetItem, wv, rawX, rawY, offsetX, offsetY) ?: false
            else false
        }
        view.onBatchSelectionChanged = { selected -> editBottomBar.setBatchSelectionCount(selected.size) }
        view.isExternalDragActive = { dragControllerProvider()?.isDragging == true }
        view.onMergePreviewChanged = { active -> dragControllerProvider()?.setMergeVisualPreview(active) }
        view.onUndoClick = { editBatch()?.undoLastEdit() }
        view.onRedoClick = { editBatch()?.redoLastEdit() }
        view.onManagePagesClick = { editBatch()?.openPageManager() }
        view.onExitEditMode = { editBatch()?.exitAllEditModes() }
        view.onSetMainPageClick = {
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (pIdx >= 0) {
                editBatch()?.updateLayoutWithEditUndo { cur -> cur.setPrimaryHomePage(pIdx) }
                syncEditCardMetadata()
            }
        }
        view.onDeletePageClick = {
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (pIdx >= 0) editBatch()?.deleteHomePageSafely(pIdx)
        }
        view.onTapInactiveEditCard = {
            val pIdx = graph.store.layout.value.effectivePages().indexOfFirst { it.id == page.id }
            if (pIdx >= 0) {
                pager.setCurrentItem(EditCarouselSlotMath.homeStartIndex(feedPageEnabled) + pIdx, true)
            }
        }
        view.onEditModeChanged = { enabled ->
            if (enabled) {
                homePageViews.values.forEach { other ->
                    if (other !== view && !other.isEditMode()) other.setEditMode(true)
                }
                if (homePageViews.values.none { it.isInWidgetPlacementMode() }) {
                    applyEditCarouselMode(true)
                    setupPager(feedPageEnabled, graph.store.layout.value.effectivePages(), false)
                    syncEditCardMetadata()
                }
            }
            pager.isUserInputEnabled = dragControllerProvider()?.isDragging != true
            updateBottomChromeForEditMode()
            updateHomeGestureExclusion()
        }
        view.onRemoveItem = { item ->
            val pIdx = pageIndexOrCurrent()
            editBatch()?.updateLayoutWithEditUndo { cur ->
                cur.withUpdatedPage(pIdx) { p -> p.copy(items = p.items.filterNot { it.id == item.id }) }
            }
        }
    }
}
