package com.orbit.launcher.smartspace

import java.util.Locale

data class PickupCodeItem(
    val key: String,
    val packageName: String,
    val appLabel: String,
    val code: String,
    val kindLabel: String,
    val summary: String,
    val postTimeMs: Long
)

/**
 * Pure Kotlin radar that extracts locker PINs, order pickup numbers, and flight gates
 * from notifications Orbit already receives—zero extra listeners, zero polling.
 */
object PickupCodeRadarEngine {

    const val TTL_MS = 2L * 60L * 60L * 1000L // 2 hours

    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val EMAIL_REGEX = Regex("""\b[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}\b""")

    private val PROMO_HINTS = listOf(
        "% off", "promo", "coupon", "flash sale", "discount", "limited time", "earn points"
    )
    private val LOGIN_OTP_HINTS = listOf(
        "verification code", "verify your", "sign in", "log in", "login code",
        "2fa", "two-factor", "one-time password", "one time password", "security code"
    )
    private val PICKUP_READY_HINTS = listOf(
        "ready for pickup", "order is ready", "drive up", "curbside",
        "ready to pick up", "pickup ready", "amazon locker", "locker", "ready at counter"
    )

    private val LOCKER_CODE_REGEX = Regex(
        """(?i)\b(?:locker|hub|parcel|pickup)\s+(?:code|pin)\s*(?:is|:|#|-)?\s*([A-Z0-9]{4,8})\b"""
    )
    private val PICKUP_ORDER_REGEX = Regex(
        """(?i)\b(?:order|pickup|confirmation|code|#)\s*(?:#|no\.?|number|code|id)?\s*(?:is|:|=|-|\s)*#?([A-Z0-9]{3,10})\b"""
    )
    private val GATE_REGEX = Regex("""(?i)\bgate\s+([A-Z]?\d{1,3}[A-Z]?)\b""")

    fun extract(
        notifications: List<ActiveNotificationItem>,
        hiddenPackages: Set<String>,
        nowMs: Long,
        dismissedKeys: Set<String> = emptySet()
    ): PickupCodeItem? {
        if (notifications.isEmpty()) return null
        val sorted = notifications.sortedByDescending { it.postTimeMs }
        for (item in sorted) {
            if (item.packageName in hiddenPackages || item.key in dismissedKeys) continue
            val age = nowMs - item.postTimeMs
            if (age !in 0L..TTL_MS) continue

            val rawCombined = "${item.title} ${item.text}".replace('\u00A0', ' ').trim()
            if (rawCombined.isEmpty()) continue
            val cleaned = rawCombined
                .replace(URL_REGEX, " ")
                .replace(EMAIL_REGEX, " ")
            val lower = cleaned.lowercase(Locale.US)

            if (PROMO_HINTS.any { it in lower }) continue
            if (LOGIN_OTP_HINTS.any { it in lower }) continue

            val app = item.appLabel.ifBlank { item.packageName.substringAfterLast('.') }

            // 1. Locker / Parcel Hub code
            val lockerCode = LOCKER_CODE_REGEX.findAll(cleaned)
                .map { it.groupValues[1].uppercase(Locale.US) }
                .firstOrNull { candidate -> candidate.any { it.isDigit() } }
            if (lockerCode != null) {
                return PickupCodeItem(
                    key = item.key,
                    packageName = item.packageName,
                    appLabel = app,
                    code = lockerCode,
                    kindLabel = "Locker Code",
                    summary = (item.title.ifBlank { item.text }).trim().take(72),
                    postTimeMs = item.postTimeMs
                )
            }

            // 2. Pickup / Order ready code
            if (PICKUP_READY_HINTS.any { it in lower }) {
                val orderCode = PICKUP_ORDER_REGEX.findAll(cleaned)
                    .map { it.groupValues[1].uppercase(Locale.US) }
                    .firstOrNull { candidate -> candidate.any { it.isDigit() } }
                if (orderCode != null) {
                    return PickupCodeItem(
                        key = item.key,
                        packageName = item.packageName,
                        appLabel = app,
                        code = orderCode,
                        kindLabel = "Pickup #",
                        summary = (item.title.ifBlank { item.text }).trim().take(72),
                        postTimeMs = item.postTimeMs
                    )
                }
            }

            // 3. Flight Gate
            val hasFlightContext = lower.contains("boarding") ||
                lower.contains("flight") ||
                lower.contains("terminal") ||
                lower.contains("depart")
            if (hasFlightContext) {
                val gateMatch = GATE_REGEX.find(cleaned)
                if (gateMatch != null) {
                    val gate = gateMatch.groupValues[1].uppercase(Locale.US)
                    return PickupCodeItem(
                        key = item.key,
                        packageName = item.packageName,
                        appLabel = app,
                        code = gate,
                        kindLabel = "Gate",
                        summary = (item.title.ifBlank { item.text }).trim().take(72),
                        postTimeMs = item.postTimeMs
                    )
                }
            }
        }
        return null
    }
}
