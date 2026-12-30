package com.orbit.launcher.smartspace

import com.orbit.launcher.core.LiveProgressInfo
import com.orbit.launcher.core.LiveProgressSegment
import java.util.Locale

enum class LiveActivityKind {
    CALL_OR_MEETING,
    RIDE,
    DELIVERY,
    FLIGHT,
    PACKAGE,
    TIMER,
    SPORTS,
    GENERIC
}

data class CopyableLiveCode(
    val code: String,
    val chipLabel: String,
    val isSensitive: Boolean = false
)

data class LiveActivityClassification(
    val kind: LiveActivityKind,
    val chipText: String,
    val inferredProgress: LiveProgressInfo?,
    val copyableCode: CopyableLiveCode?
)

/**
 * Pure JVM-testable recognizer for real-world Live Activity notifications (rides, food deliveries,
 * flights, package deliveries), stage-inferred progress bars, ETA/gate chips, and one-tap copyable
 * PINs / pickup / order / tracking codes.
 */
object LiveActivityClassifier {

    private val RIDE_PACKAGES = setOf(
        "com.ubercab",
        "me.lyft.android",
        "com.waymo.carapp",
        "com.grabtaxi.passenger",
        "ee.mtakso.client",
        "com.olacabs.customer",
        "com.didiglobal.passenger",
        "com.rapido.passenger",
        "com.freenow.passenger"
    )

    private val DELIVERY_PACKAGES = setOf(
        "com.dd.doordash",
        "com.ubercab.eats",
        "com.grubhub.android",
        "com.instacart.client",
        "com.postmates.android",
        "com.deliveroo.orderapp",
        "in.swiggy.android",
        "com.application.zomato",
        "com.gopuff.customer",
        "com.shipt.groceries",
        "com.seamlessweb.android.view",
        "com.caviar.android"
    )

    private val FLIGHT_PACKAGES = setOf(
        "com.united.mobile.android",
        "com.delta.mobile.android",
        "com.aa.android",
        "com.southwestairlines.mobile",
        "com.jetblue.JetBlueAndroid",
        "com.alaskaairlines.android",
        "com.flightyapp",
        "com.tripit",
        "com.ryanair.cheapflights",
        "com.britishairways.mobile",
        "com.lufthansa.android.lufthansa",
        "com.aircanada",
        "com.emirates.ek.android",
        "com.qatarairways.qatarairways",
        "com.singaporeair.singaporeair"
    )

    private val PACKAGE_PACKAGES = setOf(
        "com.amazon.mShop.android.shopping",
        "com.ups.mobile.android",
        "com.fedex.ida.android",
        "com.usps",
        "com.dhl.exp.dhlmobile",
        "com.shopify.arrive",
        "com.aftership.AfterShip",
        "com.track17.android",
        "com.parcelapp"
    )

    private val COPYABLE_LIVE_KINDS = setOf(
        LiveActivityKind.RIDE,
        LiveActivityKind.DELIVERY,
        LiveActivityKind.FLIGHT,
        LiveActivityKind.PACKAGE
    )

    private val NON_COPYABLE_LIVE_KINDS = setOf(
        LiveActivityKind.GENERIC,
        LiveActivityKind.CALL_OR_MEETING,
        LiveActivityKind.TIMER,
        LiveActivityKind.SPORTS
    )

    private val PROMO_BLOCKLIST = listOf(
        "% off", "promo", "coupon", "deal", "flash sale", "subscribe", "limited time",
        "free delivery on your next", "miss you", "rate your", "how was your", "leave a tip",
        "earn points", "rewards", "recommend", "cart", "wishlist", "price drop"
    )

    private val ETA_REGEX = Regex("""(?i)\b(\d{1,2})\s*(?:min(?:ute)?s?)\b""")
    private val STOPS_AWAY_REGEX = Regex("""(?i)\b(\d{1,2})\s*stops?\s*away\b""")
    private val GATE_REGEX = Regex("""(?i)\bgate\s+([A-Z]?\d{1,3}[A-Z]?)\b""")
    private val FLIGHT_CODE_REGEX = Regex("""\b([A-Z]{2})\s?(\d{2,4})\b""")

