package com.orbit.launcher.core

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean

private val Context.orbitDataStore: DataStore<Preferences> by preferencesDataStore(name = "orbit_store")

/**
 * Storage abstraction backing [OrbitStore].
 * Production uses Jetpack DataStore; unit tests can supply a deterministic in-memory backend.
 */
interface OrbitStorageBackend {
    suspend fun readAll(): Map<String, String>
    suspend fun write(entries: Map<String, String>)
}

private class DataStoreOrbitBackend(private val context: Context) : OrbitStorageBackend {
    override suspend fun readAll(): Map<String, String> {
        val snapshot = context.orbitDataStore.data.first()
        val result = HashMap<String, String>(8)
        for (name in OrbitStore.ALL_KEY_NAMES) {
            val value = snapshot[stringPreferencesKey(name)]
            if (value != null) result[name] = value
        }
        return result
    }

    override suspend fun write(entries: Map<String, String>) {
        if (entries.isEmpty()) return
        context.orbitDataStore.edit { mutable ->
            for ((k, v) in entries) {
                mutable[stringPreferencesKey(k)] = v
            }
        }
    }
}

/**
 * Single serialized persistence layer for Orbit.
 *
 * Concurrency guarantees:
 * 1. Cold-start hydration gate: mutations issued before [loadAsync] finishes are queued behind
 *    initial disk hydration so they never overwrite persisted user state with empty defaults or
 *    get clobbered by a late load.
 * 2. Strict FIFO write serialization: all disk writes run through a single sequential writer
 *    channel, eliminating out-of-order DataStore commits during rapid drag/edit/undo actions.
 * 3. Zero-latency reads: hot state lives in memory [StateFlow]s updated atomically under a lock.
 */
