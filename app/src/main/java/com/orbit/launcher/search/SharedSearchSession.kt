package com.orbit.launcher.search

import android.content.Context
import android.content.pm.ShortcutInfo
import android.view.View
import android.view.inputmethod.InputMethodManager
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.AppLauncher
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.settings.SettingsSearchItem
import com.orbit.launcher.smartspace.TimerSlashCommand

/**
 * Shared command & navigation actions wired once by LauncherActivity and reused identically by
 * both CommandPaletteOverlay and AppDrawerSheet inline search so slash commands and shortcuts
 * never drift out of parity.
 */
data class SearchCommandActions(
    val onOpenAudioOutput: () -> Unit,
    val onSelectFocusMode: (FocusMode) -> Unit,
    val onCycleFocusMode: () -> Unit,
    val onToggleEditMode: () -> Unit,
    val onJumpToPage: (Int) -> Unit,
    val onOpenFeed: () -> Unit,
    val onOpenDrawer: () -> Unit,
    val onOpenPrivateVault: () -> Unit,
    val onManageSnippets: () -> Unit,
    val onPinShortcut: (ShortcutInfo) -> Unit,
    val onLaunchApp: (AppEntry, View) -> Unit,
    val onExecuteTimerCommand: ((TimerSlashCommand) -> String)? = null,
    val onManageBangs: () -> Unit = {},
    val onToggleSetting: ((SettingsSearchItem, Boolean) -> Unit)? = null
)

/**
 * Single source of truth for interactive search sessions shared by CommandPaletteOverlay and
 * AppDrawerSheet: owns CommandPaletteExecutor, CommandPaletteAdapter, inline ghost completion,
 * notification group expansion, and primary Go/Enter execution.
 */
