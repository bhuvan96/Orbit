package com.orbit.launcher.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class OrbitBackupPayload(
    val version: Int = 1,
    val exportedAtMs: Long,
    val prefs: OrbitPrefs,
    val layout: OrbitLayout,
    val notes: List<QuickNote> = emptyList()
)

/**
 * Portable JSON backup/restore helper that strips device-bound AppWidget IDs so
 * restoring across installs or phones never crashes on invalid widget bindings.
 */
object OrbitBackupManager {

    const val MAX_BACKUP_BYTES = 2 * 1024 * 1024 // 2 MB safety ceiling
    private const val CURRENT_VERSION = 1
    private const val MAX_PAGES = 20

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun encodeBackup(
        prefs: OrbitPrefs,
        layout: OrbitLayout,
        notes: List<QuickNote>,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        return json.encodeToString(
            OrbitBackupPayload(
                version = CURRENT_VERSION,
                exportedAtMs = nowMs,
                prefs = prefs,
                layout = layout,
                notes = notes
            )
        )
    }

    fun decodeBackup(rawJson: String): OrbitBackupPayload? {
        if (rawJson.isBlank() || rawJson.length > MAX_BACKUP_BYTES) return null
        val decoded = runCatching { json.decodeFromString<OrbitBackupPayload>(rawJson) }.getOrNull()
            ?: return null
        if (decoded.version !in 1..CURRENT_VERSION) return null

        val safePrefs = decoded.prefs.copy(
            gridColumns = decoded.prefs.gridColumns.coerceIn(3, 6),
            gridRows = decoded.prefs.gridRows.coerceIn(2, 5)
        )
        val sanitizedPages = decoded.layout.effectivePages().take(MAX_PAGES).map { page ->
            page.copy(
                widgets = emptyList(),
                widgetStack = page.widgetStack.copy(
                    widgetIds = emptyList(),
                    activeIndex = 0
                )
            )
        }
        val safeLayout = decoded.layout
            .withPages(sanitizedPages)
            .copy(
                widgetStack = decoded.layout.widgetStack.copy(widgetIds = emptyList(), activeIndex = 0),
                popupWidgets = emptyMap(),
                feedWidgetId = 0
            )
        return decoded.copy(prefs = safePrefs, layout = safeLayout)
    }
}
