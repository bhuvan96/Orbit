package com.orbit.launcher.search

import android.app.SearchManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.speech.RecognizerIntent
import android.widget.Toast

/**
 * Pure JVM-testable candidate descriptor & priority selector for Google Search, Voice, Lens,
 * Song Search, and Translate smart intent chains.
 */
enum class SearchLaunchStep {
    STANDALONE_LENS_APP,
    GOOGLE_EXPORTED_LENS_ACTIVITY,
    GOOGLE_LEGACY_LENS_ACTIVITY,
    GOOGLE_LENS_URI,
    WEB_LENS_FALLBACK,
    CAMERA_FALLBACK,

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
        SearchLaunchStep.GOOGLE_LENS_URI,
        SearchLaunchStep.GOOGLE_EXPORTED_LENS_ACTIVITY,
        SearchLaunchStep.GOOGLE_LEGACY_LENS_ACTIVITY,
        SearchLaunchStep.WEB_LENS_FALLBACK,
        SearchLaunchStep.CAMERA_FALLBACK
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
    internal const val GOOGLE_TRANSLATE_PACKAGE = "com.google.android.apps.translate"

    private const val LENS_MAIN_ACTIVITY =
        "com.google.android.apps.search.lens.LensActivity"
    private const val LENS_EXPORTED_ACTIVITY =
        "com.google.android.apps.search.lens.LensExportedActivity"
    private const val LENS_LEGACY_ACTIVITY =
        "com.google.vr.apps.ornament.app.lens.LensLauncherActivity"
    private const val VOICE_SEARCH_ACTIVITY =
        "com.google.android.googlequicksearchbox.VoiceSearchActivity"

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
     * Runs Orbit's verified Google Lens chain (compliant with Android 15+ Safer Intents):
     * 1. Standalone Google Lens package (`com.google.ar.lens`)
     * 2. Official `google://lens` URI intent (Google App first, then package-agnostic)
     * 3. Google App `LensActivity` / `LensExportedActivity` with `ACTION_VIEW` + `google://lens`
     * 4. Google App legacy `LensLauncherActivity`
     * 5. Browser fallback (`https://lens.google.com`)
     * 6. Camera app fallback so the Lens tap always responds meaningfully without crashing.
     */
    fun openGoogleLens(context: Context): Boolean = runCatching {
        val lensUri = Uri.parse("google://lens")
        for (step in SearchIntentChainPlanner.LENS_CHAIN) {
            val handled = when (step) {
                SearchLaunchStep.STANDALONE_LENS_APP -> {
                    val launch = safeLaunchIntentForPackage(context, GOOGLE_LENS_PACKAGE)
                        ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
                    launch != null && tryStartVerified(context, launch)
                }

                SearchLaunchStep.GOOGLE_LENS_URI -> {
                    val scoped = Intent(Intent.ACTION_VIEW, lensUri).apply {
                        setPackage(GOOGLE_APP_PACKAGE)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (tryStartVerified(context, scoped)) {
                        true
                    } else {
                        val generic = Intent(Intent.ACTION_VIEW, lensUri).apply {
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        tryStartVerified(context, generic)
                    }
                }

                SearchLaunchStep.GOOGLE_EXPORTED_LENS_ACTIVITY -> {
                    val primary = Intent(Intent.ACTION_VIEW, lensUri).apply {
                        component = ComponentName(GOOGLE_APP_PACKAGE, LENS_MAIN_ACTIVITY)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (tryStartVerified(context, primary)) {
                        true
                    } else {
                        val exported = Intent(Intent.ACTION_VIEW, lensUri).apply {
                            component = ComponentName(GOOGLE_APP_PACKAGE, LENS_EXPORTED_ACTIVITY)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        tryStartVerified(context, exported)
                    }
                }

                SearchLaunchStep.GOOGLE_LEGACY_LENS_ACTIVITY -> {
                    val intent = Intent(Intent.ACTION_VIEW, lensUri).apply {
                        component = ComponentName(GOOGLE_APP_PACKAGE, LENS_LEGACY_ACTIVITY)
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    tryStartVerified(context, intent)
                }

                SearchLaunchStep.WEB_LENS_FALLBACK -> {
                    val webLens = Intent(Intent.ACTION_VIEW, Uri.parse("https://lens.google.com")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    tryStartVerified(context, webLens)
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
