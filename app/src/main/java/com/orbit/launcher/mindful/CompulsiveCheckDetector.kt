package com.orbit.launcher.mindful

import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.smartspace.SmartspacePrioritizer
import java.util.Calendar

data class AutoMindfulTrigger(
    val packageName: String,
    val spentMinutes: Int,
    val limitMinutes: Int,
    val expiresAtMs: Long
)

/**
 * Simple, time-based Smart Auto-Mindful engine.
 *
 * Instead of flagging brief utility checks, this triggers Mindful Pause only when the user
 * has genuinely spent too much time in a single non-exempt app today (default 30m/day).
 *
 * Works seamlessly in two ways:
 * 1. Primary (Play & Full editions): Evaluates Android Usage Access daily screen time on launch.
 * 2. Fallback (Full edition with Accessibility): Accumulates active foreground session time today
 *    in-memory (resetting daily at local midnight) if Usage Access has not been granted.
 */
class CompulsiveCheckDetector {

    private data class ActiveAutoMindful(
        val spentMinutes: Int,
        val limitMinutes: Int,
        val expiresAtMs: Long
    )

    private var trackedDayKey: Int = -1
    private var activePkg: String? = null
    private var activeEnteredAtMs: Long = 0L
    private val trackedTodayMs = HashMap<String, Long>()
    private val autoMindful = HashMap<String, ActiveAutoMindful>()
    private val snoozedUntil = HashMap<String, Long>()

    /**
     * Returns true when [packageName] should never be auto-flagged (system utilities, OEM apps,
     * navigation/maps, hidden apps, permanent Mindful apps, or Orbit itself).
     */
    fun isExempt(
        packageName: String,
        orbitPackage: String,
        hiddenApps: Set<String>,
        permanentMindfulPackages: Set<String>,
        dynamicExemptPackages: Set<String> = emptySet()
    ): Boolean {
        val clean = packageName.trim()
        if (clean.isEmpty()) return true
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        return clean == orbitPackage ||
            clean in hiddenPkgs ||
            clean in EXEMPT_PACKAGES ||
            clean in dynamicExemptPackages ||
            clean in permanentMindfulPackages
    }

    @Synchronized
    fun isSnoozed(packageName: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        pruneExpiredLocked(nowMs)
        val exp = snoozedUntil[packageName] ?: return false
        return nowMs < exp
    }

    /**
     * Evaluates whether [packageName] should show an automatic Mindful Pause right now based on
     * today's single-app foreground time ([todayUsageMs] from Usage Access and/or tracked sessions).
     *
     * Returns a user-facing reason string (e.g., "Spent 52m today — over your 45m daily limit"),
     * or `null` if the app should launch normally.
     */
    @Synchronized
    fun evaluateForLaunch(
        packageName: String,
        todayUsageMs: Long?,
        dailyLimitMinutes: Int = DEFAULT_DAILY_LIMIT_MINUTES,
        enabled: Boolean,
        orbitPackage: String,
        hiddenApps: Set<String>,
        permanentMindfulPackages: Set<String>,
        dynamicExemptPackages: Set<String> = emptySet(),
        nowMs: Long = System.currentTimeMillis()
    ): String? {
        if (!enabled) return null
        val clean = packageName.trim()
        if (isExempt(clean, orbitPackage, hiddenApps, permanentMindfulPackages, dynamicExemptPackages)) {
            return null
        }

        rollDayIfNeededLocked(nowMs)
        pruneExpiredLocked(nowMs)

        val snoozeExp = snoozedUntil[clean] ?: 0L
        if (nowMs < snoozeExp) return null

        val safeLimitMin = dailyLimitMinutes.coerceIn(MIN_DAILY_LIMIT_MINUTES, MAX_DAILY_LIMIT_MINUTES)
        val limitMs = safeLimitMin * 60_000L
        val trackedMs = trackedTodayMs[clean] ?: 0L
        val effectiveMs = maxOf(todayUsageMs ?: 0L, trackedMs)

        if (effectiveMs >= limitMs) {
            val spentMin = (effectiveMs / 60_000L).toInt().coerceAtLeast(safeLimitMin)
            autoMindful[clean] = ActiveAutoMindful(
                spentMinutes = spentMin,
                limitMinutes = safeLimitMin,
                expiresAtMs = nowMs + AUTO_MINDFUL_DURATION_MS
            )
            return formatOverLimitReason(spentMin, safeLimitMin)
        }

        autoMindful.remove(clean)
        return null
    }

