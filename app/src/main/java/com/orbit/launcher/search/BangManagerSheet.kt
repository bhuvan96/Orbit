package com.orbit.launcher.search

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import com.orbit.launcher.R
import com.orbit.launcher.core.CustomAppBang
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitStore
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp
import java.util.Locale
import java.util.UUID

/**
 * Material 3 bottom sheet for creating, editing, and deleting custom `!prefix` / `prefix `
 * Command Palette bangs (stored 100% locally in [OrbitStore]).
 */
object BangManagerSheet {

    fun show(context: Context, palette: OrbitPalette, store: OrbitStore) {
        lateinit var listContainer: LinearLayout
        lateinit var prefixInput: EditText
        lateinit var labelInput: EditText
        lateinit var urlInput: EditText
        lateinit var packageInput: EditText
        lateinit var saveBtn: TextView
        var editingId: String? = null

        val sheet = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = "Custom Search Bangs",
            subtitle = "Type e.g. \"gh orbit\" or \"!gh orbit\" to jump straight to a URL template ({q} or %s)."
        ) { _, col ->
            fun inputBg(): GradientDrawable = GradientDrawable().apply {
                cornerRadius = context.dp(14).toFloat()
                setColor(palette.surfaceContainerHighest)
                setStroke(context.dp(1), (0x33 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
            }

            val topRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
            }
            prefixInput = EditText(context).apply {
                hint = "Prefix (e.g. gh)"
                textSize = 14f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                background = inputBg()
            }
            labelInput = EditText(context).apply {
                hint = "Label (e.g. GitHub)"
                textSize = 14f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                background = inputBg()
            }
            topRow.addView(
                prefixInput,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = context.dp(8)
                }
            )
            topRow.addView(
                labelInput,
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            )
            col.addView(
                topRow,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(8) }
            )

            urlInput = EditText(context).apply {
                hint = "https://github.com/search?q={q}"
                textSize = 14f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                background = inputBg()
            }
            col.addView(
                urlInput,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(8) }
            )

            packageInput = EditText(context).apply {
                hint = "Preferred app package (optional)"
                textSize = 13.5f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(context.dp(12), context.dp(10), context.dp(12), context.dp(10))
                background = inputBg()
            }
            col.addView(
                packageInput,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(10) }
            )

            saveBtn = TextView(context).apply {
                text = "Save Custom Bang"
                textSize = 14f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(palette.onPrimaryContainer)
                background = OrbitUi.rippleCard(palette.primaryContainer, context.dp(16).toFloat(), palette)
                setPadding(context.dp(16), context.dp(12), context.dp(16), context.dp(12))
                minHeight = context.dp(48)
            }

            listContainer = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }

            fun resetEditor() {
                editingId = null
                prefixInput.setText("")
                labelInput.setText("")
                urlInput.setText("")
                packageInput.setText("")
                saveBtn.text = "Save Custom Bang"
            }

            fun renderList() {
                listContainer.removeAllViews()
                val bangs = store.prefs.value.customAppBangs
                if (bangs.isEmpty()) {
                    listContainer.addView(
                        TextView(context).apply {
                            text = "No custom bangs yet. Built-ins include yt, maps, gpt, amz, wa, wiki, sp, and r."
                            textSize = 13f
                            setTextColor(palette.onSurfaceVariant)
                            setPadding(context.dp(4), context.dp(8), context.dp(4), context.dp(4))
                        }
                    )
                    return
                }
                for (bang in bangs) {
                    val row = LinearLayout(context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(context.dp(12), context.dp(8), context.dp(4), context.dp(8))
                        background = OrbitUi.rippleCard(palette.surface, context.dp(16).toFloat(), palette)
                        setOnClickListener {
                            OrbitUi.haptic(it, HapticPreset.TAP)
                            editingId = bang.id
                            prefixInput.setText(bang.prefix)
                            labelInput.setText(bang.label)
                            urlInput.setText(bang.urlTemplate)
                            packageInput.setText(bang.preferredPackage.orEmpty())
                            saveBtn.text = "Update !${bang.prefix}"
                        }
                    }
                    val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
                    textCol.addView(
                        TextView(context).apply {
                            text = "!${bang.prefix}  •  ${bang.label}"
                            textSize = 13.5f
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                            setTextColor(palette.onSurface)
                        }
                    )
                    textCol.addView(
                        TextView(context).apply {
                            text = bang.urlTemplate
                            textSize = 12f
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(palette.onSurfaceVariant)
                        }
                    )
                    row.addView(
                        textCol,
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    )

                    val delWrap = FrameLayout(context).apply {
                        minimumWidth = context.dp(48)
                        minimumHeight = context.dp(48)
                        isClickable = true
                        isFocusable = true
                        contentDescription = "Delete bang !${bang.prefix}"
                        setOnClickListener {
                            OrbitUi.haptic(it, HapticPreset.TICK)
                            store.deleteCustomBang(bang.id)
                            if (editingId == bang.id) resetEditor()
                            renderList()
                        }
                    }
                    val delIcon = ImageView(context).apply {
                        setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_delete))
                        setColorFilter(palette.onSurfaceVariant)
                        isDuplicateParentStateEnabled = true
                    }
                    delWrap.addView(
                        delIcon,
                        FrameLayout.LayoutParams(context.dp(18), context.dp(18), Gravity.CENTER)
                    )
                    row.addView(delWrap, LinearLayout.LayoutParams(context.dp(48), context.dp(48)))

                    listContainer.addView(
                        row,
                        LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = context.dp(6) }
                    )
                }
            }

            saveBtn.setOnClickListener {
                val cleanPrefix = prefixInput.text?.toString().orEmpty()
                    .trim()
                    .removePrefix("!")
                    .lowercase(Locale.US)
                val cleanLabel = labelInput.text?.toString().orEmpty().trim()
                val cleanUrl = urlInput.text?.toString().orEmpty().trim()
                val cleanPkg = packageInput.text?.toString().orEmpty().trim().takeIf { it.isNotEmpty() }

                if (cleanPrefix.length !in 1..16 || !cleanPrefix.all { it in 'a'..'z' || it in '0'..'9' }) {
                    Toast.makeText(
                        context,
                        "Prefix must be 1–16 letters or digits (e.g. gh)",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                if (!AppBangRegistry.isSafeBangUrlTemplate(cleanUrl)) {
                    Toast.makeText(
                        context,
                        "Use https://, http://, geo:, mailto:, or tel: URL",
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }

                OrbitUi.haptic(it, HapticPreset.CONFIRM)
                store.upsertCustomBang(
                    CustomAppBang(
                        id = editingId ?: UUID.randomUUID().toString(),
                        prefix = cleanPrefix,
                        label = cleanLabel.ifEmpty { cleanPrefix },
                        urlTemplate = cleanUrl,
                        preferredPackage = cleanPkg
                    )
                )
                resetEditor()
                renderList()
            }

            col.addView(
                saveBtn,
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = context.dp(12) }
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
