package com.orbit.launcher.search

import android.Manifest
import android.content.Context
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Process
import android.provider.ContactsContract
import androidx.core.content.ContextCompat
import com.orbit.launcher.apps.AppCatalog
import com.orbit.launcher.smartspace.ActiveNotificationItem
import com.orbit.launcher.smartspace.NotificationPriority
import com.orbit.launcher.smartspace.OrbitNotificationListener

import android.os.CancellationSignal
import android.os.UserManager
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.Locale
import kotlin.coroutines.resume

data class ImmediateDeferredPreview(
    val results: List<SearchResult> = emptyList(),
    val isExactCacheHit: Boolean = false,
    val willFetchOnline: Boolean = false
)

interface AsyncSearchProvider {
    /**
     * When true, runs in a second cancellable pass after local async providers finish
     * so online providers know whether Google WebSearch is the only result so far.
     */
    val isDeferredOnline: Boolean get() = false

    fun peekImmediateDeferred(
        query: String,
        googleOnlyResult: Boolean
    ): ImmediateDeferredPreview? = null

    suspend fun search(query: String): List<SearchResult>
    suspend fun search(query: String, matchedAppPackages: Set<String>): List<SearchResult> = search(query)
    suspend fun searchDeferred(
        query: String,
        matchedAppPackages: Set<String>,
        googleOnlyResult: Boolean
    ): List<SearchResult> = search(query, matchedAppPackages)
    suspend fun searchDeferred(
        query: String,
        matchedAppPackages: Set<String>,
        googleOnlyResult: Boolean,
        elapsedSinceKeystrokeMs: Long
    ): List<SearchResult> = searchDeferred(query, matchedAppPackages, googleOnlyResult)
}

data class ShortcutCandidate<T>(
    val id: String,
    val packageName: String,
    val userSerial: Long,
    val shortcutLabel: String,
    val appLabel: String,
    val isDynamicOrPinned: Boolean = false,
    val payload: T
) {
    val shortcutLabelLower: String = shortcutLabel.trim().lowercase(Locale.US)
    val appLabelLower: String = appLabel.trim().lowercase(Locale.US)
    val combinedLower: String = "$appLabelLower $shortcutLabelLower".trim()
    val shortcutWords: List<String> = shortcutLabelLower.split(ShortcutRanker.wordSplitRegex).filter { it.isNotEmpty() }
    val combinedWords: List<String> =
        (appLabelLower.split(ShortcutRanker.wordSplitRegex) + shortcutWords).filter { it.isNotEmpty() }
}

/**
 * Pure Kotlin ranking engine for app dynamic/manifest/pinned shortcuts.
 * Scores shortcut label, app label, and multi-token "app shortcut" queries.
 */
object ShortcutRanker {
    internal val wordSplitRegex = Regex("[^\\p{L}\\p{N}]+")

    fun <T> rank(
        candidates: List<ShortcutCandidate<T>>,
        query: String,
        limit: Int = 4
    ): List<ShortcutCandidate<T>> {
        val q = query.trim().lowercase(Locale.US)
        if (q.length < 2 || candidates.isEmpty()) return emptyList()
        val queryTokens = q.split(wordSplitRegex).filter { it.isNotEmpty() }

        val scored = ArrayList<Pair<Int, ShortcutCandidate<T>>>(candidates.size)
        for (c in candidates) {
            val sLabel = c.shortcutLabelLower
            if (sLabel.isEmpty()) continue
            val aLabel = c.appLabelLower
            val combined = c.combinedLower

            val baseScore = when {
                sLabel == q -> 150
                sLabel.startsWith(q) -> 120
                combined.startsWith(q) -> 110
                c.shortcutWords.any { it.startsWith(q) } -> 95
                queryTokens.size >= 2 && allTokensMatch(queryTokens, c.combinedWords) -> 90
                sLabel.contains(q) -> 70
                aLabel.isNotEmpty() && aLabel.startsWith(q) -> 55
                else -> 0
            }
            if (baseScore <= 0) continue
            val bonus = if (c.isDynamicOrPinned) 5 else 0
            scored += (baseScore + bonus) to c
        }

        scored.sortWith(
            compareByDescending<Pair<Int, ShortcutCandidate<T>>> { it.first }
                .thenBy { it.second.shortcutLabelLower }
        )

        val out = ArrayList<ShortcutCandidate<T>>(limit)
        val seen = HashSet<String>(limit * 2)
        for ((_, c) in scored) {
            val dedupeKey = "${c.packageName}/${c.id}@${c.userSerial}"
            if (seen.add(dedupeKey)) {
                out += c
                if (out.size >= limit) break
            }
        }
        return out
    }

