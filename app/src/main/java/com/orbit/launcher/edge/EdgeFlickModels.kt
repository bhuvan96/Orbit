package com.orbit.launcher.edge

import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.NotificationSnapshot
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import kotlinx.serialization.Serializable
import kotlin.math.abs
import kotlin.math.roundToInt

@Serializable
enum class EdgeSide {
    RIGHT,
    LEFT
}

enum class EdgeHandleGesture {
    NONE,
    OPEN_PANEL,
    CMD_TAB_PREVIOUS
}

data class EdgeHandleConfig(
    val enabled: Boolean,
    val side: EdgeSide,
    val verticalPercent: Int,
    val heightDp: Int,
    val opacityPercent: Int,
    val hideInLandscape: Boolean,
    val pinnedApps: List<String>,
    val cmdTabEnabled: Boolean = true
)

data class CmdTabResolution(
    val activeForeground: String?,
    val targetPackage: String?
)

/**
 * Pure Kotlin state & geometry policy for Orbit's Universal Edge Flick Overlay.
 */
object EdgeFlickPolicy {

    const val MIN_VERTICAL_PERCENT = 15
    const val MAX_VERTICAL_PERCENT = 80
    const val DEFAULT_VERTICAL_PERCENT = 32

    const val MIN_HEIGHT_DP = 56
    const val MAX_HEIGHT_DP = 120
    const val DEFAULT_HEIGHT_DP = 78

    const val MIN_OPACITY_PERCENT = 20
    const val MAX_OPACITY_PERCENT = 90
    const val DEFAULT_OPACITY_PERCENT = 52

    const val MAX_PINNED_APPS = 5

    fun clampVerticalPercent(v: Int): Int =
        v.coerceIn(MIN_VERTICAL_PERCENT, MAX_VERTICAL_PERCENT)

    fun clampHeightDp(v: Int): Int =
        v.coerceIn(MIN_HEIGHT_DP, MAX_HEIGHT_DP)

    fun clampOpacityPercent(v: Int): Int =
        v.coerceIn(MIN_OPACITY_PERCENT, MAX_OPACITY_PERCENT)

    fun computeHandleY(
        screenHeightPx: Int,
        handleHeightPx: Int,
        verticalPercent: Int,
        topInsetPx: Int = 0,
        bottomInsetPx: Int = 0
    ): Int {
        val minY = topInsetPx.coerceAtLeast(0)
        val safeHandleH = handleHeightPx.coerceAtLeast(0)
        val maxY = (screenHeightPx - bottomInsetPx.coerceAtLeast(0) - safeHandleH).coerceAtLeast(minY)
        val clampedPct = clampVerticalPercent(verticalPercent)
        val span = (maxY - minY).coerceAtLeast(0)
        val rawY = minY + (span * (clampedPct / 100f)).roundToInt()
        return rawY.coerceIn(minY, maxY)
    }

    fun shouldShowHandle(
        enabled: Boolean,
        canDrawOverlays: Boolean,
        screenInteractive: Boolean,
        keyguardLocked: Boolean,
        orbitHomeVisible: Boolean,
        panelOpen: Boolean,
        isLandscape: Boolean,
        hideInLandscape: Boolean
    ): Boolean =
        enabled &&
            canDrawOverlays &&
            screenInteractive &&
            !keyguardLocked &&
            !orbitHomeVisible &&
            !panelOpen &&
            !(isLandscape && hideInLandscape)

    fun isInwardFlick(
        side: EdgeSide,
        dxPx: Float,
        dyPx: Float,
        minFlickPx: Float
    ): Boolean {
        val inward = when (side) {
            EdgeSide.RIGHT -> -dxPx
            EdgeSide.LEFT -> dxPx
        }
        return inward >= minFlickPx && inward > abs(dyPx) * 1.15f
    }

    fun classifyHandleSwipe(
        side: EdgeSide,
        dxPx: Float,
        dyPx: Float,
        minFlickPx: Float,
        cmdTabEnabled: Boolean = true
    ): EdgeHandleGesture {
        val inward = when (side) {
            EdgeSide.RIGHT -> -dxPx
            EdgeSide.LEFT -> dxPx
        }
        val upward = -dyPx
        if (cmdTabEnabled &&
            upward >= minFlickPx * 0.80f &&
            upward > abs(inward) * 1.10f
        ) {
            return EdgeHandleGesture.CMD_TAB_PREVIOUS
        }
        val clampedInward = inward.coerceAtLeast(0f)
        val clampedUpward = upward.coerceAtLeast(0f)
        val travelSq = clampedInward * clampedInward + clampedUpward * clampedUpward

        if (cmdTabEnabled &&
            upward >= minFlickPx * 0.65f &&
            inward >= -minFlickPx * 0.60f &&
            travelSq >= minFlickPx * minFlickPx &&
            upward >= inward * 0.58f
        ) {
            return EdgeHandleGesture.CMD_TAB_PREVIOUS
        }
        if (cmdTabEnabled && upward > 0f) {
            if (inward >= minFlickPx && inward > upward * 1.72f) {
                return EdgeHandleGesture.OPEN_PANEL
            }
            return EdgeHandleGesture.NONE
        }
        if (isInwardFlick(side, dxPx, dyPx, minFlickPx)) {
            return EdgeHandleGesture.OPEN_PANEL
        }
        return EdgeHandleGesture.NONE
    }