    private val URL_REGEX = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val EMAIL_REGEX = Regex("""\b[a-zA-Z0-9._%+-]+@[a-zA-Z0-9.-]+\.[a-zA-Z]{2,}\b""")
    private val PHONE_LIKE_REGEX = Regex("""\b\d{3}[-.\s]\d{3}[-.\s]\d{4}\b""")
    private val TIME_LIKE_REGEX = Regex("""\b\d{1,2}:\d{2}\b""")
    private val CURRENCY_REGEX = Regex("""[$€£¥₹]\s*\d+(?:\.\d{1,2})?""")
    private val DURATION_OR_ORDINAL_REGEX = Regex(
        """(?i)^\d+(?:st|nd|rd|th|m|min|mins|h|hr|hrs|s|sec|secs|am|pm)$"""
    )

    private val PIN_CODE_REGEX = Regex(
        """(?i)\b(?:ride\s+pin|delivery\s+pin|pickup\s+code|locker\s+code|drop[- ]?off\s+code|one[- ]time\s+(?:password|passcode|code)|pin|passcode|otp)\s*(?:is|:|#|=|-|\s)*\b([A-Z0-9]{4,8})\b"""
    )
    private val ORDER_CODE_REGEX = Regex(
        """(?i)\b(?:order|pickup|confirmation|record\s+locator)\s*(?:#|no\.?|number|code|id)?\s*(?:is|:|=|-|\s)*#?([A-Z0-9]{3,8})\b"""
    )
    private val TRACKING_CODE_REGEX = Regex(
        """(?i)\btracking\s*(?:#|no\.?|number|id)?\s*(?:is|:|=|-|\s)*#?([A-Z0-9]{8,22})\b"""
    )

