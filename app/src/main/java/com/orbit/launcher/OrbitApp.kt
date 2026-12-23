package com.orbit.launcher

import android.app.Application
import android.appwidget.AppWidgetManager
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppLauncher
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.billing.OrbitBillingManager
import com.orbit.launcher.billing.OrbitProFeature
import com.orbit.launcher.billing.ProEntitlementManager
import com.orbit.launcher.edge.EdgeFlickController
import com.orbit.launcher.edge.EdgeHandleConfig
import com.orbit.launcher.core.NoteAttachmentStore
import com.orbit.launcher.core.OnlineFeaturesEngine
import com.orbit.launcher.core.OnlinePaletteAsyncProvider
import com.orbit.launcher.core.OrbitCapabilities
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.screenshot.ScreenshotRadarSource
import com.orbit.launcher.screenshot.ScreenshotWatcher
import com.orbit.launcher.search.ClipboardVault
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.ContactSearchProvider
import com.orbit.launcher.search.QuickCaptureStore
import com.orbit.launcher.search.ShortcutSearchProvider
import com.orbit.launcher.search.UniversalAppRouter
import com.orbit.launcher.keepactive.KeepActiveService
import com.orbit.launcher.mindful.CompulsiveCheckDetector
import com.orbit.launcher.mindful.MindfulTimerManager
import com.orbit.launcher.smartspace.AudioOutputSource
import com.orbit.launcher.smartspace.BluetoothBatterySource
import com.orbit.launcher.smartspace.CalendarSource
import com.orbit.launcher.smartspace.FocusTimerController
import com.orbit.launcher.smartspace.LocalSystemSignalsSource
import com.orbit.launcher.smartspace.MediaSource
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.ParkedCarController
import com.orbit.launcher.smartspace.SmartspaceEngine
import com.orbit.launcher.smartspace.hasExternalMediaAudioConnected
import com.orbit.launcher.widgets.OrbitWidgetHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class AppGraph(app: Application) {
    val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store = OrbitStore(app)
    val proEntitlement = ProEntitlementManager(store, processScope)
    val billingManager = OrbitBillingManager(app, proEntitlement, processScope)
    val catalog = AppCatalog(app)
    val shortcutSearchProvider = ShortcutSearchProvider(app, catalog)
    @Volatile
    var dynamicUtilityPackages: Set<String> = emptySet()

    private fun refreshDynamicUtilityPackagesAsync(app: Application) {
        processScope.launch(Dispatchers.IO) {
            dynamicUtilityPackages = UniversalAppRouter.resolveDefaultUtilityPackages(app)
        }
    }

    init {
        refreshDynamicUtilityPackagesAsync(app)
    }

    val iconPipeline = IconPipeline(app, catalog::activityInfoFor).also { pipeline ->
        catalog.onPackagesChanged = { changedPackages ->
            pipeline.invalidatePackages(changedPackages)
            shortcutSearchProvider.invalidateCache()
            refreshDynamicUtilityPackagesAsync(app)
        }
    }
    val calendarSource = CalendarSource(app)
    val mediaSource = MediaSource(app)
    val bluetoothSource = BluetoothBatterySource(app)
    val audioOutputSource = AudioOutputSource(app)
    val localSignalsSource = LocalSystemSignalsSource(app)
    val compulsiveCheckDetector = CompulsiveCheckDetector()
    val parkedCarController = ParkedCarController(app, store) {
        proEntitlement.hasAccess(OrbitProFeature.SMART_PARKED_CAR)
    }
    val mindfulTimer = MindfulTimerManager(
        context = app,
        autoReturnHomeProvider = { store.prefs.value.mindfulAutoReturnHome },
        mindfulPackagesProvider = {
            val prefs = store.prefs.value
            if (prefs.compulsiveCheckGuardEnabled && proEntitlement.hasAccess(OrbitProFeature.SMART_AUTO_MINDFUL)) {
                prefs.mindfulPackages + compulsiveCheckDetector.activePackages()
            } else {
                prefs.mindfulPackages
            }
        }
    )
    val appLauncher = AppLauncher(app, store) {
        audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
    }
    val quickCapture = QuickCaptureStore(store)
    val focusTimer = FocusTimerController(store, app)
    val clipboardVault = ClipboardVault()
    val screenshotRadarSource = ScreenshotRadarSource(app)
    val smartspace = SmartspaceEngine(
        store = store,
        calendarSource = calendarSource,
        mediaSource = mediaSource,
        bluetoothSource = bluetoothSource,
        audioOutputSource = audioOutputSource,
        localSignalsSource = localSignalsSource,
        mindfulTimer = mindfulTimer,
        context = app,
        clipboardVault = clipboardVault,
        screenshotRadarSource = screenshotRadarSource,
        proAccessProvider = { feature -> proEntitlement.hasAccess(feature) }
    )
    val screenshotWatcher = ScreenshotWatcher(app) { store.prefs.value }
    val onlineFeaturesEngine = OnlineFeaturesEngine(app, store)
    private val onlinePaletteProvider = OnlinePaletteAsyncProvider(onlineFeaturesEngine, store)

    val commandPaletteEngine = CommandPaletteEngine(
        scope = processScope,
        asyncProviders = listOf(
            shortcutSearchProvider,
            ContactSearchProvider(app),
            onlinePaletteProvider
        ),
        appsProvider = { catalog.snapshot.value.apps },
        launchCountsProvider = { store.launchCounts.value },
        recentLaunchesProvider = { store.recentLaunches.value },
        hiddenAppsProvider = { store.prefs.value.hiddenApps },
        aliasesProvider = { store.prefs.value.appAliases },
        notesProvider = { store.notes.value },
        snippetsProvider = { store.snippets.value },
        fxRatesProvider = { store.fxCache.value },
        notificationSnapshotProvider = { OrbitNotificationListener.snapshot.value },
        homePageCountProvider = { store.layout.value.effectivePages().size }
    )

    val widgetManager: AppWidgetManager = AppWidgetManager.getInstance(app)
    val widgetHost = OrbitWidgetHost(app)
    val edgeFlickController = EdgeFlickController(app, this)
}