    fun resolveCmdTabTarget(
        accessibilityPkg: String?,
        accessibilityMs: Long,
        usageTimelineLatestPkg: String?,
        usageTimelineLatestMs: Long,
        trackerCurrentPkg: String?,
        trackerPreviousPkg: String?,
        usageOrderedRecentsMostRecentFirst: List<String>,
        storeRecentPackagesMostRecentFirst: List<String>
    ): CmdTabResolution {
        val aPkg = accessibilityPkg?.trim()?.takeIf { it.isNotEmpty() }
        val uPkg = usageTimelineLatestPkg?.trim()?.takeIf { it.isNotEmpty() }
        val tCurr = trackerCurrentPkg?.trim()?.takeIf { it.isNotEmpty() }
        val tPrev = trackerPreviousPkg?.trim()?.takeIf { it.isNotEmpty() }

        val activeFg = when {
            aPkg != null && uPkg != null -> if (usageTimelineLatestMs > accessibilityMs) uPkg else aPkg
            else -> uPkg ?: aPkg ?: tCurr ?: usageOrderedRecentsMostRecentFirst.firstOrNull { it.isNotBlank() }?.trim()
        }

        val targetPkg = tPrev?.takeIf { it != activeFg }
            ?: tCurr?.takeIf { it != activeFg }
            ?: usageOrderedRecentsMostRecentFirst.asSequence()
                .map { it.trim() }
                .firstOrNull { it.isNotEmpty() && it != activeFg }
            ?: if (activeFg != null) {
                storeRecentPackagesMostRecentFirst.asSequence()
                    .map { it.trim() }
                    .firstOrNull { it.isNotEmpty() && it != activeFg }
            } else {
                storeRecentPackagesMostRecentFirst.asSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .elementAtOrNull(1)
            }

        return CmdTabResolution(
            activeForeground = activeFg,
            targetPackage = targetPkg
        )
    }

    fun selectFreshOtp(
        snapshot: NotificationSnapshot,
        hiddenApps: Set<String>,
        nowMs: Long
    ): ActiveNotificationItem? {
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        return snapshot.notifications
            .asSequence()
            .filter { item ->
                item.packageName !in hiddenPkgs &&
                    SmartspacePrioritizer.isFreshOtpCandidate(item, nowMs)
            }
            .maxByOrNull { it.postTimeMs }
    }

    fun formatOtpCodeSpaced(code: String): String {
        val clean = code.trim()
        return if (clean.length == 6 && clean.all { it.isDigit() }) {
            "${clean.substring(0, 3)} ${clean.substring(3)}"
        } else {
            clean
        }
    }

    fun resolveQuickApps(
        allApps: List<AppEntry>,
        pinnedKeys: List<String>,
        predicted: List<AppEntry>,
        hiddenApps: Set<String>,
        currentForegroundPackage: String?,
        limit: Int = MAX_PINNED_APPS
    ): List<AppEntry> {
        if (limit <= 0 || allApps.isEmpty()) return emptyList()

        val byStorageKey = HashMap<String, AppEntry>(allApps.size)
        for (app in allApps) {
            byStorageKey[app.key.storageKey] = app
        }

        fun isEligible(app: AppEntry): Boolean {
            if (app.key.storageKey in hiddenApps) return false
            if (!currentForegroundPackage.isNullOrBlank() &&
                app.key.packageName == currentForegroundPackage
            ) {
                return false
            }
            return true
        }

        val out = ArrayList<AppEntry>(limit)
        val seenKeys = HashSet<String>(limit * 2)

        for (rawKey in pinnedKeys) {
            if (out.size >= limit) return out
            val key = rawKey.trim()
            val entry = byStorageKey[key] ?: continue
            if (!isEligible(entry)) continue
            if (seenKeys.add(entry.key.storageKey)) {
                out += entry
            }
        }

        for (entry in predicted) {
            if (out.size >= limit) return out
            val canonical = byStorageKey[entry.key.storageKey] ?: entry
            if (!isEligible(canonical)) continue
            if (seenKeys.add(canonical.key.storageKey)) {
                out += canonical
            }
        }

        if (out.size < limit) {
            val remaining = allApps.asSequence()
                .filter { isEligible(it) && it.key.storageKey !in seenKeys }
                .sortedBy { it.normalizedLabel }
            for (entry in remaining) {
                if (out.size >= limit) break
                if (seenKeys.add(entry.key.storageKey)) {
                    out += entry
                }
            }
        }

        return out
    }
}