class OrbitStore internal constructor(
    private val backend: OrbitStorageBackend,
    private val defaultLayoutProvider: () -> OrbitLayout,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val onDeleteAttachments: ((List<String>) -> Unit)? = null
) {

    constructor(context: Context) : this(
        backend = DataStoreOrbitBackend(context.applicationContext),
        defaultLayoutProvider = { DefaultLayoutFactory.create(context.applicationContext) },
        onDeleteAttachments = { paths ->
            val appCtx = context.applicationContext
            NoteAttachmentStore.deleteFiles(appCtx, paths)
        }
    )

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
        encodeDefaults = true
    }

    internal companion object Keys {
        const val KEY_PREFS = "orbit_prefs_v1"
        const val KEY_LAYOUT = "orbit_layout_v1"
        const val KEY_COUNTS = "orbit_launch_counts_v1"
        const val KEY_RECENTS = "orbit_recent_launches_v1"
        const val KEY_NOTES = "orbit_quick_notes_v1"
        const val KEY_ROUTINE_STATS = "orbit_routine_stats_v1"
        const val KEY_SNIPPETS = "orbit_text_snippets_v1"
        const val KEY_WEATHER_CACHE = "orbit_weather_cache_v1"
        const val KEY_FX_CACHE = "orbit_fx_cache_v1"
        const val KEY_FOCUS_TIMER = "orbit_focus_timer_v1"
        const val KEY_PARKED_CAR = "orbit_parked_car_v1"
        const val KEY_PLACE_CARDS = "orbit_place_cards_v1"
        const val KEY_SMART_CHECK_IN = "orbit_smart_check_in_v1"
        const val KEY_PRO_ENTITLEMENT = "orbit_pro_entitlement_v1"
        const val MAX_NOTE_TEXT_CHARS = 4_000
        const val MAX_PLACE_CARDS = 30

        val ALL_KEY_NAMES = listOf(
            KEY_PREFS, KEY_LAYOUT, KEY_COUNTS, KEY_RECENTS, KEY_NOTES, KEY_ROUTINE_STATS,
            KEY_SNIPPETS, KEY_WEATHER_CACHE, KEY_FX_CACHE, KEY_FOCUS_TIMER, KEY_PARKED_CAR,
            KEY_PLACE_CARDS, KEY_SMART_CHECK_IN, KEY_PRO_ENTITLEMENT
        )
    }

    private sealed interface WriteCommand {
        data class EncodeAndPersist(val encode: () -> Map<String, String>) : WriteCommand
        data class DeferredMutation(val action: () -> (() -> Map<String, String>)?) : WriteCommand
    }

    private val stateLock = Any()
    private val protectedPageOwners = HashMap<String, MutableSet<String>>()
    private val loadStarted = AtomicBoolean(false)
    private val hydrated = CompletableDeferred<Unit>()
    private val writeQueue = Channel<WriteCommand>(Channel.UNLIMITED)

    private val _prefs = MutableStateFlow(OrbitPrefs())
    val prefs: StateFlow<OrbitPrefs> = _prefs.asStateFlow()

    private val _layout = MutableStateFlow(OrbitLayout())
    val layout: StateFlow<OrbitLayout> = _layout.asStateFlow()

    private val _launchCounts = MutableStateFlow<Map<String, Int>>(emptyMap())
    val launchCounts: StateFlow<Map<String, Int>> = _launchCounts.asStateFlow()

    private val _recentLaunches = MutableStateFlow<List<String>>(emptyList())
    val recentLaunches: StateFlow<List<String>> = _recentLaunches.asStateFlow()

    private val _notes = MutableStateFlow<List<QuickNote>>(emptyList())
    val notes: StateFlow<List<QuickNote>> = _notes.asStateFlow()

    private val _routineStats = MutableStateFlow<Map<String, AppRoutineHistogram>>(emptyMap())
    val routineStats: StateFlow<Map<String, AppRoutineHistogram>> = _routineStats.asStateFlow()

    private val _snippets = MutableStateFlow<List<TextSnippet>>(emptyList())
    val snippets: StateFlow<List<TextSnippet>> = _snippets.asStateFlow()

    private val _weatherCache = MutableStateFlow<CachedWeatherSnapshot?>(null)
    val weatherCache: StateFlow<CachedWeatherSnapshot?> = _weatherCache.asStateFlow()

    private val _fxCache = MutableStateFlow<CachedFxRates?>(null)
    val fxCache: StateFlow<CachedFxRates?> = _fxCache.asStateFlow()

    private val _focusTimer = MutableStateFlow<FocusTimerSession?>(null)
    val focusTimer: StateFlow<FocusTimerSession?> = _focusTimer.asStateFlow()

    private val _parkedCar = MutableStateFlow<ParkedCarSession?>(null)
    val parkedCar: StateFlow<ParkedCarSession?> = _parkedCar.asStateFlow()

    private val _placeCards = MutableStateFlow<List<InstantPlaceCard>>(emptyList())
    val placeCards: StateFlow<List<InstantPlaceCard>> = _placeCards.asStateFlow()

    private val _smartCheckInState = MutableStateFlow(com.orbit.launcher.smartspace.SmartCheckInSnoozeState())
    val smartCheckInState: StateFlow<com.orbit.launcher.smartspace.SmartCheckInSnoozeState> = _smartCheckInState.asStateFlow()

    private val _proEntitlement = MutableStateFlow(com.orbit.launcher.billing.ProEntitlementState())
    val proEntitlement: StateFlow<com.orbit.launcher.billing.ProEntitlementState> = _proEntitlement.asStateFlow()

    @Volatile
    private var isHydrated: Boolean = false

    init {
        scope.launch {
            hydrated.await()
            for (cmd in writeQueue) {
                val encoder: (() -> Map<String, String>)? = when (cmd) {
                    is WriteCommand.EncodeAndPersist -> cmd.encode
                    is WriteCommand.DeferredMutation -> synchronized(stateLock) { cmd.action() }
                }
                val entries = runCatching { encoder?.invoke() }.getOrNull().orEmpty()
                if (entries.isNotEmpty()) {
                    runCatching { backend.write(entries) }
                }
            }
        }
    }

    fun loadAsync() {
        if (!loadStarted.compareAndSet(false, true)) return
        scope.launch {
            try {
                val snapshot = runCatching { backend.readAll() }.getOrDefault(emptyMap())
                val decodedPrefs = snapshot[KEY_PREFS]?.let {
                    runCatching { json.decodeFromString<OrbitPrefs>(it) }.getOrNull()
                } ?: OrbitPrefs()

                val existingLayout = snapshot[KEY_LAYOUT]?.let {
                    runCatching { json.decodeFromString<OrbitLayout>(it) }.getOrNull()
                }
                val rawLoadedLayout = existingLayout ?: defaultLayoutProvider()
                val decodedLayout = rawLoadedLayout.pruneEmptyPages()
                if (existingLayout == null || decodedLayout != existingLayout) {
                    runCatching {
                        backend.write(mapOf(KEY_LAYOUT to json.encodeToString(decodedLayout)))
                    }
                }

                val decodedCounts = snapshot[KEY_COUNTS]?.let {
                    runCatching { json.decodeFromString<Map<String, Int>>(it) }.getOrNull()
                } ?: emptyMap()

                val decodedRecents = snapshot[KEY_RECENTS]?.let {
                    runCatching { json.decodeFromString<List<String>>(it) }.getOrNull()
                } ?: emptyList()

                val decodedNotes = snapshot[KEY_NOTES]?.let {
                    runCatching { json.decodeFromString<List<QuickNote>>(it) }.getOrNull()
                } ?: emptyList()

                val decodedRoutineStats = snapshot[KEY_ROUTINE_STATS]?.let {
                    runCatching { json.decodeFromString<Map<String, AppRoutineHistogram>>(it) }.getOrNull()
                } ?: emptyMap()

                val decodedSnippets = snapshot[KEY_SNIPPETS]?.let {
                    runCatching { json.decodeFromString<List<TextSnippet>>(it) }.getOrNull()
                } ?: emptyList()

                val decodedWeather = snapshot[KEY_WEATHER_CACHE]?.let {
                    runCatching { json.decodeFromString<CachedWeatherSnapshot>(it) }.getOrNull()
                }

                val decodedFx = snapshot[KEY_FX_CACHE]?.let {
                    runCatching { json.decodeFromString<CachedFxRates>(it) }.getOrNull()
                }

                val decodedFocusTimer = snapshot[KEY_FOCUS_TIMER]?.takeIf { it.isNotBlank() }?.let {
                    runCatching { json.decodeFromString<FocusTimerSession>(it) }.getOrNull()
                }

                val decodedParkedCar = snapshot[KEY_PARKED_CAR]?.takeIf { it.isNotBlank() }?.let {
                    runCatching { json.decodeFromString<ParkedCarSession>(it) }.getOrNull()
                }

                val decodedPlaceCards = snapshot[KEY_PLACE_CARDS]?.takeIf { it.isNotBlank() }?.let {
                    runCatching { json.decodeFromString<List<InstantPlaceCard>>(it) }.getOrNull()
                }?.take(MAX_PLACE_CARDS) ?: emptyList()

                val decodedSmartCheckIn = snapshot[KEY_SMART_CHECK_IN]?.takeIf { it.isNotBlank() }?.let {
                    runCatching {
                        json.decodeFromString<com.orbit.launcher.smartspace.SmartCheckInSnoozeState>(it)
                    }.getOrNull()
                }?.pruned(System.currentTimeMillis())
                    ?: com.orbit.launcher.smartspace.SmartCheckInSnoozeState()

                val decodedProEntitlement = snapshot[KEY_PRO_ENTITLEMENT]?.takeIf { it.isNotBlank() }?.let {
                    runCatching {
                        json.decodeFromString<com.orbit.launcher.billing.ProEntitlementState>(it)
                    }.getOrNull()
                } ?: com.orbit.launcher.billing.ProEntitlementState()

                synchronized(stateLock) {
                    _prefs.value = decodedPrefs
                    OrbitUi.hapticsEnabled = decodedPrefs.hapticsEnabled
                    OrbitUi.blurEnabled = decodedPrefs.blurEnabled
                    _layout.value = decodedLayout
                    _launchCounts.value = decodedCounts
                    _recentLaunches.value = decodedRecents
                    _notes.value = decodedNotes
                    _routineStats.value = decodedRoutineStats
                    _snippets.value = decodedSnippets
                    _weatherCache.value = decodedWeather
                    _fxCache.value = decodedFx
                    _focusTimer.value = decodedFocusTimer
                    _parkedCar.value = decodedParkedCar
                    _placeCards.value = decodedPlaceCards
                    _smartCheckInState.value = decodedSmartCheckIn
                    _proEntitlement.value = decodedProEntitlement
                    isHydrated = true
                }
            } finally {
                hydrated.complete(Unit)
            }
        }
    }

    /** Suspends until initial disk hydration has finished (useful for tests & startup barriers). */
    suspend fun awaitLoaded() {
        loadAsync()
        hydrated.await()
    }

    fun updatePrefs(transform: (OrbitPrefs) -> OrbitPrefs) {
        mutateAndPersist {
            val updated = transform(_prefs.value)
            _prefs.value = updated
            OrbitUi.hapticsEnabled = updated.hapticsEnabled
            OrbitUi.blurEnabled = updated.blurEnabled
            { mapOf(KEY_PREFS to json.encodeToString(updated)) }
        }
    }

    fun updateProEntitlement(next: com.orbit.launcher.billing.ProEntitlementState) {
        mutateAndPersist {
            if (_proEntitlement.value == next) {
                null
            } else {
                _proEntitlement.value = next
                { mapOf(KEY_PRO_ENTITLEMENT to json.encodeToString(next)) }
            }
        }
    }

    /**
     * Temporarily shields a newly created empty home screen from auto-pruning while the user
     * is dragging onto it, binding a widget onto it, or actively editing; protection automatically
     * expires as soon as an item or widget is placed on that screen or [releaseProtectedEmptyPages]
     * releases its [owner].
     */
    fun protectEmptyPage(pageId: String, owner: String = "default") {
        synchronized(stateLock) {
            protectedPageOwners.getOrPut(pageId) { HashSet() }.add(owner)
        }
    }

    /**
     * Releases temporary empty-page protection for [pageIds] (or all protected pages when null),
     * optionally scoped to [owner], and immediately prunes any now-unprotected empty screens.
     */
    fun releaseProtectedEmptyPages(pageIds: Set<String>? = null, owner: String? = null) {
        val shouldPrune = synchronized(stateLock) {
            if (owner == null) {
                if (pageIds == null) {
                    protectedPageOwners.clear()
                    true
                } else {
                    var removedAny = false
                    for (id in pageIds) {
                        if (protectedPageOwners.remove(id) != null) removedAny = true
                    }
                    removedAny
                }
            } else {
                var unprotectedAny = false
                val targetKeys = pageIds ?: protectedPageOwners.keys.toSet()
                for (id in targetKeys) {
                    val owners = protectedPageOwners[id] ?: continue
                    if (owners.remove(owner) && owners.isEmpty()) {
                        protectedPageOwners.remove(id)
                        unprotectedAny = true
                    }
                }
                unprotectedAny
            }
        }
        if (shouldPrune) {
            updateLayout(pruneEmpty = true) { it }
        }
    }

    fun updateLayout(pruneEmpty: Boolean = true, transform: (OrbitLayout) -> OrbitLayout) {
        mutateAndPersist {
            val prev = _layout.value
            val raw = transform(prev)
            if (protectedPageOwners.isNotEmpty()) {
                val pagesById = raw.effectivePages().associateBy { it.id }
                protectedPageOwners.keys.removeAll { id ->
                    val page = pagesById[id]
                    page == null || !page.isEmpty
                }
            }
            val updated = if (pruneEmpty) raw.pruneEmptyPages(protectedPageOwners.keys) else raw
            if (updated == prev) {
                null
            } else {
                _layout.value = updated
                { mapOf(KEY_LAYOUT to json.encodeToString(updated)) }
            }
        }
    }

    fun recordLaunch(
        key: AppKey,
        audioConnected: Boolean = false,
        nowMs: Long = System.currentTimeMillis()
    ) {
        val id = key.storageKey
        mutateAndPersist {
            val nextCounts = HashMap(_launchCounts.value)
            nextCounts[id] = (nextCounts[id] ?: 0) + 1
            _launchCounts.value = nextCounts

            val nextRecents = buildList(20) {
                add(id)
                for (existing in _recentLaunches.value) {
                    if (existing != id && size < 20) add(existing)
                }
            }
            _recentLaunches.value = nextRecents

            val ctx = SmartAppPredictor.resolveContext(nowMs = nowMs, audioConnected = audioConnected)
            val nextRoutine = SmartAppPredictor.recordLaunch(_routineStats.value, id, ctx)
            _routineStats.value = nextRoutine

            {
                mapOf(
                    KEY_COUNTS to json.encodeToString(nextCounts),
                    KEY_RECENTS to json.encodeToString(nextRecents),
                    KEY_ROUTINE_STATS to json.encodeToString(nextRoutine)
                )
            }
        }
    }

    fun addQuickNote(
        text: String,
        isTask: Boolean,
        attachmentPaths: List<String> = emptyList(),
        isPrivate: Boolean = false
    ) {
        val clipped = text.trim().take(MAX_NOTE_TEXT_CHARS)
        val formatted = com.orbit.launcher.search.QuickNoteFormatter.capitalizeSentences(clipped)
            .take(MAX_NOTE_TEXT_CHARS)
        val cleanAttachments = attachmentPaths
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE)
            .toList()
        if (formatted.isEmpty() && cleanAttachments.isEmpty()) return
        val note = QuickNote(
            id = UUID.randomUUID().toString(),
            text = formatted,
            isTask = isTask,
            done = false,
            createdAtMs = System.currentTimeMillis(),
            attachmentPaths = cleanAttachments,
            pinned = false,
            isPrivate = isPrivate
        )
        mutateAndPersist {
            val updated = listOf(note) + _notes.value
            _notes.value = updated
            { mapOf(KEY_NOTES to json.encodeToString(updated)) }
        }
    }

    fun updateQuickNote(
        id: String,
        text: String,
        isTask: Boolean,
        attachmentPaths: List<String> = emptyList()
    ) {
        val clipped = text.trim().take(MAX_NOTE_TEXT_CHARS)
        val formatted = com.orbit.launcher.search.QuickNoteFormatter.capitalizeSentences(clipped)
            .take(MAX_NOTE_TEXT_CHARS)
        val cleanAttachments = attachmentPaths
            .asSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
            .take(NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE)
            .toList()
        if (formatted.isEmpty() && cleanAttachments.isEmpty()) return
        mutateAndPersist {
            var removedAttachments: List<String> = emptyList()
            val updated = _notes.value.map { existing ->
                if (existing.id == id) {
                    removedAttachments = existing.attachmentPaths.filterNot { it in cleanAttachments }
                    existing.copy(
                        text = formatted,
                        isTask = isTask,
                        done = if (isTask) existing.done else false,
                        attachmentPaths = cleanAttachments
                    )
                } else {
                    existing
                }
            }
            _notes.value = updated
            if (removedAttachments.isNotEmpty()) {
                scope.launch { onDeleteAttachments?.invoke(removedAttachments) }
            }
            { mapOf(KEY_NOTES to json.encodeToString(updated)) }
        }
    }

    fun toggleNoteDone(id: String) {
        mutateAndPersist {
            val updated = _notes.value.map {
                if (it.id == id) it.copy(done = !it.done) else it
            }
            _notes.value = updated
            { mapOf(KEY_NOTES to json.encodeToString(updated)) }
        }
    }

    fun setNoteDoneAndPinned(id: String, done: Boolean, pinned: Boolean) {
        mutateAndPersist {
            val target = _notes.value.firstOrNull { it.id == id } ?: return@mutateAndPersist null
            val safePinned = pinned && !target.isPrivate
            val updated = _notes.value.map { note ->
                when {
                    note.id == id -> note.copy(done = done, pinned = safePinned)
                    safePinned && note.pinned -> note.copy(pinned = false)
                    else -> note
                }
            }
            _notes.value = updated
            { mapOf(KEY_NOTES to json.encodeToString(updated)) }
        }
    }

    /** Pins or unpins a non-private quick note to Smartspace (at most one pinned note at a time). */
    fun toggleNotePinned(id: String) {
        mutateAndPersist {
            val target = _notes.value.firstOrNull { it.id == id } ?: return@mutateAndPersist null
            if (target.isPrivate) return@mutateAndPersist null
            val willPin = !target.pinned
            val updated = _notes.value.map { note ->
                when {
                    note.id == id -> note.copy(pinned = willPin)
                    willPin && note.pinned -> note.copy(pinned = false)
                    else -> note
                }
            }
            _notes.value = updated
            { mapOf(KEY_NOTES to json.encodeToString(updated)) }
        }
    }

    fun setNotePrivate(id: String, isPrivate: Boolean) {
        mutateAndPersist {
            val updated = _notes.value.map { note ->
                if (note.id == id) {
                    note.copy(
                        isPrivate = isPrivate,
                        pinned = if (isPrivate) false else note.pinned
                    )
                } else {
                    note
                }
            }
            _notes.value = updated
            { mapOf(KEY_NOTES to json.encodeToString(updated)) }
        }
    }

    fun deleteNote(id: String) {
        mutateAndPersist {
            val removedAttachments = _notes.value
                .filter { it.id == id }
                .flatMap { it.attachmentPaths }
            val updated = _notes.value.filterNot { it.id == id }
            _notes.value = updated
            if (removedAttachments.isNotEmpty()) {
                scope.launch { onDeleteAttachments?.invoke(removedAttachments) }
            }
            { mapOf(KEY_NOTES to json.encodeToString(updated)) }
        }
    }

    fun upsertSnippet(trigger: String, label: String, body: String, existingId: String? = null) {
        val cleanTrigger = trigger.trim().removePrefix(";").lowercase().replace(Regex("\\s+"), "")
        val cleanBody = body.trim()
        if (cleanTrigger.isEmpty() || cleanBody.isEmpty()) return
        val cleanLabel = label.trim().ifEmpty { cleanTrigger }
        mutateAndPersist {
            val current = _snippets.value
            val matchId = existingId ?: current.firstOrNull { it.trigger == cleanTrigger }?.id
            val updated = if (matchId != null) {
                current.map {
                    if (it.id == matchId) it.copy(trigger = cleanTrigger, label = cleanLabel, body = cleanBody)
                    else it
                }
            } else {
                listOf(
                    TextSnippet(
                        id = UUID.randomUUID().toString(),
                        trigger = cleanTrigger,
                        label = cleanLabel,
                        body = cleanBody,
                        createdAtMs = System.currentTimeMillis()
                    )
                ) + current
            }
            _snippets.value = updated
            { mapOf(KEY_SNIPPETS to json.encodeToString(updated)) }
        }
    }

    fun deleteSnippet(id: String) {
        mutateAndPersist {
            val updated = _snippets.value.filterNot { it.id == id }
            _snippets.value = updated
            { mapOf(KEY_SNIPPETS to json.encodeToString(updated)) }
        }
    }

    fun saveWeatherCache(snapshot: CachedWeatherSnapshot?) {
        mutateAndPersist {
            _weatherCache.value = snapshot
            if (snapshot == null) {
                { mapOf(KEY_WEATHER_CACHE to "") }
            } else {
                { mapOf(KEY_WEATHER_CACHE to json.encodeToString(snapshot)) }
            }
        }
    }

    fun saveFxCache(rates: CachedFxRates?) {
        mutateAndPersist {
            _fxCache.value = rates
            if (rates == null) {
                { mapOf(KEY_FX_CACHE to "") }
            } else {
                { mapOf(KEY_FX_CACHE to json.encodeToString(rates)) }
            }
        }
    }

    fun exportBackupJson(): String {
        return synchronized(stateLock) {
            OrbitBackupManager.encodeBackup(
                prefs = _prefs.value,
                layout = _layout.value,
                notes = _notes.value,
                snippets = _snippets.value,
                placeCards = _placeCards.value
            )
        }
    }

    fun upsertPlaceCard(card: InstantPlaceCard) {
        val cleanName = card.name.trim().take(60)
        if (cleanName.isEmpty()) return
        val normalized = card.copy(
            id = card.id.trim().ifEmpty { UUID.randomUUID().toString() },
            name = cleanName,
            subtitle = card.subtitle.trim().take(80),
            radiusMeters = card.radiusMeters.coerceIn(150, 5000),
            calendarKeywords = card.calendarKeywords.map { it.trim().take(48) }.filter { it.isNotEmpty() }.distinct().take(8),
            targetPackage = card.targetPackage.trim(),
            targetShortcutId = card.targetShortcutId.trim().take(128),
            targetShortcutLabel = card.targetShortcutLabel.trim().take(60),
            qrContent = card.qrContent.trim().take(1024),
            passImageFileName = card.passImageFileName?.trim()?.takeIf { it.isNotEmpty() },
            extraPins = card.extraPins
                .asSequence()
                .filter { it.latitude.isFinite() && it.longitude.isFinite() && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 }
                .take(10)
                .map { it.copy(label = it.label.trim().take(60)) }
                .toList()
        )
        mutateAndPersist {
            val existing = _placeCards.value
            val idx = existing.indexOfFirst { it.id == normalized.id }
            val updated = if (idx >= 0) {
                existing.map { if (it.id == normalized.id) normalized else it }
            } else {
                (listOf(normalized) + existing).take(MAX_PLACE_CARDS)
            }
            _placeCards.value = updated
            { mapOf(KEY_PLACE_CARDS to json.encodeToString(updated)) }
        }
    }

    fun deletePlaceCard(id: String) {
        mutateAndPersist {
            val updated = _placeCards.value.filterNot { it.id == id }
            if (updated.size == _placeCards.value.size) return@mutateAndPersist null
            _placeCards.value = updated
            { mapOf(KEY_PLACE_CARDS to json.encodeToString(updated)) }
        }
    }

    fun setPlaceCards(cards: List<InstantPlaceCard>) {
        val safe = cards
            .asSequence()
            .filter { it.name.isNotBlank() }
            .take(MAX_PLACE_CARDS)
            .map { card ->
                card.copy(
                    id = card.id.trim().ifEmpty { UUID.randomUUID().toString() },
                    name = card.name.trim().take(60),
                    subtitle = card.subtitle.trim().take(80),
                    radiusMeters = card.radiusMeters.coerceIn(150, 5000),
                    calendarKeywords = card.calendarKeywords.map { it.trim().take(48) }.filter { it.isNotEmpty() }.distinct().take(8),
                    targetPackage = card.targetPackage.trim(),
                    targetShortcutId = card.targetShortcutId.trim().take(128),
                    targetShortcutLabel = card.targetShortcutLabel.trim().take(60),
                    qrContent = card.qrContent.trim().take(1024),
                    passImageFileName = card.passImageFileName?.trim()?.takeIf { it.isNotEmpty() },
                    extraPins = card.extraPins
                        .asSequence()
                        .filter { it.latitude.isFinite() && it.longitude.isFinite() && it.latitude in -90.0..90.0 && it.longitude in -180.0..180.0 }
                        .take(10)
                        .map { it.copy(label = it.label.trim().take(60)) }
                        .toList()
                )
            }
            .toList()
        mutateAndPersist {
            _placeCards.value = safe
            { mapOf(KEY_PLACE_CARDS to json.encodeToString(safe)) }
        }
    }

    fun setFocusTimer(session: FocusTimerSession?) {
        mutateAndPersist {
            _focusTimer.value = session
            {
                mapOf(
                    KEY_FOCUS_TIMER to if (session != null) json.encodeToString(session) else ""
                )
            }
        }
    }

    fun setParkedCar(session: ParkedCarSession?) {
        mutateAndPersist {
            _parkedCar.value = session
            {
                mapOf(
                    KEY_PARKED_CAR to if (session != null) json.encodeToString(session) else ""
                )
            }
        }
    }

    fun updateParkedCar(transform: (ParkedCarSession?) -> ParkedCarSession?) {
        mutateAndPersist {
            val next = transform(_parkedCar.value)
            _parkedCar.value = next
            {
                mapOf(
                    KEY_PARKED_CAR to if (next != null) json.encodeToString(next) else ""
                )
            }
        }
    }

    fun snoozeSmartCheckIn(
        promptId: String,
        durationMs: Long,
        applyGlobalCooldown: Boolean = true,
        nowMs: Long = System.currentTimeMillis()
    ) {
        mutateAndPersist {
            val globalQuietUntil = if (applyGlobalCooldown) {
                nowMs + com.orbit.launcher.smartspace.SmartCheckInEngine.GLOBAL_QUIET_COOLDOWN_MS
            } else {
                _smartCheckInState.value.globalQuietUntilMs
            }
            val next = _smartCheckInState.value.withSnooze(
                id = promptId,
                snoozeUntilMs = nowMs + durationMs.coerceAtLeast(0L),
                globalQuietUntilMs = globalQuietUntil,
                nowMs = nowMs
            )
            _smartCheckInState.value = next
            { mapOf(KEY_SMART_CHECK_IN to json.encodeToString(next)) }
        }
    }

    fun clearSmartCheckInSnoozes() {
        mutateAndPersist {
            val empty = com.orbit.launcher.smartspace.SmartCheckInSnoozeState()
            _smartCheckInState.value = empty
            { mapOf(KEY_SMART_CHECK_IN to "") }
        }
    }

    fun restoreFromBackup(payload: OrbitBackupPayload) {
        mutateAndPersist {
            protectedPageOwners.clear()
            val sanitizedLayout = payload.layout.pruneEmptyPages()
            val mergedPrefs = if (payload.prefs.hiddenApps.isEmpty() && _prefs.value.hiddenApps.isNotEmpty()) {
                payload.prefs.copy(hiddenApps = _prefs.value.hiddenApps)
            } else {
                payload.prefs
            }
            val existingPrivateNotes = _notes.value.filter { it.isPrivate }
            val mergedNotes = if (payload.notes.none { it.isPrivate } && existingPrivateNotes.isNotEmpty()) {
                payload.notes + existingPrivateNotes
            } else {
                payload.notes
            }
            _prefs.value = mergedPrefs
            OrbitUi.hapticsEnabled = mergedPrefs.hapticsEnabled
            OrbitUi.blurEnabled = mergedPrefs.blurEnabled
            _layout.value = sanitizedLayout
            _notes.value = mergedNotes
            _snippets.value = payload.snippets
            val safePlaceCards = payload.placeCards.take(MAX_PLACE_CARDS)
            _placeCards.value = safePlaceCards
            _weatherCache.value = null
            _fxCache.value = null
            _focusTimer.value = null
            {
                mapOf(
                    KEY_PREFS to json.encodeToString(mergedPrefs),
                    KEY_LAYOUT to json.encodeToString(sanitizedLayout),
                    KEY_NOTES to json.encodeToString(mergedNotes),
                    KEY_SNIPPETS to json.encodeToString(payload.snippets),
                    KEY_PLACE_CARDS to json.encodeToString(safePlaceCards),
                    KEY_WEATHER_CACHE to "",
                    KEY_FX_CACHE to "",
                    KEY_FOCUS_TIMER to ""
                )
            }
        }
    }

    private fun mutateAndPersist(action: () -> (() -> Map<String, String>)?) {
        // Ensure hydration has been triggered so queued mutations never deadlock.
        if (!loadStarted.get()) {
            loadAsync()
        }
        var executedImmediately = false
        val immediateEncoder: (() -> Map<String, String>)? = synchronized(stateLock) {
            if (isHydrated) {
                executedImmediately = true
                action()
            } else {
                null
            }
        }
        if (executedImmediately) {
            if (immediateEncoder != null) {
                writeQueue.trySend(WriteCommand.EncodeAndPersist(immediateEncoder))
            }
        } else {
            writeQueue.trySend(WriteCommand.DeferredMutation(action))
        }
    }
}

