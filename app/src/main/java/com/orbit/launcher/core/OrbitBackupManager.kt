package com.orbit.launcher.core

import com.orbit.launcher.edge.EdgeFlickPolicy
import com.orbit.launcher.search.AppBangRegistry
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale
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
    private const val MAX_WIDGETS_PER_PAGE = 24
    private const val MAX_PROVIDERS_PER_WIDGET_STACK = 12
    private const val MAX_PENDING_POPUP_WIDGETS = 60
    private const val MAX_PROVIDER_COMPONENT_CHARS = 240
    private const val MAX_WIDGET_LABEL_CHARS = 80
    private const val MAX_NOTES = 200
    private const val MAX_NOTE_TEXT_CHARS = 4_000
    private const val MAX_PREF_COLLECTION_ITEMS = 500
    private const val MAX_ALIAS_CHARS = 120
    private const val MAX_PLACE_CARDS = 30
    private const val MAX_BANG_PREFIX_CHARS = 16
    private const val MAX_BANG_LABEL_CHARS = 48

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
        prettyPrint = true
    }

    fun isEncryptedBackup(rawJson: String): Boolean = BackupCrypto.isEncryptedEnvelope(rawJson)

    fun isValidProviderComponent(raw: String): Boolean {
        val clean = raw.trim()
        if (clean.length !in 3..MAX_PROVIDER_COMPONENT_CHARS) return false
        if (clean.any { it.isWhitespace() || it.code < 32 }) return false
        val slash = clean.indexOf('/')
        if (slash <= 0 || slash >= clean.lastIndex) return false
        if (clean.indexOf('/', slash + 1) != -1) return false
        val pkg = clean.substring(0, slash)
        val cls = clean.substring(slash + 1)
        return pkg.isNotBlank() && cls.isNotBlank() && !pkg.contains("..") && !cls.contains("..")
    }

    private fun sanitizeProviderBackup(raw: WidgetProviderBackup): WidgetProviderBackup? {
        val comp = raw.providerComponent.trim()
        if (!isValidProviderComponent(comp)) return null
        val pkg = raw.packageName.trim().ifEmpty { comp.substringBefore('/') }.take(120)
        val label = raw.label.trim().take(MAX_WIDGET_LABEL_CHARS)
        return WidgetProviderBackup(
            providerComponent = comp,
            label = label,
            packageName = pkg
        )
    }

    fun encodeEncryptedBackup(
        prefs: OrbitPrefs,
        layout: OrbitLayout,
        notes: List<QuickNote>,
        snippets: List<TextSnippet> = emptyList(),
        passphrase: CharArray,
        nowMs: Long = System.currentTimeMillis(),
        includePrivateVault: Boolean = false,
        placeCards: List<InstantPlaceCard> = emptyList(),
        iterations: Int = BackupCrypto.DEFAULT_ITERATIONS,
        widgetProviderResolver: ((Int) -> WidgetProviderBackup?)? = null
    ): String {
        val plainJson = encodeBackup(
            prefs = prefs,
            layout = layout,
            notes = notes,
            snippets = snippets,
            nowMs = nowMs,
            includePrivateVault = includePrivateVault,
            placeCards = placeCards,
            widgetProviderResolver = widgetProviderResolver
        )
        return BackupCrypto.encrypt(plainJson, passphrase, nowMs = nowMs, iterations = iterations)
    }

    fun decodeEncryptedBackup(
        rawEnvelope: String,
        passphrase: CharArray,
        existingAttachmentNames: Set<String>? = null
    ): OrbitBackupPayload? {
        if (rawEnvelope.isBlank() || rawEnvelope.length > MAX_BACKUP_BYTES * 2) return null
        val plainJson = BackupCrypto.decrypt(rawEnvelope, passphrase) ?: return null
        return decodeBackup(plainJson, existingAttachmentNames = existingAttachmentNames)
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
        placeCards: List<InstantPlaceCard> = emptyList(),
        widgetProviderResolver: ((Int) -> WidgetProviderBackup?)? = null
    ): String {
        val exportPrefs = if (includePrivateVault) prefs else prefs.copy(hiddenApps = emptySet())
        val exportNotes = if (includePrivateVault) notes else notes.filterNot { it.isPrivate }
        val cols = exportPrefs.gridColumns.coerceIn(3, 6)
        val primaryIdx = layout.primaryPageIndex()

        val exportPages = layout.effectivePages().mapIndexed { idx, page ->
            val sourceWidgets = when {
                page.widgets.isNotEmpty() -> page.widgets
                page.widgetStack.widgetIds.isNotEmpty() && widgetProviderResolver != null ->
                    page.effectiveWidgets(cols, page.gridRows(idx == primaryIdx, exportPrefs.gridRows))
                else -> emptyList()
            }
            val portableWidgets = sourceWidgets.take(MAX_WIDGETS_PER_PAGE).mapNotNull { widget ->
                val resolvedProviders = ArrayList<WidgetProviderBackup>(
                    widget.widgetIds.size + widget.pendingRestoreProviders.size
                )
                if (widgetProviderResolver != null) {
                    for (id in widget.widgetIds) {
                        if (id > 0) {
                            widgetProviderResolver(id)?.let(::sanitizeProviderBackup)?.let { resolvedProviders += it }
                        }
                    }
                }
                for (existing in widget.pendingRestoreProviders) {
                    sanitizeProviderBackup(existing)?.let { resolvedProviders += it }
                }
                val capped = resolvedProviders.take(MAX_PROVIDERS_PER_WIDGET_STACK)
                if (capped.isEmpty()) null
                else widget.copy(
                    widgetIds = emptyList(),
                    activeIndex = widget.activeIndex.coerceIn(0, capped.lastIndex),
                    pendingRestoreProviders = capped
                )
            }
            page.copy(
                widgets = portableWidgets,
                widgetStack = page.widgetStack.copy(widgetIds = emptyList(), activeIndex = 0)
            )
        }

        val popupByApp = LinkedHashMap<String, BackupPopupWidgetSpec>()
        for ((mapKey, binding) in layout.popupWidgets) {
            val cleanKey = binding.appStorageKey.trim().ifEmpty { mapKey.trim() }
            val resolved = if (binding.appWidgetId > 0) {
                widgetProviderResolver?.invoke(binding.appWidgetId)
            } else null
            val rawComp = binding.providerComponent.trim()
                .ifEmpty { resolved?.providerComponent?.trim().orEmpty() }
            if (cleanKey.isEmpty() || !isValidProviderComponent(rawComp)) continue
            val resolvedLabel = resolved?.label?.trim().orEmpty()
            popupByApp[cleanKey] = BackupPopupWidgetSpec(
                appStorageKey = cleanKey,
                providerComponent = rawComp,
                label = resolvedLabel.take(MAX_WIDGET_LABEL_CHARS),
                heightDp = binding.heightDp.coerceIn(120, 420)
            )
        }
        for (existing in layout.pendingPopupWidgets) {
            val cleanKey = existing.appStorageKey.trim()
            if (cleanKey.isEmpty() || popupByApp.containsKey(cleanKey)) continue
            if (!isValidProviderComponent(existing.providerComponent)) continue
            popupByApp[cleanKey] = existing.copy(
                appStorageKey = cleanKey,
                providerComponent = existing.providerComponent.trim(),
                label = existing.label.trim().take(MAX_WIDGET_LABEL_CHARS),
                heightDp = existing.heightDp.coerceIn(120, 420)
            )
        }

        val exportFeedWidget = if (layout.feedWidgetId > 0) {
            widgetProviderResolver?.invoke(layout.feedWidgetId)?.let(::sanitizeProviderBackup)
                ?: layout.pendingFeedWidget?.let(::sanitizeProviderBackup)
        } else {
            layout.pendingFeedWidget?.let(::sanitizeProviderBackup)
        }

        val exportLayout = layout
            .withPages(exportPages)
            .copy(
                widgetStack = layout.widgetStack.copy(widgetIds = emptyList(), activeIndex = 0),
                popupWidgets = emptyMap(),
                feedWidgetId = 0,
                pendingPopupWidgets = popupByApp.values.take(MAX_PENDING_POPUP_WIDGETS),
                pendingFeedWidget = exportFeedWidget
            )

        return json.encodeToString(
            OrbitBackupPayload(
                version = CURRENT_VERSION,
                exportedAtMs = nowMs,
                prefs = exportPrefs,
                layout = exportLayout,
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
        val decoded = OrbitLog.runLogged("OrbitBackup", "decodeBackup") {
            json.decodeFromString<OrbitBackupPayload>(rawJson)
        }.getOrNull() ?: return null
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
            autoMindfulExemptPackages = decoded.prefs.autoMindfulExemptPackages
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
            autoMindfulDailyLimitMinutes = decoded.prefs.autoMindfulDailyLimitMinutes.coerceIn(15, 60),
            customAppBangs = sanitizeCustomBangs(decoded.prefs.customAppBangs)
        )

        val safeCols = safePrefs.gridColumns
        val seenWidgetIds = HashSet<String>()
        val sanitizedPages = decoded.layout.effectivePages().take(MAX_PAGES).map { page ->
            val maxRowsForPage = 6
            val safeWidgets = page.widgets
                .take(MAX_WIDGETS_PER_PAGE)
                .mapNotNull { widget ->
                    val sanitizedProviders = widget.pendingRestoreProviders
                        .asSequence()
                        .mapNotNull(::sanitizeProviderBackup)
                        .take(MAX_PROVIDERS_PER_WIDGET_STACK)
                        .toList()
                    if (sanitizedProviders.isEmpty()) return@mapNotNull null
                    val uniqueId = widget.id.trim().takeIf { it.isNotEmpty() && seenWidgetIds.add(it) }
                        ?: "widget_${UUID.randomUUID()}".also { seenWidgetIds.add(it) }
                    val cs = widget.colSpan.coerceIn(1, safeCols)
                    val rs = widget.rowSpan.coerceIn(1, maxRowsForPage)
                    val c = widget.col.coerceIn(0, (safeCols - cs).coerceAtLeast(0))
                    val r = widget.row.coerceIn(0, (maxRowsForPage - rs).coerceAtLeast(0))
                    widget.copy(
                        id = uniqueId,
                        widgetIds = emptyList(),
                        activeIndex = widget.activeIndex.coerceIn(0, sanitizedProviders.lastIndex),
                        col = c,
                        row = r,
                        colSpan = cs,
                        rowSpan = rs,
                        pendingRestoreProviders = sanitizedProviders
                    )
                }
            page.copy(
                widgets = safeWidgets,
                widgetStack = page.widgetStack.copy(
                    widgetIds = emptyList(),
                    activeIndex = 0
                )
            )
        }

        val seenPopupKeys = HashSet<String>()
        val safePendingPopups = ArrayList<BackupPopupWidgetSpec>()
        for (spec in decoded.layout.pendingPopupWidgets) {
            if (safePendingPopups.size >= MAX_PENDING_POPUP_WIDGETS) break
            val cleanKey = spec.appStorageKey.trim()
            val cleanComp = spec.providerComponent.trim()
            if (cleanKey.isEmpty() || !isValidProviderComponent(cleanComp)) continue
            if (!seenPopupKeys.add(cleanKey)) continue
            safePendingPopups += BackupPopupWidgetSpec(
                appStorageKey = cleanKey,
                providerComponent = cleanComp,
                label = spec.label.trim().take(MAX_WIDGET_LABEL_CHARS),
                heightDp = spec.heightDp.coerceIn(120, 420)
            )
        }
        // Migrate pre-v1.0.2 backups that stored pop-up widgets only in layout.popupWidgets.
        for ((mapKey, binding) in decoded.layout.popupWidgets) {
            if (safePendingPopups.size >= MAX_PENDING_POPUP_WIDGETS) break
            val cleanKey = binding.appStorageKey.trim().ifEmpty { mapKey.trim() }
            val cleanComp = binding.providerComponent.trim()
            if (cleanKey.isEmpty() || !isValidProviderComponent(cleanComp)) continue
            if (!seenPopupKeys.add(cleanKey)) continue
            safePendingPopups += BackupPopupWidgetSpec(
                appStorageKey = cleanKey,
                providerComponent = cleanComp,
                label = "",
                heightDp = binding.heightDp.coerceIn(120, 420)
            )
        }

        val safePendingFeed = decoded.layout.pendingFeedWidget?.let(::sanitizeProviderBackup)

        val safeLayout = decoded.layout
            .withPages(sanitizedPages)
            .copy(
                widgetStack = decoded.layout.widgetStack.copy(widgetIds = emptyList(), activeIndex = 0),
                popupWidgets = emptyMap(),
                feedWidgetId = 0,
                pendingPopupWidgets = safePendingPopups,
                pendingFeedWidget = safePendingFeed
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

    private fun sanitizeCustomBangs(raw: List<CustomAppBang>): List<CustomAppBang> {
        if (raw.isEmpty()) return emptyList()
        val seenPrefixes = HashSet<String>()
        val seenIds = HashSet<String>()
        val out = ArrayList<CustomAppBang>(raw.size.coerceAtMost(AppBangRegistry.MAX_CUSTOM_BANGS))
        for (item in raw) {
            if (out.size >= AppBangRegistry.MAX_CUSTOM_BANGS) break
            val prefix = item.prefix.trim().removePrefix("!").lowercase(Locale.US)
            if (prefix.length !in 1..MAX_BANG_PREFIX_CHARS) continue
            if (!prefix.all { it in 'a'..'z' || it in '0'..'9' }) continue
            val url = item.urlTemplate.trim()
            if (!AppBangRegistry.isSafeBangUrlTemplate(url)) continue
            if (!seenPrefixes.add(prefix)) continue
            val id = item.id.trim().takeIf { it.isNotEmpty() && seenIds.add(it) }
                ?: UUID.randomUUID().toString().also { seenIds.add(it) }
            val label = item.label.trim().take(MAX_BANG_LABEL_CHARS).ifEmpty { prefix }
            val pkg = item.preferredPackage?.trim()?.take(120)?.takeIf { it.isNotEmpty() }
            out += CustomAppBang(
                id = id,
                prefix = prefix,
                label = label,
                urlTemplate = url,
                preferredPackage = pkg
            )
        }
        return out
    }
}