    private fun allTokensMatch(tokens: List<String>, words: List<String>): Boolean =
        tokens.all { tok -> words.any { it.startsWith(tok) } }
}

/**
 * Pure thread-safe TTL cache for queried shortcut candidates, preventing redundant
 * LauncherApps.getShortcuts() Binder IPCs on every Command Palette keystroke.
 */
internal class ShortcutCandidateCache<T>(
    private val ttlMs: Long = DEFAULT_TTL_MS,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private val lock = Any()
    private val loadLock = Any()
    private var cached: List<ShortcutCandidate<T>>? = null
    private var cachedAtMs: Long = 0L

    fun getOrLoad(loader: () -> List<ShortcutCandidate<T>>): List<ShortcutCandidate<T>> {
        val now = clockMs()
        synchronized(lock) {
            val current = cached
            if (current != null && (now - cachedAtMs) in 0L until ttlMs) {
                return current
            }
        }
        return synchronized(loadLock) {
            val innerNow = clockMs()
            synchronized(lock) {
                val current = cached
                if (current != null && (innerNow - cachedAtMs) in 0L until ttlMs) {
                    return@synchronized current
                }
            }
            val fresh = loader()
            synchronized(lock) {
                cached = fresh
                cachedAtMs = clockMs()
            }
            fresh
        }
    }

    fun invalidate() {
        synchronized(lock) {
            cached = null
            cachedAtMs = 0L
        }
    }

    companion object {
        const val DEFAULT_TTL_MS = 20_000L
    }
}

class ShortcutSearchProvider(
    private val context: Context,
    private val catalog: AppCatalog
) : AsyncSearchProvider {

    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val userManager = context.getSystemService(UserManager::class.java)
    private val cache = ShortcutCandidateCache<android.content.pm.ShortcutInfo>()

    @Volatile
    private var cachedHasPerm: Boolean? = null

    @Volatile
    private var cachedHasPermAtMs: Long = 0L

    fun invalidateCache() {
        cachedHasPerm = null
        cachedHasPermAtMs = 0L
        cache.invalidate()
    }

    private fun hasShortcutHostPermissionCached(la: LauncherApps): Boolean {
        val now = System.currentTimeMillis()
        val prev = cachedHasPerm
        if (prev != null && (now - cachedHasPermAtMs) in 0L until PERM_CACHE_TTL_MS) {
            return prev
        }
        val fresh = runCatching { la.hasShortcutHostPermission() }.getOrDefault(false)
        cachedHasPerm = fresh
        cachedHasPermAtMs = now
        return fresh
    }

    override suspend fun search(query: String): List<SearchResult> {
        val la = launcherApps ?: return emptyList()
        if (query.trim().length < 2) return emptyList()
        if (!hasShortcutHostPermissionCached(la)) return emptyList()

        val candidates = cache.getOrLoad { queryAllShortcuts(la) }
        return ShortcutRanker.rank(candidates, query, limit = 4).map { c ->
            SearchResult.ShortcutResult(
                id = "sc_${c.packageName}_${c.id}_${c.userSerial}",
                shortcut = c.payload,
                label = c.shortcutLabel,
                appLabel = c.appLabel,
                userSerial = c.userSerial
            )
        }
    }

    companion object {
        private const val PERM_CACHE_TTL_MS = 10_000L
    }

    private fun queryAllShortcuts(la: LauncherApps): List<ShortcutCandidate<android.content.pm.ShortcutInfo>> {
        val candidates = ArrayList<ShortcutCandidate<android.content.pm.ShortcutInfo>>(32)
        runCatching {
            val queryFlags = LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC or
                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                LauncherApps.ShortcutQuery.FLAG_MATCH_PINNED
            val catalogApps = catalog.snapshot.value.apps
            val byPkgAndSerial = catalogApps.associateBy { it.key.packageName to it.key.userSerial }
            val byPkgFallback = catalogApps.associateBy { it.key.packageName }
            val profiles = runCatching { la.profiles }.getOrNull().orEmpty()
                .ifEmpty { listOf(Process.myUserHandle()) }
            for (profile in profiles) {
                val quiet = runCatching { userManager?.isQuietModeEnabled(profile) == true }.getOrDefault(false)
                if (quiet) continue
                val serial = runCatching { userManager?.getSerialNumberForUser(profile) ?: 0L }.getOrDefault(0L)
                val sq = LauncherApps.ShortcutQuery().setQueryFlags(queryFlags)
                val shortcuts = runCatching { la.getShortcuts(sq, profile) }.getOrNull().orEmpty()
                for (s in shortcuts) {
                    val label = (s.shortLabel ?: s.longLabel)?.toString()?.trim().orEmpty()
                    if (label.isEmpty()) continue
                    val appLabel = byPkgAndSerial[s.`package` to serial]?.label
                        ?: byPkgFallback[s.`package`]?.label
                        ?: s.`package`
                    candidates += ShortcutCandidate(
                        id = s.id,
                        packageName = s.`package`,
                        userSerial = serial,
                        shortcutLabel = label,
                        appLabel = appLabel,
                        isDynamicOrPinned = s.isDynamic || s.isPinned,
                        payload = s
                    )
                }
            }
        }
        return candidates
    }
}

