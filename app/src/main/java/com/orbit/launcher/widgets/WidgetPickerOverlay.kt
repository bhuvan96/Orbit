package com.orbit.launcher.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.ComponentCallbacks2
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.UserManager
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.AttributeSet
import android.util.LruCache
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.dynamicanimation.animation.DynamicAnimation
import androidx.dynamicanimation.animation.SpringForce
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitPalette
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import com.orbit.launcher.core.PlatformCapabilities
import com.orbit.launcher.core.SpringPhysics
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * In-window Material 3 Expressive Widget Studio overlay hosted inside DragRootFrameLayout.
 * Sharing the Activity Window with WorkspaceDragController enables continuous single-gesture
 * long-press (260ms) drag-out of any widget card directly onto the Home grid or onto an
 * existing widget to auto-stack — alongside one-tap WidgetPlacementOverlay placement.
 */
class WidgetPickerOverlay @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : FrameLayout(context, attrs) {

    private data class WidgetChoice(
        val providerKey: String,
        val info: AppWidgetProviderInfo,
        val label: String,
        val appName: String,
        val description: String?,
        val colSpan: Int,
        val rowSpan: Int,
        val sizeLabel: String,
        val categories: Set<WidgetCategory>,
        val featuredScore: Int
    )

    private data class WidgetAppGroup(
        val packageName: String,
        val appName: String,
        val appIcon: Drawable?,
        val widgets: List<WidgetChoice>
    )

    private data class LoadedWidgetCatalog(
        val featured: List<WidgetChoice>,
        val groupedAll: List<WidgetAppGroup>,
        val matchingGroups: List<WidgetAppGroup>
    )

    private sealed interface PickerRow {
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

    private val scrimView = View(context)
    private val sheetContainer = LinearLayout(context)
    private val handlePill = View(context)
    private val headerRow = LinearLayout(context)
    private val titleView = TextView(context)
    private val subtitleView = TextView(context)
    private val closeBtn = ImageView(context)
    private val searchBox = EditText(context)
    private val chipScroll = HorizontalScrollView(context)
    private val chipRow = LinearLayout(context)
    private val togglePill = TextView(context)
    private val recycler = RecyclerView(context)

    private val mainHandler = Handler(Looper.getMainLooper())
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadJob: Job? = null

    private var palette: OrbitPalette = OrbitTheme.resolve(context)
    private var topInsetPx: Int = 0
    private var bottomInsetPx: Int = 0
    private var open: Boolean = false
    private var visibilityToken: Int = 0
    private var activeLongPressRunnable: Runnable? = null

    private var featuredChoices: List<WidgetChoice> = emptyList()
    private var groupedAll: List<WidgetAppGroup> = emptyList()
    private var matchingGroups: List<WidgetAppGroup> = emptyList()
    private var activeGroups: List<WidgetAppGroup> = emptyList()
    private var showingAll: Boolean = true
    private var selectedCategory: WidgetCategory = WidgetCategory.ALL
    private val expandedPackages = HashSet<String>()

    private var activeOnBeginDragOut: ((AppWidgetProviderInfo, Bitmap?, Int, Int, Float, Float) -> Boolean)? = null
    private var activeOnPicked: ((AppWidgetProviderInfo) -> Unit)? = null

    var onBlurProgress: ((Float) -> Unit)? = null
    var onClosed: (() -> Unit)? = null

    val isOpen: Boolean get() = open

    private val pickerDiffCallback = object : DiffUtil.ItemCallback<PickerRow>() {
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

    private val pickerAdapter = object : ListAdapter<PickerRow, RecyclerView.ViewHolder>(pickerDiffCallback) {
        override fun getItemViewType(position: Int): Int = when (getItem(position)) {
            is PickerRow.FeaturedCarousel -> TYPE_FEATURED
            is PickerRow.AppHeader -> TYPE_APP_HEADER
            is PickerRow.WidgetPreviewCard -> TYPE_WIDGET_PREVIEW
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                TYPE_FEATURED -> {
                    val wrap = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.VERTICAL
                        layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply {
                            bottomMargin = dp(14)
                        }
                    }
                    val header = TextView(parent.context).apply {
                        text = "Featured Widgets"
                        textSize = 13f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setPadding(dp(4), dp(2), dp(4), dp(8))
                    }
                    val hScroll = HorizontalScrollView(parent.context).apply {
                        isHorizontalScrollBarEnabled = false
                        clipToPadding = false
                    }
                    val strip = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                    }
                    hScroll.addView(strip)
                    wrap.addView(header)
                    wrap.addView(hScroll)
                    object : RecyclerView.ViewHolder(wrap) {}
                }

                TYPE_APP_HEADER -> {
                    val row = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        minimumHeight = dp(56)
                        setPadding(dp(14), dp(12), dp(14), dp(12))
                        layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply {
                            bottomMargin = dp(3)
                        }
                    }
                    val appIcon = ImageView(parent.context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                    val col = LinearLayout(parent.context).apply { orientation = LinearLayout.VERTICAL }
                    val title = TextView(parent.context).apply {
                        textSize = 15.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    val count = TextView(parent.context).apply {
                        textSize = 12.5f
                    }
                    val chevron = ImageView(parent.context).apply {
                        setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_chevron_right))
                    }
                    col.addView(title)
                    col.addView(count)
                    row.addView(appIcon, LinearLayout.LayoutParams(dp(38), dp(38)).apply {
                        marginEnd = dp(12)
                    })
                    row.addView(col, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                        marginEnd = dp(8)
                    })
                    row.addView(chevron, LinearLayout.LayoutParams(dp(20), dp(20)))
                    object : RecyclerView.ViewHolder(row) {}
                }

