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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

private val Context.orbitDataStore: DataStore<Preferences> by preferencesDataStore(name = "orbit_store")

/**
 * Single DataStore-backed persistence layer for Orbit.
 * Keeps hot state in memory StateFlows so UI reads are allocation-free and synchronous.
 */
class OrbitStore(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private object Keys {
        val PREFS = stringPreferencesKey("orbit_prefs_v1")
        val LAYOUT = stringPreferencesKey("orbit_layout_v1")
        val COUNTS = stringPreferencesKey("orbit_launch_counts_v1")
        val RECENTS = stringPreferencesKey("orbit_recent_launches_v1")
        val NOTES = stringPreferencesKey("orbit_quick_notes_v1")
    }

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

    @Volatile
    private var loaded = false

    fun loadAsync() {
        if (loaded) return
        scope.launch {
            val snapshot = context.orbitDataStore.data.first()
            val decodedPrefs = snapshot[Keys.PREFS]?.let {
                runCatching { json.decodeFromString<OrbitPrefs>(it) }.getOrNull()
            } ?: OrbitPrefs()

            val decodedLayout = snapshot[Keys.LAYOUT]?.let {
                runCatching { json.decodeFromString<OrbitLayout>(it) }.getOrNull()
            } ?: DefaultLayoutFactory.create(context).also { initial ->
                context.orbitDataStore.edit { it[Keys.LAYOUT] = json.encodeToString(initial) }
            }

            val decodedCounts = snapshot[Keys.COUNTS]?.let {
                runCatching { json.decodeFromString<Map<String, Int>>(it) }.getOrNull()
            } ?: emptyMap()

            val decodedRecents = snapshot[Keys.RECENTS]?.let {
                runCatching { json.decodeFromString<List<String>>(it) }.getOrNull()
            } ?: emptyList()

            val decodedNotes = snapshot[Keys.NOTES]?.let {
                runCatching { json.decodeFromString<List<QuickNote>>(it) }.getOrNull()
            } ?: emptyList()

            _prefs.value = decodedPrefs
            _layout.value = decodedLayout
            _launchCounts.value = decodedCounts
            _recentLaunches.value = decodedRecents
            _notes.value = decodedNotes
            loaded = true
        }
    }

    fun updatePrefs(transform: (OrbitPrefs) -> OrbitPrefs) {
        val updated = transform(_prefs.value)
        _prefs.value = updated
        scope.launch {
            context.orbitDataStore.edit { it[Keys.PREFS] = json.encodeToString(updated) }
        }
    }

    fun updateLayout(transform: (OrbitLayout) -> OrbitLayout) {
        val updated = transform(_layout.value)
        _layout.value = updated
        scope.launch {
            context.orbitDataStore.edit { it[Keys.LAYOUT] = json.encodeToString(updated) }
        }
    }

    fun recordLaunch(key: AppKey) {
        val id = key.storageKey
        val nextCounts = _launchCounts.value.toMutableMap()
        nextCounts[id] = (nextCounts[id] ?: 0) + 1
        _launchCounts.value = nextCounts

        val nextRecents = buildList(20) {
            add(id)
            for (existing in _recentLaunches.value) {
                if (existing != id && size < 20) add(existing)
            }
        }
        _recentLaunches.value = nextRecents

        scope.launch {
            context.orbitDataStore.edit {
                it[Keys.COUNTS] = json.encodeToString(nextCounts)
                it[Keys.RECENTS] = json.encodeToString(nextRecents)
            }
        }
    }

    fun addQuickNote(text: String, isTask: Boolean) {
        val formatted = com.orbit.launcher.search.QuickNoteFormatter.capitalizeSentences(text)
        if (formatted.isEmpty()) return
        val note = QuickNote(
            id = UUID.randomUUID().toString(),
            text = formatted,
            isTask = isTask,
            done = false,
            createdAtMs = System.currentTimeMillis()
        )
        val updated = listOf(note) + _notes.value
        _notes.value = updated
        persistNotes(updated)
    }

    fun toggleNoteDone(id: String) {
        val updated = _notes.value.map {
            if (it.id == id) it.copy(done = !it.done) else it
        }
        _notes.value = updated
        persistNotes(updated)
    }

    fun deleteNote(id: String) {
        val updated = _notes.value.filterNot { it.id == id }
        _notes.value = updated
        persistNotes(updated)
    }

    fun exportBackupJson(): String {
        return OrbitBackupManager.encodeBackup(
            prefs = _prefs.value,
            layout = _layout.value,
            notes = _notes.value
        )
    }

    fun restoreFromBackup(payload: OrbitBackupPayload) {
        _prefs.value = payload.prefs
        _layout.value = payload.layout
        _notes.value = payload.notes
        scope.launch {
            context.orbitDataStore.edit {
                it[Keys.PREFS] = json.encodeToString(payload.prefs)
                it[Keys.LAYOUT] = json.encodeToString(payload.layout)
                it[Keys.NOTES] = json.encodeToString(payload.notes)
            }
        }
    }

    private fun persistNotes(list: List<QuickNote>) {
        scope.launch {
            context.orbitDataStore.edit { it[Keys.NOTES] = json.encodeToString(list) }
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
