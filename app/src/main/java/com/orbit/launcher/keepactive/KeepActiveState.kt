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
}

object KeepActiveRegistry {
    private val _session = MutableStateFlow<KeepActiveSession?>(null)
    val session: StateFlow<KeepActiveSession?> = _session.asStateFlow()

    fun update(session: KeepActiveSession?) {
        _session.value = session
    }
}