    /**
     * Returns true when a notification (ongoing OR fresh status alert) matches a rich
     * real-world Live Activity domain (ride, food delivery, flight, or parcel delivery).
     */
    fun detectDomainKind(
        packageName: String,
        channelId: String,
        title: String,
        text: String
    ): LiveActivityKind? {
        val combined = "$title $text".trim()
        if (combined.isEmpty()) return null
        val lower = combined.lowercase(Locale.US)
        val chanLower = channelId.lowercase(Locale.US)

        if (PROMO_BLOCKLIST.any { it in lower } || chanLower.contains("promo") || chanLower.contains("marketing")) {
            return null
        }

        // 1. Rides
        val hasRideSignals = lower.contains("driver is") ||
            lower.contains("driver arriving") ||
            lower.contains("meet your driver") ||
            lower.contains("pickup in") ||
            lower.contains("heading to your destination") ||
            lower.contains("ride pin") ||
            lower.contains("arriving in") && (lower.contains("pickup") || lower.contains("trip") || packageName in RIDE_PACKAGES) ||
            lower.contains("on your trip") ||
            lower.contains("drop-off in") ||
            lower.contains("dropoff in") ||
            lower.contains("finding your driver") ||
            lower.contains("confirming your ride")
        val hasEta = ETA_REGEX.containsMatchIn(combined)
        if (packageName in RIDE_PACKAGES && (hasRideSignals || hasEta || lower.contains("arriving") || lower.contains("pickup") || lower.contains("trip"))) {
            return LiveActivityKind.RIDE
        }
        if (hasRideSignals) return LiveActivityKind.RIDE

        // 2. Food & Grocery Deliveries
        val hasDeliverySignals = lower.contains("preparing your order") ||
            lower.contains("dasher") ||
            lower.contains("courier is") ||
            lower.contains("shopper is") ||
            lower.contains("order is on the way") ||
            lower.contains("heading to you with") ||
            lower.contains("approaching with your order") ||
            lower.contains("dropping off your order") ||
            lower.contains("ready for pickup") ||
            lower.contains("order confirmed") ||
            lower.contains("order received") ||
            (lower.contains("arriving") && (lower.contains("order") || lower.contains("food") || lower.contains("delivery")))
        if (packageName in DELIVERY_PACKAGES && (hasDeliverySignals || hasEta || lower.contains("order") || lower.contains("arriving") || lower.contains("picked up"))) {
            return LiveActivityKind.DELIVERY
        }
        if (hasDeliverySignals) return LiveActivityKind.DELIVERY

        // 3. Flights
        val hasFlightSignals = lower.contains("now boarding") ||
            lower.contains("boarding group") ||
            lower.contains("boarding soon") ||
            lower.contains("final call") ||
            lower.contains("baggage claim") ||
            (lower.contains("gate ") && (lower.contains("flight") || lower.contains("board") || lower.contains("depart") || lower.contains("terminal") || packageName in FLIGHT_PACKAGES)) ||
            (lower.contains("flight") && (lower.contains("depart") || lower.contains("land") || lower.contains("delay") || lower.contains("on time") || FLIGHT_CODE_REGEX.containsMatchIn(combined)))
        if (packageName in FLIGHT_PACKAGES && (hasFlightSignals || GATE_REGEX.containsMatchIn(combined) || lower.contains("boarding") || lower.contains("flight"))) {
            return LiveActivityKind.FLIGHT
        }
        if (hasFlightSignals) return LiveActivityKind.FLIGHT

        // 4. Package / Parcel Deliveries (strict live-delivery guard to prevent store spam)
        val hasPackageSignals = lower.contains("out for delivery") ||
            STOPS_AWAY_REGEX.containsMatchIn(combined) ||
            lower.contains("arriving today") ||
            lower.contains("arriving by") ||
            lower.contains("package is nearby") ||
            lower.contains("driver is nearby") ||
            lower.contains("ready at locker") ||
            lower.contains("locker code") ||
            (lower.contains("package") && (lower.contains("stops away") || lower.contains("arriving") || lower.contains("out for delivery")))
        if (packageName in PACKAGE_PACKAGES && hasPackageSignals) {
            return LiveActivityKind.PACKAGE
        }
        if (hasPackageSignals) return LiveActivityKind.PACKAGE

        return null
    }

    fun classify(
        packageName: String,
        channelId: String,
        title: String,
        text: String,
        isCallOrMeeting: Boolean,
        isTimer: Boolean,
        isSports: Boolean,
        shortCriticalText: String?,
        nativeProgress: LiveProgressInfo?,
        preDetectedKind: LiveActivityKind? = null
    ): LiveActivityClassification {
        val domainKind = if (isCallOrMeeting) {
            LiveActivityKind.CALL_OR_MEETING
        } else {
            preDetectedKind ?: detectDomainKind(packageName, channelId, title, text) ?: when {
                isTimer -> LiveActivityKind.TIMER
                isSports -> LiveActivityKind.SPORTS
                else -> LiveActivityKind.GENERIC
            }
        }

        val combined = "$title $text".trim()
        val lower = combined.lowercase(Locale.US)

        val chip = shortCriticalText?.takeIf { it.isNotBlank() } ?: when (domainKind) {
            LiveActivityKind.CALL_OR_MEETING -> "Return"
            LiveActivityKind.TIMER -> "TIMER"
            LiveActivityKind.SPORTS -> "LIVE"
            LiveActivityKind.RIDE -> extractRideChip(combined, lower)
            LiveActivityKind.DELIVERY -> extractDeliveryChip(combined, lower)
            LiveActivityKind.FLIGHT -> extractFlightChip(combined, lower)
            LiveActivityKind.PACKAGE -> extractPackageChip(combined, lower)
            LiveActivityKind.GENERIC -> "LIVE"
        }

        val progress = nativeProgress ?: inferStageProgress(domainKind, combined, lower)
        val copyCode = if (domainKind in COPYABLE_LIVE_KINDS) {
            extractCopyableCode(title, text, domainKind)
        } else {
            null
        }

        return LiveActivityClassification(
            kind = domainKind,
            chipText = chip,
            inferredProgress = progress,
            copyableCode = copyCode
        )
    }