object DefaultLayoutFactory {
    fun create(context: Context): OrbitLayout {
        val pm = context.packageManager
        val dockTargets = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MESSAGING),
            Intent.parseUri("https://example.com", Intent.URI_INTENT_SCHEME),
            Intent(android.provider.MediaStore.ACTION_IMAGE_CAPTURE)
        )

        val dockKeys = mutableListOf<AppKey>()
        for (intent in dockTargets) {
            val resolved = resolveLauncherComponent(pm, intent)
            if (resolved != null && dockKeys.none { it == resolved }) {
                dockKeys += resolved
            }
        }

        // Fill remaining initial home screen with clean starter apps from installed launcher activities
        val mainIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val activities = pm.queryIntentActivities(mainIntent, PackageManager.ResolveInfoFlags.of(0L))
            .filter { it.activityInfo.packageName != context.packageName }

        val dockSet = dockKeys.map { it.packageName }.toSet()
        val starterHome = activities
            .asSequence()
            .filter { it.activityInfo.packageName !in dockSet }
            .distinctBy { it.activityInfo.packageName }
            .take(8)
            .mapIndexed { idx, info ->
                WorkspaceItem.App(
                    id = "home_$idx",
                    key = AppKey(info.activityInfo.packageName, info.activityInfo.name, 0L)
                )
            }
            .toList()

        val dockItems = dockKeys.mapIndexed { idx, key ->
            WorkspaceItem.App(id = "dock_$idx", key = key)
        }

        return OrbitLayout(
            dock = dockItems,
            homeItems = starterHome,
            pages = listOf(HomePage(id = "page_0", items = starterHome))
        )
    }

    private fun resolveLauncherComponent(pm: PackageManager, intent: Intent): AppKey? {
        val resolve: ResolveInfo = pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
            ?: return null
        val pkg = resolve.activityInfo?.packageName ?: return null
        val launchIntent = pm.getLaunchIntentForPackage(pkg) ?: return null
        val comp = launchIntent.component ?: return null
        return AppKey(comp.packageName, comp.className, 0L)
    }
}
