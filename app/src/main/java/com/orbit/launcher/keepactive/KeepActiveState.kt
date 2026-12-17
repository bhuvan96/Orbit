package com.orbit.launcher.keepactive

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class KeepActiveStatus {
    RUNNING,
    PAUSED_SWITCHED_APP,
    PAUSED_CALL
}

data class KeepActiveSession(
    val packageName: String,
    val appLabel: String,
    val userSerial: Long = 0L,
    val durationMinutes: Int,
    val pulseIntervalMinutes: Int = 2,
    val pocketShieldEnabled: Boolean = true,
    val microScrollEnabled: Boolean = true,
    val lockOnFinish: Boolean = true,
    val startedAtMs: Long,
    val expiresAtMs: Long,
    val lastPulseAtMs: Long = startedAtMs,
    val pulseCount: Int = 0,
    val status: KeepActiveStatus = KeepActiveStatus.RUNNING,
    val shieldActive: Boolean = false
) {
    fun remainingMs(nowMs: Long): Long = (expiresAtMs - nowMs).coerceAtLeast(0L)
}

/**
 * Pure, testable policy engine governing Keep-Active safety guards:
 * - Low battery cutoff (<=15% unplugged)
 * - Incoming call / dialer detection
 * - Foreground package verification before dispatching micro-scroll pulses
 * - Auto-pause when the user switches to a different app
 */
object KeepActivePolicy {

    const val LOW_BATTERY_CUTOFF_PERCENT = 15

    private val dialerKeywords = listOf(
        "dialer",
        "incallui",
        "telecom",
        "phone"
    )

    fun isDialerOrCallPackage(pkg: String): Boolean {
        val lower = pkg.lowercase()
        if (lower == "com.android.phone" || lower == "com.android.server.telecom") return true
        return dialerKeywords.any { lower.contains(it) }
    }

    fun shouldAbortForLowBattery(batteryPercent: Int, isCharging: Boolean): Boolean {
        if (isCharging) return false
        return batteryPercent in 1..LOW_BATTERY_CUTOFF_PERCENT
    }

    fun nextStatusForForegroundChange(
        session: KeepActiveSession,
        newForegroundPackage: String?,
        orbitPackage: String
    ): KeepActiveStatus {
        val pkg = newForegroundPackage?.trim().orEmpty()
        if (pkg.isEmpty()) return session.status
        if (isDialerOrCallPackage(pkg)) return KeepActiveStatus.PAUSED_CALL
        if (pkg == session.packageName) return KeepActiveStatus.RUNNING
        if (pkg == orbitPackage) {
            // Returning briefly to Orbit (e.g., checking Smartspace) pauses pulses until back in target app
            return if (session.status == KeepActiveStatus.PAUSED_CALL) {
                KeepActiveStatus.PAUSED_CALL
            } else {
                KeepActiveStatus.PAUSED_SWITCHED_APP
            }
        }
        return KeepActiveStatus.PAUSED_SWITCHED_APP
    }

    fun shouldDispatchPulse(
        session: KeepActiveSession,
        nowMs: Long,
        foregroundPackage: String?,
        accessibilityEnabled: Boolean
    ): Boolean {
        if (!session.microScrollEnabled) return false
        if (!accessibilityEnabled) return false
        if (session.status != KeepActiveStatus.RUNNING) return false
        if (nowMs >= session.expiresAtMs) return false
        // Strictly verify target app is active in foreground (or foreground not yet observed right after launch)
        if (!foregroundPackage.isNullOrBlank() && foregroundPackage != session.packageName) {
            return false
        }
        val intervalMs = session.pulseIntervalMinutes.coerceIn(1, 5) * 60_000L
        return (nowMs - session.lastPulseAtMs) >= intervalMs
    }

    /**
     * Formats remaining Keep-Active time at minute resolution ("14m left" or "<1m left") so
     * Pocket Touch Shield & ongoing notification stay synchronized without waking every second.
     */
    fun formatRemainingMinutesLabel(remainingMs: Long): String {
        if (remainingMs <= 0L) return "0m left"
        if (remainingMs < 60_000L) return "<1m left"
        val remMin = ((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1L)
        return "${remMin}m left"
    }

    /**
     * Computes exact milliseconds until the next meaningful Keep-Active event:
     * 1. Session expiration (`expiresAtMs`)
     * 2. Next displayed minute rollover (for Pocket Shield & ongoing notification)
     * 3. Next scheduled micro-scroll pulse (when running & accessibility active)
     *
     * Replaces fixed 1s/5s polling loops with boundary-aligned wakeups (~1 wake/min).
     */
    fun computeNextTickDelayMs(
        session: KeepActiveSession,
        nowMs: Long,
        launchGraceUntilMs: Long = 0L,
        pulseInFlight: Boolean = false,
        accessibilityEnabled: Boolean = false
    ): Long {
        val remMs = session.expiresAtMs - nowMs
        if (remMs <= 0L) return 0L

        // Next minute boundary where displayed label ("14m left" -> "13m left" -> "<1m left") flips
        val nextMinuteBoundaryMs = if (remMs <= 60_000L) {
            remMs
        } else {
            val remMod = remMs % 60_000L
            // When remMs == 60_000L * k, add 50ms cushion so remMs crosses below the boundary cleanly
            val rawFlip = if (remMod == 0L) 60_000L else remMod
            minOf(remMs, rawFlip + 50L)
        }

        var nextDelay = minOf(remMs, nextMinuteBoundaryMs)

        if (session.microScrollEnabled &&
            accessibilityEnabled &&
            session.status == KeepActiveStatus.RUNNING &&
            !pulseInFlight
        ) {
            val intervalMs = session.pulseIntervalMinutes.coerceIn(1, 5) * 60_000L
            val pulseDueAtMs = maxOf(session.lastPulseAtMs + intervalMs, launchGraceUntilMs)
            val pulseDelayMs = if (pulseDueAtMs > nowMs) {
                pulseDueAtMs - nowMs
            } else {
                // Fallback retry backoff if a foreground event was missed; avoids tight spin-loops
                15_000L
            }
            nextDelay = minOf(nextDelay, pulseDelayMs)
        }

        return minOf(remMs, nextDelay).coerceAtLeast(250L)
    }
}

object KeepActiveRegistry {
    private val _session = MutableStateFlow<KeepActiveSession?>(null)
    val session: StateFlow<KeepActiveSession?> = _session.asStateFlow()

    fun update(session: KeepActiveSession?) {
        _session.value = session
    }
}
