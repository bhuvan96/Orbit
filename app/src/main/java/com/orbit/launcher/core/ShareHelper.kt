package com.orbit.launcher.core

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast

/**
 * Unified share-sheet, offline Google Keep / Google Tasks handoff (text + screenshots),
 * and formatting helpers across Quick Notes & Tasks, Screenshots, and Apps.
 */
object ShareHelper {

    const val GOOGLE_KEEP_PACKAGE = "com.google.android.keep"
    const val GOOGLE_TASKS_PACKAGE = "com.google.android.apps.tasks"
    const val ACTION_CREATE_NOTE = "com.google.android.gms.actions.CREATE_NOTE"
    const val EXTRA_NOTE_NAME = "com.google.android.gms.actions.EXTRA_NAME"
    const val EXTRA_NOTE_TEXT = "com.google.android.gms.actions.EXTRA_TEXT"

    enum class HandoffResult {
        SENT_TO_KEEP,
        SENT_TO_TASKS,
        COPIED_AND_OPENED_TASKS,
        FALLBACK_SHARE_SHEET,
        EMPTY_OR_FAILED
    }

    fun formatNotesForShare(notes: List<QuickNote>): String {
        if (notes.isEmpty()) return ""
        val withText = notes.filter { it.text.trim().isNotEmpty() }
        if (withText.isEmpty()) return ""
        if (withText.size == 1 && !withText.first().isTask && notes.size == 1) {
            return withText.first().text.trim()
        }
        return withText.joinToString("\n") { n ->
            val trimmed = n.text.trim()
            if (n.isTask) {
                "${if (n.done) "☑" else "☐"} $trimmed"
            } else {
                "• $trimmed"
            }
        }
    }

    fun isPackageInstalled(context: Context, packageName: String): Boolean {
        return runCatching {
            context.packageManager.getPackageInfo(packageName, 0)
            true
        }.getOrDefault(false)
    }

    fun isGoogleKeepInstalled(context: Context): Boolean =
        isPackageInstalled(context, GOOGLE_KEEP_PACKAGE)

    fun isGoogleTasksInstalled(context: Context): Boolean =
        isPackageInstalled(context, GOOGLE_TASKS_PACKAGE)