object NotificationGrouper {

    private val wordSplitRegex = Regex("[^\\p{L}\\p{N}]+")

    private fun matchesWordStart(text: String, q: String): Boolean {
        val lower = text.trim().lowercase()
        if (lower.isEmpty()) return false
        if (lower.startsWith(q)) return true
        return lower.split(wordSplitRegex).any { it.startsWith(q) }
    }

    private fun matchesField(text: String, q: String): Boolean {
        if (matchesWordStart(text, q)) return true
        return q.length >= 4 && text.lowercase().contains(q)
    }

    private data class RankedGroup(
        val groupKey: String,
        val items: List<ActiveNotificationItem>,
        val isMatchedApp: Boolean,
        val rankScore: Int,
        val hasTitleOrAppHit: Boolean,
        val latestTime: Long,
        val effectiveLowPriority: Boolean,
        val priorityTag: String?
    )

    fun group(
        notifications: List<ActiveNotificationItem>,
        query: String,
        packageSummaries: Map<String, String> = emptyMap(),
        matchedAppPackages: Set<String> = emptySet(),
        maxGroups: Int = 3,
        maxPerGroup: Int = 6
    ): List<SearchResult> {
        val q = query.trim().lowercase()
        if (q.length < 2) return emptyList()

        val totalCountsByKey = HashMap<String, Int>()
        val allGrouped = LinkedHashMap<String, MutableList<ActiveNotificationItem>>()
        for (item in notifications) {
            val groupKey = item.packageName.ifBlank { item.appLabel.ifBlank { item.key } }
            totalCountsByKey[groupKey] = (totalCountsByKey[groupKey] ?: 0) + 1

            val pkgMatched = item.packageName.isNotBlank() && item.packageName in matchedAppPackages
            val matches = pkgMatched ||
                matchesField(item.appLabel, q) ||
                matchesField(item.title, q) ||
                matchesField(item.text, q) ||
                (item.systemSummary?.let { matchesField(it, q) } == true)
            if (!matches) continue

            allGrouped.getOrPut(groupKey) { ArrayList() } += item
        }

        val rankedGroups = allGrouped.entries.map { (groupKey, rawItems) ->
            val sortedItems = rawItems
                .sortedWith(
                    compareBy<ActiveNotificationItem> { it.priority.ordinal }
                        .thenByDescending { it.postTimeMs }
                )
                .take(maxPerGroup)
            val first = sortedItems.first()
            val isMatchedApp = (first.packageName.isNotBlank() && first.packageName in matchedAppPackages) ||
                matchesField(first.appLabel, q)
            val bestPriority = sortedItems.minOf { it.priority }
            val hasTitleOrAppHit = isMatchedApp || sortedItems.any { matchesWordStart(it.title, q) }
            val latestTime = sortedItems.maxOf { it.postTimeMs }
            val rankScore = when {
                isMatchedApp && !bestPriority.isLowPriority -> 400
                isMatchedApp -> 300
                bestPriority == NotificationPriority.COMMUNICATION -> 200
                bestPriority == NotificationPriority.NORMAL -> 150
                else -> 50
            }
            val effectiveLowPriority = !isMatchedApp && bestPriority.isLowPriority
            val priorityTag = if (bestPriority.isLowPriority) bestPriority.badgeLabel else null

            RankedGroup(
                groupKey = groupKey,
                items = sortedItems,
                isMatchedApp = isMatchedApp,
                rankScore = rankScore,
                hasTitleOrAppHit = hasTitleOrAppHit,
                latestTime = latestTime,
                effectiveLowPriority = effectiveLowPriority,
                priorityTag = priorityTag
            )
        }.sortedWith(
            compareByDescending<RankedGroup> { it.rankScore }
                .thenByDescending { it.hasTitleOrAppHit }
                .thenByDescending { it.latestTime }
        ).take(maxGroups)

        return rankedGroups.map { group ->
            val items = group.items
            val first = items.first()
            if (items.size == 1) {
                val osSummary = first.systemSummary?.trim()?.takeIf { it.isNotEmpty() }
                SearchResult.NotificationResult(
                    id = "notif_${first.key}",
                    packageName = first.packageName,
                    title = first.title.ifBlank { first.appLabel },
                    subtitle = listOfNotNull(
                        first.appLabel.takeIf { it.isNotBlank() },
                        (osSummary ?: first.text).takeIf { it.isNotBlank() }
                    ).joinToString(" • "),
                    contentIntent = first.contentIntent,
                    systemSummary = osSummary,
                    notificationKey = first.key,
                    autoCancel = first.autoCancel,
                    isMatchedApp = group.isMatchedApp,
                    isLowPriority = group.effectiveLowPriority,
                    priorityTag = group.priorityTag,
                    latestPostTimeMs = group.latestTime
                )
            } else {
                val label = first.appLabel.ifBlank { first.packageName }
                val childSummaries = items.mapNotNull {
                    it.systemSummary?.trim()?.takeIf(String::isNotEmpty)
                }.distinct()
                val pkgSummary = packageSummaries[first.packageName]?.trim()?.takeIf { it.isNotEmpty() }
                val matchedAllForGroup = items.size >= (totalCountsByKey[group.groupKey] ?: Int.MAX_VALUE)
                val groupSystemSummary = when {
                    childSummaries.isNotEmpty() -> childSummaries.joinToString(" · ")
                    pkgSummary != null && (matchesField(first.appLabel, q) || matchedAllForGroup) -> pkgSummary
                    else -> null
                }
                SearchResult.NotificationGroup(
                    id = "notif_group_${first.packageName.ifBlank { label }}",
                    packageName = first.packageName,
                    appLabel = label,
                    entries = items.map { n ->
                        NotificationEntry(
                            key = n.key,
                            packageName = n.packageName,
                            appLabel = n.appLabel.ifBlank { label },
                            title = n.title.ifBlank { n.appLabel.ifBlank { label } },
                            text = n.text,
                            contentIntent = n.contentIntent,
                            systemSummary = n.systemSummary?.trim()?.takeIf { it.isNotEmpty() },
                            autoCancel = n.autoCancel
                        )
                    },
                    systemSummary = groupSystemSummary,
                    isMatchedApp = group.isMatchedApp,
                    isLowPriority = group.effectiveLowPriority,
                    priorityTag = group.priorityTag,
                    latestPostTimeMs = group.latestTime
                )
            }
        }
    }
}

