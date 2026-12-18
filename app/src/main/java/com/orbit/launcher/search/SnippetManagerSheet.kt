package com.orbit.launcher.search

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.TextSnippet
import kotlin.math.roundToInt

/**
 * Material 3 bottom sheet for creating, editing, copying, and deleting reusable `;trigger`
 * Command Palette text snippets (stored 100% locally in [OrbitStore]).
 */
object SnippetManagerSheet {

    fun show(context: Context, palette: OrbitPalette, store: OrbitStore) {
        val density = context.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).roundToInt()

        lateinit var listContainer: LinearLayout
        lateinit var triggerInput: EditText
        lateinit var labelInput: EditText
        lateinit var bodyInput: EditText
        var editingId: String? = null
        lateinit var saveBtn: TextView

        val sheet = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Text Snippets",
            subtitle = "Type ;trigger in Command Palette to copy in 1 tap"
        ) { dialog, col ->
            fun inputBg(): GradientDrawable = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(palette.surfaceContainerHighest)
                setStroke(dp(1), (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
            }

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            triggerInput = EditText(context).apply {
                hint = ";trigger (e.g. zoom)"
                textSize = 14f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = inputBg()
            }
            labelInput = EditText(context).apply {
                hint = "Label (optional)"
                textSize = 14f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = inputBg()
            }
            topRow.addView(triggerInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8)
            })
            topRow.addView(labelInput, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            col.addView(topRow, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            })

            bodyInput = EditText(context).apply {
                hint = "Expanded text to copy…"
                textSize = 14f
                minLines = 2
                maxLines = 4
                gravity = Gravity.TOP or Gravity.START
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(12), dp(10), dp(12), dp(10))
                background = inputBg()
            }
            col.addView(bodyInput, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(10)
            })

            saveBtn = TextView(context).apply {
                text = "Save Snippet"
                textSize = 14f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(palette.primaryContainer, dp(16).toFloat(), palette)
                setPadding(dp(16), dp(12), dp(16), dp(12))
                minHeight = dp(48)
            }

            listContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }

            fun renderList() {
                listContainer.removeAllViews()
                val snippets = store.snippets.value
                if (snippets.isEmpty()) {
                    val empty = TextView(context).apply {
                        text = "No snippets saved yet. Add one above (e.g. ;email, ;addr, ;zoom)."
                        textSize = 13f
                        setTextColor(palette.onSurfaceVariant)
                        setPadding(dp(4), dp(8), dp(4), dp(4))
                    }
                    listContainer.addView(empty)
                    return
                }
                for (snip in snippets) {
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(12), dp(8), dp(4), dp(8))
                        background = OrbitUi.rippleCard(palette.surface, dp(16).toFloat(), palette)
                        setOnClickListener {
                            OrbitUi.haptic(it, HapticPreset.TAP)
                            context.getSystemService(ClipboardManager::class.java)
                                ?.setPrimaryClip(ClipData.newPlainText(snip.label, snip.body))
                            Toast.makeText(context, "Copied ;${snip.trigger}", Toast.LENGTH_SHORT).show()
                        }
                        setOnLongClickListener {
                            editingId = snip.id
                            triggerInput.setText(snip.trigger)
                            labelInput.setText(snip.label)
                            bodyInput.setText(snip.body)
                            saveBtn.text = "Update ;${snip.trigger}"
                            true
                        }
                    }
                    val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    val title = TextView(context).apply {
                        text = ";${snip.trigger}  •  ${snip.label}"
                        textSize = 13.5f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setTextColor(palette.onSurface)
                    }
                    val body = TextView(context).apply {
                        text = snip.body
                        textSize = 12f
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(palette.onSurfaceVariant)
                    }
                    textCol.addView(title)
                    textCol.addView(body)
                    row.addView(textCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

                    val delWrap = FrameLayout(context).apply {
                        minimumWidth = dp(48)
                        minimumHeight = dp(48)
                        isClickable = true
                        isFocusable = true
                        contentDescription = "Delete snippet ;${snip.trigger}"
                        setOnClickListener {
                            OrbitUi.haptic(it, HapticPreset.TICK)
                            store.deleteSnippet(snip.id)
                            if (editingId == snip.id) {
                                editingId = null
                                saveBtn.text = "Save Snippet"
                            }
                            renderList()
                        }
                    }
                    val delIcon = ImageView(context).apply {
                        setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_delete))
                        setColorFilter(palette.onSurfaceVariant)
                        isDuplicateParentStateEnabled = true
                    }
                    delWrap.addView(delIcon, FrameLayout.LayoutParams(dp(18), dp(18), Gravity.CENTER))
                    row.addView(delWrap, LinearLayout.LayoutParams(dp(48), dp(48)))

                    listContainer.addView(
                        row,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(6) }
                    )
                }
            }

            saveBtn.setOnClickListener {
                val trig = triggerInput.text?.toString()?.trim().orEmpty()
                val lbl = labelInput.text?.toString()?.trim().orEmpty()
                val body = bodyInput.text?.toString()?.trim().orEmpty()
                if (trig.isEmpty() || body.isEmpty()) {
                    Toast.makeText(context, "Enter a trigger and text body", Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                store.upsertSnippet(trig, lbl, body, existingId = editingId)
                editingId = null
                triggerInput.setText("")
                labelInput.setText("")
                bodyInput.setText("")
                saveBtn.text = "Save Snippet"
                renderList()
            }

            col.addView(
                saveBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(12) }
            )
            col.addView(
                listContainer,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
            )
            renderList()
        }
        sheet.show()
    }
}
