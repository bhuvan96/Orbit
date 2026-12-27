package com.orbit.launcher.workspace

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.R
import com.orbit.launcher.apps.AppEntry
import com.orbit.launcher.apps.IconPipeline
import com.orbit.launcher.core.AppKey
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.ui.OrbitUi
import kotlin.math.roundToInt

/**
 * Searchable visual Material 3 Expressive BottomSheet app picker.
 * Renders a 4-column visual icon grid for multi-select pickers (with check badges and
 * subtle page-status pills) and a clean list layout for single-select pickers.
 */
object AppPickerSheet {

    fun show(
        context: Context,
        title: String,
        actionLabel: String,
        apps: List<AppEntry>,
        iconPipeline: IconPipeline,
        showTitleInput: Boolean = false,
        initialTitle: String = "",
        excludeKeys: Set<AppKey> = emptySet(),
        preselectedKeys: Set<AppKey> = emptySet(),
        statusLabels: Map<AppKey, String> = emptyMap(),
        allowEmptyConfirm: Boolean = false,
        minSelection: Int = 1,
        singleSelect: Boolean = false,
        useVisualGrid: Boolean = !singleSelect,
        headerActionLabel: String? = null,
        onHeaderAction: (() -> Unit)? = null,
        confirmLabelProvider: ((selected: Set<AppKey>) -> String)? = null,
        onConfirm: (selectedTitle: String, picked: List<AppKey>) -> Unit
    ) {
        val palette = OrbitTheme.resolve(context)
        fun dp(v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()
        val effectiveMin = if (allowEmptyConfirm) 0 else minSelection.coerceAtLeast(1)

        val eligibleApps = apps
            .filter { it.key !in excludeKeys }
            .sortedBy { it.normalizedLabel }
        val selected = LinkedHashSet<AppKey>().apply {
            addAll(preselectedKeys.filter { it !in excludeKeys })
        }

        val sheet = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = title,
            subtitle = when {
                eligibleApps.isEmpty() -> "No apps available"
                singleSelect -> "Tap an app to assign"
                effectiveMin > 1 -> "Select at least $effectiveMin apps"
                else -> "Tap apps to select"
            },
            scrollable = false
        ) { dialog, contentCol ->
            var folderTitleInput: EditText? = null
            if (showTitleInput) {
                val edit = EditText(context).apply {
                    hint = context.getString(R.string.ws_folder_name_e_g_finance_social)
                    setText(initialTitle)
                    setSelection(initialTitle.length)
                    textSize = 15f
                    isSingleLine = true
                    setTextColor(palette.onSurface)
                    setHintTextColor(palette.onSurfaceVariant)
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    background = GradientDrawable().apply {
                        cornerRadius = dp(18).toFloat()
                        setColor(palette.surfaceContainerHighest)
                    }
                }
                folderTitleInput = edit
                contentCol.addView(
                    edit,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                )
            }

            if (!headerActionLabel.isNullOrBlank() && onHeaderAction != null) {
                val actionChip = TextView(context).apply {
                    text = headerActionLabel
                    textSize = 13.5f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setTextColor(palette.onPrimaryContainer)
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    background = OrbitUi.rippleCard(palette.primaryContainer, dp(16).toFloat(), palette)
                    setOnClickListener {
                        OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                        dialog.dismiss()
                        onHeaderAction()
                    }
                }
                contentCol.addView(
                    actionChip,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = dp(8) }
                )
            }

            val searchBox = EditText(context).apply {
                hint = context.getString(R.string.ws_search_apps)
                textSize = 15f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(16), dp(11), dp(16), dp(11))
                background = GradientDrawable().apply {
                    cornerRadius = dp(18).toFloat()
                    setColor(palette.surfaceContainerHighest)
                }
            }
            contentCol.addView(
                searchBox,
                LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = dp(10) }
            )

            val confirmBtn = TextView(context).apply {
                gravity = Gravity.CENTER
                textSize = 15f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(dp(16), dp(13), dp(16), dp(13))
            }

            fun refreshConfirmButton() {
                val count = selected.size
                val enabled = count >= effectiveMin
                confirmBtn.isEnabled = enabled
                confirmBtn.alpha = if (enabled) 1f else 0.45f
                confirmBtn.text = confirmLabelProvider?.invoke(selected)
                    ?: if (effectiveMin > 1 && count < effectiveMin) {
                        "$actionLabel ($count/$effectiveMin)"
                    } else if (count > 0) {
                        "$actionLabel ($count)"
                    } else {
                        actionLabel
                    }
                confirmBtn.background = OrbitUi.rippleCard(
                    fillColor = if (enabled) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = dp(20).toFloat(),
                    palette = palette
                )
                confirmBtn.setTextColor(
                    if (enabled) palette.onPrimaryContainer else palette.onSurfaceVariant
                )
            }
            refreshConfirmButton()

            var filtered: List<AppEntry> = eligibleApps
            val recycler = RecyclerView(context).apply {
                layoutManager = if (useVisualGrid) {
                    GridLayoutManager(context, 4)
                } else {
                    LinearLayoutManager(context)
                }
                overScrollMode = View.OVER_SCROLL_NEVER
            }

            val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount(): Int = filtered.size

                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    if (useVisualGrid) {
                        val cell = LinearLayout(parent.context).apply {
                            orientation = LinearLayout.VERTICAL
                            gravity = Gravity.CENTER_HORIZONTAL
                            setPadding(dp(6), dp(10), dp(6), dp(10))
                            layoutParams = RecyclerView.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            ).apply {
                                setMargins(dp(4), dp(4), dp(4), dp(4))
                            }
                        }
                        val iconBox = FrameLayout(parent.context)
                        val icon = ImageView(parent.context).apply {
                            scaleType = ImageView.ScaleType.FIT_CENTER
                        }
                        val checkCircle = FrameLayout(parent.context)
                        val checkIcon = ImageView(parent.context).apply {
                            setImageDrawable(ContextCompat.getDrawable(parent.context, R.drawable.ic_check))
                        }
                        checkCircle.addView(checkIcon, FrameLayout.LayoutParams(dp(13), dp(13), Gravity.CENTER))

                        iconBox.addView(icon, FrameLayout.LayoutParams(dp(50), dp(50), Gravity.CENTER))
                        iconBox.addView(
                            checkCircle,
                            FrameLayout.LayoutParams(dp(22), dp(22), Gravity.TOP or Gravity.END)
                        )

                        val label = TextView(parent.context).apply {
                            textSize = 11.5f
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        }
                        val statusPill = TextView(parent.context).apply {
                            textSize = 9.5f
                            gravity = Gravity.CENTER
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            visibility = View.GONE
                            setPadding(dp(6), dp(1), dp(6), dp(1))
                        }
                        cell.addView(iconBox, LinearLayout.LayoutParams(dp(58), dp(54)))
                        cell.addView(label, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(4)
                        })
                        cell.addView(statusPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            topMargin = dp(2)
                        })
                        return object : RecyclerView.ViewHolder(cell) {}
                    }

                    val row = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(dp(12), dp(9), dp(12), dp(9))
                        layoutParams = RecyclerView.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        ).apply { bottomMargin = dp(3) }
                    }
                    val icon = ImageView(parent.context)
                    val textCol = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.VERTICAL
                    }
                    val label = TextView(parent.context).apply {
                        textSize = 15f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    }
                    val subLabel = TextView(parent.context).apply {
                        textSize = 11.5f
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        visibility = View.GONE
                    }
                    textCol.addView(label)
                    textCol.addView(subLabel)
                    val checkCircle = FrameLayout(parent.context)
                    val checkIcon = ImageView(parent.context).apply {
                        setImageDrawable(ContextCompat.getDrawable(parent.context, R.drawable.ic_check))
                    }
                    checkCircle.addView(checkIcon, FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER))

                    row.addView(icon, LinearLayout.LayoutParams(dp(40), dp(40)).apply { marginEnd = dp(12) })
                    row.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                    row.addView(checkCircle, LinearLayout.LayoutParams(dp(26), dp(26)).apply { marginStart = dp(10) })
                    return object : RecyclerView.ViewHolder(row) {}
                }

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    val app = filtered[position]
                    val isPicked = app.key in selected
                    val status = statusLabels[app.key]

                    if (useVisualGrid) {
                        val cell = holder.itemView as LinearLayout
                        val iconBox = cell.getChildAt(0) as FrameLayout
                        val icon = iconBox.getChildAt(0) as ImageView
                        val checkCircle = iconBox.getChildAt(1) as FrameLayout
                        val checkIcon = checkCircle.getChildAt(0) as ImageView
                        val label = cell.getChildAt(1) as TextView
                        val statusPill = cell.getChildAt(2) as TextView

                        cell.background = OrbitUi.rippleCard(
                            fillColor = if (isPicked) (0x2A shl 24) or (palette.primary and 0x00FFFFFF) else 0x00000000,
                            radiusPx = dp(18).toFloat(),
                            palette = palette,
                            strokeColor = if (isPicked) palette.primary else 0x00000000,
                            strokePx = if (isPicked) dp(1) else 0
                        )
                        iconPipeline.bind(icon, app, dp(50))
                        label.text = app.label
                        label.setTextColor(palette.onSurface)

                        if (!status.isNullOrBlank()) {
                            statusPill.visibility = View.VISIBLE
                            statusPill.text = status
                            statusPill.setTextColor(palette.primary)
                            statusPill.background = GradientDrawable().apply {
                                cornerRadius = dp(8).toFloat()
                                setColor((0x22 shl 24) or (palette.primary and 0x00FFFFFF))
                            }
                        } else {
                            statusPill.visibility = View.GONE
                        }

                        checkCircle.visibility = if (isPicked) View.VISIBLE else View.GONE
                        checkCircle.background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setColor(palette.primary)
                        }
                        checkIcon.setColorFilter(palette.onPrimary)

                        cell.setOnClickListener {
                            OrbitUi.haptic(cell, HapticFeedbackConstants.CLOCK_TICK)
                            if (singleSelect) {
                                dialog.dismiss()
                                onConfirm("", listOf(app.key))
                                return@setOnClickListener
                            }
                            if (app.key in selected) selected.remove(app.key) else selected.add(app.key)
                            notifyItemChanged(holder.bindingAdapterPosition)
                            refreshConfirmButton()
                        }
                        return
                    }

                    val row = holder.itemView as LinearLayout
                    val icon = row.getChildAt(0) as ImageView
                    val textCol = row.getChildAt(1) as LinearLayout
                    val label = textCol.getChildAt(0) as TextView
                    val subLabel = textCol.getChildAt(1) as TextView
                    val checkCircle = row.getChildAt(2) as FrameLayout
                    val checkIcon = checkCircle.getChildAt(0) as ImageView

                    val pos = OrbitUi.SegmentPos.forIndex(position, filtered.size)
                    row.background = OrbitUi.segmentedCard(
                        fillColor = if (isPicked) (0x24 shl 24) or (palette.primary and 0x00FFFFFF) else palette.surfaceContainerHighest,
                        pos = pos,
                        largePx = dp(20).toFloat(),
                        smallPx = dp(6).toFloat(),
                        palette = palette
                    )

                    iconPipeline.bind(icon, app, dp(40))
                    label.text = app.label
                    label.setTextColor(palette.onSurface)

                    if (!status.isNullOrBlank()) {
                        subLabel.visibility = View.VISIBLE
                        subLabel.text = status
                        subLabel.setTextColor(palette.primary)
                    } else {
                        subLabel.visibility = View.GONE
                    }

                    checkCircle.background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        if (isPicked) {
                            setColor(palette.primaryContainer)
                        } else {
                            setColor(0x00000000)
                            setStroke(dp(1), palette.outlineVariant)
                        }
                    }
                    checkIcon.visibility = if (isPicked) View.VISIBLE else View.INVISIBLE
                    checkIcon.setColorFilter(palette.onPrimaryContainer)

                    row.setOnClickListener {
                        if (singleSelect) {
                            dialog.dismiss()
                            onConfirm("", listOf(app.key))
                            return@setOnClickListener
                        }
                        if (app.key in selected) {
                            selected.remove(app.key)
                        } else {
                            selected.add(app.key)
                        }
                        notifyItemChanged(holder.bindingAdapterPosition)
                        refreshConfirmButton()
                    }
                }
            }
            recycler.adapter = adapter

            searchBox.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    val q = s?.toString()?.trim()?.lowercase().orEmpty()
                    filtered = if (q.isEmpty()) eligibleApps else {
                        eligibleApps.filter { it.normalizedLabel.contains(q) }
                    }
                    adapter.notifyDataSetChanged()
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })

            val maxListHeight = (context.resources.displayMetrics.heightPixels * 0.44f).roundToInt()
            contentCol.addView(
                recycler,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxListHeight).apply {
                    bottomMargin = dp(12)
                }
            )

            if (!singleSelect) {
                confirmBtn.setOnClickListener {
                    if (selected.size < effectiveMin) return@setOnClickListener
                    val finalTitle = folderTitleInput?.text?.toString()?.trim()?.ifEmpty { "Folder" } ?: "Folder"
                    val pickedList = selected.toList()
                    dialog.dismiss()
                    onConfirm(finalTitle, pickedList)
                }
                contentCol.addView(
                    confirmBtn,
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                )
            }
        }
        sheet.show()
    }
}