                else -> {
                    val card = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(dp(14), dp(12), dp(14), dp(14))
                        layoutParams = RecyclerView.LayoutParams(MATCH, WRAP).apply {
                            marginStart = dp(4)
                            marginEnd = dp(4)
                            topMargin = dp(4)
                            bottomMargin = dp(8)
                        }
                    }
                    val topRow = LinearLayout(parent.context).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    val title = TextView(parent.context).apply {
                        textSize = 14.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    }
                    val sizePill = TextView(parent.context).apply {
                        textSize = 11.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        setPadding(dp(9), dp(3), dp(9), dp(3))
                    }
                    topRow.addView(title, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                        marginEnd = dp(8)
                    })
                    topRow.addView(sizePill)

                    val desc = TextView(parent.context).apply {
                        textSize = 12f
                        maxLines = 2
                        ellipsize = TextUtils.TruncateAt.END
                        setPadding(0, dp(4), 0, 0)
                    }

                    val previewStage = object : FrameLayout(parent.context) {
                        override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true
                    }.apply {
                        isClickable = false
                        isFocusable = false
                        clipToOutline = true
                        setPadding(dp(10), dp(10), dp(10), dp(10))
                    }

                    card.addView(topRow)
                    card.addView(desc)
                    card.addView(previewStage, LinearLayout.LayoutParams(MATCH, dp(132)).apply {
                        topMargin = dp(10)
                    })
                    object : RecyclerView.ViewHolder(card) {}
                }
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val rowItem = getItem(position)) {
                is PickerRow.FeaturedCarousel -> {
                    val wrap = holder.itemView as LinearLayout
                    val header = wrap.getChildAt(0) as TextView
                    header.setTextColor(palette.primary)
                    val hScroll = wrap.getChildAt(1) as HorizontalScrollView
                    val strip = hScroll.getChildAt(0) as LinearLayout
                    strip.removeAllViews()
                    rowItem.choices.forEachIndexed { idx, choice ->
                        val card = LinearLayout(context).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(dp(10), dp(10), dp(10), dp(10))
                            background = OrbitUi.rippleCard(
                                fillColor = palette.surfaceContainerHigh,
                                radiusPx = dp(20).toFloat(),
                                palette = palette,
                                strokeColor = (0x34 shl 24) or (palette.outlineVariant and 0x00FFFFFF),
                                strokePx = dp(1)
                            )
                        }
                        val stage = object : FrameLayout(context) {
                            override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true
                        }.apply {
                            clipToOutline = true
                            setPadding(dp(6), dp(6), dp(6), dp(6))
                            background = GradientDrawable().apply {
                                cornerRadius = dp(14).toFloat()
                                setColor(palette.surface)
                            }
                        }
                        bindCachedPreview(stage, choice, widthPx = dp(142), heightPx = dp(94))
                        val nameRow = LinearLayout(context).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                        }
                        val labelTv = TextView(context).apply {
                            text = choice.appName
                            textSize = 12.5f
                            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(palette.onSurface)
                        }
                        val spanTv = TextView(context).apply {
                            text = choice.sizeLabel
                            textSize = 10.5f
                            setTextColor(palette.primary)
                        }
                        nameRow.addView(labelTv, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
                            marginEnd = dp(6)
                        })
                        nameRow.addView(spanTv)

                        card.addView(stage, LinearLayout.LayoutParams(MATCH, dp(106)))
                        card.addView(nameRow, LinearLayout.LayoutParams(MATCH, WRAP).apply {
                            topMargin = dp(8)
                        })
                        attachDragOutOrTap(card, stage, choice)

                        strip.addView(
                            card,
                            LinearLayout.LayoutParams(dp(174), WRAP).apply {
                                if (idx > 0) marginStart = dp(10)
                            }
                        )
                    }
                }

                is PickerRow.AppHeader -> {
                    val row = holder.itemView as LinearLayout
                    row.background = OrbitUi.segmentedCard(
                        fillColor = palette.surfaceContainerHighest,
                        pos = rowItem.segPos,
                        largePx = dp(20).toFloat(),
                        smallPx = dp(6).toFloat(),
                        palette = palette,
                        strokeColor = if (rowItem.expanded) {
                            (0x66 shl 24) or (palette.primary and 0x00FFFFFF)
                        } else {
                            (0x1A shl 24) or (palette.outlineVariant and 0x00FFFFFF)
                        },
                        strokePx = dp(1)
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

                    row.setOnClickListener {
                        val pkg = rowItem.group.packageName
                        if (pkg in expandedPackages) expandedPackages.remove(pkg) else expandedPackages.add(pkg)
                        rebuildRows(searchBox.text?.toString().orEmpty())
                    }
                }

                is PickerRow.WidgetPreviewCard -> {
                    val choice = rowItem.choice
                    val card = holder.itemView as LinearLayout
                    card.background = OrbitUi.rippleCard(
                        fillColor = palette.surfaceContainerHigh,
                        radiusPx = dp(20).toFloat(),
                        palette = palette,
                        strokeColor = (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF),
                        strokePx = dp(1)
                    )
                    val topRow = card.getChildAt(0) as LinearLayout
                    val titleView = topRow.getChildAt(0) as TextView
                    val sizePill = topRow.getChildAt(1) as TextView
                    val descView = card.getChildAt(1) as TextView
                    val stage = card.getChildAt(2) as FrameLayout

                    titleView.setTextColor(palette.onSurface)
                    sizePill.setTextColor(palette.onPrimaryContainer)
                    sizePill.background = GradientDrawable().apply {
                        cornerRadius = dp(10).toFloat()
                        setColor(palette.primaryContainer)
                    }
                    descView.setTextColor(palette.onSurfaceVariant)
                    stage.background = GradientDrawable().apply {
                        cornerRadius = dp(16).toFloat()
                        setColor(palette.surface)
                    }

                    val previewHeightDp = when {
                        choice.rowSpan <= 1 -> 96
                        choice.rowSpan == 2 -> 136
                        else -> 174
                    }
                    val lp = stage.layoutParams as LinearLayout.LayoutParams
                    if (lp.height != dp(previewHeightDp)) {
                        lp.height = dp(previewHeightDp)
                        stage.layoutParams = lp
                    }

                    titleView.text = choice.label
                    sizePill.text = choice.sizeLabel
                    if (choice.description != null) {
                        descView.visibility = VISIBLE
                        descView.text = choice.description
                    } else {
                        descView.visibility = GONE
                    }

                    bindCachedPreview(
                        stage = stage,
                        choice = choice,
                        widthPx = dp(280),
                        heightPx = dp((previewHeightDp - 20).coerceAtLeast(64))
                    )
                    attachDragOutOrTap(card, stage, choice)
                }
            }
        }
    }

    init {
        visibility = GONE
        elevation = dp(24).toFloat()
        isClickable = true
        isFocusable = true

        scrimView.apply {
            setBackgroundColor(0x66000000)
            setOnClickListener { dismiss() }
        }
        addView(scrimView, LayoutParams(MATCH, MATCH))

        sheetContainer.apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            clipToOutline = true
            setPadding(dp(18), dp(10), dp(18), dp(12))
        }

        handlePill.apply {
            contentDescription = "Widget Studio sheet handle"
        }
        sheetContainer.addView(
            handlePill,
            LinearLayout.LayoutParams(dp(38), dp(4)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = dp(10)
            }
        )

        headerRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleStack = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
        }
        titleView.apply {
            text = "Widget Studio"
            textSize = 21f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }
        subtitleView.apply {
            textSize = 12.5f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        titleStack.addView(titleView)
        titleStack.addView(subtitleView)

        closeBtn.apply {
            setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_close))
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = context.getString(R.string.cd_close_widget_picker)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            setOnClickListener {
                OrbitUi.haptic(this, HapticFeedbackConstants.KEYBOARD_TAP)
                dismiss()
            }
        }
        headerRow.addView(titleStack, LinearLayout.LayoutParams(0, WRAP, 1f).apply {
            marginEnd = dp(8)
        })
        headerRow.addView(closeBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        sheetContainer.addView(
            headerRow,
            LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(10)
            }
        )

        searchBox.apply {
            hint = "Search app or widget name…"
            textSize = 15f
            isSingleLine = true
            setPadding(dp(16), dp(11), dp(16), dp(11))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    if (open) rebuildRows(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })
        }
        sheetContainer.addView(
            searchBox,
            LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(8)
            }
        )

        chipScroll.apply {
            isHorizontalScrollBarEnabled = false
            clipToPadding = false
        }
        chipRow.apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        chipScroll.addView(chipRow)
        sheetContainer.addView(
            chipScroll,
            LinearLayout.LayoutParams(MATCH, WRAP).apply {
                bottomMargin = dp(10)
            }
        )

        togglePill.apply {
            textSize = 12.5f
            gravity = Gravity.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            minimumHeight = dp(36)
            setPadding(dp(14), dp(7), dp(14), dp(7))
            visibility = GONE
            setOnClickListener {
                showingAll = !showingAll
                chipScroll.visibility = if (showingAll) VISIBLE else GONE
                activeGroups = if (showingAll) groupedAll else matchingGroups
                text = if (showingAll && matchingGroups.isNotEmpty()) {
                    "Show only ${matchingGroups.first().appName}"
                } else {
                    "Browse all ${groupedAll.size} apps"
                }
                rebuildRows(searchBox.text?.toString().orEmpty())
            }
        }
        sheetContainer.addView(
            togglePill,
            LinearLayout.LayoutParams(WRAP, WRAP).apply {
                bottomMargin = dp(10)
            }
        )

        recycler.apply {
            layoutManager = LinearLayoutManager(context)
            overScrollMode = OVER_SCROLL_NEVER
            clipToPadding = false
            adapter = pickerAdapter
            addOnScrollListener(object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    if (newState != RecyclerView.SCROLL_STATE_IDLE) {
                        cancelPendingLongPress()
                    }
                }
            })
        }
        sheetContainer.addView(recycler, LinearLayout.LayoutParams(MATCH, 0, 1f))

        addView(
            sheetContainer,
            LayoutParams(MATCH, MATCH, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL).apply {
                topMargin = dp(64)
                marginStart = dp(4)
                marginEnd = dp(4)
                bottomMargin = dp(6)
            }
        )

        applyPalette(palette)
    }

    fun applyInsets(topPx: Int, bottomPx: Int) {
        topInsetPx = topPx
        bottomInsetPx = bottomPx
        val lp = sheetContainer.layoutParams as LayoutParams
        val targetTop = topPx + dp(56)
        val targetBottom = bottomPx + dp(6)
        if (lp.topMargin != targetTop || lp.bottomMargin != targetBottom) {
            lp.topMargin = targetTop
            lp.bottomMargin = targetBottom
            sheetContainer.layoutParams = lp
        }
        recycler.setPadding(0, 0, 0, dp(16))
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val availW = MeasureSpec.getSize(widthMeasureSpec)
        val maxSheetW = dp(600)
        val lp = sheetContainer.layoutParams as LayoutParams
        val targetW = if (availW > maxSheetW + dp(8)) maxSheetW else MATCH
        if (lp.width != targetW) {
            lp.width = targetW
            sheetContainer.layoutParams = lp
        }
        super.onMeasure(widthMeasureSpec, heightMeasureSpec)
    }

    fun applyPalette(newPalette: OrbitPalette, blurActive: Boolean = OrbitUi.blurEnabled) {
        if (previewCacheNightMode != newPalette.isNightMode) {
            previewCacheNightMode = newPalette.isNightMode
            previewCache.evictAll()
        }
        palette = newPalette
        scrimView.setBackgroundColor(OrbitUi.overlayScrimColor(palette, OrbitUi.OverlayScrimStyle.MODAL_CARD, blurActive))
        val surfaceBg = GradientDrawable().apply {
            cornerRadius = dp(28).toFloat()
            setColor(palette.surface)
            setStroke(dp(1), (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        sheetContainer.background = surfaceBg
        sheetContainer.outlineProvider = android.view.ViewOutlineProvider.BACKGROUND
        sheetContainer.clipToOutline = true
        handlePill.background = GradientDrawable().apply {
            cornerRadius = dp(2).toFloat()
            setColor((0x66 shl 24) or (palette.onSurfaceVariant and 0x00FFFFFF))
        }
        titleView.setTextColor(palette.onSurface)
        subtitleView.setTextColor(palette.onSurfaceVariant)
        closeBtn.setColorFilter(palette.onSurfaceVariant)
        closeBtn.background = OrbitUi.rippleCard(
            fillColor = palette.surfaceContainerHighest,
            radiusPx = dp(24).toFloat(),
            palette = palette
        )
        searchBox.setTextColor(palette.onSurface)
        searchBox.setHintTextColor(palette.onSurfaceVariant)
        searchBox.background = GradientDrawable().apply {
            cornerRadius = dp(22).toFloat()
            setColor(palette.surfaceContainerHighest)
            setStroke(dp(1), (0x26 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
        }
        togglePill.setTextColor(palette.primary)
        togglePill.background = OrbitUi.rippleCard(
            fillColor = palette.surfaceContainerHighest,
            radiusPx = dp(16).toFloat(),
            palette = palette
        )
        if (open) {
            renderCategoryChips()
            rebuildRows(searchBox.text?.toString().orEmpty())
        }
    }

    fun open(
        filterPackage: String? = null,
        onBeginDragOut: ((info: AppWidgetProviderInfo, previewBitmap: Bitmap?, colSpan: Int, rowSpan: Int, rawX: Float, rawY: Float) -> Boolean)? = null,
        onPicked: (AppWidgetProviderInfo) -> Unit
    ) {
        cancelPendingLongPress()
        loadJob?.cancel()
        loadJob = null
        activeOnBeginDragOut = onBeginDragOut
        activeOnPicked = onPicked
        applyPalette(OrbitTheme.resolve(context))

        val token = ++visibilityToken
        open = true
        visibility = VISIBLE
        bringToFront()

        cancelSheetSprings()
        sheetContainer.scaleX = 1f
        sheetContainer.scaleY = 1f
        sheetContainer.translationX = 0f

        val startShift = (height.takeIf { it > 0 } ?: resources.displayMetrics.heightPixels) * 0.24f
        scrimView.alpha = 0f
        sheetContainer.alpha = 0.2f
        sheetContainer.translationY = startShift

        loadInstalledWidgetsAsync(filterPackage, token)

        SpringPhysics.animate(
            scrimView,
            DynamicAnimation.ALPHA,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v ->
                if (open && token == visibilityToken) {
                    onBlurProgress?.invoke(v.coerceIn(0f, 1f))
                }
            }
        )
        SpringPhysics.animate(
            sheetContainer,
            DynamicAnimation.ALPHA,
            1f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM
        )
        SpringPhysics.animate(
            sheetContainer,
            DynamicAnimation.TRANSLATION_Y,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = 460f,
            onEnd = { canceled ->
                if (!canceled && token == visibilityToken) {
                    sheetContainer.translationY = 0f
                }
            }
        )
    }

    fun dismiss() {
        if (!open && visibility != VISIBLE) return
        cancelPendingLongPress()
        loadJob?.cancel()
        loadJob = null
        hideKeyboard()
        open = false
        activeOnBeginDragOut = null
        activeOnPicked = null
        val token = ++visibilityToken
        cancelSheetSprings()

        val exitShift = dp(180).toFloat()
        SpringPhysics.animate(
            scrimView,
            DynamicAnimation.ALPHA,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onUpdate = { v ->
                if (token == visibilityToken) {
                    onBlurProgress?.invoke(v.coerceIn(0f, 1f))
                }
            }
        )
        SpringPhysics.animate(
            sheetContainer,
            DynamicAnimation.TRANSLATION_Y,
            exitShift,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = 520f
        )
        SpringPhysics.animate(
            sheetContainer,
            DynamicAnimation.ALPHA,
            0f,
            dampingRatio = SpringForce.DAMPING_RATIO_NO_BOUNCY,
            stiffness = SpringForce.STIFFNESS_MEDIUM,
            onEnd = { canceled ->
                if (canceled || token != visibilityToken) return@animate
                visibility = GONE
                sheetContainer.translationX = 0f
                sheetContainer.translationY = 0f
                sheetContainer.scaleX = 1f
                sheetContainer.scaleY = 1f
                sheetContainer.alpha = 1f
                scrimView.alpha = 1f
                PlatformCapabilities.clearRefreshRateHint(this)
                onBlurProgress?.invoke(0f)
                onClosed?.invoke()
            }
        )
    }

    fun dismissImmediate() {
        val wasOpen = open || visibility == VISIBLE
        cancelPendingLongPress()
        loadJob?.cancel()
        loadJob = null
        hideKeyboard()
        open = false
        visibilityToken++
        activeOnBeginDragOut = null
        activeOnPicked = null
        cancelSheetSprings()
        visibility = GONE
        sheetContainer.translationX = 0f
        sheetContainer.translationY = 0f
        sheetContainer.scaleX = 1f
        sheetContainer.scaleY = 1f
        sheetContainer.alpha = 1f
        scrimView.alpha = 1f
        PlatformCapabilities.clearRefreshRateHint(this)
        if (wasOpen) {
            onBlurProgress?.invoke(0f)
            onClosed?.invoke()
        }
    }

    fun onPredictiveBackStart() {
        if (!open) return
        PlatformCapabilities.requestHighRefreshRate(this)
        cancelPendingLongPress()
        cancelSheetSprings()
    }

    fun onPredictiveBackProgress(progress: Float, fromLeftEdge: Boolean) {
        if (!open) return
        val p = progress.coerceIn(0f, 1f)
        val scale = 1f - 0.06f * p
        val dir = if (fromLeftEdge) 1f else -1f
        sheetContainer.scaleX = scale
        sheetContainer.scaleY = scale
        sheetContainer.translationX = dir * dp(22) * p
        sheetContainer.translationY = dp(36) * p
        sheetContainer.alpha = (1f - 0.25f * p).coerceIn(0.5f, 1f)
        scrimView.alpha = (1f - 0.55f * p).coerceIn(0.25f, 1f)
        onBlurProgress?.invoke(scrimView.alpha)
    }

    fun onPredictiveBackCancel() {
        if (!open) return
        val token = visibilityToken
        SpringPhysics.animate(sheetContainer, DynamicAnimation.SCALE_X, 1f, stiffness = 520f)
        SpringPhysics.animate(sheetContainer, DynamicAnimation.SCALE_Y, 1f, stiffness = 520f)
        SpringPhysics.animate(sheetContainer, DynamicAnimation.TRANSLATION_X, 0f, stiffness = 520f)
        SpringPhysics.animate(sheetContainer, DynamicAnimation.TRANSLATION_Y, 0f, stiffness = 520f)
        SpringPhysics.animate(sheetContainer, DynamicAnimation.ALPHA, 1f, stiffness = 520f)
        SpringPhysics.animate(
            scrimView,
            DynamicAnimation.ALPHA,
            1f,
            stiffness = 520f,
            onUpdate = { v ->
                if (open && token == visibilityToken) {
                    onBlurProgress?.invoke(v.coerceIn(0f, 1f))
                }
            },
            onEnd = { _ -> PlatformCapabilities.clearRefreshRateHint(this) }
        )
    }

    private fun cancelSheetSprings() {
        SpringPhysics.cancel(scrimView, DynamicAnimation.ALPHA)
        SpringPhysics.cancel(sheetContainer, DynamicAnimation.TRANSLATION_X)
        SpringPhysics.cancel(sheetContainer, DynamicAnimation.TRANSLATION_Y)
        SpringPhysics.cancel(sheetContainer, DynamicAnimation.SCALE_X)
        SpringPhysics.cancel(sheetContainer, DynamicAnimation.SCALE_Y)
        SpringPhysics.cancel(sheetContainer, DynamicAnimation.ALPHA)
    }

    private fun bindCachedPreview(
        stage: FrameLayout,
        choice: WidgetChoice,
        widthPx: Int,
        heightPx: Int
    ) {
        val themeTag = if (palette.isNightMode) "d" else "l"
        val key = "${choice.providerKey}_${widthPx}x${heightPx}_$themeTag"
        val cached = previewCache.get(key)
        val bmp = cached ?: WidgetPickerSheet.renderPreviewBitmap(context, choice.info, widthPx, heightPx)?.also {
            previewCacheNightMode = palette.isNightMode
            previewCache.put(key, it)
        }
        if (bmp != null) {
            val existingImg = if (stage.childCount == 1) stage.getChildAt(0) as? ImageView else null
            if (existingImg != null) {
                existingImg.setImageBitmap(bmp)
            } else {
                stage.removeAllViews()
                val img = ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageBitmap(bmp)
                }
                stage.addView(img, LayoutParams(MATCH, MATCH, Gravity.CENTER))
            }
        } else {
            WidgetPickerSheet.populateVisualPreview(context, stage, choice.info)
        }
    }

    private fun loadInstalledWidgetsAsync(filterPackage: String?, token: Int) {
        featuredChoices = emptyList()
        groupedAll = emptyList()
        matchingGroups = emptyList()
        activeGroups = emptyList()
        expandedPackages.clear()
        selectedCategory = WidgetCategory.ALL
        showingAll = filterPackage == null
        titleView.text = if (filterPackage != null) "Choose Pop-up Widget" else "Widget Studio"
        subtitleView.text = "Loading widgets…"
        chipScroll.visibility = if (showingAll) VISIBLE else GONE
        togglePill.visibility = GONE
        searchBox.setText("")
        renderCategoryChips()
        pickerAdapter.submitList(emptyList())

        loadJob = scope.launch {
            val loaded = withContext(Dispatchers.IO) {
                queryInstalledWidgets(filterPackage)
            }
            if (!open || token != visibilityToken) return@launch

            featuredChoices = loaded.featured
            groupedAll = loaded.groupedAll
            matchingGroups = loaded.matchingGroups

            val hasAppSpecificMatch = filterPackage != null && matchingGroups.isNotEmpty()
            showingAll = filterPackage == null || !hasAppSpecificMatch
            selectedCategory = WidgetCategory.ALL
            activeGroups = if (showingAll) groupedAll else matchingGroups
            expandedPackages.clear()
            if (!showingAll && matchingGroups.size == 1) {
                expandedPackages.add(matchingGroups.first().packageName)
            }

            titleView.text = if (filterPackage != null) "Choose Pop-up Widget" else "Widget Studio"
            subtitleView.text = when {
                filterPackage != null && hasAppSpecificMatch ->
                    "${matchingGroups.first().widgets.size} widgets for ${matchingGroups.first().appName}"
                activeOnBeginDragOut != null ->
                    "${groupedAll.size} apps • Tap to add or hold & drag onto Home"
                else ->
                    "${groupedAll.size} apps • Tap any widget to place & resize on Home"
            }

            chipScroll.visibility = if (showingAll) VISIBLE else GONE
            if (hasAppSpecificMatch) {
                togglePill.visibility = VISIBLE
                togglePill.text = "Browse all ${groupedAll.size} apps"
            } else {
                togglePill.visibility = GONE
            }

            renderCategoryChips()
            rebuildRows(searchBox.text?.toString().orEmpty())
            recycler.scrollToPosition(0)
        }
    }

    private fun queryInstalledWidgets(filterPackage: String?): LoadedWidgetCatalog {
        val mgr = AppWidgetManager.getInstance(context)
        val userMgr = context.getSystemService(UserManager::class.java)
        val pm = context.packageManager

        val rawProviders = LinkedHashMap<String, AppWidgetProviderInfo>()
        val profiles = runCatching { userMgr?.userProfiles }.getOrNull().orEmpty()
        for (profile in profiles) {
            val list = runCatching { mgr.getInstalledProvidersForProfile(profile) }.getOrDefault(emptyList())
            for (info in list) {
                val key = "${info.provider.flattenToShortString()}@${info.profile.hashCode()}"
                rawProviders.putIfAbsent(key, info)
            }
        }
        if (rawProviders.isEmpty()) {
            for (info in runCatching { mgr.installedProviders }.getOrDefault(emptyList())) {
                val key = "${info.provider.flattenToShortString()}@${info.profile.hashCode()}"
                rawProviders.putIfAbsent(key, info)
            }
        }

        val allWidgets = rawProviders.entries
            .asSequence()
            .map { (providerKey, info) ->
                val appInfo = runCatching { pm.getApplicationInfo(info.provider.packageName, 0) }.getOrNull()
                val appLabel = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
                    ?: info.provider.packageName
                val appCat = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && appInfo != null) {
                    appInfo.category
                } else {
                    -1
                }
                val label = runCatching { info.loadLabel(pm) }.getOrDefault("Widget")
                val desc = runCatching {
                    info.loadDescription(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() }
                }.getOrNull()
                val (colSpan, rowSpan) = WidgetPickerSheet.computeGridSpan(info)
                val hasPreviewLayout = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.previewLayout != 0
                val hasPreviewImage = info.previewImage != 0
                val categories = WidgetCategoryClassifier.classify(
                    packageName = info.provider.packageName,
                    appName = appLabel,
                    widgetLabel = label,
                    appCategory = appCat,
                    hasPreviewLayout = hasPreviewLayout
                )
                val score = WidgetCategoryClassifier.featuredScore(
                    packageName = info.provider.packageName,
                    appName = appLabel,
                    widgetLabel = label,
                    hasPreviewLayout = hasPreviewLayout,
                    hasPreviewImage = hasPreviewImage
                )
                WidgetChoice(
                    providerKey = providerKey,
                    info = info,
                    label = label,
                    appName = appLabel,
                    description = desc,
                    colSpan = colSpan,
                    rowSpan = rowSpan,
                    sizeLabel = "${colSpan}×${rowSpan}",
                    categories = categories,
                    featuredScore = score
                )
            }
            .sortedWith(compareBy({ it.appName.lowercase() }, { it.label.lowercase() }))
            .toList()

        val featured = allWidgets
            .sortedByDescending { it.featuredScore }
            .distinctBy { it.info.provider.packageName }
            .take(10)

        val grouped = groupByApp(pm, allWidgets)
        val matching = if (filterPackage != null) {
            grouped.filter { it.packageName == filterPackage }
        } else {
            grouped
        }
        return LoadedWidgetCatalog(
            featured = featured,
            groupedAll = grouped,
            matchingGroups = matching
        )
    }

    private fun renderCategoryChips() {
        chipRow.removeAllViews()
        WidgetCategory.entries.forEachIndexed { idx, cat ->
            val isSelected = cat == selectedCategory
            val chip = TextView(context).apply {
                text = cat.displayName
                textSize = 12.5f
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                gravity = Gravity.CENTER
                minimumHeight = dp(36)
                setPadding(dp(14), dp(6), dp(14), dp(6))
                setTextColor(if (isSelected) palette.onPrimary else palette.onSurfaceVariant)
                background = OrbitUi.rippleCard(
                    fillColor = if (isSelected) palette.primary else palette.surfaceContainerHighest,
                    radiusPx = dp(18).toFloat(),
                    palette = palette
                )
                setOnClickListener {
                    if (selectedCategory != cat) {
                        OrbitUi.haptic(this, HapticFeedbackConstants.CLOCK_TICK)
                        selectedCategory = cat
                        renderCategoryChips()
                        rebuildRows(searchBox.text?.toString().orEmpty())
                    }
                }
            }
            chipRow.addView(
                chip,
                LinearLayout.LayoutParams(WRAP, WRAP).apply {
                    if (idx > 0) marginStart = dp(8)
                }
            )
        }
    }

    private fun rebuildRows(queryRaw: String) {
        val q = queryRaw.trim().lowercase()
        val categoryFiltered = if (!showingAll || selectedCategory == WidgetCategory.ALL) {
            activeGroups
        } else {
            activeGroups.mapNotNull { g ->
                val matching = g.widgets.filter { selectedCategory in it.categories }
                if (matching.isEmpty()) null else g.copy(widgets = matching)
            }
        }

        val visibleGroups = if (q.isEmpty()) {
            categoryFiltered
        } else {
            categoryFiltered.mapNotNull { group ->
                val appMatch = group.appName.lowercase().contains(q)
                val matchedWidgets = if (appMatch) {
                    group.widgets
                } else {
                    group.widgets.filter { it.label.lowercase().contains(q) }
                }
                if (matchedWidgets.isEmpty()) null else group.copy(widgets = matchedWidgets)
            }
        }

        val palHash = palette.paletteHash
        val out = ArrayList<PickerRow>(visibleGroups.size * 2 + 1)
        if (showingAll &&
            q.isEmpty() &&
            featuredChoices.isNotEmpty() &&
            (selectedCategory == WidgetCategory.ALL || selectedCategory == WidgetCategory.FEATURED)
        ) {
            out += PickerRow.FeaturedCarousel(featuredChoices, palHash)
        }
        visibleGroups.forEachIndexed { idx, group ->
            val expanded = q.isNotEmpty() ||
                (!showingAll && visibleGroups.size == 1) ||
                group.packageName in expandedPackages
            val segPos = OrbitUi.SegmentPos.forIndex(idx, visibleGroups.size)
            out += PickerRow.AppHeader(group, expanded, segPos, palHash)
            if (expanded) {
                group.widgets.forEach { w ->
                    out += PickerRow.WidgetPreviewCard(w, palHash)
                }
            }
        }
        pickerAdapter.submitList(out)
    }

    private fun attachDragOutOrTap(
        targetView: View,
        stageView: FrameLayout,
        choice: WidgetChoice
    ) {
        val dragOut = activeOnBeginDragOut
        if (dragOut == null) {
            targetView.setOnTouchListener(null)
            targetView.setOnClickListener {
                val cb = activeOnPicked
                dismiss()
                cb?.invoke(choice.info)
            }
            return
        }

        var downRawX = 0f
        var downRawY = 0f
        var dragStarted = false

        targetView.setOnClickListener {
            if (!dragStarted) {
                val cb = activeOnPicked
                dismiss()
                cb?.invoke(choice.info)
            }
        }
        targetView.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    dragStarted = false
                    cancelPendingLongPress()
                    val r = Runnable {
                        if (!open) return@Runnable
                        val cb = activeOnBeginDragOut
                        val bmp = captureViewBitmap(stageView)
                        val started = cb?.invoke(
                            choice.info,
                            bmp,
                            choice.colSpan,
                            choice.rowSpan,
                            downRawX,
                            downRawY
                        ) == true
                        if (started) {
                            dragStarted = true
                            OrbitUi.haptic(v, HapticFeedbackConstants.LONG_PRESS)
                            dismissImmediate()
                        }
                    }
                    activeLongPressRunnable = r
                    mainHandler.postDelayed(r, 260L)
                }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(ev.rawX - downRawX) > touchSlop || abs(ev.rawY - downRawY) > touchSlop) {
                        cancelPendingLongPress()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    cancelPendingLongPress()
                }
            }
            false
        }
    }

    private fun cancelPendingLongPress() {
        activeLongPressRunnable?.let { mainHandler.removeCallbacks(it) }
        activeLongPressRunnable = null
    }

    private fun hideKeyboard() {
        searchBox.clearFocus()
        runCatching {
            val imm = context.getSystemService(InputMethodManager::class.java)
            imm?.hideSoftInputFromWindow(windowToken, 0)
        }
    }

    private fun captureViewBitmap(view: View): Bitmap? {
        val w = view.width.takeIf { it > 0 } ?: return null
        val h = view.height.takeIf { it > 0 } ?: return null
        return runCatching {
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            view.draw(Canvas(bmp))
            bmp
        }.getOrNull()
    }

    private fun groupByApp(
        pm: android.content.pm.PackageManager,
        widgets: List<WidgetChoice>
    ): List<WidgetAppGroup> {
        val byPkg = LinkedHashMap<String, MutableList<WidgetChoice>>()
        for (w in widgets) {
            byPkg.getOrPut(w.info.provider.packageName) { ArrayList() }.add(w)
        }
        return byPkg.entries.map { (pkg, list) ->
            val icon = runCatching { pm.getApplicationIcon(pkg) }.getOrNull()
                ?: ContextCompat.getDrawable(context, R.drawable.ic_widgets)
            WidgetAppGroup(
                packageName = pkg,
                appName = list.first().appName,
                appIcon = icon,
                widgets = list
            )
        }.sortedBy { it.appName.lowercase() }
    }

    override fun onDetachedFromWindow() {
        cancelPendingLongPress()
        loadJob?.cancel()
        loadJob = null
        previewCache.evictAll()
        cancelSheetSprings()
        PlatformCapabilities.clearRefreshRateHint(this)
        super.onDetachedFromWindow()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).roundToInt()

    companion object {
        private const val TYPE_FEATURED = 0
        private const val TYPE_APP_HEADER = 1
        private const val TYPE_WIDGET_PREVIEW = 2
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
        private val maxPreviewCacheBytes = minOf(
            12 * 1024 * 1024,
            (Runtime.getRuntime().maxMemory() / 16L).toInt().coerceAtLeast(4 * 1024 * 1024)
        )
        private val previewCache = object : LruCache<String, Bitmap>(maxPreviewCacheBytes) {
            override fun sizeOf(key: String, value: Bitmap): Int = value.allocationByteCount.coerceAtLeast(1)
        }
        @Volatile
        private var previewCacheNightMode: Boolean? = null

        fun trimMemory(level: Int) {
            if (level >= ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
                previewCache.evictAll()
            }
        }
    }
}