    fun buildGoogleKeepSendIntent(
        text: String,
        title: String? = null,
        forNonActivityContext: Boolean = false
    ): Intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        setPackage(GOOGLE_KEEP_PACKAGE)
        putExtra(Intent.EXTRA_TEXT, text.trim())
        if (!title.isNullOrBlank()) {
            putExtra(Intent.EXTRA_SUBJECT, title.trim())
        }
        if (forNonActivityContext) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun buildGoogleKeepCreateNoteIntent(
        text: String,
        title: String? = null,
        forNonActivityContext: Boolean = false
    ): Intent = Intent(ACTION_CREATE_NOTE).apply {
        type = "text/plain"
        setPackage(GOOGLE_KEEP_PACKAGE)
        putExtra(EXTRA_NOTE_TEXT, text.trim())
        if (!title.isNullOrBlank()) {
            putExtra(EXTRA_NOTE_NAME, title.trim())
        }
        if (forNonActivityContext) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    fun buildGoogleKeepMediaIntent(
        context: Context,
        text: String,
        imageUris: List<Uri>,
        title: String? = null,
        forNonActivityContext: Boolean = false
    ): Intent {
        val clean = text.trim()
        val intent = if (imageUris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, imageUris.first())
                clipData = ClipData.newUri(context.contentResolver, "Screenshot", imageUris.first())
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(imageUris))
                val clip = ClipData.newUri(context.contentResolver, "Screenshots", imageUris.first())
                for (i in 1 until imageUris.size) {
                    clip.addItem(ClipData.Item(imageUris[i]))
                }
                clipData = clip
            }
        }
        return intent.apply {
            setPackage(GOOGLE_KEEP_PACKAGE)
            if (clean.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, clean)
            if (!title.isNullOrBlank()) putExtra(Intent.EXTRA_SUBJECT, title.trim())
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (forNonActivityContext) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
    }

    fun buildGoogleTasksSendIntent(
        text: String,
        forNonActivityContext: Boolean = false
    ): Intent = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        setPackage(GOOGLE_TASKS_PACKAGE)
        putExtra(Intent.EXTRA_TEXT, text.trim())
        if (forNonActivityContext) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    /**
     * Hands a note (text and/or screenshot attachments) directly to Google Keep (100% offline).
     */
    fun sendToGoogleKeep(
        context: Context,
        text: String,
        title: String? = null,
        imageUris: List<Uri> = emptyList()
    ): HandoffResult {
        val clean = text.trim()
        if (clean.isEmpty() && imageUris.isEmpty()) return HandoffResult.EMPTY_OR_FAILED

        val pm = context.packageManager
        val nonActivity = context !is Activity

        if (imageUris.isNotEmpty()) {
            val mediaIntent = buildGoogleKeepMediaIntent(context, clean, imageUris, title, nonActivity)
            if (mediaIntent.resolveActivity(pm) != null) {
                val launched = runCatching {
                    context.startActivity(mediaIntent)
                    true
                }.getOrDefault(false)
                if (launched) return HandoffResult.SENT_TO_KEEP
            }
            if (shareTextAndImages(context, clean, imageUris, "Save to Notes")) {
                Toast.makeText(
                    context,
                    "Google Keep not found — choose a notes app",
                    Toast.LENGTH_SHORT
                ).show()
                return HandoffResult.FALLBACK_SHARE_SHEET
            }
            return HandoffResult.EMPTY_OR_FAILED
        }

        val sendIntent = buildGoogleKeepSendIntent(clean, title, nonActivity)
        if (sendIntent.resolveActivity(pm) != null) {
            val launched = runCatching {
                context.startActivity(sendIntent)
                true
            }.getOrDefault(false)
            if (launched) return HandoffResult.SENT_TO_KEEP
        }

        val createIntent = buildGoogleKeepCreateNoteIntent(clean, title, nonActivity)
        if (createIntent.resolveActivity(pm) != null) {
            val launched = runCatching {
                context.startActivity(createIntent)
                true
            }.getOrDefault(false)
            if (launched) return HandoffResult.SENT_TO_KEEP
        }

        if (shareText(context, clean, "Save to Notes")) {
            Toast.makeText(
                context,
                "Google Keep not found — choose a notes app",
                Toast.LENGTH_SHORT
            ).show()
            return HandoffResult.FALLBACK_SHARE_SHEET
        }
        return HandoffResult.EMPTY_OR_FAILED
    }

    /**
     * Exports one or more Orbit QuickNotes (including attached screenshots) directly to Google Keep.
     */
    fun sendNotesToGoogleKeep(context: Context, notes: List<QuickNote>): HandoffResult {
        val formatted = formatNotesForShare(notes)
        val imageUris = NoteAttachmentStore.toContentUris(
            context,
            notes.flatMap { it.attachmentPaths }
        )
        if (formatted.isEmpty() && imageUris.isEmpty()) return HandoffResult.EMPTY_OR_FAILED
        val title = if (notes.size > 1) "Orbit Notes" else null
        return sendToGoogleKeep(context, formatted, title, imageUris)
    }

    /**
     * Hands a task directly to Google Tasks (100% offline, zero permissions).
     * Note: Google Tasks does not accept image attachments via Intent, so text is handed off cleanly.
     */
    fun sendToGoogleTasks(
        context: Context,
        text: String,
        hasAttachments: Boolean = false
    ): HandoffResult {
        val clean = text.trim()
        if (clean.isEmpty()) {
            if (hasAttachments) {
                Toast.makeText(
                    context,
                    "Google Tasks is text-only — use Google Keep for screenshots",
                    Toast.LENGTH_SHORT
                ).show()
            }
            return HandoffResult.EMPTY_OR_FAILED
        }

        val pm = context.packageManager
        val nonActivity = context !is Activity

        val sendIntent = buildGoogleTasksSendIntent(clean, nonActivity)
        if (sendIntent.resolveActivity(pm) != null) {
            val launched = runCatching {
                context.startActivity(sendIntent)
                true
            }.getOrDefault(false)
            if (launched) return HandoffResult.SENT_TO_TASKS
        }

        val launchIntent = pm.getLaunchIntentForPackage(GOOGLE_TASKS_PACKAGE)?.apply {
            if (nonActivity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (launchIntent != null) {
            context.getSystemService(ClipboardManager::class.java)
                ?.setPrimaryClip(ClipData.newPlainText("Task", clean))
            val launched = runCatching {
                context.startActivity(launchIntent)
                true
            }.getOrDefault(false)
            if (launched) {
                val msg = if (hasAttachments) {
                    "Copied task — paste into Google Tasks (images stay in Orbit/Keep)"
                } else {
                    "Copied task — paste into Google Tasks"
                }
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
                return HandoffResult.COPIED_AND_OPENED_TASKS
            }
        }

        if (shareText(context, clean, "Save Task")) {
            Toast.makeText(
                context,
                "Google Tasks not found — choose a tasks app",
                Toast.LENGTH_SHORT
            ).show()
            return HandoffResult.FALLBACK_SHARE_SHEET
        }
        return HandoffResult.EMPTY_OR_FAILED
    }

    fun shareNotes(context: Context, notes: List<QuickNote>, chooserTitle: String = "Share"): Boolean {
        val text = formatNotesForShare(notes)
        val uris = NoteAttachmentStore.toContentUris(context, notes.flatMap { it.attachmentPaths })
        return shareTextAndImages(context, text, uris, chooserTitle)
    }

    fun shareTextAndImages(
        context: Context,
        text: String,
        imageUris: List<Uri>,
        chooserTitle: String = "Share"
    ): Boolean {
        if (imageUris.isEmpty()) return shareText(context, text, chooserTitle)
        val clean = text.trim()
        val sendIntent = if (imageUris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = "image/*"
                putExtra(Intent.EXTRA_STREAM, imageUris.first())
                if (clean.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, clean)
                clipData = ClipData.newUri(context.contentResolver, chooserTitle, imageUris.first())
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "image/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(imageUris))
                if (clean.isNotEmpty()) putExtra(Intent.EXTRA_TEXT, clean)
                val clip = ClipData.newUri(context.contentResolver, chooserTitle, imageUris.first())
                for (i in 1 until imageUris.size) {
                    clip.addItem(ClipData.Item(imageUris[i]))
                }
                clipData = clip
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
        }
        val chooser = Intent.createChooser(sendIntent, chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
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
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (context !is Activity) addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(chooser)
            true
        }.getOrDefault(false)
    }
}
