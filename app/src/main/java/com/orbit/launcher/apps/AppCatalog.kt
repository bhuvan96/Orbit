package com.orbit.launcher.apps

import android.content.ComponentName
import android.content.Context
import android.content.pm.LauncherActivityInfo
import android.content.pm.LauncherApps
import android.os.Build
import android.os.Process
import android.os.UserHandle
import android.os.UserManager
import com.orbit.launcher.core.AppKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

enum class ProfileKind {
    PERSONAL,
    WORK,
    PRIVATE
}

data class AppEntry(
    val key: AppKey,
    val label: String,
    val normalizedLabel: String,
    val initials: String,
    val packageTokens: List<String>,
    val componentName: ComponentName,
    val user: UserHandle? = null,
    val profile: ProfileKind,
    val isPaused: Boolean = false,
    val isAudioApp: Boolean = false
) {
    val sortSection: Char
        get() {
            val ch = normalizedLabel.firstOrNull() ?: return '#'
            return if (ch in 'a'..'z') ch.uppercaseChar() else '#'
        }
}

data class CatalogSnapshot(
    val apps: List<AppEntry> = emptyList(),
    val byKey: Map<String, AppEntry> = emptyMap(),
    val hasWorkProfile: Boolean = false,
    val hasPrivateSpace: Boolean = false,
    val isPrivateSpaceLocked: Boolean = false
)

/**
 * Indexes all launchable activities across Personal, Work, and Private Space profiles on Dispatchers.IO.
 * Updates reactively via LauncherApps.Callback with zero polling.
 */
class AppCatalog(private val context: Context) {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val launcherApps = context.getSystemService(LauncherApps::class.java)
    private val userManager = context.getSystemService(UserManager::class.java)

    private val _snapshot = MutableStateFlow(CatalogSnapshot())
    val snapshot: StateFlow<CatalogSnapshot> = _snapshot.asStateFlow()

    /** Immutable LauncherActivityInfo snapshot keyed by AppKey.storageKey for lock-free reads. */
    @Volatile
    private var activityInfoMap: Map<String, LauncherActivityInfo> = emptyMap()

    /** Optional listener invoked with affected package names after activityInfoMap is updated. */
    @Volatile
    var onPackagesChanged: ((Set<String>) -> Unit)? = null

    @Volatile
    private var callbackRegistered = false

    private val refreshLock = Any()
    private val pendingInvalidatedPackages = HashSet<String>()
    private var refreshJob: Job? = null

