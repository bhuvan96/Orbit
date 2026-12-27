package com.orbit.launcher.home

import android.content.Context
import android.os.Looper
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.orbit.launcher.AppGraph
import com.orbit.launcher.EditModeBottomBar
import com.orbit.launcher.HomeRenderAction
import com.orbit.launcher.HomeRenderKey
import com.orbit.launcher.HomeResumeFilter
import com.orbit.launcher.apps.CatalogSnapshot
import com.orbit.launcher.apps.IconRenderStyle
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.AppRoutineHistogram
import com.orbit.launcher.core.BlurEngine
import com.orbit.launcher.core.BlurStyle
import com.orbit.launcher.core.OrbitLayout
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.SmartAppPredictor
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.core.WallpaperDepthEngine
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartCheckInPrompt
import com.orbit.launcher.smartspace.SmartspaceCard
import com.orbit.launcher.smartspace.SmartspaceNotificationExpansionOverlay
import com.orbit.launcher.smartspace.hasExternalMediaAudioConnected
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import com.orbit.launcher.workspace.AppDrawerSheet
import com.orbit.launcher.workspace.DockView
import com.orbit.launcher.workspace.EditAddPageCardView
import com.orbit.launcher.workspace.FeedPaneView
import com.orbit.launcher.workspace.MindfulPauseOverlay
import com.orbit.launcher.workspace.OverlayCoordinator
import com.orbit.launcher.workspace.PageIndicatorView
import com.orbit.launcher.workspace.PageManagerOverlay
import com.orbit.launcher.workspace.WorkspaceDragController
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

internal data class RenderPayload(
    val prefs: OrbitPrefs,
    val layout: OrbitLayout,
    val catalog: CatalogSnapshot,
    val badges: Map<String, Int>,
    val counts: Map<String, Int>,
    val recentLaunches: List<String>,
    val routineStats: Map<String, AppRoutineHistogram>
)

/**
 * Observes reactive state flows while the host is STARTED, gates redundant re-renders
 * via [HomeResumeFilter], lazily flushes Drawer/Feed payloads, and applies theme palettes.
 */