class SharedSearchSession(
    context: Context,
    private val paletteProvider: () -> OrbitPalette,
    private val inputProvider: () -> InlineGhostEditText,
    private val resultsListProvider: () -> RecyclerView,
    private val onCloseSurface: () -> Unit,
    private val drawerOverrideAction: (() -> Unit)? = null
) {
    private var engine: CommandPaletteEngine? = null
    private var appLauncher: AppLauncher? = null
    private var iconPipeline: IconPipeline? = null
    private var quickCaptureStore: QuickCaptureStore? = null
    private var appCatalog: AppCatalog? = null
    private var actions: SearchCommandActions? = null

    private val expandedNotifGroups = HashSet<String>()
    private var lastRenderedQuery: String = ""
    private var lastInlineCompletion: String? = null
    private var currentResults: List<SearchResult> = emptyList()

    val results: List<SearchResult> get() = currentResults

    internal val executor = CommandPaletteExecutor(
        context = context,
        appLauncherProvider = { appLauncher },
        quickCaptureStoreProvider = { quickCaptureStore },
        appCatalogProvider = { appCatalog },
        onClose = onCloseSurface,
        onToggleNotificationGroup = { groupId ->
            toggleNotificationGroup(groupId, adapter.indexOf(groupId))
        },
        onOpenAudioOutputProvider = { actions?.onOpenAudioOutput },
        onSelectFocusModeProvider = { actions?.onSelectFocusMode },
        onCycleFocusModeProvider = { actions?.onCycleFocusMode },
        onToggleEditModeProvider = { actions?.onToggleEditMode },
        onJumpToPageProvider = { actions?.onJumpToPage },
        onOpenFeedProvider = { actions?.onOpenFeed },
        onOpenDrawerProvider = { drawerOverrideAction ?: actions?.onOpenDrawer },
        onOpenPrivateVaultProvider = { actions?.onOpenPrivateVault },
        onManageSnippetsProvider = { actions?.onManageSnippets },
        onManageBangsProvider = { actions?.onManageBangs },
        onLaunchAppProvider = { actions?.onLaunchApp },
        onExecuteTimerCommandProvider = { actions?.onExecuteTimerCommand },
        closeOnOpenDrawer = drawerOverrideAction == null
    )

    internal val adapter: CommandPaletteAdapter = CommandPaletteAdapter(
        paletteProvider = paletteProvider,
        iconPipelineProvider = { iconPipeline },
        findAppByPackage = { pkg, userSerial -> executor.findAppByPackage(pkg, userSerial) },
        isGroupExpanded = { it in expandedNotifGroups },
        onResultClick = { item, anchor -> executor.executeResult(item, anchor) },
        onToggleNotificationGroup = { groupId, position -> toggleNotificationGroup(groupId, position) },
        onExpandedNotificationClick = { entry, groupDismissKeys ->
            executor.executeExpandedNotification(entry, groupDismissKeys)
        },
        onPinShortcutResult = { result ->
            actions?.onPinShortcut?.invoke(result.shortcut)
            onCloseSurface()
        },
        onFillSuggestion = { suggestion ->
            fillSuggestion(suggestion)
        },
        onToggleSetting = { result, checked ->
            actions?.onToggleSetting?.invoke(result.item, checked)
        },
        queryProvider = { inputProvider().text?.toString().orEmpty() }
    )

    fun attach(
        engine: CommandPaletteEngine,
        appLauncher: AppLauncher,
        iconPipeline: IconPipeline? = null,
        quickCaptureStore: QuickCaptureStore,
        appCatalog: AppCatalog? = null
    ) {
        this.engine = engine
        this.appLauncher = appLauncher
        if (iconPipeline != null) this.iconPipeline = iconPipeline
        this.quickCaptureStore = quickCaptureStore
        this.appCatalog = appCatalog
    }

    fun setIconPipeline(iconPipeline: IconPipeline) {
        this.iconPipeline = iconPipeline
    }

    fun setActions(actions: SearchCommandActions) {
        this.actions = actions
    }

    fun search(query: String, onResults: (List<SearchResult>) -> Unit) {
        if (query != lastRenderedQuery) {
            expandedNotifGroups.clear()
            lastRenderedQuery = query
        }
        engine?.search(query) { results ->
            currentResults = results
            onResults(results)
        }
    }

    fun applyInlineCompletion(results: List<SearchResult>) {
        val input = inputProvider()
        val rawInput = input.text?.toString().orEmpty()
        if (rawInput.isBlank()) {
            lastInlineCompletion = null
            input.setGhostSuffix(null)
            return
        }
        val suffix = InlineCompletionResolver.resolveSuffix(
            rawInput = rawInput,
            results = results,
            previousFullCompletion = lastInlineCompletion
        )
        lastInlineCompletion = if (suffix != null) rawInput + suffix else null
        input.setGhostSuffix(suffix)
    }

    fun clearInlineCompletion() {
        lastInlineCompletion = null
        inputProvider().setGhostSuffix(null)
    }

    fun fillSuggestion(suggestion: String) {
        val input = inputProvider()
        val current = input.text?.toString().orEmpty()
        val filled = InlineCompletionResolver.formatFilledSuggestion(current, suggestion)
        input.setText(filled)
        input.setSelection(filled.length)
        input.requestFocus()
        input.context.getSystemService(InputMethodManager::class.java)
            ?.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT)
    }

    fun executePrimaryGo(anchor: View): Boolean {
        val hit = CommandPaletteExecutor.selectPrimaryGoResult(currentResults) ?: return false
        executor.executeResult(hit, anchor)
        return true
    }

    fun executeResult(item: SearchResult, anchor: View) {
        executor.executeResult(item, anchor)
    }

    fun handleClipTap(clip: ClipboardItem) {
        executor.handleClipTap(clip)
    }

    fun cancelAndReset() {
        engine?.cancel()
        expandedNotifGroups.clear()
        currentResults = emptyList()
        lastRenderedQuery = ""
        lastInlineCompletion = null
        inputProvider().setGhostSuffix(null)
    }

    fun notifyThemeChanged() {
        if (adapter.itemCount > 0) {
            adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }
    }

    private fun toggleNotificationGroup(groupId: String, position: Int) {
        val expanded = if (groupId in expandedNotifGroups) {
            expandedNotifGroups.remove(groupId)
            false
        } else {
            expandedNotifGroups.add(groupId)
            true
        }
        val rv = resultsListProvider()
        if (position != RecyclerView.NO_POSITION) {
            adapter.notifyItemChanged(position)
            if (expanded) {
                rv.post { rv.scrollToPosition(position) }
            }
        } else if (adapter.itemCount > 0) {
            adapter.notifyItemRangeChanged(0, adapter.itemCount)
        }
    }
}
