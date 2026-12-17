package com.orbit.launcher.smartspace

/**
 * Pure, zero-internet parser that extracts ambient temperature & weather condition
 * from on-device weather app notifications (Pixel Weather, Google Weather, Samsung Weather,
 * Breezy Weather, AccuWeather, Weather Channel, Overdrop, Weawow, etc.).
 */
data class WeatherReading(
    val temperature: String,
    val condition: String,
    val sourcePackage: String,
    val capturedAtMs: Long
) {
    fun displayLine(): String =
        if (condition.isNotBlank()) "$temperature • $condition" else temperature
}

object WeatherNotificationParser {

    const val WEATHER_TTL_MS = 6L * 60L * 60L * 1000L

    private val dedicatedWeatherPackages = setOf(
        "com.google.android.apps.weather",
        "com.sec.android.daemonapp",
        "org.breezyweather",
        "wangdaye.com.geometricweather",
        "com.accuweather.android",
        "com.weather.Weather",
        "com.weather.android",
        "com.aws.android",
        "com.yahoo.mobile.client.android.weather",
        "com.overdrop.weather",
        "mobi.lockdown.weather",
        "com.samruston.weather",
        "net.difer.weather",
        "com.weawow",
        "com.handmark.expressweather",
        "com.droid27.transparentclockweather",
        "com.apalon.weatherlive",
        "com.windyty.android"
    )

    private val googleAppPackage = "com.google.android.googlequicksearchbox"

    private val tempRegex = Regex("""(?<!\d)(-?\d{1,3})\s*°\s*([FfCc])?(?!\w)""")
    private val conditionKeywords = listOf(
        "thunderstorm", "t-storms", "storms", "storm",
        "partly cloudy", "mostly cloudy", "partly sunny", "mostly sunny",
        "mostly clear", "scattered showers", "light rain", "heavy rain",
        "freezing rain", "rain", "showers", "drizzle",
        "snow", "flurries", "sleet", "hail",
        "overcast", "cloudy", "clouds",
        "sunny", "clear", "fair",
        "fog", "mist", "haze", "smoke", "windy", "breezy", "humid"
    )
    private val conditionMatchers: List<Pair<String, Regex>> = conditionKeywords.map { kw ->
        kw to Regex("""\b${Regex.escape(kw)}\b""", RegexOption.IGNORE_CASE)
    }
    private val feelsLikeOrForecastRegex = Regex(
        """\b(feels\s+like|humidity|uv\s+index|air\s+quality)\b|(\bhigh\b.*\blow\b)""",
        RegexOption.IGNORE_CASE
    )

    fun isWeatherNotification(
        packageName: String,
        channelId: String,
        title: String,
        text: String
    ): Boolean {
        val pkgLower = packageName.lowercase()
        val chanLower = channelId.lowercase()
        val combined = "$title $text"

        if (packageName in dedicatedWeatherPackages) {
            return tempRegex.containsMatchIn(combined)
        }
        if (packageName == googleAppPackage) {
            val isWeatherChannel = chanLower.contains("weather") ||
                chanLower.contains("forecast") ||
                chanLower.contains("temperature") ||
                chanLower.contains("ambient_weather")
            val isExcludedChannel = chanLower.contains("news") ||
                chanLower.contains("discover") ||
                chanLower.contains("breaking") ||
                chanLower.contains("sports") ||
                chanLower.contains("finance")
            if (isExcludedChannel && !isWeatherChannel) return false

            val hasWeatherWord = conditionMatchers.any { (_, regex) -> regex.containsMatchIn(combined) } ||
                feelsLikeOrForecastRegex.containsMatchIn(combined)
            return (isWeatherChannel || hasWeatherWord) && tempRegex.containsMatchIn(combined)
        }
        if (pkgLower.contains("weather") || chanLower.contains("weather") || chanLower.contains("forecast")) {
            return tempRegex.containsMatchIn(combined)
        }
        return false
    }

    fun parse(
        packageName: String,
        channelId: String,
        title: String,
        text: String,
        nowMs: Long
    ): WeatherReading? {
        if (!isWeatherNotification(packageName, channelId, title, text)) return null
        val match = tempRegex.find(title) ?: tempRegex.find(text) ?: return null
        val value = match.groupValues[1].toIntOrNull() ?: return null
        // Sanity check plausible ambient temperatures (-60° to 140°)
        if (value < -60 || value > 140) return null
        val unit = match.groupValues.getOrNull(2)?.uppercase().orEmpty()
        val formattedTemp = if (unit.isNotEmpty()) "${value}°$unit" else "${value}°"

        val condition = extractCondition(title, text)
        return WeatherReading(
            temperature = formattedTemp,
            condition = condition,
            sourcePackage = packageName,
            capturedAtMs = nowMs
        )
    }

    private fun extractCondition(title: String, text: String): String {
        val combined = "$title • $text"
        for ((kw, regex) in conditionMatchers) {
            if (regex.containsMatchIn(combined)) {
                return kw.split(' ', '-')
                    .filter { it.isNotBlank() }
                    .joinToString(" ") { part ->
                        part.replaceFirstChar { ch -> if (ch.isLowerCase()) ch.titlecase() else ch.toString() }
                    }
            }
        }
        // Fallback: look for short non-numeric segment after removing the temperature
        val stripped = tempRegex.replace(title, "")
            .replace("•", " ")
            .replace("·", " ")
            .replace("|", " ")
            .replace("–", " ")
            .replace("-", " ")
            .trim()
        if (stripped.length in 3..22 && stripped.none { it.isDigit() }) {
            return stripped
        }
        return ""
    }
}
