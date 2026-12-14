package com.orbit.launcher.widgets

/**
 * Pure JVM-testable offline widget category classifier.
 * Uses Android ApplicationInfo.category constants and offline package/label heuristics
 * with zero network calls or external dependencies.
 */
enum class WidgetCategory(val displayName: String) {
    ALL("All"),
    FEATURED("Featured"),
    TIME_WEATHER("Time & Weather"),
    PRODUCTIVITY("Productivity"),
    MEDIA("Media"),
    ESSENTIALS("Essentials")
}

object WidgetCategoryClassifier {

    // Mirror ApplicationInfo.CATEGORY_* constants so unit tests run cleanly on pure JVM.
    const val APP_CAT_AUDIO = 1
    const val APP_CAT_VIDEO = 2
    const val APP_CAT_IMAGE = 3
    const val APP_CAT_SOCIAL = 4
    const val APP_CAT_NEWS = 5
    const val APP_CAT_MAPS = 6
    const val APP_CAT_PRODUCTIVITY = 7

    private val TIME_WEATHER_TOKENS = listOf(
        "clock", "alarm", "timer", "stopwatch", "weather", "forecast", "deskclock", "worldclock"
    )
    private val PRODUCTIVITY_TOKENS = listOf(
        "calendar", "agenda", "task", "todo", "keep", "note", "mail", "gmail", "docs",
        "drive", "sheets", "office", "notion", "obsidian", "ticktick", "reminder", "habit"
    )
    private val MEDIA_TOKENS = listOf(
        "music", "spotify", "youtube", "podcast", "audio", "radio", "photos", "gallery",
        "media", "player", "soundcloud", "audible", "shazam", "netflix", "tidal"
    )
    private val ESSENTIALS_TOKENS = listOf(
        "battery", "search", "googlequicksearchbox", "settings", "digitalwellbeing",
        "fitness", "health", "contacts", "phone", "dialer", "messages", "maps", "transit",
        "calculator", "wallet", "finance", "bank"
    )

    fun classify(
        packageName: String,
        appName: String,
        widgetLabel: String,
        appCategory: Int = -1,
        hasPreviewLayout: Boolean = false
    ): Set<WidgetCategory> {
        val hay = "${packageName.lowercase()} ${appName.lowercase()} ${widgetLabel.lowercase()}"
        val result = LinkedHashSet<WidgetCategory>()
        result += WidgetCategory.ALL

        val isTimeWeather = TIME_WEATHER_TOKENS.any { it in hay }
        val isProductivity = appCategory == APP_CAT_PRODUCTIVITY || PRODUCTIVITY_TOKENS.any { it in hay }
        val isMedia = appCategory == APP_CAT_AUDIO ||
            appCategory == APP_CAT_VIDEO ||
            appCategory == APP_CAT_IMAGE ||
            MEDIA_TOKENS.any { it in hay }
        val isEssentials = appCategory == APP_CAT_MAPS ||
            appCategory == APP_CAT_SOCIAL ||
            appCategory == APP_CAT_NEWS ||
            ESSENTIALS_TOKENS.any { it in hay }

        if (isTimeWeather) result += WidgetCategory.TIME_WEATHER
        if (isProductivity) result += WidgetCategory.PRODUCTIVITY
        if (isMedia) result += WidgetCategory.MEDIA
        if (isEssentials || (!isTimeWeather && !isProductivity && !isMedia)) {
            result += WidgetCategory.ESSENTIALS
        }

        if (hasPreviewLayout || isTimeWeather || isProductivity || isMedia) {
            result += WidgetCategory.FEATURED
        }
        return result
    }

    fun featuredScore(
        packageName: String,
        appName: String,
        widgetLabel: String,
        hasPreviewLayout: Boolean,
        hasPreviewImage: Boolean
    ): Int {
        var score = 0
        if (hasPreviewLayout) score += 50
        if (hasPreviewImage) score += 20
        val hay = "${packageName.lowercase()} ${appName.lowercase()} ${widgetLabel.lowercase()}"
        if (TIME_WEATHER_TOKENS.any { it in hay }) score += 35
        if (PRODUCTIVITY_TOKENS.any { it in hay }) score += 25
        if (MEDIA_TOKENS.any { it in hay }) score += 20
        if ("battery" in hay || "search" in hay) score += 18
        return score
    }
}
