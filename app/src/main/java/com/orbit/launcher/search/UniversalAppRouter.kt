package com.orbit.launcher.search

import android.app.SearchManager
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
}

data class InstalledWeatherApp(
    val packageName: String,
    val label: String
)

/**
 * Universal, OEM-agnostic intent router for Weather, Search, Assistant, Visual Search,
 * and dynamic system-utility discovery (Dialer, Camera, Clock, Calculator, Default IME).
 */
object UniversalAppRouter {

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
     * Launches the device's default digital assistant (Gemini, Bixby, Alexa, Perplexity, etc.)
     * using Android's standard ACTION_ASSIST first, then falling back cleanly.
     */
    fun openDefaultAssistant(context: Context): Boolean {
        val assist = Intent(Intent.ACTION_ASSIST).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (assist.resolveActivity(context.packageManager) != null &&
            runCatching { context.startActivity(assist) }.isSuccess
        ) {
            return true
        }
        return GoogleSearchHelper.openGemini(context)
    }

    /**
     * Executes a Dock quick-action button universally across Pixel and non-Pixel phones.
     */
    fun executeDockAction(
        context: Context,
        action: DockSearchAction,
        onToggleFlashlight: () -> Unit,
        onQuickNote: () -> Unit,
        onFallbackPalette: () -> Unit
    ) {
        when (action) {
            DockSearchAction.LENS -> GoogleSearchHelper.openGoogleLens(context)
            DockSearchAction.ASSISTANT -> openDefaultAssistant(context)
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
