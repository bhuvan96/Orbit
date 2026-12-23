package com.orbit.launcher.search

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.LauncherApps
import android.content.pm.PackageManager
import android.content.pm.ShortcutInfo
import android.net.Uri
import android.os.Build
import android.os.Process
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.widget.Toast

/**
 * Pure JVM-testable candidate descriptor & priority selector for Google Search, Voice, Lens,
 * Song Search, and Translate smart intent chains.
 */
enum class SearchLaunchStep {
    STANDALONE_LENS_APP,
    GOOGLE_LAUNCHER_SHORTCUT,
    GOOGLE_LAUNCHER_LENS_ACTIVITY,
    WEB_LENS_FALLBACK,
    CAMERA_FALLBACK,

    GEMINI_STANDALONE_APP,
    GOOGLE_LAUNCHER_GEMINI_ACTIVITY,
    GOOGLE_LAUNCHER_GEMINI_SHORTCUT,
    SYSTEM_ASSIST_FALLBACK,
    WEB_GEMINI_FALLBACK,

    GOOGLE_VOICE_ACTIVITY,
    GOOGLE_VOICE_WEB_SEARCH,
    SYSTEM_VOICE_COMMAND,
    SPEECH_RECOGNIZER_TO_PALETTE,
    GENERIC_VOICE_WEB_SEARCH,
    ORBIT_PALETTE_FALLBACK
}

object SearchIntentChainPlanner {
    val LENS_CHAIN: List<SearchLaunchStep> = listOf(
        SearchLaunchStep.STANDALONE_LENS_APP,
        SearchLaunchStep.GOOGLE_LAUNCHER_SHORTCUT,
        SearchLaunchStep.GOOGLE_LAUNCHER_LENS_ACTIVITY,
        SearchLaunchStep.WEB_LENS_FALLBACK,
        SearchLaunchStep.CAMERA_FALLBACK
    )

    val GEMINI_CHAIN: List<SearchLaunchStep> = listOf(
        SearchLaunchStep.GEMINI_STANDALONE_APP,
        SearchLaunchStep.GOOGLE_LAUNCHER_GEMINI_ACTIVITY,
        SearchLaunchStep.GOOGLE_LAUNCHER_GEMINI_SHORTCUT,
        SearchLaunchStep.SYSTEM_ASSIST_FALLBACK,
        SearchLaunchStep.WEB_GEMINI_FALLBACK
    )

    val VOICE_CHAIN: List<SearchLaunchStep> = listOf(
        SearchLaunchStep.GOOGLE_VOICE_ACTIVITY,
        SearchLaunchStep.GOOGLE_VOICE_WEB_SEARCH,
        SearchLaunchStep.SYSTEM_VOICE_COMMAND,
        SearchLaunchStep.SPEECH_RECOGNIZER_TO_PALETTE,
        SearchLaunchStep.GENERIC_VOICE_WEB_SEARCH,
        SearchLaunchStep.ORBIT_PALETTE_FALLBACK
    )

    fun selectFirstAvailable(
        chain: List<SearchLaunchStep>,
        isAvailable: (SearchLaunchStep) -> Boolean
    ): SearchLaunchStep? = chain.firstOrNull(isAvailable)
}

/**
 * Integrates Google Search, Voice Search, Google Lens, Song Search, and Translate via
 * verified Android Intent chains with reliable fallbacks while keeping Orbit strictly
 * free of any INTERNET permission.
 */
object GoogleSearchHelper {

    internal const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"
    internal const val GOOGLE_LENS_PACKAGE = "com.google.ar.lens"
    internal const val GEMINI_APP_PACKAGE = "com.google.android.apps.bard"
    internal const val GOOGLE_TRANSLATE_PACKAGE = "com.google.android.apps.translate"

    private const val VOICE_SEARCH_ACTIVITY =
        "com.google.android.googlequicksearchbox.VoiceSearchActivity"

    private val LENS_EXCLUDE_TOKENS = listOf(
        "translate",
        "song",
        "music",
        "voice",
        "weather",
        "finance",
        "news",
        "incognito",
        "assistant",
        "gemini"
    )

