package com.orbit.launcher.search

import com.orbit.launcher.core.CachedFxRates
import java.text.DecimalFormat
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.time.temporal.WeekFields
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

sealed interface ExpressionMatch {
    data class Answer(val value: String, val detail: String) : ExpressionMatch
    data class TimerIntent(val seconds: Int, val label: String) : ExpressionMatch
    data class AlarmIntent(val hour24: Int, val minute: Int, val label: String) : ExpressionMatch
}

/**
 * Zero-allocation-friendly pure Kotlin parser for math, percentages, tips, unit conversions,
 * cross-timezone conversions, date/epoch math, timers, and alarms.
 */
object ExpressionEngine {

    private val FORMAT_TL: ThreadLocal<DecimalFormat> = ThreadLocal.withInitial { DecimalFormat("#,##0.######") }
    private val MONEY_FORMAT_TL: ThreadLocal<DecimalFormat> = ThreadLocal.withInitial { DecimalFormat("#,##0.00") }
    private fun formatNumber(value: Double): String = FORMAT_TL.get()!!.format(value)
    private fun formatMoney(value: Double): String = MONEY_FORMAT_TL.get()!!.format(value)

    private val DATE_PRETTY = DateTimeFormatter.ofPattern("EEE, MMM d, yyyy", Locale.US)
    private val DATE_SHORT = DateTimeFormatter.ofPattern("MMM d, yyyy", Locale.US)
    private val TIME_FMT = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val TIME_WITH_DAY_FMT = DateTimeFormatter.ofPattern("h:mm a • EEE", Locale.US)

