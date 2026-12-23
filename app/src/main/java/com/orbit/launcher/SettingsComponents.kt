package com.orbit.launcher

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch
import com.orbit.launcher.apps.ExpressiveIconShapes
import com.orbit.launcher.billing.DebugEntitlementOverride
import com.orbit.launcher.billing.ProEntitlementState
import com.orbit.launcher.billing.ProTier
import com.orbit.launcher.core.DockSearchAction
import com.orbit.launcher.core.FocusMode
import com.orbit.launcher.core.FocusModeFilter
import com.orbit.launcher.core.HapticPreset
import com.orbit.launcher.core.IconShape
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.SpringPhysics
import com.orbit.launcher.ui.dp

/**
 * Material 3 Expressive segmented card component builders for SettingsActivity.
 */
internal class SettingsComponents(
    private val context: Context,
    private val contentCol: LinearLayout,
    private val paletteProvider: () -> OrbitPalette
) {
    private val palette: OrbitPalette get() = paletteProvider()

    fun addSectionHeader(title: String) {
        val header = TextView(context).apply {
            text = title.uppercase()
            textSize = 11.5f
            letterSpacing = 0.08f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.primary)
            setPadding(context.dp(8), context.dp(18), context.dp(8), context.dp(8))
        }
        contentCol.addView(
            header,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    fun addProHubCard(
        entitlement: ProEntitlementState,
        itemId: String = "hub_pro_card",
        onClick: () -> Unit
    ) {
        val isPro = entitlement.isPro
        val fillColor = if (isPro) palette.surfaceContainerHigh else palette.primaryContainer
        val titleColor = if (isPro) palette.onSurface else palette.onPrimaryContainer
        val subColor = if (isPro) palette.onSurfaceVariant else palette.onPrimaryContainer

        val row = LinearLayout(context).apply {
            tag = itemId
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(56)
            isClickable = true
            isFocusable = true
            setPadding(context.dp(14), context.dp(13), context.dp(14), context.dp(13))
            background = OrbitUi.segmentedCard(
                fillColor = fillColor,
                pos = OrbitUi.SegmentPos.SINGLE,
                largePx = context.dp(22).toFloat(),
                smallPx = context.dp(6).toFloat(),
                palette = palette,
                strokeColor = if (isPro) OrbitUi.frostedStrokeColor(palette, subtle = true) else palette.primary,
                strokePx = context.dp(1)
            )
            layoutParams = rowLp(OrbitUi.SegmentPos.SINGLE)
            setOnClickListener {
                OrbitUi.haptic(this, HapticPreset.TAP)
                onClick()
            }
        }

        val titleText = when (entitlement.tier) {
            ProTier.PRO_LIFETIME -> "Orbit Pro Active — Lifetime"
            ProTier.PRO_ANNUAL -> "Orbit Pro Active — Annual"
            ProTier.FREE -> if (entitlement.pendingPurchase) {
                "Orbit Pro — Pending in Play"
            } else {
                "Explore Orbit Pro"
            }
        }
        val subtitleText = when (entitlement.tier) {
            ProTier.PRO_LIFETIME -> "All Calm Intelligence & Power Cockpit tools unlocked forever"
            ProTier.PRO_ANNUAL -> "All Pro tools unlocked • Tap to view or manage in Google Play"
            ProTier.FREE -> if (entitlement.pendingPurchase) {
                "Waiting for Google Play confirmation — Pro unlocks automatically"
            } else {
                "Smart Check-In, Auto-Mindful, Widget Stacks, Edge Flick & more"
            }
        }
        val chipLabel = when (entitlement.tier) {
            ProTier.PRO_LIFETIME -> "Active"
            ProTier.PRO_ANNUAL -> "Manage"
            ProTier.FREE -> if (entitlement.pendingPurchase) "Pending" else "Upgrade"
        }

        val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        col.addView(TextView(context).apply {
            text = titleText
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(titleColor)
        })
        col.addView(TextView(context).apply {
            text = subtitleText
            textSize = 12.5f
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setTextColor(subColor)
            alpha = if (isPro) 0.92f else 0.88f
        })

        val chip = TextView(context).apply {
            text = chipLabel
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(context.dp(12), context.dp(6), context.dp(12), context.dp(6))
            background = GradientDrawable().apply {
                cornerRadius = context.dp(16).toFloat()
                setColor(if (isPro) palette.surfaceContainerHighest else palette.primary)
            }
            setTextColor(if (isPro) palette.onSurface else palette.onPrimary)
        }

        row.addView(
            iconBadge(R.drawable.ic_sparkle, accentPrimary = !isPro),
            LinearLayout.LayoutParams(context.dp(40), context.dp(40)).apply { marginEnd = context.dp(12) }
        )
        row.addView(col, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = context.dp(10)
        })
        row.addView(chip)
        contentCol.addView(row)
    }

    fun addDebugEntitlementPreviewCard(
        active: DebugEntitlementOverride,
        onSelect: (DebugEntitlementOverride) -> Unit
    ) {
        val card = LinearLayout(context).apply {
            tag = "debug_pro_preview"
            orientation = LinearLayout.VERTICAL
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = OrbitUi.SegmentPos.SINGLE,
                largePx = context.dp(22).toFloat(),
                smallPx = context.dp(6).toFloat(),
                palette = palette
            )
            layoutParams = rowLp(OrbitUi.SegmentPos.SINGLE)
        }
        card.addView(TextView(context).apply {
            text = "Debug Entitlement Preview"
            textSize = 14f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(palette.onSurface)
        })
        card.addView(TextView(context).apply {
            text = "Debug builds only — preview Free, Annual, Lifetime or live Play state"
            textSize = 12f
            setTextColor(palette.onSurfaceVariant)
        })
        val segRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, context.dp(10), 0, 0)
        }
        val options = DebugEntitlementOverride.entries
        options.forEachIndexed { idx, opt ->
            val selected = opt == active
            val chip = TextView(context).apply {
                text = opt.label
                textSize = 11.5f
                gravity = Gravity.CENTER
                minimumHeight = context.dp(48)
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setPadding(context.dp(6), context.dp(8), context.dp(6), context.dp(8))
                setTextColor(if (selected) palette.onPrimaryContainer else palette.onSurfaceVariant)
                background = OrbitUi.rippleCard(
                    fillColor = if (selected) palette.primaryContainer else palette.surfaceContainerHighest,
                    radiusPx = context.dp(14).toFloat(),
                    palette = palette
                )
                setOnClickListener {
                    OrbitUi.haptic(this, HapticPreset.TAP)
                    onSelect(opt)
                }
            }
            segRow.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx < options.lastIndex) marginEnd = context.dp(6)
            })
        }
        card.addView(segRow)
        contentCol.addView(card)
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
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(22).toFloat(),
                smallPx = context.dp(6).toFloat(),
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
            text = "Active Focus Mode"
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
                chipView.background = OrbitUi.rippleCard(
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
                    OrbitUi.haptic(this, HapticPreset.TAP)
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
        contentCol.addView(card)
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
            minimumHeight = context.dp(48)
            isClickable = true
            isFocusable = true
            setPadding(context.dp(14), context.dp(14), context.dp(14), context.dp(14))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(22).toFloat(),
                smallPx = context.dp(6).toFloat(),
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
        contentCol.addView(row)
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
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(22).toFloat(),
                smallPx = context.dp(6).toFloat(),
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
            text = "Home Grid Size"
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
                chipView.background = OrbitUi.rippleCard(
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
                    OrbitUi.haptic(this, HapticPreset.TAP)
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
        contentCol.addView(card)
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
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(22).toFloat(),
                smallPx = context.dp(6).toFloat(),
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
            text = "Material 3 Expressive Icon Shape"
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
                container.background = OrbitUi.rippleCard(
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

        // 2 rows of 3 expressive shapes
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
                        OrbitUi.haptic(this, HapticPreset.TAP)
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
        contentCol.addView(card)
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
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(22).toFloat(),
                smallPx = context.dp(6).toFloat(),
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
            text = "Dock Search Shortcut Chip"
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
                container.background = OrbitUi.rippleCard(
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
                        OrbitUi.haptic(this, HapticPreset.TAP)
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
        contentCol.addView(card)
    }

    fun addSwitch(
        iconRes: Int,
        title: String,
        subtitle: String,
        checked: Boolean,
        pos: OrbitUi.SegmentPos,
        itemId: String? = null,
        showProBadge: Boolean = false,
        onChange: (Boolean) -> Unit
    ): MaterialSwitch {
        val row = LinearLayout(context).apply {
            tag = itemId
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(48)
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(22).toFloat(),
                smallPx = context.dp(6).toFloat(),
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
        if (showProBadge) {
            row.addView(
                createProBadge(itemId),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = context.dp(8)
                }
            )
        }
        row.addView(sw)
        contentCol.addView(row)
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
        showProBadge: Boolean = false,
        onClick: () -> Unit
    ) {
        val row = LinearLayout(context).apply {
            tag = itemId
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = context.dp(48)
            isClickable = true
            isFocusable = true
            setPadding(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            background = OrbitUi.segmentedCard(
                fillColor = palette.surfaceContainerHigh,
                pos = pos,
                largePx = context.dp(22).toFloat(),
                smallPx = context.dp(6).toFloat(),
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
        if (showProBadge) {
            row.addView(
                createProBadge(itemId),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = context.dp(6)
                }
            )
        }
        row.addView(chip)
        contentCol.addView(row)
    }

    private fun createProBadge(itemId: String?): TextView = TextView(context).apply {
        tag = itemId?.let { "pro_badge_$it" }
        text = "PRO"
        textSize = 10.5f
        letterSpacing = 0.05f
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        setTextColor(palette.onPrimaryContainer)
        setPadding(context.dp(7), context.dp(3), context.dp(7), context.dp(3))
        background = GradientDrawable().apply {
            cornerRadius = context.dp(10).toFloat()
            setColor(palette.primaryContainer)
        }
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
