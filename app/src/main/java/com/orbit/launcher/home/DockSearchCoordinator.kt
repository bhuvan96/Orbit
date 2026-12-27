package com.orbit.launcher.home

import android.content.Context
import android.view.View
import com.orbit.launcher.AppGraph
import com.orbit.launcher.EditModeBottomBar
import com.orbit.launcher.HomeResumeFilter
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.ProfileKind
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.DockSearchProvider
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.OrbitPrefs
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.WorkspaceItem
import com.orbit.launcher.search.CommandPaletteOverlay
import com.orbit.launcher.search.GoogleSearchHelper
import com.orbit.launcher.search.InstalledAssistantApp
import com.orbit.launcher.search.SystemCommands
import com.orbit.launcher.search.UniversalAppRouter
import com.orbit.launcher.search.UniversalRoutePlanner
import com.orbit.launcher.settings.SettingsUniversalPickersSheet
import com.orbit.launcher.smartspace.hasExternalMediaAudioConnected
import com.orbit.launcher.workspace.AnchoredQuickPopup
import com.orbit.launcher.workspace.DockView
import com.orbit.launcher.workspace.PageIndicatorView
import com.orbit.launcher.workspace.WorkspaceActionsCoordinator
import com.orbit.launcher.workspace.WorkspaceDragController

/**
 * Coordinates Dock rendering, badge filtering, search bar actions, assistant launches
 * (preserving Gemini recent-app attribution), and bottom chrome visibility during edit mode.
 */
