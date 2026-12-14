package com.orbit.launcher.search

import android.app.SearchManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.speech.RecognizerIntent
import android.widget.Toast

/**
 * Integrates Pixel's Google App (Search, Voice Search, Google Lens) via Android Intents
 * while keeping Orbit strictly free of any INTERNET permission.
 */
object GoogleSearchHelper {

    private const val GOOGLE_APP_PACKAGE = "com.google.android.googlequicksearchbox"

    fun searchQuery(context: Context, query: String): Boolean {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return openGoogleSearchBox(context)

        val googleIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
            setPackage(GOOGLE_APP_PACKAGE)
            putExtra(SearchManager.QUERY, trimmed)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, googleIntent)) return true

        val browserIntent = Intent(
            Intent.ACTION_VIEW,
            Uri.parse("https://www.google.com/search?q=${Uri.encode(trimmed)}")
        ).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return tryStart(context, browserIntent)
    }

    fun openGoogleSearchBox(context: Context): Boolean {
        val globalSearch = Intent(SearchManager.INTENT_ACTION_GLOBAL_SEARCH).apply {
            setPackage(GOOGLE_APP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, globalSearch)) return true

        val webSearch = Intent(Intent.ACTION_WEB_SEARCH).apply {
            setPackage(GOOGLE_APP_PACKAGE)
            putExtra(SearchManager.QUERY, "")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, webSearch)) return true

        val fallbackApp = context.packageManager.getLaunchIntentForPackage(GOOGLE_APP_PACKAGE)
        if (fallbackApp != null) {
            fallbackApp.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (tryStart(context, fallbackApp)) return true
        }

        val browser = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return tryStart(context, browser)
    }

    fun openVoiceSearch(context: Context): Boolean {
        val voice = Intent(RecognizerIntent.ACTION_WEB_SEARCH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_WEB_SEARCH)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, voice)) return true
        Toast.makeText(context, "Voice search unavailable", Toast.LENGTH_SHORT).show()
        return false
    }

    fun openGoogleLens(context: Context): Boolean {
        val lens = Intent(Intent.ACTION_VIEW, Uri.parse("googleapp://lens")).apply {
            setPackage(GOOGLE_APP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, lens)) return true

        val webLens = Intent(Intent.ACTION_VIEW, Uri.parse("https://lens.google.com")).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, webLens)) return true
        Toast.makeText(context, "Google Lens unavailable", Toast.LENGTH_SHORT).show()
        return false
    }

    fun openSongSearch(context: Context): Boolean {
        val googleMusic = Intent("com.google.android.googlequicksearchbox.MUSIC_SEARCH").apply {
            setPackage(GOOGLE_APP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, googleMusic)) return true

        val genericMusic = Intent("android.intent.action.MUSIC_SEARCH").apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, genericMusic)) return true

        return openVoiceSearch(context)
    }

    fun openTranslate(context: Context): Boolean {
        val translateLaunch = context.packageManager
            .getLaunchIntentForPackage("com.google.android.apps.translate")
            ?.apply { addFlags(Intent.FLAG_ACTIVITY_NEW_TASK) }
        if (translateLaunch != null && tryStart(context, translateLaunch)) return true

        val lensTranslate = Intent(Intent.ACTION_VIEW, Uri.parse("googleapp://lens")).apply {
            setPackage(GOOGLE_APP_PACKAGE)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (tryStart(context, lensTranslate)) return true

        Toast.makeText(context, "Google Translate not installed", Toast.LENGTH_SHORT).show()
        return false
    }

    private fun tryStart(context: Context, intent: Intent): Boolean =
        runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
}