    private val callback = object : LauncherApps.Callback() {
        override fun onPackageRemoved(packageName: String, user: UserHandle) = notifyAndRefresh(setOf(packageName))
        override fun onPackageAdded(packageName: String, user: UserHandle) = notifyAndRefresh(setOf(packageName))
        override fun onPackageChanged(packageName: String, user: UserHandle) = notifyAndRefresh(setOf(packageName))
        override fun onPackagesAvailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) =
            notifyAndRefresh(packageNames.toSet())
        override fun onPackagesUnavailable(packageNames: Array<out String>, user: UserHandle, replacing: Boolean) =
            notifyAndRefresh(packageNames.toSet())
        override fun onPackagesSuspended(packageNames: Array<out String>, user: UserHandle) =
            notifyAndRefresh(packageNames.toSet())
        override fun onPackagesUnsuspended(packageNames: Array<out String>, user: UserHandle) =
            notifyAndRefresh(packageNames.toSet())
    }

    private fun notifyAndRefresh(packages: Set<String>) {
        if (packages.isNotEmpty()) {
            synchronized(refreshLock) {
                pendingInvalidatedPackages.addAll(packages)
            }
        }
        refresh(debounceMs = PACKAGE_CHANGE_DEBOUNCE_MS)
    }

    fun start() {
        if (!callbackRegistered) {
            runCatching {
                launcherApps?.registerCallback(callback)
                callbackRegistered = true
            }
        }
        refresh()
    }

    fun refresh(debounceMs: Long = 0L) {
        synchronized(refreshLock) {
            refreshJob?.cancel()
            refreshJob = scope.launch {
                if (debounceMs > 0L) {
                    delay(debounceMs)
                }
                val la = launcherApps ?: return@launch
                val um = userManager ?: return@launch
                val myUser = Process.myUserHandle()
                val profiles = runCatching { la.profiles }.getOrDefault(listOf(myUser))

                val entries = ArrayList<AppEntry>(128)
                val freshActivityMap = HashMap<String, LauncherActivityInfo>(128)
                var hasWork = false
                var hasPrivate = false
                var privateLocked = false

                for (user in profiles) {
                    ensureActive()
                    val kind = classifyProfile(la, user, myUser)
                    if (kind == ProfileKind.WORK) hasWork = true
                    if (kind == ProfileKind.PRIVATE) {
                        hasPrivate = true
                        privateLocked = runCatching { um.isQuietModeEnabled(user) }.getOrDefault(false)
                    }
                    val serial = um.getSerialNumberForUser(user)
                    val activities = runCatching { la.getActivityList(null, user) }.getOrDefault(emptyList())
                    for (info in activities) {
                        if (info.componentName.packageName == context.packageName &&
                            info.componentName.className.endsWith("LauncherActivity")
                        ) {
                            continue
                        }
                        val entry = toEntry(info, serial, user, kind)
                        entries += entry
                        freshActivityMap[entry.key.storageKey] = info
                    }
                }

                ensureActive()
                entries.sortWith(compareBy<AppEntry>({ it.normalizedLabel }, { it.key.userSerial }))
                val map = HashMap<String, AppEntry>(entries.size * 2)
                for (entry in entries) {
                    map[entry.key.storageKey] = entry
                }

                // Atomically publish fresh LauncherActivityInfo map before invalidating icon caches
                // so concurrent IconPipeline worker reads never observe an empty or stale map.
                activityInfoMap = freshActivityMap

                val invalidated = synchronized(refreshLock) {
                    if (pendingInvalidatedPackages.isEmpty()) {
                        emptySet()
                    } else {
                        val copy = pendingInvalidatedPackages.toSet()
                        pendingInvalidatedPackages.clear()
                        copy
                    }
                }
                if (invalidated.isNotEmpty()) {
                    onPackagesChanged?.invoke(invalidated)
                }

                _snapshot.value = CatalogSnapshot(
                    apps = entries,
                    byKey = map,
                    hasWorkProfile = hasWork,
                    hasPrivateSpace = hasPrivate,
                    isPrivateSpaceLocked = privateLocked
                )
            }
        }
    }

    fun activityInfoFor(key: AppKey): LauncherActivityInfo? = activityInfoMap[key.storageKey]

    fun lockOrUnlockPrivateSpace(unlock: Boolean): Boolean {
        val la = launcherApps ?: return false
        val um = userManager ?: return false
        val myUser = Process.myUserHandle()
        val privateUser = runCatching { la.profiles }.getOrNull()
            ?.firstOrNull { classifyProfile(la, it, myUser) == ProfileKind.PRIVATE }
            ?: return false

        val ok = runCatching {
            um.requestQuietModeEnabled(!unlock, privateUser)
        }.getOrDefault(false)
        if (ok) refresh()
        return ok
    }

    fun find(key: AppKey): AppEntry? = _snapshot.value.byKey[key.storageKey]

    private fun classifyProfile(
        la: LauncherApps,
        user: UserHandle,
        myUser: UserHandle
    ): ProfileKind {
        if (user == myUser) return ProfileKind.PERSONAL
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            val type = runCatching { la.getLauncherUserInfo(user)?.userType }.getOrNull()
            if (type == UserManager.USER_TYPE_PROFILE_PRIVATE) return ProfileKind.PRIVATE
            if (type == UserManager.USER_TYPE_PROFILE_MANAGED) return ProfileKind.WORK
        }
        // On Android 13–14 (prior to Private Space), secondary profiles returned by LauncherApps are managed Work profiles.
        return ProfileKind.WORK
    }

    private fun toEntry(
        info: LauncherActivityInfo,
        userSerial: Long,
        user: UserHandle,
        kind: ProfileKind
    ): AppEntry {
        val label = info.label.toString().trim()
        val norm = label.lowercase()
        val initials = buildString {
            var takeNext = true
            for (ch in norm) {
                if (ch.isLetterOrDigit()) {
                    if (takeNext) {
                        append(ch)
                        takeNext = false
                    }
                } else {
                    takeNext = true
                }
            }
        }
        val pkgTokens = info.componentName.packageName
            .lowercase()
            .split('.')
            .filter { it.length >= 2 && it !in IGNORED_PKG_TOKENS }

        val paused = (info.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_SUSPENDED) != 0
        val pkgLower = info.componentName.packageName.lowercase()
        val isAudio = info.applicationInfo.category == android.content.pm.ApplicationInfo.CATEGORY_AUDIO ||
            pkgLower in KNOWN_AUDIO_PACKAGES

        return AppEntry(
            key = AppKey(info.componentName.packageName, info.componentName.className, userSerial),
            label = label,
            normalizedLabel = norm,
            initials = initials,
            packageTokens = pkgTokens,
            componentName = info.componentName,
            user = user,
            profile = kind,
            isPaused = paused,
            isAudioApp = isAudio
        )
    }

    private companion object {
        const val PACKAGE_CHANGE_DEBOUNCE_MS = 300L
        val IGNORED_PKG_TOKENS = setOf("com", "org", "net", "android", "app", "apps")
        val KNOWN_AUDIO_PACKAGES = setOf(
            "com.google.android.apps.youtube.music",
            "com.spotify.music",
            "com.apple.android.music",
            "com.amazon.mp3",
            "com.pandora.android",
            "com.aspiro.tidal",
            "com.soundcloud.android",
            "com.google.android.apps.podcasts",
            "au.com.shiftyjelly.pocketcasts"
        )
    }
}
