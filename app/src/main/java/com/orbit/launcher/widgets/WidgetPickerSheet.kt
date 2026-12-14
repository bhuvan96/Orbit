package com.orbit.launcher.widgets

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProviderInfo
import android.content.Context
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.UserManager
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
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
import kotlin.math.roundToInt

/**
 * Grouped, expandable Material 3 Expressive Widget Picker:
 * - Groups all widget variants cleanly once per App with app icon + widget count.
 * - Renders large visual widget preview cards (previewLayout RemoteViews -> previewImage -> icon)
 *   plus grid span pills (e.g. 4x2) and descriptions so you see how every widget looks before adding.
 */
object WidgetPickerSheet {

    private data class WidgetChoice(
        val info: AppWidgetProviderInfo,
        val label: String,
        val appName: String,
        val description: String?,
        val sizeLabel: String
    )

    private data class WidgetAppGroup(
        val packageName: String,
        val appName: String,
        val appIcon: Drawable?,
        val widgets: List<WidgetChoice>
    )

    private sealed interface PickerRow {
        data class AppHeader(
            val group: WidgetAppGroup,
            val expanded: Boolean,
            val segPos: OrbitUi.SegmentPos
        ) : PickerRow

        data class WidgetPreviewCard(
            val choice: WidgetChoice
        ) : PickerRow
    }

    fun show(
        context: Context,
        filterPackage: String? = null,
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
                val appLabel = runCatching {
                    val appInfo = pm.getApplicationInfo(info.provider.packageName, 0)
                    pm.getApplicationLabel(appInfo).toString()
                }.getOrDefault(info.provider.packageName)
                val label = runCatching { info.loadLabel(pm) }.getOrDefault("Widget")
                val desc = runCatching { info.loadDescription(context)?.toString()?.trim()?.takeIf { it.isNotEmpty() } }.getOrNull()
                val sizeLabel = computeGridSpanLabel(info)
                WidgetChoice(info, label, appLabel, desc, sizeLabel)
            }
            .sortedWith(compareBy({ it.appName.lowercase() }, { it.label.lowercase() }))
            .toList()

        val groupedAll = groupByApp(context, pm, allWidgets)
        val matchingGroups = if (filterPackage != null) {
            groupedAll.filter { it.packageName == filterPackage }
        } else {
            groupedAll
        }
        val hasAppSpecificMatch = filterPackage != null && matchingGroups.isNotEmpty()
        var showingAll = filterPackage == null || !hasAppSpecificMatch

        val subtitleText = when {
            filterPackage != null && hasAppSpecificMatch ->
                "${matchingGroups.first().widgets.size} widgets for ${matchingGroups.first().appName}"
            filterPackage != null ->
                "Grouped across ${groupedAll.size} apps (${allWidgets.size} widgets)"
            else ->
                "${groupedAll.size} apps • Tap any app to preview its widgets"
        }

        val dialog = OrbitUi.createBottomSheet(
            context = context,
            palette = palette,
            title = if (filterPackage != null) "Choose Pop-up Widget" else "Add Widget",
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
                    bottomMargin = dp(context, if (hasAppSpecificMatch) 8 else 12)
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
                val visibleGroups = if (q.isEmpty()) {
                    activeGroups
                } else {
                    activeGroups.mapNotNull { group ->
                        val appMatch = group.appName.lowercase().contains(q)
                        val matchedWidgets = if (appMatch) {
                            group.widgets
                        } else {
                            group.widgets.filter { it.label.lowercase().contains(q) }
                        }
                        if (matchedWidgets.isEmpty()) null else group.copy(widgets = matchedWidgets)
                    }
                }

                val out = ArrayList<PickerRow>(visibleGroups.size * 2)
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

            if (hasAppSpecificMatch) {
                val togglePill = TextView(context).apply {
                    textSize = 12.5f
                    gravity = Gravity.CENTER
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                    setPadding(dp(context, 14), dp(context, 7), dp(context, 14), dp(context, 7))
                    text = "Browse all ${groupedAll.size} apps"
                    setTextColor(palette.primary)
                    background = OrbitUi.rippleCard(palette.surfaceContainerHighest, dp(context, 16).toFloat(), palette)
                    setOnClickListener {
                        showingAll = !showingAll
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

            val adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun getItemCount(): Int = currentRows.size

                override fun getItemViewType(position: Int): Int = when (currentRows[position]) {
                    is PickerRow.AppHeader -> TYPE_APP_HEADER
                    is PickerRow.WidgetPreviewCard -> TYPE_WIDGET_PREVIEW
                }

                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    return if (viewType == TYPE_APP_HEADER) {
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
                            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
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
                    } else {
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
                            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                            setTextColor(palette.onSurface)
                        }
                        val sizePill = TextView(parent.context).apply {
                            textSize = 11.5f
                            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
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

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    when (val rowItem = currentRows[position]) {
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

                            titleView.text = choice.label
                            sizePill.text = choice.sizeLabel
                            if (choice.description != null) {
                                descView.visibility = View.VISIBLE
                                descView.text = choice.description
                            } else {
                                descView.visibility = View.GONE
                            }

                            populateVisualPreview(context, stage, choice.info)

                            card.setOnClickListener {
                                sheet.dismiss()
                                onPicked(choice.info)
                            }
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

    private fun computeGridSpanLabel(info: AppWidgetProviderInfo): String {
        val cols = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellWidth > 0) {
            info.targetCellWidth
        } else {
            ((info.minWidth + 30) / 70f).roundToInt().coerceIn(1, 5)
        }
        val rows = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && info.targetCellHeight > 0) {
            info.targetCellHeight
        } else {
            ((info.minHeight + 30) / 70f).roundToInt().coerceIn(1, 5)
        }
        return "${cols}×${rows}"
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

    private const val TYPE_APP_HEADER = 0
    private const val TYPE_WIDGET_PREVIEW = 1
    private const val LayoutParamsMatch = ViewGroup.LayoutParams.MATCH_PARENT
    private const val LayoutParamsWrap = ViewGroup.LayoutParams.WRAP_CONTENT
    private fun dp(context: Context, v: Int): Int = (v * context.resources.displayMetrics.density).roundToInt()
}
