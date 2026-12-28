package com.orbit.launcher.edge

import com.orbit.launcher.smartspace.SmartspacePrioritizer

data class SplitPairSuggestion(
    val appAPackage: String,
    val appBPackage: String,
    val detectedAtMs: Long,
    val transitions: Int
)

/**
 * Package-name-only tracker for Edge Flick Cmd+Tab (instant switch to previous app)
 * and Smart Bounce Detection (3+ alternating switches between the same 2 apps within 30s
 * triggers a one-tap Split-Screen suggestion inside Edge Flick).
 */
class AppSwitchTracker {

    private data class Visit(
        val packageName: String,
        val timestampMs: Long
    )

    private var currentApp: String? = null
    private var previousApp: String? = null
    private var lastEventTimestampMs: Long = 0L
    private val history = ArrayDeque<Visit>(MAX_HISTORY)
    private var activeSuggestion: SplitPairSuggestion? = null
    private val dismissedUntilMs = HashMap<String, Long>()

    @Synchronized
    fun recordForeground(
        packageName: String,
        nowMs: Long,
        orbitPackage: String,
        hiddenApps: Set<String>
    ) {
        val pkg = packageName.trim()
        if (pkg.isEmpty() || pkg == orbitPackage) return
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        if (pkg in hiddenPkgs) return

        appendVisitLocked(pkg, nowMs)
        if (nowMs > lastEventTimestampMs) {
            lastEventTimestampMs = nowMs
        }

        pruneAndDetectBounceLocked(nowMs, hiddenPkgs)
    }

    @Synchronized
    fun syncFromTimeline(
        events: List<Pair<String, Long>>,
        nowMs: Long,
        orbitPackage: String,
        hiddenApps: Set<String>
    ) {
        if (events.isEmpty()) return
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        val sorted = if (isSortedByTime(events)) events else events.sortedBy { it.second }
        for ((rawPkg, timestampMs) in sorted) {
            if (timestampMs <= lastEventTimestampMs) continue
            val pkg = rawPkg.trim()
            if (pkg.isEmpty() || pkg == orbitPackage || pkg in hiddenPkgs) continue
            appendVisitLocked(pkg, timestampMs)
            lastEventTimestampMs = timestampMs
        }
        pruneAndDetectBounceLocked(nowMs, hiddenPkgs)
    }

    @Synchronized
    fun currentAppPackage(hiddenApps: Set<String>): String? {
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        val curr = currentApp
        return if (!curr.isNullOrBlank() && curr !in hiddenPkgs) curr else null
    }

    private fun appendVisitLocked(pkg: String, timestampMs: Long) {
        if (currentApp != pkg) {
            if (!currentApp.isNullOrBlank()) {
                previousApp = currentApp
            }
            currentApp = pkg
            history.addLast(Visit(pkg, timestampMs))
            while (history.size > MAX_HISTORY) {
                history.removeFirst()
            }
        } else if (history.isEmpty() || history.last().packageName != pkg) {
            history.addLast(Visit(pkg, timestampMs))
            while (history.size > MAX_HISTORY) {
                history.removeFirst()
            }
        }
    }

    private fun isSortedByTime(events: List<Pair<String, Long>>): Boolean {
        for (i in 1 until events.size) {
            if (events[i].second < events[i - 1].second) return false
        }
        return true
    }

    private fun pruneAndDetectBounceLocked(nowMs: Long, hiddenPkgs: Set<String>) {
        while (history.isNotEmpty() && nowMs - history.first().timestampMs > BOUNCE_WINDOW_MS) {
            history.removeFirst()
        }
        detectBounceLocked(nowMs, hiddenPkgs)
    }

    @Synchronized
    fun previousAppPackage(
        currentForegroundPackage: String?,
        hiddenApps: Set<String>
    ): String? {
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        val prev = previousApp
        if (!prev.isNullOrBlank() && prev != currentForegroundPackage && prev !in hiddenPkgs) {
            return prev
        }
        val curr = currentApp
        if (!curr.isNullOrBlank() && curr != currentForegroundPackage && curr !in hiddenPkgs) {
            return curr
        }
        return null
    }

    @Synchronized
    fun lastTwoPackages(hiddenApps: Set<String>): Pair<String?, String?> {
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        val curr = currentApp?.takeIf { it.isNotBlank() && it !in hiddenPkgs }
        val prev = previousApp?.takeIf { it.isNotBlank() && it !in hiddenPkgs && it != curr }
        return curr to prev
    }

