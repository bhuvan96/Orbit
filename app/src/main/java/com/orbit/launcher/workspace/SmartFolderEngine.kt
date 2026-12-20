package com.orbit.launcher.workspace

import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.core.AppRoutineHistogram
import com.orbit.launcher.core.SmartAppPredictor
import com.orbit.launcher.core.SmartFolderMode
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.SmartspacePrioritizer

data class SmartFolderResolution(
    val apps: List<AppEntry>,
    val subtitle: String,
    val emptyLabel: String,
    val badgeCount: Int
)

/**
 * Pure Kotlin resolver for Orbit's "Inbox Zero" & contextual Living Smart Folders.
 * Populates dynamically from real-time notifications, audio state, and local prediction
 * while strictly excluding hidden apps and low-priority/non-clearable noise.
 */
object SmartFolderEngine {

    private val AUDIO_KEYWORDS = arrayOf(
        "spotify",
        "music",
        "podcast",
        "audible",
        "soundcloud",
        "tidal",
        "archivetune",
        "vlc",
        "radio",
        "plexamp",
        "pandora",
        "deezer",
        "audiobook",
        "pocketcasts",
        "overcast",
        "poweramp",
        "qobuz",
        "bandcamp",
        "cast",
        "fm"
    )

    fun resolve(
        mode: SmartFolderMode,
        allApps: List<AppEntry>,
        hiddenApps: Set<String>,
        notificationSnapshot: NotificationSnapshot,
        launchCounts: Map<String, Int>,
        recentLaunches: List<String>,
        routineStats: Map<String, AppRoutineHistogram>,
        audioConnected: Boolean,
        activeMediaPackage: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): SmartFolderResolution {
        val visibleApps = allApps.filter { it.key.storageKey !in hiddenApps }
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)

        return when (mode) {
            SmartFolderMode.UNREAD_NOW -> {
                val eligible = notificationSnapshot.notifications.filter { item ->
                    !item.priority.isLowPriority &&
                        item.isClearable &&
                        item.packageName.isNotBlank() &&
                        item.packageName !in hiddenPkgs
                }
                val newestByPkg = LinkedHashMap<String, Long>()
                for (item in eligible) {
                    val prev = newestByPkg[item.packageName]
                    if (prev == null || item.postTimeMs > prev) {
                        newestByPkg[item.packageName] = item.postTimeMs
                    }
                }
                val sortedPkgs = newestByPkg.entries
                    .sortedByDescending { it.value }
                    .map { it.key }

                val apps = sortedPkgs.mapNotNull { pkg ->
                    visibleApps.firstOrNull { it.key.packageName == pkg && it.key.userSerial == 0L }
                        ?: visibleApps.firstOrNull { it.key.packageName == pkg }
                }.take(12)

                val subtitle = if (apps.isEmpty()) {
                    "Inbox Zero — All Clear"
                } else {
                    "${eligible.size} unread across ${apps.size} app${if (apps.size == 1) "" else "s"}"
                }
                SmartFolderResolution(
                    apps = apps,
                    subtitle = subtitle,
                    emptyLabel = "All Clear ✓",
                    badgeCount = eligible.size
                )
            }

            SmartFolderMode.AUDIO_MEDIA -> {
                val matches = visibleApps.filter { entry ->
                    val pkg = entry.key.packageName.lowercase()
                    val label = entry.normalizedLabel
                    pkg == activeMediaPackage?.lowercase() ||
                        AUDIO_KEYWORDS.any { kw -> pkg.contains(kw) || label.contains(kw) }
                }.sortedWith(
                    compareByDescending<AppEntry> { it.key.packageName == activeMediaPackage }
                        .thenByDescending { launchCounts[it.key.storageKey] ?: 0 }
                        .thenBy { it.normalizedLabel }
                ).take(9)

                val subtitle = when {
                    matches.isEmpty() -> "No audio apps installed"
                    !activeMediaPackage.isNullOrBlank() -> "Now playing • ${matches.size} audio apps"
                    audioConnected -> "Headphones / Car connected"
                    else -> "${matches.size} music & audio apps"
                }
                SmartFolderResolution(
                    apps = matches,
                    subtitle = subtitle,
                    emptyLabel = "No Audio Apps",
                    badgeCount = 0
                )
            }

            SmartFolderMode.TOP_TODAY -> {
                val ctx = SmartAppPredictor.resolveContext(nowMs, audioConnected)
                val pred = SmartAppPredictor.predict(
                    candidates = visibleApps,
                    launchCounts = launchCounts,
                    recentLaunches = recentLaunches,
                    routineStats = routineStats,
                    context = ctx,
                    limit = 6
                )
                SmartFolderResolution(
                    apps = pred.apps,
                    subtitle = if (pred.isContextual) pred.contextLabel else "Today's Top ${pred.apps.size}",
                    emptyLabel = "Learning Habits",
                    badgeCount = 0
                )
            }
        }
    }
}
