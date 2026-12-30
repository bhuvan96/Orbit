package com.orbit.launcher.search

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.Settings
import android.telecom.TelecomManager
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.DockSearchProvider

/**
 * Pure-Kotlin candidate planning for device-neutral Weather and Search routing so
 * routing priority can be verified in JVM unit tests without an Android device.
 */
object UniversalRoutePlanner {

    /** Known OEM & popular weather app packages in priority order after user override and CATEGORY_APP_WEATHER. */
    val KNOWN_WEATHER_PACKAGES: List<String> = listOf(
        "com.sec.android.daemonapp",          // Samsung Weather
        "com.miui.weather2",                  // Xiaomi / HyperOS Weather
        "net.oneplus.weather",                // OnePlus Weather
        "com.coloros.weather2",               // Oppo / ColorOS / Realme Weather
        "com.nothing.weather",                // Nothing Weather
        "com.motorola.timeweatherwidget",     // Motorola Weather
        "com.google.android.apps.weather",    // Google / Pixel Weather
        "org.breezyweather",                  // Breezy Weather
        "com.weather.Weather",                // The Weather Channel
        "com.accuweather.android",            // AccuWeather
        "com.samruston.weather"               // Today Weather
    )

    fun buildWeatherPackageChain(preferredPackage: String?): List<String> {
        val preferred = preferredPackage?.trim().orEmpty()
        val ordered = LinkedHashSet<String>()
        if (preferred.isNotEmpty()) ordered += preferred
        ordered.addAll(KNOWN_WEATHER_PACKAGES)
        return ordered.toList()
    }

    fun buildWebSearchUrl(provider: DockSearchProvider, query: String): String {
        val encoded = Uri.encode(query.trim())
        return when (provider) {
            DockSearchProvider.DUCKDUCKGO ->
                if (encoded.isEmpty()) "https://duckduckgo.com/" else "https://duckduckgo.com/?q=$encoded"
            DockSearchProvider.BRAVE ->
                if (encoded.isEmpty()) "https://search.brave.com/" else "https://search.brave.com/search?q=$encoded"
            DockSearchProvider.STARTPAGE ->
                if (encoded.isEmpty()) "https://www.startpage.com/" else "https://www.startpage.com/do/dsearch?query=$encoded"
            DockSearchProvider.GOOGLE,
            DockSearchProvider.ORBIT_PALETTE,
            DockSearchProvider.SYSTEM_DEFAULT ->
                if (encoded.isEmpty()) "https://www.google.com/" else "https://www.google.com/search?q=$encoded"
        }
    }

    /**
     * Pure-Kotlin URL builder for JVM unit tests (does not depend on android.net.Uri).
     */
    fun buildWebSearchUrlPure(provider: DockSearchProvider, encodedQuery: String): String {
        val q = encodedQuery.trim()
        return when (provider) {
            DockSearchProvider.DUCKDUCKGO ->
                if (q.isEmpty()) "https://duckduckgo.com/" else "https://duckduckgo.com/?q=$q"
            DockSearchProvider.BRAVE ->
                if (q.isEmpty()) "https://search.brave.com/" else "https://search.brave.com/search?q=$q"
            DockSearchProvider.STARTPAGE ->
                if (q.isEmpty()) "https://www.startpage.com/" else "https://www.startpage.com/do/dsearch?query=$q"
            DockSearchProvider.GOOGLE,
            DockSearchProvider.ORBIT_PALETTE,
            DockSearchProvider.SYSTEM_DEFAULT ->
                if (q.isEmpty()) "https://www.google.com/" else "https://www.google.com/search?q=$q"
        }
    }