    /**
     * Pure JVM-testable matcher for identifying a genuine Google Lens shortcut or public
     * launcher activity exposed by the Google App without matching unrelated shortcuts.
     */
    fun isLensShortcutCandidate(
        id: String?,
        shortLabel: CharSequence?,
        longLabel: CharSequence?
    ): Boolean {
        val idNorm = id?.trim()?.lowercase().orEmpty()
        val shortNorm = shortLabel?.toString()?.trim()?.lowercase().orEmpty()
        val longNorm = longLabel?.toString()?.trim()?.lowercase().orEmpty()
        val combined = "$idNorm $shortNorm $longNorm"
        if (combined.isBlank()) return false
        if (LENS_EXCLUDE_TOKENS.any { token -> combined.contains(token) }) return false
        return idNorm.contains("lens") ||
            shortNorm.contains("lens") ||
            longNorm.contains("lens") ||
            shortNorm.contains("visual search") ||
            longNorm.contains("visual search")
    }

    /**
     * Pure JVM-testable matcher for identifying a Gemini launcher activity or shortcut.
     */
    fun isGeminiCandidate(
        id: String?,
        shortLabel: CharSequence?,
        longLabel: CharSequence?
    ): Boolean {
        val idNorm = id?.trim()?.lowercase().orEmpty()
        val shortNorm = shortLabel?.toString()?.trim()?.lowercase().orEmpty()
        val longNorm = longLabel?.toString()?.trim()?.lowercase().orEmpty()
        val combined = "$idNorm $shortNorm $longNorm"
        if (combined.isBlank()) return false
        return idNorm.contains("gemini") ||
            idNorm.contains("bard") ||
            shortNorm.contains("gemini") ||
            longNorm.contains("gemini")
    }

    fun searchQuery(context: Context, query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return openGoogleSearchBox(context)

        val googleIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            setPackage(GOOGLE_APP_PACKAGE)
            putExtra(SearchManager.QUERY, trimmed)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartVerified(context, googleIntent)) return true

