package com.orbit.launcher.widgets

import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.ui.OrbitUi
import com.orbit.launcher.ui.dp

internal sealed interface PickerRow {
    val id: String
    val paletteHash: Int

    data class FeaturedCarousel(
        val choices: List<WidgetChoice>,
        override val paletteHash: Int
    ) : PickerRow {
        override val id: String = "featured"
    }

    data class AppHeader(
        val group: WidgetAppGroup,
        val expanded: Boolean,
        val segPos: OrbitUi.SegmentPos,
        override val paletteHash: Int
    ) : PickerRow {
        override val id: String = "app_${group.packageName}"
    }

    data class WidgetPreviewCard(
        val choice: WidgetChoice,
        override val paletteHash: Int
    ) : PickerRow {
        override val id: String = "widget_${choice.providerKey}"
    }
}

internal class WidgetPickerListAdapter(
    private val paletteProvider: () -> OrbitPalette,
    private val onTogglePackage: (String) -> Unit,
    private val onAttachDragOutOrTap: (View, FrameLayout, WidgetChoice) -> Unit
) : ListAdapter<PickerRow, RecyclerView.ViewHolder>(PickerDiffCallback) {

    private object PickerDiffCallback : DiffUtil.ItemCallback<PickerRow>() {
        override fun areItemsTheSame(oldItem: PickerRow, newItem: PickerRow): Boolean =
            oldItem.id == newItem.id

        override fun areContentsTheSame(oldItem: PickerRow, newItem: PickerRow): Boolean {
            if (oldItem.paletteHash != newItem.paletteHash) return false
            return when {
                oldItem is PickerRow.FeaturedCarousel && newItem is PickerRow.FeaturedCarousel ->
                    oldItem.choices.size == newItem.choices.size &&
                        oldItem.choices.indices.all { oldItem.choices[it].providerKey == newItem.choices[it].providerKey }
                oldItem is PickerRow.AppHeader && newItem is PickerRow.AppHeader ->
                    oldItem.group.packageName == newItem.group.packageName &&
                        oldItem.expanded == newItem.expanded &&
                        oldItem.segPos == newItem.segPos &&
                        oldItem.group.widgets.size == newItem.group.widgets.size
                oldItem is PickerRow.WidgetPreviewCard && newItem is PickerRow.WidgetPreviewCard ->
                    oldItem.choice.providerKey == newItem.choice.providerKey &&
                        oldItem.choice.label == newItem.choice.label &&
                        oldItem.choice.sizeLabel == newItem.choice.sizeLabel
                else -> false
            }
        }
    }

    override fun getItemViewType(position: Int): Int = when (getItem(position)) {
        is PickerRow.FeaturedCarousel -> TYPE_FEATURED
        is PickerRow.AppHeader -> TYPE_APP_HEADER
        is PickerRow.WidgetPreviewCard -> TYPE_WIDGET_PREVIEW
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val ctx = parent.context
        return when (viewType) {
            TYPE_FEATURED -> {
                val wrap = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply {
                        bottomMargin = ctx.dp(14)
                    }
                }
                val header = TextView(ctx).apply {
                    text = ctx.getString(R.string.ws_featured_widgets)
                    textSize = 13f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(ctx.dp(4), ctx.dp(2), ctx.dp(4), ctx.dp(8))
                }
                val hScroll = HorizontalScrollView(ctx).apply {
                    isHorizontalScrollBarEnabled = false
                    clipToPadding = false
                }
                val strip = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                }
                hScroll.addView(strip)
                wrap.addView(header)
                wrap.addView(hScroll)
                object : RecyclerView.ViewHolder(wrap) {}
            }

            TYPE_APP_HEADER -> {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    minimumHeight = ctx.dp(56)
                    setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(12))
                    layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply {
                        bottomMargin = ctx.dp(3)
                    }
                }
                val appIcon = ImageView(ctx).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
                val title = TextView(ctx).apply {
                    textSize = 15.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val count = TextView(ctx).apply { textSize = 12.5f }
                val chevron = ImageView(ctx).apply {
                    setImageDrawable(ContextCompat.getDrawable(ctx, R.drawable.ic_chevron_right))
                }
                col.addView(title)
                col.addView(count)
                row.addView(appIcon, LinearLayout.LayoutParams(ctx.dp(38), ctx.dp(38)).apply {
                    marginEnd = ctx.dp(12)
                })
                row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                    marginEnd = ctx.dp(8)
                })
                row.addView(chevron, LinearLayout.LayoutParams(ctx.dp(20), ctx.dp(20)))
                object : RecyclerView.ViewHolder(row) {}
            }

            else -> {
                val card = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(ctx.dp(14), ctx.dp(12), ctx.dp(14), ctx.dp(14))
                    layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply {
                        marginStart = ctx.dp(4)
                        marginEnd = ctx.dp(4)
                        topMargin = ctx.dp(4)
                        bottomMargin = ctx.dp(8)
                    }
                }
                val topRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                val title = TextView(ctx).apply {
                    textSize = 14.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }
                val sizePill = TextView(ctx).apply {
                    textSize = 11.5f
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(ctx.dp(9), ctx.dp(3), ctx.dp(9), ctx.dp(3))
                }
                topRow.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                    marginEnd = ctx.dp(8)
                })
                topRow.addView(sizePill)

                val desc = TextView(ctx).apply {
                    textSize = 12f
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, ctx.dp(4), 0, 0)
                }

                val previewStage = object : FrameLayout(ctx) {
                    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true
                }.apply {
                    isClickable = false
                    isFocusable = false
                    clipToOutline = true
                    setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
                }

                card.addView(topRow)
                card.addView(desc)
                card.addView(previewStage, LinearLayout.LayoutParams(MATCH, ctx.dp(132)).apply {
                    topMargin = ctx.dp(10)
                })
                object : RecyclerView.ViewHolder(card) {}
            }
        }
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val ctx = holder.itemView.context
        val palette = paletteProvider()
        when (val rowItem = getItem(position)) {
            is PickerRow.FeaturedCarousel -> {
                val wrap = holder.itemView as LinearLayout
                (wrap.getChildAt(0) as TextView).setTextColor(palette.primary)
                val hScroll = wrap.getChildAt(1) as HorizontalScrollView
                val strip = hScroll.getChildAt(0) as LinearLayout
                strip.removeAllViews()
                rowItem.choices.forEachIndexed { idx, choice ->
                    val card = LinearLayout(ctx).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(ctx.dp(10), ctx.dp(10), ctx.dp(10), ctx.dp(10))
                        background = OrbitUi.rippleCard(
                            fillColor = palette.surfaceContainerHigh,
                            radiusPx = ctx.dp(20).toFloat(),
                            palette = palette,
                            strokeColor = (0x34 shl 24) or (palette.outlineVariant and 0x00FFFFFF),
                            strokePx = ctx.dp(1)
                        )
                    }
                    val stage = object : FrameLayout(ctx) {
                        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true
                    }.apply {
                        clipToOutline = true
                        setPadding(ctx.dp(6), ctx.dp(6), ctx.dp(6), ctx.dp(6))
                        background = GradientDrawable().apply {
                            cornerRadius = ctx.dp(14).toFloat()
                            setColor(palette.surface)
                        }
                    }
                    WidgetPreviewLoader.bindCachedPreview(
                        context = ctx,
                        stage = stage,
                        choice = choice,
                        widthPx = ctx.dp(142),
                        heightPx = ctx.dp(94),
                        isNightMode = palette.isNightMode
                    )
                    val nameRow = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    nameRow.addView(TextView(ctx).apply {
                        text = choice.appName
                        textSize = 12.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                        setTextColor(palette.onSurface)
                    }, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                        marginEnd = ctx.dp(6)
                    })
                    nameRow.addView(TextView(ctx).apply {
                        text = choice.sizeLabel
                        textSize = 10.5f
                        setTextColor(palette.primary)
                    })

                    card.addView(stage, LinearLayout.LayoutParams(MATCH, ctx.dp(106)))
                    card.addView(nameRow, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                        topMargin = ctx.dp(8)
                    })
                    onAttachDragOutOrTap(card, stage, choice)

                    strip.addView(
                        card,
                        LinearLayout.LayoutParams(ctx.dp(174), WRAP).apply {
                            if (idx > 0) marginStart = ctx.dp(10)
                        }
                    )
                }
            }

            is PickerRow.AppHeader -> {
                val row = holder.itemView as LinearLayout
                row.background = OrbitUi.segmentedCard(
                    fillColor = palette.surfaceContainerHighest,
                    pos = rowItem.segPos,
                    largePx = ctx.dp(20).toFloat(),
                    smallPx = ctx.dp(6).toFloat(),
                    palette = palette,
                    strokeColor = if (rowItem.expanded) {
                        (0x66 shl 24) or (palette.primary and 0x00FFFFFF)
                    } else {
                        (0x1A shl 24) or (palette.outlineVariant and 0x00FFFFFF)
                    },
                    strokePx = ctx.dp(1)
                )
                val iconView = row.getChildAt(0) as ImageView
                val col = row.getChildAt(1) as LinearLayout
                val titleView = col.getChildAt(0) as TextView
                val countView = col.getChildAt(1) as TextView
                val chevron = row.getChildAt(2) as ImageView

                iconView.setImageDrawable(rowItem.group.appIcon)
                titleView.setTextColor(palette.onSurface)
                titleView.text = rowItem.group.appName
                countView.setTextColor(palette.onSurfaceVariant)
                val wCount = rowItem.group.widgets.size
                countView.text = if (wCount == 1) "1 widget" else "$wCount widgets"
                chevron.setColorFilter(palette.onSurfaceVariant)
                chevron.rotation = if (rowItem.expanded) 90f else 0f

                row.setOnClickListener { onTogglePackage(rowItem.group.packageName) }
            }

            is PickerRow.WidgetPreviewCard -> {
                val choice = rowItem.choice
                val card = holder.itemView as LinearLayout
                card.background = OrbitUi.rippleCard(
                    fillColor = palette.surfaceContainerHigh,
                    radiusPx = ctx.dp(20).toFloat(),
                    palette = palette,
                    strokeColor = (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF),
                    strokePx = ctx.dp(1)
                )
                val topRow = card.getChildAt(0) as LinearLayout
                val titleView = topRow.getChildAt(0) as TextView
                val sizePill = topRow.getChildAt(1) as TextView
                val descView = card.getChildAt(1) as TextView
                val stage = card.getChildAt(2) as FrameLayout

                titleView.setTextColor(palette.onSurface)
                sizePill.setTextColor(palette.onPrimaryContainer)
                sizePill.background = GradientDrawable().apply {
                    cornerRadius = ctx.dp(10).toFloat()
                    setColor(palette.primaryContainer)
                }
                descView.setTextColor(palette.onSurfaceVariant)
                stage.background = GradientDrawable().apply {
                    cornerRadius = ctx.dp(16).toFloat()
                    setColor(palette.surface)
                }

                val previewHeightDp = when {
                    choice.rowSpan <= 1 -> 96
                    choice.rowSpan == 2 -> 136
                    else -> 174
                }
                val lp = stage.layoutParams as LinearLayout.LayoutParams
                if (lp.height != ctx.dp(previewHeightDp)) {
                    lp.height = ctx.dp(previewHeightDp)
                    stage.layoutParams = lp
                }

                titleView.text = choice.label
                sizePill.text = choice.sizeLabel
                if (choice.description != null) {
                    descView.visibility = View.VISIBLE
                    descView.text = choice.description
                } else {
                    descView.visibility = View.GONE
                }

                WidgetPreviewLoader.bindCachedPreview(
                    context = ctx,
                    stage = stage,
                    choice = choice,
                    widthPx = ctx.dp(280),
                    heightPx = ctx.dp((previewHeightDp - 20).coerceAtLeast(64)),
                    isNightMode = palette.isNightMode
                )
                onAttachDragOutOrTap(card, stage, choice)
            }
        }
    }

    companion object {
        private const val TYPE_FEATURED = 0
        private const val TYPE_APP_HEADER = 1
        private const val TYPE_WIDGET_PREVIEW = 2
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