    /**
     * Pure-Kotlin assistant list normalization:
     * - Replaces generic `com.google.android.googlequicksearchbox` ("Google") with **Gemini**
     *   so users see "Gemini" alongside other installed assistants (Muse, Claude, ChatGPT, Bixby, etc.).
     * - Deduplicates packages and skips Orbit's own package or system resolver stubs.
     * - Places Gemini first when present, keeping remaining assistants in alphabetical order.
     */
    fun normalizeAssistantCandidates(
        rawAssistants: List<InstalledAssistantApp>,
        hasStandaloneGemini: Boolean,
        orbitPackage: String = ""
    ): List<InstalledAssistantApp> {
        val byId = LinkedHashMap<String, InstalledAssistantApp>()
        var hasGemini = hasStandaloneGemini

        for (raw in rawAssistants) {
            val pkg = raw.packageName.trim()
            if (pkg.isEmpty() || pkg == "android" || pkg == orbitPackage) continue
            if (pkg == GoogleSearchHelper.GOOGLE_APP_PACKAGE || pkg == GoogleSearchHelper.GEMINI_APP_PACKAGE) {
                hasGemini = true
                continue
            }
            byId.putIfAbsent(
                pkg,
                raw.copy(
                    id = pkg,
                    label = raw.label.trim().ifEmpty {
                        pkg.substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
                    },
                    isGemini = false
                )
            )
        }

        val others = byId.values.sortedBy { it.label.lowercase() }
        return if (hasGemini) {
            val geminiEntry = InstalledAssistantApp(
                id = GoogleSearchHelper.GEMINI_APP_PACKAGE,
                label = "Gemini",
                packageName = if (hasStandaloneGemini) {
                    GoogleSearchHelper.GEMINI_APP_PACKAGE
                } else {
                    GoogleSearchHelper.GOOGLE_APP_PACKAGE
                },
                activityName = null,
                isGemini = true
            )
            listOf(geminiEntry) + others
        } else {
            others
        }
    }

    /**
     * Resolves the launcher catalog entry corresponding to [assistant], preferring the
     * personal profile. For Gemini, checks standalone `com.google.android.apps.bard` first
     * and then a Gemini-specific launcher activity inside Google App — never generic Search.
     */
    fun resolveCatalogEntryForAssistant(
        apps: List<com.orbit.launcher.apps.AppEntry>,
        assistant: InstalledAssistantApp
    ): com.orbit.launcher.apps.AppEntry? {
        if (apps.isEmpty()) return null
        if (assistant.isGemini) {
            val standalone = apps.filter { it.key.packageName == GoogleSearchHelper.GEMINI_APP_PACKAGE }
            if (standalone.isNotEmpty()) {
                return standalone.firstOrNull { it.profile == com.orbit.launcher.apps.ProfileKind.PERSONAL }
                    ?: standalone.first()
            }
            val hostedGemini = apps.filter {
                it.key.packageName == GoogleSearchHelper.GOOGLE_APP_PACKAGE &&
                    GoogleSearchHelper.isGeminiCandidate(it.key.className, it.label, it.key.className)
            }
            if (hostedGemini.isNotEmpty()) {
                return hostedGemini.firstOrNull { it.profile == com.orbit.launcher.apps.ProfileKind.PERSONAL }
                    ?: hostedGemini.first()
            }
            return null
        }
        val matches = apps.filter { it.key.packageName == assistant.packageName }
        if (matches.isEmpty()) return null
        return matches.firstOrNull { it.profile == com.orbit.launcher.apps.ProfileKind.PERSONAL }
            ?: matches.first()
    }
}

data class InstalledWeatherApp(
    val packageName: String,
    val label: String
)

data class InstalledAssistantApp(
    val id: String,
    val label: String,
    val packageName: String,
    val activityName: String?,
    val isGemini: Boolean = false
)

/**
 * Universal, OEM-agnostic intent router for Weather, Search, Assistant, Visual Search,
 * and dynamic system-utility discovery (Dialer, Camera, Clock, Calculator, Default IME).
 */
object UniversalAppRouter {

    @Volatile
    private var cachedWeatherEntry: Pair<java.lang.ref.WeakReference<PackageManager>, List<InstalledWeatherApp>>? = null

    @Volatile
    private var cachedAssistantEntry: Pair<java.lang.ref.WeakReference<PackageManager>, List<InstalledAssistantApp>>? = null

    fun invalidateCache() {
        cachedWeatherEntry = null
        cachedAssistantEntry = null
    }