        val browserIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=${Uri.encode(trimmed)}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return tryStartVerified(context, browserIntent)
    }

    fun openGoogleSearchBox(context: Context): Boolean {
        val globalSearch = Intent(SearchManager.INTENT_ACTION_GLOBAL_SEARCH).apply {
            setPackage(GOOGLE_APP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartVerified(context, globalSearch)) return true

        val webSearch = Intent(Intent.ACTION_WEB_SEARCH).apply {
            setPackage(GOOGLE_APP_PACKAGE)
            putExtra(SearchManager.QUERY, "")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartVerified(context, webSearch)) return true

        val fallbackApp = safeLaunchIntentForPackage(context, GOOGLE_APP_PACKAGE)
        if (fallbackApp != null) {
            fallbackApp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (tryStartVerified(context, fallbackApp)) return true
        }

        val browser = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return tryStartVerified(context, browser)
    }

    /**
     * Runs Orbit's verified Voice Search chain:
     * 1. Google App VoiceSearchActivity (direct exported activity)
     * 2. Google App RecognizerIntent.ACTION_WEB_SEARCH
     * 3. System ACTION_VOICE_COMMAND (Gemini / Assistant / OEM voice)
     * 4. In-app Speech Recognizer -> Orbit Command Palette (when [onLaunchSpeechRecognizer] is wired)
     * 5. Generic ACTION_WEB_SEARCH speech handler
     * 6. Guaranteed fallback ([onFallbackOpenPalette]) so tapping Mic never dead-ends.
     */
    fun openVoiceSearch(
        context: Context,
        onLaunchSpeechRecognizer: (() -> Boolean)? = null,
        onFallbackOpenPalette: (() -> Unit)? = null
    ): Boolean {
        for (step in SearchIntentChainPlanner.VOICE_CHAIN) {
            val handled = when (step) {
                SearchLaunchStep.GOOGLE_VOICE_ACTIVITY -> {
                    val intent = Intent(RecognizerIntent.ACTION_WEB_SEARCH).apply {
                        component = ComponentName(GOOGLE_APP_PACKAGE, VOICE_SEARCH_ACTIVITY)
                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH
                        )
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    tryStartVerified(context, intent)
                }

                SearchLaunchStep.GOOGLE_VOICE_WEB_SEARCH -> {
                    val intent = Intent(RecognizerIntent.ACTION_WEB_SEARCH).apply {
                        setPackage(GOOGLE_APP_PACKAGE)
                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH
                        )
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    tryStartVerified(context, intent)
                }

                SearchLaunchStep.SYSTEM_VOICE_COMMAND -> {
                    val intent = Intent(Intent.ACTION_VOICE_COMMAND).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    tryStartVerified(context, intent)
                }

                SearchLaunchStep.SPEECH_RECOGNIZER_TO_PALETTE -> {
                    onLaunchSpeechRecognizer?.invoke() == true
                }

                SearchLaunchStep.GENERIC_VOICE_WEB_SEARCH -> {
                    val intent = Intent(RecognizerIntent.ACTION_WEB_SEARCH).apply {
                        putExtra(
                            RecognizerIntent.EXTRA_LANGUAGE_MODEL,
                            RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH
                        )
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    tryStartVerified(context, intent)
                }

                SearchLaunchStep.ORBIT_PALETTE_FALLBACK -> {
                    if (onFallbackOpenPalette != null) {
                        onFallbackOpenPalette.invoke()
                        true
                    } else {
                        false
                    }
                }

                else -> false
            }
            if (handled) return true
        }
        Toast.makeText(context, "Voice search unavailable", Toast.LENGTH_SHORT).show()
        return false
    }

    /**
     * Builds an [Intent] for Android's speech recognizer to feed spoken queries straight into
     * Orbit's Command Palette when standalone voice search is unavailable.
     */
    fun createSpeechRecognizerIntent(prompt: String = "Speak to search Orbit"): Intent =
        Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_PROMPT, prompt)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 1)
        }

    /**
     * Runs Orbit's verified Google Lens chain while avoiding Google App's caller-signature-gated
     * `google://lens` / `LensActivity` trampolines (which flash open and immediately self-close
     * when launched from third-party launchers on Android 14–16):
     * 1. Standalone Google Lens app (`com.google.ar.lens`)
     * 2. Official LauncherApps shortcut published by Google App (when Orbit is default Home)
     * 3. Public Google App launcher activity matching Lens via `LauncherApps`
     * 4. Browser-targeted Google Lens web (`https://lens.google.com`) bypassing Google App links
     * 5. Camera app fallback so tapping Lens always opens a working visual tool.
     */
    fun openGoogleLens(context: Context): Boolean = runCatching {
        for (step in SearchIntentChainPlanner.LENS_CHAIN) {
            val handled = when (step) {
                SearchLaunchStep.STANDALONE_LENS_APP -> {
                    val launch = safeLaunchIntentForPackage(context, GOOGLE_LENS_PACKAGE)
                        ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    launch != null && tryStartVerified(context, launch)
                }

                SearchLaunchStep.GOOGLE_LAUNCHER_SHORTCUT -> {
                    tryStartGoogleLensShortcut(context)
                }

                SearchLaunchStep.GOOGLE_LAUNCHER_LENS_ACTIVITY -> {
                    tryStartGoogleLensLauncherActivity(context)
                }

                SearchLaunchStep.WEB_LENS_FALLBACK -> {
                    tryStartBrowserUrl(context, "https://lens.google.com")
                }

                SearchLaunchStep.CAMERA_FALLBACK -> {
                    val camera = Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    tryStartVerified(context, camera)
                }

                else -> false
            }
            if (handled) return@runCatching true
        }
        runCatching {
            Toast.makeText(context, "Google Lens unavailable", Toast.LENGTH_SHORT).show()
        }
        false
    }.getOrDefault(false)

    /**
     * Opens the Google Gemini app via a verified fallback chain:
     * 1. Standalone Google Gemini app (`com.google.android.apps.bard`)
     * 2. Public Gemini launcher activity exposed by Google App (`LauncherApps`)
     * 3. Official Gemini shortcut exposed by Google App (`LauncherApps`)
     * 4. System digital assistant (`Intent.ACTION_ASSIST`)
     * 5. Browser-targeted `https://gemini.google.com`
     */
    /**
     * Returns true when standalone Gemini (`com.google.android.apps.bard`) or a public
     * Gemini launcher entry inside the Google App is installed on this device.
     */
    fun hasGeminiInstalled(context: Context): Boolean {
        if (safeLaunchIntentForPackage(context, GEMINI_APP_PACKAGE) != null) return true
        return runCatching {
            val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return@runCatching false
            launcherApps.getActivityList(GOOGLE_APP_PACKAGE, Process.myUserHandle()).any { info ->
                isGeminiCandidate(info.componentName.className, info.label, info.name)
            }
        }.getOrDefault(false)
    }

    fun openGemini(context: Context): Boolean = runCatching {
        for (step in SearchIntentChainPlanner.GEMINI_CHAIN) {
            val handled = when (step) {
                SearchLaunchStep.GEMINI_STANDALONE_APP -> {
                    val launch = safeLaunchIntentForPackage(context, GEMINI_APP_PACKAGE)
                        ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    launch != null && tryStartVerified(context, launch)
                }

                SearchLaunchStep.GOOGLE_LAUNCHER_GEMINI_ACTIVITY -> {
                    tryStartGoogleLauncherActivity(context, ::isGeminiCandidate)
                }

                SearchLaunchStep.GOOGLE_LAUNCHER_GEMINI_SHORTCUT -> {
                    tryStartGoogleShortcut(context, ::isGeminiCandidate)
                }

                SearchLaunchStep.SYSTEM_ASSIST_FALLBACK -> {
                    val googleAssist = Intent(Intent.ACTION_ASSIST).apply {
                        setPackage(GOOGLE_APP_PACKAGE)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (tryStartVerified(context, googleAssist)) {
                        true
                    } else {
                        val assist = Intent(Intent.ACTION_ASSIST).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        tryStartVerified(context, assist)
                    }
                }

                SearchLaunchStep.WEB_GEMINI_FALLBACK -> {
                    tryStartBrowserUrl(context, "https://gemini.google.com")
                }

                else -> false
            }
            if (handled) return@runCatching true
        }
        runCatching {
            Toast.makeText(context, "Gemini app not installed", Toast.LENGTH_SHORT).show()
        }
        false
    }.getOrDefault(false)

    private fun tryStartGoogleLensShortcut(context: Context): Boolean =
        tryStartGoogleShortcut(context, ::isLensShortcutCandidate)

    private fun tryStartGoogleLensLauncherActivity(context: Context): Boolean =
        tryStartGoogleLauncherActivity(context, ::isLensShortcutCandidate)

    private fun tryStartGoogleShortcut(
        context: Context,
        matcher: (id: String?, shortLabel: CharSequence?, longLabel: CharSequence?) -> Boolean
    ): Boolean = runCatching {
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return false
        if (!launcherApps.hasShortcutHostPermission()) return false
        val query = LauncherApps.ShortcutQuery().apply {
            setPackage(GOOGLE_APP_PACKAGE)
            setQueryFlags(
                LauncherApps.ShortcutQuery.FLAG_MATCH_MANIFEST or
                    LauncherApps.ShortcutQuery.FLAG_MATCH_DYNAMIC
            )
        }
        val shortcuts: List<ShortcutInfo> =
            launcherApps.getShortcuts(query, Process.myUserHandle()).orEmpty()
        val match = shortcuts.firstOrNull { sc ->
            sc.isEnabled && matcher(sc.id, sc.shortLabel, sc.longLabel)
        } ?: return false
        launcherApps.startShortcut(match, null, null)
        true
    }.getOrDefault(false)

    private fun tryStartGoogleLauncherActivity(
        context: Context,
        matcher: (id: String?, shortLabel: CharSequence?, longLabel: CharSequence?) -> Boolean
    ): Boolean = runCatching {
        val launcherApps = context.getSystemService(LauncherApps::class.java) ?: return false
        val activities = launcherApps.getActivityList(GOOGLE_APP_PACKAGE, Process.myUserHandle())
        val match = activities.firstOrNull { info ->
            matcher(info.componentName.className, info.label, info.name)
        } ?: return false
        launcherApps.startMainActivity(match.componentName, match.user, null, null)
        true
    }.getOrDefault(false)

    private fun tryStartBrowserUrl(context: Context, url: String): Boolean {
        val uri = Uri.parse(url)
        val browserPkg = resolveDefaultBrowserPackage(context)
        if (!browserPkg.isNullOrBlank()) {
            val targeted = Intent(Intent.ACTION_VIEW, uri).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                setPackage(browserPkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartVerified(context, targeted)) return true
        }
        val generic = Intent(Intent.ACTION_VIEW, uri).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return tryStartVerified(context, generic)
    }

    private fun resolveDefaultBrowserPackage(context: Context): String? = runCatching {
        val pm = context.packageManager
        val probe = Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val defaultResolved = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.resolveActivity(probe, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY)
        }
        val defaultPkg = defaultResolved?.activityInfo?.packageName
        if (!defaultPkg.isNullOrBlank() &&
            defaultPkg != "android" &&
            defaultPkg != GOOGLE_APP_PACKAGE &&
            defaultPkg != GOOGLE_LENS_PACKAGE
        ) {
            return@runCatching defaultPkg
        }
        val allBrowsers = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.queryIntentActivities(probe, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_ALL.toLong()))
        } else {
            @Suppress("DEPRECATION")
            pm.queryIntentActivities(probe, PackageManager.MATCH_ALL)
        }
        allBrowsers.firstOrNull { info ->
            val pkg = info.activityInfo?.packageName
            !pkg.isNullOrBlank() &&
                pkg != "android" &&
                pkg != GOOGLE_APP_PACKAGE &&
                pkg != GOOGLE_LENS_PACKAGE &&
                info.activityInfo.exported &&
                info.activityInfo.enabled
        }?.activityInfo?.packageName
    }.getOrNull()

    fun openSongSearch(context: Context): Boolean = runCatching {
        val googleMusic = Intent("com.google.android.googlequicksearchbox.MUSIC_SEARCH").apply {
            setPackage(GOOGLE_APP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartVerified(context, googleMusic)) return@runCatching true

        val genericMusic = Intent("android.intent.action.MUSIC_SEARCH").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartVerified(context, genericMusic)) return@runCatching true

        openVoiceSearch(context)
    }.getOrDefault(false)

    fun openTranslate(context: Context): Boolean = runCatching {
        val translateLaunch = safeLaunchIntentForPackage(context, GOOGLE_TRANSLATE_PACKAGE)
            ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        if (translateLaunch != null && tryStartVerified(context, translateLaunch)) return@runCatching true

        val webTranslate = Intent(Intent.ACTION_VIEW, Uri.parse("https://translate.google.com")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStartVerified(context, webTranslate)) return@runCatching true

        val lensLaunch = safeLaunchIntentForPackage(context, GOOGLE_LENS_PACKAGE)
            ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        if (lensLaunch != null && tryStartVerified(context, lensLaunch)) return@runCatching true

        runCatching {
            Toast.makeText(context, "Google Translate not installed", Toast.LENGTH_SHORT).show()
        }
        false
    }.getOrDefault(false)

    private fun safeLaunchIntentForPackage(context: Context, packageName: String): Intent? =
        runCatching { context.packageManager.getLaunchIntentForPackage(packageName) }.getOrNull()

    fun canResolve(context: Context, intent: Intent): Boolean {
        val pm = runCatching { context.packageManager }.getOrNull() ?: return false
        val isExplicitComponent = intent.component != null
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()))
                    ?: if (isExplicitComponent) pm.resolveActivity(intent, PackageManager.ResolveInfoFlags.of(0L)) else null
            } else {
                @Suppress("DEPRECATION")
                pm.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY)
                    ?: if (isExplicitComponent) pm.resolveActivity(intent, 0) else null
            }
        }.getOrNull() ?: return false
        val info = resolved.activityInfo ?: return false
        if (!info.exported || !info.enabled) return false
        if (info.applicationInfo?.enabled == false) return false
        val state = runCatching {
            pm.getComponentEnabledSetting(ComponentName(info.packageName, info.name))
        }.getOrDefault(PackageManager.COMPONENT_ENABLED_STATE_DEFAULT)
        if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
            state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
        ) {
            return false
        }
        val reqPerm = info.permission
        if (!reqPerm.isNullOrEmpty() &&
            runCatching { context.checkSelfPermission(reqPerm) }.getOrDefault(PackageManager.PERMISSION_DENIED) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        return true
    }

    private fun tryStartVerified(context: Context, intent: Intent): Boolean {
        if (!canResolve(context, intent)) return false
        return tryStart(context, intent)
    }

    private fun tryStart(context: Context, intent: Intent): Boolean =
        runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
}