internal class DockSearchCoordinator(
    private val context: Context,
    private val graph: AppGraph,
    private val dockView: DockView,
    private val pageIndicatorView: PageIndicatorView,
    private val editBottomBar: EditModeBottomBar,
    private val paletteOverlay: CommandPaletteOverlay,
    private val anchoredQuickPopup: AnchoredQuickPopup,
    private val workspaceActions: WorkspaceActionsCoordinator,
    private val homeResumeFilter: HomeResumeFilter,
    private val usageRecents: UsageRecentsController,
    private val effectivePrefs: (OrbitPrefs) -> OrbitPrefs,
    private val dragControllerProvider: () -> WorkspaceDragController?,
    private val currentHomePageIndex: () -> Int,
    private val homePageCount: () -> Int,
    private val hasActiveEditMode: () -> Boolean,
    private val isPlacingWidget: () -> Boolean,
    private val isTapToMoveActive: () -> Boolean,
    private val isActiveDragAllowingDock: () -> Boolean,
    private val showAnchoredItemPopup: (WorkspaceItem, AppEntry?, View, Boolean, Int) -> Unit,
    private val openFolderOverlay: (WorkspaceItem.Folder, View) -> Unit,
    private val launchVoiceSearch: () -> Unit,
    private val onLaunchApp: (AppEntry, View) -> Unit,
    private val onSwipeUpPopup: (AppEntry, View) -> Unit,
    private val onOpenAppMenu: (AppEntry, WorkspaceItem?, View) -> Unit
) {
    fun wireCallbacks() {
        dockView.onAppClick = onLaunchApp
        dockView.onAppSwipeUp = onSwipeUpPopup
        dockView.onAppLongPress = onOpenAppMenu
        dockView.onItemLongPressArmed = { item, entry, anchor ->
            showAnchoredItemPopup(item, entry, anchor, true, currentHomePageIndex())
        }
        dockView.onItemLongPressRelease = {
            anchoredQuickPopup.promoteToInteractive()
        }
        dockView.onBeginDockDrag = { item, tile, rawX, rawY, ox, oy ->
            anchoredQuickPopup.dismissImmediate()
            dragControllerProvider()?.beginDockDrag(currentHomePageIndex(), item, tile, rawX, rawY, ox, oy)
                ?: false
        }
        dockView.isExternalDragActive = { dragControllerProvider()?.isDragging == true }
        dockView.onOpenPalette = { initial -> paletteOverlay.open(initial) }
        dockView.onSearchBarTap = { provider ->
            UniversalAppRouter.launchDockSearch(
                context = context,
                provider = provider,
                onOpenOrbitPalette = { paletteOverlay.open("") }
            )
        }
        dockView.onOpenGoogleSearch = {
            UniversalAppRouter.launchDockSearch(
                context = context,
                provider = graph.store.prefs.value.dockSearchProvider.let { p ->
                    if (p == DockSearchProvider.ORBIT_PALETTE) {
                        DockSearchProvider.GOOGLE
                    } else {
                        p
                    }
                },
                onOpenOrbitPalette = { paletteOverlay.open("") }
            )
        }
        dockView.onOpenVoiceSearch = { runCatching { launchVoiceSearch() } }
        dockView.onOpenGoogleLens = { runCatching { GoogleSearchHelper.openGoogleLens(context) } }
        dockView.onQuickActionClick = { action ->
            runCatching {
                when (action) {
                    DockSearchAction.VOICE -> launchVoiceSearch()
                    else -> UniversalAppRouter.executeDockAction(
                        context = context,
                        action = action,
                        onToggleFlashlight = { SystemCommands.execute(context, "flashlight") },
                        onQuickNote = { paletteOverlay.open("note ") },
                        onFallbackPalette = { paletteOverlay.open("") },
                        onOpenAssistant = { openAssistantFlow(forcePicker = false) }
                    )
                }
            }
        }
        dockView.onOpenGemini = {
            runCatching { openAssistantFlow(forcePicker = false) }
        }
        dockView.onOpenGeminiLongPress = {
            runCatching { openAssistantFlow(forcePicker = true) }
        }
        dockView.onFolderClick = { folder, source -> openFolderOverlay(folder, source) }
        dockView.onFolderLongPress = { folder, _ -> workspaceActions.showFolderMenu(folder) }
        dockView.onShortcutClick = { shortcut, source -> graph.appLauncher.launchPinnedShortcut(shortcut, source) }
        dockView.onShortcutLongPress = { shortcut, _ -> workspaceActions.showShortcutMenu(shortcut) }
    }

    fun filteredBadgesFor(payload: RenderPayload): Map<String, Int> {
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

    fun renderDock(payload: RenderPayload, badges: Map<String, Int>) {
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
            recentLaunches = usageRecents.mergedRecentLaunches(payload),
            launchCounts = payload.counts,
            routineStats = payload.routineStats,
            bluetoothAudioConnected = btConnected,
            activeMediaPackage = activeMediaPkg,
            audioAppPackages = audioPkgs
        )
    }

    fun updateBottomChromeForEditMode() {
        editBottomBar.syncChromeVisibility(
            placingWidget = isPlacingWidget(),
            inEditMode = hasActiveEditMode(),
            dockView = dockView,
            pageIndicatorView = pageIndicatorView,
            activeDragAllowsDock = isActiveDragAllowingDock(),
            tapToMoveActive = isTapToMoveActive(),
            showPageIndicator = homePageCount() > 1
        )
    }

    fun recordAssistantLaunch(assistant: InstalledAssistantApp) {
        val entry = UniversalRoutePlanner.resolveCatalogEntryForAssistant(
            apps = graph.catalog.snapshot.value.apps,
            assistant = assistant
        ) ?: return
        graph.appLauncher.recordLaunch(entry)
    }

    fun openAssistantFlow(forcePicker: Boolean) {
        val currentPreferred = graph.store.prefs.value.preferredAssistantPackage
        val showPicker: (List<InstalledAssistantApp>) -> Unit = { assistants ->
            SettingsUniversalPickersSheet.showAssistantPickerSheet(
                context = context,
                palette = OrbitTheme.resolve(context),
                assistants = assistants,
                currentPreferredId = currentPreferred,
                onSelect = { chosen, remember ->
                    graph.store.updatePrefs { p ->
                        p.copy(preferredAssistantPackage = if (remember) chosen.id else "")
                    }
                    if (UniversalAppRouter.launchAssistantApp(context, chosen)) {
                        recordAssistantLaunch(chosen)
                    }
                },
                onClearRemembered = {
                    graph.store.updatePrefs { p -> p.copy(preferredAssistantPackage = "") }
                }
            )
        }

        if (forcePicker) {
            val assistants = UniversalAppRouter.discoverAssistantApps(context)
            if (assistants.isNotEmpty()) {
                showPicker(assistants)
            } else {
                if (GoogleSearchHelper.openGemini(context)) {
                    recordAssistantLaunch(
                        InstalledAssistantApp(
                            id = GoogleSearchHelper.GEMINI_APP_PACKAGE,
                            label = "Gemini",
                            packageName = GoogleSearchHelper.GEMINI_APP_PACKAGE,
                            activityName = null,
                            isGemini = true
                        )
                    )
                }
            }
        } else {
            UniversalAppRouter.openDefaultAssistant(
                context = context,
                preferredAssistantId = currentPreferred,
                onShowPicker = showPicker,
                onLaunched = { recordAssistantLaunch(it) }
            )
        }
    }
}
