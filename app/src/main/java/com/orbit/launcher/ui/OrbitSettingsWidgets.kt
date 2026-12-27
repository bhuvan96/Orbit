package com.orbit.launcher.ui

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.R
import com.orbit.launcher.SettingsSystemHelper
import com.orbit.launcher.apps.ExpressiveIconShapes
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.IconShape
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.SpringPhysics

/**
 * Material 3 Expressive segmented card component builders for Settings sections.
 */
class OrbitSettingsWidgets(
    private val context: Context,
    private val rootCol: LinearLayout,
    private val paletteProvider: () -> OrbitPalette
) {
    private val palette: OrbitPalette get() = paletteProvider()
    private var activeCol: LinearLayout = rootCol

    fun addSectionHeader(title: String) {
        val header = TextView(context).apply {
            text = title.uppercase()
            textSize = 11.5f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.primary)
            setPadding(context.dp(8), context.dp(18), context.dp(8), context.dp(8))
        }
        activeCol.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    /**
     * Adds a collapsible Advanced-settings group header and returns its child container.
     * Child rows stay attached inside a `View.GONE` container when collapsed so search jumps
     * and tag lookups always find every setting immediately with zero re-inflation lag.
     */
    fun addCollapsibleGroup(
        groupId: String,
        title: String,
        subtitle: String,
        expanded: Boolean,
        itemCount: Int,
        onToggle: (Boolean) -> Unit,
        buildChildren: OrbitSettingsWidgets.() -> Unit
    ): LinearLayout {
        var isExpanded = expanded
        val bodyContainer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            tag = "group_body_$groupId"
            visibility = if (isExpanded) View.VISIBLE else View.GONE
        }
        val chipView = TextView(context).apply {
            text = if (isExpanded) "Hide" else "Show ($itemCount)"
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
            background = GradientDrawable().apply {
                cornerRadius = context.dp(16).toFloat()
                setColor(if (isExpanded) palette.primaryContainer else palette.surfaceContainerHighest)
            }
            setTextColor(if (isExpanded) palette.onPrimaryContainer else palette.onSurfaceVariant)
        }
        val headerRow = LinearLayout(context).apply {
            tag = "group_header_$groupId"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
            isClickable = true
            isFocusable = true
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            background = OrbitSurfaces.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = OrbitUi.SegmentPos.SINGLE,
                largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = context.dp(10)
                bottomMargin = context.dp(8)
            }
            setOnClickListener {
                OrbitFeedback.haptic(this, HapticPreset.TAP)
                isExpanded = !isExpanded
                bodyContainer.visibility = if (isExpanded) View.VISIBLE else View.GONE
                chipView.text = if (isExpanded) "Hide" else "Show ($itemCount)"
                chipView.background = GradientDrawable().apply {
                    cornerRadius = context.dp(16).toFloat()
                    setColor(if (isExpanded) palette.primaryContainer else palette.surfaceContainerHighest)
                }
                chipView.setTextColor(if (isExpanded) palette.onPrimaryContainer else palette.onSurfaceVariant)
                onToggle(isExpanded)
            }
        }
        val textCol = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        textCol.addView(TextView(context).apply {
            text = title
            textSize = 14.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        textCol.addView(TextView(context).apply {
            text = subtitle
            textSize = 12f
            setTextColor(palette.onSurfaceVariant)
        })
        headerRow.addView(iconBadge(R.drawable.ic_tune), LinearLayout.LayoutParams(context.dp(36), context.dp(36)).apply {
            marginEnd = context.dp(12)
        })
        headerRow.addView(textCol, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(8)
        })
        headerRow.addView(chipView)

        val previousCol = activeCol
        previousCol.addView(headerRow)
        previousCol.addView(bodyContainer)
        activeCol = bodyContainer
        try {
            buildChildren()
        } finally {
            activeCol = previousCol
        }
        return bodyContainer
    }

    fun addFocusModeCard(
        active: FocusMode,
        pos: OrbitUi.SegmentPos,
        itemId: String? = null,
        onSelectMode: (FocusMode) -> Unit
    ) {
        val card = LinearLayout(context).apply {
            tag = itemId
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(14))
            background = OrbitSurfaces.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
        }
        val labelRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelRow.addView(iconBadge(R.drawable.ic_sparkle), LinearLayout.LayoutParams(context.dp(38), context.dp(38)).apply {
            marginEnd = context.dp(12)
        })
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = context.getString(R.string.settings_active_focus_mode)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        val descView = TextView(context).apply {
            text = FocusModeFilter.description(active)
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        }
        col.addView(descView)
        labelRow.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(labelRow)

        val segRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(10), 0, 0)
        }
        val modes = FocusMode.values()
        var currentActive = active
        val chips = ArrayList<Pair<FocusMode, TextView>>(modes.size)

        fun syncFocusChips(selectedMode: FocusMode) {
            currentActive = selectedMode
            descView.text = FocusModeFilter.description(selectedMode)
            for ((m, chipView) in chips) {
                val selected = m == selectedMode
                chipView.background = OrbitSurfaces.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = context.dp(14).toFloat(),
                    palette = palette
                )
                chipView.setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            }
        }

        modes.forEachIndexed { idx, mode ->
            val chip = TextView(context).apply {
                text = FocusModeFilter.label(mode)
                textSize = 12.5f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(context.dp(8), context.dp(8), context.dp(8), context.dp(8))
                setOnClickListener {
                    if (currentActive == mode) return@setOnClickListener
                    OrbitFeedback.haptic(this, HapticPreset.TAP)
                    onSelectMode(mode)
                    syncFocusChips(mode)
                }
            }
            chips += mode to chip
            segRow.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < modes.lastIndex) marginEnd = context.dp(6)
            })
        }
        syncFocusChips(active)
        card.addView(segRow)
        activeCol.addView(card)
    }

    fun addHubRow(
        iconRes: Int,
        title: String,
        subtitle: String,
        pos: OrbitUi.SegmentPos,
        itemId: String? = null,
        accentPrimary: Boolean = false,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(context).apply {
            tag = itemId
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
            isClickable = true
            isFocusable = true
            setPadding(context.dp(14), context.dp(14), context.dp(14), context.dp(14))
            background = OrbitSurfaces.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = title
            textSize = 15.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        col.addView(TextView(context).apply {
            text = subtitle
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(palette.onSurfaceVariant)
        })
        val chevron = ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_chevron_right))
            setColorFilter(palette.onSurfaceVariant)
        }
        row.addView(iconBadge(iconRes, accentPrimary = accentPrimary), LinearLayout.LayoutParams(context.dp(40), context.dp(40)).apply { marginEnd = context.dp(12) })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(8)
        })
        row.addView(chevron, LinearLayout.LayoutParams(context.dp(20), context.dp(20)))
        activeCol.addView(row)
    }

    fun addGridSizeSelector(
        cols: Int,
        rows: Int,
        pos: OrbitUi.SegmentPos,
        itemId: String? = null,
        onSelectGrid: (Int, Int) -> Unit
    ) {
        val card = LinearLayout(context).apply {
            tag = itemId
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            background = OrbitSurfaces.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
        }
        val labelRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelRow.addView(iconBadge(R.drawable.ic_apps), LinearLayout.LayoutParams(context.dp(38), context.dp(38)).apply {
            marginEnd = context.dp(12)
        })
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = context.getString(R.string.settings_home_grid_size)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        val summaryView = TextView(context).apply {
            text = "Current: ${cols}×${rows} (${cols * rows} slots per screen)"
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        }
        col.addView(summaryView)
        labelRow.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(labelRow)

        val options = listOf(4 to 4, 4 to 5, 5 to 4, 5 to 5)
        val segRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(10), 0, 0)
        }
        var activePair = cols to rows
        val chips = ArrayList<Pair<Pair<Int, Int>, TextView>>(options.size)

        fun syncGridChips(selectedPair: Pair<Int, Int>) {
            activePair = selectedPair
            val (c, r) = selectedPair
            summaryView.text = "Current: ${c}×${r} (${c * r} slots per screen)"
            for ((opt, chipView) in chips) {
                val selected = opt == selectedPair
                chipView.background = OrbitSurfaces.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = context.dp(14).toFloat(),
                    palette = palette
                )
                chipView.setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            }
        }

        options.forEachIndexed { idx, opt ->
            val (c, r) = opt
            val chip = TextView(context).apply {
                text = "${c}×${r}"
                textSize = 13f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(context.dp(10), context.dp(8), context.dp(10), context.dp(8))
                setOnClickListener {
                    if (activePair == opt) return@setOnClickListener
                    OrbitFeedback.haptic(this, HapticPreset.TAP)
                    onSelectGrid(c, r)
                    syncGridChips(opt)
                }
            }
            chips += opt to chip
            segRow.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < options.lastIndex) marginEnd = context.dp(6)
            })
        }
        syncGridChips(activePair)
        card.addView(segRow)
        activeCol.addView(card)
    }

    fun addIconShapePicker(
        active: IconShape,
        pos: OrbitUi.SegmentPos,
        itemId: String? = null,
        onSelectShape: (IconShape) -> Unit
    ) {
        val card = LinearLayout(context).apply {
            tag = itemId
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(14))
            background = OrbitSurfaces.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
        }
        val labelRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelRow.addView(iconBadge(R.drawable.ic_apps), LinearLayout.LayoutParams(context.dp(38), context.dp(38)).apply {
            marginEnd = context.dp(12)
        })
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = context.getString(R.string.settings_material_3_expressive_icon_shape)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        val summaryView = TextView(context).apply {
            text = "Selected: ${SettingsSystemHelper.iconShapeLabel(active)}"
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        }
        col.addView(summaryView)
        labelRow.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(labelRow)

        val shapes = IconShape.values()
        var currentActive = active
        val tileRefs = ArrayList<Triple<IconShape, LinearLayout, Pair<ImageView, TextView>>>(shapes.size)

        fun syncShapeTiles(selectedShape: IconShape) {
            currentActive = selectedShape
            summaryView.text = "Selected: ${SettingsSystemHelper.iconShapeLabel(selectedShape)}"
            for ((shape, container, views) in tileRefs) {
                val (previewView, titleView) = views
                val selected = shape == selectedShape
                container.background = OrbitSurfaces.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = context.dp(16).toFloat(),
                    palette = palette,
                    strokeColor = if (selected) palette.primary else 0,
                    strokePx = if (selected) context.dp(1) else 0
                )
                previewView.setImageDrawable(
                    ExpressiveIconShapes.previewDrawable(
                        shape = shape,
                        fillColor = if (selected) palette.primary else ((0x38 shl 24) or (palette.primary and 0x00FFFFFF)),
                        strokeColor = if (selected) palette.onPrimaryContainer else palette.outlineVariant,
                        strokeWidthPx = context.dp(1).toFloat()
                    )
                )
                titleView.setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
            }
        }

        for (rowStart in shapes.indices step 3) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, context.dp(10), 0, 0)
            }
            for (c in 0 until 3) {
                val idx = rowStart + c
                if (idx >= shapes.size) break
                val shape = shapes[idx]
                val preview = ImageView(context)
                val label = TextView(context).apply {
                    text = SettingsSystemHelper.iconShapeLabel(shape)
                    textSize = 11.5f
                    maxLines = 1
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                val tile = LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER
                    setPadding(context.dp(8), context.dp(10), context.dp(8), context.dp(8))
                    addView(preview, LinearLayout.LayoutParams(context.dp(30), context.dp(30)).apply { bottomMargin = context.dp(6) })
                    addView(label)
                    setOnClickListener {
                        if (currentActive == shape) return@setOnClickListener
                        OrbitFeedback.haptic(this, HapticPreset.TAP)
                        scaleX = 0.93f
                        scaleY = 0.93f
                        SpringPhysics.releaseBounce(this)
                        onSelectShape(shape)
                        syncShapeTiles(shape)
                    }
                }
                tileRefs += Triple(shape, tile, preview to label)
                row.addView(tile, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (c < 2) marginEnd = context.dp(8)
                })
            }
            card.addView(row)
        }
        syncShapeTiles(active)
        activeCol.addView(card)
    }

    fun addDockSearchActionPicker(
        active: DockSearchAction,
        pos: OrbitUi.SegmentPos,
        itemId: String? = null,
        onSelectAction: (DockSearchAction) -> Unit
    ) {
        val card = LinearLayout(context).apply {
            tag = itemId
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(14))
            background = OrbitSurfaces.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
        }
        val labelRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        labelRow.addView(iconBadge(R.drawable.ic_search), LinearLayout.LayoutParams(context.dp(38), context.dp(38)).apply {
            marginEnd = context.dp(12)
        })
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = context.getString(R.string.settings_dock_search_shortcut_chip)
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        val summaryView = TextView(context).apply {
            text = "Quick action inside Dock search bar: ${SettingsSystemHelper.dockActionLabel(active)}"
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        }
        col.addView(summaryView)
        labelRow.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(labelRow)

        val actions = DockSearchAction.values()
        var currentActive = active
        val chipRefs = ArrayList<Triple<DockSearchAction, LinearLayout, Pair<ImageView, TextView>>>(actions.size)

        fun syncActionChips(selectedAction: DockSearchAction) {
            currentActive = selectedAction
            summaryView.text = "Quick action inside Dock search bar: ${SettingsSystemHelper.dockActionLabel(selectedAction)}"
            for ((act, container, views) in chipRefs) {
                val (iv, tv) = views
                val selected = act == selectedAction
                container.background = OrbitSurfaces.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = context.dp(14).toFloat(),
                    palette = palette
                )
                val fg = if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant
                iv.setColorFilter(fg)
                tv.setTextColor(fg)
            }
        }

        for (rowStart in actions.indices step 3) {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, context.dp(8), 0, 0)
            }
            for (c in 0 until 3) {
                val idx = rowStart + c
                if (idx >= actions.size) break
                val action = actions[idx]
                val iv = ImageView(context).apply {
                    setImageDrawable(ContextCompat.getDrawable(context, SettingsSystemHelper.dockActionIconRes(action)))
                }
                val tv = TextView(context).apply {
                    text = SettingsSystemHelper.dockActionLabel(action)
                    textSize = 11.5f
                    maxLines = 1
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                }
                val chip = LinearLayout(context).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER
                    setPadding(context.dp(8), context.dp(9), context.dp(8), context.dp(9))
                    addView(iv, LinearLayout.LayoutParams(context.dp(15), context.dp(15)).apply { marginEnd = context.dp(5) })
                    addView(tv)
                    setOnClickListener {
                        if (currentActive == action) return@setOnClickListener
                        OrbitFeedback.haptic(this, HapticPreset.TAP)
                        onSelectAction(action)
                        syncActionChips(action)
                    }
                }
                chipRefs += Triple(action, chip, iv to tv)
                row.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (c < 2) marginEnd = context.dp(6)
                })
            }
            card.addView(row)
        }
        syncActionChips(active)
        activeCol.addView(card)
    }

    fun addSwitch(
        iconRes: Int,
        title: String,
        subtitle: String,
        checked: Boolean,
        pos: OrbitUi.SegmentPos,
        itemId: String? = null,
        onChange: (Boolean) -> Unit
    ): MaterialSwitch {
        val row = LinearLayout(context).apply {
            tag = itemId
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            background = OrbitSurfaces.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = title
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        col.addView(TextView(context).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        })

        val sw = MaterialSwitch(context).apply {
            tag = itemId?.let { "switch_$it" }
            isChecked = checked
            setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        }
        row.setOnClickListener { sw.toggle() }
        row.addView(iconBadge(iconRes), LinearLayout.LayoutParams(context.dp(38), context.dp(38)).apply { marginEnd = context.dp(12) })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(8)
        })
        row.addView(sw)
        activeCol.addView(row)
        return sw
    }

    fun addActionRow(
        iconRes: Int,
        title: String,
        subtitle: String,
        chipText: String,
        chipAccent: Boolean = true,
        pos: OrbitUi.SegmentPos,
        itemId: String? = null,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(context).apply {
            tag = itemId
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(OrbitSpacing.MIN_TOUCH_DP)
            isClickable = true
            isFocusable = true
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            background = OrbitSurfaces.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(OrbitRadii.CARD_OUTER).toFloat(),
                smallPx = context.dp(OrbitRadii.CARD_INNER).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(pos)
            setOnClickListener { onClick() }
        }
        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = title
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        col.addView(TextView(context).apply {
            text = subtitle
            textSize = 12.5f
            setTextColor(palette.onSurfaceVariant)
        })

        val chip = TextView(context).apply {
            text = chipText
            textSize = 12.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
            background = GradientDrawable().apply {
                cornerRadius = context.dp(16).toFloat()
                setColor(if (chipAccent) palette.primaryContainer else palette.surfaceContainerHighest)
            }
            setTextColor(if (chipAccent) palette.onPrimaryContainer else palette.onSurfaceVariant)
        }
        row.addView(iconBadge(iconRes), LinearLayout.LayoutParams(context.dp(38), context.dp(38)).apply { marginEnd = context.dp(12) })
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(8)
        })
        row.addView(chip)
        activeCol.addView(row)
    }

    private fun iconBadge(iconRes: Int, accentPrimary: Boolean = false): FrameLayout {
        val badge = FrameLayout(context).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (accentPrimary) palette.primaryContainer else palette.surfaceContainerHighest)
            }
        }
        val icon = ImageView(context).apply {
            setImageDrawable(ContextCompat.getDrawable(context, iconRes))
            setColorFilter(if (accentPrimary) palette.onPrimaryContainer else palette.primary)
        }
        badge.addView(icon, FrameLayout.LayoutParams(context.dp(19), context.dp(19), Gravity.CENTER))
        return badge
    }

    private fun rowLp(pos: OrbitUi.SegmentPos) = LinearLayout.LayoutParams(
        ViewGroup.LayoutParams.MATCH_PARENT,
        ViewGroup.LayoutParams.WRAP_CONTENT
    ).apply {
        bottomMargin = if (pos == OrbitUi.SegmentPos.BOTTOM || pos == OrbitUi.SegmentPos.SINGLE) context.dp(8) else context.dp(2)
    }
}
