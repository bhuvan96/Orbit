package com.orbit.launcher.workspace

import com.orbit.launcher.apps.ProfileKind

/**
 * Computed visibility state for the thumb-first bottom App Drawer.
 * Pure JVM-testable so browse-mode vs. inline-search transitions remain deterministic.
 */
data class DrawerChromeState(
    val isSearching: Boolean,
    val showBrowseGrid: Boolean,
    val showScrubber: Boolean,
    val showSearchResults: Boolean,
    val showFrequentStrip: Boolean,
    val showProfileChips: Boolean,
    val showPrivateLockCard: Boolean,
    val showClearButton: Boolean,
    val showSlashButton: Boolean
)

enum class DrawerBackAction {
    CLEAR_SEARCH,
    CLOSE_DRAWER
}

object DrawerChromeRules {

    fun compute(
        query: String,
        hasFrequentApps: Boolean,
        hasProfileTabs: Boolean,
        selectedProfile: ProfileKind,
        isPrivateSpaceLocked: Boolean
    ): DrawerChromeState {
        val searching = query.isNotBlank()
        val privateLocked = !searching &&
            selectedProfile == ProfileKind.PRIVATE &&
            isPrivateSpaceLocked
        return DrawerChromeState(
            isSearching = searching,
            showBrowseGrid = !searching,
            showScrubber = !searching && !privateLocked,
            showSearchResults = searching,
            showFrequentStrip = !searching && !privateLocked && hasFrequentApps,
            showProfileChips = !searching && hasProfileTabs,
            showPrivateLockCard = privateLocked,
            showClearButton = query.isNotEmpty(),
            showSlashButton = query.isEmpty()
        )
    }

    fun resolveBackAction(query: String, searchInputFocused: Boolean): DrawerBackAction =
        if (query.isNotEmpty() || searchInputFocused) {
            DrawerBackAction.CLEAR_SEARCH
        } else {
            DrawerBackAction.CLOSE_DRAWER
        }

    fun formatSmartStripTitle(contextBadge: String?): String = when {
        contextBadge.isNullOrBlank() || contextBadge.equals("Frequent", ignoreCase = true) ->
            "★ Frequent"
        else -> "★ Smart · $contextBadge"
    }
}
