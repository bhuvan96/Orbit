package com.orbit.launcher

import android.app.Application
import android.appwidget.AppWidgetManager
import android.widget.Toast
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppLauncher
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.edge.EdgeFlickController
import com.orbit.launcher.edge.EdgeHandleConfig
import com.orbit.launcher.core.NoteAttachmentStore
import com.orbit.launcher.core.OnlineFeaturesEngine
import com.orbit.launcher.core.OnlinePaletteAsyncProvider
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.screenshot.ScreenshotRadarSource
import com.orbit.launcher.screenshot.ScreenshotWatcher
import com.orbit.launcher.search.ClipboardVault
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.ContactSearchProvider
import com.orbit.launcher.search.QuickCaptureStore
import com.orbit.launcher.search.ShortcutSearchProvider
import com.orbit.launcher.search.UniversalAppRouter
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
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

class AppGraph(private val app: Application) {
    val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store = OrbitStore(app)
    val catalog = AppCatalog(app)
    @Volatile private var shortcutProviderInitialized = false
    val shortcutSearchProvider: ShortcutSearchProvider by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        shortcutProviderInitialized = true
        ShortcutSearchProvider(app, catalog)
    }
    @Volatile
    var dynamicUtilityPackages: Set<String> = emptySet()
    @Volatile
    var lastActiveHomePageId: String? = null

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
            if (shortcutProviderInitialized) shortcutSearchProvider.invalidateCache()
            UniversalAppRouter.invalidateCache()
            com.orbit.launcher.core.UsageAccessSource.invalidatePackageCache()
            compulsiveCheckDetector.invalidateCategoryCache()
            refreshDynamicUtilityPackagesAsync(app)
        }
    }
    val calendarSource = CalendarSource(app)
    val mediaSource = MediaSource(app)
    val bluetoothSource = BluetoothBatterySource(app)
    val audioOutputSource = AudioOutputSource(app)
    val localSignalsSource = LocalSystemSignalsSource(app)
    val compulsiveCheckDetector = CompulsiveCheckDetector()
    @Volatile internal var parkedCarInitialized = false
    val parkedCarController: ParkedCarController by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        parkedCarInitialized = true
        ParkedCarController(app, store)
    }
    val mindfulTimer: MindfulTimerManager = MindfulTimerManager(
        context = app,
        autoReturnHomeProvider = { store.prefs.value.mindfulAutoReturnHome },
        mindfulPackagesProvider = { store.prefs.value.mindfulPackages },
        strictModeProvider = { smartspace.contextModes.value.strictMindfulPause },
        usageSummaryProvider = { pkg ->
            val p = store.prefs.value
            if (p.usageAccessEnabled && UsageAccessSource.hasPermission(app)) {
                UsageAccessSource.getCachedTodayUsageForPackage(pkg)?.let(UsageAccessSource::formatDailyUsage)
            } else {
                null
            }
        },
        autoMindfulActiveProvider = {
            store.prefs.value.compulsiveCheckGuardEnabled && UsageAccessSource.hasPermission(app)
        },
        onEvaluateAutoMindfulForeground = { fgPkg -> evaluateAutoMindfulOnForeground(fgPkg) }
    )

    private fun evaluateAutoMindfulOnForeground(fgPkg: String) {
        val p = store.prefs.value
        if (!p.compulsiveCheckGuardEnabled || !UsageAccessSource.hasPermission(app)) return
        if (compulsiveCheckDetector.isExempt(
                packageName = fgPkg,
                orbitPackage = app.packageName,
                hiddenApps = p.hiddenApps,
                permanentMindfulPackages = p.mindfulPackages,
                dynamicExemptPackages = dynamicUtilityPackages,
                userExemptPackages = p.autoMindfulExemptPackages
            ) || compulsiveCheckDetector.isSnoozed(fgPkg)
        ) {
            return
        }
        val appCategory = compulsiveCheckDetector.resolveAppCategory(app, fgPkg)
        if (!CompulsiveCheckDetector.isEligibleForScope(fgPkg, appCategory, p.autoMindfulScope)) {
            return
        }
        val cached = UsageAccessSource.getCachedTodayUsageForPackage(fgPkg)
        if (cached != null) {
            dispatchAutoMindfulIfOverLimit(
                fgPkg = fgPkg,
                todayUsageMs = cached.totalForegroundMs,
                dailySummary = UsageAccessSource.formatDailyUsage(cached),
                appCategory = appCategory,
                prefs = p
            )
            return
        }
        processScope.launch {
            val usage = withTimeoutOrNull(500L) {
                withContext(Dispatchers.IO) {
                    UsageAccessSource.getTodayUsageForPackage(app, fgPkg)
                }
            } ?: return@launch
            dispatchAutoMindfulIfOverLimit(
                fgPkg = fgPkg,
                todayUsageMs = usage.totalForegroundMs,
                dailySummary = UsageAccessSource.formatDailyUsage(usage),
                appCategory = appCategory,
                prefs = store.prefs.value
            )
        }
    }

    private fun dispatchAutoMindfulIfOverLimit(
        fgPkg: String,
        todayUsageMs: Long,
        dailySummary: String,
        appCategory: Int,
        prefs: OrbitPrefs
    ) {
        val decision = compulsiveCheckDetector.evaluateDecision(
            packageName = fgPkg,
            todayUsageMs = todayUsageMs,
            dailyLimitMinutes = prefs.autoMindfulDailyLimitMinutes,
            enabled = prefs.compulsiveCheckGuardEnabled,
            orbitPackage = app.packageName,
            hiddenApps = prefs.hiddenApps,
            permanentMindfulPackages = prefs.mindfulPackages,
            dynamicExemptPackages = dynamicUtilityPackages,
            userExemptPackages = prefs.autoMindfulExemptPackages,
            scope = prefs.autoMindfulScope,
            appCategory = appCategory
        ) ?: return
        mindfulTimer.showAutoMindfulOverlay(
            packageName = fgPkg,
            decision = decision,
            dailyUsageSummary = dailySummary,
            onIgnoreToday = {
                compulsiveCheckDetector.ignoreForToday(fgPkg)
                Toast.makeText(app, "Ignored for today", Toast.LENGTH_SHORT).show()
            },
            onNeverAutoPause = {
                compulsiveCheckDetector.clearForPackage(fgPkg)
                store.updatePrefs { cur ->
                    cur.copy(autoMindfulExemptPackages = cur.autoMindfulExemptPackages + fgPkg)
                }
                Toast.makeText(app, "Won't auto-pause this app", Toast.LENGTH_SHORT).show()
            }
        )
    }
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
        screenshotRadarSource = screenshotRadarSource
    )
    @Volatile internal var screenshotWatcherInitialized = false
    val screenshotWatcher: ScreenshotWatcher by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        screenshotWatcherInitialized = true
        ScreenshotWatcher(app) { store.prefs.value }
    }
    val onlineFeaturesEngine: OnlineFeaturesEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OnlineFeaturesEngine(app, store)
    }
    val appUpdateEngine: com.orbit.launcher.updates.AppUpdateEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.orbit.launcher.updates.AppUpdateEngine(app, store)
    }
    private val onlinePaletteProvider: OnlinePaletteAsyncProvider by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        OnlinePaletteAsyncProvider(onlineFeaturesEngine, store)
    }

    val safetyBackupStore: com.orbit.launcher.core.LocalSafetyBackupStore by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        com.orbit.launcher.core.LocalSafetyBackupStore.forContext(app)
    }

    val commandPaletteEngine: CommandPaletteEngine by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CommandPaletteEngine(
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
            homePageCountProvider = { store.layout.value.effectivePages().size },
            prefsProvider = { store.prefs.value },
            calendarEventsProvider = { calendarSource.events.value },
            customBangsProvider = { store.prefs.value.customAppBangs }
        )
    }

    val widgetManager: AppWidgetManager = AppWidgetManager.getInstance(app)
    val widgetHost = OrbitWidgetHost(app)
    @Volatile internal var edgeFlickInitialized = false
    val edgeFlickController: EdgeFlickController by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        edgeFlickInitialized = true
        EdgeFlickController(app, this)
    }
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
                if (g.store.prefs.value.parkedCarEnabled || g.store.parkedCar.value != null) {
                    g.parkedCarController.cleanupOrphanedPhotosIfCleared()
                }
                launch(Dispatchers.IO) {
                    val updatesDir = java.io.File(cacheDir, "apk_updates")
                    if (updatesDir.exists() && !updatesDir.list().isNullOrEmpty()) {
                        g.appUpdateEngine.cleanupInstalledUpdateCache()
                    }
                }
                launch {
                    g.store.prefs
                        .map { it.screenshotActionsEnabled }
                        .distinctUntilChanged()
                        .collect { enabled ->
                            if (enabled || g.screenshotWatcherInitialized) {
                                g.screenshotWatcher.syncRegistration()
                            }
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
                    g.store.prefs.map { p ->
                        EdgeHandleConfig(
                            enabled = p.edgeFlickEnabled,
                            side = p.edgeFlickSide,
                            verticalPercent = p.edgeFlickVerticalPercent,
                            heightDp = p.edgeFlickHeightDp,
                            opacityPercent = p.edgeFlickOpacityPercent,
                            hideInLandscape = p.edgeFlickHideInLandscape,
                            pinnedApps = p.edgeFlickPinnedApps,
                            cmdTabEnabled = p.edgeFlickCmdTabEnabled
                        )
                    }.distinctUntilChanged()
                        .collect { cfg ->
                            if (cfg.enabled || g.edgeFlickInitialized) {
                                g.edgeFlickController.syncState(previewPulse = false)
                            }
                        }
                }
                launch {
                    g.store.prefs.map { p -> p.parkedCarEnabled to p.parkedCarDeviceName }
                        .distinctUntilChanged()
                        .collect { (enabled, _) ->
                            if (enabled || g.parkedCarInitialized) {
                                g.parkedCarController.syncRegistration()
                            }
                        }
                }
                launch {
                    g.store.prefs.map { p -> p.mindfulPackages.isNotEmpty() || p.compulsiveCheckGuardEnabled }
                        .distinctUntilChanged()
                        .collect {
                            if (!g.store.prefs.value.compulsiveCheckGuardEnabled) {
                                g.compulsiveCheckDetector.clear()
                            }
                            g.mindfulTimer.syncForegroundObserverRegistration()
                        }
                }
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        NoteAttachmentStore.trimMemory(level)
        com.orbit.launcher.widgets.WidgetPickerOverlay.trimMemory(level)
        com.orbit.launcher.apps.ExpressiveIconShapes.trimMemory()
        if (graphInitialized) {
            graph.iconPipeline.trimMemory(level)
            graph.mediaSource.trimMemory(level)
            if (graph.edgeFlickInitialized) {
                graph.edgeFlickController.trimMemory(level)
            }
        }
    }
}