    /**
     * Records foreground package transitions (used when Accessibility is active) to accumulate
     * active single-app foreground time today as a fallback when Usage Access is not granted.
     */
    @Synchronized
    fun recordForeground(
        newPackage: String,
        nowMs: Long,
        enabled: Boolean,
        orbitPackage: String,
        hiddenApps: Set<String>,
        permanentMindfulPackages: Set<String>,
        dailyLimitMinutes: Int = DEFAULT_DAILY_LIMIT_MINUTES,
        dynamicExemptPackages: Set<String> = emptySet()
    ): AutoMindfulTrigger? {
        if (!enabled) {
            clearLocked()
            return null
        }

        val cleanNew = newPackage.trim()
        if (cleanNew.isEmpty()) return null

        rollDayIfNeededLocked(nowMs)
        pruneExpiredLocked(nowMs)

        val prev = activePkg
        val prevEntered = activeEnteredAtMs
        if (prev == cleanNew) return null

        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        val safeLimitMin = dailyLimitMinutes.coerceIn(MIN_DAILY_LIMIT_MINUTES, MAX_DAILY_LIMIT_MINUTES)
        val limitMs = safeLimitMin * 60_000L

        flushActiveDurationLocked(
            prev = prev,
            prevEntered = prevEntered,
            nowMs = nowMs,
            orbitPackage = orbitPackage,
            hiddenPkgs = hiddenPkgs,
            permanentMindfulPackages = permanentMindfulPackages,
            dynamicExemptPackages = dynamicExemptPackages,
            safeLimitMin = safeLimitMin,
            limitMs = limitMs
        )

        activePkg = cleanNew
        activeEnteredAtMs = nowMs

        if (isExemptWithSet(cleanNew, orbitPackage, hiddenPkgs, permanentMindfulPackages, dynamicExemptPackages)) {
            return null
        }

        val snoozeExp = snoozedUntil[cleanNew] ?: 0L
        if (nowMs < snoozeExp) return null

        val spentMs = trackedTodayMs[cleanNew] ?: 0L
        if (spentMs >= limitMs) {
            val spentMin = (spentMs / 60_000L).toInt().coerceAtLeast(safeLimitMin)
            val expiresAt = nowMs + AUTO_MINDFUL_DURATION_MS
            autoMindful[cleanNew] = ActiveAutoMindful(
                spentMinutes = spentMin,
                limitMinutes = safeLimitMin,
                expiresAtMs = expiresAt
            )
            return AutoMindfulTrigger(
                packageName = cleanNew,
                spentMinutes = spentMin,
                limitMinutes = safeLimitMin,
                expiresAtMs = expiresAt
            )
        }
        return null
    }

