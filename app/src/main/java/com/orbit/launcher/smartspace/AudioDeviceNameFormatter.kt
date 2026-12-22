package com.orbit.launcher.smartspace

/**
 * Normalizes Bluetooth / MediaRouter device display names by stripping trailing
 * 4-character alphanumeric pairing IDs (e.g. "Pixel Watch 5 50EL" -> "Pixel Watch 5")
 * while keeping real model numbers (e.g. "AirPods Pro 2", "WH-1000XM5").
 */
object AudioDeviceNameFormatter {
    private val trailingPairingSuffix =
        Regex("""\s+(?:\([A-Z0-9]{4}\)|(?=[A-Z0-9]{4}$)(?=.*[A-Z])(?=.*[0-9])[A-Z0-9]{4})$""")

    fun clean(rawName: String): String {
        val trimmed = rawName.trim()
        if (trimmed.isEmpty()) return trimmed
        val match = trailingPairingSuffix.find(trimmed) ?: return trimmed
        val prefix = trimmed.substring(0, match.range.first).trim()
        if (prefix.isEmpty()) return trimmed
        val lowerPrefix = prefix.lowercase()
        val isWatchOrMultiWord = lowerPrefix.contains("watch") ||
            lowerPrefix.contains("wear") ||
            lowerPrefix.contains("buds") ||
            lowerPrefix.contains("pods") ||
            lowerPrefix.contains("ear") ||
            lowerPrefix.contains("band") ||
            lowerPrefix.contains("galaxy") ||
            lowerPrefix.contains("oneplus") ||
            lowerPrefix.contains("nothing") ||
            prefix.count { it == ' ' } >= 2
        return if (isWatchOrMultiWord) prefix else trimmed
    }
}
