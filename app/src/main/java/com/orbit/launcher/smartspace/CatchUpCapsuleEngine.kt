package com.orbit.launcher.smartspace

import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.OrbitPrefs
import java.util.LinkedHashMap

data class CatchUpAppGroup(
    val packageName: String,
    val appLabel: String,
    val items: List<ActiveNotificationItem>,
    val latestPostTimeMs: Long,
    val hasAnyClearable: Boolean,
    val isManualDigest: Boolean
)

data class CatchUpPartition(
    val urgentNotifications: List<ActiveNotificationItem>,
    val capsuleGroups: List<CatchUpAppGroup>,
    val totalCapsuleCount: Int,
    val isFocusCaptureActive: Boolean
)

/**
 * Splits active notifications into immediate punch-through Smartspace alerts vs.
 * grouped Catch-Up Capsule digest buckets in Feed.
 */
object CatchUpCapsuleEngine {

    private val WORK_DISTRACTING_PREFIXES = arrayOf(
        "com.instagram.",
        "com.reddit.",
        "com.zhiliaoapp.musically",
        "com.twitter.",
        "com.facebook.katana",
        "com.amazon.mShop",
        "com.ebay.",
        "com.target.",
        "com.walmart.",
        "com.pinterest",
        "com.snapchat."
    )

    fun partition(
        notifications: List<ActiveNotificationItem>,
        prefs: OrbitPrefs,
        effectiveFocusMode: FocusMode,
        nowMs: Long = System.currentTimeMillis()
    ): CatchUpPartition {
        if (notifications.isEmpty()) {
            return CatchUpPartition(
                urgentNotifications = emptyList(),
                capsuleGroups = emptyList(),
                totalCapsuleCount = 0,
                isFocusCaptureActive = false
            )
        }

        val hiddenPackages = SmartspacePrioritizer.extractHiddenPackages(prefs.hiddenApps)
        val digestSet = prefs.digestOnlyPackages
        val vipSet = prefs.catchUpVipPackages
        val focusCaptureEnabled = prefs.catchUpCapsuleEnabled && effectiveFocusMode != FocusMode.ALL

        val urgent = ArrayList<ActiveNotificationItem>(notifications.size)
        val capturedByApp = LinkedHashMap<String, MutableList<ActiveNotificationItem>>()

        for (item in notifications) {
            if (item.packageName in hiddenPackages) continue

            val isManualDigest = item.packageName in digestSet
            val holdInCapsule = if (isManualDigest) {
                true
            } else if (!focusCaptureEnabled) {
                false
            } else {
                shouldCaptureInFocusMode(
                    item = item,
                    effectiveFocusMode = effectiveFocusMode,
                    mindfulPackages = prefs.mindfulPackages,
                    vipPackages = vipSet,
                    nowMs = nowMs
                )
            }

            if (holdInCapsule) {
                val bucket = item.packageName.ifBlank { item.key }
                capturedByApp.getOrPut(bucket) { ArrayList() }.add(item)
            } else {
                urgent += item
            }
        }

        val groups = capturedByApp.entries
            .map { (pkg, list) ->
                val sorted = list.sortedByDescending { it.postTimeMs }
                val lead = sorted.first()
                val label = lead.appLabel.ifBlank { pkg }
                CatchUpAppGroup(
                    packageName = pkg,
                    appLabel = label,
                    items = sorted,
                    latestPostTimeMs = sorted.maxOf { it.postTimeMs },
                    hasAnyClearable = sorted.any { it.isClearable || it.autoCancel },
                    isManualDigest = pkg in digestSet
                )
            }
            .sortedByDescending { it.latestPostTimeMs }

        val totalCount = groups.sumOf { it.items.size }
        val focusCaptured = focusCaptureEnabled && groups.any { !it.isManualDigest }

        return CatchUpPartition(
            urgentNotifications = urgent,
            capsuleGroups = groups,
            totalCapsuleCount = totalCount,
            isFocusCaptureActive = focusCaptured
        )
    }

    private fun shouldCaptureInFocusMode(
        item: ActiveNotificationItem,
        effectiveFocusMode: FocusMode,
        mindfulPackages: Set<String>,
        vipPackages: Set<String>,
        nowMs: Long
    ): Boolean {
        if (SmartspacePrioritizer.isFreshOtpCandidate(item, nowMs)) return false
        if (item.packageName in vipPackages) return false
        if (effectiveFocusMode == FocusMode.WORK && item.packageName in mindfulPackages) return true
        if (item.priority == NotificationPriority.COMMUNICATION) return false
        if (item.priority.isLowPriority) return true
        if (effectiveFocusMode == FocusMode.WORK && isWorkDistractingPackage(item.packageName)) return true
        return false
    }

    private fun isWorkDistractingPackage(packageName: String): Boolean {
        if (packageName.isBlank()) return false
        val lower = packageName.lowercase()
        return WORK_DISTRACTING_PREFIXES.any { prefix ->
            if (prefix.endsWith('.')) {
                lower.startsWith(prefix) || lower == prefix.dropLast(1)
            } else {
                lower == prefix || lower.startsWith("$prefix.")
            }
        }
    }
}
