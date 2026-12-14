package com.orbit.launcher.search

import java.text.DecimalFormat
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.pow

sealed interface ExpressionMatch {
    data class Answer(val value: String, val detail: String) : ExpressionMatch
    data class TimerIntent(val seconds: Int, val label: String) : ExpressionMatch
    data class AlarmIntent(val hour24: Int, val minute: Int, val label: String) : ExpressionMatch
}

/**
 * Zero-allocation-friendly pure Kotlin parser for math, unit conversions, timezones, timers, and alarms.
 */
object ExpressionEngine {

    private val FORMAT = DecimalFormat("#,##0.######")

    private val UNIT_REGEX = Regex(
        """^\s*(-?\d+(?:\.\d+)?)\s*([a-zA-Z°]+)\s+(?:to|in)\s+([a-zA-Z°]+)\s*$""",
        RegexOption.IGNORE_CASE
    )

    private val TIME_CITY_REGEX = Regex("""^\s*time\s+(?:in\s+)?([a-zA-Z_ /]+)\s*$""", RegexOption.IGNORE_CASE)
    private val TIME_CONV_REGEX = Regex(
        """^\s*(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\s+([a-zA-Z/_]+)\s*$""",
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

    private val ZONE_ALIASES = mapOf(
        "utc" to "UTC",
        "gmt" to "GMT",
        "pst" to "America/Los_Angeles",
        "pdt" to "America/Los_Angeles",
        "pt" to "America/Los_Angeles",
        "sf" to "America/Los_Angeles",
        "la" to "America/Los_Angeles",
        "est" to "America/New_York",
        "edt" to "America/New_York",
        "et" to "America/New_York",
        "nyc" to "America/New_York",
        "new york" to "America/New_York",
        "cst" to "America/Chicago",
        "cdt" to "America/Chicago",
        "chicago" to "America/Chicago",
        "mst" to "America/Denver",
        "london" to "Europe/London",
        "bst" to "Europe/London",
        "uk" to "Europe/London",
        "paris" to "Europe/Paris",
        "berlin" to "Europe/Berlin",
        "cet" to "Europe/Berlin",
        "ist" to "Asia/Kolkata",
        "india" to "Asia/Kolkata",
        "tokyo" to "Asia/Tokyo",
        "jst" to "Asia/Tokyo",
        "japan" to "Asia/Tokyo",
        "seoul" to "Asia/Seoul",
        "kst" to "Asia/Seoul",
        "singapore" to "Asia/Singapore",
        "sgt" to "Asia/Singapore",
        "sydney" to "Australia/Sydney",
        "aest" to "Australia/Sydney",
        "dubai" to "Asia/Dubai"
    )

    fun evaluate(rawQuery: String, now: Instant = Instant.now(), localZone: ZoneId = ZoneId.systemDefault()): ExpressionMatch? {
        val q = rawQuery.trim()
        if (q.isEmpty()) return null

        parseTimer(q)?.let { return it }
        parseAlarm(q)?.let { return it }
        parseUnitConversion(q)?.let { return it }
        parseTimezone(q, now, localZone)?.let { return it }
        parseMath(q)?.let { return it }
        return null
    }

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

        val formatted = LocalTime.of(hour, minute).format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
        return ExpressionMatch.AlarmIntent(hour, minute, "Set alarm for $formatted")
    }

    private fun parseUnitConversion(q: String): ExpressionMatch.Answer? {
        val m = UNIT_REGEX.matchEntire(q) ?: return null
        val value = m.groupValues[1].toDoubleOrNull() ?: return null
        val from = normalizeUnit(m.groupValues[2])
        val to = normalizeUnit(m.groupValues[3])
        if (from == to) return null

        // Temperature
        if (from in setOf("c", "f", "k") && to in setOf("c", "f", "k")) {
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
            val label = "${FORMAT.format(out)} ${to.uppercase(Locale.US)}"
            return ExpressionMatch.Answer(label, "${FORMAT.format(value)} ${from.uppercase(Locale.US)} → $label")
        }

        val factor = convertLinearFactor(from, to) ?: return null
        val out = value * factor
        val label = "${FORMAT.format(out)} $to"
        return ExpressionMatch.Answer(label, "${FORMAT.format(value)} $from → $label")
    }

    private fun normalizeUnit(raw: String): String = when (raw.lowercase(Locale.US).replace("°", "")) {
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
        "kg", "kilogram", "kilograms" -> "kg"
        "g", "gram", "grams" -> "g"
        "lb", "lbs", "pound", "pounds" -> "lb"
        "oz", "ounce", "ounces" -> "oz"
        "l", "liter", "liters", "litre", "litres" -> "l"
        "ml", "milliliter", "milliliters" -> "ml"
        "gal", "gallon", "gallons" -> "gal"
        "kb" -> "kb"
        "mb" -> "mb"
        "gb" -> "gb"
        "tb" -> "tb"
        else -> raw.lowercase(Locale.US)
    }

    private fun convertLinearFactor(from: String, to: String): Double? {
        val lengthToMeters = mapOf(
            "mm" to 0.001, "cm" to 0.01, "m" to 1.0, "km" to 1000.0,
            "in" to 0.0254, "ft" to 0.3048, "mi" to 1609.344
        )
        if (from in lengthToMeters && to in lengthToMeters) {
            return lengthToMeters.getValue(from) / lengthToMeters.getValue(to)
        }

        val massToGrams = mapOf("g" to 1.0, "kg" to 1000.0, "oz" to 28.349523125, "lb" to 453.59237)
        if (from in massToGrams && to in massToGrams) {
            return massToGrams.getValue(from) / massToGrams.getValue(to)
        }

        val volToMl = mapOf("ml" to 1.0, "l" to 1000.0, "gal" to 3785.411784)
        if (from in volToMl && to in volToMl) {
            return volToMl.getValue(from) / volToMl.getValue(to)
        }

        val dataToKb = mapOf("kb" to 1.0, "mb" to 1024.0, "gb" to 1024.0 * 1024.0, "tb" to 1024.0 * 1024.0 * 1024.0)
        if (from in dataToKb && to in dataToKb) {
            return dataToKb.getValue(from) / dataToKb.getValue(to)
        }
        return null
    }

