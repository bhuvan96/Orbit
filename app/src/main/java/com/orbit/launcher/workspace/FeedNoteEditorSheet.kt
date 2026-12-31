package com.orbit.launcher.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewOutlineProvider
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.widget.AppCompatEditText
import androidx.core.content.ContextCompat
import androidx.core.view.ViewCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.NoteAttachmentStore
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.screenshot.ScreenshotHelper
import com.orbit.launcher.ui.dp
import java.util.concurrent.Executors

/**
 * Handles Quick Capture / Edit Note bottom sheets, attachment thumbnail loading,
 * and full-resolution photo preview sheets for [FeedPaneView].
 */
internal class FeedNoteEditorSheet(
    private val host: Host
) {
    interface Host {
        val context: Context
        val palette: OrbitPalette
        fun postToView(action: () -> Unit)
        fun onPickNoteImages(remaining: Int, callback: (List<String>) -> Unit)
        fun hasAttachLatestScreenshot(): Boolean
        fun onAttachLatestScreenshot(callback: (String?) -> Unit)
        fun onAddQuickNote(text: String, asTask: Boolean, attachments: List<String>, isPrivate: Boolean)
        fun onUpdateQuickNote(id: String, text: String, asTask: Boolean, attachments: List<String>, isPrivate: Boolean)
    }


    fun bindAttachmentThumbnail(imageView: ImageView, fileName: String, maxPx: Int = 256) {
        imageView.tag = fileName
        val cached = NoteAttachmentStore.peekThumbnail(fileName, maxPx)
        if (cached != null) {
            imageView.setImageBitmap(cached)
            return
        }
        imageView.setImageDrawable(null)
        val appCtx = host.context.applicationContext
        thumbExecutor.execute {
            val bmp = NoteAttachmentStore.loadThumbnail(appCtx, fileName, maxPx)
            imageView.post {
                if (imageView.tag == fileName && bmp != null && !bmp.isRecycled) {
                    imageView.setImageBitmap(bmp)
                }
            }
        }
    }

    fun showAttachmentPreviewSheet(note: QuickNote, fileName: String) {
        val context = host.context
        val palette = host.palette
        OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = if (note.isTask) "Task Photo" else "Note Photo",
            subtitle = note.text.takeIf { it.isNotBlank() }
        ) { sheet, col ->
            val preview = ImageView(context).apply {
                scaleType = ImageView.ScaleType.FIT_CENTER
                adjustViewBounds = true
                clipToOutline = true
                setBackgroundColor(palette.surfaceContainerHighest)
                outlineProvider = object : ViewOutlineProvider() {
                    override fun getOutline(view: View, outline: Outline) {
                        outline.setRoundRect(0, 0, view.width, view.height, host.context.dp(18).toFloat())
                    }
                }
                contentDescription = host.context.getString(R.string.ws_photo_preview)
            }
            preview.tag = fileName
            val appCtx = context.applicationContext
            thumbExecutor.execute {
                val bmp = NoteAttachmentStore.loadPreviewBitmap(appCtx, fileName, maxPx = 1440)
                preview.post {
                    if (preview.tag == fileName && bmp != null && !bmp.isRecycled) {
                        preview.setImageBitmap(bmp)
                    }
                }
            }
            col.addView(
                preview,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    context.dp(320)
                ).apply { bottomMargin = context.dp(14) }
            )

            val btnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun previewBtn(label: String, fillColor: Int, textColor: Int): TextView = TextView(context).apply {
                text = label
                textSize = 13.5f
                gravity = Gravity.CENTER
                minHeight = host.context.dp(48)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(host.context.dp(14), host.context.dp(11), host.context.dp(14), host.context.dp(11))
                background = OrbitUi.rippleCard(fillColor, host.context.dp(18).toFloat(), palette)
                setTextColor(textColor)
            }
            val keepBtn = previewBtn("Send to Keep", palette.primaryContainer, palette.onPrimaryContainer).apply {
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val uri = NoteAttachmentStore.toContentUri(context, fileName)
                    sheet.dismiss()
                    ShareHelper.sendToGoogleKeep(context, note.text, imageUris = listOfNotNull(uri))
                }
            }
            val shareBtn = previewBtn("Share", palette.surfaceContainerHighest, palette.onSurface).apply {
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val uri = NoteAttachmentStore.toContentUri(context, fileName)
                    sheet.dismiss()
                    ShareHelper.shareTextAndImages(context, note.text, listOfNotNull(uri), "Share Photo")
                }
            }
            btnRow.addView(
                keepBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(8)
                }
            )
            btnRow.addView(
                shareBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            col.addView(btnRow)
        }.show()
    }

    fun showAddNoteSheet(editingNote: QuickNote? = null) {
        val context = host.context
        val palette = host.palette
        var dialogInput: EditText? = null
        var alsoSaveLocally = editingNote != null
        val originalAttachments = editingNote?.attachmentPaths?.toSet().orEmpty()
        val draftAttachments = ArrayList<String>(editingNote?.attachmentPaths.orEmpty())
        var committedDraft = false
        val sheet = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = when {
                editingNote == null -> "Quick Capture"
                editingNote.isTask -> "Edit Task"
                else -> "Edit Note"
            },
            subtitle = if (editingNote == null) {
                "Save in Orbit or hand off offline to Keep & Tasks"
            } else {
                "Update text, photos, or hand off offline to Keep & Tasks"
            }
        ) { sheet, col ->
            val input = AppCompatEditText(context).apply {
                hint = host.context.getString(R.string.ws_write_or_paste_a_note_task_or_photo)
                if (editingNote != null && editingNote.text.isNotEmpty()) {
                    setText(editingNote.text)
                    setSelection(editingNote.text.length)
                }
                textSize = 15f
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                    android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT or
                    android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                minLines = 2
                maxLines = 5
                gravity = Gravity.TOP or Gravity.START
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(host.context.dp(16), host.context.dp(13), host.context.dp(16), host.context.dp(13))
                background = GradientDrawable().apply {
                    cornerRadius = host.context.dp(18).toFloat()
                    setColor(palette.surfaceContainerHighest)
                }
            }
            col.addView(
                input,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(10) }
            )

            val attachStroke = (0x30 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
            val attachToolbar = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun buildChip(label: String, iconRes: Int): TextView = TextView(context).apply {
                text = label
                textSize = 12.5f
                gravity = Gravity.CENTER_VERTICAL
                minHeight = host.context.dp(40)
                compoundDrawablePadding = host.context.dp(6)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(host.context.dp(12), host.context.dp(8), host.context.dp(12), host.context.dp(8))
                background = OrbitUi.rippleCard(
                    fillColor = palette.surfaceContainerHigh,
                    radiusPx = host.context.dp(16).toFloat(),
                    palette = palette,
                    strokeColor = attachStroke,
                    strokePx = host.context.dp(1)
                )
                setTextColor(palette.onSurface)
                val icon = ContextCompat.getDrawable(context, iconRes)?.mutate()
                icon?.setBounds(0, 0, host.context.dp(16), host.context.dp(16))
                icon?.setTint(palette.primary)
                setCompoundDrawablesRelative(icon, null, null, null)
            }

            val draftThumbScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_NEVER
                visibility = View.GONE
            }
            val draftThumbStrip = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, host.context.dp(8), 0, host.context.dp(4))
            }
            draftThumbScroll.addView(draftThumbStrip)

            val attachCountLabel = TextView(context).apply {
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
                visibility = View.GONE
            }

            lateinit var renderDraftThumbs: () -> Unit
            renderDraftThumbs = {
                draftThumbStrip.removeAllViews()
                if (draftAttachments.isEmpty()) {
                    draftThumbScroll.visibility = View.GONE
                    attachCountLabel.visibility = View.GONE
                } else {
                    draftThumbScroll.visibility = View.VISIBLE
                    attachCountLabel.visibility = View.VISIBLE
                    attachCountLabel.text = "${draftAttachments.size}/${NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE}"
                    draftAttachments.forEachIndexed { idx, fileName ->
                        val holder = FrameLayout(context)
                        val thumb = buildRoundedThumbImage(context, palette, context.dp(68), context.dp(14))
                        bindAttachmentThumbnail(thumb, fileName, maxPx = 256)
                        thumb.contentDescription = "Draft photo ${idx + 1}"
                        holder.addView(thumb, FrameLayout.LayoutParams(context.dp(68), context.dp(68)))

                        val removeBtn = ImageView(context).apply {
                            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
                            setColorFilter(palette.onPrimaryContainer)
                            setPadding(host.context.dp(4), host.context.dp(4), host.context.dp(4), host.context.dp(4))
                            contentDescription = host.context.getString(R.string.ws_remove_photo)
                            background = GradientDrawable().apply {
                                shape = GradientDrawable.OVAL
                                setColor((0xE6 shl 24) or (palette.primaryContainer and 0x00FFFFFF))
                            }
                            setOnClickListener {
                                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                                if (draftAttachments.remove(fileName)) {
                                    // Preserve original attachments on disk until Edit is saved so Cancel never loses photos
                                    if (fileName !in originalAttachments) {
                                        val appCtx = context.applicationContext
                                        thumbExecutor.execute {
                                            NoteAttachmentStore.deleteFiles(appCtx, listOf(fileName))
                                        }
                                    }
                                    renderDraftThumbs()
                                }
                            }
                        }
                        holder.addView(
                            removeBtn,
                            FrameLayout.LayoutParams(context.dp(22), context.dp(22), Gravity.TOP or Gravity.END).apply {
                                topMargin = context.dp(4)
                                marginEnd = context.dp(4)
                            }
                        )
                        draftThumbStrip.addView(
                            holder,
                            LinearLayout.LayoutParams(context.dp(68), context.dp(68)).apply {
                                if (idx < draftAttachments.lastIndex) marginEnd = context.dp(8)
                            }
                        )
                    }
                }
            }

            fun importImagesFromClip(clip: ClipData?, keepAliveToken: Any? = null): Boolean {
                val remaining = NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE - draftAttachments.size
                if (remaining <= 0) {
                    Toast.makeText(
                        context,
                        "Up to ${NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE} photos per note",
                        Toast.LENGTH_SHORT
                    ).show()
                    return false
                }
                val opened = NoteAttachmentStore.openImageDescriptorsFromClip(context, clip, remaining)
                if (opened.isEmpty()) return false
                val appCtx = context.applicationContext
                thumbExecutor.execute {
                    // Hold keepAliveToken (ContentInfoCompat) until descriptors finish copying
                    val tokenRef = keepAliveToken
                    val added = NoteAttachmentStore.importOpenedDescriptors(appCtx, opened, remaining)
                    tokenRef?.hashCode()
                    host.postToView {
                        if (added.isNotEmpty() && sheet.isShowing) {
                            val slotsNow = NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE - draftAttachments.size
                            val accepted = added.take(slotsNow.coerceAtLeast(0))
                            val overflow = added.drop(accepted.size)
                            if (overflow.isNotEmpty()) {
                                thumbExecutor.execute { NoteAttachmentStore.deleteFiles(appCtx, overflow) }
                            }
                            if (accepted.isNotEmpty()) {
                                OrbitUi.haptic(input, HapticFeedbackConstants.KEYBOARD_TAP)
                                draftAttachments.addAll(accepted)
                                renderDraftThumbs()
                            }
                        } else if (added.isNotEmpty()) {
                            thumbExecutor.execute { NoteAttachmentStore.deleteFiles(appCtx, added) }
                        }
                    }
                }
                return true
            }

            // Accept pasted screenshots/photos from Gboard/Samsung keyboard clipboard bar,
            // long-press Paste, and drag-and-drop directly into the Quick Capture input box.
            ViewCompat.setOnReceiveContentListener(input, arrayOf("image/*")) { _, payload ->
                val split = payload.partition { item -> item.uri != null }
                val uriContent = split.first
                val remainingText = split.second
                if (uriContent != null) {
                    importImagesFromClip(uriContent.clip, keepAliveToken = uriContent)
                }
                remainingText
            }

            val addPhotosBtn = buildChip("Add photos", R.drawable.ic_image).apply {
                setOnClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val remaining = NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE - draftAttachments.size
                    if (remaining <= 0) {
                        Toast.makeText(
                            context,
                            "Up to ${NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE} photos per note",
                            Toast.LENGTH_SHORT
                        ).show()
                        return@setOnClickListener
                    }
                    val imm = context.getSystemService(InputMethodManager::class.java)
                    imm?.hideSoftInputFromWindow(input.windowToken, 0)
                    host.onPickNoteImages(remaining) { added ->
                        if (added.isNotEmpty() && sheet.isShowing) {
                            draftAttachments.addAll(added.take(remaining))
                            renderDraftThumbs()
                        } else if (added.isNotEmpty() && !sheet.isShowing) {
                            val appCtx = context.applicationContext
                            thumbExecutor.execute { NoteAttachmentStore.deleteFiles(appCtx, added) }
                        }
                    }
                }
            }
            attachToolbar.addView(
                addPhotosBtn,
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = context.dp(8)
                }
            )

            if (NoteAttachmentStore.hasClipboardImage(context)) {
                val pastePhotoBtn = buildChip("Paste", R.drawable.ic_copy).apply {
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        val cm = context.getSystemService(ClipboardManager::class.java)
                        val clip = runCatching { cm?.primaryClip }.getOrNull()
                        if (!importImagesFromClip(clip)) {
                            if (draftAttachments.size < NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE) {
                                Toast.makeText(context, R.string.ws_no_copied_photo_in_clipboard, Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }
                attachToolbar.addView(
                    pastePhotoBtn,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = context.dp(8)
                    }
                )
            }

            if (ScreenshotHelper.hasMediaReadPermission(context) && host.hasAttachLatestScreenshot()) {
                val latestBtn = buildChip("Latest", R.drawable.ic_sparkle).apply {
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        if (draftAttachments.size >= NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE) {
                            Toast.makeText(
                                context,
                                "Up to ${NoteAttachmentStore.MAX_ATTACHMENTS_PER_NOTE} photos per note",
                                Toast.LENGTH_SHORT
                            ).show()
                            return@setOnClickListener
                        }
                        host.onAttachLatestScreenshot { savedName ->
                            if (savedName == null) {
                                Toast.makeText(context, R.string.ws_no_recent_screenshot_found, Toast.LENGTH_SHORT).show()
                            } else if (sheet.isShowing) {
                                draftAttachments.add(savedName)
                                renderDraftThumbs()
                            } else {
                                val appCtx = context.applicationContext
                                thumbExecutor.execute { NoteAttachmentStore.deleteFiles(appCtx, listOf(savedName)) }
                            }
                        }
                    }
                }
                attachToolbar.addView(
                    latestBtn,
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = context.dp(8)
                    }
                )
            }

            attachToolbar.addView(
                View(context),
                LinearLayout.LayoutParams(0, 1, 1f)
            )
            attachToolbar.addView(attachCountLabel)
            col.addView(
                attachToolbar,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(6) }
            )
            col.addView(
                draftThumbScroll,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(10) }
            )
            if (draftAttachments.isNotEmpty()) {
                renderDraftThumbs()
            }

            fun buildActionButton(
                label: String,
                iconRes: Int,
                fillColor: Int,
                textColor: Int,
                iconTint: Int,
                strokeColor: Int = 0
            ): TextView = TextView(context).apply {
                text = label
                textSize = 13.5f
                gravity = Gravity.CENTER
                minHeight = host.context.dp(48)
                compoundDrawablePadding = host.context.dp(7)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(host.context.dp(14), host.context.dp(11), host.context.dp(14), host.context.dp(11))
                background = OrbitUi.rippleCard(
                    fillColor = fillColor,
                    radiusPx = host.context.dp(18).toFloat(),
                    palette = palette,
                    strokeColor = strokeColor,
                    strokePx = if (strokeColor != 0) host.context.dp(1) else 0
                )
                setTextColor(textColor)
                val icon = ContextCompat.getDrawable(context, iconRes)?.mutate()
                icon?.setBounds(0, 0, host.context.dp(16), host.context.dp(16))
                icon?.setTint(iconTint)
                setCompoundDrawablesRelative(icon, null, null, null)
            }

            var savePrivate = editingNote?.isPrivate == true

            fun commitLocal(asTask: Boolean, raw: String) {
                val attachments = draftAttachments.toList()
                if (editingNote != null) {
                    host.onUpdateQuickNote(editingNote.id, raw, asTask, attachments, savePrivate)
                } else {
                    host.onAddQuickNote(raw, asTask, attachments, savePrivate)
                }
                if (savePrivate) {
                    Toast.makeText(context, R.string.ws_saved_to_private_vault, Toast.LENGTH_SHORT).show()
                }
            }

            val notePrimary = editingNote != null && !editingNote.isTask
            val taskPrimary = editingNote == null || editingNote.isTask

            val privateToggleRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = host.context.dp(48)
                setPadding(host.context.dp(14), host.context.dp(10), host.context.dp(14), host.context.dp(10))
                isClickable = true
                isFocusable = true
            }
            val privateToggleIcon = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_lock))
            }
            val privateToggleLabel = TextView(context).apply {
                text = host.context.getString(R.string.ws_private_vault_toggle)
                textSize = 13f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            }
            val privateToggleCircle = FrameLayout(context)
            val privateToggleCheck = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
                setColorFilter(palette.onPrimaryContainer)
            }
            privateToggleCircle.addView(
                privateToggleCheck,
                FrameLayout.LayoutParams(context.dp(12), context.dp(12), Gravity.CENTER)
            )
            privateToggleRow.addView(
                privateToggleIcon,
                LinearLayout.LayoutParams(context.dp(18), context.dp(18)).apply { marginEnd = context.dp(10) }
            )
            privateToggleRow.addView(
                privateToggleLabel,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = context.dp(8) }
            )
            privateToggleRow.addView(
                privateToggleCircle,
                LinearLayout.LayoutParams(context.dp(18), context.dp(18))
            )
            col.addView(
                privateToggleRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(10) }
            )

            val localBtnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            val saveNote = buildActionButton(
                label = "Save Note",
                iconRes = R.drawable.ic_note,
                fillColor = if (notePrimary) palette.primaryContainer else palette.surfaceContainerHighest,
                textColor = if (notePrimary) palette.onPrimaryContainer else palette.onSurface,
                iconTint = if (notePrimary) palette.onPrimaryContainer else palette.primary
            ).apply {
                setOnClickListener {
                    val raw = input.text?.toString().orEmpty().trim()
                    if (raw.isEmpty() && draftAttachments.isEmpty()) {
                        Toast.makeText(context, R.string.ws_add_text_or_a_photo_first, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    committedDraft = true
                    sheet.dismiss()
                    commitLocal(asTask = false, raw = raw)
                }
            }
            val saveTask = buildActionButton(
                label = "Save Task",
                iconRes = R.drawable.ic_check,
                fillColor = if (taskPrimary) palette.primaryContainer else palette.surfaceContainerHighest,
                textColor = if (taskPrimary) palette.onPrimaryContainer else palette.onSurface,
                iconTint = if (taskPrimary) palette.onPrimaryContainer else palette.primary
            ).apply {
                setOnClickListener {
                    val raw = input.text?.toString().orEmpty().trim()
                    if (raw.isEmpty() && draftAttachments.isEmpty()) {
                        Toast.makeText(context, R.string.ws_add_text_or_a_photo_first, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    committedDraft = true
                    sheet.dismiss()
                    commitLocal(asTask = true, raw = raw)
                }
            }
            localBtnRow.addView(
                saveNote,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(8)
                }
            )
            localBtnRow.addView(
                saveTask,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            col.addView(localBtnRow)

            val handoffHeaderRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(host.context.dp(2), host.context.dp(14), host.context.dp(2), host.context.dp(8))
            }
            val handoffCaption = TextView(context).apply {
                text = host.context.getString(R.string.ws_direct_offline_handoff)
                textSize = 12f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onSurfaceVariant)
            }
            val keepCopyToggle = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = host.context.dp(48)
                setPadding(host.context.dp(10), host.context.dp(6), host.context.dp(10), host.context.dp(6))
                background = OrbitUi.rippleCard(0x00000000, host.context.dp(14).toFloat(), palette)
            }
            val toggleCircle = FrameLayout(context)
            val toggleCheck = ImageView(context).apply {
                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
                setColorFilter(palette.onPrimaryContainer)
            }
            toggleCircle.addView(toggleCheck, FrameLayout.LayoutParams(context.dp(12), context.dp(12), Gravity.CENTER))
            val toggleLabel = TextView(context).apply {
                text = host.context.getString(R.string.ws_also_save_in_orbit)
                textSize = 12f
                setTextColor(palette.onSurfaceVariant)
            }
            fun syncToggleVisual() {
                toggleCircle.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (alsoSaveLocally) {
                        setColor(palette.primaryContainer)
                    } else {
                        setColor(0x00000000)
                        setStroke(host.context.dp(1), palette.outlineVariant)
                    }
                }
                toggleCheck.visibility = if (alsoSaveLocally) View.VISIBLE else View.INVISIBLE
                toggleLabel.setTextColor(if (alsoSaveLocally) palette.onSurface else palette.onSurfaceVariant)
            }
            syncToggleVisual()
            keepCopyToggle.addView(toggleCircle, LinearLayout.LayoutParams(context.dp(18), context.dp(18)).apply { marginEnd = context.dp(6) })
            keepCopyToggle.addView(toggleLabel)
            keepCopyToggle.setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                alsoSaveLocally = !alsoSaveLocally
                syncToggleVisual()
            }
            handoffHeaderRow.addView(handoffCaption, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            handoffHeaderRow.addView(keepCopyToggle)
            col.addView(handoffHeaderRow)

            val handoffStroke = (0x34 shl 24) or (palette.outlineVariant and 0x00FFFFFF)
            val handoffBtnRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            fun syncPrivateVisual() {
                privateToggleRow.background = OrbitUi.rippleCard(
                    fillColor = if (savePrivate) palette.primaryContainer else palette.surfaceContainerHigh,
                    radiusPx = host.context.dp(16).toFloat(),
                    palette = palette,
                    strokeColor = if (savePrivate) palette.primary else attachStroke,
                    strokePx = host.context.dp(1)
                )
                privateToggleIcon.setColorFilter(if (savePrivate) palette.onPrimaryContainer else palette.onSurfaceVariant)
                privateToggleLabel.setTextColor(if (savePrivate) palette.onPrimaryContainer else palette.onSurface)
                privateToggleCircle.background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (savePrivate) {
                        setColor(palette.primary)
                    } else {
                        setColor(0x00000000)
                        setStroke(host.context.dp(1), palette.outlineVariant)
                    }
                }
                privateToggleCheck.setColorFilter(palette.onPrimary)
                privateToggleCheck.visibility = if (savePrivate) View.VISIBLE else View.INVISIBLE
                saveNote.text = if (savePrivate) "Save Private Note" else "Save Note"
                saveTask.text = if (savePrivate) "Save Private Task" else "Save Task"
                val handoffVis = if (savePrivate) View.GONE else View.VISIBLE
                handoffHeaderRow.visibility = handoffVis
                handoffBtnRow.visibility = handoffVis
            }
            syncPrivateVisual()
            privateToggleRow.setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                savePrivate = !savePrivate
                syncPrivateVisual()
            }
            val sendKeepBtn = buildActionButton(
                label = "Google Keep",
                iconRes = R.drawable.ic_open_in_new,
                fillColor = palette.surfaceContainerHigh,
                textColor = palette.onSurface,
                iconTint = palette.primary,
                strokeColor = handoffStroke
            ).apply {
                setOnClickListener {
                    val raw = input.text?.toString().orEmpty().trim()
                    if (raw.isEmpty() && draftAttachments.isEmpty()) {
                        Toast.makeText(context, R.string.ws_add_text_or_a_photo_first, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    committedDraft = true
                    val attachments = draftAttachments.toList()
                    if (alsoSaveLocally) {
                        commitLocal(asTask = false, raw = raw)
                    }
                    val uris = NoteAttachmentStore.toContentUris(context, attachments)
                    sheet.dismiss()
                    ShareHelper.sendToGoogleKeep(context, raw, imageUris = uris)
                }
            }
            val sendTasksBtn = buildActionButton(
                label = "Google Tasks",
                iconRes = R.drawable.ic_open_in_new,
                fillColor = palette.surfaceContainerHigh,
                textColor = palette.onSurface,
                iconTint = palette.primary,
                strokeColor = handoffStroke
            ).apply {
                setOnClickListener {
                    val raw = input.text?.toString().orEmpty().trim()
                    if (raw.isEmpty() && draftAttachments.isEmpty()) {
                        Toast.makeText(context, R.string.ws_enter_a_task_first, Toast.LENGTH_SHORT).show()
                        return@setOnClickListener
                    }
                    OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                    val attachments = draftAttachments.toList()
                    if (raw.isEmpty()) {
                        ShareHelper.sendToGoogleTasks(context, raw, hasAttachments = true)
                        return@setOnClickListener
                    }
                    if (alsoSaveLocally) {
                        committedDraft = true
                        commitLocal(asTask = true, raw = raw)
                    }
                    sheet.dismiss()
                    ShareHelper.sendToGoogleTasks(context, raw, hasAttachments = attachments.isNotEmpty())
                }
            }
            handoffBtnRow.addView(
                sendKeepBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(8)
                }
            )
            handoffBtnRow.addView(
                sendTasksBtn,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            col.addView(handoffBtnRow)
            dialogInput = input
        }
        sheet.setOnDismissListener {
            if (!committedDraft) {
                val newlyAddedUnused = draftAttachments.filterNot { it in originalAttachments }
                if (newlyAddedUnused.isNotEmpty()) {
                    val appCtx = context.applicationContext
                    thumbExecutor.execute { NoteAttachmentStore.deleteFiles(appCtx, newlyAddedUnused) }
                }
            }
        }
        sheet.show()
        dialogInput?.let { et ->
            et.requestFocus()
            et.postDelayed({
                val imm = context.getSystemService(InputMethodManager::class.java)
                imm?.showSoftInput(et, InputMethodManager.SHOW_IMPLICIT)
            }, 90L)
        }
    }

    companion object {
        internal fun buildRoundedThumbImage(
            context: Context,
            palette: OrbitPalette,
            sizePx: Int,
            radiusPx: Int
        ): ImageView = ImageView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            clipToOutline = true
            setBackgroundColor(palette.surfaceContainerHighest)
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, radiusPx.toFloat())
                }
            }
            minimumWidth = sizePx
            minimumHeight = sizePx
        }

        private val thumbExecutor = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "orbit-note-thumbs").apply { isDaemon = true }
        }
    }
}