    fun extractCopyableCode(
        title: String?,
        text: String?,
        kind: LiveActivityKind = LiveActivityKind.GENERIC
    ): CopyableLiveCode? {
        if (kind in NON_COPYABLE_LIVE_KINDS) {
            return null
        }
        val raw = listOfNotNull(title, text).joinToString(" ").trim()
        if (raw.isEmpty()) return null
        val cleaned = normalizeTextForCodeExtraction(raw)
            .let { URL_REGEX.replace(it, " ") }
            .let { EMAIL_REGEX.replace(it, " ") }
            .let { PHONE_LIKE_REGEX.replace(it, " ") }
            .let { TIME_LIKE_REGEX.replace(it, " ") }
            .let { CURRENCY_REGEX.replace(it, " ") }

        for (match in PIN_CODE_REGEX.findAll(cleaned)) {
            val token = match.groupValues.getOrNull(1) ?: continue
            val code = token.uppercase(Locale.US)
            if (isValidCodeToken(code, requireDigit = true, allowYear = true)) {
                return CopyableLiveCode(code = code, chipLabel = "PIN $code", isSensitive = true)
            }
        }

        if (kind == LiveActivityKind.DELIVERY || kind == LiveActivityKind.FLIGHT || kind == LiveActivityKind.PACKAGE) {
            for (match in ORDER_CODE_REGEX.findAll(cleaned)) {
                val token = match.groupValues.getOrNull(1) ?: continue
                val code = token.uppercase(Locale.US)
                if (isValidCodeToken(code, requireDigit = true, allowYear = false)) {
                    val label = if (code.length <= 6) "Code $code" else "Copy code"
                    return CopyableLiveCode(code = code, chipLabel = label, isSensitive = false)
                }
            }
        }

        if (kind == LiveActivityKind.PACKAGE) {
            for (match in TRACKING_CODE_REGEX.findAll(cleaned)) {
                val token = match.groupValues.getOrNull(1) ?: continue
                val code = token.uppercase(Locale.US)
                if (isValidCodeToken(code, requireDigit = true, allowYear = false)) {
                    return CopyableLiveCode(code = code, chipLabel = "Copy track", isSensitive = false)
                }
            }
        }

        return null
    }

    private fun normalizeTextForCodeExtraction(raw: String): String =
        raw.replace('\u00A0', ' ')
            .replace('\u2007', ' ')
            .replace('\u202F', ' ')
            .replace('\u200B', ' ')
            .replace('\uFEFF', ' ')
            .replace('\u2013', '-')
            .replace('\u2014', '-')
            .replace('\u2212', '-')

    private fun isValidCodeToken(
        token: String,
        requireDigit: Boolean,
        allowYear: Boolean
    ): Boolean {
        if (token.length < 3) return false
        if (requireDigit && token.none { it.isDigit() }) return false
        if (DURATION_OR_ORDINAL_REGEX.matches(token)) return false
        if (!allowYear && token.length == 4 && token.all { it.isDigit() }) {
            val num = token.toIntOrNull() ?: return false
            if (num in 1900..2099) return false
        }
        return true
    }

    private fun extractRideChip(combined: String, lower: String): String {
        ETA_REGEX.find(combined)?.groupValues?.getOrNull(1)?.let { mins ->
            return "$mins min"
        }
        return when {
            lower.contains("arrived") || lower.contains("waiting") -> "Here"
            lower.contains("arriving") -> "Arriving"
            lower.contains("on trip") || lower.contains("heading to") -> "On trip"
            else -> "RIDE"
        }
    }

