package com.orbit.launcher.mindful

import com.orbit.launcher.OrbitAccessibilityService
import com.orbit.launcher.smartspace.SmartspacePrioritizer

data class AutoMindfulTrigger(
    val packageName: String,
    val checkCount: Int,
    val windowMinutes: Int,
    val expiresAtMs: Long
)

/**
 * Pure Kotlin, zero-polling Compulsive-Check Guard ("Smart Auto-Mindful").
 *
 * Watches Accessibility package transitions ONLY when enabled. When a user opens
 * a non-exempt app in rapid micro-bursts (e.g. 4 checks in 12 minutes, each under 30s),
 * it temporarily enables Orbit's Mindful Pause overlay on just that app for 1 hour.
 */
class CompulsiveCheckDetector {

    private data class ActiveAutoMindful(
        val checkCount: Int,
        val expiresAtMs: Long
    )

    private var activePkg: String? = null
    private var activeEnteredAtMs: Long = 0L
    private val microChecks = HashMap<String, ArrayDeque<Long>>()
    private val autoMindful = HashMap<String, ActiveAutoMindful>()
    private val snoozedUntil = HashMap<String, Long>()

    @Synchronized
    fun recordForeground(
        newPackage: String,
        nowMs: Long,
        enabled: Boolean,
        orbitPackage: String,
        hiddenApps: Set<String>,
        permanentMindfulPackages: Set<String>,
        thresholdChecks: Int = DEFAULT_THRESHOLD,
        dynamicExemptPackages: Set<String> = emptySet()
    ): AutoMindfulTrigger? {
        if (!enabled) {
            clearLocked()
            return null
        }

        val cleanNew = newPackage.trim()
        if (cleanNew.isEmpty()) return null

        val prev = activePkg
        val prevEntered = activeEnteredAtMs
        if (prev == cleanNew) return null

        val safeThreshold = thresholdChecks.coerceIn(3, 6)
        val hiddenPkgs = SmartspacePrioritizer.extractHiddenPackages(hiddenApps)

        // Closing a micro-session in `prev` counts toward compulsive checks if short (1s..30s)
        if (!prev.isNullOrBlank() &&
            prev != orbitPackage &&
            prev !in hiddenPkgs &&
            prev !in EXEMPT_PACKAGES &&
            prev !in dynamicExemptPackages &&
            prev !in permanentMindfulPackages &&
            prevEntered > 0L
        ) {
            val durationMs = nowMs - prevEntered
            if (durationMs in MIN_QUICK_SESSION_MS..MAX_QUICK_SESSION_MS) {
                val deque = microChecks.getOrPut(prev) { ArrayDeque() }
                deque.addLast(nowMs)
                while (deque.isNotEmpty() && nowMs - deque.first() > WINDOW_MS) {
                    deque.removeFirst()
                }
            }
        }

        activePkg = cleanNew
        activeEnteredAtMs = nowMs

        if (cleanNew == orbitPackage ||
            cleanNew in hiddenPkgs ||
            cleanNew in EXEMPT_PACKAGES ||
            cleanNew in dynamicExemptPackages ||
            cleanNew in permanentMindfulPackages
        ) {
            return null
        }

        pruneExpiredLocked(nowMs)
        val snoozeExp = snoozedUntil[cleanNew] ?: 0L
        if (nowMs < snoozeExp) return null

        if (autoMindful.containsKey(cleanNew)) return null

        val deque = microChecks[cleanNew] ?: return null
        while (deque.isNotEmpty() && nowMs - deque.first() > WINDOW_MS) {
            deque.removeFirst()
        }

        // Opening again on top of `safeThreshold - 1` recent quick checks hits the threshold
        val requiredPrior = safeThreshold - 1
        if (deque.size >= requiredPrior) {
            val count = deque.size + 1
            val expiresAt = nowMs + AUTO_MINDFUL_DURATION_MS
            autoMindful[cleanNew] = ActiveAutoMindful(checkCount = count, expiresAtMs = expiresAt)
            return AutoMindfulTrigger(
                packageName = cleanNew,
                checkCount = count,
                windowMinutes = (WINDOW_MS / 60_000L).toInt(),
                expiresAtMs = expiresAt
            )
        }
        return null
    }

    @Synchronized
    fun activeReason(packageName: String, nowMs: Long = System.currentTimeMillis()): String? {
        pruneExpiredLocked(nowMs)
        val entry = autoMindful[packageName] ?: return null
        return "${entry.checkCount} quick checks in 12m — pause before opening?"
    }

    @Synchronized
    fun activePackages(nowMs: Long = System.currentTimeMillis()): Set<String> {
        pruneExpiredLocked(nowMs)
        return autoMindful.keys.toSet()
    }

    @Synchronized
    fun snoozeForOneHour(packageName: String, nowMs: Long = System.currentTimeMillis()) {
        if (packageName.isBlank()) return
        snoozedUntil[packageName] = nowMs + SNOOZE_DURATION_MS
        autoMindful.remove(packageName)
        microChecks.remove(packageName)
    }

    @Synchronized
    fun clear() {
        clearLocked()
    }

    private fun clearLocked() {
        activePkg = null
        activeEnteredAtMs = 0L
        microChecks.clear()
        autoMindful.clear()
        snoozedUntil.clear()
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
        val checkIt = microChecks.entries.iterator()
        while (checkIt.hasNext()) {
            val dq = checkIt.next().value
            while (dq.isNotEmpty() && nowMs - dq.first() > WINDOW_MS) {
                dq.removeFirst()
            }
            if (dq.isEmpty()) checkIt.remove()
        }
    }

    companion object {
        const val WINDOW_MS = 12L * 60_000L
        const val MIN_QUICK_SESSION_MS = 1_000L
        const val MAX_QUICK_SESSION_MS = 30_000L
        const val AUTO_MINDFUL_DURATION_MS = 60L * 60_000L
        const val SNOOZE_DURATION_MS = 60L * 60_000L
        const val DEFAULT_THRESHOLD = 4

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
            "com.google.android.calculator",
            "com.android.calculator2",
            "com.android.emergency",
            "com.android.packageinstaller",
            "com.google.android.packageinstaller",
            "com.android.permissioncontroller",
            "com.google.android.permissioncontroller",
            "com.android.vending",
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
            "com.android.camera",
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