    private val UNIT_REGEX = Regex(
        """^\s*(-?\d+(?:\.\d+)?)\s*([a-zA-Z0-9°/]+(?:\s+(?:ft|m|mi|km|in|cm|yd|oz))?)\s+(?:to|in)\s+([a-zA-Z0-9°/]+(?:\s+(?:ft|m|mi|km|in|cm|yd|oz))?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val RELATIVE_TIME_REGEX = Regex(
        """^\s*(?:(\d+)\s*h(?:ours?|rs?)?\s*)?(?:(\d+)\s*m(?:in(?:ute)?s?)?\s*)?(from\s+now|ago)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val NEXT_WEEKDAY_REGEX = Regex(
        """^\s*(next|this)\s+(mon|monday|tue|tues|tuesday|wed|wednesday|thu|thur|thurs|thursday|fri|friday|sat|saturday|sun|sunday)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val FX_REGEX = Regex(
        """^\s*(\$|€|£|₹|¥)?\s*(\d+(?:,\d{3})*(?:\.\d+)?)\s*([a-zA-Z]{3})?\s+(?:to|in)\s+([a-zA-Z]{3})\s*$""",
        RegexOption.IGNORE_CASE
    )

    private val TIME_CITY_REGEX = Regex(
        """^\s*(?:time|now)\s+(?:in\s+)?([a-zA-Z_ /]+)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val TIME_CROSS_CONV_REGEX = Regex(
        """^\s*(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\s+([a-zA-Z/_ ]+?)\s+(?:to|in)\s+([a-zA-Z/_ ]+?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val TIME_CONV_REGEX = Regex(
        """^\s*(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\s+([a-zA-Z/_ ]+)\s*$""",
        RegexOption.IGNORE_CASE
    )

    private val TIMER_REGEX = Regex(
        """^\s*timer\s+(?:(\d+)\s*h(?:ours?|rs?)?\s*)?(?:(\d+)\s*m(?:in(?:ute)?s?)?\s*)?(?:(\d+)\s*s(?:ec(?:ond)?s?)?)?\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val TIMER_PLAIN_MIN_REGEX = Regex("""^\s*timer\s+(\d+)\s*$""", RegexOption.IGNORE_CASE)

    private val ALARM_REGEX = Regex(
        """^\s*alarm\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\s*$""",
        RegexOption.IGNORE_CASE
    )

    private val PERCENT_OF_REGEX = Regex(
        """^\s*(-?\d+(?:\.\d+)?)\s*%\s+of\s+(-?\d+(?:\.\d+)?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val WHAT_PERCENT_REGEX = Regex(
        """^\s*(-?\d+(?:\.\d+)?)\s+is\s+what\s+(?:%|percent)\s+of\s+(-?\d+(?:\.\d+)?)\s*\??\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val ADD_SUB_PERCENT_REGEX = Regex(
        """^\s*(-?\d+(?:\.\d+)?)\s*([+-])\s*(\d+(?:\.\d+)?)\s*%\s*$"""
    )
    private val TIP_FIRST_REGEX = Regex(
        """^\s*tip\s+(\d+(?:\.\d+)?)\s*%?\s+(?:on|of)\s+\$?(\d+(?:\.\d+)?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val TIP_PERCENT_FIRST_REGEX = Regex(
        """^\s*(\d+(?:\.\d+)?)\s*%\s+tip\s+(?:on|of)\s+\$?(\d+(?:\.\d+)?)\s*$""",
        RegexOption.IGNORE_CASE
    )

    private val DATE_OFFSET_REGEX = Regex(
        """^\s*today\s*([+-])\s*(\d+)\s*(d|day|days|w|wk|wks|week|weeks|mo|month|months|y|yr|yrs|year|years)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val DAYS_UNTIL_REGEX = Regex(
        """^\s*days\s+(?:until|to|till)\s+(.+?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val DAYS_BETWEEN_REGEX = Regex(
        """^\s*days\s+between\s+(.+?)\s+(?:and|to)\s+(.+?)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val ISO_DATE_REGEX = Regex("""^(\d{4})-(\d{1,2})-(\d{1,2})$""")
    private val MONTH_DAY_YEAR_REGEX = Regex(
        """^([a-zA-Z]+)\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?$""",
        RegexOption.IGNORE_CASE
    )

    private val MONTHS = mapOf(
        "jan" to Month.JANUARY, "january" to Month.JANUARY,
        "feb" to Month.FEBRUARY, "february" to Month.FEBRUARY,
        "mar" to Month.MARCH, "march" to Month.MARCH,
        "apr" to Month.APRIL, "april" to Month.APRIL,
        "may" to Month.MAY,
        "jun" to Month.JUNE, "june" to Month.JUNE,
        "jul" to Month.JULY, "july" to Month.JULY,
        "aug" to Month.AUGUST, "august" to Month.AUGUST,
        "sep" to Month.SEPTEMBER, "sept" to Month.SEPTEMBER, "september" to Month.SEPTEMBER,
        "oct" to Month.OCTOBER, "october" to Month.OCTOBER,
        "nov" to Month.NOVEMBER, "november" to Month.NOVEMBER,
        "dec" to Month.DECEMBER, "december" to Month.DECEMBER
    )

    private val ZONE_ALIASES = mapOf(
        "utc" to "UTC",
        "gmt" to "GMT",
        "pst" to "America/Los_Angeles",
        "pdt" to "America/Los_Angeles",
        "pt" to "America/Los_Angeles",
        "sf" to "America/Los_Angeles",
        "la" to "America/Los_Angeles",
        "seattle" to "America/Los_Angeles",
        "est" to "America/New_York",
        "edt" to "America/New_York",
        "et" to "America/New_York",
        "nyc" to "America/New_York",
        "new york" to "America/New_York",
        "boston" to "America/New_York",
        "toronto" to "America/Toronto",
        "cst" to "America/Chicago",
        "cdt" to "America/Chicago",
        "chicago" to "America/Chicago",
        "mst" to "America/Denver",
        "mdt" to "America/Denver",
        "denver" to "America/Denver",
        "london" to "Europe/London",
        "bst" to "Europe/London",
        "uk" to "Europe/London",
        "paris" to "Europe/Paris",
        "berlin" to "Europe/Berlin",
        "cet" to "Europe/Berlin",
        "cest" to "Europe/Berlin",
        "amsterdam" to "Europe/Amsterdam",
        "zurich" to "Europe/Zurich",
        "ist" to "Asia/Kolkata",
        "india" to "Asia/Kolkata",
        "mumbai" to "Asia/Kolkata",
        "delhi" to "Asia/Kolkata",
        "bangalore" to "Asia/Kolkata",
        "bengaluru" to "Asia/Kolkata",
        "tokyo" to "Asia/Tokyo",
        "jst" to "Asia/Tokyo",
        "japan" to "Asia/Tokyo",
        "seoul" to "Asia/Seoul",
        "kst" to "Asia/Seoul",
        "singapore" to "Asia/Singapore",
        "sgt" to "Asia/Singapore",
        "hong kong" to "Asia/Hong_Kong",
        "hkt" to "Asia/Hong_Kong",
        "sydney" to "Australia/Sydney",
        "aest" to "Australia/Sydney",
        "melbourne" to "Australia/Melbourne",
        "dubai" to "Asia/Dubai",
        "gst" to "Asia/Dubai",
        "auckland" to "Pacific/Auckland",
        "nzst" to "Pacific/Auckland"
    )

    private val WHITESPACE_REGEX = Regex("\\s+")
    private val TEMP_UNITS = setOf("c", "f", "k")

    private val LENGTH_TO_METERS = mapOf(
        "mm" to 0.001, "cm" to 0.01, "m" to 1.0, "km" to 1000.0,
        "in" to 0.0254, "ft" to 0.3048, "yd" to 0.9144, "mi" to 1609.344
    )
    private val MASS_TO_GRAMS = mapOf(
        "mg" to 0.001, "g" to 1.0, "kg" to 1000.0, "oz" to 28.349523125, "lb" to 453.59237
    )
    private val VOL_TO_ML = mapOf(
        "ml" to 1.0, "l" to 1000.0, "gal" to 3785.411784,
        "tsp" to 4.92892159375, "tbsp" to 14.78676478125, "floz" to 29.5735295625,
        "cup" to 236.5882365, "pt" to 473.176473, "qt" to 946.352946
    )
    private val SPEED_TO_MPS = mapOf(
        "m/s" to 1.0, "km/h" to (1.0 / 3.6), "mph" to 0.44704, "knots" to 0.5144444444
    )
    private val AREA_TO_SQM = mapOf(
        "sqm" to 1.0, "sqft" to 0.09290304, "acres" to 4046.8564224, "ha" to 10000.0
    )
    private val DURATION_TO_SEC = mapOf(
        "sec" to 1.0, "min" to 60.0, "hr" to 3600.0, "day" to 86400.0, "week" to 604800.0
    )
    private val DATA_TO_KB = mapOf(
        "kb" to 1.0, "mb" to 1024.0, "gb" to 1024.0 * 1024.0, "tb" to 1024.0 * 1024.0 * 1024.0
    )

    private val ZONE_ID_BY_CITY: Map<String, String> by lazy(LazyThreadSafetyMode.PUBLICATION) {
        buildMap {
            for (id in ZoneId.getAvailableZoneIds()) {
                val city = id.substringAfterLast('/').lowercase(Locale.US)
                putIfAbsent(city, id)
            }
        }
    }

    private fun mightBeExpression(q: String): Boolean {
        for (i in 0 until q.length) {
            if (q[i].isDigit()) return true
        }
        val lower = q.lowercase(Locale.US)
        return lower.startsWith("timer") ||
            lower.startsWith("alarm") ||
            lower.startsWith("next ") ||
            lower.startsWith("this ") ||
            lower.startsWith("today") ||
            lower.startsWith("days ") ||
            lower.startsWith("tip ") ||
            lower.startsWith("time ") ||
            lower.startsWith("now ") ||
            lower == "unix" ||
            lower == "epoch" ||
            lower == "timestamp" ||
            lower == "week number" ||
            lower == "week num" ||
            lower == "iso week"
    }

    fun evaluate(
        rawQuery: String,
        now: Instant = Instant.now(),
        localZone: ZoneId = ZoneId.systemDefault(),
        fxRates: CachedFxRates? = null
    ): ExpressionMatch? {
        val q = rawQuery.trim()
        if (q.isEmpty() || !mightBeExpression(q)) return null

        parseTimer(q)?.let { return it }
        parseAlarm(q)?.let { return it }
        parseRelativeTime(q, now, localZone)?.let { return it }
        parseDateAndEpoch(q, now, localZone)?.let { return it }
        parsePercentageAndTip(q)?.let { return it }
        parseUnitConversion(q)?.let { return it }
        evaluateCurrency(q, fxRates)?.let { return it }
        parseTimezone(q, now, localZone)?.let { return it }
        parseMath(q)?.let { return it }
        return null
    }

    fun isCurrencyQuery(rawQuery: String): Boolean {
        val m = FX_REGEX.matchEntire(rawQuery.trim()) ?: return false
        val from = resolveCurrencyCode(m.groupValues[1], m.groupValues[3]) ?: return false
        val to = resolveCurrencyCode("", m.groupValues[4]) ?: return false
        return from != to
    }

    fun evaluateCurrency(rawQuery: String, fxRates: CachedFxRates?): ExpressionMatch.Answer? {
        val m = FX_REGEX.matchEntire(rawQuery.trim()) ?: return null
        val amount = m.groupValues[2].replace(",", "").toDoubleOrNull() ?: return null
        val from = resolveCurrencyCode(m.groupValues[1], m.groupValues[3]) ?: return null
        val to = resolveCurrencyCode("", m.groupValues[4]) ?: return null
        if (from == to) return null
        val rates = fxRates?.rates ?: return null
        val base = fxRates.base.uppercase(Locale.US)
        val fromRate = if (from == base) 1.0 else rates[from] ?: return null
        val toRate = if (to == base) 1.0 else rates[to] ?: return null
        if (fromRate <= 0.0 || toRate <= 0.0) return null

        val converted = amount * (toRate / fromRate)
        if (!converted.isFinite()) return null
        val formatted = "${formatMoney(converted)} $to"
        val dateSuffix = fxRates.dateLabel.takeIf { it.isNotBlank() }?.let { " • FX $it" }.orEmpty()
        return ExpressionMatch.Answer(
            value = formatted,
            detail = "${formatNumber(amount)} $from → $formatted$dateSuffix"
        )
    }

    private fun resolveCurrencyCode(symbol: String, rawCode: String): String? {
        val code = rawCode.trim().uppercase(Locale.US)
        if (code.length == 3 && code in SUPPORTED_CURRENCIES) return code
        return when (symbol) {
            "$" -> "USD"
            "€" -> "EUR"
            "£" -> "GBP"
            "₹" -> "INR"
            "¥" -> "JPY"
            else -> null
        }
    }

    private fun parseRelativeTime(q: String, now: Instant, localZone: ZoneId): ExpressionMatch.Answer? {
        RELATIVE_TIME_REGEX.matchEntire(q)?.let { m ->
            val rawH = m.groupValues[1]
            val rawMin = m.groupValues[2]
            val h = if (rawH.isEmpty()) 0L else rawH.toLongOrNull() ?: return null
            val min = if (rawMin.isEmpty()) 0L else rawMin.toLongOrNull() ?: return null
            if (h !in 0L..100_000L || min !in 0L..6_000_000L) return null
            val totalMin = h * 60L + min
            if (totalMin !in 1L..6_000_000L) return null
            val isAgo = m.groupValues[3].equals("ago", ignoreCase = true)
            return runCatching {
                val zoned = ZonedDateTime.ofInstant(now, localZone)
                val target = if (isAgo) zoned.minusMinutes(totalMin) else zoned.plusMinutes(totalMin)
                val dayDiff = ChronoUnit.DAYS.between(zoned.toLocalDate(), target.toLocalDate())
                val dayTag = when {
                    dayDiff > 0L -> " (+${dayDiff}d)"
                    dayDiff < 0L -> " (${dayDiff}d)"
                    else -> ""
                }
                ExpressionMatch.Answer(
                    value = "${target.format(TIME_FMT)}$dayTag",
                    detail = target.format(DATE_PRETTY)
                )
            }.getOrNull()
        }
        NEXT_WEEKDAY_REGEX.matchEntire(q)?.let { m ->
            val isNext = m.groupValues[1].equals("next", ignoreCase = true)
            val dow = parseDayOfWeek(m.groupValues[2]) ?: return null
            val today = ZonedDateTime.ofInstant(now, localZone).toLocalDate()
            val target = if (isNext) {
                today.with(TemporalAdjusters.next(dow))
            } else {
                today.with(TemporalAdjusters.nextOrSame(dow))
            }
            val diff = ChronoUnit.DAYS.between(today, target)
            return ExpressionMatch.Answer(
                value = target.format(DATE_PRETTY),
                detail = if (diff == 0L) "Today" else "In $diff ${if (diff == 1L) "day" else "days"}"
            )
        }
        return null
    }

    private fun parseDayOfWeek(raw: String): DayOfWeek? = when (raw.lowercase(Locale.US)) {
        "mon", "monday" -> DayOfWeek.MONDAY
        "tue", "tues", "tuesday" -> DayOfWeek.TUESDAY
        "wed", "wednesday" -> DayOfWeek.WEDNESDAY
        "thu", "thur", "thurs", "thursday" -> DayOfWeek.THURSDAY
        "fri", "friday" -> DayOfWeek.FRIDAY
        "sat", "saturday" -> DayOfWeek.SATURDAY
        "sun", "sunday" -> DayOfWeek.SUNDAY
        else -> null
    }

    private val SUPPORTED_CURRENCIES = setOf(
        "USD", "EUR", "GBP", "INR", "JPY", "CAD", "AUD", "CHF", "CNY", "SGD",
        "HKD", "KRW", "MXN", "BRL", "NZD", "SEK", "NOK", "DKK", "PLN", "TRY",
        "ZAR", "PHP", "THB", "IDR", "MYR", "CZK", "HUF", "ILS", "RON", "BGN"
    )

    private fun parseTimer(q: String): ExpressionMatch.TimerIntent? {
        TIMER_PLAIN_MIN_REGEX.matchEntire(q)?.let { m ->
            val mins = m.groupValues[1].toIntOrNull() ?: return null
            if (mins <= 0) return null
            return ExpressionMatch.TimerIntent(mins * 60, "Start ${mins}m timer")
        }
        val m = TIMER_REGEX.matchEntire(q) ?: return null
        val h = m.groupValues[1].toIntOrNull() ?: 0
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val s = m.groupValues[3].toIntOrNull() ?: 0
        val total = h * 3600 + min * 60 + s
        if (total <= 0) return null
        val parts = buildList {
            if (h > 0) add("${h}h")
            if (min > 0) add("${min}m")
            if (s > 0) add("${s}s")
        }.joinToString(" ")
        return ExpressionMatch.TimerIntent(total, "Start $parts timer")
    }

    private fun parseAlarm(q: String): ExpressionMatch.AlarmIntent? {
        val m = ALARM_REGEX.matchEntire(q) ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        val ampm = m.groupValues[3].lowercase(Locale.US)
        if (minute !in 0..59) return null

        if (ampm.isNotEmpty()) {
            if (hour !in 1..12) return null
            if (ampm == "am" && hour == 12) hour = 0
            if (ampm == "pm" && hour != 12) hour += 12
        } else if (hour !in 0..23) {
            return null
        }

        val formatted = LocalTime.of(hour, minute).format(TIME_FMT)
        return ExpressionMatch.AlarmIntent(hour, minute, "Set alarm for $formatted")
    }

    private fun parsePercentageAndTip(q: String): ExpressionMatch.Answer? {
        TIP_FIRST_REGEX.matchEntire(q)?.let { m ->
            val pct = m.groupValues[1].toDoubleOrNull() ?: return null
            val bill = m.groupValues[2].toDoubleOrNull() ?: return null
            return formatTipAnswer(pct, bill)
        }
        TIP_PERCENT_FIRST_REGEX.matchEntire(q)?.let { m ->
            val pct = m.groupValues[1].toDoubleOrNull() ?: return null
            val bill = m.groupValues[2].toDoubleOrNull() ?: return null
            return formatTipAnswer(pct, bill)
        }
        PERCENT_OF_REGEX.matchEntire(q)?.let { m ->
            val pct = m.groupValues[1].toDoubleOrNull() ?: return null
            val base = m.groupValues[2].toDoubleOrNull() ?: return null
            val out = (pct / 100.0) * base
            if (!out.isFinite()) return null
            return ExpressionMatch.Answer(
                value = formatNumber(out),
                detail = "${formatNumber(pct)}% of ${formatNumber(base)}"
            )
        }
        WHAT_PERCENT_REGEX.matchEntire(q)?.let { m ->
            val part = m.groupValues[1].toDoubleOrNull() ?: return null
            val whole = m.groupValues[2].toDoubleOrNull() ?: return null
            if (whole == 0.0) return null
            val pct = (part / whole) * 100.0
            if (!pct.isFinite()) return null
            return ExpressionMatch.Answer(
                value = "${formatNumber(pct)}%",
                detail = "${formatNumber(part)} / ${formatNumber(whole)}"
            )
        }
        ADD_SUB_PERCENT_REGEX.matchEntire(q)?.let { m ->
            val base = m.groupValues[1].toDoubleOrNull() ?: return null
            val op = m.groupValues[2]
            val pct = m.groupValues[3].toDoubleOrNull() ?: return null
            val delta = base * (pct / 100.0)
            val result = if (op == "+") base + delta else base - delta
            if (!result.isFinite()) return null
            return ExpressionMatch.Answer(
                value = formatNumber(result),
                detail = "${formatNumber(base)} $op ${formatNumber(pct)}% (${formatNumber(delta)})"
            )
        }
        return null
    }

    private fun formatTipAnswer(pct: Double, bill: Double): ExpressionMatch.Answer? {
        if (pct < 0.0 || bill < 0.0) return null
        val tip = bill * (pct / 100.0)
        val total = bill + tip
        if (!tip.isFinite() || !total.isFinite()) return null
        return ExpressionMatch.Answer(
            value = "${formatMoney(tip)} tip • ${formatMoney(total)} total",
            detail = "${formatNumber(pct)}% tip on ${formatMoney(bill)}"
        )
    }

    private fun parseDateAndEpoch(q: String, now: Instant, localZone: ZoneId): ExpressionMatch.Answer? {
        val lower = q.lowercase(Locale.US)

        if (lower == "unix" || lower == "epoch" || lower == "timestamp") {
            return ExpressionMatch.Answer(
                value = now.epochSecond.toString(),
                detail = "Unix seconds • ${now.toEpochMilli()} ms"
            )
        }

        if (lower == "week number" || lower == "week num" || lower == "iso week") {
            val today = ZonedDateTime.ofInstant(now, localZone).toLocalDate()
            val isoWeek = today.get(WeekFields.ISO.weekOfWeekBasedYear())
            val isoYear = today.get(WeekFields.ISO.weekBasedYear())
            return ExpressionMatch.Answer(
                value = "Week $isoWeek",
                detail = "ISO week of $isoYear • ${today.format(DATE_PRETTY)}"
            )
        }

        DATE_OFFSET_REGEX.matchEntire(q)?.let { m ->
            val today = ZonedDateTime.ofInstant(now, localZone).toLocalDate()
            val sign = if (m.groupValues[1] == "+") 1L else -1L
            val amount = m.groupValues[2].toLongOrNull() ?: return null
            if (amount > 100_000L) return null
            val rawUnit = m.groupValues[3].lowercase(Locale.US)
            val signedAmount = sign * amount
            val target = runCatching {
                when (rawUnit) {
                    "d", "day", "days" -> today.plusDays(signedAmount)
                    "w", "wk", "wks", "week", "weeks" -> today.plusWeeks(signedAmount)
                    "mo", "month", "months" -> today.plusMonths(signedAmount)
                    else -> today.plusYears(signedAmount)
                }
            }.getOrNull() ?: return null
            val unitLabel = when (rawUnit) {
                "d", "day", "days" -> if (amount == 1L) "day" else "days"
                "w", "wk", "wks", "week", "weeks" -> if (amount == 1L) "week" else "weeks"
                "mo", "month", "months" -> if (amount == 1L) "month" else "months"
                else -> if (amount == 1L) "year" else "years"
            }
            return ExpressionMatch.Answer(
                value = target.format(DATE_PRETTY),
                detail = "Today ${m.groupValues[1]} $amount $unitLabel"
            )
        }

        DAYS_UNTIL_REGEX.matchEntire(q)?.let { m ->
            val today = ZonedDateTime.ofInstant(now, localZone).toLocalDate()
            val target = parseFlexibleDate(m.groupValues[1], today, rollForwardIfPast = true) ?: return null
            val days = ChronoUnit.DAYS.between(today, target)
            val label = when (days) {
                0L -> "Today"
                1L -> "1 day"
                -1L -> "1 day ago"
                else -> if (days > 0L) "$days days" else "${abs(days)} days ago"
            }
            return ExpressionMatch.Answer(
                value = label,
                detail = "Until ${target.format(DATE_PRETTY)}"
            )
        }

        DAYS_BETWEEN_REGEX.matchEntire(q)?.let { m ->
            val today = ZonedDateTime.ofInstant(now, localZone).toLocalDate()
            val start = parseFlexibleDate(m.groupValues[1], today, rollForwardIfPast = false) ?: return null
            val end = parseFlexibleDate(m.groupValues[2], today, rollForwardIfPast = false) ?: return null
            val days = abs(ChronoUnit.DAYS.between(start, end))
            val label = if (days == 1L) "1 day" else "$days days"
            return ExpressionMatch.Answer(
                value = label,
                detail = "${start.format(DATE_SHORT)} → ${end.format(DATE_SHORT)}"
            )
        }

        return null
    }

    private fun parseFlexibleDate(raw: String, referenceToday: LocalDate, rollForwardIfPast: Boolean): LocalDate? {
        val cleaned = raw.trim()
        if (cleaned.equals("today", ignoreCase = true)) return referenceToday
        if (cleaned.equals("tomorrow", ignoreCase = true)) return referenceToday.plusDays(1)
        if (cleaned.equals("yesterday", ignoreCase = true)) return referenceToday.minusDays(1)

        ISO_DATE_REGEX.matchEntire(cleaned)?.let { m ->
            val y = m.groupValues[1].toIntOrNull() ?: return null
            val mo = m.groupValues[2].toIntOrNull() ?: return null
            val d = m.groupValues[3].toIntOrNull() ?: return null
            return runCatching { LocalDate.of(y, mo, d) }.getOrNull()
        }

        MONTH_DAY_YEAR_REGEX.matchEntire(cleaned)?.let { m ->
            val month = MONTHS[m.groupValues[1].lowercase(Locale.US)] ?: return null
            val day = m.groupValues[2].toIntOrNull() ?: return null
            val explicitYear = m.groupValues[3].toIntOrNull()
            if (explicitYear != null) {
                return runCatching { LocalDate.of(explicitYear, month, day) }.getOrNull()
            }
            val thisYear = runCatching { LocalDate.of(referenceToday.year, month, day) }.getOrNull()
            if (thisYear != null) {
                return if (rollForwardIfPast && thisYear.isBefore(referenceToday)) {
                    runCatching { LocalDate.of(referenceToday.year + 1, month, day) }.getOrNull() ?: thisYear
                } else {
                    thisYear
                }
            }
            // Leap day fallback (Feb 29 when current year is non-leap)
            if (month == Month.FEBRUARY && day == 29) {
                for (offset in 1..4) {
                    val candidate = runCatching { LocalDate.of(referenceToday.year + offset, month, day) }.getOrNull()
                    if (candidate != null) return candidate
                }
            }
        }
        return null
    }

    private fun parseUnitConversion(q: String): ExpressionMatch.Answer? {
        val m = UNIT_REGEX.matchEntire(q) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val from = normalizeUnit(m.groupValues[2])
        val to = normalizeUnit(m.groupValues[3])
        if (from == to) return null

        // Temperature
        if (from in TEMP_UNITS && to in TEMP_UNITS) {
            val celsius = when (from) {
                "c" -> value
                "f" -> (value - 32.0) * 5.0 / 9.0
                else -> value - 273.15
            }
            val out = when (to) {
                "c" -> celsius
                "f" -> celsius * 9.0 / 5.0 + 32.0
                else -> celsius + 273.15
            }
            val label = "${formatNumber(out)} ${to.uppercase(Locale.US)}"
            return ExpressionMatch.Answer(label, "${formatNumber(value)} ${from.uppercase(Locale.US)} → $label")
        }

        val factor = convertLinearFactor(from, to) ?: return null
        val out = value * factor
        val label = "${formatNumber(out)} $to"
        return ExpressionMatch.Answer(label, "${formatNumber(value)} $from → $label")
    }

    private fun normalizeUnit(raw: String): String = when (
        raw.lowercase(Locale.US).replace("°", "").replace(WHITESPACE_REGEX, "")
    ) {
        "c", "celsius" -> "c"
        "f", "fahrenheit" -> "f"
        "k", "kelvin" -> "k"
        "km", "kilometer", "kilometers", "kilometre", "kilometres" -> "km"
        "m", "meter", "meters" -> "m"
        "cm", "centimeter", "centimeters" -> "cm"
        "mm" -> "mm"
        "mi", "mile", "miles" -> "mi"
        "ft", "foot", "feet" -> "ft"
        "in", "inch", "inches" -> "in"
        "yd", "yard", "yards" -> "yd"
        "kg", "kilogram", "kilograms" -> "kg"
        "g", "gram", "grams" -> "g"
        "mg", "milligram", "milligrams" -> "mg"
        "lb", "lbs", "pound", "pounds" -> "lb"
        "oz", "ounce", "ounces" -> "oz"
        "l", "liter", "liters", "litre", "litres" -> "l"
        "ml", "milliliter", "milliliters" -> "ml"
        "gal", "gallon", "gallons" -> "gal"
        "cup", "cups" -> "cup"
        "tbsp", "tablespoon", "tablespoons" -> "tbsp"
        "tsp", "teaspoon", "teaspoons" -> "tsp"
        "floz" -> "floz"
        "pt", "pint", "pints" -> "pt"
        "qt", "quart", "quarts" -> "qt"
        "kb" -> "kb"
        "mb" -> "mb"
        "gb" -> "gb"
        "tb" -> "tb"
        "mph" -> "mph"
        "kph", "kmh", "km/h" -> "km/h"
        "mps", "m/s" -> "m/s"
        "kt", "kts", "knot", "knots" -> "knots"
        "sqft", "ft2" -> "sqft"
        "sqm", "m2" -> "sqm"
        "acre", "acres" -> "acres"
        "ha", "hectare", "hectares" -> "ha"
        "s", "sec", "secs", "second", "seconds" -> "sec"
        "min", "mins", "minute", "minutes" -> "min"
        "h", "hr", "hrs", "hour", "hours" -> "hr"
        "d", "day", "days" -> "day"
        "wk", "wks", "week", "weeks" -> "week"
        else -> raw.lowercase(Locale.US)
    }

    private fun convertLinearFactor(from: String, to: String): Double? {
        if (from in LENGTH_TO_METERS && to in LENGTH_TO_METERS) {
            return LENGTH_TO_METERS.getValue(from) / LENGTH_TO_METERS.getValue(to)
        }
        if (from in MASS_TO_GRAMS && to in MASS_TO_GRAMS) {
            return MASS_TO_GRAMS.getValue(from) / MASS_TO_GRAMS.getValue(to)
        }
        if (from in VOL_TO_ML && to in VOL_TO_ML) {
            return VOL_TO_ML.getValue(from) / VOL_TO_ML.getValue(to)
        }
        if (from in SPEED_TO_MPS && to in SPEED_TO_MPS) {
            return SPEED_TO_MPS.getValue(from) / SPEED_TO_MPS.getValue(to)
        }
        if (from in AREA_TO_SQM && to in AREA_TO_SQM) {
            return AREA_TO_SQM.getValue(from) / AREA_TO_SQM.getValue(to)
        }
        if (from in DURATION_TO_SEC && to in DURATION_TO_SEC) {
            return DURATION_TO_SEC.getValue(from) / DURATION_TO_SEC.getValue(to)
        }
        if (from in DATA_TO_KB && to in DATA_TO_KB) {
            return DATA_TO_KB.getValue(from) / DATA_TO_KB.getValue(to)
        }
        return null
    }

    private fun parseTimezone(q: String, now: Instant, localZone: ZoneId): ExpressionMatch.Answer? {
        TIME_CITY_REGEX.matchEntire(q)?.let { m ->
            val key = m.groupValues[1].trim().lowercase(Locale.US)
            val zoneId = resolveZone(key) ?: return null
            val zoned = ZonedDateTime.ofInstant(now, zoneId)
            val fmt = zoned.format(TIME_WITH_DAY_FMT)
            return ExpressionMatch.Answer(fmt, zoneId.id.replace('_', ' '))
        }

        // Cross-timezone conversion: "3pm est to ist", "14:30 utc in pst", "9am london to tokyo"
        TIME_CROSS_CONV_REGEX.matchEntire(q)?.let { m ->
            val parsedTime = parseClockTime(m.groupValues[1], m.groupValues[2], m.groupValues[3]) ?: return null
            val srcKey = m.groupValues[4].trim().lowercase(Locale.US)
            val dstKey = m.groupValues[5].trim().lowercase(Locale.US)
            val srcZone = resolveZone(srcKey) ?: return null
            val dstZone = resolveZone(dstKey) ?: return null

            val todayInSrc = ZonedDateTime.ofInstant(now, srcZone).toLocalDate()
            val srcDt = ZonedDateTime.of(todayInSrc, parsedTime, srcZone)
            val dstDt = srcDt.withZoneSameInstant(dstZone)
            val dayDiff = ChronoUnit.DAYS.between(srcDt.toLocalDate(), dstDt.toLocalDate())
            val dayTag = when {
                dayDiff > 0L -> " (+${dayDiff}d)"
                dayDiff < 0L -> " (${dayDiff}d)"
                else -> ""
            }
            val dstLabel = displayZoneLabel(dstKey, dstZone)
            val srcLabel = displayZoneLabel(srcKey, srcZone)
            return ExpressionMatch.Answer(
                value = "${dstDt.format(TIME_FMT)} $dstLabel$dayTag",
                detail = "${srcDt.format(TIME_FMT)} $srcLabel → ${dstZone.id.replace('_', ' ')}"
            )
        }

        val m = TIME_CONV_REGEX.matchEntire(q) ?: return null
        val parsedTime = parseClockTime(m.groupValues[1], m.groupValues[2], m.groupValues[3]) ?: return null
        val zoneKey = m.groupValues[4].trim().lowercase(Locale.US)
        val srcZone = resolveZone(zoneKey) ?: return null

        val todayInSrc = ZonedDateTime.ofInstant(now, srcZone).toLocalDate()
        val srcDt = ZonedDateTime.of(todayInSrc, parsedTime, srcZone)
        val localDt = srcDt.withZoneSameInstant(localZone)
        val fmt = localDt.format(TIME_FMT)
        return ExpressionMatch.Answer(
            value = "$fmt local",
            detail = "${srcDt.format(TIME_FMT)} ${srcZone.id.substringAfterLast('/')} → local"
        )
    }

    private fun parseClockTime(hourRaw: String, minuteRaw: String, ampmRaw: String): LocalTime? {
        var hour = hourRaw.toIntOrNull() ?: return null
        val minute = minuteRaw.toIntOrNull() ?: 0
        val ampm = ampmRaw.lowercase(Locale.US)
        if (minute !in 0..59) return null
        if (ampm.isNotEmpty()) {
            if (hour !in 1..12) return null
            if (ampm == "am" && hour == 12) hour = 0
            if (ampm == "pm" && hour != 12) hour += 12
        } else if (hour !in 0..23) {
            return null
        }
        return LocalTime.of(hour, minute)
    }

    private fun displayZoneLabel(rawKey: String, zoneId: ZoneId): String {
        val compact = rawKey.trim()
        return if (compact.length <= 4 && !compact.contains(' ') && !compact.contains('/')) {
            compact.uppercase(Locale.US)
        } else {
            zoneId.id.substringAfterLast('/').replace('_', ' ')
        }
    }

    private fun resolveZone(raw: String): ZoneId? {
        val alias = ZONE_ALIASES[raw]
        if (alias != null) return runCatching { ZoneId.of(alias) }.getOrNull()
        val cityKey = raw.replace(' ', '_').lowercase(Locale.US)
        val id = ZONE_ID_BY_CITY[cityKey] ?: return null
        return runCatching { ZoneId.of(id) }.getOrNull()
    }

    private fun parseMath(q: String): ExpressionMatch.Answer? {
        // Require at least one math operator or parentheses so plain numbers don't trigger calc card
        if (!q.any { it == '+' || it == '-' || it == '*' || it == '/' || it == '^' || it == '%' || it == '(' }) {
            return null
        }
        // Reject queries containing letters
        if (q.any { it.isLetter() }) return null

        val value = MathParser(q).parseExpression()
        if (!value.isFinite()) return null
        val formatted = formatNumber(value)
        return ExpressionMatch.Answer(formatted, q)
    }

    private class MathParser(private val input: String) {
        private var pos = 0

        fun parseExpression(): Double {
            val result = parseAddSub()
            skipWhitespace()
            if (pos != input.length) return Double.NaN
            return result
        }

        private fun parseAddSub(): Double {
            var x = parseMulDiv()
            if (x.isNaN()) return Double.NaN
            while (true) {
                skipWhitespace()
                x = when (peek()) {
                    '+' -> { pos++; val rhs = parseMulDiv(); if (rhs.isNaN()) return Double.NaN else x + rhs }
                    '-' -> { pos++; val rhs = parseMulDiv(); if (rhs.isNaN()) return Double.NaN else x - rhs }
                    else -> return x
                }
            }
        }

        private fun parseMulDiv(): Double {
            var x = parsePower()
            if (x.isNaN()) return Double.NaN
            while (true) {
                skipWhitespace()
                x = when (peek()) {
                    '*' -> { pos++; val rhs = parsePower(); if (rhs.isNaN()) return Double.NaN else x * rhs }
                    '/' -> {
                        pos++
                        val d = parsePower()
                        if (d.isNaN() || d == 0.0) return Double.NaN
                        x / d
                    }
                    '%' -> {
                        pos++
                        val d = parsePower()
                        if (d.isNaN() || d == 0.0) return Double.NaN
                        x % d
                    }
                    else -> return x
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseUnary()
            if (base.isNaN()) return Double.NaN
            skipWhitespace()
            return if (peek() == '^') {
                pos++
                val exp = parsePower()
                if (exp.isNaN()) Double.NaN else base.pow(exp)
            } else {
                base
            }
        }

        private fun parseUnary(): Double {
            skipWhitespace()
            return when (peek()) {
                '+' -> { pos++; parseUnary() }
                '-' -> { pos++; val v = parseUnary(); if (v.isNaN()) Double.NaN else -v }
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): Double {
            skipWhitespace()
            if (peek() == '(') {
                pos++
                val v = parseAddSub()
                if (v.isNaN()) return Double.NaN
                skipWhitespace()
                if (peek() != ')') return Double.NaN
                pos++
                return v
            }
            val start = pos
            while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) {
                pos++
            }
            if (pos == start) return Double.NaN
            return input.substring(start, pos).toDoubleOrNull() ?: Double.NaN
        }

        private fun peek(): Char = if (pos < input.length) input[pos] else '\u0000'
        private fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }
    }
}