class NotificationSearchProvider : AsyncSearchProvider {
    override suspend fun search(query: String): List<SearchResult> = search(query, emptySet())

    override suspend fun search(query: String, matchedAppPackages: Set<String>): List<SearchResult> {
        val snap = OrbitNotificationListener.snapshot.value
        return NotificationGrouper.group(
            notifications = snap.notifications,
            query = query,
            packageSummaries = snap.packageSystemSummaries,
            matchedAppPackages = matchedAppPackages
        )
    }
}

data class RawContact(
    val contactId: String,
    val displayName: String,
    val phoneNumber: String,
    val starred: Boolean = false
)

object ContactMatcher {
    private val wordSplitRegex = Regex("[^\\p{L}\\p{N}]+")

    fun filterAndDedupe(raw: List<RawContact>, query: String): List<SearchResult.ContactResult> {
        val q = query.trim().lowercase()
        if (q.length < 2) return emptyList()

        val hasLetters = q.any { it.isLetter() }
        val qDigits = q.filter { it.isDigit() }
        val scored = ArrayList<Pair<Int, RawContact>>(raw.size)

        for (contact in raw) {
            val name = contact.displayName.trim()
            val phone = contact.phoneNumber.trim()
            if (name.isEmpty() || phone.isEmpty()) continue

            val baseScore = if (hasLetters) {
                val nameLower = name.lowercase()
                when {
                    nameLower == q -> 100
                    nameLower.startsWith(q) -> 80
                    nameLower.split(wordSplitRegex).any { it.startsWith(q) } -> 60
                    else -> 0
                }
            } else {
                val phoneDigits = phone.filter { it.isDigit() }
                if (qDigits.isNotEmpty() && phoneDigits.contains(qDigits)) 50 else 0
            }
            if (baseScore <= 0) continue

            val bonus = if (contact.starred) 10 else 0
            scored += (baseScore + bonus) to contact
        }

        scored.sortWith(
            compareByDescending<Pair<Int, RawContact>> { it.first }
                .thenBy { it.second.displayName.trim().lowercase() }
        )

        val limit = if (q.length <= 2) 1 else 2
        val out = ArrayList<SearchResult.ContactResult>(limit)
        val seenIds = HashSet<String>()
        val seenPhones = HashSet<String>()
        val seenNames = HashSet<String>()

        for ((_, c) in scored) {
            val cid = c.contactId.trim().ifBlank { c.displayName.trim().lowercase() }
            val digits = c.phoneNumber.filter { it.isDigit() }
            val phoneKey = if (digits.length >= 7) digits.takeLast(10) else digits
            val nameKey = c.displayName.trim().lowercase()

            if (cid in seenIds || (phoneKey.isNotEmpty() && phoneKey in seenPhones) || nameKey in seenNames) {
                continue
            }
            seenIds += cid
            if (phoneKey.isNotEmpty()) seenPhones += phoneKey
            seenNames += nameKey

            out += SearchResult.ContactResult("contact_$cid", c.displayName.trim(), c.phoneNumber.trim())
            if (out.size >= limit) break
        }
        return out
    }
}