class OrbitApp : Application() {
    @Volatile
    private var graphInitialized = false

    val graph: AppGraph by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        AppGraph(this).also { g ->
            graphInitialized = true
            g.store.loadAsync()
            g.catalog.start()
            g.processScope.launch {
                g.store.awaitLoaded()
                g.proEntitlement.refreshEffectiveState()
                g.billingManager.initializeOnAppStart()
                g.parkedCarController.cleanupOrphanedPhotosIfCleared()
                if (OrbitCapabilities.canUseScreenshotStorage) {
                    launch {
                        g.store.prefs
                            .map { it.screenshotActionsEnabled }
                            .distinctUntilChanged()
                            .collect { g.screenshotWatcher.syncRegistration() }
                    }
                }
                launch {
                    g.store.focusTimer.collect { session ->
                        if (session == null) {
                            g.focusTimer.cancelScheduledAlarm()
                            g.focusTimer.dismissCompletionNotification()
                        }
                    }
                }
                launch {
                    combine(
                        g.store.prefs.map { p ->
                            EdgeHandleConfig(
                                enabled = p.edgeFlickEnabled,
                                side = p.edgeFlickSide,
                                verticalPercent = p.edgeFlickVerticalPercent,
                                heightDp = p.edgeFlickHeightDp,
                                opacityPercent = p.edgeFlickOpacityPercent,
                                hideInLandscape = p.edgeFlickHideInLandscape,
                                pinnedApps = p.edgeFlickPinnedApps
                            )
                        },
                        g.proEntitlement.entitlement.map { it.isPro }
                    ) { config, isPro -> config to isPro }
                        .distinctUntilChanged()
                        .collect { g.edgeFlickController.syncState(previewPulse = false) }
                }
                launch {
                    combine(
                        g.store.prefs.map { p -> p.parkedCarEnabled to p.parkedCarDeviceName },
                        g.proEntitlement.entitlement.map { it.isPro }
                    ) { parkedCfg, isPro -> parkedCfg to isPro }
                        .distinctUntilChanged()
                        .collect { g.parkedCarController.syncRegistration() }
                }
                if (OrbitCapabilities.canUseAccessibility) {
                    launch {
                        var compulsiveObserverRegistered = false
                        val compulsiveObserver: (String) -> Unit = { pkg ->
                            val p = g.store.prefs.value
                            if (p.compulsiveCheckGuardEnabled &&
                                g.proEntitlement.hasAccess(OrbitProFeature.SMART_AUTO_MINDFUL)
                            ) {
                                g.compulsiveCheckDetector.recordForeground(
                                    newPackage = pkg,
                                    nowMs = System.currentTimeMillis(),
                                    enabled = true,
                                    orbitPackage = this@OrbitApp.packageName,
                                    hiddenApps = p.hiddenApps,
                                    permanentMindfulPackages = p.mindfulPackages,
                                    dailyLimitMinutes = p.autoMindfulDailyLimitMinutes,
                                    dynamicExemptPackages = g.dynamicUtilityPackages
                                )
                            }
                        }
                        combine(
                            g.store.prefs.map { it.compulsiveCheckGuardEnabled },
                            g.proEntitlement.entitlement.map { it.isPro }
                        ) { enabled, isPro -> enabled && isPro }
                            .distinctUntilChanged()
                            .collect { enabled ->
                                if (enabled && !compulsiveObserverRegistered) {
                                    OrbitAccessibilityService.currentForegroundPackage()?.let(compulsiveObserver)
                                    OrbitAccessibilityService.addForegroundObserver(compulsiveObserver)
                                    compulsiveObserverRegistered = true
                                } else if (!enabled && compulsiveObserverRegistered) {
                                    OrbitAccessibilityService.removeForegroundObserver(compulsiveObserver)
                                    compulsiveObserverRegistered = false
                                    g.compulsiveCheckDetector.clear()
                                } else if (!enabled) {
                                    g.compulsiveCheckDetector.clear()
                                }
                            }
                    }
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        NoteAttachmentStore.trimMemory(level)
        com.orbit.launcher.widgets.WidgetPickerOverlay.trimMemory(level)
        if (graphInitialized) {
            graph.iconPipeline.trimMemory(level)
            graph.mediaSource.trimMemory(level)
            graph.edgeFlickController.trimMemory(level)
        }
    }
}