    private fun parseTimezone(q: String, now: Instant, localZone: ZoneId): ExpressionMatch.Answer? {
        TIME_CITY_REGEX.matchEntire(q)?.let { m ->
            val key = m.groupValues[1].trim().lowercase(Locale.US)
            val zoneId = resolveZone(key) ?: return null
            val zoned = ZonedDateTime.ofInstant(now, zoneId)
            val fmt = zoned.format(DateTimeFormatter.ofPattern("h:mm a • EEE", Locale.US))
            return ExpressionMatch.Answer(fmt, zoneId.id.replace('_', ' '))
        }

        val m = TIME_CONV_REGEX.matchEntire(q) ?: return null
        var hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].toIntOrNull() ?: 0
        val ampm = m.groupValues[3].lowercase(Locale.US)
        val zoneKey = m.groupValues[4].lowercase(Locale.US)
        val srcZone = resolveZone(zoneKey) ?: return null

        if (minute !in 0..59) return null
        if (ampm.isNotEmpty()) {
            if (hour !in 1..12) return null
            if (ampm == "am" && hour == 12) hour = 0
            if (ampm == "pm" && hour != 12) hour += 12
        } else if (hour !in 0..23) {
            return null
        }

        val todayInSrc = ZonedDateTime.ofInstant(now, srcZone).toLocalDate()
        val srcDt = ZonedDateTime.of(todayInSrc, LocalTime.of(hour, minute), srcZone)
        val localDt = srcDt.withZoneSameInstant(localZone)
        val fmt = localDt.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
        return ExpressionMatch.Answer(
            value = "$fmt local",
            detail = "${srcDt.format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))} ${srcZone.id.substringAfterLast('/')} → local"
        )
    }

    private fun resolveZone(raw: String): ZoneId? {
        val alias = ZONE_ALIASES[raw]
        if (alias != null) return runCatching { ZoneId.of(alias) }.getOrNull()
        return ZoneId.getAvailableZoneIds()
            .firstOrNull { it.substringAfterLast('/').equals(raw.replace(' ', '_'), ignoreCase = true) }
            ?.let { runCatching { ZoneId.of(it) }.getOrNull() }
    }

    private fun parseMath(q: String): ExpressionMatch.Answer? {
        // Require at least one math operator or parentheses so plain numbers don't trigger calc card
        if (!q.any { it == '+' || it == '-' || it == '*' || it == '/' || it == '^' || it == '%' || it == '(' }) {
            return null
        }
        // Reject queries containing letters
        if (q.any { it.isLetter() }) return null

        val value = runCatching { MathParser(q).parseExpression() }.getOrNull() ?: return null
        if (!value.isFinite()) return null
        val formatted = FORMAT.format(value)
        return ExpressionMatch.Answer(formatted, q)
    }

    private class MathParser(private val input: String) {
        private var pos = 0

        fun parseExpression(): Double {
            val result = parseAddSub()
            skipWhitespace()
            if (pos != input.length) throw IllegalArgumentException("Unexpected trailing char")
            return result
        }

        private fun parseAddSub(): Double {
            var x = parseMulDiv()
            while (true) {
                skipWhitespace()
                x = when (peek()) {
                    '+' -> { pos++; x + parseMulDiv() }
                    '-' -> { pos++; x - parseMulDiv() }
                    else -> return x
                }
            }
        }

        private fun parseMulDiv(): Double {
            var x = parsePower()
            while (true) {
                skipWhitespace()
                x = when (peek()) {
                    '*' -> { pos++; x * parsePower() }
                    '/' -> {
                        pos++
                        val d = parsePower()
                        if (d == 0.0) return Double.NaN
                        x / d
                    }
                    '%' -> {
                        pos++
                        val d = parsePower()
                        if (d == 0.0) return Double.NaN
                        x % d
                    }
                    else -> return x
                }
            }
        }

        private fun parsePower(): Double {
            val base = parseUnary()
            skipWhitespace()
            return if (peek() == '^') {
                pos++
                base.pow(parsePower())
            } else {
                base
            }
        }

        private fun parseUnary(): Double {
            skipWhitespace()
            return when (peek()) {
                '+' -> { pos++; parseUnary() }
                '-' -> { pos++; -parseUnary() }
                else -> parsePrimary()
            }
        }

        private fun parsePrimary(): Double {
            skipWhitespace()
            if (peek() == '(') {
                pos++
                val v = parseAddSub()
                skipWhitespace()
                if (peek() != ')') throw IllegalArgumentException("Missing ')'")
                pos++
                return v
            }
            val start = pos
            while (pos < input.length && (input[pos].isDigit() || input[pos] == '.')) {
                pos++
            }
            if (pos == start) throw IllegalArgumentException("Expected number")
            return input.substring(start, pos).toDouble()
        }

        private fun peek(): Char = if (pos < input.length) input[pos] else '\u0000'
        private fun skipWhitespace() {
            while (pos < input.length && input[pos].isWhitespace()) pos++
        }
    }
}
