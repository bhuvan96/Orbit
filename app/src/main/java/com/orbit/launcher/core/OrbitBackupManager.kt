package com.orbit.launcher.core

import com.orbit.launcher.edge.EdgeFlickPolicy
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class OrbitBackupPayload(
    val version: Int = 1,
    val exportedAtMs: Long,
    val prefs: OrbitPrefs,
    val layout: OrbitLayout,
    val notes: List<QuickNote> = emptyList(),
    val snippets: List<TextSnippet> = emptyList(),
    val placeCards: List<InstantPlaceCard> = emptyList()
)

/**
 * Portable JSON backup/restore helper that strips device-bound AppWidget IDs and sanitizes
 * preferences and quick notes so restoring across installs or phones never crashes or leaves
 * dangling attachments or orphaned widget bindings.
 */
object OrbitBackupManager {

    const val MAX_BACKUP_BYTES = 2 * 1024 * 1024 // 2 MB safety ceiling
    private const val CURRENT_VERSION = 1
    private const val MAX_PAGES = 20
    private const val MAX_NOTES = 200
    private const val MAX_NOTE_TEXT_CHARS = 4_000
    private const val MAX_PREF_COLLECTION_ITEMS = 500
    private const val MAX_ALIAS_CHARS = 120
    private const val MAX_PLACE_CARDS = 30

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
        prettyPrint = true
    }

    /**
     * Collects every positive AppWidget ID bound anywhere in [layout] (home pages, stacks,
     * pop-up widgets, and feed widget) so callers can release them cleanly before replacing
     * the layout on restore.
     */
    fun collectBoundAppWidgetIds(layout: OrbitLayout): Set<Int> {
        val ids = LinkedHashSet<Int>()
        if (layout.feedWidgetId > 0) ids += layout.feedWidgetId
        layout.widgetStack.widgetIds.filterTo(ids) { it > 0 }
        layout.popupWidgets.values.forEach { binding ->
            if (binding.appWidgetId > 0) ids += binding.appWidgetId
        }
        for (page in layout.effectivePages()) {
            page.widgetStack.widgetIds.filterTo(ids) { it > 0 }
            for (widget in page.widgets) {
                widget.widgetIds.filterTo(ids) { it > 0 }
            }
        }
        return ids
    }

    fun isSafeAttachmentFileName(fileName: String): Boolean {
        if (fileName.isBlank() || fileName.length > 180) return false
        if (fileName.contains('/') || fileName.contains('\\') || fileName.contains("..")) return false
        if (fileName.any { it.code < 32 }) return false
        return true
    }

    fun encodeBackup(
        prefs: OrbitPrefs,
        layout: OrbitLayout,
        notes: List<QuickNote>,
        snippets: List<TextSnippet> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        includePrivateVault: Boolean = false,
        placeCards: List<InstantPlaceCard> = emptyList()
    ): String {
        val exportPrefs = if (includePrivateVault) prefs else prefs.copy(hiddenApps = emptySet())
        val exportNotes = if (includePrivateVault) notes else notes.filterNot { it.isPrivate }
        return json.encodeToString(
            OrbitBackupPayload(
                version = CURRENT_VERSION,
                exportedAtMs = nowMs,
                prefs = exportPrefs,
                layout = layout,
                notes = exportNotes,
                snippets = snippets,
                placeCards = placeCards.take(MAX_PLACE_CARDS)
            )
        )
    }

    fun decodeBackup(
        rawJson: String,
        existingAttachmentNames: Set<String>? = null
    ): OrbitBackupPayload? {
        if (rawJson.isBlank() || rawJson.length > MAX_BACKUP_BYTES) return null
        val decoded = runCatching { json.decodeFromString<OrbitBackupPayload>(rawJson) }.getOrNull()
            ?: return null
        if (decoded.version !in 1..CURRENT_VERSION) return null

        val safeAliases = LinkedHashMap<String, String>()
        for ((k, v) in decoded.prefs.appAliases) {
            if (safeAliases.size >= MAX_PREF_COLLECTION_ITEMS) break
            val cleanKey = k.trim()
            val cleanVal = v.trim().take(MAX_ALIAS_CHARS)
            if (cleanKey.isNotEmpty() && cleanVal.isNotEmpty()) {
                safeAliases[cleanKey] = cleanVal
            }
        }
        val rawLat = decoded.prefs.manualWeatherLat
        val rawLon = decoded.prefs.manualWeatherLon
        val validCoords = rawLat != null && rawLon != null &&
            rawLat.isFinite() && rawLon.isFinite() &&
            rawLat in -90.0..90.0 && rawLon in -180.0..180.0
        val safePrefs = decoded.prefs.copy(
            gridColumns = decoded.prefs.gridColumns.coerceIn(3, 6),
            gridRows = decoded.prefs.gridRows.coerceIn(2, 5),
            hiddenApps = decoded.prefs.hiddenApps
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(MAX_PREF_COLLECTION_ITEMS)
                .toSet(),
            mindfulPackages = decoded.prefs.mindfulPackages
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(MAX_PREF_COLLECTION_ITEMS)
                .toSet(),
            digestOnlyPackages = decoded.prefs.digestOnlyPackages
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(MAX_PREF_COLLECTION_ITEMS)
                .toSet(),
            catchUpVipPackages = decoded.prefs.catchUpVipPackages
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .take(MAX_PREF_COLLECTION_ITEMS)
                .toSet(),
            windDownStartHour = decoded.prefs.windDownStartHour.coerceIn(0, 23),
            windDownEndHour = decoded.prefs.windDownEndHour.coerceIn(0, 23),
            manualWeatherCity = decoded.prefs.manualWeatherCity.trim().take(120),
            manualWeatherLat = if (validCoords) rawLat else null,
            manualWeatherLon = if (validCoords) rawLon else null,
            appAliases = safeAliases,
            edgeFlickVerticalPercent = EdgeFlickPolicy.clampVerticalPercent(decoded.prefs.edgeFlickVerticalPercent),
            edgeFlickHeightDp = EdgeFlickPolicy.clampHeightDp(decoded.prefs.edgeFlickHeightDp),
            edgeFlickOpacityPercent = EdgeFlickPolicy.clampOpacityPercent(decoded.prefs.edgeFlickOpacityPercent),
            edgeFlickPinnedApps = decoded.prefs.edgeFlickPinnedApps
                .asSequence()
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct()
                .take(EdgeFlickPolicy.MAX_PINNED_APPS)
                .toList(),
            preferredWeatherPackage = decoded.prefs.preferredWeatherPackage.trim().take(120),
            preferredAssistantPackage = decoded.prefs.preferredAssistantPackage.trim().take(120),
            parkedCarDeviceName = decoded.prefs.parkedCarDeviceName.trim().take(80),
            compulsiveCheckThreshold = decoded.prefs.compulsiveCheckThreshold.coerceIn(3, 6),
            autoMindfulDailyLimitMinutes = decoded.prefs.autoMindfulDailyLimitMinutes.coerceIn(15, 60)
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

        val seenNoteIds = HashSet<String>(decoded.notes.size.coerceAtMost(MAX_NOTES))
        val safeNotes = ArrayList<QuickNote>(decoded.notes.size.coerceAtMost(MAX_NOTES))
        var seenPinned = false
        for (note in decoded.notes) {
            if (safeNotes.size >= MAX_NOTES) break
            val cleanText = note.text.trim().take(MAX_NOTE_TEXT_CHARS)
            val cleanAttachments = note.attachmentPaths
                .asSequence()
                .map { it.trim() }
                .filter { isSafeAttachmentFileName(it) }
                .filter { existingAttachmentNames == null || it in existingAttachmentNames }
                .distinct()
                .take(NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE)
                .toList()
            if (cleanText.isEmpty() && cleanAttachments.isEmpty()) continue
            val noteId = note.id.trim().takeIf { it.isNotEmpty() && seenNoteIds.add(it) }
                ?: UUID.randomUUID().toString().also { seenNoteIds.add(it) }
            val pinnedFlag = note.pinned && !note.isPrivate && !seenPinned
            if (pinnedFlag) seenPinned = true
            safeNotes += note.copy(
                id = noteId,
                text = cleanText,
                done = if (note.isTask) note.done else false,
                attachmentPaths = cleanAttachments,
                pinned = pinnedFlag
            )
        }

        val seenTriggers = HashSet<String>()
        val seenSnippetIds = HashSet<String>()
        val safeSnippets = ArrayList<TextSnippet>()
        for (snip in decoded.snippets) {
            if (safeSnippets.size >= MAX_NOTES) break
            val trigger = snip.trigger.trim().removePrefix(";").lowercase().take(32)
            val body = snip.body.trim().take(MAX_NOTE_TEXT_CHARS)
            if (trigger.isEmpty() || body.isEmpty() || !seenTriggers.add(trigger)) continue
            val snipId = snip.id.trim().takeIf { it.isNotEmpty() && seenSnippetIds.add(it) }
                ?: UUID.randomUUID().toString().also { seenSnippetIds.add(it) }
            safeSnippets += snip.copy(
                id = snipId,
                trigger = trigger,
                label = snip.label.trim().take(60).ifEmpty { trigger },
                body = body
            )
        }

        val seenPlaceIds = HashSet<String>()
        val safePlaceCards = ArrayList<InstantPlaceCard>()
        for (card in decoded.placeCards) {
            if (safePlaceCards.size >= MAX_PLACE_CARDS) break
            val cleanName = card.name.trim().take(60)
            if (cleanName.isEmpty()) continue
            val cardId = card.id.trim().takeIf { it.isNotEmpty() && seenPlaceIds.add(it) }
                ?: UUID.randomUUID().toString().also { seenPlaceIds.add(it) }
            val lat = card.latitude?.takeIf { it.isFinite() && it in -90.0..90.0 }
            val lon = card.longitude?.takeIf { it.isFinite() && it in -180.0..180.0 }
            val safeLat = if (lat != null && lon != null) lat else null
            val safeLon = if (lat != null && lon != null) lon else null
            safePlaceCards += card.copy(
                id = cardId,
                name = cleanName,
                subtitle = card.subtitle.trim().take(80),
                latitude = safeLat,
                longitude = safeLon,
                radiusMeters = card.radiusMeters.coerceIn(150, 5000),
                calendarKeywords = card.calendarKeywords
                    .asSequence()
                    .map { it.trim().take(48) }
                    .filter { it.isNotEmpty() }
                    .distinct()
                    .take(8)
                    .toList(),
                targetPackage = card.targetPackage.trim(),
                targetShortcutId = card.targetShortcutId.trim().take(128),
                targetShortcutLabel = card.targetShortcutLabel.trim().take(60),
                qrContent = card.qrContent.trim().take(1024),
                passImageFileName = null,
                extraPins = card.extraPins
                    .asSequence()
                    .filter { it.latitude.isFinite() && it.longitude.isFinite() && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 }
                    .take(10)
                    .map { it.copy(label = it.label.trim().take(60)) }
                    .toList()
            )
        }

        return decoded.copy(
            prefs = safePrefs,
            layout = safeLayout,
            notes = safeNotes,
            snippets = safeSnippets,
            placeCards = safePlaceCards
        )
    }
}