    @Synchronized
    fun onScreenOff(
        nowMs: Long,
        enabled: Boolean,
        orbitPackage: String,
        hiddenApps: Set<String>,
        permanentMindfulPackages: Set<String>,
        dailyLimitMinutes: Int = DEFAULT_DAILY_LIMIT_MINUTES,
        dynamicExemptPackages: Set<String> = emptySet()
    ) {
        if (!enabled) {
            clearLocked()
            return
        }
        rollDayIfNeededLocked(nowMs)
        pruneExpiredLocked(nowMs)
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)
        val safeLimitMin = dailyLimitMinutes.coerceIn(MIN_DAILY_LIMIT_MINUTES, MAX_DAILY_LIMIT_MINUTES)
        val limitMs = safeLimitMin * 60_000L
        flushActiveDurationLocked(
            prev = activePkg,
            prevEntered = activeEnteredAtMs,
            nowMs = nowMs,
            orbitPackage = orbitPackage,
            hiddenPkgs = hiddenPkgs,
            permanentMindfulPackages = permanentMindfulPackages,
            dynamicExemptPackages = dynamicExemptPackages,
            safeLimitMin = safeLimitMin,
            limitMs = limitMs
        )
        activePkg = null
        activeEnteredAtMs = 0L
    }

    private fun isExemptWithSet(
        clean: String,
        orbitPackage: String,
        hiddenPkgs: Set<String>,
        permanentMindfulPackages: Set<String>,
        dynamicExemptPackages: Set<String>
    ): Boolean = clean.isEmpty() ||
        clean == orbitPackage ||
        clean in hiddenPkgs ||
        clean in EXEMPT_PACKAGES ||
        clean in dynamicExemptPackages ||
        clean in permanentMindfulPackages

    private fun flushActiveDurationLocked(
        prev: String?,
        prevEntered: Long,
        nowMs: Long,
        orbitPackage: String,
        hiddenPkgs: Set<String>,
        permanentMindfulPackages: Set<String>,
        dynamicExemptPackages: Set<String>,
        safeLimitMin: Int,
        limitMs: Long
    ) {
        if (prev.isNullOrBlank() || prevEntered <= 0L) return
        if (isExemptWithSet(prev, orbitPackage, hiddenPkgs, permanentMindfulPackages, dynamicExemptPackages)) return
        val rawDuration = nowMs - prevEntered
        if (rawDuration >= MIN_TRACKED_SESSION_MS) {
            val clampedDuration = rawDuration.coerceAtMost(MAX_SINGLE_SESSION_MS)
            val updated = (trackedTodayMs[prev] ?: 0L) + clampedDuration
            trackedTodayMs[prev] = updated
            if (updated >= limitMs && nowMs >= (snoozedUntil[prev] ?: 0L)) {
                val spentMin = (updated / 60_000L).toInt().coerceAtLeast(safeLimitMin)
                autoMindful[prev] = ActiveAutoMindful(
                    spentMinutes = spentMin,
                    limitMinutes = safeLimitMin,
                    expiresAtMs = nowMs + AUTO_MINDFUL_DURATION_MS
                )
            }
        }
    }

    @Synchronized
    fun activeReason(packageName: String, nowMs: Long = System.currentTimeMillis()): String? {
        rollDayIfNeededLocked(nowMs)
        pruneExpiredLocked(nowMs)
        val entry = autoMindful[packageName] ?: return null
        return formatOverLimitReason(entry.spentMinutes, entry.limitMinutes)
    }

    @Synchronized
    fun activePackages(nowMs: Long = System.currentTimeMillis()): Set<String> {
        rollDayIfNeededLocked(nowMs)
        pruneExpiredLocked(nowMs)
        return autoMindful.keys.toSet()
    }

    @Synchronized
    fun snoozeForOneHour(packageName: String, nowMs: Long = System.currentTimeMillis()) {
        if (packageName.isBlank()) return
        snoozedUntil[packageName] = nowMs + SNOOZE_DURATION_MS
        autoMindful.remove(packageName)
    }

    @Synchronized
    fun clear() {
        clearLocked()
    }

    private fun clearLocked() {
        trackedDayKey = -1
        activePkg = null
        activeEnteredAtMs = 0L
        trackedTodayMs.clear()
        autoMindful.clear()
        snoozedUntil.clear()
    }

    private fun rollDayIfNeededLocked(nowMs: Long) {
        val cal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val dayKey = cal.get(Calendar.YEAR) * 1000 + cal.get(Calendar.DAY_OF_YEAR)
        if (trackedDayKey != -1 && trackedDayKey != dayKey) {
            trackedTodayMs.clear()
            autoMindful.clear()
            snoozedUntil.clear()
            activeEnteredAtMs = nowMs
        }
        trackedDayKey = dayKey
    }

    private fun pruneExpiredLocked(nowMs: Long) {
        val autoIt = autoMindful.entries.iterator()
        while (autoIt.hasNext()) {
            if (nowMs >= autoIt.next().value.expiresAtMs) autoIt.remove()
        }
        val snoozeIt = snoozedUntil.entries.iterator()
        while (snoozeIt.hasNext()) {
            if (nowMs >= snoozeIt.next().value) snoozeIt.remove()
        }
    }

    companion object {
        const val DEFAULT_DAILY_LIMIT_MINUTES = 30
        const val MIN_DAILY_LIMIT_MINUTES = 15
        const val MAX_DAILY_LIMIT_MINUTES = 60
        const val MIN_TRACKED_SESSION_MS = 3_000L
        const val MAX_SINGLE_SESSION_MS = 3L * 60 * 60_000L
        const val AUTO_MINDFUL_DURATION_MS = 60L * 60_000L
        const val SNOOZE_DURATION_MS = 60L * 60_000L

        fun formatMinutes(minutes: Int): String {
            val safe = minutes.coerceAtLeast(1)
            val h = safe / 60
            val m = safe % 60
            return when {
                h > 0 && m > 0 -> "${h}h ${m}m"
                h > 0 -> "${h}h"
                else -> "${m}m"
            }
        }

        fun formatOverLimitReason(spentMinutes: Int, limitMinutes: Int): String =
            "Spent ${formatMinutes(spentMinutes)} today — over your ${formatMinutes(limitMinutes)} daily limit"

        internal val EXEMPT_PACKAGES = setOf(
            "com.android.settings",
            "com.android.dialer",
            "com.google.android.dialer",
            "com.android.contacts",
            "com.google.android.contacts",
            "com.google.android.GoogleCamera",
            "com.android.camera",
            "com.android.camera2",
            "com.android.deskclock",
            "com.google.android.deskclock",
            "com.android.calculator",
            "com.android.calculator2",
            "com.google.android.calculator",
            "com.android.emergency",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.vending",
            // Navigation & Maps (long road-trip sessions should never be paused)
            "com.google.android.apps.maps",
            "com.waze",
            "com.here.app.maps",
            "com.ubercab.driver",
            // Samsung One UI core utilities
            "com.samsung.android.dialer",
            "com.samsung.android.incallui",
            "com.samsung.android.app.contacts",
            "com.sec.android.app.camera",
            "com.sec.android.app.clockpackage",
            "com.sec.android.app.popupcalculator",
            "com.samsung.android.honeyboard",
            "com.samsung.android.app.cocktailbarservice",
            // Xiaomi HyperOS / MIUI core utilities
            "com.miui.calculator",
            "com.miui.securitycenter",
            "com.miui.packageinstaller",
            "com.xiaomi.midrop",
            // OnePlus / Oppo / ColorOS / Realme core utilities
            "com.oneplus.camera",
            "com.oplus.camera",
            "com.oneplus.deskclock",
            "com.coloros.alarmclock",
            "com.oneplus.calculator",
            "com.coloros.calculator",
            "com.oplus.securitypermission",
            // Vivo / iQOO core utilities
            "com.vivo.camera",
            "com.android.BBKClock",
            "com.vivo.calculator",
            // Motorola & Nothing core utilities
            "com.motorola.camera3",
            "com.motorola.camera2",
            "com.nothing.camera"
        ) + OrbitAccessibilityService.SYSTEM_LAUNCHER_RECENTS_PACKAGES
    }
}
