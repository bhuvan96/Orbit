package com.orbit.launcher.workspace

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.NoteAttachmentStore
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.QuickNote
import com.orbit.launcher.core.ShareHelper
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import kotlin.math.roundToInt

/**
 * Self-contained Quick Notes & Tasks section rendered inside [FeedPaneView]
 * with view-holder reuse, multi-select actions, and attachment thumbnails.
 */
internal class FeedNotesSectionView(
    context: Context,
    private val noteEditorSheet: () -> FeedNoteEditorSheet,
    private val onToggleNoteDone: (String) -> Unit,
    private val onToggleNotePinned: (String) -> Unit,
    private val onMakeNotesPrivate: (List<String>) -> Unit = {},
    private val onOpenPrivateVault: () -> Unit = {},
    private val onDeleteNote: (String) -> Unit
) : LinearLayout(context) {

    private class NoteRowHolder(
        val noteId: String,
        val container: LinearLayout,
        val checkCircle: FrameLayout,
        val checkIcon: ImageView,
        val label: TextView,
        val pinBtn: ImageView,
        val privateBtn: ImageView,
        val sendExternal: ImageView,
        val deleteBtn: ImageView,
        var strip: LinearLayout? = null,
        val attachmentPaths: List<String>,
        var boundNote: QuickNote
    )

    private val headerTitle = TextView(context)
    internal val vaultBtn = ImageView(context)
    private val shareBtn = ImageView(context)
    private val addBtn = TextView(context)
    private val listCol = LinearLayout(context)
    private val selectionBar = WrapChipLayout(context)
    private val editSelBtn = TextView(context)
    private val selectAllBtn = TextView(context)
    internal val privateSelBtn = TextView(context)
    private val keepSelBtn = TextView(context)
    private val copySelBtn = TextView(context)
    private val shareSelBtn = TextView(context)
    private val cancelSelBtn = TextView(context)

    private var palette: OrbitPalette? = null
    private var notes: List<QuickNote> = emptyList()
    private var selectionMode = false
    private val selectedIds = LinkedHashSet<String>()
    private val rowHolders = ArrayList<NoteRowHolder>()
    private var lastPaletteHash: Int = 0

    init {
        orientation = VERTICAL
        setPadding(context.dp(16), context.dp(14), context.dp(16), context.dp(14))

        val header = LinearLayout(context).apply {
            orientation = HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        headerTitle.apply {
            text = context.getString(R.string.ws_quick_notes_tasks)
            textSize = 13f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(0, 0, context.dp(6), context.dp(8))
        }
        vaultBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_lock))
            setPadding(context.dp(11), context.dp(14), context.dp(11), context.dp(14))
            contentDescription = context.getString(R.string.ws_open_private_vault)
            setOnClickListener {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                onOpenPrivateVault()
            }
        }
        shareBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_share))
            setPadding(context.dp(14), context.dp(14), context.dp(14), context.dp(14))
            contentDescription = context.getString(R.string.ws_select_share_notes)
            visibility = GONE
            setOnClickListener {
                if (notes.size == 1 && !selectionMode) {
                    ShareHelper.shareNotes(context, notes, "Share Note")
                } else {
                    selectionMode = !selectionMode
                    selectedIds.clear()
                    render()
                }
            }
        }
        addBtn.apply {
            text = context.getString(R.string.ws_add)
            textSize = 12.5f
            gravity = Gravity.CENTER
            isDuplicateParentStateEnabled = true
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(12), context.dp(5), context.dp(12), context.dp(5))
        }
        val addWrap = FrameLayout(context).apply {
            isClickable = true
            isFocusable = true
            minimumWidth = context.dp(48)
            minimumHeight = context.dp(48)
            contentDescription = context.getString(R.string.ws_add_quick_note_or_task)
            setOnClickListener { noteEditorSheet().showAddNoteSheet() }
            addView(addBtn, FrameLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        }
        header.addView(headerTitle, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
        header.addView(vaultBtn, LayoutParams(context.dp(44), context.dp(48)))
        header.addView(shareBtn, LayoutParams(context.dp(48), context.dp(48)).apply { marginEnd = context.dp(2) })
        header.addView(addWrap, LayoutParams(LayoutParams.WRAP_CONTENT, context.dp(48)))
        addView(header)
        listCol.orientation = VERTICAL
        addView(listCol)

        selectionBar.apply {
            setPadding(0, context.dp(10), 0, 0)
            visibility = GONE
        }
        fun styleBarBtn(tv: TextView, label: String) = tv.apply {
            text = label
            textSize = 12f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(12), context.dp(8), context.dp(12), context.dp(8))
        }
        styleBarBtn(editSelBtn, "Edit").setOnClickListener {
            val targetId = selectedIds.singleOrNull() ?: return@setOnClickListener
            val target = notes.firstOrNull { n -> n.id == targetId } ?: return@setOnClickListener
            OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
            selectionMode = false
            selectedIds.clear()
            render()
            noteEditorSheet().showAddNoteSheet(editingNote = target)
        }
        styleBarBtn(selectAllBtn, "All").setOnClickListener {
            val visible = notes.take(20)
            val allSelected = visible.isNotEmpty() && visible.all { it.id in selectedIds }
            selectedIds.clear()
            if (!allSelected) selectedIds.addAll(visible.map { it.id })
            render()
        }
        styleBarBtn(privateSelBtn, "Private").apply {
            compoundDrawablePadding = context.dp(5)
            setOnClickListener {
                val chosen = notes.filter { it.id in selectedIds }
                if (chosen.isNotEmpty()) {
                    OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                    onMakeNotesPrivate(chosen.map { n -> n.id })
                    Toast.makeText(
                        context,
                        if (chosen.size == 1) context.getString(R.string.ws_moved_to_private_vault)
                        else "Moved ${chosen.size} items to Private Vault",
                        Toast.LENGTH_SHORT
                    ).show()
                    selectionMode = false
                    selectedIds.clear()
                    render()
                }
            }
        }
        styleBarBtn(keepSelBtn, "Keep").setOnClickListener {
            val chosen = notes.filter { it.id in selectedIds }
            if (chosen.isNotEmpty()) {
                OrbitUi.haptic(it, HapticFeedbackConstants.KEYBOARD_TAP)
                ShareHelper.sendNotesToGoogleKeep(context, chosen)
                selectionMode = false
                selectedIds.clear()
                render()
            }
        }
        styleBarBtn(copySelBtn, "Copy").setOnClickListener {
            val chosen = notes.filter { it.id in selectedIds }
            val text = ShareHelper.formatNotesForShare(chosen)
            if (text.isNotEmpty()) {
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("Notes", text))
                Toast.makeText(context, "Copied ${chosen.size} items", Toast.LENGTH_SHORT).show()
                selectionMode = false
                selectedIds.clear()
                render()
            }
        }
        styleBarBtn(shareSelBtn, "Share").setOnClickListener {
            val chosen = notes.filter { it.id in selectedIds }
            if (chosen.isNotEmpty() && ShareHelper.shareNotes(context, chosen, "Share ${chosen.size} items")) {
                selectionMode = false
                selectedIds.clear()
                render()
            }
        }
        styleBarBtn(cancelSelBtn, "Cancel").setOnClickListener {
            selectionMode = false
            selectedIds.clear()
            render()
        }
        selectionBar.addView(editSelBtn)
        selectionBar.addView(selectAllBtn)
        selectionBar.addView(privateSelBtn)
        selectionBar.addView(keepSelBtn)
        selectionBar.addView(copySelBtn)
        selectionBar.addView(shareSelBtn)
        selectionBar.addView(cancelSelBtn)
        addView(selectionBar)
    }

    fun applyPalette(palette: OrbitPalette) {
        this.palette = palette
        background = OrbitUi.frostedCard(palette, context.dp(24).toFloat(), context.dp(1))
        headerTitle.setTextColor(palette.primary)
        vaultBtn.setColorFilter(palette.onSurfaceVariant)
        vaultBtn.background = OrbitUi.rippleCard(0x00000000, context.dp(24).toFloat(), palette)
        shareBtn.setColorFilter(palette.onSurfaceVariant)
        shareBtn.background = OrbitUi.rippleCard(0x00000000, context.dp(24).toFloat(), palette)
        addBtn.setTextColor(palette.onPrimaryContainer)
        addBtn.background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(14).toFloat(), palette)
        editSelBtn.setTextColor(palette.onPrimaryContainer)
        editSelBtn.background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(14).toFloat(), palette)
        selectAllBtn.setTextColor(palette.onSurface)
        selectAllBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, context.dp(14).toFloat(), palette)
        privateSelBtn.setTextColor(palette.onPrimaryContainer)
        privateSelBtn.background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(14).toFloat(), palette)
        val lockIcon = ContextCompat.getDrawable(context, R.drawable.ic_lock)?.mutate()
        lockIcon?.setBounds(0, 0, context.dp(14), context.dp(14))
        lockIcon?.setTint(palette.onPrimaryContainer)
        privateSelBtn.setCompoundDrawablesRelative(lockIcon, null, null, null)
        keepSelBtn.setTextColor(palette.onPrimaryContainer)
        keepSelBtn.background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(14).toFloat(), palette)
        copySelBtn.setTextColor(palette.onSurface)
        copySelBtn.background = OrbitUi.rippleCard(palette.surfaceContainerHighest, context.dp(14).toFloat(), palette)
        shareSelBtn.setTextColor(palette.onPrimaryContainer)
        shareSelBtn.background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(14).toFloat(), palette)
        cancelSelBtn.setTextColor(palette.onSurfaceVariant)
        cancelSelBtn.background = OrbitUi.rippleCard(palette.surface, context.dp(14).toFloat(), palette)
        render()
    }

    fun update(nextNotes: List<QuickNote>) {
        notes = nextNotes
        val activeIds = nextNotes.mapTo(HashSet()) { it.id }
        selectedIds.retainAll(activeIds)
        if (nextNotes.isEmpty()) {
            selectionMode = false
            selectedIds.clear()
        }
        render()
    }

    private fun bindRowHolder(holder: NoteRowHolder, note: QuickNote, p: OrbitPalette) {
        holder.boundNote = note
        val isSelected = note.id in selectedIds
        holder.container.background = if (selectionMode) {
            GradientDrawable().apply {
                cornerRadius = context.dp(12).toFloat()
                setColor(if (isSelected) (0x24 shl 24) or (p.primary and 0x00FFFFFF) else 0x00000000)
            }
        } else null

        if (selectionMode) {
            holder.checkCircle.visibility = VISIBLE
            holder.checkCircle.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                if (isSelected) {
                    setColor(p.primaryContainer)
                } else {
                    setColor(0x00000000)
                    setStroke(context.dp(1), p.outlineVariant)
                }
            }
            holder.checkIcon.visibility = if (isSelected) VISIBLE else INVISIBLE
        } else {
            holder.checkCircle.visibility = GONE
        }

        val displayBody = note.text.ifBlank {
            if (note.attachmentPaths.size == 1) "Photo" else "${note.attachmentPaths.size} photos"
        }
        val prefix = when {
            note.isTask && note.done -> "☑ "
            note.isTask -> "☐ "
            else -> "• "
        }
        val nextText = "$prefix$displayBody"
        if (holder.label.text?.toString() != nextText) holder.label.text = nextText
        holder.label.setTextColor(if (note.done || note.text.isBlank()) p.onSurfaceVariant else p.onSurface)

        val actionVis = if (selectionMode) GONE else VISIBLE
        holder.pinBtn.visibility = actionVis
        holder.pinBtn.setColorFilter(if (note.pinned) p.primary else p.onSurfaceVariant)
        holder.pinBtn.alpha = if (note.pinned) 1f else 0.55f
        holder.pinBtn.contentDescription = if (note.pinned) "Unpin from Smartspace" else "Pin to Smartspace"
        holder.privateBtn.visibility = actionVis
        holder.privateBtn.setColorFilter(p.onSurfaceVariant)
        holder.privateBtn.alpha = 0.72f
        holder.sendExternal.visibility = actionVis
        holder.sendExternal.contentDescription = if (note.isTask) "Send task to Google Tasks" else "Send note to Google Keep"
        holder.deleteBtn.visibility = actionVis
        holder.strip?.setPadding(if (selectionMode) context.dp(32) else context.dp(12), context.dp(6), 0, context.dp(2))
    }

    private fun render() {
        val p = palette ?: return
        shareBtn.visibility = if (notes.isNotEmpty()) VISIBLE else GONE
        if (notes.isEmpty()) {
            rowHolders.clear()
            listCol.removeAllViews()
            selectionBar.visibility = GONE
            listCol.addView(TextView(context).apply {
                text = context.getString(R.string.empty_notes_hint)
                textSize = 13f
                setTextColor(p.onSurfaceVariant)
            })
            return
        }

        val visibleNotes = notes.take(20)
        val paletteHash = p.hashCode()
        val canUpdateInPlace = lastPaletteHash == paletteHash &&
            rowHolders.size == visibleNotes.size &&
            rowHolders.indices.all { i ->
                rowHolders[i].noteId == visibleNotes[i].id &&
                    rowHolders[i].attachmentPaths == visibleNotes[i].attachmentPaths
            }

        if (canUpdateInPlace) {
            for (i in visibleNotes.indices) bindRowHolder(rowHolders[i], visibleNotes[i], p)
        } else {
            rowHolders.clear()
            listCol.removeAllViews()
            lastPaletteHash = paletteHash
            val sheet = noteEditorSheet()

            for (note in visibleNotes) {
                val itemContainer = LinearLayout(context).apply {
                    orientation = VERTICAL
                    setPadding(context.dp(6), context.dp(7), context.dp(4), context.dp(7))
                }
                val row = LinearLayout(context).apply {
                    orientation = HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val checkCircle = FrameLayout(context)
                val checkIcon = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_check))
                    setColorFilter(p.onPrimaryContainer)
                }
                checkCircle.addView(checkIcon, FrameLayout.LayoutParams(context.dp(14), context.dp(14), Gravity.CENTER))
                row.addView(checkCircle, LayoutParams(context.dp(22), context.dp(22)).apply { marginEnd = context.dp(10) })

                val label = TextView(context).apply { textSize = 14f }
                val pinBtn = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_pin))
                    setPadding(context.dp(10), context.dp(14), context.dp(10), context.dp(14))
                    background = OrbitUi.rippleCard(0x00000000, context.dp(24).toFloat(), p)
                }
                val privateBtn = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_lock))
                    setColorFilter(p.onSurfaceVariant)
                    setPadding(context.dp(10), context.dp(14), context.dp(10), context.dp(14))
                    contentDescription = context.getString(R.string.ws_make_private)
                    background = OrbitUi.rippleCard(0x00000000, context.dp(24).toFloat(), p)
                }
                val sendExternal = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_open_in_new))
                    setColorFilter(p.primary)
                    setPadding(context.dp(10), context.dp(14), context.dp(10), context.dp(14))
                    background = OrbitUi.rippleCard(0x00000000, context.dp(24).toFloat(), p)
                }
                val del = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
                    setColorFilter(p.onSurfaceVariant)
                    setPadding(context.dp(10), context.dp(14), context.dp(10), context.dp(14))
                    contentDescription = context.getString(R.string.ws_delete_item)
                    background = OrbitUi.rippleCard(0x00000000, context.dp(24).toFloat(), p)
                }
                row.addView(label, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
                row.addView(pinBtn, LayoutParams(context.dp(40), context.dp(48)))
                row.addView(privateBtn, LayoutParams(context.dp(40), context.dp(48)))
                row.addView(sendExternal, LayoutParams(context.dp(40), context.dp(48)))
                row.addView(del, LayoutParams(context.dp(40), context.dp(48)))
                itemContainer.addView(row, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))

                val holder = NoteRowHolder(
                    noteId = note.id,
                    container = itemContainer,
                    checkCircle = checkCircle,
                    checkIcon = checkIcon,
                    label = label,
                    pinBtn = pinBtn,
                    privateBtn = privateBtn,
                    sendExternal = sendExternal,
                    deleteBtn = del,
                    attachmentPaths = note.attachmentPaths,
                    boundNote = note
                )

                val toggleSelect = {
                    val cur = holder.boundNote
                    if (!selectionMode) {
                        selectionMode = true
                        selectedIds.clear()
                        selectedIds += cur.id
                    } else if (!selectedIds.remove(cur.id)) {
                        selectedIds += cur.id
                    }
                    render()
                }
                itemContainer.setOnClickListener {
                    val cur = holder.boundNote
                    if (selectionMode) {
                        toggleSelect()
                    } else if (cur.isTask) {
                        onToggleNoteDone(cur.id)
                    } else if (cur.text.isNotBlank()) {
                        context.getSystemService(ClipboardManager::class.java)
                            ?.setPrimaryClip(ClipData.newPlainText("Note", cur.text))
                        Toast.makeText(context, R.string.ws_copied_note, Toast.LENGTH_SHORT).show()
                    } else if (cur.attachmentPaths.isNotEmpty()) {
                        sheet.showAttachmentPreviewSheet(cur, cur.attachmentPaths.first())
                    }
                }
                itemContainer.setOnLongClickListener {
                    OrbitUi.haptic(this, HapticFeedbackConstants.LONG_PRESS)
                    toggleSelect()
                    true
                }
                pinBtn.setOnClickListener {
                    OrbitUi.haptic(pinBtn, HapticFeedbackConstants.KEYBOARD_TAP)
                    val cur = holder.boundNote
                    onToggleNotePinned(cur.id)
                    Toast.makeText(
                        context,
                        if (cur.pinned) "Unpinned from Smartspace" else "Pinned to Smartspace",
                        Toast.LENGTH_SHORT
                    ).show()
                }
                privateBtn.setOnClickListener {
                    OrbitUi.haptic(privateBtn, HapticFeedbackConstants.KEYBOARD_TAP)
                    val cur = holder.boundNote
                    onMakeNotesPrivate(listOf(cur.id))
                    Toast.makeText(context, R.string.ws_moved_to_private_vault, Toast.LENGTH_SHORT).show()
                }
                sendExternal.setOnClickListener {
                    OrbitUi.haptic(sendExternal, HapticFeedbackConstants.KEYBOARD_TAP)
                    val cur = holder.boundNote
                    if (cur.isTask) {
                        ShareHelper.sendToGoogleTasks(context, cur.text, hasAttachments = cur.attachmentPaths.isNotEmpty())
                    } else {
                        val uris = NoteAttachmentStore.toContentUris(context, cur.attachmentPaths)
                        ShareHelper.sendToGoogleKeep(context, cur.text, imageUris = uris)
                    }
                }
                del.setOnClickListener { onDeleteNote(holder.boundNote.id) }

                if (note.attachmentPaths.isNotEmpty()) {
                    val stripScroll = HorizontalScrollView(context).apply {
                        isHorizontalScrollBarEnabled = false
                        overScrollMode = OVER_SCROLL_NEVER
                    }
                    val strip = LinearLayout(context).apply { orientation = HORIZONTAL }
                    holder.strip = strip
                    note.attachmentPaths.forEachIndexed { idx, fileName ->
                        val thumb = FeedNoteEditorSheet.buildRoundedThumbImage(context, p, context.dp(56), context.dp(12))
                        sheet.bindAttachmentThumbnail(thumb, fileName, maxPx = 192)
                        thumb.contentDescription = "Attached photo ${idx + 1}"
                        thumb.setOnClickListener {
                            if (selectionMode) toggleSelect() else sheet.showAttachmentPreviewSheet(holder.boundNote, fileName)
                        }
                        strip.addView(thumb, LayoutParams(context.dp(56), context.dp(56)).apply {
                            if (idx < note.attachmentPaths.lastIndex) marginEnd = context.dp(8)
                        })
                    }
                    stripScroll.addView(strip)
                    itemContainer.addView(stripScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
                }

                bindRowHolder(holder, note, p)
                rowHolders += holder
                listCol.addView(itemContainer)
            }
        }

        if (selectionMode) {
            selectionBar.visibility = VISIBLE
            val selCount = selectedIds.size
            val allSelected = visibleNotes.isNotEmpty() && visibleNotes.all { it.id in selectedIds }
            editSelBtn.visibility = if (selCount == 1) VISIBLE else GONE
            selectAllBtn.text = if (allSelected) "None" else "All"
            privateSelBtn.isEnabled = selCount > 0
            privateSelBtn.alpha = if (selCount > 0) 1f else 0.45f
            privateSelBtn.text = if (selCount > 0) "Private ($selCount)" else "Private"
            keepSelBtn.isEnabled = selCount > 0
            keepSelBtn.alpha = if (selCount > 0) 1f else 0.45f
            keepSelBtn.text = if (selCount > 0) "Keep ($selCount)" else "Keep"
            copySelBtn.isEnabled = selCount > 0
            copySelBtn.alpha = if (selCount > 0) 1f else 0.45f
            shareSelBtn.isEnabled = selCount > 0
            shareSelBtn.alpha = if (selCount > 0) 1f else 0.45f
            shareSelBtn.text = if (selCount > 0) "Share ($selCount)" else "Share"
        } else {
            selectionBar.visibility = GONE
        }
    }

    private class WrapChipLayout(context: Context) : ViewGroup(context) {
        private val spacingPx = (8 * context.resources.displayMetrics.density).roundToInt()

        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            val maxW = MeasureSpec.getSize(widthMeasureSpec).coerceAtLeast(1)
            val availW = (maxW - paddingLeft - paddingRight).coerceAtLeast(1)
            var x = 0
            var y = 0
            var rowH = 0
            val cwSpec = MeasureSpec.makeMeasureSpec(availW, MeasureSpec.AT_MOST)
            val chSpec = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED)
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                child.measure(cwSpec, chSpec)
                val cw = child.measuredWidth
                val ch = child.measuredHeight
                if (x > 0 && x + cw > availW) {
                    x = 0
                    y += rowH + spacingPx
                    rowH = 0
                }
                x += cw + spacingPx
                rowH = maxOf(rowH, ch)
            }
            setMeasuredDimension(maxW, resolveSize(paddingTop + y + rowH + paddingBottom, heightMeasureSpec))
        }

        override fun onLayout(changed: Boolean, l: Int, t: Int, r: Int, b: Int) {
            val availW = (r - l - paddingLeft - paddingRight).coerceAtLeast(1)
            var x = paddingLeft
            var y = paddingTop
            var rowH = 0
            for (i in 0 until childCount) {
                val child = getChildAt(i)
                if (child.visibility == GONE) continue
                val cw = child.measuredWidth
                val ch = child.measuredHeight
                if (x > paddingLeft && x - paddingLeft + cw > availW) {
                    x = paddingLeft
                    y += rowH + spacingPx
                    rowH = 0
                }
                child.layout(x, y, x + cw, y + ch)
                x += cw + spacingPx
                rowH = maxOf(rowH, ch)
            }
        }
    }
}
