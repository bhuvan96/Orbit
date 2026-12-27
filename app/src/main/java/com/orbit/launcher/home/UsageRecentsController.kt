package com.orbit.launcher.home

import android.content.Context
import com.orbit.launcher.AppGraph
import com.orbit.launcher.core.UsageAccessSource
import com.orbit.launcher.workspace.RecentLaunchMerger
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Merges launcher-recorded recent launches with optional Usage Access foreground history
 * while preserving exact activity-level attribution (such as Gemini vs Google app).
 */
internal class UsageRecentsController(
    private val context: Context,
    private val graph: AppGraph
) {
    private var usageRecentEntries: List<Pair<String, Long>> = emptyList()

    fun mergedRecentLaunches(payload: RenderPayload): List<String> {
        if (!payload.prefs.usageAccessEnabled || usageRecentEntries.isEmpty()) {
            return payload.recentLaunches
        }
        return RecentLaunchMerger.merge(
            launcherRecents = payload.recentLaunches,
            routineStats = payload.routineStats,
            usageEntries = usageRecentEntries
        )
    }

    fun refreshUsageAccessRecents(
        scope: CoroutineScope,
        onEntriesChanged: () -> Unit
    ) {
        val currentPrefs = graph.store.prefs.value
        if (currentPrefs.usageAccessEnabled && UsageAccessSource.hasPermission(context)) {
            scope.launch {
                val recentLaunchesOrder = graph.store.recentLaunches.value
                val recentEntries = withContext(Dispatchers.IO) {
                    val entries = UsageAccessSource.getRecentForegroundEntries(context, limit = 24)
                    RecentLaunchMerger.mapForegroundEntriesToStorageKeys(
                        entries = entries,
                        catalogApps = graph.catalog.snapshot.value.apps,
                        launcherRecentsOrder = recentLaunchesOrder
                    )
                }
                if (!graph.store.prefs.value.usageAccessEnabled) {
                    if (clearCacheAndReset()) onEntriesChanged()
                    return@launch
                }
                if (recentEntries != usageRecentEntries) {
                    usageRecentEntries = recentEntries
                    onEntriesChanged()
                }
            }
        } else if (clearCacheAndReset()) {
            onEntriesChanged()
        }
    }

    fun clearCacheAndReset(): Boolean {
        UsageAccessSource.clearCache()
        if (usageRecentEntries.isEmpty()) return false
        usageRecentEntries = emptyList()
        return true
    }
}
