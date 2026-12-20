package com.orbit.launcher

import android.app.Application
import android.appwidget.AppWidgetManager
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppLauncher
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.NoteAttachmentStore
import com.orbit.launcher.core.OnlineFeaturesEngine
import com.orbit.launcher.core.OnlinePaletteAsyncProvider
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.screenshot.ScreenshotWatcher
import com.orbit.launcher.search.CommandPaletteEngine
import com.orbit.launcher.search.ContactSearchProvider
import com.orbit.launcher.search.QuickCaptureStore
import com.orbit.launcher.search.ShortcutSearchProvider
import com.orbit.launcher.mindful.MindfulTimerManager
import com.orbit.launcher.smartspace.AudioOutputSource
import com.orbit.launcher.smartspace.BluetoothBatterySource
import com.orbit.launcher.smartspace.CalendarSource
import com.orbit.launcher.smartspace.FocusTimerController
import com.orbit.launcher.smartspace.LocalSystemSignalsSource
import com.orbit.launcher.smartspace.MediaSource
import com.orbit.launcher.smartspace.OrbitNotificationListener
import com.orbit.launcher.smartspace.SmartspaceEngine
import com.orbit.launcher.smartspace.hasExternalMediaAudioConnected
import com.orbit.launcher.widgets.OrbitWidgetHost
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class AppGraph(app: Application) {
    val processScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val store = OrbitStore(app)
    val catalog = AppCatalog(app)
    val shortcutSearchProvider = ShortcutSearchProvider(app, catalog)
    val iconPipeline = IconPipeline(app, catalog::activityInfoFor).also { pipeline ->
        catalog.onPackagesChanged = { changedPackages ->
            pipeline.invalidatePackages(changedPackages)
            shortcutSearchProvider.invalidateCache()
        }
    }
    val calendarSource = CalendarSource(app)
    val mediaSource = MediaSource(app)
    val bluetoothSource = BluetoothBatterySource(app)
    val audioOutputSource = AudioOutputSource(app)
    val localSignalsSource = LocalSystemSignalsSource(app)
    val mindfulTimer = MindfulTimerManager(
        context = app,
        autoReturnHomeProvider = { store.prefs.value.mindfulAutoReturnHome },
        mindfulPackagesProvider = { store.prefs.value.mindfulPackages }
    )
    val appLauncher = AppLauncher(app, store) {
        audioOutputSource.snapshot.value.hasExternalMediaAudioConnected()
    }
    val quickCapture = QuickCaptureStore(store)
    val focusTimer = FocusTimerController(store, app)
    val smartspace = SmartspaceEngine(
        store = store,
        calendarSource = calendarSource,
        mediaSource = mediaSource,
        bluetoothSource = bluetoothSource,
        audioOutputSource = audioOutputSource,
        localSignalsSource = localSignalsSource,
        mindfulTimer = mindfulTimer,
        context = app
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
                launch {
                    g.store.prefs
                        .map { it.screenshotActionsEnabled }
                        .distinctUntilChanged()
                        .collect { g.screenshotWatcher.syncRegistration() }
                }
                launch {
                    g.store.focusTimer.collect { session ->
                        if (session == null) {
                            g.focusTimer.cancelScheduledAlarm()
                            g.focusTimer.dismissCompletionNotification()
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
        }
    }
}