    private fun extractDeliveryChip(combined: String, lower: String): String {
        ETA_REGEX.find(combined)?.groupValues?.getOrNull(1)?.let { mins ->
            return "$mins min"
        }
        return when {
            lower.contains("arriving") || lower.contains("approaching") || lower.contains("almost there") -> "Arriving"
            lower.contains("ready for pickup") -> "Pickup"
            lower.contains("preparing") || lower.contains("shopping") -> "Preparing"
            lower.contains("on the way") || lower.contains("picked up") -> "On way"
            else -> "ORDER"
        }
    }

    private fun extractFlightChip(combined: String, lower: String): String {
        GATE_REGEX.find(combined)?.groupValues?.getOrNull(1)?.let { gate ->
            return "Gate ${gate.uppercase(Locale.US)}"
        }
        return when {
            lower.contains("boarding") || lower.contains("final call") -> "Boarding"
            lower.contains("delayed") -> "Delayed"
            lower.contains("landed") -> "Landed"
            else -> "FLIGHT"
        }
    }

    private fun extractPackageChip(combined: String, lower: String): String {
        STOPS_AWAY_REGEX.find(combined)?.groupValues?.getOrNull(1)?.let { stops ->
            return "$stops stops"
        }
        return when {
            lower.contains("nearby") || lower.contains("arriving soon") -> "Nearby"
            lower.contains("locker") -> "Locker"
            lower.contains("out for delivery") -> "Out today"
            else -> "PACKAGE"
        }
    }

    private fun inferStageProgress(
        kind: LiveActivityKind,
        combined: String,
        lower: String
    ): LiveProgressInfo? {
        val pct: Int = when (kind) {
            LiveActivityKind.RIDE -> when {
                lower.contains("drop-off") || lower.contains("dropoff") || lower.contains("heading to your destination") || lower.contains("on your trip") -> 84
                lower.contains("arrived") || lower.contains("waiting") || lower.contains("arriving now") -> 72
                lower.contains("arriving") || lower.contains("pickup") || lower.contains("driver is") -> 48
                lower.contains("finding") || lower.contains("confirming") || lower.contains("matching") -> 18
                else -> 40
            }
            LiveActivityKind.DELIVERY -> when {
                lower.contains("arriving") || lower.contains("approaching") || lower.contains("almost there") || lower.contains("ready for pickup") -> 90
                lower.contains("on the way") || lower.contains("picked up") || lower.contains("heading to you") || lower.contains("dropping off") -> 70
                lower.contains("preparing") || lower.contains("shopping") || lower.contains("making") -> 42
                lower.contains("confirmed") || lower.contains("received") -> 18
                else -> 45
            }
            LiveActivityKind.FLIGHT -> when {
                lower.contains("landed") || lower.contains("baggage") -> 96
                lower.contains("in flight") || lower.contains("airborne") -> 85
                lower.contains("boarding") || lower.contains("final call") -> 76
                GATE_REGEX.containsMatchIn(combined) || lower.contains("depart") -> 48
                else -> 28
            }
            LiveActivityKind.PACKAGE -> {
                val stops = STOPS_AWAY_REGEX.find(combined)?.groupValues?.getOrNull(1)?.toIntOrNull()
                when {
                    stops != null -> (96 - (stops.coerceIn(1, 12) * 3)).coerceIn(60, 95)
                    lower.contains("locker") || lower.contains("nearby") || lower.contains("arriving soon") -> 90
                    lower.contains("out for delivery") -> 68
                    lower.contains("arriving today") || lower.contains("arriving by") -> 42
                    else -> 35
                }
            }
            else -> return null
        }

        return LiveProgressInfo(
            progress = pct,
            maxProgress = 100,
            indeterminate = false,
            segments = listOf(
                LiveProgressSegment(length = 33),
                LiveProgressSegment(length = 33),
                LiveProgressSegment(length = 34)
            )
        )
    }
}