    /**
     * Populates [previousApp] from a descending recents list (e.g. 24h UsageStats fallback)
     * without modifying [lastEventTimestampMs] or bounce-detection [history].
     */
    @Synchronized
    fun backfillPreviousAppIfMissing(
        recentMostRecentFirst: List<String>,
        activeForeground: String?,
        orbitPackage: String,
        hiddenApps: Set<String>
    ) {
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        val effectiveCurrent = activeForeground?.trim()?.takeIf {
            it.isNotEmpty() && it != orbitPackage && it !in hiddenPkgs
        } ?: currentApp?.takeIf { it.isNotBlank() && it !in hiddenPkgs }
        if (currentApp == null && effectiveCurrent != null) {
            currentApp = effectiveCurrent
        }
        if (previousApp.isNullOrBlank() || previousApp == effectiveCurrent || previousApp in hiddenPkgs) {
            val candidate = recentMostRecentFirst.asSequence()
                .map { it.trim() }
                .firstOrNull { pkg ->
                    pkg.isNotEmpty() &&
                        pkg != orbitPackage &&
                        pkg != effectiveCurrent &&
                        pkg !in hiddenPkgs
                }
            if (candidate != null) {
                previousApp = candidate
            }
        }
    }

    @Synchronized
    fun activeSplitSuggestion(
        currentForegroundPackage: String?,
        hiddenApps: Set<String>,
        orbitPackage: String,
        nowMs: Long
    ): SplitPairSuggestion? {
        val current = activeSuggestion ?: return null
        if (nowMs - current.detectedAtMs > SUGGESTION_TTL_MS) {
            activeSuggestion = null
            return null
        }
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        if (current.appAPackage in hiddenPkgs || current.appBPackage in hiddenPkgs) {
            activeSuggestion = null
            return null
        }
        val cooldown = dismissedUntilMs[pairKey(current.appAPackage, current.appBPackage)] ?: 0L
        if (nowMs < cooldown) {
            activeSuggestion = null
            return null
        }
        if (!currentForegroundPackage.isNullOrBlank() &&
            currentForegroundPackage != orbitPackage &&
            currentForegroundPackage != current.appAPackage &&
            currentForegroundPackage != current.appBPackage
        ) {
            return null
        }
        return current
    }

    @Synchronized
    fun dismissPair(pkgA: String, pkgB: String, nowMs: Long) {
        dismissedUntilMs[pairKey(pkgA, pkgB)] = nowMs + DISMISS_COOLDOWN_MS
        val cur = activeSuggestion
        if (cur != null && pairKey(cur.appAPackage, cur.appBPackage) == pairKey(pkgA, pkgB)) {
            activeSuggestion = null
        }
    }

    @Synchronized
    fun clear() {
        currentApp = null
        previousApp = null
        lastEventTimestampMs = 0L
        history.clear()
        activeSuggestion = null
        dismissedUntilMs.clear()
    }

    private fun detectBounceLocked(nowMs: Long, hiddenPkgs: Set<String>) {
        if (history.size < MIN_BOUNCE_TRANSITIONS + 1) return
        val tail = history.toList()
        val a = tail[tail.lastIndex].packageName
        val b = tail[tail.lastIndex - 1].packageName
        if (a == b || a in hiddenPkgs || b in hiddenPkgs) return

        var alternatingCount = 2
        var idx = tail.lastIndex - 2
        var expected = a
        while (idx >= 0) {
            if (tail[idx].packageName != expected) break
            alternatingCount++
            expected = if (expected == a) b else a
            idx--
        }

        val transitions = alternatingCount - 1
        if (transitions < MIN_BOUNCE_TRANSITIONS) return

        val firstVisit = tail[tail.size - alternatingCount]
        val lastVisit = tail[tail.lastIndex]
        if (lastVisit.timestampMs - firstVisit.timestampMs > BOUNCE_WINDOW_MS) return
        if (nowMs - lastVisit.timestampMs > SUGGESTION_TTL_MS) return

        val key = pairKey(a, b)
        val cooldown = dismissedUntilMs[key] ?: 0L
        if (nowMs < cooldown) return

        activeSuggestion = SplitPairSuggestion(
            appAPackage = a,
            appBPackage = b,
            detectedAtMs = lastVisit.timestampMs,
            transitions = transitions
        )
    }

    private fun pairKey(a: String, b: String): String =
        if (a <= b) "$a|$b" else "$b|$a"

    companion object {
        const val BOUNCE_WINDOW_MS = 30_000L
        const val SUGGESTION_TTL_MS = 45_000L
        const val DISMISS_COOLDOWN_MS = 120_000L
        const val MIN_BOUNCE_TRANSITIONS = 3
        private const val MAX_HISTORY = 16
    }
}
