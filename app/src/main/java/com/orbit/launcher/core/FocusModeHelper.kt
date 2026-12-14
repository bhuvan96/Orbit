package com.orbit.launcher.core

/**
 * Pure badge and label filtering for Work / Personal / Evening focus modes.
 */
object FocusModeFilter {

    fun label(mode: FocusMode): String = when (mode) {
        FocusMode.ALL -> "All"
        FocusMode.WORK -> "Work"
        FocusMode.PERSONAL -> "Personal"
        FocusMode.EVENING -> "Evening"
    }

    fun description(mode: FocusMode): String = when (mode) {
        FocusMode.ALL -> "All apps & notification badges active"
        FocusMode.WORK -> "Dims Mindful apps & mutes their badges"
        FocusMode.PERSONAL -> "Mutes Work profile badges"
        FocusMode.EVENING -> "Dims Work apps & mutes Work badges"
    }

    fun shouldDimApp(
        pkg: String,
        isWorkProfile: Boolean,
        focusMode: FocusMode,
        mindfulPackages: Set<String>
    ): Boolean = when (focusMode) {
        FocusMode.WORK -> pkg in mindfulPackages
        FocusMode.EVENING -> isWorkProfile
        FocusMode.ALL, FocusMode.PERSONAL -> false
    }

    fun filterBadges(
        badges: Map<String, Int>,
        focusMode: FocusMode,
        workPackages: Set<String>,
        mindfulPackages: Set<String>
    ): Map<String, Int> {
        if (badges.isEmpty() || focusMode == FocusMode.ALL) return badges
        return when (focusMode) {
            FocusMode.ALL -> badges
            FocusMode.WORK -> {
                if (mindfulPackages.isEmpty()) badges
                else badges.filterKeys { pkg -> pkg !in mindfulPackages }
            }
            FocusMode.PERSONAL, FocusMode.EVENING -> {
                if (workPackages.isEmpty()) badges
                else badges.filterKeys { pkg -> pkg !in workPackages }
            }
        }
    }
}
