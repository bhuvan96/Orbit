package com.orbit.launcher.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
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
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RemoteViews
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.orbit.launcher.R
import com.orbit.launcher.core.OrbitTheme
import com.orbit.launcher.core.OrbitUi
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Flagship Categorized & Drag-Out Material 3 Expressive Widget Picker:
 * - Category filter chips (All, Featured, Time & Weather, Productivity, Media, Essentials).
 * - Horizontal Featured Live-Preview Carousel at top with proportional card previews.
 * - Grouped expandable app directory with visual previews & span pills.
 * - Tap to add OR long-press (260ms) any preview card to drag it straight out onto Home.
 */
object WidgetPickerSheet {

    private data class WidgetChoice(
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

    private sealed interface PickerRow {
        data class FeaturedCarousel(val choices: List<WidgetChoice>) : PickerRow

        data class AppHeader(
            val group: WidgetAppGroup,
            val expanded: Boolean,
            val segPos: OrbitUi.SegmentPos
        ) : PickerRow

        data class WidgetPreviewCard(
            val choice: WidgetChoice
        ) : PickerRow
    }

    fun computeGridSpan(info: AppWidgetProviderInfo): Pair<Int, Int> {
        val cols = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellWidth > 0) {
            info.targetCellWidth.coerceIn(1, 5)
        } else {
            ((info.minWidth + 30) / 70f).roundToInt().coerceIn(1, 5)
        }
        val rows = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellHeight > 0) {
            info.targetCellHeight.coerceIn(1, 5)
        } else {
            ((info.minHeight + 30) / 70f).roundToInt().coerceIn(1, 5)
        }
        return cols to rows
    }

    fun renderPreviewBitmap(
        context: Context,
        info: AppWidgetProviderInfo,
        widthPx: Int = dp(context, 220),
        heightPx: Int = dp(context, 140)
    ): Bitmap? {
        return runCatching {
            val stage = FrameLayout(context)
            populateVisualPreview(context, stage, info)
            val wSpec = View.MeasureSpec.makeMeasureSpec(widthPx.coerceAtLeast(64), View.MeasureSpec.EXACTLY)
            val hSpec = View.MeasureSpec.makeMeasureSpec(heightPx.coerceAtLeast(64), View.MeasureSpec.EXACTLY)
            stage.measure(wSpec, hSpec)
            stage.layout(0, 0, stage.measuredWidth, stage.measuredHeight)
            val bmp = Bitmap.createBitmap(stage.measuredWidth, stage.measuredHeight, Bitmap.Config.ARGB_8888)
            stage.draw(Canvas(bmp))
            bmp
        }.getOrNull()
    }

    fun show(
        context: Context,
        filterPackage: String? = null,
        onBeginDragOut: ((info: AppWidgetProviderInfo, previewBitmap: Bitmap?, colSpan: Int, rowSpan: Int, rawX: Float, rawY: Float) -> Unit)? = null,
        onPicked: (AppWidgetProviderInfo) -> Unit
    ) {
        val mgr = AppWidgetManager.getInstance(context)
        val userMgr = context.getSystemService(UserManager::class.java)
        val pm = context.packageManager
        val palette = OrbitTheme.resolve(context)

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

        val allWidgets = rawProviders.values
            .asSequence()
            .map { info ->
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
                val (colSpan, rowSpan) = computeGridSpan(info)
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

        val featuredChoices = allWidgets
            .sortedByDescending { it.featuredScore }
            .distinctBy { it.info.provider.packageName }
            .take(10)

        val groupedAll = groupByApp(context, pm, allWidgets)
        val matchingGroups = if (filterPackage != null) {
            groupedAll.filter { it.packageName == filterPackage }
        } else {
            groupedAll
        }
        val hasAppSpecificMatch = filterPackage != null && matchingGroups.isNotEmpty()
        var showingAll = filterPackage == null || !hasAppSpecificMatch
        var selectedCategory = WidgetCategory.ALL

        val subtitleText = when {
            filterPackage != null && hasAppSpecificMatch ->
                "${matchingGroups.first().widgets.size} widgets for ${matchingGroups.first().appName}"
            onBeginDragOut != null ->
                "${groupedAll.size} apps • Tap to add or hold & drag onto Home"
            else ->
                "${groupedAll.size} apps • Tap any widget to place & resize on Home"
        }

        val dialog = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = if (filterPackage != null) "Choose Pop-up Widget" else "Widget Studio",
            subtitle = subtitleText,
            scrollable = false
        ) { sheet, contentCol ->
            val searchBox = EditText(context).apply {
                hint = "Search app or widget name…"
                textSize = 15f
                isSingleLine = true
                setTextColor(palette.onSurface)
                setHintTextColor(palette.onSurfaceVariant)
                setPadding(dp(context, 16), dp(context, 11), dp(context, 16), dp(context, 11))
                background = GradientDrawable().apply {
                    cornerRadius = dp(context, 22).toFloat()
                    setColor(palette.surfaceContainerHighest)
                    setStroke(dp(context, 1), (0x26 shl 24) or (palette.outlineVariant and 0x00FFFFFF))
                }
            }
            contentCol.addView(
                searchBox,
                LinearLayout.LayoutParams(LayoutParamsMatch, LayoutParamsWrap).apply {
                    bottomMargin = dp(context, 8)
                }
            )

            // Category Filter Chip Strip
            val chipScroll = HorizontalScrollView(context).apply {
                isHorizontalScrollBarEnabled = false
                clipToPadding = false
                visibility = if (showingAll) View.VISIBLE else View.GONE
            }
            val chipRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            chipScroll.addView(chipRow)
            contentCol.addView(
                chipScroll,
                LinearLayout.LayoutParams(LayoutParamsMatch, LayoutParamsWrap).apply {
                    bottomMargin = dp(context, 10)
                }
            )

            var activeGroups: List<WidgetAppGroup> = if (showingAll) groupedAll else matchingGroups
            val expandedPackages = HashSet<String>().apply {
                if (!showingAll && matchingGroups.size == 1) {
                    add(matchingGroups.first().packageName)
                }
            }
            var currentRows: List<PickerRow> = emptyList()
            val recycler = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context)
                overScrollMode = View.OVER_SCROLL_NEVER
            }

            fun rebuildRows(queryRaw: String) {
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

                val out = ArrayList<PickerRow>(visibleGroups.size * 2 + 1)
                if (showingAll &&
                    q.isEmpty() &&
                    featuredChoices.isNotEmpty() &&
                    (selectedCategory == WidgetCategory.ALL || selectedCategory == WidgetCategory.FEATURED)
                ) {
                    out += PickerRow.FeaturedCarousel(featuredChoices)
                }
                visibleGroups.forEachIndexed { idx, group ->
                    val expanded = q.isNotEmpty() ||
                        (!showingAll && visibleGroups.size == 1) ||
                        group.packageName in expandedPackages
                    val segPos = OrbitUi.SegmentPos.forIndex(idx, visibleGroups.size)
                    out += PickerRow.AppHeader(group, expanded, segPos)
                    if (expanded) {
                        group.widgets.forEach { w ->
                            out += PickerRow.WidgetPreviewCard(w)
                        }
                    }
                }
                currentRows = out
                recycler.adapter?.notifyDataSetChanged()
            }

            fun renderCategoryChips() {
                chipRow.removeAllViews()
                WidgetCategory.entries.forEachIndexed { idx, cat ->
                    val isSelected = cat == selectedCategory
                    val chip = TextView(context).apply {
                        text = cat.displayName
                        textSize = 12.5f
                        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                        gravity = Gravity.CENTER
                        minimumHeight = dp(context, 36)
                        setPadding(dp(context, 14), dp(context, 6), dp(context, 14), dp(context, 6))
                        setTextColor(if (isSelected) palette.onPrimary else palette.onSurfaceVariant)
                        background = OrbitUi.rippleCard(
                            fillColor = if (isSelected) palette.primary else palette.surfaceContainerHighest,
                            radiusPx = dp(context, 18).toFloat(),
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
                        LinearLayout.LayoutParams(LayoutParamsWrap, LayoutParamsWrap).apply {
                            if (idx > 0) marginStart = dp(context, 8)
                        }
                    )
                }
            }
            renderCategoryChips()

            if (hasAppSpecificMatch) {
                val togglePill = TextView(context).apply {
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                    setPadding(dp(context, 14), dp(context, 7), dp(context, 14), dp(context, 7))
                    text = "Browse all ${groupedAll.size} apps"
                    setTextColor(palette.primary)
                    background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(context, 16).toFloat(), palette)
                    setOnClickListener {
                        showingAll = !showingAll
                        chipScroll.visibility = if (showingAll) View.VISIBLE else View.GONE
                        activeGroups = if (showingAll) groupedAll else matchingGroups
                        text = if (showingAll) {
                            "Show only ${matchingGroups.first().appName}"
                        } else {
                            "Browse all ${groupedAll.size} apps"
                        }
                        rebuildRows(searchBox.text?.toString().orEmpty())
                    }
                }
                contentCol.addView(
                    togglePill,
                    LinearLayout.LayoutParams(LayoutParamsWrap, LayoutParamsWrap).apply {
                        bottomMargin = dp(context, 10)
                    }
                )
            }

            fun attachDragOutOrTap(
                targetView: View,
                stageView: FrameLayout,
                choice: WidgetChoice
            ) {
                if (onBeginDragOut == null) {
                    targetView.setOnTouchListener(null)
                    targetView.setOnClickListener {
                        sheet.dismiss()
                        onPicked(choice.info)
                    }
                    return
                }
                val handler = Handler(Looper.getMainLooper())
                val touchSlop = ViewConfiguration.get(context).scaledTouchSlop
                var downRawX = 0f
                var downRawY = 0f
                var dragStarted = false
                var longPressRunnable: Runnable? = null

                targetView.setOnClickListener {
                    if (!dragStarted) {
                        sheet.dismiss()
                        onPicked(choice.info)
                    }
                }
                targetView.setOnTouchListener { v, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            downRawX = ev.rawX
                            downRawY = ev.rawY
                            dragStarted = false
                            longPressRunnable?.let { handler.removeCallbacks(it) }
                            val r = Runnable {
                                dragStarted = true
                                OrbitUi.haptic(v, HapticFeedbackConstants.LONG_PRESS)
                                val bmp = captureViewBitmap(stageView)
                                sheet.dismiss()
                                onBeginDragOut.invoke(
                                    choice.info,
                                    bmp,
                                    choice.colSpan,
                                    choice.rowSpan,
                                    downRawX,
                                    downRawY
                                )
                            }
                            longPressRunnable = r
                            handler.postDelayed(r, 260L)
                        }
                        MotionEvent.ACTION_MOVE -> {
                            if (abs(ev.rawX - downRawX) > touchSlop || abs(ev.rawY - downRawY) > touchSlop) {
                                longPressRunnable?.let { handler.removeCallbacks(it) }
                                longPressRunnable = null
                            }
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            longPressRunnable?.let { handler.removeCallbacks(it) }
                            longPressRunnable = null
                        }
                    }
                    false
                }
            }

            val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount(): Int = currentRows.size

                override fun getItemViewType(position: Int): Int = when (currentRows[position]) {
                    is PickerRow.FeaturedCarousel -> TYPE_FEATURED
                    is PickerRow.AppHeader -> TYPE_APP_HEADER
                    is PickerRow.WidgetPreviewCard -> TYPE_WIDGET_PREVIEW
                }

                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    return when (viewType) {
                        TYPE_FEATURED -> {
                            val wrap = LinearLayout(parent.context).apply {
                                orientation = LinearLayout.VERTICAL
                                layoutParams = RecyclerView.LayoutParams(LayoutParamsMatch, LayoutParamsWrap).apply {
                                    bottomMargin = dp(context, 14)
                                }
                            }
                            val header = TextView(parent.context).apply {
                                text = "Featured Widgets"
                                textSize = 13f
                                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                                setTextColor(palette.primary)
                                setPadding(dp(context, 4), dp(context, 2), dp(context, 4), dp(context, 8))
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
                                setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 12))
                                layoutParams = RecyclerView.LayoutParams(LayoutParamsMatch, LayoutParamsWrap).apply {
                                    bottomMargin = dp(context, 3)
                                }
                            }
                            val appIcon = ImageView(parent.context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
                            val col = LinearLayout(parent.context).apply { orientation = LinearLayout.VERTICAL }
                            val title = TextView(parent.context).apply {
                                textSize = 15.5f
                                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                                maxLines = 1
                                ellipsize = TextUtils.TruncateAt.END
                                setTextColor(palette.onSurface)
                            }
                            val count = TextView(parent.context).apply {
                                textSize = 12.5f
                                setTextColor(palette.onSurfaceVariant)
                            }
                            val chevron = ImageView(parent.context).apply {
                                setImageDrawable(ContextCompat.getDrawable(context, R.drawable.ic_chevron_right))
                                setColorFilter(palette.onSurfaceVariant)
                            }
                            col.addView(title)
                            col.addView(count)
                            row.addView(appIcon, LinearLayout.LayoutParams(dp(context, 38), dp(context, 38)).apply {
                                marginEnd = dp(context, 12)
                            })
                            row.addView(col, LinearLayout.LayoutParams(0, LayoutParamsWrap, 1f).apply {
                                marginEnd = dp(context, 8)
                            })
                            row.addView(chevron, LinearLayout.LayoutParams(dp(context, 20), dp(context, 20)))
                            object : RecyclerView.ViewHolder(row) {}
                        }

                        else -> {
                            val card = LinearLayout(parent.context).apply {
                                orientation = LinearLayout.VERTICAL
                                setPadding(dp(context, 14), dp(context, 12), dp(context, 14), dp(context, 14))
                                layoutParams = RecyclerView.LayoutParams(LayoutParamsMatch, LayoutParamsWrap).apply {
                                    marginStart = dp(context, 8)
                                    marginEnd = dp(context, 8)
                                    topMargin = dp(context, 4)
                                    bottomMargin = dp(context, 8)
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
                                setTextColor(palette.onSurface)
                            }
                            val sizePill = TextView(parent.context).apply {
                                textSize = 11.5f
                                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                                setPadding(dp(context, 9), dp(context, 3), dp(context, 9), dp(context, 3))
                                setTextColor(palette.onPrimaryContainer)
                                background = GradientDrawable().apply {
                                    cornerRadius = dp(context, 10).toFloat()
                                    setColor(palette.primaryContainer)
                                }
                            }
                            topRow.addView(title, LinearLayout.LayoutParams(0, LayoutParamsWrap, 1f).apply {
                                marginEnd = dp(context, 8)
                            })
                            topRow.addView(sizePill)

                            val desc = TextView(parent.context).apply {
                                textSize = 12f
                                maxLines = 2
                                ellipsize = TextUtils.TruncateAt.END
                                setTextColor(palette.onSurfaceVariant)
                                setPadding(0, dp(context, 4), 0, 0)
                            }

                            val previewStage = object : FrameLayout(parent.context) {
                                override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true
                            }.apply {
                                isClickable = false
                                isFocusable = false
                                clipToOutline = true
                                setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10))
                                background = GradientDrawable().apply {
                                    cornerRadius = dp(context, 16).toFloat()
                                    setColor(palette.surface)
                                }
                            }

                            card.addView(topRow)
                            card.addView(desc)
                            card.addView(previewStage, LinearLayout.LayoutParams(LayoutParamsMatch, dp(context, 132)).apply {
                                topMargin = dp(context, 10)
                            })
                            object : RecyclerView.ViewHolder(card) {}
                        }
                    }
                }

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    when (val rowItem = currentRows[position]) {
                        is PickerRow.FeaturedCarousel -> {
                            val wrap = holder.itemView as LinearLayout
                            val hScroll = wrap.getChildAt(1) as HorizontalScrollView
                            val strip = hScroll.getChildAt(0) as LinearLayout
                            strip.removeAllViews()
                            rowItem.choices.forEachIndexed { idx, choice ->
                                val card = LinearLayout(context).apply {
                                    orientation = LinearLayout.VERTICAL
                                    setPadding(dp(context, 10), dp(context, 10), dp(context, 10), dp(context, 10))
                                    background = OrbitUi.rippleCard(
                                        fillColor = palette.surfaceContainerHigh,
                                        radiusPx = dp(context, 20).toFloat(),
                                        palette = palette,
                                        strokeColor = (0x34 shl 24) or (palette.outlineVariant and 0x00FFFFFF),
                                        strokePx = dp(context, 1)
                                    )
                                }
                                val stage = object : FrameLayout(context) {
                                    override fun onInterceptTouchEvent(ev: MotionEvent): Boolean = true
                                }.apply {
                                    clipToOutline = true
                                    setPadding(dp(context, 6), dp(context, 6), dp(context, 6), dp(context, 6))
                                    background = GradientDrawable().apply {
                                        cornerRadius = dp(context, 14).toFloat()
                                        setColor(palette.surface)
                                    }
                                }
                                populateVisualPreview(context, stage, choice.info)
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
                                nameRow.addView(labelTv, LinearLayout.LayoutParams(0, LayoutParamsWrap, 1f).apply {
                                    marginEnd = dp(context, 6)
                                })
                                nameRow.addView(spanTv)

                                card.addView(stage, LinearLayout.LayoutParams(LayoutParamsMatch, dp(context, 106)))
                                card.addView(nameRow, LinearLayout.LayoutParams(LayoutParamsMatch, LayoutParamsWrap).apply {
                                    topMargin = dp(context, 8)
                                })
                                attachDragOutOrTap(card, stage, choice)

                                strip.addView(
                                    card,
                                    LinearLayout.LayoutParams(dp(context, 174), LayoutParamsWrap).apply {
                                        if (idx > 0) marginStart = dp(context, 10)
                                    }
                                )
                            }
                        }

                        is PickerRow.AppHeader -> {
                            val row = holder.itemView as LinearLayout
                            row.background = OrbitUi.segmentedCard(
                                fillColor = palette.surfaceContainerHighest,
                                pos = rowItem.segPos,
                                largePx = dp(context, 20).toFloat(),
                                smallPx = dp(context, 6).toFloat(),
                                palette = palette,
                                strokeColor = if (rowItem.expanded) {
                                    (0x66 shl 24) or (palette.primary and 0x00FFFFFF)
                                } else {
                                    (0x1A shl 24) or (palette.outlineVariant and 0x00FFFFFF)
                                },
                                strokePx = dp(context, 1)
                            )
                            val iconView = row.getChildAt(0) as ImageView
                            val col = row.getChildAt(1) as LinearLayout
                            val titleView = col.getChildAt(0) as TextView
                            val countView = col.getChildAt(1) as TextView
                            val chevron = row.getChildAt(2) as ImageView

                            iconView.setImageDrawable(rowItem.group.appIcon)
                            titleView.text = rowItem.group.appName
                            val wCount = rowItem.group.widgets.size
                            countView.text = if (wCount == 1) "1 widget" else "$wCount widgets"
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
                                radiusPx = dp(context, 20).toFloat(),
                                palette = palette,
                                strokeColor = (0x2A shl 24) or (palette.outlineVariant and 0x00FFFFFF),
                                strokePx = dp(context, 1)
                            )
                            val topRow = card.getChildAt(0) as LinearLayout
                            val titleView = topRow.getChildAt(0) as TextView
                            val sizePill = topRow.getChildAt(1) as TextView
                            val descView = card.getChildAt(1) as TextView
                            val stage = card.getChildAt(2) as FrameLayout

                            // Aspect-ratio-aware preview height (96dp..176dp)
                            val previewHeightDp = when {
                                choice.rowSpan <= 1 -> 96
                                choice.rowSpan == 2 -> 136
                                else -> 174
                            }
                            val lp = stage.layoutParams as LinearLayout.LayoutParams
                            if (lp.height != dp(context, previewHeightDp)) {
                                lp.height = dp(context, previewHeightDp)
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

                            populateVisualPreview(context, stage, choice.info)
                            attachDragOutOrTap(card, stage, choice)
                        }
                    }
                }
            }
            recycler.adapter = adapter
            rebuildRows("")

            searchBox.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                    rebuildRows(s?.toString().orEmpty())
                }
                override fun afterTextChanged(s: Editable?) = Unit
            })

            contentCol.addView(recycler, LinearLayout.LayoutParams(LayoutParamsMatch, dp(context, 440)))
        }
        dialog.show()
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
        context: Context,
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

    private fun populateVisualPreview(
        context: Context,
        stage: FrameLayout,
        info: AppWidgetProviderInfo
    ) {
        stage.removeAllViews()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.previewLayout != 0) {
            val inflated = runCatching {
                RemoteViews(info.provider.packageName, info.previewLayout)
                    .apply(context.applicationContext, stage)
            }.getOrNull()
            if (inflated != null) {
                disableInteractionRecursively(inflated)
                stage.addView(
                    inflated,
                    FrameLayout.LayoutParams(LayoutParamsMatch, LayoutParamsMatch, Gravity.CENTER)
                )
                return
            }
        }

        val density = context.resources.displayMetrics.densityDpi
        val previewDrawable = runCatching {
            info.loadPreviewImage(context, density) ?: info.loadIcon(context, density)
        }.getOrNull()
        val img = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(previewDrawable)
        }
        stage.addView(img, FrameLayout.LayoutParams(LayoutParamsMatch, LayoutParamsMatch, Gravity.CENTER))
    }

    private fun disableInteractionRecursively(view: View) {
        view.isClickable = false
        view.isFocusable = false
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                disableInteractionRecursively(view.getChildAt(i))
            }
        }
    }

    private const val TYPE_FEATURED = 0
    private const val TYPE_APP_HEADER = 1
    private const val TYPE_WIDGET_PREVIEW = 2
    private const val LayoutParamsMatch = ViewGroup.LayoutParams.MATCH_PARENT
    private const val LayoutParamsWrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private fun dp(context: Context, v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()
}