    /**
     * Opens the user's preferred Weather app, falling back cleanly across standard
     * CATEGORY_APP_WEATHER, OEM weather apps (Samsung, Xiaomi, OnePlus, Oppo, Nothing,
     * Motorola, Google), Google weather proxy, and web weather.
     */
    fun openWeather(context: Context, preferredPackage: String = ""): Boolean {
        val pm = context.packageManager
        val preferred = preferredPackage.trim()

        // 1. User-selected Weather app
        if (preferred.isNotEmpty()) {
            val launch = pm.getLaunchIntentForPackage(preferred)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launch != null && runCatching { context.startActivity(launch) }.isSuccess) {
                return true
            }
        }

        // 2. Standard Android CATEGORY_APP_WEATHER (works across OEMs and 3P weather apps)
        val categoryIntent = Intent(Intent.ACTION_MAIN).apply {
            addCategory(Intent.CATEGORY_APP_WEATHER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (categoryIntent.resolveActivity(pm) != null &&
            runCatching { context.startActivity(categoryIntent) }.isSuccess
        ) {
            return true
        }

        // 3. Known OEM & popular weather packages
        for (pkg in UniversalRoutePlanner.KNOWN_WEATHER_PACKAGES) {
            if (pkg == preferred) continue
            val launch = pm.getLaunchIntentForPackage(pkg)?.apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (launch != null && runCatching { context.startActivity(launch) }.isSuccess) {
                return true
            }
        }

        // 4. Google App weather proxy (legacy/Pixel fallback)
        val proxyIntent = Intent(Intent.ACTION_VIEW, Uri.parse("dynact://velour/weather/ProxyActivity")).apply {
            setPackage(GoogleSearchHelper.GOOGLE_APP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (proxyIntent.resolveActivity(pm) != null &&
            runCatching { context.startActivity(proxyIntent) }.isSuccess
        ) {
            return true
        }

        // 5. Web fallback in default browser
        val webIntent = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/search?q=weather")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching { context.startActivity(webIntent) }.isSuccess
    }

    /**
     * Lists installed weather apps discovered via CATEGORY_APP_WEATHER + known OEM/popular packages.
     */
    fun discoverWeatherApps(context: Context): List<InstalledWeatherApp> {
        val pm = context.packageManager
        val cached = cachedWeatherEntry
        if (cached != null && cached.first.get() === pm && cached.second.isNotEmpty()) {
            return cached.second
        }
        val found = LinkedHashMap<String, String>()

        val catIntent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_WEATHER)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(catIntent, PackageManager.ResolveInfoFlags.of(0))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(catIntent, 0)
            }
        }.getOrDefault(emptyList())

        for (ri in resolved) {
            val pkg = ri.activityInfo?.packageName ?: continue
            val label = runCatching { ri.loadLabel(pm).toString().trim() }.getOrNull().orEmpty()
            if (label.isNotEmpty()) found[pkg] = label
        }

        for (pkg in UniversalRoutePlanner.KNOWN_WEATHER_PACKAGES) {
            if (pkg in found) continue
            if (pm.getLaunchIntentForPackage(pkg) != null) {
                val appInfo = runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0))
                    } else {
                        @Suppress("DEPRECATION")
                        pm.getApplicationInfo(pkg, 0)
                    }
                }.getOrNull()
                val label = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString().trim() }.getOrNull() }
                    ?.takeIf { it.isNotEmpty() }
                    ?: pkg.substringAfterLast('.').replaceFirstChar { it.uppercaseChar() }
                found[pkg] = label
            }
        }

        return found.entries
            .map { InstalledWeatherApp(it.key, it.value) }
            .sortedBy { it.label.lowercase() }
            .also { result ->
                if (result.isNotEmpty()) {
                    cachedWeatherEntry = java.lang.ref.WeakReference(pm) to result
                }
            }
    }

    /**
     * Routes a Dock search bar tap according to the user's [DockSearchProvider].
     * Returns true if handled externally, or false when the caller should open Orbit's Command Palette.
     */
    fun launchDockSearch(
        context: Context,
        provider: DockSearchProvider,
        onOpenOrbitPalette: () -> Unit
    ): Boolean {
        return when (provider) {
            DockSearchProvider.ORBIT_PALETTE -> {
                onOpenOrbitPalette()
                true
            }
            DockSearchProvider.GOOGLE -> {
                if (!GoogleSearchHelper.openGoogleSearchBox(context)) {
                    openWebSearch(context, DockSearchProvider.GOOGLE, "")
                } else {
                    true
                }
            }
            DockSearchProvider.DUCKDUCKGO,
            DockSearchProvider.BRAVE,
            DockSearchProvider.STARTPAGE -> openWebSearch(context, provider, "")
            DockSearchProvider.SYSTEM_DEFAULT -> {
                val assist = Intent(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                val webSearch = Intent(Intent.ACTION_WEB_SEARCH).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                when {
                    assist.resolveActivity(context.packageManager) != null &&
                        runCatching { context.startActivity(assist) }.isSuccess -> true
                    webSearch.resolveActivity(context.packageManager) != null &&
                        runCatching { context.startActivity(webSearch) }.isSuccess -> true
                    else -> {
                        onOpenOrbitPalette()
                        true
                    }
                }
            }
        }
    }

    fun openWebSearch(context: Context, provider: DockSearchProvider, query: String): Boolean {
        val trimmed = query.trim()
        if (provider == DockSearchProvider.GOOGLE && trimmed.isNotEmpty()) {
            return GoogleSearchHelper.searchQuery(context, trimmed)
        }
        if (provider == DockSearchProvider.SYSTEM_DEFAULT && trimmed.isNotEmpty()) {
            val webIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
                putExtra(SearchManager.QUERY, trimmed)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (webIntent.resolveActivity(context.packageManager) != null &&
                runCatching { context.startActivity(webIntent) }.isSuccess
            ) {
                return true
            }
        }
        val url = UniversalRoutePlanner.buildWebSearchUrl(provider, trimmed)
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        return runCatching { context.startActivity(view) }.isSuccess
    }

    /**
     * Discovers installed AI & digital assistants via `Intent.ACTION_ASSIST` + Gemini,
     * replacing generic "Google" (`com.google.android.googlequicksearchbox`) with **Gemini**.
     */
    fun discoverAssistantApps(context: Context): List<InstalledAssistantApp> {
        val pm = context.packageManager
        val cached = cachedAssistantEntry
        if (cached != null && cached.first.get() === pm && cached.second.isNotEmpty()) {
            return cached.second
        }
        val assistIntent = Intent(Intent.ACTION_ASSIST)
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.queryIntentActivities(assistIntent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pm.queryIntentActivities(assistIntent, PackageManager.MATCH_ALL)
            }
        }.getOrDefault(emptyList())

        val raw = ArrayList<InstalledAssistantApp>(resolved.size)
        for (ri in resolved) {
            val ai = ri.activityInfo ?: continue
            if (!ai.exported || !ai.enabled) continue
            val pkg = ai.packageName?.trim().orEmpty()
            if (pkg.isEmpty()) continue
            val appLabel = runCatching {
                ai.applicationInfo?.let { pm.getApplicationLabel(it).toString().trim() }
            }.getOrNull().orEmpty()
            val actLabel = runCatching { ri.loadLabel(pm).toString().trim() }.getOrNull().orEmpty()
            val label = appLabel.ifEmpty { actLabel }
            raw += InstalledAssistantApp(
                id = pkg,
                label = label,
                packageName = pkg,
                activityName = ai.name
            )
        }

        val hasStandaloneGemini = GoogleSearchHelper.hasGeminiInstalled(context)
        return UniversalRoutePlanner.normalizeAssistantCandidates(
            rawAssistants = raw,
            hasStandaloneGemini = hasStandaloneGemini,
            orbitPackage = context.packageName
        ).also { result ->
            if (result.isNotEmpty()) {
                cachedAssistantEntry = java.lang.ref.WeakReference(pm) to result
            }
        }
    }

    /**
     * Launches a specific [InstalledAssistantApp] directly without triggering Android's system chooser.
     */
    fun launchAssistantApp(context: Context, assistant: InstalledAssistantApp): Boolean {
        if (assistant.isGemini) {
            return GoogleSearchHelper.openGemini(context)
        }
        val actName = assistant.activityName
        if (!actName.isNullOrBlank()) {
            val explicit = Intent(Intent.ACTION_ASSIST).apply {
                component = ComponentName(assistant.packageName, actName)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (runCatching { context.startActivity(explicit) }.isSuccess) {
                return true
            }
        }
        val launch = runCatching {
            context.packageManager.getLaunchIntentForPackage(assistant.packageName)
        }.getOrNull()?.apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return launch != null && runCatching { context.startActivity(launch) }.isSuccess
    }

    /**
     * Launches the user's preferred assistant or shows Orbit's clean Assistant picker
     * (replacing generic "Google" with "Gemini") when multiple assistants are installed.
     */
    fun openDefaultAssistant(
        context: Context,
        preferredAssistantId: String = "",
        onShowPicker: ((List<InstalledAssistantApp>) -> Unit)? = null,
        onLaunched: ((InstalledAssistantApp) -> Unit)? = null
    ): Boolean {
        val preferred = preferredAssistantId.trim()
        if (preferred.isNotEmpty()) {
            val cachedMatch = cachedAssistantEntry
                ?.takeIf { it.first.get() === context.packageManager }
                ?.second
                ?.firstOrNull { it.id == preferred || it.packageName == preferred }
            if (cachedMatch != null && launchAssistantApp(context, cachedMatch)) {
                onLaunched?.invoke(cachedMatch)
                return true
            }
            if (preferred == GoogleSearchHelper.GEMINI_APP_PACKAGE || preferred == GoogleSearchHelper.GOOGLE_APP_PACKAGE) {
                if (GoogleSearchHelper.openGemini(context)) {
                    val geminiEntry = InstalledAssistantApp(
                        id = GoogleSearchHelper.GEMINI_APP_PACKAGE,
                        label = "Gemini",
                        packageName = preferred,
                        activityName = null,
                        isGemini = true
                    )
                    onLaunched?.invoke(geminiEntry)
                    return true
                }
            } else {
                val launch = runCatching {
                    context.packageManager.getLaunchIntentForPackage(preferred)
                }.getOrNull()?.apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (launch != null && runCatching { context.startActivity(launch) }.isSuccess) {
                    val label = runCatching {
                        val ai = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                            context.packageManager.getApplicationInfo(preferred, PackageManager.ApplicationInfoFlags.of(0))
                        } else {
                            @Suppress("DEPRECATION")
                            context.packageManager.getApplicationInfo(preferred, 0)
                        }
                        context.packageManager.getApplicationLabel(ai).toString().trim()
                    }.getOrNull().orEmpty().ifEmpty { preferred }
                    onLaunched?.invoke(InstalledAssistantApp(preferred, label, preferred, null, isGemini = false))
                    return true
                }
            }
        }

        val assistants = discoverAssistantApps(context)

        if (preferred.isNotEmpty()) {
            val match = assistants.firstOrNull { it.id == preferred || it.packageName == preferred }
            if (match != null && launchAssistantApp(context, match)) {
                onLaunched?.invoke(match)
                return true
            }
        }

        if (assistants.size == 1) {
            val sole = assistants.first()
            if (launchAssistantApp(context, sole)) {
                onLaunched?.invoke(sole)
                return true
            }
            return false
        }

        if (assistants.size > 1 && onShowPicker != null) {
            onShowPicker(assistants)
            return true
        }

        if (assistants.isNotEmpty()) {
            // Non-UI caller fallback: prefer system default if unambiguous, mapping Google -> Gemini
            val assist = Intent(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolvedPkg = runCatching {
                val ri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    context.packageManager.resolveActivity(
                        assist,
                        PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong())
                    )
                } else {
                    @Suppress("DEPRECATION")
                    context.packageManager.resolveActivity(assist, PackageManager.MATCH_DEFAULT_ONLY)
                }
                ri?.activityInfo?.packageName
            }.getOrNull()
            if (resolvedPkg == GoogleSearchHelper.GOOGLE_APP_PACKAGE || resolvedPkg == GoogleSearchHelper.GEMINI_APP_PACKAGE) {
                if (GoogleSearchHelper.openGemini(context)) {
                    val geminiApp = assistants.firstOrNull { it.isGemini } ?: geminiFallbackDescriptor()
                    onLaunched?.invoke(geminiApp)
                    return true
                }
                return false
            }
            val matchedDefault = resolvedPkg?.let { pkg -> assistants.firstOrNull { it.packageName == pkg } }
            if (matchedDefault != null && launchAssistantApp(context, matchedDefault)) {
                onLaunched?.invoke(matchedDefault)
                return true
            }
            val first = assistants.first()
            if (launchAssistantApp(context, first)) {
                onLaunched?.invoke(first)
                return true
            }
            return false
        }

        if (GoogleSearchHelper.openGemini(context)) {
            onLaunched?.invoke(geminiFallbackDescriptor())
            return true
        }
        return false
    }

    private fun geminiFallbackDescriptor(): InstalledAssistantApp = InstalledAssistantApp(
        id = GoogleSearchHelper.GEMINI_APP_PACKAGE,
        label = "Gemini",
        packageName = GoogleSearchHelper.GEMINI_APP_PACKAGE,
        activityName = null,
        isGemini = true
    )

    /**
     * Executes a Dock quick-action button universally across Pixel and non-Pixel phones.
     */
    fun executeDockAction(
        context: Context,
        action: DockSearchAction,
        onToggleFlashlight: () -> Unit,
        onQuickNote: () -> Unit,
        onFallbackPalette: () -> Unit,
        onOpenAssistant: (() -> Unit)? = null
    ) {
        when (action) {
            DockSearchAction.LENS -> GoogleSearchHelper.openGoogleLens(context)
            DockSearchAction.ASSISTANT -> {
                if (onOpenAssistant != null) {
                    onOpenAssistant()
                } else {
                    openDefaultAssistant(context)
                }
            }
            DockSearchAction.VOICE -> GoogleSearchHelper.openVoiceSearch(
                context = context,
                onFallbackOpenPalette = onFallbackPalette
            )
            DockSearchAction.SONG_SEARCH -> {
                val stdMusic = Intent("android.intent.action.MUSIC_SEARCH").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (stdMusic.resolveActivity(context.packageManager) == null ||
                    runCatching { context.startActivity(stdMusic) }.isFailure
                ) {
                    GoogleSearchHelper.openSongSearch(context)
                }
            }
            DockSearchAction.TRANSLATE -> GoogleSearchHelper.openTranslate(context)
            DockSearchAction.FLASHLIGHT -> onToggleFlashlight()
            DockSearchAction.QUICK_NOTE -> onQuickNote()
        }
    }

    /**
     * Dynamically resolves the device's active default Dialer, Camera, Clock, Calculator,
     * and Input Method packages so Compulsive Check Guard never flags OEM utilities.
     */
    fun resolveDefaultUtilityPackages(context: Context): Set<String> {
        val pkgs = LinkedHashSet<String>()
        val pm = context.packageManager

        // Default Dialer via TelecomManager
        runCatching {
            val telecom = context.getSystemService(TelecomManager::class.java)
            telecom?.defaultDialerPackage?.takeIf { it.isNotBlank() }?.let { pkgs += it }
        }

        // Default Camera, Dial, Alarms, Calculator, Contacts
        val probes = listOf(
            Intent(MediaStore.ACTION_IMAGE_CAPTURE),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            Intent(Intent.ACTION_DIAL),
            Intent("android.intent.action.SHOW_ALARMS"),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR),
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CONTACTS)
        )
        for (intent in probes) {
            runCatching {
                val ri = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
                } else {
                    @Suppress("DEPRECATION")
                    pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                }
                val pkg = ri?.activityInfo?.packageName
                if (!pkg.isNullOrBlank() && pkg != "android") {
                    pkgs += pkg
                }
            }
        }

        // Current default keyboard (IME)
        runCatching {
            val ime = Settings.Secure.getString(context.contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            val imePkg = ime?.substringBefore('/')?.trim()
            if (!imePkg.isNullOrBlank()) pkgs += imePkg
        }

        return pkgs
    }
}