class ContactSearchProvider(private val context: Context) : AsyncSearchProvider {
    override suspend fun search(query: String): List<SearchResult> {
        val q = query.trim()
        if (q.length < 2) return emptyList()
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CONTACTS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return emptyList()
        }

        return suspendCancellableCoroutine { cont ->
            val signal = CancellationSignal()
            cont.invokeOnCancellation { signal.cancel() }
            val raw = ArrayList<RawContact>(24)
            val projection = arrayOf(
                ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
                ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
                ContactsContract.CommonDataKinds.Phone.NUMBER,
                ContactsContract.CommonDataKinds.Phone.STARRED
            )
            runCatching {
                val filterUri = Uri.withAppendedPath(
                    ContactsContract.CommonDataKinds.Phone.CONTENT_FILTER_URI,
                    Uri.encode(q)
                )
                context.contentResolver.query(
                    filterUri,
                    projection,
                    null,
                    null,
                    "${ContactsContract.CommonDataKinds.Phone.STARRED} DESC, ${ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY} ASC",
                    signal
                )?.use { cursor ->
                    val idxId = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.CONTACT_ID)
                    val idxName = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY)
                    val idxNum = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.NUMBER)
                    val idxStar = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Phone.STARRED)
                    while (!signal.isCanceled && cursor.moveToNext() && raw.size < 30) {
                        val name = if (idxName >= 0) cursor.getString(idxName).orEmpty() else ""
                        val num = if (idxNum >= 0) cursor.getString(idxNum).orEmpty() else ""
                        val cid = if (idxId >= 0) cursor.getString(idxId).orEmpty() else name
                        val starred = idxStar >= 0 && cursor.getInt(idxStar) == 1
                        if (name.isBlank() || num.isBlank()) continue
                        raw += RawContact(cid, name, num, starred)
                    }
                }
            }
            if (cont.isActive) {
                cont.resume(if (signal.isCanceled) emptyList() else ContactMatcher.filterAndDedupe(raw, q))
            }
        }
    }
}