internal class HomeStateBinder(
    private val context: Context,
    private val lifecycleOwner: LifecycleOwner,
    private val graph: AppGraph,
    private val pagerController: HomePagerController,
    private val dockCoordinator: DockSearchCoordinator,
    private val usageRecents: UsageRecentsController,
    private val smartStackController: SmartStackController,
    private val dockView: DockView,
    private val editBottomBar: EditModeBottomBar,
    private val editAddPageCard: EditAddPageCardView,
    private val pageIndicatorView: PageIndicatorView,
    private val feedPane: FeedPaneView,
    private val drawerSheet: AppDrawerSheet,
    private val pageManagerOverlay: PageManagerOverlay,
    private val mindfulPauseOverlay: MindfulPauseOverlay,
    private val smartspaceNotifOverlay: SmartspaceNotificationExpansionOverlay,
    private val blurEngine: BlurEngine,
    private val overlayCoordinator: OverlayCoordinator,
    private val wallpaperDepthEngineProvider: () -> WallpaperDepthEngine?,
    private val dragControllerProvider: () -> WorkspaceDragController?,
    private val homeResumeFilter: HomeResumeFilter,
    private val hasPendingGestureExclusion: () -> Boolean,
    private val isActivityAlive: () -> Boolean,
    private val updateHomeGestureExclusion: () -> Unit
) {
    var latestRenderPayload: RenderPayload? = null
        private set
    var latestSmartspaceCards: List<SmartspaceCard> = emptyList()
        private set
    var latestSmartCheckIn: SmartCheckInPrompt? = null
        private set

    var drawerDataDirty: Boolean = true
    var pageManagerDirty: Boolean = true
    var feedDataDirty: Boolean = true

    private var iconsPrewarmed: Boolean = false
    private var drawerIconsPrewarmed: Boolean = false
    private var lastScreenshotPrefEnabled: Boolean? = null
    private var lastBlurPrefEnabled: Boolean? = null
    private var lastBlurStylePref: BlurStyle? = null

    fun effectivePrefs(raw: OrbitPrefs): OrbitPrefs {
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

    fun rerenderDockAndFlagDrawerDirty() {
        latestRenderPayload?.let { payload ->
            dockCoordinator.renderDock(payload, dockCoordinator.filteredBadgesFor(payload))
            drawerDataDirty = true
        }
    }

    fun flushDrawerDataIfNeeded(force: Boolean) {
        if (!force && !drawerDataDirty) return
        val payload = latestRenderPayload ?: return
        drawerDataDirty = false
        val filteredBadges = dockCoordinator.filteredBadgesFor(payload)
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
            recentLaunches = usageRecents.mergedRecentLaunches(payload),
            routineStats = payload.routineStats,
            audioConnected = btConnected,
            audioAppPackages = audioPkgs
        )
    }

    fun flushFeedDataIfNeeded() {
        if (!feedDataDirty) return
        feedDataDirty = false
        latestRenderPayload?.let { payload ->
            val eff = effectivePrefs(payload.prefs)
            feedPane.updateFocusMode(eff.focusMode)
            feedPane.updateFeedWidget(payload.layout.feedWidgetId, payload.layout.pendingFeedWidget)
            feedPane.updateQuietDigest(
                OrbitNotificationListener.snapshot.value.notifications,
                eff,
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

    fun syncSmartspaceTimerHostActive() {
        val started = isActivityAlive() && lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val hasOverlay = overlayCoordinator.hasAnyOpen()
        val onFeed = pagerController.isFeedVisibleNow()
        val curHomeIdx = pagerController.currentHomePageIndex()
        val activePageId = pagerController.currentPagerPageIds.getOrNull(curHomeIdx)
        pagerController.homePageViews.forEach { (pageId, pageView) ->
            pageView.smartspaceView.setHostActive(started && !hasOverlay && !onFeed && pageId == activePageId)
        }
    }

    fun applyPaletteToAll(rerenderHomePages: Boolean = true) {
        val palette = OrbitTheme.resolve(context)
        val prefs = effectivePrefs(graph.store.prefs.value)
        val iconStyleChanged = graph.iconPipeline.updateStyle(IconRenderStyle.from(prefs, palette))
        pagerController.homePageViews.values.forEach { it.applyPalette(palette) }
        editAddPageCard.applyPalette(palette)
        dockView.applyPalette(palette)
        editBottomBar.applyPalette(palette)
        pageIndicatorView.applyPalette(palette)
        feedPane.applyPalette(palette)
        overlayCoordinator.applyThemeAndPalette(palette, prefs)
        dragControllerProvider()?.applyPalette(palette)
        if (iconStyleChanged && rerenderHomePages) {
            homeResumeFilter.invalidate()
            latestRenderPayload?.let { payload ->
                val eff = effectivePrefs(payload.prefs)
                val filteredBadges = dockCoordinator.filteredBadgesFor(payload)
                dockCoordinator.renderDock(payload, filteredBadges)
                payload.layout.effectivePages().forEachIndexed { idx, page ->
                    pagerController.obtainHomePageView(page, idx).renderPage(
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

    fun observeState() {
        applyPaletteToAll()

        lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    graph.store.awaitLoaded()
                    val hydratedRaw = graph.store.smartStackOverridesRaw.value
                    if (hydratedRaw.isNotBlank()) {
                        smartStackController.restoreFromStore(hydratedRaw)
                        smartStackController.scheduleExpiryForCurrentLayout()
                    }
                }
                launch { observeCorePayload() }
                launch { observeSmartspaceAndContext() }
                launch { observeFeedAndSystemSources() }
            }
        }
    }

    private suspend fun observeCorePayload() {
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
            val themePrefsChanged = OrbitTheme.configure(
                accentMode = payload.prefs.accentPaletteMode,
                labelContrast = payload.prefs.wallpaperLabelContrast
            )
            OrbitUi.applyFeedbackPrefs(
                hapticsEnabled = payload.prefs.hapticsEnabled,
                hapticIntensity = payload.prefs.hapticIntensity
            )
            OrbitUi.blurStyle = payload.prefs.blurStyle
            val currentPalette = OrbitTheme.resolve(context)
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
                hasHomePages = pagerController.homePageViews.isNotEmpty()
            )
            if (renderAction == HomeRenderAction.SKIP) return@collect
            if (renderAction == HomeRenderAction.DOCK_AND_DRAWER_ONLY) {
                homeResumeFilter.recordRendered(renderKey)
                if (payload.prefs.showRecentDockApp) {
                    dockCoordinator.renderDock(payload, dockCoordinator.filteredBadgesFor(payload))
                }
                drawerDataDirty = true
                if (drawerSheet.isOpen) flushDrawerDataIfNeeded(force = true)
                return@collect
            }

            val effPrefs = effectivePrefs(payload.prefs)
            val iconStyleChanged = graph.iconPipeline.updateStyle(
                IconRenderStyle.from(effPrefs, currentPalette)
            )
            val blurPrefChanged = lastBlurPrefEnabled != payload.prefs.blurEnabled ||
                lastBlurStylePref != payload.prefs.blurStyle
            lastBlurPrefEnabled = payload.prefs.blurEnabled
            lastBlurStylePref = payload.prefs.blurStyle
            val blurListenerNotified = blurEngine.setBlurConfig(
                enabled = payload.prefs.blurEnabled,
                style = payload.prefs.blurStyle
            )
            wallpaperDepthEngineProvider()?.let { depth ->
                depth.setParallaxEnabled(payload.prefs.wallpaperParallaxEnabled)
                depth.setZoomEnabled(payload.prefs.blurEnabled && payload.prefs.blurStyle != BlurStyle.SOLID)
            }
            if (themePrefsChanged || iconStyleChanged || (blurPrefChanged && !blurListenerNotified)) {
                overlayCoordinator.applyThemeAndPalette(currentPalette, effPrefs)
                pagerController.homePageViews.values.forEach { it.applyPalette(currentPalette) }
                dockView.applyPalette(currentPalette)
                pageIndicatorView.applyPalette(currentPalette)
                feedPane.applyPalette(currentPalette)
            }
            val pages = payload.layout.effectivePages()
            pagerController.updateHomePageCount(pages.size)
            pagerController.setupPager(payload.prefs.showFeedPage, pages, jumpToHome = false)

            val filteredBadges = dockCoordinator.filteredBadgesFor(payload)
            val primaryIdx = payload.layout.primaryPageIndex()
            dockCoordinator.renderDock(payload, filteredBadges)
            pages.forEachIndexed { idx, page ->
                val pageView = pagerController.obtainHomePageView(page, idx)
                pageView.setPrimaryPage(idx == primaryIdx)
                if (idx == primaryIdx) {
                    pageView.submitSmartspace(latestSmartspaceCards)
                    pageView.submitSmartCheckIn(latestSmartCheckIn)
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
            pageIndicatorView.setState(pages.size, pagerController.currentHomePageIndex())
            dockCoordinator.updateBottomChromeForEditMode()
            if (pageManagerOverlay.isOpen) {
                pageManagerDirty = false
                pageManagerOverlay.refresh(payload.layout, pagerController.currentHomePageIndex())
            } else {
                pageManagerDirty = true
            }
            if (!hasPendingGestureExclusion()) updateHomeGestureExclusion()

            drawerDataDirty = true
            if (drawerSheet.isOpen) flushDrawerDataIfNeeded(force = true)
            feedDataDirty = true
            if (pagerController.isFeedVisibleNow()) flushFeedDataIfNeeded()

            if (!iconsPrewarmed && payload.catalog.apps.isNotEmpty()) {
                iconsPrewarmed = true
                val dockKeys = payload.layout.dock.filterIsInstance<WorkspaceItem.App>().map { it.key }
                val pageKeys = pages.firstOrNull()?.items?.filterIsInstance<WorkspaceItem.App>()?.map { it.key }.orEmpty()
                val entries = (dockKeys + pageKeys).distinct().mapNotNull { graph.catalog.find(it) }
                graph.iconPipeline.prewarm(entries, context.dp(59))
                scheduleIdleDrawerIconPrewarm(payload)
            }
        }
    }

    private fun observeSmartspaceAndContext() {
        lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    graph.smartspace.cards.collect { cards ->
                        latestSmartspaceCards = cards
                        pagerController.primaryPageView()?.submitSmartspace(cards)
                        val depBrief = cards.filterIsInstance<SmartspaceCard.DepartureCard>().firstOrNull()?.brief
                        if (pagerController.isFeedVisibleNow()) {
                            feedPane.updateDepartureBrief(depBrief)
                        } else {
                            feedDataDirty = true
                        }
                        smartStackController.evaluate(animate = true)
                    }
                }
                launch {
                    graph.smartspace.smartCheckIn.collect { prompt ->
                        latestSmartCheckIn = prompt
                        pagerController.primaryPageView()?.submitSmartCheckIn(prompt)
                    }
                }
                launch {
                    graph.store.weatherCache.collect { smartStackController.evaluate(animate = true) }
                }
                launch {
                    graph.store.focusTimer.collect { session ->
                        if (pagerController.isFeedVisibleNow()) feedPane.updateFocusTimer(session) else feedDataDirty = true
                    }
                }
                launch {
                    graph.store.parkedCar.collect { session ->
                        if (pagerController.isFeedVisibleNow()) feedPane.updateParkedCar(session) else feedDataDirty = true
                    }
                }
                launch {
                    OrbitNotificationListener.snapshot.collect { snap ->
                        if (smartspaceNotifOverlay.isOpen) smartspaceNotifOverlay.updateSnapshot(snap)
                        if (pagerController.isFeedVisibleNow()) {
                            val eff = effectivePrefs(graph.store.prefs.value)
                            feedPane.updateQuietDigest(snap.notifications, eff, eff.focusMode)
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
                                val filteredBadges = dockCoordinator.filteredBadgesFor(payload)
                                val effPrefs = effectivePrefs(payload.prefs)
                                val primaryIdx = payload.layout.primaryPageIndex()
                                dockCoordinator.renderDock(payload, filteredBadges)
                                payload.layout.effectivePages().forEachIndexed { idx, page ->
                                    if (page.items.any { it is WorkspaceItem.Folder && it.smartMode == SmartFolderMode.UNREAD_NOW }) {
                                        val pageView = pagerController.obtainHomePageView(page, idx)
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
                            val filteredBadges = dockCoordinator.filteredBadgesFor(payload)
                            dockCoordinator.renderDock(payload, filteredBadges)
                            payload.layout.effectivePages().forEachIndexed { idx, page ->
                                pagerController.obtainHomePageView(page, idx).renderPage(
                                    page = page,
                                    layout = payload.layout,
                                    catalog = graph.catalog,
                                    iconPipeline = graph.iconPipeline,
                                    prefs = eff,
                                    badges = filteredBadges
                                )
                            }
                            drawerDataDirty = true
                            if (drawerSheet.isOpen) flushDrawerDataIfNeeded(force = true)
                            if (pagerController.isFeedVisibleNow()) {
                                feedPane.updateFocusMode(eff.focusMode)
                                feedPane.updateQuietDigest(
                                    OrbitNotificationListener.snapshot.value.notifications,
                                    eff,
                                    eff.focusMode
                                )
                            } else {
                                feedDataDirty = true
                            }
                        }
                        smartStackController.evaluate(animate = true)
                    }
                }
                launch {
                    combine(
                        graph.store.prefs.map { it.smartspacePosition }.distinctUntilChanged(),
                        graph.smartspace.dateTick
                    ) { pos, _ -> pos }.collect { pos ->
                        pagerController.homePageViews.values.forEach { it.setSmartspacePosition(pos) }
                        pagerController.primaryPageView()?.smartspaceView?.refreshDateHeader()
                    }
                }
            }
        }
    }

    private fun observeFeedAndSystemSources() {
        lifecycleOwner.lifecycleScope.launch {
            lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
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
                        if (pagerController.isFeedVisibleNow()) feedPane.updateAgenda(events) else feedDataDirty = true
                    }
                }
                launch {
                    graph.smartspace.mediaSource.media.collect { media ->
                        if (pagerController.isFeedVisibleNow()) feedPane.updateMedia(media) else feedDataDirty = true
                        val btConnected = graph.smartspace.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
                        if (homeResumeFilter.shouldRefreshDockForAudioOrMedia(btConnected, media?.packageName)) {
                            latestRenderPayload?.let { payload ->
                                dockCoordinator.renderDock(payload, dockCoordinator.filteredBadgesFor(payload))
                            }
                        }
                    }
                }
                launch {
                    graph.smartspace.bluetoothSource.devices.collect { bt ->
                        if (pagerController.isFeedVisibleNow()) feedPane.updateBluetooth(bt) else feedDataDirty = true
                    }
                }
                launch {
                    graph.smartspace.audioOutputSource.snapshot.collect { audio ->
                        if (pagerController.isFeedVisibleNow()) feedPane.updateAudioOutput(audio) else feedDataDirty = true
                        val btConnected = audio.hasExternalMediaAudioConnected()
                        val mediaPkg = graph.smartspace.mediaSource.media.value?.packageName
                        if (homeResumeFilter.shouldRefreshDockForAudioOrMedia(btConnected, mediaPkg)) {
                            latestRenderPayload?.let { payload ->
                                dockCoordinator.renderDock(payload, dockCoordinator.filteredBadgesFor(payload))
                                drawerDataDirty = true
                                if (drawerSheet.isOpen) flushDrawerDataIfNeeded(force = true)
                            }
                        }
                    }
                }
                launch {
                    graph.store.notes.collect { notes ->
                        if (pagerController.isFeedVisibleNow()) feedPane.updateNotes(notes) else feedDataDirty = true
                    }
                }
            }
        }
    }

    private fun scheduleIdleDrawerIconPrewarm(payload: RenderPayload) {
        if (drawerIconsPrewarmed || payload.catalog.apps.isEmpty()) return
        drawerIconsPrewarmed = true
        Looper.myQueue().addIdleHandler {
            val personal = payload.catalog.apps.filter {
                it.key.storageKey !in payload.prefs.hiddenApps && it.profile == ProfileKind.PERSONAL
            }
            val predicted = SmartAppPredictor.predict(
                candidates = personal,
                launchCounts = payload.counts,
                recentLaunches = payload.recentLaunches,
                routineStats = payload.routineStats,
                context = SmartAppPredictor.resolveContext(
                    nowMs = System.currentTimeMillis(),
                    audioConnected = graph.smartspace.audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
                ),
                limit = 5
            ).apps
            val firstViewport = personal.take(16)
            if (predicted.isNotEmpty()) graph.iconPipeline.prewarm(predicted, context.dp(44))
            if (firstViewport.isNotEmpty()) graph.iconPipeline.prewarm(firstViewport, context.dp(54))
            false
        }
    }
}
