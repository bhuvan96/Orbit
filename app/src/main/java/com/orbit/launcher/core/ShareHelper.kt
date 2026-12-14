package com.orbit.launcher.core

import android.app.Activity
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Unified share-sheet & formatting helpers across Quick Notes & Tasks, Screenshots, and Apps.
 */
object ShareHelper {

    fun formatNotesForShare(notes: List<QuickNote>): String {
        if (notes.isEmpty()) return ""
        if (notes.size == 1 && !notes.first().isTask) {
            return notes.first().text.trim()
        }
        return notes.joinToString("\n") { n ->
            val trimmed = n.text.trim()
            if (n.isTask) {
                "${if (n.done) "☑" else "☐"} $trimmed"
            } else {
                "• $trimmed"
            }
        }
    }

    fun shareText(context: Context, text: String, chooserTitle: String = "Share"): Boolean {
        val clean = text.trim()
        if (clean.isEmpty()) return false
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, clean)
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }

    fun shareApp(context: Context, appLabel: String, packageName: String): Boolean {
        val text = "$appLabel\nhttps://play.google.com/store/apps/details?id=$packageName"
        return shareText(context, text, "Share $appLabel")
    }

    fun shareImageUri(context: Context, imageUri: Uri, chooserTitle: String = "Share screenshot"): Boolean {
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = "image/*"
            putExtra(Intent.EXTRA_STREAM, imageUri)
            clipData = ClipData.newUri(context.contentResolver, chooserTitle, imageUri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }
}
